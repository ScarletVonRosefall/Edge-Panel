package dev.inori.edgepanel

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Build
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

internal const val PANEL_PREFS_NAME = "panel"
internal const val PREF_HANDLE_ON_RIGHT = "handleOnRight"

/**
 * One service does everything: a small edge handle, a compact panel, and the actions.
 * The panel only exists while it is open, so idle RAM stays minimal.
 */
class PanelService : AccessibilityService() {

    private enum class RingerPreset {
        SOUND,
        VIBRATE_ON_SILENT,
        SILENT_NO_VIBRATE,
        CALL_VIBRATE
    }

    // ---- tweak these ----
    private var onRight = true
    private val edgeInsetDp = 0           // gap between screen edge and handle (0 = flush with the edge)
    private val handleWidthDp = 24
    private val handleHeightDp = 80
    private val handleEdgeMarginDp = 16
    private val openOnSwipe = false       // inward swipe also opens, but on the very edge it collides with the back gesture
    private val swipeThresholdDp = 14     // inward swipe distance (only used if openOnSwipe = true)
    private val panelMinWidthDp = 112
    private val panelMaxWidthDp = 144
    private val colorPanel = 0xF2262628.toInt()
    private val colorTrack = 0xFF444446.toInt()
    private val colorButton = 0xFF3A3A3C.toInt()
    private val colorRingerSound = 0xFF394943.toInt()
    private val colorRingerVibrate = 0xFF51452B.toInt()
    private val colorRingerSilent = 0xFF513234.toInt()
    private val colorRingerCallVibrate = 0xFF2E4654.toInt()
    private val colorAccent = 0xFF2BC670.toInt()
    private val colorHandle = 0xFF202124.toInt()
    private val colorHandleOutline = 0xE6FFFFFF.toInt()
    // ---------------------

    private lateinit var wm: WindowManager
    private lateinit var audio: AudioManager
    private val ui = Handler(Looper.getMainLooper())
    private var density = 1f
    private var handle: View? = null
    private var handleLp: WindowManager.LayoutParams? = null
    private var panel: View? = null
    private var modeTooltip: View? = null
    private var warned = false
    private var serviceConnected = false
    private var handleRetryCount = 0
    private var unlockReceiverRegistered = false
    private var audioReceiverRegistered = false
    private var handleFailureToastShown = false
    private val volumeSliders = mutableMapOf<Int, PillSlider>()
    private var ringerModeButton: ImageView? = null
    private val dismissModeTooltip = Runnable { hideModeTooltip() }

    private val handleWatchdog = object : Runnable {
        override fun run() {
            if (!serviceConnected) return
            val current = handle
            if (current == null || !current.isAttachedToWindow) {
                handle = null
                handleLp = null
                addHandleWhenUnlocked()
            } else if (
                panel == null &&
                (current.visibility != View.VISIBLE || current.alpha < MIN_HANDLE_ALPHA)
            ) {
                current.visibility = View.VISIBLE
                current.alpha = IDLE_ALPHA
            }
            ui.postDelayed(this, HANDLE_WATCHDOG_INTERVAL_MS)
        }
    }

    private val audioStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                VOLUME_CHANGED_ACTION -> {
                    val stream = intent.getIntExtra(EXTRA_VOLUME_STREAM_TYPE, -1)
                    volumeSliders[stream]?.let { slider ->
                        slider.setVolume(
                            audio.getStreamVolume(stream),
                            audio.getStreamMaxVolume(stream)
                        )
                    }
                    if (stream == AudioManager.STREAM_RING) updateRingerModeButton()
                }
                AudioManager.RINGER_MODE_CHANGED_ACTION -> updateRingerModeButton()
            }
        }
    }

    private val edge get() = if (onRight) Gravity.RIGHT else Gravity.LEFT
    private val sign get() = if (onRight) 1 else -1
    private fun dp(v: Int) = (v * density).toInt()

    override fun onServiceConnected() {
        serviceConnected = true
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        density = resources.displayMetrics.density
        onRight = getSharedPreferences(PANEL_PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(PREF_HANDLE_ON_RIGHT, true)
        registerAudioStateReceiver()
        ui.removeCallbacks(handleWatchdog)
        ui.postDelayed(handleWatchdog, HANDLE_WATCHDOG_INTERVAL_MS)
        if (handle == null) addHandleWhenUnlocked()
    }

    private fun addHandleWhenUnlocked() {
        val userManager = getSystemService(UserManager::class.java)
        if (userManager.isUserUnlocked) {
            addHandleWithRetry()
        } else if (!unlockReceiverRegistered) {
            val filter = IntentFilter(Intent.ACTION_USER_UNLOCKED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(unlockReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(unlockReceiver, filter)
            }
            unlockReceiverRegistered = true
        }
    }

    private val unlockReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_USER_UNLOCKED) return
            unregisterReceiver(this)
            unlockReceiverRegistered = false
            addHandleWithRetry()
        }
    }

    private fun addHandleWithRetry() {
        if (!serviceConnected || handle != null) return
        try {
            addHandle()
            handleRetryCount = 0
            handleFailureToastShown = false
        } catch (e: WindowManager.BadTokenException) {
            retryHandle(e)
        } catch (e: SecurityException) {
            retryHandle(e)
        } catch (e: IllegalArgumentException) {
            retryHandle(e)
        }
    }

    private fun retryHandle(error: RuntimeException) {
        Log.e(TAG, "Could not attach edge handle; retrying", error)
        handleRetryCount = (handleRetryCount + 1).coerceAtMost(HANDLE_FAILURE_NOTICE_AFTER)
        if (handleRetryCount == HANDLE_FAILURE_NOTICE_AFTER && !handleFailureToastShown) {
            Toast.makeText(this, R.string.handle_attach_failed, Toast.LENGTH_LONG).show()
            handleFailureToastShown = true
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        density = resources.displayMetrics.density
        val lp = handleLp ?: return
        val prefs = getSharedPreferences("panel", Context.MODE_PRIVATE)
        lp.y = if (newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            0
        } else {
            prefs.getInt("handleYPortrait", prefs.getInt("handleY", 0))
                .coerceIn(-maxHandleOffset(), maxHandleOffset())
        }
        lp.width = handleTouchWidth()
        handle?.let { box ->
            val pill = (box as? FrameLayout)?.getChildAt(0)
            if (pill != null) {
                val pillParams = pill.layoutParams as? FrameLayout.LayoutParams
                if (pillParams != null) {
                    pillParams.height = dp(visibleHandlePillHeightDp())
                    pill.layoutParams = pillParams
                }
            }
        }
        try {
            handle?.let { wm.updateViewLayout(it, lp) }
        } catch (e: WindowManager.BadTokenException) {
            Log.e(TAG, "Could not reposition edge handle", e)
            handle = null
            handleLp = null
            retryHandle(e)
        }
        if (panel != null) hidePanel()
    }

    // ---------------------------------------------------------------- handle

    private fun addHandle() {
        val prefs = getSharedPreferences(PANEL_PREFS_NAME, Context.MODE_PRIVATE)

        val box = FrameLayout(this)
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val pill = View(this)
        pill.background = GradientDrawable().apply {
            setColor(colorHandle)
            cornerRadius = dp(2).toFloat()
            setStroke(dp(1), colorHandleOutline)
        }
        box.addView(
            pill,
            FrameLayout.LayoutParams(dp(5), dp(visibleHandlePillHeightDp()), edge or Gravity.CENTER_VERTICAL)
        )
        box.alpha = IDLE_ALPHA

        val touchWidth = handleTouchWidth()
        val savedY = if (landscape) {
            0
        } else {
            prefs.getInt("handleYPortrait", prefs.getInt("handleY", 0))
        }
        val lp = WindowManager.LayoutParams(
            touchWidth, dp(handleHeightDp),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = edge or Gravity.CENTER_VERTICAL
            x = dp(edgeInsetDp)
            y = savedY.coerceIn(-maxHandleOffset(), maxHandleOffset())
        }

        attachHandleTouch(box, lp)
        wm.addView(box, lp)
        handle = box
        handleLp = lp
        if (panel != null) box.visibility = View.GONE
    }

    /** Tap opens panel; long-press drag repositions vertically or switches edges. */
    private fun attachHandleTouch(v: View, lp: WindowManager.LayoutParams) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startOffset = 0
        var startOnRight = onRight
        var moving = false
        var moved = false

        val longPress = Runnable {
            moving = true
            v.alpha = 1f
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }

        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    startOffset = lp.y
                    startOnRight = onRight
                    moving = false
                    moved = false
                    v.alpha = 1f
                    ui.postDelayed(longPress, 450)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (downX - e.rawX) * sign
                    val dy = e.rawY - downY
                    if (moving) {
                        val maxY = maxHandleOffset()
                        lp.y = (startOffset + dy.toInt()).coerceIn(-maxY, maxY)
                        val screenWidth = resources.displayMetrics.widthPixels
                        onRight = e.rawX >= screenWidth / 2f
                        lp.gravity = edge or Gravity.CENTER_VERTICAL
                        val targetX = if (onRight) {
                            (screenWidth - e.rawX.toInt() - lp.width / 2).coerceAtLeast(0)
                        } else {
                            (e.rawX.toInt() - lp.width / 2).coerceAtLeast(0)
                        }
                        lp.x = targetX.coerceAtMost((screenWidth - lp.width).coerceAtLeast(0))
                        alignHandlePill()
                        wm.updateViewLayout(v, lp)
                    } else {
                        if (abs(dx) > slop || abs(dy) > slop) {
                            moved = true
                            ui.removeCallbacks(longPress)
                        }
                        if (openOnSwipe && dx > dp(swipeThresholdDp)) {
                            ui.removeCallbacks(longPress)
                            showPanel()
                        }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    ui.removeCallbacks(longPress)
                    if (moving) {
                        setHandleSide(e.rawX >= resources.displayMetrics.widthPixels / 2f, true)
                        if (resources.configuration.orientation !=
                            Configuration.ORIENTATION_LANDSCAPE
                        ) {
                            getSharedPreferences("panel", Context.MODE_PRIVATE)
                                .edit()
                                .putInt("handleYPortrait", lp.y)
                                .putInt("handleY", lp.y)
                                .apply()
                        }
                    } else if (!moved) {
                        showPanel() // plain tap
                    }
                    v.alpha = IDLE_ALPHA
                }
                MotionEvent.ACTION_CANCEL -> {
                    ui.removeCallbacks(longPress)
                    if (moving) {
                        lp.y = startOffset
                        setHandleSide(startOnRight, false)
                    }
                    v.alpha = IDLE_ALPHA
                }
            }
            true
        }
    }

    // ----------------------------------------------------------------- panel

    private fun showPanel() {
        if (panel != null) return
        warned = false
        volumeSliders.clear()
        ringerModeButton = null

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(5), dp(2), dp(5))
            background = GradientDrawable().apply {
                setColor(colorPanel)
                val r = dp(16).toFloat()
                // flush with the edge: only the inner corners are rounded
                cornerRadii = if (onRight) floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r)
                              else floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
            }
            // Tap outside the panel closes it.
            setOnTouchListener { _, e ->
                if (e.action == MotionEvent.ACTION_OUTSIDE) hidePanel()
                false
            }
        }

        val portrait = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        val expandedVolumes = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        for ((stream, icon) in listOf(
            AudioManager.STREAM_RING to R.drawable.ic_ring,
            AudioManager.STREAM_ALARM to R.drawable.ic_alarm
        )) {
            expandedVolumes.addView(createVolumeSlider(stream, icon), LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(24)
            ).apply { bottomMargin = dp(2) })
        }

        val expandButton = TextView(this).apply {
            text = "•••"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt())
            background = GradientDrawable().apply {
                setColor(colorButton)
                cornerRadius = dp(10).toFloat()
            }
            contentDescription = getString(R.string.expand_volumes)
            isClickable = true
            isFocusable = true
        }
        var volumesExpanded = false
        expandButton.setOnClickListener {
            volumesExpanded = !volumesExpanded
            expandedVolumes.visibility = if (volumesExpanded) View.VISIBLE else View.GONE
            expandButton.contentDescription = getString(
                if (volumesExpanded) R.string.collapse_volumes else R.string.expand_volumes
            )
        }

        val commonButtons = listOf(
            Triple(R.drawable.ic_screenshot, "Screenshot") {
                beginScreenshot()
            },
            Triple(R.drawable.ic_lock, "Lock screen") {
                hidePanel()
                performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            }
        )

        val powerButton = actionButton(
            R.drawable.ic_power,
            getString(R.string.boot_menu)
        ) {
            hidePanel()
            ui.postDelayed({ performGlobalAction(GLOBAL_ACTION_POWER_DIALOG) }, 150)
        }
        if (portrait) {
            root.addView(powerButton, LinearLayout.LayoutParams(dp(26), dp(26)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(3)
            })
            val mainVolumePill = FrameLayout(this)
            mainVolumePill.addView(
                createVolumeSlider(AudioManager.STREAM_MUSIC, R.drawable.ic_media, vertical = true),
                FrameLayout.LayoutParams(
                    dp(32),
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER
                )
            )
            mainVolumePill.addView(expandButton, FrameLayout.LayoutParams(
                dp(26), dp(26), Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply { topMargin = dp(3) })
            root.addView(mainVolumePill, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(112)
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(3)
            })
            root.addView(expandedVolumes)

            val actionColumn = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
            for (button in commonButtons) {
                actionColumn.addView(actionButton(button.first, button.second, button.third),
                    LinearLayout.LayoutParams(
                        dp(26), dp(26)
                    ).apply { bottomMargin = dp(2) })
            }
            actionColumn.addView(createRingerModeButton(), LinearLayout.LayoutParams(
                dp(26), dp(26)
            ).apply { bottomMargin = dp(2) })
            root.addView(actionColumn)
        } else {
            val mainVolumeRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            mainVolumeRow.addView(createVolumeSlider(
                AudioManager.STREAM_MUSIC,
                R.drawable.ic_media,
                showValue = true
            ), LinearLayout.LayoutParams(0, dp(24), 1f))
            mainVolumeRow.addView(expandButton, LinearLayout.LayoutParams(dp(26), dp(26)).apply {
                marginStart = dp(3)
            })
            root.addView(mainVolumeRow, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(26)
            ).apply { bottomMargin = dp(2) })
            root.addView(expandedVolumes)

            val buttons = listOf(
                actionButton(R.drawable.ic_screenshot, "Screenshot") {
                    beginScreenshot()
                },
                createRingerModeButton(),
                actionButton(R.drawable.ic_lock, "Lock screen") {
                    hidePanel()
                    performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
                },
                powerButton
            )
            val actionRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            for ((i, button) in buttons.withIndex()) {
                actionRow.addView(button, LinearLayout.LayoutParams(dp(26), dp(26)).apply {
                    if (i < buttons.size - 1) marginEnd = dp(1)
                })
            }
            root.addView(actionRow)
        }

        val lp = WindowManager.LayoutParams(
            panelWidthPx(portrait), WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = edge or Gravity.CENTER_VERTICAL
            x = 0
            y = handleLp?.y ?: 0
        }
        wm.addView(root, lp)
        panel = root
        handle?.visibility = View.GONE

        root.alpha = 0f
        root.translationX = (dp(40) * sign).toFloat()
        root.animate().alpha(1f).translationX(0f).setDuration(140).start()
    }

    private fun beginScreenshot() {
        hidePanel()
        hideHandleForCapture()
        ui.postDelayed({
            val succeeded = performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
            if (succeeded) {
                ui.postDelayed({ restoreHandleAfterCapture() }, SCREENSHOT_RESTORE_DELAY_MS)
            } else {
                Toast.makeText(this, R.string.screenshot_failed, Toast.LENGTH_LONG).show()
                restoreHandleAfterCapture()
            }
        }, SCREENSHOT_HIDE_DELAY_MS)
    }

    private fun hideHandleForCapture() {
        handle?.visibility = View.GONE
    }

    private fun restoreHandleAfterCapture() {
        handle?.visibility = View.VISIBLE
        handle?.alpha = IDLE_ALPHA
    }

    private fun maxHandleOffset(): Int {
        val screenHeight = resources.displayMetrics.heightPixels
        val panelHeightDp = if (
            resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        ) 300 else 150
        val panelHeight = dp(panelHeightDp)
        val reserved = maxOf(dp(handleHeightDp), panelHeight) / 2 + dp(handleEdgeMarginDp)
        return maxOf(0, screenHeight / 2 - reserved)
    }

    private fun visibleHandlePillHeightDp(): Int =
        if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            LANDSCAPE_HANDLE_PILL_HEIGHT_DP
        } else {
            handleHeightDp
        }

    private fun handleTouchWidth(): Int = dp(handleWidthDp)

    private fun panelWidthPx(portrait: Boolean): Int {
        if (portrait) return dp(48).coerceAtMost(resources.displayMetrics.widthPixels - dp(16))
        val screenWidth = resources.displayMetrics.widthPixels
        val preferred = (screenWidth * 0.16f).toInt().coerceIn(
            dp(panelMinWidthDp),
            dp(panelMaxWidthDp)
        )
        return preferred.coerceAtMost(screenWidth - dp(16))
    }

    private fun actionButton(iconRes: Int, label: String, onClick: () -> Any?) =
        ImageView(this).apply {
            background = GradientDrawable().apply {
                setColor(colorButton)
                cornerRadius = dp(8).toFloat()
            }
            setPadding(dp(4), dp(4), dp(4), dp(4))
            contentDescription = label
            loadWhiteIcon(this@PanelService, iconRes)?.let { setImageDrawable(it) }
            setOnClickListener { onClick() }
            setOnTouchListener { v, e ->
                if (e.action == MotionEvent.ACTION_DOWN) v.alpha = 0.6f
                if (e.action == MotionEvent.ACTION_UP || e.action == MotionEvent.ACTION_CANCEL) v.alpha = 1f
                false
            }
        }

    private fun createVolumeSlider(
        stream: Int,
        iconRes: Int,
        vertical: Boolean = false,
        showValue: Boolean = false
    ) =
        PillSlider(this, iconRes, colorTrack, colorAccent, vertical, showValue).apply {
            max = audio.getStreamMaxVolume(stream)
            value = audio.getStreamVolume(stream)
            volumeSliders[stream] = this
            contentDescription = getString(
                when (stream) {
                    AudioManager.STREAM_RING -> R.string.notification_volume
                    AudioManager.STREAM_ALARM -> R.string.alarm_volume
                    else -> R.string.media_volume
                }
            )
            onChange = { target -> value = applyVolume(stream, target) }
        }

    private fun createRingerModeButton(): ImageView =
        actionButton(ringerModeIcon(), getString(R.string.ringer_mode)) {
            cycleRingerMode()
        }.also {
            ringerModeButton = it
            updateRingerModeButton()
        }

    private fun ringerModeIcon(): Int = when (currentRingerPreset()) {
        RingerPreset.SOUND -> R.drawable.ic_mode_sound
        RingerPreset.VIBRATE_ON_SILENT -> R.drawable.ic_mode_vibrate
        RingerPreset.SILENT_NO_VIBRATE -> R.drawable.ic_mode_silent
        RingerPreset.CALL_VIBRATE -> R.drawable.ic_mode_call_vibrate
    }

    private fun updateRingerModeButton(preset: RingerPreset = currentRingerPreset()) {
        val button = ringerModeButton ?: return
        hideModeTooltip()
        val (icon, description, backgroundColor) = when (preset) {
            RingerPreset.SOUND ->
                Triple(R.drawable.ic_mode_sound, R.string.ringer_sound, colorRingerSound)
            RingerPreset.VIBRATE_ON_SILENT ->
                Triple(R.drawable.ic_mode_vibrate, R.string.ringer_vibrate, colorRingerVibrate)
            RingerPreset.SILENT_NO_VIBRATE ->
                Triple(R.drawable.ic_mode_silent, R.string.ringer_silent, colorRingerSilent)
            RingerPreset.CALL_VIBRATE ->
                Triple(
                    R.drawable.ic_mode_call_vibrate,
                    R.string.ringer_call_vibrate,
                    colorRingerCallVibrate
                )
        }
        button.setImageDrawable(loadWhiteIcon(this, icon))
        button.contentDescription = getString(description)
        button.tooltipText = null
        button.setOnLongClickListener {
            showModeTooltip(it, getString(description))
            true
        }
        button.background = GradientDrawable().apply {
            setColor(backgroundColor)
            cornerRadius = dp(8).toFloat()
        }
    }

    private fun showModeTooltip(anchor: View, label: String) {
        hideModeTooltip()
        val tooltip = TextView(this).apply {
            text = label
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = GradientDrawable().apply {
                setColor(0xFF202124.toInt())
                cornerRadius = dp(6).toFloat()
                setStroke(dp(1), 0xFF73777B.toInt())
            }
            elevation = dp(6).toFloat()
        }
        val maxWidth = (resources.displayMetrics.widthPixels - dp(16)).coerceAtLeast(dp(120))
        tooltip.measure(
            View.MeasureSpec.makeMeasureSpec(maxWidth, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val tipWidth = tooltip.measuredWidth
        val tipHeight = tooltip.measuredHeight
        val location = IntArray(2)
        anchor.getLocationOnScreen(location)
        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        val x = (location[0] + (anchor.width - tipWidth) / 2)
            .coerceIn(0, (screenWidth - tipWidth).coerceAtLeast(0))
        val aboveY = location[1] - tipHeight - dp(8)
        val y = (if (aboveY >= 0) aboveY else location[1] + anchor.height + dp(8))
            .coerceIn(0, (screenHeight - tipHeight).coerceAtLeast(0))
        val params = WindowManager.LayoutParams(
            tipWidth,
            tipHeight,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            this.x = x
            this.y = y
        }
        try {
            wm.addView(tooltip, params)
        } catch (e: WindowManager.BadTokenException) {
            Log.w(TAG, "Could not display mode label", e)
            Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
            return
        } catch (e: SecurityException) {
            Log.w(TAG, "Could not display mode label", e)
            Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
            return
        }
        modeTooltip = tooltip
        ui.postDelayed(dismissModeTooltip, MODE_TOOLTIP_DURATION_MS)
    }

    private fun hideModeTooltip() {
        ui.removeCallbacks(dismissModeTooltip)
        modeTooltip?.let { if (it.isAttachedToWindow) wm.removeView(it) }
        modeTooltip = null
    }

    @Suppress("DEPRECATION")
    private fun cycleRingerMode() {
        val presets = RingerPreset.values()
        val currentPreset = currentRingerPreset()
        val nextPreset = presets[(currentPreset.ordinal + 1) % presets.size]
        try {
            saveNotificationVibrateSetting()
            if (audio.ringerMode == AudioManager.RINGER_MODE_NORMAL) {
                saveAudibleVolumes()
            }
            when (nextPreset) {
                RingerPreset.SOUND -> {
                    audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
                    setRingerVibrateSetting(AudioManager.VIBRATE_SETTING_OFF)
                    restoreNotificationVibrateSetting()
                    restoreAudibleVolumes()
                }
                RingerPreset.VIBRATE_ON_SILENT -> {
                    audio.setVibrateSetting(
                        AudioManager.VIBRATE_TYPE_RINGER,
                        AudioManager.VIBRATE_SETTING_ONLY_SILENT
                    )
                    setNotificationVibrateSetting(AudioManager.VIBRATE_SETTING_ONLY_SILENT)
                    audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                }
                RingerPreset.SILENT_NO_VIBRATE -> {
                    audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
                    setRingerVibrateSetting(AudioManager.VIBRATE_SETTING_OFF)
                    setNotificationVibrateSetting(AudioManager.VIBRATE_SETTING_OFF)
                    applyVolume(AudioManager.STREAM_RING, 0)
                    applyVolume(AudioManager.STREAM_NOTIFICATION, 0)
                }
                RingerPreset.CALL_VIBRATE -> {
                    audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
                    setRingerVibrateSetting(AudioManager.VIBRATE_SETTING_ON)
                    restoreNotificationVibrateSetting()
                    restoreAudibleVolumes()
                }
            }
            getSharedPreferences(PANEL_PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(PREF_RING_PRESET, nextPreset.name)
                .apply()
            updateRingerModeButton(nextPreset)
        } catch (e: SecurityException) {
            Log.w(TAG, "System blocked ringer preset change", e)
            toastOnce(getString(R.string.audio_change_failed))
        }
    }

    @Suppress("DEPRECATION")
    private fun currentRingerPreset(): RingerPreset {
        val preferences = getSharedPreferences(PANEL_PREFS_NAME, Context.MODE_PRIVATE)
        val storedPreset = preferences.getString(PREF_RING_PRESET, null)
        RingerPreset.values().firstOrNull { it.name == storedPreset }?.let { return it }

        val initialPreset = when (audio.ringerMode) {
            AudioManager.RINGER_MODE_VIBRATE -> RingerPreset.VIBRATE_ON_SILENT
            AudioManager.RINGER_MODE_SILENT -> RingerPreset.SILENT_NO_VIBRATE
            else -> when {
                audio.getStreamVolume(AudioManager.STREAM_RING) == 0 &&
                    audio.getVibrateSetting(AudioManager.VIBRATE_TYPE_RINGER) !=
                    AudioManager.VIBRATE_SETTING_ON -> RingerPreset.SILENT_NO_VIBRATE
                audio.getVibrateSetting(AudioManager.VIBRATE_TYPE_RINGER) ==
                    AudioManager.VIBRATE_SETTING_ON -> RingerPreset.CALL_VIBRATE
                else -> RingerPreset.SOUND
            }
        }
        preferences.edit().putString(PREF_RING_PRESET, initialPreset.name).apply()
        return initialPreset
    }

    @Suppress("DEPRECATION")
    private fun setRingerVibrateSetting(setting: Int) {
        audio.setVibrateSetting(AudioManager.VIBRATE_TYPE_RINGER, setting)
    }

    @Suppress("DEPRECATION")
    private fun setNotificationVibrateSetting(setting: Int) {
        audio.setVibrateSetting(AudioManager.VIBRATE_TYPE_NOTIFICATION, setting)
    }

    @Suppress("DEPRECATION")
    private fun saveNotificationVibrateSetting() {
        val preferences = getSharedPreferences(PANEL_PREFS_NAME, Context.MODE_PRIVATE)
        if (!preferences.contains(PREF_NOTIFICATION_VIBRATE_SETTING)) {
            preferences.edit()
                .putInt(
                    PREF_NOTIFICATION_VIBRATE_SETTING,
                    audio.getVibrateSetting(AudioManager.VIBRATE_TYPE_NOTIFICATION)
                )
                .apply()
        }
    }

    @Suppress("DEPRECATION")
    private fun restoreNotificationVibrateSetting() {
        val setting = getSharedPreferences(PANEL_PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(PREF_NOTIFICATION_VIBRATE_SETTING, -1)
        if (setting >= 0) setNotificationVibrateSetting(setting)
    }

    private fun saveAudibleVolumes() {
        val preferences = getSharedPreferences(PANEL_PREFS_NAME, Context.MODE_PRIVATE)
        listOf(
            AudioManager.STREAM_RING to PREF_LAST_AUDIBLE_RING_VOLUME,
            AudioManager.STREAM_NOTIFICATION to PREF_LAST_AUDIBLE_NOTIFICATION_VOLUME
        ).forEach { (stream, key) ->
            val volume = audio.getStreamVolume(stream)
            if (volume > 0) {
                preferences.edit().putInt(key, volume).apply()
            }
        }
    }

    private fun restoreAudibleVolumes() {
        restoreAudibleVolume(AudioManager.STREAM_RING, PREF_LAST_AUDIBLE_RING_VOLUME)
        restoreAudibleVolume(
            AudioManager.STREAM_NOTIFICATION,
            PREF_LAST_AUDIBLE_NOTIFICATION_VOLUME
        )
    }

    private fun restoreAudibleVolume(stream: Int, preferenceKey: String) {
        val maxVolume = audio.getStreamMaxVolume(stream)
        if (maxVolume <= 0) return
        val savedVolume = getSharedPreferences(PANEL_PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(preferenceKey, -1)
        val restoreVolume = if (savedVolume > 0) {
            savedVolume.coerceAtMost(maxVolume)
        } else {
            maxOf(1, maxVolume / 2)
        }
        val appliedVolume = applyVolume(stream, restoreVolume)
        volumeSliders[stream]?.setVolume(appliedVolume, maxVolume)
    }

    private fun setHandleSide(right: Boolean, persist: Boolean) {
        onRight = right
        if (persist) {
            getSharedPreferences(PANEL_PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(PREF_HANDLE_ON_RIGHT, right)
                .apply()
        }
        val lp = handleLp ?: return
        lp.gravity = edge or Gravity.CENTER_VERTICAL
        lp.x = dp(edgeInsetDp)
        alignHandlePill()
        try {
            handle?.let { wm.updateViewLayout(it, lp) }
        } catch (e: WindowManager.BadTokenException) {
            Log.e(TAG, "Could not move edge handle", e)
            handle = null
            handleLp = null
            retryHandle(e)
        }
    }

    private fun alignHandlePill() {
        val pill = (handle as? FrameLayout)?.getChildAt(0)
        val pillParams = pill?.layoutParams as? FrameLayout.LayoutParams
        if (pillParams != null) {
            pillParams.gravity = edge or Gravity.CENTER_VERTICAL
            pill.layoutParams = pillParams
        }
    }

    private fun registerAudioStateReceiver() {
        if (audioReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(VOLUME_CHANGED_ACTION)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(audioStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(audioStateReceiver, filter)
        }
        audioReceiverRegistered = true
    }

    private fun unregisterAudioStateReceiver() {
        if (!audioReceiverRegistered) return
        unregisterReceiver(audioStateReceiver)
        audioReceiverRegistered = false
    }

    /**
     * Sets a volume and returns what the system actually ended up with.
     * Tries setStreamVolume first, then steps like the hardware keys would.
     */
    private fun applyVolume(stream: Int, target: Int): Int {
        try {
            audio.setStreamVolume(stream, target, 0)
        } catch (e: SecurityException) {
            toastOnce(getString(R.string.volume_permission_required))
            return audio.getStreamVolume(stream)
        }
        var now = audio.getStreamVolume(stream)
        var guard = 30
        while (now != target && guard-- > 0) {
            try {
                audio.adjustStreamVolume(
                    stream,
                    if (target > now) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
                    0
                )
            } catch (e: SecurityException) {
                break
            }
            val n = audio.getStreamVolume(stream)
            if (n == now) break
            now = n
        }
        if (now != target) toastOnce("System kept volume at $now of ${audio.getStreamMaxVolume(stream)}")
        val savedVolumeKey = when (stream) {
            AudioManager.STREAM_RING -> PREF_LAST_AUDIBLE_RING_VOLUME
            AudioManager.STREAM_NOTIFICATION -> PREF_LAST_AUDIBLE_NOTIFICATION_VOLUME
            else -> null
        }
        if (savedVolumeKey != null && now > 0 &&
            audio.ringerMode != AudioManager.RINGER_MODE_SILENT
        ) {
            getSharedPreferences(PANEL_PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(savedVolumeKey, now)
                .apply()
        }
        return now
    }

    private fun toastOnce(msg: String) {
        if (warned) return
        warned = true
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun hidePanel() {
        hideModeTooltip()
        val p = panel
        panel = null
        if (p != null) {
            try { wm.removeView(p) } catch (_: Exception) {}
        }
        volumeSliders.clear()
        ringerModeButton = null
        handle?.visibility = View.VISIBLE
        handle?.alpha = IDLE_ALPHA
    }

    private fun removeAll() {
        hidePanel()
        handle?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        handle = null
        handleLp = null
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        serviceConnected = false
        ui.removeCallbacksAndMessages(null)
        unregisterAudioStateReceiver()
        if (unlockReceiverRegistered) {
            unregisterReceiver(unlockReceiver)
            unlockReceiverRegistered = false
        }
        removeAll()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        serviceConnected = false
        ui.removeCallbacksAndMessages(null)
        unregisterAudioStateReceiver()
        if (unlockReceiverRegistered) {
            unregisterReceiver(unlockReceiver)
            unlockReceiverRegistered = false
        }
        removeAll()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    private companion object {
        const val TAG = "EdgePanel"
        const val PREF_LAST_AUDIBLE_RING_VOLUME = "lastAudibleRingVolume"
        const val PREF_LAST_AUDIBLE_NOTIFICATION_VOLUME = "lastAudibleNotificationVolume"
        const val PREF_NOTIFICATION_VIBRATE_SETTING = "notificationVibrateSetting"
        const val PREF_RING_PRESET = "ringPreset"
        const val IDLE_ALPHA = 0.55f
        const val MIN_HANDLE_ALPHA = 0.1f
        const val VOLUME_CHANGED_ACTION = "android.media.VOLUME_CHANGED_ACTION"
        const val EXTRA_VOLUME_STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE"
        const val HANDLE_WATCHDOG_INTERVAL_MS = 3000L
        const val HANDLE_FAILURE_NOTICE_AFTER = 12
        const val SCREENSHOT_HIDE_DELAY_MS = 16L
        const val SCREENSHOT_RESTORE_DELAY_MS = 200L
        const val MODE_TOOLTIP_DURATION_MS = 2500L
        const val LANDSCAPE_HANDLE_PILL_HEIGHT_DP = 64
    }
}
