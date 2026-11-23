package dev.inori.edgepanel

import android.app.Activity
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private val pageColor = 0xFFF5F6F8.toInt()
    private val textColor = 0xFF20252B.toInt()
    private val mutedColor = 0xFF747D86.toInt()
    private val accentColor = 0xFF11A879.toInt()
    private lateinit var accessibilityStatus: TextView
    private lateinit var notificationStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = pageColor
        window.navigationBarColor = pageColor

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(30), dp(24), dp(24))
        }
        content.addView(text(getString(R.string.app_name), 30f, textColor, true))

        accessibilityStatus = statusView()
        content.addView(settingRow(
            R.string.accessibility_title,
            R.string.accessibility_summary,
            accessibilityStatus
        ) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }, topMargin(26))

        content.addView(divider(), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(1)
        ).apply {
            topMargin = dp(2)
        })

        notificationStatus = statusView()
        content.addView(settingRow(
            R.string.notification_title,
            R.string.notification_summary,
            notificationStatus
        ) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        }, topMargin(2))

        val tablet = resources.configuration.smallestScreenWidthDp >= 600
        val scrollWidth = if (tablet) {
            minOf(dp(520), resources.displayMetrics.widthPixels - dp(40))
        } else {
            ViewGroup.LayoutParams.MATCH_PARENT
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(content, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(pageColor)
            addView(scroll, FrameLayout.LayoutParams(
                scrollWidth,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            ))
        })
    }

    override fun onResume() {
        super.onResume()
        if (::accessibilityStatus.isInitialized) refreshStatus()
    }

    private fun refreshStatus() {
        val enabledServices = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty().split(':')
        val serviceName = ComponentName(this, PanelService::class.java).flattenToString()
        setStatus(accessibilityStatus, serviceName in enabledServices)

        val notificationManager = getSystemService(NotificationManager::class.java)
        setStatus(notificationStatus, notificationManager.isNotificationPolicyAccessGranted)
    }

    private fun settingRow(
        title: Int,
        summary: Int,
        status: TextView,
        onClick: () -> Unit
    ) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(18), 0, dp(18))
        background = RippleDrawable(
            ColorStateList.valueOf(0x1F11A879),
            ColorDrawable(Color.TRANSPARENT),
            null
        )
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }

        val copy = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(getString(title), 17f, textColor, true))
            addView(text(getString(summary), 13f, mutedColor), topMargin(4))
            addView(status, topMargin(8))
        }
        addView(copy, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(text("›", 26f, mutedColor).apply {
            gravity = Gravity.CENTER
            contentDescription = getString(R.string.open_settings)
        }, LinearLayout.LayoutParams(dp(32), dp(44)))
    }

    private fun divider() = View(this).apply {
        setBackgroundColor(0xFFE5E8EB.toInt())
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun statusView() = TextView(this).apply {
        textSize = 12f
    }

    private fun setStatus(view: TextView, enabled: Boolean) {
        view.setText(if (enabled) R.string.status_enabled else R.string.status_not_enabled)
        view.setTextColor(if (enabled) accentColor else 0xFF9A6A20.toInt())
    }

    private fun topMargin(valueDp: Int) =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dp(valueDp)
        }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
