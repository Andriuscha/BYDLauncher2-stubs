package com.ar.bydlauncher.ui.climate

import android.content.Context
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout

/**
 * Единая палитра цветов и утилитные функции расширения для окна климата.
 */
object ClimatePalette {
    const val CARD_TOP = 0xFF222C3A.toInt()
    const val CARD_MID = 0xFF182230.toInt()
    const val CARD_BOTTOM = 0xFF0D1520.toInt()

    const val TILE_OFF = 0xFF0F1926.toInt()
    const val TILE_ON = 0xFF1B5E20.toInt()
    const val STROKE = 0x40FFFFFF
    const val STROKE_ON = 0x805BE05B.toInt()
    const val PRESS = 0x22FFFFFF
    const val DIVIDER = 0x1AFFFFFF

    const val TEXT = 0xFFFFFFFF.toInt()
    const val TEXT_DIM = 0xFFA7B1C2.toInt()
    const val ICON_OFF = 0xC7FFFFFF.toInt()

    const val GREEN_TEXT = 0xFF9BF59B.toInt()
    const val AMBER = 0xFFFFB84D.toInt()
    const val HEAT_LOW = 0xFFFFB84D.toInt()
    const val HEAT_HIGH = 0xFFFF6A3D.toInt()
}

internal fun View.spPx(v: Float): Float =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

/**
 * Перехватчик касаний для сброса и продления таймера автозакрытия.
 */
class TouchAwareLayout(
    ctx: Context,
    private val onTouch: () -> Unit
) : LinearLayout(ctx) {
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        onTouch()
        return super.dispatchTouchEvent(ev)
    }
}