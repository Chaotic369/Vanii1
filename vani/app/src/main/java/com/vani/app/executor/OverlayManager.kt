package com.vani.app.executor

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.vani.app.VaniApp

/**
 * Floating status pill (with Stop) and recorder bubble. Uses TYPE_ACCESSIBILITY_OVERLAY while the accessibility
 * service is connected (no overlay permission needed); otherwise TYPE_APPLICATION_OVERLAY if "Display over other apps" is granted.
 */
class OverlayManager(private val ctx: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var svc: VaniAccessibilityService? = null
    private var pill: View? = null
    private var bubble: View? = null
    private var floatBtn: View? = null
    private val accent = Color.parseColor("#b3202b")

    fun attach(s: VaniAccessibilityService) { svc = s }
    fun detach() { main.post { hideAll(); svc = null } }

    private fun wm(): WindowManager? = (svc ?: ctx).getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    private fun canDraw() = svc != null || Settings.canDrawOverlays(ctx)
    private fun lp(gravity: Int, y: Int) = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        if (svc != null) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT
    ).apply { this.gravity = gravity; this.y = y }

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()
    private fun chip(text: String, bg: Int = accent) = TextView(svc ?: ctx).apply {
        this.text = text; setTextColor(Color.WHITE); textSize = 13f; setPadding(dp(14), dp(8), dp(14), dp(8))
        background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(bg) }
    }

    /** Pass null to hide. Shows text and a Stop control that aborts the running action immediately. */
    fun showPill(text: String?) = main.post {
        pill?.let { runCatching { wm()?.removeView(it) } }; pill = null
        if (text == null || !canDraw()) return@post
        val row = LinearLayout(svc ?: ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply { cornerRadius = dp(26).toFloat(); setColor(Color.parseColor("#E6101010")) }
            setPadding(dp(6), dp(4), dp(6), dp(4))
            addView(TextView(context).apply { this.text = text.take(40); setTextColor(Color.WHITE); textSize = 13f; setPadding(dp(12), 0, dp(10), 0) })
            addView(chip("Stop").apply { setOnClickListener { VaniApp.get(ctx).controller.stop() } })
        }
        runCatching { wm()?.addView(row, lp(Gravity.TOP or Gravity.CENTER_HORIZONTAL, dp(48))); pill = row }
    }

    /** Recorder bubble: draggable, tap to finish recording. */
    fun showRecorder(onStop: () -> Unit, countText: () -> String) = main.post {
        bubble?.let { runCatching { wm()?.removeView(it) } }
        if (!canDraw()) return@post
        val v = chip("● ${countText()} · tap to stop")
        val p = lp(Gravity.TOP or Gravity.END, dp(120)).apply { x = dp(12) }
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = p.x; oy = p.y; moved = false }
                MotionEvent.ACTION_MOVE -> { val dx = (e.rawX - sx).toInt(); val dy = (e.rawY - sy).toInt(); if (kotlin.math.abs(dx) + kotlin.math.abs(dy) > 12) moved = true
                    p.x = ox - dx; p.y = oy + dy; wm()?.updateViewLayout(v, p) }
                MotionEvent.ACTION_UP -> if (!moved) onStop()
            }; true
        }
        runCatching { wm()?.addView(v, p); bubble = v }
    }
    fun updateRecorder(text: String) = main.post { (bubble as? TextView)?.text = "● $text · tap to stop" }
    fun hideRecorder() = main.post { bubble?.let { runCatching { wm()?.removeView(it) } }; bubble = null }

    /** Persistent floating mic button trigger. */
    fun showFloatingButton(on: Boolean) = main.post {
        floatBtn?.let { runCatching { wm()?.removeView(it) } }; floatBtn = null
        if (!on || !canDraw()) return@post
        val v = chip("🎙")
        val p = lp(Gravity.CENTER_VERTICAL or Gravity.END, 0)
        v.setOnClickListener { VaniApp.get(ctx).controller.startListening("Floating button") }
        runCatching { wm()?.addView(v, p); floatBtn = v }
    }
    fun hideAll() { pill?.let { runCatching { wm()?.removeView(it) } }; bubble?.let { runCatching { wm()?.removeView(it) } }; floatBtn?.let { runCatching { wm()?.removeView(it) } }; pill = null; bubble = null; floatBtn = null }
}
