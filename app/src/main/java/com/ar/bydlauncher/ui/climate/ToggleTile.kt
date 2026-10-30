package com.ar.bydlauncher.ui.climate

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.View
import com.ar.bydlauncher.R
import kotlin.math.min

enum class TileIcon {
    DEFROST_REAR, DEFROST_FRONT, RECIRC, AC, ECO, COMFORT,
    AIR_WINDSHIELD, AIR_FACE, AIR_FEET
}

/**
 * Плитка-переключатель климатических функций и направлений обдува.
 */
class ToggleTile @JvmOverloads constructor(
    context: Context,
    icon: TileIcon = TileIcon.AC,
    private val label: String = "",
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var icon: TileIcon = icon
        set(v) { if (field != v) { field = v; invalidate() } }
    var active: Boolean = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var iconTint: Int? = null
        set(v) { if (field != v) { field = v; invalidate() } }
    var valueLabel: String? = null
        set(v) { if (field != v) { field = v; invalidate() } }
    var valueColor: Int = ClimatePalette.TEXT
        set(v) { if (field != v) { field = v; invalidate() } }

    private val d = resources.displayMetrics.density
    private val rect = RectF()
    private val path = Path()
    private val tmp = RectF()
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val ip = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.CENTER; letterSpacing = 0.03f
    }
    private val valueP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.CENTER; letterSpacing = 0.04f
    }
    private val recircDrawable = context.getDrawable(R.drawable.ic_recirculation)?.mutate()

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
        val on = active

        val pad = 1.5f * d
        val r = 16f * d
        rect.set(pad, pad, w - pad, h - pad)
        bg.color = if (on) ClimatePalette.TILE_ON else ClimatePalette.TILE_OFF
        c.drawRoundRect(rect, r, r, bg)
        if (isPressed) {
            bg.color = ClimatePalette.PRESS
            c.drawRoundRect(rect, r, r, bg)
        }
        stroke.color = if (on) ClimatePalette.STROKE_ON else ClimatePalette.STROKE
        stroke.strokeWidth = (if (on) 1.5f else 1f) * d
        c.drawRoundRect(rect, r, r, stroke)

        val maxW = rect.width() - 8f * d
        val lines = label.split('\n')
        val labelSize = fitLines(lines, text, spPx(9.5f), spPx(6.5f), maxW)
        text.textSize = labelSize
        val value = valueLabel
        val valueSize = if (value != null) fitLines(listOf(value), valueP, spPx(12.5f), spPx(7f), maxW) else 0f
        valueP.textSize = valueSize

        val boost = if (icon == TileIcon.AIR_WINDSHIELD || icon == TileIcon.AIR_FACE || icon == TileIcon.AIR_FEET) 1.6f else 1f
        val iconS = (min(w * 0.30f, h * 0.30f) * boost).coerceAtLeast(16f * d)
        val gap = 7f * d
        val labelH = lines.size * labelSize * 1.2f
        val valueH = if (value != null) valueSize * 1.45f else 0f
        val block = iconS + gap + labelH + valueH
        val top = ((h - block) / 2f).coerceAtLeast(rect.top + 8f * d)

        drawIcon(c, w / 2f, top + iconS / 2f, iconS, iconTint ?: if (on) ClimatePalette.TEXT else ClimatePalette.ICON_OFF)

        text.color = if (on) ClimatePalette.TEXT else ClimatePalette.ICON_OFF
        var y = top + iconS + gap + labelSize
        for (line in lines) {
            c.drawText(line, w / 2f, y, text)
            y += labelSize * 1.2f
        }
        if (value != null) {
            valueP.color = valueColor
            c.drawText(value, w / 2f, y + valueSize * 0.25f, valueP)
        }
    }

    private fun fitLines(lines: List<String>, p: Paint, start: Float, min: Float, maxW: Float): Float {
        var size = start
        p.textSize = size
        while (size > min && lines.any { p.measureText(it) > maxW }) {
            size -= 0.5f * d
            p.textSize = size
        }
        return size
    }

    private fun strokeStyle(widthS: Float, colorInt: Int) {
        ip.style = Paint.Style.STROKE
        ip.strokeWidth = widthS
        ip.strokeCap = Paint.Cap.ROUND
        ip.strokeJoin = Paint.Join.ROUND
        ip.color = colorInt
    }

    private fun waves(c: Canvas, l: Float, t: Float, s: Float, x0: Float, y0: Float, y1: Float) {
        for (i in 0 until 3) {
            val x = l + (x0 + i * 0.16f) * s
            path.reset()
            path.moveTo(x, t + y0 * s)
            path.cubicTo(x - 0.08f * s, t + (y0 - 0.10f) * s, x + 0.08f * s, t + (y0 - 0.20f) * s, x, t + (y0 - 0.30f) * s)
            path.cubicTo(x - 0.06f * s, t + (y0 - 0.36f) * s, x + 0.04f * s, t + (y0 - 0.40f) * s, x, t + y1 * s)
            c.drawPath(path, ip)
        }
    }

    private fun body(l: Float, t: Float, r: Float, b: Float, rad: Float, c: Canvas) {
        tmp.set(l, t, r, b)
        c.drawRoundRect(tmp, rad, rad, ip)
    }

    private fun drawAirIcon(c: Canvas, l: Float, t: Float, s: Float, color: Int, zone: Int) {
        val dim = ((((color ushr 24) * 0.24f).toInt()) shl 24) or (color and 0x00FFFFFF)
        val rail = ((((color ushr 24) * 0.55f).toInt()) shl 24) or (color and 0x00FFFFFF)

        ip.style = Paint.Style.FILL
        ip.color = color
        c.save()
        c.rotate(-10f, l + 0.30f * s, t + 0.80f * s)
        tmp.set(l + 0.16f * s, t + 0.06f * s, l + 0.36f * s, t + 0.17f * s)
        c.drawRoundRect(tmp, 0.05f * s, 0.05f * s, ip)
        tmp.set(l + 0.15f * s, t + 0.215f * s, l + 0.38f * s, t + 0.80f * s)
        c.drawRoundRect(tmp, 0.085f * s, 0.085f * s, ip)
        c.restore()
        tmp.set(l + 0.19f * s, t + 0.70f * s, l + 0.65f * s, t + 0.855f * s)
        c.drawRoundRect(tmp, 0.075f * s, 0.075f * s, ip)
        strokeStyle(0.04f * s, rail)
        c.drawLine(l + 0.25f * s, t + 0.935f * s, l + 0.59f * s, t + 0.935f * s, ip)

        val flows = arrayOf(
            floatArrayOf(0.97f, 0.13f, 0.50f, 0.055f, 0f), floatArrayOf(0.88f, 0.27f, 0.50f, 0.055f, 0f),
            floatArrayOf(0.97f, 0.41f, 0.50f, 0.055f, 1f), floatArrayOf(0.88f, 0.55f, 0.50f, 0.055f, 1f),
            floatArrayOf(0.97f, 0.66f, 0.72f, 0.040f, 2f), floatArrayOf(0.90f, 0.78f, 0.72f, 0.040f, 2f)
        )
        for (pass in 0..1) {
            for (f in flows) {
                val isActive = f[4].toInt() == zone
                if (isActive != (pass == 1)) continue
                strokeStyle(0.042f * s, if (isActive) color else dim)
                val x0 = l + f[0] * s; val x1 = l + f[2] * s; val y = t + f[1] * s
                val dx = x1 - x0; val a = f[3] * s
                path.reset()
                path.moveTo(x0, y)
                path.cubicTo(x0 + dx * 0.30f, y - a, x0 + dx * 0.70f, y + a, x1, y)
                c.drawPath(path, ip)
            }
        }
    }

    private fun drawIcon(c: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        val l = cx - s / 2f
        val t = cy - s / 2f
        when (icon) {
            TileIcon.DEFROST_REAR -> {
                strokeStyle(0.08f * s, color)
                body(l + 0.16f * s, t + 0.16f * s, l + 0.84f * s, t + 0.80f * s, 0.12f * s, c)
                body(l + 0.00f * s, t + 0.40f * s, l + 0.10f * s, t + 0.58f * s, 0.04f * s, c)
                body(l + 0.90f * s, t + 0.40f * s, l + 1.00f * s, t + 0.58f * s, 0.04f * s, c)
                waves(c, l, t, s, 0.34f, 0.70f, 0.30f)
            }
            TileIcon.DEFROST_FRONT -> {
                strokeStyle(0.08f * s, color)
                path.reset()
                path.moveTo(l + 0.04f * s, t + 0.84f * s)
                path.lineTo(l + 0.20f * s, t + 0.14f * s)
                path.lineTo(l + 0.80f * s, t + 0.14f * s)
                path.lineTo(l + 0.96f * s, t + 0.84f * s)
                path.close()
                c.drawPath(path, ip)
                waves(c, l, t, s, 0.34f, 0.72f, 0.26f)
            }
            TileIcon.RECIRC -> {
                val dr = recircDrawable
                if (dr != null) {
                    dr.setTint(color)
                    val half = (s * 0.62f).toInt()
                    dr.setBounds((cx - half).toInt(), (cy - half).toInt(), (cx + half).toInt(), (cy + half).toInt())
                    dr.draw(c)
                }
            }
            TileIcon.AC -> {
                ip.style = Paint.Style.FILL
                ip.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                ip.textAlign = Paint.Align.CENTER
                ip.color = color
                ip.textSize = s * 0.85f
                c.drawText("A/C", cx, cy + ip.textSize * 0.35f, ip)
            }
            TileIcon.ECO -> {
                strokeStyle(0.08f * s, color)
                path.reset()
                path.moveTo(l + 0.14f * s, t + 0.86f * s)
                path.cubicTo(l + 0.06f * s, t + 0.44f * s, l + 0.40f * s, t + 0.10f * s, l + 0.90f * s, t + 0.12f * s)
                path.cubicTo(l + 0.94f * s, t + 0.58f * s, l + 0.62f * s, t + 0.92f * s, l + 0.14f * s, t + 0.86f * s)
                path.close()
                c.drawPath(path, ip)
                path.reset()
                path.moveTo(l + 0.14f * s, t + 0.86f * s)
                path.lineTo(l + 0.62f * s, t + 0.38f * s)
                c.drawPath(path, ip)
            }
            TileIcon.AIR_WINDSHIELD -> drawAirIcon(c, l, t, s, color, 0)
            TileIcon.AIR_FACE -> drawAirIcon(c, l, t, s, color, 1)
            TileIcon.AIR_FEET -> drawAirIcon(c, l, t, s, color, 2)
            TileIcon.COMFORT -> {
                strokeStyle(0.08f * s, color)
                path.reset()
                path.moveTo(l + 0.50f * s, t + 0.04f * s)
                path.quadTo(l + 0.56f * s, t + 0.44f * s, l + 0.96f * s, t + 0.50f * s)
                path.quadTo(l + 0.56f * s, t + 0.56f * s, l + 0.50f * s, t + 0.96f * s)
                path.quadTo(l + 0.44f * s, t + 0.56f * s, l + 0.04f * s, t + 0.50f * s)
                path.quadTo(l + 0.44f * s, t + 0.44f * s, l + 0.50f * s, t + 0.04f * s)
                path.close()
                c.drawPath(path, ip)
            }
        }
    }
}