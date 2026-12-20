package com.fpvvision.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Минималистичный HUD в стиле FPV-монитора: уголки, прицел, шкалы, текст. */
class HudView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var cameraLabel: String = "CAM REAR"
    var fxOn: Boolean = true
    var intensityPercent: Int = 60

    private val green = Color.parseColor("#00FF66")
    private val mono = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    private val clockFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = green
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        strokeCap = Paint.Cap.SQUARE
    }
    private val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 0, 255, 102)
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = green
        style = Paint.Style.FILL
    }
    private val greenText = textPaint(green)
    private val whiteText = textPaint(Color.WHITE)

    private fun textPaint(c: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = c
        typeface = mono
        textSize = sp(13f)
        setShadowLayer(dp(2f), 0f, 0f, Color.BLACK)
    }

    private fun dp(v: Float) = v * resources.displayMetrics.density

    private fun sp(v: Float) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val m = dp(8f)
        val len = dp(26f)
        val cx = w / 2f
        val cy = h / 2f

        // уголки рамки
        corner(canvas, m, m, 1f, 1f, len)
        corner(canvas, w - m, m, -1f, 1f, len)
        corner(canvas, m, h - m, 1f, -1f, len)
        corner(canvas, w - m, h - m, -1f, -1f, len)

        // перекрестие
        val gap = dp(8f)
        val arm = dp(16f)
        canvas.drawLine(cx - gap - arm, cy, cx - gap, cy, crossPaint)
        canvas.drawLine(cx + gap, cy, cx + gap + arm, cy, crossPaint)
        canvas.drawLine(cx, cy - gap - arm, cx, cy - gap, crossPaint)
        canvas.drawLine(cx, cy + gap, cx, cy + gap + arm, crossPaint)
        canvas.drawCircle(cx, cy, dp(1.5f), dotPaint)

        // боковые шкалы
        for (k in -2..2) {
            val y = cy + k * dp(28f)
            val tl = if (k == 0) dp(18f) else dp(10f)
            canvas.drawLine(m + dp(4f), y, m + dp(4f) + tl, y, tickPaint)
            canvas.drawLine(w - m - dp(4f), y, w - m - dp(4f) - tl, y, tickPaint)
        }

        // текст: слева сверху
        val tx = m + dp(14f)
        val ty = m + dp(24f)
        greenText.textAlign = Paint.Align.LEFT
        canvas.drawText("FPV VISION", tx, ty, greenText)
        whiteText.textAlign = Paint.Align.LEFT
        canvas.drawText(cameraLabel, tx, ty + dp(18f), whiteText)

        // сверху по центру: мигающий LIVE
        val blinkOn = (SystemClock.uptimeMillis() / 600L) % 2L == 0L
        greenText.textAlign = Paint.Align.CENTER
        canvas.drawText("LIVE", cx + dp(8f), ty, greenText)
        if (blinkOn) canvas.drawCircle(cx - dp(22f), ty - dp(4f), dp(4f), dotPaint)

        // справа сверху: время и статус эффектов
        val rx = w - m - dp(14f)
        whiteText.textAlign = Paint.Align.RIGHT
        canvas.drawText(clockFormat.format(Date()), rx, ty, whiteText)
        val fxText = if (fxOn) "FX ON  $intensityPercent%" else "FX OFF"
        val fxPaint = if (fxOn) greenText else whiteText
        fxPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText(fxText, rx, ty + dp(18f), fxPaint)

        postInvalidateDelayed(500)
    }

    private fun corner(c: Canvas, x: Float, y: Float, dx: Float, dy: Float, len: Float) {
        c.drawLine(x, y, x + dx * len, y, linePaint)
        c.drawLine(x, y, x, y + dy * len, linePaint)
    }
}
