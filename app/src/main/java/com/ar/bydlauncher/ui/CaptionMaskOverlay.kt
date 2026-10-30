package com.ar.bydlauncher.ui

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.VectorDrawable
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.graphics.Path
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.PathShape

/**
 * Перечисление режимов работы климатической системы (A/C)
 */
enum class ClimateMode {
    OFF, ECO, COMFORT
}

/**
 * Верхний системный оверлей параметров поездки, телеметрии и климата для BYD Launcher.
 * Выравнен строго по сетке экранных блоков (Левый блок инфо + Правый блок Навигатора).
 */
class CaptionMaskOverlay(private val context: Context) {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var maskView: FrameLayout? = null
    private var isShown = false

    // Текущий режим климата
    private var currentClimateMode: ClimateMode = ClimateMode.ECO

    // Metric Views (Left Side - Trip)
    private var tvTitle: TextView? = null
    private var tvDistance: TextView? = null
    private var tvEnergy: TextView? = null
    private var tvConsumption: TextView? = null
    private var tvDuration: TextView? = null

    // Telemetry & Climate Views (Right Side - Navigator Area)
    private var containerClimate: LinearLayout? = null
    private var tvClimateStatus: TextView? = null
    private var tvPower: TextView? = null
    private var tvAvgSpeed: TextView? = null
    private var tvBattery12v: TextView? = null

    companion object {
        private const val TAG = "CaptionMaskOverlay"
    }

    fun show(top: Int, captionHeightPx: Int = 64, text: String = "СТОЯНКА") {
        val (screenWidth, _) = getRealScreenSize()
        val sbHeight = getStatusBarHeight()
        val sbVisible = isStatusBarVisible()
        val effectiveY = if (sbVisible) top + sbHeight else top

        if (isShown && maskView != null) {
            updateStatus(text)
            (maskView?.layoutParams as? WindowManager.LayoutParams)?.let { lp ->
                var changed = false
                if (lp.width != screenWidth)      { lp.width  = screenWidth;     changed = true }
                if (lp.height != captionHeightPx) { lp.height = captionHeightPx; changed = true }
                if (lp.y != effectiveY)           { lp.y      = effectiveY;      changed = true }
                if (changed) {
                    try {
                        wm.updateViewLayout(maskView, lp)
                    } catch (e: Exception) {
                        Log.e(TAG, "updateViewLayout FAILED", e)
                    }
                }
            }
            return
        }

        val params = WindowManager.LayoutParams(
            screenWidth,
            captionHeightPx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = effectiveY
        }

        val root = buildRoot()
        try {
            wm.addView(root, params)
            maskView = root
            isShown = true
            updateStatus(text)
            setClimateMode(currentClimateMode)
            Log.i(TAG, "addView SUCCESS width=$screenWidth h=$captionHeightPx y=$effectiveY")
        } catch (e: Exception) {
            Log.e(TAG, "addView FAILED: ${e.javaClass.name}: ${e.message}", e)
            maskView = null
            isShown = false
        }
    }

    private fun buildRoot(): FrameLayout {
        val root = FrameLayout(context)

        // Главный контейнер оверлея
        val mainLayout = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(3), dp(10), dp(3))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(0xFF06090F.toInt()) // Глубокий, мягкий темный фон
                setStroke(dp(1), 0xFF1E293B.toInt()) // Неброская рамка
            }
        }

        // =========================================================================
        // ЛЕВАЯ ЧАСТЬ: ДАННЫЕ О ПОЕЗДКЕ
        // =========================================================================
        val leftContainer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.MATCH_PARENT,
                1.0f
            ).apply {
                marginEnd = dp(6)
            }
        }

        // 1. Статус поездки (СТОЯНКА / АКТИВНА)
        tvTitle = createWeightedChip(
            parent = leftContainer,
            iconPath = getStatusIconPath(),
            defaultText = "СТОЯНКА",
            textColor = 0xFF00E5FF.toInt(), // Спокойный бирюзовый
            bgColor = 0x1F00E5FF.toInt(),
            weight = 0.95f
        )

        // 2-5. Чипы поездки
        tvDistance = createWeightedChip(
            parent = leftContainer,
            iconPath = getCompassPath(),
            defaultText = "0.0 км",
            textColor = 0xFFF1F5F9.toInt(), // Пастельный белый
            bgColor = 0x0DFFFFFF.toInt(),
            weight = 1.05f
        )

        tvEnergy = createWeightedChip(
            parent = leftContainer,
            iconPath = getEnergyPath(),
            defaultText = "0.00 кВт·ч",
            textColor = 0xFFC084FC.toInt(), // Пастельно-пурпурный (лавандовый)
            bgColor = 0x0DFFFFFF.toInt(),
            weight = 1.15f
        )

        tvConsumption = createWeightedChip(
            parent = leftContainer,
            iconPath = getConsumptionPath(),
            defaultText = "0.0 кВт/100",
            textColor = 0xFFFBBF24.toInt(), // Пастельно-желтый
            bgColor = 0x0DFFFFFF.toInt(),
            weight = 1.25f
        )

        tvDuration = createWeightedChip(
            parent = leftContainer,
            iconPath = getDurationPath(),
            defaultText = "0 мин",
            textColor = 0xFFA78BFA.toInt(), // Мягкий лавандовый
            bgColor = 0x0DFFFFFF.toInt(),
            weight = 0.9f
        )

        mainLayout.addView(leftContainer)

        // =========================================================================
        // ПРАВАЯ ЧАСТЬ: ТЕЛЕМЕТРИЯ + КЛИМАТ
        // =========================================================================
        val rightContainer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.MATCH_PARENT,
                1.0f
            )
        }

        // 1. Динамический чип Климата
        containerClimate = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(4), dp(12), dp(4))
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1.0f).apply {
                marginEnd = dp(4)
            }
        }

        val ivClimateIcon = ImageView(context).apply {
            setImageDrawable(createPathDrawable(getClimateIconPath(), 0xFFFFFFFF.toInt(), 22, 22))
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply {
                marginEnd = dp(6)
            }
        }
        containerClimate?.addView(ivClimateIcon)

        tvClimateStatus = TextView(context).apply {
            text = "AC ЭКО"
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 17.5f
            typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
        }
        containerClimate?.addView(tvClimateStatus)
        rightContainer.addView(containerClimate)

        // 2. Мощность
        tvPower = createWeightedChip(
            parent = rightContainer,
            iconPath = getPowerPath(),
            defaultText = "+0 кВт",
            textColor = 0xFF34D399.toInt(), // Мятно-зеленый
            bgColor = 0x0DFFFFFF.toInt(),
            weight = 1.1f
        )

        // 3. Средняя скорость
        tvAvgSpeed = createWeightedChip(
            parent = rightContainer,
            iconPath = getSpeedPath(),
            defaultText = "Ср. 0 км/ч",
            textColor = 0xFF818CF8.toInt(), // Сине-голубой
            bgColor = 0x0DFFFFFF.toInt(),
            weight = 1.1f
        )

        // 4. Напряжение 12V АКБ
        tvBattery12v = createWeightedChip(
            parent = rightContainer,
            iconPath = getBatteryPath(),
            defaultText = "12V: 13.8V",
            textColor = 0xFFFBBF24.toInt(), // Золотисто-желтый
            bgColor = 0x0DFFFFFF.toInt(),
            weight = 1.1f
        )

        mainLayout.addView(rightContainer)

        root.addView(mainLayout, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        return root
    }

    /**
     * Создает сбалансированный капсульный чип со скруглением 24dp
     */
    private fun createWeightedChip(
        parent: LinearLayout,
        iconPath: Path?,
        defaultText: String,
        textColor: Int,
        bgColor: Int,
        weight: Float
    ): TextView {
        val chip = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(3), dp(8), dp(3))
            layoutParams = LinearLayout.LayoutParams(0, dp(48), weight).apply {
                marginEnd = dp(4)
            }
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat() // Изменено с 10dp на 24dp для реализации округлых сканди-капсул
                setColor(bgColor)
                setStroke(dp(1), 0x1AFFFFFF.toInt()) // Более мягкая пастельная рамка
            }
        }

        if (iconPath != null) {
            val icon = ImageView(context).apply {
                setImageDrawable(createPathDrawable(iconPath, textColor, 22, 22))
                layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply {
                    marginEnd = dp(6)
                }
            }
            chip.addView(icon)
        }

        val tv = TextView(context).apply {
            text = defaultText
            setTextColor(textColor)
            textSize = 17f // Крупный шрифт (17.5sp)
            typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
            maxLines = 1
        }
        chip.addView(tv)
        parent.addView(chip)
        return tv
    }

    // ==================================================
    // ИКОНКИ (ВЕКТОРЫ) ИЗ БИБЛИОТЕКИ SVG СОВРЕМЕННЫХ ИНТЕРФЕЙСОВ
    // ==================================================

    private fun createPathDrawable(path: Path, color: Int, wDp: Int, hDp: Int): ShapeDrawable {
        return ShapeDrawable(PathShape(path, wDp.toFloat(), hDp.toFloat())).apply {
            intrinsicWidth = dp(wDp)
            intrinsicHeight = dp(hDp)
            paint.color = color
            paint.isAntiAlias = true
            paint.style = android.graphics.Paint.Style.FILL_AND_STROKE
            paint.strokeWidth = 0.5f
        }
    }

    private fun getCompassPath() = Path().apply {
        // Навигация / Компас
        moveTo(11f, 1f)
        lineTo(4f, 18f)
        lineTo(11f, 15f)
        lineTo(18f, 18f)
        close()
    }

    private fun getEnergyPath() = Path().apply {
        // Молния / Энергия
        moveTo(14f, 1f)
        lineTo(5f, 11f)
        lineTo(11f, 11f)
        lineTo(8f, 21f)
        lineTo(17f, 11f)
        lineTo(11f, 11f)
        close()
    }

    private fun getConsumptionPath() = Path().apply {
        // Диаграмма расхода
        moveTo(2f, 19f)
        lineTo(20f, 19f)
        lineTo(20f, 21f)
        lineTo(2f, 21f)
        close()

        moveTo(4f, 14f)
        lineTo(7f, 14f)
        lineTo(7f, 17f)
        lineTo(4f, 17f)
        close()

        moveTo(9f, 9f)
        lineTo(12f, 9f)
        lineTo(12f, 17f)
        lineTo(9f, 17f)
        close()

        moveTo(14f, 4f)
        lineTo(17f, 4f)
        lineTo(17f, 17f)
        lineTo(14f, 17f)
        close()
    }

    private fun getDurationPath() = Path().apply {
        // Часы / История / Время
        addCircle(11f, 11f, 9f, Path.Direction.CW)
        moveTo(11f, 5f)
        lineTo(11f, 11f)
        lineTo(15f, 13f)
    }

    private fun getClimateIconPath() = Path().apply {
        // Кондиционер / Климат
        moveTo(11f, 2f)
        lineTo(13f, 7f)
        lineTo(9f, 7f)
        close()

        moveTo(20f, 11f)
        lineTo(15f, 13f)
        lineTo(15f, 9f)
        close()

        moveTo(11f, 20f)
        lineTo(9f, 15f)
        lineTo(13f, 15f)
        close()

        moveTo(2f, 11f)
        lineTo(7f, 9f)
        lineTo(7f, 13f)
        close()
    }

    private fun getPowerPath() = Path().apply {
        // Мощность
        moveTo(11f, 2f)
        lineTo(19f, 10f)
        lineTo(15f, 10f)
        lineTo(15f, 18f)
        lineTo(7f, 18f)
        lineTo(7f, 10f)
        lineTo(3f, 10f)
        close()
    }

    private fun getSpeedPath() = Path().apply {
        // Спидометр
        addArc(2f, 4f, 20f, 22f, 180f, 180f)
        moveTo(11f, 14f)
        lineTo(16f, 8f)
    }

    private fun getBatteryPath() = Path().apply {
        // АКБ
        moveTo(4f, 5f)
        lineTo(18f, 5f)
        lineTo(18f, 19f)
        lineTo(4f, 19f)
        close()

        moveTo(6f, 2f)
        lineTo(9f, 2f)
        lineTo(9f, 5f)
        lineTo(6f, 5f)
        close()

        moveTo(13f, 2f)
        lineTo(16f, 2f)
        lineTo(16f, 5f)
        lineTo(13f, 5f)
        close()
    }

    private fun getStatusIconPath() = Path().apply {
        // Флаг финиша
        moveTo(2f, 2f)
        lineTo(19f, 2f)
        lineTo(16f, 9f)
        lineTo(20f, 16f)
        lineTo(2f, 16f)
        close()
    }

    // ==================================================
    // ПУБЛИЧНЫЙ API ДЛЯ ОБНОВЛЕНИЯ ДАННЫХ
    // ==================================================

    /**
     * Динамическое переключение визуального состояния чипа климата в пастельной гамме
     */
    fun setClimateMode(mode: ClimateMode) {
        currentClimateMode = mode
        val (bgColor, strokeColor, label) = when (mode) {
            ClimateMode.ECO -> Triple(0x1F34D399.toInt(), 0xFF34D399.toInt(), "AC ЭКО") // Мягкий зеленый
            ClimateMode.COMFORT -> Triple(0x1FFB923C.toInt(), 0xFFFB923C.toInt(), "AC КОМФОРТ") // Пастельный оранжевый
            ClimateMode.OFF -> Triple(0x1F94A3B8.toInt(), 0xFF94A3B8.toInt(), "AC ВЫКЛ") // Приглушенный серый
        }

        containerClimate?.background = GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor(bgColor)
            setStroke(dp(1.5f.toInt()), strokeColor)
        }
        tvClimateStatus?.apply {
            text = label
            setTextColor(strokeColor)
        }
        // Подсвечиваем саму иконку внутри климата
        (containerClimate?.getChildAt(0) as? ImageView)?.let { iv ->
            iv.setImageDrawable(createPathDrawable(getClimateIconPath(), strokeColor, 22, 22))
        }
    }

    /**
     * Обновление метрик поездки и телеметрии.
     */
    fun updateTrip(
        active: Boolean,
        distanceKm: Double,
        energyKwh: Double,
        consumption: Double,
        durationMin: Int,
        powerKw: Double = 0.0,
        avgSpeedKmH: Double = 0.0,
        battery12v: Double = 13.8,
        climateMode: ClimateMode? = null
    ) {
        tvDistance?.text    = "%.1f км".format(distanceKm)
        tvEnergy?.text      = "%.2f кВт·ч".format(energyKwh)
        tvConsumption?.text = "%.1f кВт/100".format(consumption)
        tvDuration?.text    = "%d мин".format(durationMin)

        tvPower?.apply {
            text = if (powerKw < 0) "Реген %.0fкВт".format(powerKw) else "+%.0fкВт".format(powerKw)
            setTextColor(if (powerKw < 0) 0xFF34D399.toInt() else 0xFF38BDF8.toInt())
        }

        tvAvgSpeed?.text = "Ср. %.1f км/ч".format(avgSpeedKmH)
        tvBattery12v?.text = "12V: %.1fV".format(battery12v)

        tvTitle?.text = if (active) "АКТИВНА" else "СТОЯНКА"

        // Обновляем режим климата только если он был явно передан
        if (climateMode != null) {
            setClimateMode(climateMode)
        }
    }

    fun updateStatus(text: String) {
        tvTitle?.text = text.uppercase()
    }

    fun hide() {
        maskView?.let {
            try {
                wm.removeView(it)
            } catch (e: Exception) {
                Log.e(TAG, "removeView FAILED", e)
            }
        }
        maskView = null
        tvDistance = null
        tvEnergy = null
        tvConsumption = null
        tvDuration = null
        tvTitle = null
        tvPower = null
        tvAvgSpeed = null
        tvBattery12v = null
        containerClimate = null
        tvClimateStatus = null
        isShown = false
    }

    // ==================================================
    // РАЗМЕРЫ ЭКРАНА И СИСТЕМНЫЕ БАРЫ
    // ==================================================

    private fun getRealScreenSize(): Pair<Int, Int> {
        return try {
            val display = wm.defaultDisplay
            val size = Point()
            @Suppress("DEPRECATION")
            display.getRealSize(size)
            size.x to size.y
        } catch (e: Exception) {
            Log.e(TAG, "getRealScreenSize failed", e)
            val dm = context.resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun getStatusBarHeight(): Int {
        val resId = context.resources.getIdentifier(
            "status_bar_height", "dimen", "android"
        )
        if (resId > 0) {
            val h = context.resources.getDimensionPixelSize(resId)
            if (h > 0) return h
        }
        return dp(24)
    }

    private fun isStatusBarVisible(): Boolean {
        return try {
            val display = wm.defaultDisplay
            val realSize = Point()
            @Suppress("DEPRECATION")
            display.getRealSize(realSize)

            val appHeight = context.resources.displayMetrics.heightPixels
            val diff = realSize.y - appHeight

            diff > 0
        } catch (e: Exception) {
            Log.e(TAG, "isStatusBarVisible failed", e)
            true
        }
    }

    private fun dp(v: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics
    ).toInt()
}