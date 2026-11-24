package dev.inori.edgepanel

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Build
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

/**
 * One service does everything: a small edge handle, a compact panel, and the actions.
 * The panel only exists while it is open, so idle RAM stays minimal.
 */
class PanelService : AccessibilityService() {

    // ---- tweak these ----
    private val onRight = true            // false = left edge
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
    private var warned = false
    private var serviceConnected = false
    private var handleRetryCount = 0
    private var unlockReceiverRegistered = false

    private val edge get() = if (onRight) Gravity.END else Gravity.START
    private val sign get() = if (onRight) 1 else -1
    private fun dp(v: Int) = (v * density).toInt()

    override fun onServiceConnected() {
        serviceConnected = true
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        density = resources.displayMetrics.density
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
        if (++handleRetryCount > MAX_HANDLE_RETRIES) {
            Toast.makeText(this, R.string.handle_attach_failed, Toast.LENGTH_LONG).show()
            return
        }
        ui.postDelayed({ addHandleWithRetry() }, HANDLE_RETRY_DELAY_MS)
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
            ui.postDelayed({ addHandleWithRetry() }, HANDLE_RETRY_DELAY_MS)
        }
        if (panel != null) hidePanel()
    }

    // ---------------------------------------------------------------- handle

    private fun addHandle() {
        val prefs = getSharedPreferences("panel", Context.MODE_PRIVATE)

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
    }

    /** Tap or swipe inward = open. Long-press then drag = move the handle up/down. */
    private fun attachHandleTouch(v: View, lp: WindowManager.LayoutParams) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startOffset = 0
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

        val buttons = listOf(
            Triple(R.drawable.ic_screenshot, "Screenshot") {
                beginScreenshot()
            },
            Triple(R.drawable.ic_power, getString(R.string.boot_menu)) {
                hidePanel()
                ui.postDelayed({ performGlobalAction(GLOBAL_ACTION_POWER_DIALOG) }, 150)
            },
            Triple(R.drawable.ic_lock, "Lock screen") {
                hidePanel()
                performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            }
        )

        if (portrait) {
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
                dp(26), dp(20), Gravity.TOP or Gravity.CENTER_HORIZONTAL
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
            }
            for (button in buttons) {
                actionColumn.addView(actionButton(button.first, button.second, button.third),
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, dp(26)
                    ).apply { bottomMargin = dp(2) })
            }
            root.addView(actionColumn)
        } else {
            val mainVolumeRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            mainVolumeRow.addView(createVolumeSlider(
                AudioManager.STREAM_MUSIC,
                R.drawable.ic_media
            ), LinearLayout.LayoutParams(0, dp(24), 1f))
            mainVolumeRow.addView(expandButton, LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                marginStart = dp(3)
            })
            root.addView(mainVolumeRow, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(24)
            ).apply { bottomMargin = dp(2) })
            root.addView(expandedVolumes)

            val actionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for ((i, button) in buttons.withIndex()) {
                actionRow.addView(actionButton(button.first, button.second, button.third),
                LinearLayout.LayoutParams(0, dp(28), 1f).apply {
                    if (i < buttons.size - 1) marginEnd = dp(2)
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
        vertical: Boolean = false
    ) =
        PillSlider(this, iconRes, colorTrack, colorAccent, vertical).apply {
            max = audio.getStreamMaxVolume(stream)
            value = audio.getStreamVolume(stream)
            contentDescription = getString(
                when (stream) {
                    AudioManager.STREAM_RING -> R.string.notification_volume
                    AudioManager.STREAM_ALARM -> R.string.alarm_volume
                    else -> R.string.media_volume
                }
            )
            onChange = { target -> value = applyVolume(stream, target) }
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
        return now
    }

    private fun toastOnce(msg: String) {
        if (warned) return
        warned = true
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun hidePanel() {
        val p = panel
        panel = null
        if (p != null) {
            try { wm.removeView(p) } catch (_: Exception) {}
        }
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
        const val IDLE_ALPHA = 0.55f
        const val HANDLE_RETRY_DELAY_MS = 750L
        const val MAX_HANDLE_RETRIES = 12
        const val SCREENSHOT_HIDE_DELAY_MS = 32L
        const val SCREENSHOT_RESTORE_DELAY_MS = 320L
        const val LANDSCAPE_HANDLE_PILL_HEIGHT_DP = 64
    }
}
