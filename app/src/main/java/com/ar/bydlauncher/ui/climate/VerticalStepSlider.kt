package com.ar.bydlauncher.ui.climate

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Вертикальный слайдер с фиксированными шагами для регулировки температуры и вентилятора.
 */
class VerticalStepSlider @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var thumbLabels: List<String> = listOf("0", "1")
        set(v) { field = v; invalidate() }
    var gutterLabels: Map<Int, String> = emptyMap()
        set(v) { field = v; invalidate() }
    var gradientColors: IntArray = intArrayOf(0xFFFFFFFF.toInt(), 0xFF888888.toInt())
        set(v) { field = v; shaderKey = -1f; invalidate() }
    var gradientStops: FloatArray? = null
        set(v) { field = v; shaderKey = -1f; invalidate() }
    var emptyIndex: Int = -1

    var onPreview: ((Int) -> Unit)? = null
    var onCommit: ((Int) -> Unit)? = null

    private val d = resources.displayMetrics.density
    private val stepCount get() = thumbLabels.size
    private var shown = 0f
    private var committed = 0
    private var dragging = false
    private var lastPreview = -1
    private var anim: ValueAnimator? = null
    private var shaderKey = -1f
    private var shader: Shader? = null

    private val trackRect = RectF()
    private val thumbRect = RectF()
    private val clip = Path()
    private val argb = ArgbEvaluator()

    private val trackBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ClimatePalette.TILE_OFF }
    private val trackStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1f * d; color = ClimatePalette.STROKE
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.2f * d; color = 0x55FFFFFF }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55000000 }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gutterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.RIGHT
    }
    private val thumbText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    private val gutterW get() = min(24f * d, width * 0.30f)
    private val thumbW get() = min(52f * d, width - gutterW - 2f * d)
    private val trackW get() = thumbW * 0.70f
    private val cx get() = gutterW + (width - gutterW) / 2f
    private val thumbH = 32f * d
    private val posTop get() = thumbH / 2f + 3f * d
    private val posBottom get() = height - thumbH / 2f - 3f * d

    private fun yFor(pos: Float): Float =
        posBottom - (pos / (stepCount - 1).coerceAtLeast(1)) * (posBottom - posTop)

    fun setIndex(i: Int, animate: Boolean = true) {
        val idx = i.coerceIn(0, stepCount - 1)
        committed = idx
        if (dragging) return
        if (animate && width > 0) animateTo(idx.toFloat()) else { shown = idx.toFloat(); invalidate() }
    }

    fun colorAtIndex(i: Int): Int = colorAtFraction(1f - i.toFloat() / (stepCount - 1).coerceAtLeast(1))

    private fun colorAtFraction(f: Float): Int {
        val colors = gradientColors
        val stops = gradientStops ?: FloatArray(colors.size) { it / (colors.size - 1f) }
        if (f <= stops.first()) return colors.first()
        if (f >= stops.last()) return colors.last()
        for (k in 0 until colors.size - 1) {
            if (f <= stops[k + 1]) {
                val t = (f - stops[k]) / (stops[k + 1] - stops[k])
                return argb.evaluate(t, colors[k], colors[k + 1]) as Int
            }
        }
        return colors.last()
    }

    private fun animateTo(target: Float) {
        anim?.cancel()
        anim = ValueAnimator.ofFloat(shown, target).apply {
            duration = 170
            interpolator = DecelerateInterpolator()
            addUpdateListener { shown = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                anim?.cancel()
                lastPreview = -1
                moveTo(e.y)
                return true
            }
            MotionEvent.ACTION_MOVE -> { if (dragging) moveTo(e.y); return true }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!dragging) return true
                dragging = false
                val target = shown.roundToInt().coerceIn(0, stepCount - 1)
                if (e.actionMasked == MotionEvent.ACTION_UP) {
                    animateTo(target.toFloat())
                    if (target != committed) { committed = target; onCommit?.invoke(target) }
                } else {
                    animateTo(committed.toFloat())
                    onPreview?.invoke(committed)
                }
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    private fun moveTo(y: Float) {
        val span = (posBottom - posTop).coerceAtLeast(1f)
        val frac = ((posBottom - y) / span).coerceIn(0f, 1f)
        shown = frac * (stepCount - 1)
        val idx = shown.roundToInt()
        if (idx != lastPreview) {
            lastPreview = idx
            onPreview?.invoke(idx)
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val n = stepCount
        if (n < 2 || width == 0 || height == 0) return

        val idxNow = shown.roundToInt().coerceIn(0, n - 1)
        val empty = idxNow == emptyIndex
        val ty = yFor(shown)

        val tl = cx - trackW / 2f
        val tr = cx + trackW / 2f
        val tTop = 2f * d
        val tBottom = height - 2f * d
        val rad = trackW / 2f
        trackRect.set(tl, tTop, tr, tBottom)
        c.drawRoundRect(trackRect, rad, rad, trackBg)

        if (!empty) {
            if (shaderKey != tBottom) {
                shader = LinearGradient(
                    0f, tTop, 0f, tBottom, gradientColors, gradientStops, Shader.TileMode.CLAMP
                )
                shaderKey = tBottom
            }
            fill.shader = shader
            c.save()
            clip.reset()
            clip.addRoundRect(trackRect, rad, rad, Path.Direction.CW)
            c.clipPath(clip)
            c.drawRect(tl, ty, tr, tBottom, fill)
            c.restore()
        }
        c.drawRoundRect(trackRect, rad, rad, trackStroke)

        for (i in 0 until n) {
            val y = yFor(i.toFloat())
            val len = if (gutterLabels.containsKey(i)) 4f * d else 2.5f * d
            c.drawLine(tl - 1.5f * d - len, y, tl - 1.5f * d, y, tick)
        }

        gutterPaint.textSize = spPx(9f)
        for ((i, text) in gutterLabels) {
            val y = yFor(i.toFloat())
            gutterPaint.color = if (i == idxNow) ClimatePalette.TEXT else ClimatePalette.TEXT_DIM
            c.drawText(text, gutterW - 7f * d, y + gutterPaint.textSize * 0.35f, gutterPaint)
        }

        val half = thumbW / 2f
        thumbRect.set(cx - half, ty - thumbH / 2f, cx + half, ty + thumbH / 2f)
        val r = thumbH / 2f
        c.drawRoundRect(
            thumbRect.left - 1f * d, thumbRect.top, thumbRect.right + 1f * d, thumbRect.bottom + 2.5f * d,
            r, r, shadow
        )
        thumbPaint.color = if (empty) 0xCCDDE3EE.toInt() else 0xFFF4F7FB.toInt()
        c.drawRoundRect(thumbRect, r, r, thumbPaint)
        thumbText.textSize = spPx(13f)
        thumbText.color = if (empty) 0xFF55607A.toInt() else 0xFF0A1520.toInt()
        c.drawText(thumbLabels[idxNow], cx, ty + thumbText.textSize * 0.35f, thumbText)
    }

    override fun onDetachedFromWindow() {
        anim?.cancel()
        super.onDetachedFromWindow()
    }
}