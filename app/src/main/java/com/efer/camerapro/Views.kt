package com.efer.camerapro

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.ln
import kotlin.math.roundToInt

private fun View.dp(v: Float) = v * resources.displayMetrics.density

/** Barra vertical de EV (brillo general). Doble toque = 0. */
class VSlider(ctx: Context) : View(ctx) {
    var min = -3f
    var max = 3f
    var value = 0f
    var onChange: ((Float) -> Unit)? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private var lastDown = 0L

    private fun top() = dp(34f)
    private fun bot() = height - dp(14f)
    private fun yFor(v: Float) = bot() - (v - min) / (max - min) * (bot() - top())

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        p.style = Paint.Style.STROKE
        p.color = 0x88FFFFFF.toInt(); p.strokeWidth = dp(3f)
        c.drawLine(cx, top(), cx, bot(), p)
        p.strokeWidth = dp(2f)
        val y0 = yFor(0f)
        c.drawLine(cx - dp(9f), y0, cx + dp(9f), y0, p)
        p.style = Paint.Style.FILL
        p.color = Color.rgb(255, 193, 7)
        c.drawCircle(cx, yFor(value), dp(10f), p)
        p.color = Color.WHITE; p.textSize = dp(12f); p.textAlign = Paint.Align.CENTER
        p.setShadowLayer(3f, 0f, 0f, Color.BLACK)
        c.drawText("EV %+.1f".format(value), cx, dp(18f), p)
        p.clearShadowLayer()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val now = System.currentTimeMillis()
                if (now - lastDown < 300) { set(0f); lastDown = 0; return true }
                lastDown = now
                parent?.requestDisallowInterceptTouchEvent(true)
                fromY(e.y)
            }
            MotionEvent.ACTION_MOVE -> fromY(e.y)
        }
        return true
    }

    private fun fromY(y: Float) {
        val v = min + (bot() - y) / (bot() - top()) * (max - min)
        set(((v * 10).roundToInt() / 10f).coerceIn(min, max))
    }

    fun set(v: Float) {
        if (v == value) return
        value = v; invalidate(); onChange?.invoke(v)
    }
}

class RecordButton(ctx: Context) : View(ctx) {
    var recording = false; set(v) { field = v; invalidate() }
    var video = true; set(v) { field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f; val r = minOf(width, height) / 2f - dp(3f)
        p.style = Paint.Style.STROKE; p.strokeWidth = dp(4f); p.color = Color.WHITE
        c.drawCircle(cx, cy, r, p)
        p.style = Paint.Style.FILL
        if (recording) {
            p.color = Color.rgb(230, 40, 40)
            val s = r * 0.45f
            c.drawRoundRect(RectF(cx - s, cy - s, cx + s, cy + s), dp(5f), dp(5f), p)
        } else {
            p.color = if (video) Color.rgb(230, 40, 40) else Color.WHITE
            c.drawCircle(cx, cy, r * 0.78f, p)
        }
    }
}

class HistView(ctx: Context) : View(ctx) {
    private val bins = FloatArray(64)
    private var ceiling = 235
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    fun set(h: IntArray, ceil: Int) {
        var mx = 1f
        for (i in 0 until 64) {
            val s = h[i * 4] + h[i * 4 + 1] + h[i * 4 + 2] + h[i * 4 + 3]
            bins[i] = ln(1f + s); if (bins[i] > mx) mx = bins[i]
        }
        for (i in 0 until 64) bins[i] /= mx
        ceiling = ceil; invalidate()
    }
    override fun onDraw(c: Canvas) {
        c.drawColor(0x66000000)
        val bw = width / 64f
        p.color = 0xDDFFFFFF.toInt()
        for (i in 0 until 64) c.drawRect(i * bw, height * (1 - bins[i]), (i + 1) * bw - 1, height.toFloat(), p)
        p.color = Color.rgb(255, 80, 80)
        val x = ceiling / 255f * width
        c.drawRect(x - 1, 0f, x + 1, height.toFloat(), p)
    }
}
