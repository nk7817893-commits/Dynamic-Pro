package com.custom.islandpro.service

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatPropertyCompat
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.custom.islandpro.R
import com.custom.islandpro.data.IslandPrefs
import com.custom.islandpro.state.IslandMode
import com.custom.islandpro.state.IslandStateManager
import com.custom.islandpro.util.IslandUtils
import kotlin.math.abs
import kotlin.math.roundToInt

class IslandAccessibilityService : AccessibilityService() {

    private lateinit var prefs: IslandPrefs
    private lateinit var windowManager: WindowManager
    private lateinit var windowParams: WindowManager.LayoutParams

    private var overlayRoot: View? = null
    private lateinit var islandCard: FrameLayout

    private lateinit var compactMusicLayout: LinearLayout
    private lateinit var ivMusicArtCompact: ImageView
    private lateinit var tvMusicTitleCompact: TextView

    private lateinit var expandedMusicLayout: LinearLayout
    private lateinit var ivMusicArtExpanded: ImageView
    private lateinit var tvMusicTitleExpanded: TextView
    private lateinit var tvMusicArtistExpanded: TextView
    private lateinit var btnMusicPrev: ImageButton
    private lateinit var btnMusicPlayPause: ImageButton
    private lateinit var btnMusicNext: ImageButton

    private lateinit var callLayout: LinearLayout
    private lateinit var tvCallName: TextView
    private lateinit var tvCallSubtext: TextView
    private lateinit var tvCallTimer: TextView

    private lateinit var notificationLayout: LinearLayout
    private lateinit var ivNotifAppIcon: ImageView
    private lateinit var tvNotifAppName: TextView
    private lateinit var tvNotifTitle: TextView
    private lateinit var tvNotifBody: TextView

    private lateinit var previewLayout: LinearLayout

    private var xSpring: SpringAnimation? = null
    private var ySpring: SpringAnimation? = null
    private var widthSpring: SpringAnimation? = null
    private var heightSpring: SpringAnimation? = null

    private var isOverlayAttached = false
    private var currentMode: IslandMode = IslandMode.Idle
    private var isMusicExpanded = false
    private var isCallExpanded = false
    private var activeCallStartMs = 0L

    private val mainHandler = Handler(Looper.getMainLooper())

    private val callTimerRunnable = object : Runnable {
        override fun run() {
            if (currentMode is IslandMode.Call && isOverlayAttached) {
                val elapsed = System.currentTimeMillis() - activeCallStartMs
                tvCallTimer.text = IslandUtils.formatElapsedMmSs(elapsed)
                mainHandler.postDelayed(this, 1000L)
            }
        }
    }

    private val modeListener = IslandStateManager.ModeListener { mode ->
        renderMode(mode)
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            IslandPrefs.KEY_X_OFFSET_DP,
            IslandPrefs.KEY_Y_OFFSET_DP,
            IslandPrefs.KEY_PILL_WIDTH_DP,
            IslandPrefs.KEY_PILL_HEIGHT_DP -> {
                animateToConfiguredGeometry()
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        prefs = IslandPrefs(this)
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        attachOverlayView()
        prefs.registerListener(prefsListener)
        IslandStateManager.addListener(modeListener)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Strictly unused: canRetrieveWindowContent="false" for 100% privacy.
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onUnbind(intent: Intent?): Boolean {
        cleanupOverlay()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanupOverlay()
        super.onDestroy()
    }

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    private fun attachOverlayView() {
        if (isOverlayAttached) return

        val root = LayoutInflater.from(this).inflate(R.layout.layout_dynamic_island, null)
        overlayRoot = root
        islandCard = root.findViewById(R.id.islandCard)

        compactMusicLayout = root.findViewById(R.id.compactMusicLayout)
        ivMusicArtCompact = root.findViewById(R.id.ivMusicArtCompact)
        tvMusicTitleCompact = root.findViewById(R.id.tvMusicTitleCompact)

        expandedMusicLayout = root.findViewById(R.id.expandedMusicLayout)
        ivMusicArtExpanded = root.findViewById(R.id.ivMusicArtExpanded)
        tvMusicTitleExpanded = root.findViewById(R.id.tvMusicTitleExpanded)
        tvMusicArtistExpanded = root.findViewById(R.id.tvMusicArtistExpanded)
        btnMusicPrev = root.findViewById(R.id.btnMusicPrev)
        btnMusicPlayPause = root.findViewById(R.id.btnMusicPlayPause)
        btnMusicNext = root.findViewById(R.id.btnMusicNext)

        callLayout = root.findViewById(R.id.callLayout)
        tvCallName = root.findViewById(R.id.tvCallName)
        tvCallSubtext = root.findViewById(R.id.tvCallSubtext)
        tvCallTimer = root.findViewById(R.id.tvCallTimer)

        notificationLayout = root.findViewById(R.id.notificationLayout)
        ivNotifAppIcon = root.findViewById(R.id.ivNotifAppIcon)
        tvNotifAppName = root.findViewById(R.id.tvNotifAppName)
        tvNotifTitle = root.findViewById(R.id.tvNotifTitle)
        tvNotifBody = root.findViewById(R.id.tvNotifBody)

        previewLayout = root.findViewById(R.id.previewLayout)

        btnMusicPrev.setOnClickListener {
            IslandStateManager.mediaTransportActions?.skipToPrevious()
        }
        btnMusicPlayPause.setOnClickListener {
            IslandStateManager.mediaTransportActions?.togglePlayPause()
        }
        btnMusicNext.setOnClickListener {
            IslandStateManager.mediaTransportActions?.skipToNext()
        }

        val initialWidthPx = IslandUtils.dpToPx(this, prefs.pillWidthDp).roundToInt()
        val initialHeightPx = IslandUtils.dpToPx(this, prefs.pillHeightDp).roundToInt()
        islandCard.layoutParams = islandCard.layoutParams.apply {
            width = initialWidthPx
            height = initialHeightPx
        }

        windowParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = IslandUtils.dpToPx(this@IslandAccessibilityService, prefs.xOffsetDp).roundToInt()
            y = IslandUtils.dpToPx(this@IslandAccessibilityService, prefs.yOffsetDp).roundToInt()
        }

        // Start strictly hidden in IDLE STATE
        root.visibility = View.GONE
        windowManager.addView(root, windowParams)
        isOverlayAttached = true

        setupSpringAnimations()
        setupTouchGestures()
    }

    private fun setupSpringAnimations() {
        val xProp = object : FloatPropertyCompat<WindowManager.LayoutParams>("windowX") {
            override fun getValue(lp: WindowManager.LayoutParams): Float = lp.x.toFloat()
            override fun setValue(lp: WindowManager.LayoutParams, value: Float) {
                lp.x = value.roundToInt()
                safeUpdateWindowLayout()
            }
        }
        val yProp = object : FloatPropertyCompat<WindowManager.LayoutParams>("windowY") {
            override fun getValue(lp: WindowManager.LayoutParams): Float = lp.y.toFloat()
            override fun setValue(lp: WindowManager.LayoutParams, value: Float) {
                lp.y = value.roundToInt()
                safeUpdateWindowLayout()
            }
        }
        val widthProp = object : FloatPropertyCompat<View>("pillWidth") {
            override fun getValue(view: View): Float = view.layoutParams.width.toFloat()
            override fun setValue(view: View, value: Float) {
                val clamped = value.roundToInt().coerceAtLeast(dp(48f).roundToInt())
                if (view.layoutParams.width != clamped) {
                    view.layoutParams.width = clamped
                    view.requestLayout()
                }
            }
        }
        val heightProp = object : FloatPropertyCompat<View>("pillHeight") {
            override fun getValue(view: View): Float = view.layoutParams.height.toFloat()
            override fun setValue(view: View, value: Float) {
                val clamped = value.roundToInt().coerceAtLeast(dp(24f).roundToInt())
                if (view.layoutParams.height != clamped) {
                    view.layoutParams.height = clamped
                    view.requestLayout()
                }
            }
        }

        xSpring = SpringAnimation(windowParams, xProp).apply {
            spring = createBouncyLowStiffnessSpring(windowParams.x.toFloat())
        }
        ySpring = SpringAnimation(windowParams, yProp).apply {
            spring = createBouncyLowStiffnessSpring(windowParams.y.toFloat())
        }
        widthSpring = SpringAnimation(islandCard, widthProp).apply {
            spring = createBouncyLowStiffnessSpring(islandCard.layoutParams.width.toFloat())
        }
        heightSpring = SpringAnimation(islandCard, heightProp).apply {
            spring = createBouncyLowStiffnessSpring(islandCard.layoutParams.height.toFloat())
        }
    }

    private fun createBouncyLowStiffnessSpring(finalPos: Float): SpringForce {
        return SpringForce(finalPos).apply {
            dampingRatio = SpringForce.DAMPING_RATIO_MEDIUM_BOUNCY
            stiffness = SpringForce.STIFFNESS_LOW
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouchGestures() {
        var downRawX = 0f
        var downRawY = 0f
        var isDraggingUp = false

        islandCard.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    isDraggingUp = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dy = event.rawY - downRawY
                    if (dy < -dp(6f)) {
                        isDraggingUp = true
                        islandCard.translationY = (dy * 0.55f).coerceAtLeast(-dp(48f))
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY

                    if (isDraggingUp && dy < -dp(26f)) {
                        islandCard.translationY = 0f
                        if (currentMode is IslandMode.NotificationAlert) {
                            IslandStateManager.dismissNotification()
                        } else if (currentMode is IslandMode.Music && isMusicExpanded) {
                            isMusicExpanded = false
                            renderMode(currentMode)
                        } else if (currentMode is IslandMode.Call && isCallExpanded) {
                            isCallExpanded = false
                            renderMode(currentMode)
                        }
                    } else if (abs(dx) < dp(10f) && abs(dy) < dp(10f)) {
                        springBackTranslationY()
                        view.performClick()
                        handleIslandTap()
                    } else {
                        springBackTranslationY()
                    }
                    true
                }

                else -> false
            }
        }
    }

    private fun springBackTranslationY() {
        if (islandCard.translationY == 0f) return
        SpringAnimation(islandCard, DynamicAnimation.TRANSLATION_Y, 0f).apply {
            spring = createBouncyLowStiffnessSpring(0f)
            start()
        }
    }

    private fun handleIslandTap() {
        when (val mode = currentMode) {
            is IslandMode.NotificationAlert -> {
                try {
                    mode.item.contentIntent?.send()
                } catch (_: Exception) {
                }
                IslandStateManager.dismissNotification()
            }

            is IslandMode.Music -> {
                isMusicExpanded = !isMusicExpanded
                renderMode(mode)
            }

            is IslandMode.Call -> {
                isCallExpanded = !isCallExpanded
                renderMode(mode)
            }

            IslandMode.GeometryPreview, IslandMode.Idle -> Unit
        }
    }

    private fun renderMode(mode: IslandMode) {
        if (!isOverlayAttached) return
        val wasIdle = currentMode is IslandMode.Idle
        currentMode = mode
        mainHandler.removeCallbacks(callTimerRunnable)

        if (mode !is IslandMode.Music) isMusicExpanded = false
        if (mode !is IslandMode.Call) isCallExpanded = false

        when (mode) {
            IslandMode.Idle -> {
                overlayRoot?.visibility = View.GONE
                return
            }

            IslandMode.GeometryPreview -> {
                showOnlySection(previewLayout)
            }

            is IslandMode.Call -> {
                showOnlySection(callLayout)
                activeCallStartMs = mode.call.startTimeMs
                tvCallName.text = mode.call.callerName
                tvCallSubtext.text = mode.call.subtext
                tvCallSubtext.visibility = if (isCallExpanded) View.VISIBLE else View.GONE
                tvCallTimer.text = IslandUtils.formatElapsedMmSs(
                    System.currentTimeMillis() - activeCallStartMs
                )
                mainHandler.postDelayed(callTimerRunnable, 1000L)
            }

            is IslandMode.NotificationAlert -> {
                showOnlySection(notificationLayout)
                tvNotifAppName.text = mode.item.appName
                tvNotifTitle.text = mode.item.title
                tvNotifBody.text = mode.item.text
                tvNotifBody.visibility = if (mode.item.text.isNotEmpty()) View.VISIBLE else View.GONE
                if (mode.item.appIcon != null) {
                    ivNotifAppIcon.setImageBitmap(mode.item.appIcon)
                } else {
                    ivNotifAppIcon.setImageResource(R.drawable.ic_notifications)
                }
            }

            is IslandMode.Music -> {
                if (isMusicExpanded) {
                    showOnlySection(expandedMusicLayout)
                    tvMusicTitleExpanded.text = mode.music.title
                    tvMusicArtistExpanded.text = mode.music.artist
                    if (mode.music.albumArt != null) {
                        ivMusicArtExpanded.setImageBitmap(mode.music.albumArt)
                    } else {
                        ivMusicArtExpanded.setImageResource(R.drawable.ic_music_note)
                    }
                    btnMusicPlayPause.setImageResource(
                        if (mode.music.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
                    )
                } else {
                    showOnlySection(compactMusicLayout)
                    tvMusicTitleCompact.text = mode.music.title
                    tvMusicTitleCompact.isSelected = true
                    if (mode.music.albumArt != null) {
                        ivMusicArtCompact.setImageBitmap(mode.music.albumArt)
                    } else {
                        ivMusicArtCompact.setImageResource(R.drawable.ic_music_note)
                    }
                }
            }
        }

        if (wasIdle) {
            islandCard.translationY = 0f
            val compactW = dp(prefs.pillWidthDp)
            val compactH = dp(prefs.pillHeightDp)
            islandCard.layoutParams.width = (compactW * 0.65f).roundToInt()
            islandCard.layoutParams.height = (compactH * 0.7f).roundToInt()
            overlayRoot?.visibility = View.VISIBLE
        }

        animateToConfiguredGeometry()
    }

    private fun showOnlySection(target: View) {
        compactMusicLayout.visibility = if (target === compactMusicLayout) View.VISIBLE else View.GONE
        expandedMusicLayout.visibility = if (target === expandedMusicLayout) View.VISIBLE else View.GONE
        callLayout.visibility = if (target === callLayout) View.VISIBLE else View.GONE
        notificationLayout.visibility = if (target === notificationLayout) View.VISIBLE else View.GONE
        previewLayout.visibility = if (target === previewLayout) View.VISIBLE else View.GONE
    }

    private fun animateToConfiguredGeometry() {
        if (!isOverlayAttached) return

        val maxScreenWidth = (resources.displayMetrics.widthPixels - dp(24f)).coerceAtLeast(dp(200f))
        val compactWidth = dp(prefs.pillWidthDp).coerceAtMost(maxScreenWidth)
        val compactHeight = dp(prefs.pillHeightDp)

        val (targetWidth, targetHeight) = when (currentMode) {
            is IslandMode.NotificationAlert -> {
                maxOf(compactWidth, dp(328f)).coerceAtMost(maxScreenWidth) to dp(84f)
            }

            is IslandMode.Music -> {
                if (isMusicExpanded) {
                    maxOf(compactWidth, dp(320f)).coerceAtMost(maxScreenWidth) to dp(112f)
                } else {
                    compactWidth to compactHeight
                }
            }

            is IslandMode.Call -> {
                if (isCallExpanded) {
                    maxOf(compactWidth, dp(290f)).coerceAtMost(maxScreenWidth) to dp(64f)
                } else {
                    maxOf(compactWidth, dp(200f)).coerceAtMost(maxScreenWidth) to compactHeight
                }
            }

            IslandMode.GeometryPreview, IslandMode.Idle -> {
                compactWidth to compactHeight
            }
        }

        val targetX = dp(prefs.xOffsetDp)
        val targetY = dp(prefs.yOffsetDp)

        xSpring?.animateToFinalPosition(targetX)
        ySpring?.animateToFinalPosition(targetY)
        widthSpring?.animateToFinalPosition(targetWidth)
        heightSpring?.animateToFinalPosition(targetHeight)
    }

    private fun safeUpdateWindowLayout() {
        val root = overlayRoot ?: return
        if (isOverlayAttached && root.windowToken != null) {
            try {
                windowManager.updateViewLayout(root, windowParams)
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    private fun cleanupOverlay() {
        mainHandler.removeCallbacks(callTimerRunnable)
        runCatching { prefs.unregisterListener(prefsListener) }
        IslandStateManager.removeListener(modeListener)
        xSpring?.cancel()
        ySpring?.cancel()
        widthSpring?.cancel()
        heightSpring?.cancel()
        if (isOverlayAttached) {
            runCatching { overlayRoot?.let { windowManager.removeViewImmediate(it) } }
            isOverlayAttached = false
        }
        overlayRoot = null
    }

    private fun dp(value: Float): Float = IslandUtils.dpToPx(this, value)
}
