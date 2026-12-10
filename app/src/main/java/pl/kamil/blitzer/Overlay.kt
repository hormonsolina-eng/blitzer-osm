package pl.kamil.blitzer

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Mały pionowy prostokąt wyświetlany nad innymi aplikacjami (np. nad TirNavi).
 * Szary = spokój (pokazuje prędkość). Przy fotoradarze miga na czerwono i pokazuje ograniczenie.
 * Stuknięcie = dodaj fotoradar. Przytrzymaj i przesuń = zmiana miejsca.
 */
class Overlay(private val ctx: Context, private val onTap: () -> Unit) {

    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val density = ctx.resources.displayMetrics.density
    private var view: TextView? = null
    private var params: WindowManager.LayoutParams? = null
    private var alert = false
    private var blinkOn = false
    private var flashUntil = 0L

    private val GRAY = Color.argb(215, 90, 96, 104)
    private val RED = Color.argb(240, 229, 57, 53)
    private val DARK_RED = Color.argb(240, 120, 20, 20)
    private val GREEN = Color.argb(240, 67, 160, 71)

    private fun dp(v: Int) = (v * density).roundToInt()

    private fun bg(color: Int): GradientDrawable {
        val d = GradientDrawable()
        d.setColor(color)
        d.cornerRadius = dp(14).toFloat()
        d.setStroke(dp(2), Color.argb(180, 255, 255, 255))
        return d
    }

    val isShown: Boolean get() = view != null

    fun show() {
        if (view != null || !Settings.canDrawOverlays(ctx)) return
        val sp = ctx.getSharedPreferences("blitzer", Context.MODE_PRIVATE)
        val tv = TextView(ctx)
        tv.gravity = Gravity.CENTER
        tv.setTextColor(Color.WHITE)
        tv.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        tv.textSize = 17f
        tv.text = "📷"
        tv.background = bg(GRAY)

        val lp = WindowManager.LayoutParams(
            dp(58), dp(108),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        val screenW = ctx.resources.displayMetrics.widthPixels
        lp.x = sp.getInt("ovX", screenW - dp(58) - dp(6))
        lp.y = sp.getInt("ovY", dp(260))

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        tv.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = lp.x; startY = lp.y
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!dragging && (abs(dx) > dp(12) || abs(dy) > dp(12))) dragging = true
                    if (dragging) {
                        lp.x = startX + dx.toInt()
                        lp.y = startY + dy.toInt()
                        try { wm.updateViewLayout(tv, lp) } catch (_: Exception) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        sp.edit().putInt("ovX", lp.x).putInt("ovY", lp.y).apply()
                    } else {
                        flashUntil = System.currentTimeMillis() + 1200
                        tv.background = bg(GREEN)
                        tv.text = "✓\n+"
                        onTap()
                    }
                    true
                }
                else -> false
            }
        }
        try {
            wm.addView(tv, lp)
            view = tv
            params = lp
            handler.post(blink)
        } catch (_: Exception) {
        }
    }

    fun hide() {
        handler.removeCallbacks(blink)
        view?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        view = null
    }

    private var speedText = "📷"
    private var alertText = "!"

    /** speed – Twoja prędkość; alertLimit – ograniczenie przy fotoradarze (null = brak alarmu). */
    fun update(speedKmh: Int, alertActive: Boolean, alertLimit: Int?) {
        alert = alertActive
        speedText = "$speedKmh\nkm/h"
        alertText = "📷\n" + (alertLimit?.toString() ?: "!")
        refresh()
    }

    private fun refresh() {
        val v = view ?: return
        if (System.currentTimeMillis() < flashUntil) return
        if (alert) {
            v.text = alertText
            v.textSize = 22f
            v.background = bg(if (blinkOn) RED else DARK_RED)
        } else {
            v.text = speedText
            v.textSize = 17f
            v.background = bg(GRAY)
        }
    }

    private val blink = object : Runnable {
        override fun run() {
            blinkOn = !blinkOn
            refresh()
            handler.postDelayed(this, 400)
        }
    }
}
