package com.custom.islandpro.state

import android.app.PendingIntent
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper

data class MusicState(
    val isPlaying: Boolean,
    val packageName: String,
    val title: String,
    val artist: String,
    val albumArt: Bitmap?
)

data class CallState(
    val isActive: Boolean,
    val isRinging: Boolean,
    val callerName: String,
    val subtext: String,
    val packageName: String,
    val startTimeMs: Long
)

data class NotificationItem(
    val key: String,
    val packageName: String,
    val appName: String,
    val title: String,
    val text: String,
    val appIcon: Bitmap?,
    val timestampMs: Long,
    val contentIntent: PendingIntent?
)

sealed class IslandMode {
    data object Idle : IslandMode()
    data object GeometryPreview : IslandMode()
    data class Call(val call: CallState) : IslandMode()
    data class NotificationAlert(val item: NotificationItem) : IslandMode()
    data class Music(val music: MusicState) : IslandMode()
}

interface MediaTransportActions {
    fun togglePlayPause()
    fun skipToNext()
    fun skipToPrevious()
}

object IslandStateManager {

    fun interface ModeListener {
        fun onModeChanged(mode: IslandMode)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<ModeListener>()

    private var callState: CallState? = null
    private var musicState: MusicState? = null
    private var activeNotification: NotificationItem? = null
    private var geometryPreviewActive: Boolean = false
    private var currentMode: IslandMode = IslandMode.Idle

    @Volatile
    var mediaTransportActions: MediaTransportActions? = null

    private val dismissNotifRunnable = Runnable {
        activeNotification = null
        dispatchIfChanged()
    }

    private val stopPreviewRunnable = Runnable {
        geometryPreviewActive = false
        dispatchIfChanged()
    }

    fun addListener(listener: ModeListener) {
        mainHandler.post {
            listeners.add(listener)
            listener.onModeChanged(currentMode)
        }
    }

    fun removeListener(listener: ModeListener) {
        mainHandler.post {
            listeners.remove(listener)
        }
    }

    fun updateCallState(newState: CallState?) {
        mainHandler.post {
            callState = if (newState?.isActive == true) newState else null
            dispatchIfChanged()
        }
    }

    fun updateMusicState(newState: MusicState?) {
        mainHandler.post {
            musicState = if (newState?.isPlaying == true) newState else null
            dispatchIfChanged()
        }
    }

    fun showNotification(item: NotificationItem, durationSec: Int) {
        mainHandler.post {
            mainHandler.removeCallbacks(dismissNotifRunnable)
            activeNotification = item
            val delayMs = durationSec.coerceIn(5, 60) * 1000L
            mainHandler.postDelayed(dismissNotifRunnable, delayMs)
            dispatchIfChanged()
        }
    }

    fun dismissNotification() {
        mainHandler.post {
            mainHandler.removeCallbacks(dismissNotifRunnable)
            if (activeNotification != null) {
                activeNotification = null
                dispatchIfChanged()
            }
        }
    }

    fun pulseGeometryPreview() {
        mainHandler.post {
            mainHandler.removeCallbacks(stopPreviewRunnable)
            geometryPreviewActive = true
            mainHandler.postDelayed(stopPreviewRunnable, 2500L)
            dispatchIfChanged()
        }
    }

    fun clearGeometryPreview() {
        mainHandler.post {
            mainHandler.removeCallbacks(stopPreviewRunnable)
            if (geometryPreviewActive) {
                geometryPreviewActive = false
                dispatchIfChanged()
            }
        }
    }

    private fun resolveMode(): IslandMode {
        val activeCall = callState
        if (activeCall != null && activeCall.isActive) {
            return IslandMode.Call(activeCall)
        }
        val notif = activeNotification
        if (notif != null) {
            return IslandMode.NotificationAlert(notif)
        }
        val music = musicState
        if (music != null && music.isPlaying) {
            return IslandMode.Music(music)
        }
        if (geometryPreviewActive) {
            return IslandMode.GeometryPreview
        }
        return IslandMode.Idle
    }

    private fun dispatchIfChanged() {
        val resolved = resolveMode()
        currentMode = resolved
        for (listener in listeners.toList()) {
            listener.onModeChanged(resolved)
        }
    }
}
