package expo.modules.twowayaudio

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/**
 * Floating Mute and Hang up buttons shown over other apps while a voice call runs and the app is not visible. It can be
 * dragged out of the way but not swiped away. Needs "Display over other apps"; without it only the notification shows.
 */
internal class VoiceCallOverlay(
    private val context: Context,
    private val onToggleMute: () -> Unit,
    private val onHangUp: () -> Unit,
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var root: LinearLayout? = null
    private var muteButton: TextView? = null
    private var x = 0
    private var y = dp(120)

    fun show(muted: Boolean) {
        if (root != null || !canShow(context)) return
        val mute = button(Color.rgb(68, 70, 70), onToggleMute)
        val hangUp = button(Color.rgb(218, 38, 38), onHangUp).apply { text = "Hang up" }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = rounded(Color.rgb(32, 33, 33))
            addView(mute)
            addView(hangUp, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).also {
            it.gravity = Gravity.TOP or Gravity.END
            it.x = x
            it.y = y
        }
        listOf<View>(panel, mute, hangUp).forEach { makeDraggable(it, panel, params) }
        try {
            windowManager.addView(panel, params)
        } catch (e: Exception) {
            Log.e("VoiceCallOverlay", "Could not show the floating voice controls", e)
            return
        }
        root = panel
        muteButton = mute
        setMuted(muted)
    }

    fun setMuted(muted: Boolean) {
        muteButton?.text = if (muted) "Unmute" else "Mute"
        muteButton?.background = rounded(if (muted) Color.rgb(180, 120, 20) else Color.rgb(68, 70, 70))
    }

    fun hide() {
        root?.let { windowManager.removeView(it) }
        root = null
        muteButton = null
    }

    private fun button(color: Int, action: () -> Unit) = TextView(context).apply {
        setTextColor(Color.WHITE)
        textSize = 15f
        gravity = Gravity.CENTER
        minWidth = dp(88)
        minHeight = dp(48)
        setPadding(dp(16), 0, dp(16), 0)
        background = rounded(color)
        isClickable = true
        setOnClickListener { action() }
    }

    private fun makeDraggable(view: View, panel: View, params: WindowManager.LayoutParams) {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        view.setOnTouchListener { touched, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    dragging = dragging || abs(dx) > slop || abs(dy) > slop
                    if (dragging) {
                        // Gravity is END, so x grows towards the left.
                        x = (startX - dx.toInt()).coerceAtLeast(0)
                        y = (startY + dy.toInt()).coerceAtLeast(0)
                        params.x = x
                        params.y = y
                        windowManager.updateViewLayout(panel, params)
                    }
                }
                MotionEvent.ACTION_UP -> if (!dragging) touched.performClick()
            }
            true
        }
    }

    private fun rounded(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(28).toFloat()
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    companion object {
        fun canShow(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
    }
}
