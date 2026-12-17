package com.custom.islandpro.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.custom.islandpro.R
import com.custom.islandpro.data.IslandPrefs
import com.custom.islandpro.state.CallState
import com.custom.islandpro.state.IslandStateManager
import com.custom.islandpro.state.MediaTransportActions
import com.custom.islandpro.state.MusicState
import com.custom.islandpro.state.NotificationItem
import com.custom.islandpro.util.IslandUtils

class IslandNotificationService : NotificationListenerService(), MediaTransportActions {

    private lateinit var prefs: IslandPrefs
    private val mainHandler = Handler(Looper.getMainLooper())

    private var mediaSessionManager: MediaSessionManager? = null
    private val trackedControllers = mutableListOf<MediaController>()
    private val controllerCallbacks = mutableMapOf<MediaController, MediaController.Callback>()
    private var activePlayingController: MediaController? = null

    private var telephonyManager: TelephonyManager? = null
    private var telephonyCallback: Any? = null
    @Suppress("DEPRECATION")
    private var legacyPhoneStateListener: PhoneStateListener? = null

    private var isTelephonyCallActive = false
    private var isTelephonyRinging = false
    private var telephonyCallStartMs = 0L

    private data class CallNotifInfo(
        val key: String,
        val packageName: String,
        val callerName: String,
        val subtext: String,
        val startTimeMs: Long
    )

    private val activeCallNotifs = LinkedHashMap<String, CallNotifInfo>()
    private var isListenerConnected = false

    private val activeSessionsListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            updateTrackedControllers(controllers.orEmpty())
        }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == IslandPrefs.KEY_ALLOWED_PACKAGES && isListenerConnected) {
            refreshMediaSessions()
            refreshCallState()
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = IslandPrefs(this)
        prefs.ensureDefaultAppsInitialized(this)
        prefs.registerListener(prefsListener)
        IslandStateManager.mediaTransportActions = this
        startAsForegroundService()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForegroundService()
        return START_STICKY
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        isListenerConnected = true
        startAsForegroundService()
        IslandStateManager.mediaTransportActions = this
        registerMediaSessionMonitor()
        registerCallStateMonitor()
        scanExistingCallNotifications()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        isListenerConnected = false
        unregisterMediaSessionMonitor()
        unregisterCallStateMonitor()
        activeCallNotifs.clear()
        IslandStateManager.updateMusicState(null)
        IslandStateManager.updateCallState(null)
    }

    override fun onDestroy() {
        super.onDestroy()
        prefs.unregisterListener(prefsListener)
        unregisterMediaSessionMonitor()
        unregisterCallStateMonitor()
        if (IslandStateManager.mediaTransportActions === this) {
            IslandStateManager.mediaTransportActions = null
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (sbn.packageName == packageName) return

        val notification = sbn.notification ?: return

        // Handle active call notifications (Cellular Dialer & VoIP apps like WhatsApp/Telegram)
        if (isCallNotification(notification)) {
            if (isCallPackageEligible(sbn.packageName)) {
                val extras = notification.extras
                val caller = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
                    ?.takeIf { it.isNotBlank() }
                    ?: getAppLabel(sbn.packageName)
                val subtext = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                    ?.takeIf { it.isNotBlank() }
                    ?: getString(R.string.call_ongoing)
                val existingStart = activeCallNotifs[sbn.key]?.startTimeMs ?: System.currentTimeMillis()
                activeCallNotifs[sbn.key] = CallNotifInfo(
                    key = sbn.key,
                    packageName = sbn.packageName,
                    callerName = caller,
                    subtext = subtext,
                    startTimeMs = existingStart
                )
                refreshCallState()
            }
            // NEVER call cancelNotification()
            return
        }

        // Ignore group summaries, media transport notifications (handled by MediaSessionManager),
        // and background ongoing service notifications.
        val flags = notification.flags
        if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if (notification.category == Notification.CATEGORY_TRANSPORT) return
        if ((flags and Notification.FLAG_ONGOING_EVENT) != 0) return

        if (!prefs.isAppAllowed(sbn.packageName)) return

        val extras = notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val shortText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val body = bigText.ifEmpty { shortText }

        if (title.isEmpty() && body.isEmpty()) return

        val appName = getAppLabel(sbn.packageName)
        val appIcon = getAppIconBitmap(sbn.packageName)

        val item = NotificationItem(
            key = sbn.key,
            packageName = sbn.packageName,
            appName = appName,
            title = title.ifEmpty { appName },
            text = body,
            appIcon = appIcon,
            timestampMs = sbn.postTime,
            contentIntent = notification.contentIntent
        )

        IslandStateManager.showNotification(item, prefs.notificationDurationSec)
        // CRITICAL RULE: NEVER call cancelNotification(sbn.key) so shade & badges remain intact!
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (activeCallNotifs.remove(sbn.key) != null) {
            refreshCallState()
        }
    }

    // --- MediaTransportActions ---

    override fun togglePlayPause() {
        val controller = activePlayingController ?: return
        val state = controller.playbackState?.state
        if (state == PlaybackState.STATE_PLAYING) {
            controller.transportControls.pause()
        } else {
            controller.transportControls.play()
        }
    }

    override fun skipToNext() {
        activePlayingController?.transportControls?.skipToNext()
    }

    override fun skipToPrevious() {
        activePlayingController?.transportControls?.skipToPrevious()
    }

    // --- Foreground Service ---

    private fun startAsForegroundService() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.fgs_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.fgs_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notifications)
            .setContentTitle(getString(R.string.fgs_notif_title))
            .setContentText(getString(R.string.fgs_notif_text))
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                FOREGROUND_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(FOREGROUND_NOTIFICATION_ID, notification)
        }
    }

    // --- MediaSessionManager ---

    private fun registerMediaSessionMonitor() {
        val msm = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return
        mediaSessionManager = msm
        val component = ComponentName(this, IslandNotificationService::class.java)
        try {
            msm.addOnActiveSessionsChangedListener(activeSessionsListener, component, mainHandler)
            updateTrackedControllers(msm.getActiveSessions(component))
        } catch (_: SecurityException) {
            // Notification listener permission not yet active
        }
    }

    private fun unregisterMediaSessionMonitor() {
        try {
            mediaSessionManager?.removeOnActiveSessionsChangedListener(activeSessionsListener)
        } catch (_: Exception) {
        }
        clearTrackedControllers()
        mediaSessionManager = null
    }

    private fun refreshMediaSessions() {
        val msm = mediaSessionManager ?: return
        val component = ComponentName(this, IslandNotificationService::class.java)
        try {
            updateTrackedControllers(msm.getActiveSessions(component))
        } catch (_: SecurityException) {
        }
    }

    private fun clearTrackedControllers() {
        controllerCallbacks.forEach { (controller, callback) ->
            runCatching { controller.unregisterCallback(callback) }
        }
        controllerCallbacks.clear()
        trackedControllers.clear()
        activePlayingController = null
    }

    private fun updateTrackedControllers(controllers: List<MediaController>) {
        clearTrackedControllers()
        trackedControllers.addAll(controllers)
        for (controller in controllers) {
            val callback = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) {
                    evaluateMusicState()
                }

                override fun onMetadataChanged(metadata: MediaMetadata?) {
                    evaluateMusicState()
                }

                override fun onSessionDestroyed() {
                    mainHandler.post { refreshMediaSessions() }
                }
            }
            controllerCallbacks[controller] = callback
            controller.registerCallback(callback, mainHandler)
        }
        evaluateMusicState()
    }

    private fun evaluateMusicState() {
        val playingController = trackedControllers.firstOrNull { controller ->
            prefs.isAppAllowed(controller.packageName) &&
                controller.playbackState?.state == PlaybackState.STATE_PLAYING
        }

        if (playingController == null) {
            activePlayingController = null
            IslandStateManager.updateMusicState(null)
            return
        }

        activePlayingController = playingController
        val metadata = playingController.metadata
        val title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?.takeIf { it.isNotBlank() }
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?.takeIf { it.isNotBlank() }
            ?: getAppLabel(playingController.packageName)

        val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?.takeIf { it.isNotBlank() }
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?.takeIf { it.isNotBlank() }
            ?: getAppLabel(playingController.packageName)

        val rawArt: Bitmap? = metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
            ?: getAppIconBitmap(playingController.packageName)

        IslandStateManager.updateMusicState(
            MusicState(
                isPlaying = true,
                packageName = playingController.packageName,
                title = title,
                artist = artist,
                albumArt = rawArt
            )
        )
    }

    // --- Telephony & Call Monitoring ---

    private fun registerCallStateMonitor() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val tm = getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return
        telephonyManager = tm

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val callback = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                override fun onCallStateChanged(state: Int) {
                    handleTelephonyCallState(state)
                }
            }
            telephonyCallback = callback
            tm.registerTelephonyCallback(mainExecutor, callback)
        } else {
            @Suppress("DEPRECATION")
            val listener = object : PhoneStateListener() {
                @Deprecated("Deprecated in Java")
                override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                    handleTelephonyCallState(state)
                }
            }
            legacyPhoneStateListener = listener
            @Suppress("DEPRECATION")
            tm.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
        }
    }

    private fun unregisterCallStateMonitor() {
        val tm = telephonyManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val cb = telephonyCallback as? TelephonyCallback
            if (cb != null) {
                runCatching { tm.unregisterTelephonyCallback(cb) }
            }
            telephonyCallback = null
        } else {
            @Suppress("DEPRECATION")
            val listener = legacyPhoneStateListener
            if (listener != null) {
                @Suppress("DEPRECATION")
                tm.listen(listener, PhoneStateListener.LISTEN_NONE)
            }
            legacyPhoneStateListener = null
        }
        telephonyManager = null
    }

    private fun handleTelephonyCallState(state: Int) {
        when (state) {
            TelephonyManager.CALL_STATE_RINGING -> {
                if (!isTelephonyCallActive) {
                    telephonyCallStartMs = System.currentTimeMillis()
                }
                isTelephonyCallActive = true
                isTelephonyRinging = true
            }
            TelephonyManager.CALL_STATE_OFFHOOK -> {
                if (!isTelephonyCallActive || isTelephonyRinging) {
                    telephonyCallStartMs = System.currentTimeMillis()
                }
                isTelephonyCallActive = true
                isTelephonyRinging = false
            }
            TelephonyManager.CALL_STATE_IDLE -> {
                isTelephonyCallActive = false
                isTelephonyRinging = false
                telephonyCallStartMs = 0L
            }
        }
        refreshCallState()
    }

    private fun scanExistingCallNotifications() {
        activeCallNotifs.clear()
        val current = try {
            activeNotifications
        } catch (_: Exception) {
            null
        } ?: return

        for (sbn in current) {
            val notif = sbn.notification ?: continue
            if (isCallNotification(notif) && isCallPackageEligible(sbn.packageName)) {
                val extras = notif.extras
                val caller = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
                    ?.takeIf { it.isNotBlank() }
                    ?: getAppLabel(sbn.packageName)
                val subtext = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                    ?.takeIf { it.isNotBlank() }
                    ?: getString(R.string.call_ongoing)
                activeCallNotifs[sbn.key] = CallNotifInfo(
                    key = sbn.key,
                    packageName = sbn.packageName,
                    callerName = caller,
                    subtext = subtext,
                    startTimeMs = sbn.postTime
                )
            }
        }
        refreshCallState()
    }

    private fun refreshCallState() {
        val notifInfo = activeCallNotifs.values.lastOrNull()
        if (notifInfo != null) {
            IslandStateManager.updateCallState(
                CallState(
                    isActive = true,
                    isRinging = isTelephonyRinging,
                    callerName = notifInfo.callerName,
                    subtext = notifInfo.subtext,
                    packageName = notifInfo.packageName,
                    startTimeMs = if (telephonyCallStartMs > 0L) telephonyCallStartMs else notifInfo.startTimeMs
                )
            )
            return
        }

        if (isTelephonyCallActive) {
            val callerText = if (isTelephonyRinging) {
                getString(R.string.call_ringing)
            } else {
                getString(R.string.unknown_caller)
            }
            val subText = if (isTelephonyRinging) {
                getString(R.string.call_ringing)
            } else {
                getString(R.string.call_ongoing)
            }
            IslandStateManager.updateCallState(
                CallState(
                    isActive = true,
                    isRinging = isTelephonyRinging,
                    callerName = callerText,
                    subtext = subText,
                    packageName = "com.android.server.telecom",
                    startTimeMs = telephonyCallStartMs
                )
            )
            return
        }

        IslandStateManager.updateCallState(null)
    }

    private fun isCallNotification(notification: Notification): Boolean {
        if (notification.category == Notification.CATEGORY_CALL) return true
        val template = notification.extras?.getString(Notification.EXTRA_TEMPLATE)
        return template != null && template.contains("CallStyle", ignoreCase = true)
    }

    private fun isCallPackageEligible(pkg: String): Boolean {
        return prefs.isAppAllowed(pkg) || SYSTEM_CALL_PACKAGES.contains(pkg)
    }

    private fun getAppLabel(pkg: String): String {
        return try {
            val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                packageManager.getApplicationInfo(pkg, 0)
            }
            packageManager.getApplicationLabel(appInfo).toString()
        } catch (_: Exception) {
            pkg
        }
    }

    private fun getAppIconBitmap(pkg: String): Bitmap? {
        return try {
            val drawable = packageManager.getApplicationIcon(pkg)
            IslandUtils.drawableToBitmap(drawable, 96)
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val CHANNEL_ID = "island_pro_monitor_channel"
        private const val FOREGROUND_NOTIFICATION_ID = 1001

        private val SYSTEM_CALL_PACKAGES = setOf(
            "com.android.incallui",
            "com.android.server.telecom",
            "com.google.android.dialer",
            "com.android.dialer",
            "com.samsung.android.incallui"
        )
    }
}
