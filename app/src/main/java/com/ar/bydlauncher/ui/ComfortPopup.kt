package com.ar.bydlauncher.ui

import android.app.Activity
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import com.ar.bydlauncher.adb.AdbClient
import com.ar.bydlauncher.ui.climate.TouchAwareLayout
import com.ar.bydlauncher.ui.climate.TimerLine
import com.ar.bydlauncher.ui.climate.ClimateController
import com.ar.bydlauncher.ui.climate.ClimatePalette
import com.ar.bydlauncher.ui.climate.ComfortKeyHandler
import com.ar.bydlauncher.ui.climate.SeatHeatButton
import com.ar.bydlauncher.ui.climate.TileIcon
import com.ar.bydlauncher.ui.climate.ToggleTile
import com.ar.bydlauncher.ui.climate.VerticalStepSlider
import com.ar.bydlauncher.ui.climate.spPx
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Всплывающее окно «Климат» с поддержкой управления с кнопок руля.
 */
class ComfortPopup(
    private val activity: Activity,
    adb: AdbClient,
    private val rectProvider: () -> Rect
) {

    var onShown: (() -> Unit)? = null
    var onDismissed: (() -> Unit)? = null

    val isShowing: Boolean get() = root != null

    private val wm = activity.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val controller = ClimateController(adb)
    private val keyHandler = ComfortKeyHandler(controller) { extendTimer() }
    private val settings = ComfortSettings(activity)
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private var timerJob: Job? = null
    @Volatile private var timerEndAt = 0L
    private var timerTotalMs = 10_000L

    private var root: LinearLayout? = null
    private var overlayAttached = false
    private var body: View? = null

    // UI-компоненты
    private var tempSlider: VerticalStepSlider? = null
    private var fanSlider: VerticalStepSlider? = null
    private var tempReadout: TextView? = null
    private var fanReadout: TextView? = null
    private var seatDrvBtn: SeatHeatButton? = null
    private var seatPsgBtn: SeatHeatButton? = null
    private var tileDefrost: ToggleTile? = null
    private var tileRecirc: ToggleTile? = null
    private var tileAc: ToggleTile? = null
    private var tileFront: ToggleTile? = null
    private var tileMode: ToggleTile? = null
    private var tileWindshield: ToggleTile? = null
    private var tileFace: ToggleTile? = null
    private var tileFeet: ToggleTile? = null
    private var timerLine: TimerLine? = null

    init {
        controller.onStateChanged = { state ->
            applyState(state)
        }
    }

    /**
     * Вызывается из HardKeyBridge / Activity при открытом окне.
     */
    fun dispatchKeyEvent(event: KeyEvent): Boolean {
        return keyHandler.dispatchKeyEvent(event, isShowing)
    }

    fun toggle() {
        if (isShowing) dismiss() else show()
    }

    fun show() {
        if (root != null) return

        val rect = rectProvider()
        val panel = buildPanel()
        if (!attach(panel, rect)) return
        root = panel

        panel.alpha = 0f
        panel.translationX = -dpi(36f).toFloat()
        panel.animate().alpha(1f).translationX(0f).setDuration(200)
            .setInterpolator(DecelerateInterpolator()).start()

        applyState(controller.state)
        body?.alpha = if (controller.state.loadedOnce) 1f else 0.45f
        startTimer()
        onShown?.invoke()

        scope.launch {
            delay(100)
            controller.readAllState()
        }
    }

    fun dismiss(animated: Boolean = true) {
        val panel = root ?: return
        root = null
        timerJob?.cancel()
        clearViewRefs()
        onDismissed?.invoke()

        if (animated) {
            panel.animate().alpha(0f).translationX(-dpi(24f).toFloat()).setDuration(140)
                .withEndAction { detach(panel) }.start()
        } else {
            panel.animate().cancel()
            detach(panel)
        }
    }

    fun release() {
        dismiss(false)
        scope.cancel()
        controller.release()
    }

    private fun attach(panel: View, rect: Rect): Boolean {
        if (Settings.canDrawOverlays(activity)) {
            try {
                val lp = WindowManager.LayoutParams(
                    rect.width(), rect.height(),
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = rect.left
                    y = rect.top
                }
                wm.addView(panel, lp)
                overlayAttached = true
                return true
            } catch (e: Exception) {
                Log.e("ComfortPopup", "overlay addView failed", e)
            }
        }
        return false
    }

    private fun detach(panel: View) {
        try {
            if (overlayAttached) wm.removeViewImmediate(panel)
            else (panel.parent as? ViewGroup)?.removeView(panel)
        } catch (e: Exception) {
            Log.w("ComfortPopup", "detach failed: ${e.message}")
        }
    }

    private fun clearViewRefs() {
        body = null; tempSlider = null; fanSlider = null; tempReadout = null; fanReadout = null
        seatDrvBtn = null; seatPsgBtn = null
        tileDefrost = null; tileRecirc = null; tileAc = null; tileFront = null; tileMode = null
        tileWindshield = null; tileFace = null; tileFeet = null
        timerLine = null
    }

    // ═══════════════════════════════════════════════
    //  ПОСТРОЕНИЕ ИНТЕРФЕЙСА
    // ═══════════════════════════════════════════════

    private fun buildPanel(): LinearLayout {
        val panel = TouchAwareLayout(activity) { extendTimer() }.apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            setPadding(dpi(14f), dpi(12f), dpi(14f), dpi(14f))
            background = InsetDrawable(glassCard(), 0, 0, 0, 0)
        }

        panel.addView(buildHeader(), LinearLayout.LayoutParams(MATCH, dpi(48f)))
        val tLine = TimerLine(activity) { remainingFraction() }
        timerLine = tLine
        panel.addView(tLine, LinearLayout.LayoutParams(MATCH, dpi(3f)).apply {
            topMargin = dpi(2f); bottomMargin = dpi(2f)
        })

        val bodyRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            isBaselineAligned = false
        }
        body = bodyRow

        // Слайдер температуры
        val tSlider = VerticalStepSlider(activity).apply {
            thumbLabels = (0 until ClimateController.TEMP_STEPS).map { controller.tempText(it) }
            gutterLabels = mapOf(0 to "LO", 1 to "17", 4 to "20", 9 to "25", 14 to "30", ClimateController.TEMP_STEPS - 1 to "HI")
            gradientColors = intArrayOf(0xFFFF6A3D.toInt(), 0xFFFFB04D.toInt(), 0xFFBFE3FF.toInt(), 0xFF3FA9FF.toInt())
            gradientStops = floatArrayOf(0f, 0.35f, 0.65f, 1f)
            onPreview = { idx -> showTempReadout(idx) }
            onCommit = { idx -> controller.setTemp(idx) }
        }
        tempSlider = tSlider
        val tReadout = readoutText(24f)
        tempReadout = tReadout

        // Слайдер вентилятора
        val fSlider = VerticalStepSlider(activity).apply {
            thumbLabels = listOf("OFF") + (1..ClimateController.FAN_MAX).map { it.toString() }
            gutterLabels = mapOf(0 to "OFF") + (1..ClimateController.FAN_MAX).associateWith { it.toString() }
            gradientColors = intArrayOf(0xFF8DF08D.toInt(), 0xFF2E9E3A.toInt())
            emptyIndex = 0
            onPreview = { idx -> showFanReadout(idx) }
            onCommit = { idx -> controller.setFan(idx) }
        }
        fanSlider = fSlider
        val fReadout = readoutText(24f)
        fanReadout = fReadout

        bodyRow.addView(sliderColumn("ТЕМП.", tReadout, tSlider), LinearLayout.LayoutParams(0, MATCH, 0.85f))
        bodyRow.addView(sliderColumn("ОБДУВ", fReadout, fSlider), LinearLayout.LayoutParams(0, MATCH, 0.85f).apply {
            marginStart = dpi(2f)
        })
        bodyRow.addView(divider(), LinearLayout.LayoutParams(dpi(1f), MATCH).apply {
            marginStart = dpi(6f); marginEnd = dpi(6f); topMargin = dpi(14f)
        })

        // Направление воздуха
        val tWs = ToggleTile(activity, TileIcon.AIR_WINDSHIELD, "СТЕКЛО").apply { setOnClickListener { controller.toggleZone(ClimateController.Z_WIND) } }
        val tFace = ToggleTile(activity, TileIcon.AIR_FACE, "ЛИЦО").apply { setOnClickListener { controller.toggleZone(ClimateController.Z_FACE) } }
        val tFeet = ToggleTile(activity, TileIcon.AIR_FEET, "НОГИ").apply { setOnClickListener { controller.toggleZone(ClimateController.Z_FEET) } }
        tileWindshield = tWs; tileFace = tFace; tileFeet = tFeet
        val dirCol = buttonColumn("НАПРАВЛЕНИЕ")
        dirCol.addView(tWs, LinearLayout.LayoutParams(MATCH, 0, 1f))
        dirCol.addView(tFace, LinearLayout.LayoutParams(MATCH, 0, 1f).apply { topMargin = dpi(2f) })
        dirCol.addView(tFeet, LinearLayout.LayoutParams(MATCH, 0, 1f).apply { topMargin = dpi(2f) })
        bodyRow.addView(dirCol, LinearLayout.LayoutParams(0, MATCH, 1.0f))

        // Обогрев сидений
        val drv = SeatHeatButton(activity, "ВОДИТЕЛЬ").apply { setOnClickListener { controller.cycleSeat(true) } }
        val psg = SeatHeatButton(activity, "ПАССАЖИР").apply { setOnClickListener { controller.cycleSeat(false) } }
        seatDrvBtn = drv; seatPsgBtn = psg
        val seatsCol = buttonColumn("СИДЕНЬЯ")
        seatsCol.addView(drv, LinearLayout.LayoutParams(MATCH, 0, 1f))
        seatsCol.addView(psg, LinearLayout.LayoutParams(MATCH, 0, 1f).apply { topMargin = dpi(2f) })
        bodyRow.addView(seatsCol, LinearLayout.LayoutParams(0, MATCH, 1.2f))

        // Плитки функций
        val tDefrost = ToggleTile(activity, TileIcon.DEFROST_REAR, "ЗЕРКАЛА\n+ СТЕКЛО").apply { setOnClickListener { controller.toggleDefrost() } }
        val tRecirc = ToggleTile(activity, TileIcon.RECIRC, "РЕЦИРКУ-\nЛЯЦИЯ").apply { setOnClickListener { controller.toggleRecirc() } }
        val tAc = ToggleTile(activity, TileIcon.AC, "КОМПРЕССОР\nХОЛОД").apply { setOnClickListener { controller.toggleCompressor() } }
        tileDefrost = tDefrost; tileRecirc = tRecirc; tileAc = tAc
        val tilesCol = buttonColumn("ФУНКЦИИ")
        tilesCol.addView(tDefrost, LinearLayout.LayoutParams(MATCH, 0, 1f))
        tilesCol.addView(tRecirc, LinearLayout.LayoutParams(MATCH, 0, 1f).apply { topMargin = dpi(2f) })
        tilesCol.addView(tAc, LinearLayout.LayoutParams(MATCH, 0, 1f).apply { topMargin = dpi(2f) })
        bodyRow.addView(tilesCol, LinearLayout.LayoutParams(0, MATCH, 1.1f))

        // Режимы
        val tFront = ToggleTile(activity, TileIcon.DEFROST_FRONT, "ОБДУВ\nЛОБОВОГО").apply { setOnClickListener { controller.toggleFront() } }
        val tMode = ToggleTile(activity, TileIcon.COMFORT, "РЕЖИМ").apply { setOnClickListener { controller.toggleMode() } }
        tileFront = tFront; tileMode = tMode
        val tilesCol2 = buttonColumn("РЕЖИМЫ")
        tilesCol2.addView(tFront, LinearLayout.LayoutParams(MATCH, 0, 1f))
        tilesCol2.addView(tMode, LinearLayout.LayoutParams(MATCH, 0, 1f).apply { topMargin = dpi(2f) })
        bodyRow.addView(tilesCol2, LinearLayout.LayoutParams(0, MATCH, 1.1f))

        panel.addView(bodyRow, LinearLayout.LayoutParams(MATCH, 0, 1f).apply { topMargin = dpi(4f) })
        return panel
    }

    private fun buildHeader(): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(label("КЛИМАТ", 18f, ClimatePalette.TEXT).apply { letterSpacing = 0.12f },
            LinearLayout.LayoutParams(0, WRAP, 1f))

        val factory = label("ЗАВОДСКОЙ", 11f, ClimatePalette.TEXT).apply {
            gravity = Gravity.CENTER
            letterSpacing = 0.1f
            setPadding(dpi(14f), 0, dpi(14f), 0)
            isClickable = true
            background = chipBackground()
            setOnClickListener {
                controller.openFactoryApp()
                dismiss()
            }
        }
        row.addView(factory, LinearLayout.LayoutParams(WRAP, dpi(42f)).apply { marginEnd = dpi(10f) })

        val close = label("✕", 16f, ClimatePalette.TEXT).apply {
            gravity = Gravity.CENTER
            isClickable = true
            background = chipBackground()
            setOnClickListener { dismiss() }
        }
        row.addView(close, LinearLayout.LayoutParams(dpi(42f), dpi(42f)))
        return row
    }

    private fun applyState(s: ClimateController.State) {
        tempSlider?.setIndex(s.tempIdx)
        fanSlider?.setIndex(if (s.acPowerOn) s.fanLevel else 0)
        showTempReadout(s.tempIdx)
        showFanReadout(if (s.acPowerOn) s.fanLevel else 0)

        seatDrvBtn?.level = s.seatDrv
        seatPsgBtn?.level = s.seatPsg
        tileDefrost?.active = s.defrostOn
        tileRecirc?.active = s.recircOn
        tileAc?.active = s.compressorOn && s.acPowerOn
        tileFront?.active = s.frontBlowOn

        val z = controller.zonesOfMode(s.windMode)
        tileWindshield?.active = (z and ClimateController.Z_WIND) != 0
        tileFace?.active = (z and ClimateController.Z_FACE) != 0
        tileFeet?.active = (z and ClimateController.Z_FEET) != 0

        tileMode?.let { t ->
            if (s.autoMode == ClimateController.MODE_ECO) {
                t.icon = TileIcon.ECO; t.iconTint = null
                t.valueLabel = "ЭКО"; t.valueColor = ClimatePalette.GREEN_TEXT
                t.active = true
            } else {
                t.icon = TileIcon.COMFORT; t.iconTint = ClimatePalette.AMBER
                t.valueLabel = "КОМФОРТ"; t.valueColor = ClimatePalette.AMBER
                t.active = false
            }
        }

        if (s.loadedOnce) {
            body?.animate()?.alpha(1f)?.setDuration(160)?.start()
        }
    }

    private fun sliderColumn(caption: String, readout: TextView, slider: View): LinearLayout {
        val col = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        col.addView(label(caption, 9f, ClimatePalette.TEXT_DIM).apply { letterSpacing = 0.12f },
            LinearLayout.LayoutParams(WRAP, dpi(14f)))
        col.addView(readout, LinearLayout.LayoutParams(MATCH, dpi(34f)))
        col.addView(slider, LinearLayout.LayoutParams(MATCH, 0, 1f).apply { topMargin = dpi(4f) })
        return col
    }

    private fun buttonColumn(caption: String): LinearLayout {
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        col.addView(View(activity), LinearLayout.LayoutParams(MATCH, dpi(14f)))
        col.addView(label(caption, 9f, ClimatePalette.TEXT_DIM).apply {
            letterSpacing = 0.12f
            gravity = Gravity.BOTTOM or Gravity.START
            setPadding(dpi(4f), 0, 0, dpi(4f))
        }, LinearLayout.LayoutParams(MATCH, dpi(34f)))
        return col
    }

    private fun divider(): View = View(activity).apply { setBackgroundColor(ClimatePalette.DIVIDER) }

    private fun glassCard() = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(ClimatePalette.CARD_TOP, ClimatePalette.CARD_MID, ClimatePalette.CARD_BOTTOM)
    ).apply {
        cornerRadius = 0f
        setStroke(dpi(1f), ClimatePalette.STROKE)
    }

    private fun chipBackground() = GradientDrawable().apply {
        setColor(ClimatePalette.TILE_OFF)
        cornerRadius = dp(14f)
        setStroke(dpi(1f), ClimatePalette.STROKE)
    }

    private fun readoutText(sp: Float): TextView = TextView(activity).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTextColor(ClimatePalette.TEXT)
        text = "—"
    }

    private fun label(text: String, sp: Float, color: Int): TextView = TextView(activity).apply {
        this.text = text
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        includeFontPadding = false
        maxLines = 2
    }

    private fun showTempReadout(idx: Int) {
        val tv = tempReadout ?: return
        tv.text = controller.tempText(idx)
        tv.setTextColor(tempSlider?.colorAtIndex(idx) ?: ClimatePalette.TEXT)
    }

    private fun showFanReadout(idx: Int) {
        val tv = fanReadout ?: return
        tv.text = if (idx == 0) "OFF" else idx.toString()
        tv.setTextColor(if (idx == 0) ClimatePalette.TEXT_DIM else fanSlider?.colorAtIndex(idx) ?: ClimatePalette.TEXT)
    }

    private fun startTimer() {
        timerTotalMs = settings.autoCloseSec * 1000L
        timerEndAt = System.currentTimeMillis() + timerTotalMs
        timerJob?.cancel()
        timerJob = scope.launch {
            while (true) {
                val left = timerEndAt - System.currentTimeMillis()
                if (left <= 0) {
                    dismiss()
                    break
                }
                delay(minOf(left, 400L))
            }
        }
        timerLine?.invalidate()
    }

    private fun extendTimer() {
        timerEndAt = System.currentTimeMillis() + timerTotalMs
    }

    private fun remainingFraction(): Float {
        val left = timerEndAt - System.currentTimeMillis()
        return (left.toFloat() / timerTotalMs).coerceIn(0f, 1f)
    }

    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    private fun dp(v: Float): Float = v * activity.resources.displayMetrics.density
    private fun dpi(v: Float): Int = dp(v).toInt()
}