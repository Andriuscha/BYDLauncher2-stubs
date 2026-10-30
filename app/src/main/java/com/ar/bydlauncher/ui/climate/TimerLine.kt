package com.ar.bydlauncher.ui.climate

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * Анимированная полоса прогресса таймаута автозакрытия климата.
 */
class TimerLine @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
    var fractionProvider: () -> Float = { 1f }
) : View(context, attrs, defStyleAttr) {

    // Вторичный удобный конструктор для прямого создания из кода
    constructor(context: Context, fractionProvider: () -> Float) : this(context, null, 0, fractionProvider)

    private val rect = RectF()
    private val rail = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ClimatePalette.DIVIDER }
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        rect.set(0f, 0f, w, h)
        c.drawRoundRect(rect, h / 2f, h / 2f, rail)
        val f = fractionProvider()
        if (f > 0f) {
            rect.set(0f, 0f, w * f, h)
            bar.color = if (f < 0.25f) ClimatePalette.AMBER else 0x99FFFFFF.toInt()
            c.drawRoundRect(rect, h / 2f, h / 2f, bar)
            postInvalidateOnAnimation()
        }
    }
}