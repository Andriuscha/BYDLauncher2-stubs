package com.ar.bydlauncher.ui.climate

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.View
import kotlin.math.min

/**
 * Кнопка управления обогревом/вентиляцией сидений с отрисовкой на Canvas.
 */
class SeatHeatButton @JvmOverloads constructor(
    context: Context,
    private val name: String = "",
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var level: Int = 0
        set(v) { if (field != v) { field = v; invalidate() } }

    private val d = resources.displayMetrics.density
    private val rect = RectF()
    private val body = RectF()
    private val path = Path()
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val seat = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wave = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val nameP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD)
        textAlign = Paint.Align.CENTER; letterSpacing = 0.06f
    }
    private val levelP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD)
        textAlign = Paint.Align.CENTER; letterSpacing = 0.05f
    }

    init {
        isClickable = true
        isFocusable = true
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun performClick(): Boolean {
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        return super.performClick()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val active = level > 0
        val heat = if (level == 2) ClimatePalette.HEAT_HIGH else ClimatePalette.HEAT_LOW

        val pad = 1.5f * d
        val r = 16f * d
        rect.set(pad, pad, w - pad, h - pad)
        bg.color = if (active) ClimatePalette.TILE_ON else ClimatePalette.TILE_OFF
        c.drawRoundRect(rect, r, r, bg)
        if (isPressed) {
            bg.color = ClimatePalette.PRESS
            c.drawRoundRect(rect, r, r, bg)
        }
        stroke.color = if (active) ClimatePalette.STROKE_ON else ClimatePalette.STROKE
        stroke.strokeWidth = (if (active) 1.5f else 1f) * d
        c.drawRoundRect(rect, r, r, stroke)

        drawSeat(c, w / 2f, h * 0.36f, min(w * 0.56f, h * 0.44f), heat)

        val maxW = rect.width() - 10f * d
        nameP.textSize = fit(name, nameP, spPx(10f), spPx(6.5f), maxW)
        nameP.color = if (active) ClimatePalette.TEXT else ClimatePalette.TEXT_DIM
        val yName = h * 0.71f
        c.drawText(name, w / 2f, yName, nameP)

        val levelText = when (level) { 1 -> "СЛАБО"; 2 -> "СИЛЬНО"; else -> "ВЫКЛ" }
        levelP.textSize = fit(levelText, levelP, spPx(13f), spPx(7f), maxW)
        levelP.color = if (active) ClimatePalette.GREEN_TEXT else ClimatePalette.ICON_OFF
        c.drawText(levelText, w / 2f, yName + levelP.textSize * 1.45f, levelP)
    }

    private fun fit(text: String, p: Paint, start: Float, min: Float, maxW: Float): Float {
        var size = start
        p.textSize = size
        while (size > min && p.measureText(text) > maxW) {
            size -= 0.5f * d
            p.textSize = size
        }
        return size
    }

    private fun drawSeat(c: Canvas, cx: Float, cy: Float, s: Float, heat: Int) {
        val l = cx - s / 2f
        val t = cy - s / 2f
        seat.color = if (level > 0) ClimatePalette.TEXT else ClimatePalette.ICON_OFF
        body.set(l + 0.10f * s, t + 0.64f * s, l + 0.90f * s, t + 0.82f * s)
        c.drawRoundRect(body, 0.09f * s, 0.09f * s, seat)
        c.save()
        c.rotate(-9f, l + 0.22f * s, t + 0.74f * s)
        body.set(l + 0.10f * s, t + 0.20f * s, l + 0.34f * s, t + 0.74f * s)
        c.drawRoundRect(body, 0.09f * s, 0.09f * s, seat)
        body.set(l + 0.11f * s, t + 0.04f * s, l + 0.33f * s, t + 0.15f * s)
        c.drawRoundRect(body, 0.05f * s, 0.05f * s, seat)
        c.restore()
        val lit = when (level) { 1 -> 2; 2 -> 3; else -> 0 }
        wave.strokeWidth = 0.055f * s
        for (i in 0 until 3) {
            val x = l + (0.50f + i * 0.16f) * s
            wave.color = if (i < lit) heat else 0x33FFFFFF
            path.reset()
            path.moveTo(x, t + 0.56f * s)
            path.cubicTo(x - 0.07f * s, t + 0.46f * s, x + 0.07f * s, t + 0.38f * s, x, t + 0.28f * s)
            path.cubicTo(x - 0.07f * s, t + 0.20f * s, x + 0.05f * s, t + 0.14f * s, x, t + 0.08f * s)
            c.drawPath(path, wave)
        }
    }
}