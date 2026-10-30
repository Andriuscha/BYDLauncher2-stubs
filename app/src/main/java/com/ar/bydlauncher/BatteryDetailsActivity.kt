package com.ar.bydlauncher

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.ar.bydlauncher.byd.SohCalculator
import com.ar.bydlauncher.db.ChargingRecord
import com.ar.bydlauncher.db.ChargingRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Детальный экран состояния батареи.
 * Загружает замеры и историю зарядок напрямую через ChargingRepository.
 */
class BatteryDetailsActivity : Activity() {

    companion object {
        /** Кэш текущего OEM SOH и номинала (пробрасывается из сервиса/БМС) */
        @Volatile
        var cachedCurrentSoh: Double? = null

        @Volatile
        var cachedNominalKwh: Double = 44.9

        @Volatile
        var cachedSohOem: Int? = null

        // Цветовая палитра экрана
        private const val COLOR_SUCCESS = 0xFF28C76F.toInt()  // Зелёный
        private const val COLOR_INFO    = 0xFF2E93FA.toInt()  // Голубой
        private const val COLOR_WARNING = 0xFFFF9F43.toInt()  // Янтарный
        private const val COLOR_DANGER  = 0xFFEA5455.toInt()  // Красный
        private const val COLOR_TEXT_MUTED = 0xFFB0B4BD.toInt()
        private const val COLOR_TEXT_SECONDARY = 0xFF8E939D.toInt()
    }

    private val activityScope = CoroutineScope(Dispatchers.Main + Job())

    private lateinit var listContainer: LinearLayout
    private lateinit var tvSummarySoh: TextView
    private lateinit var tvSummaryOem: TextView
    private lateinit var tvSummaryCapacity: TextView
    private lateinit var tvSummaryCount: TextView
    private lateinit var tvSummaryLastDate: TextView
    private lateinit var tvSummaryDiff: TextView

    private val dateFmt = SimpleDateFormat("dd.MM.yy HH:mm", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_battery_details)

        // Полноэкранный режим
        window.setFlags(
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        )

        listContainer     = findViewById(R.id.detailsList)
        tvSummarySoh      = findViewById(R.id.detailsSummarySoh)
        tvSummaryOem      = findViewById(R.id.detailsSummaryOem)
        tvSummaryCapacity = findViewById(R.id.detailsSummaryCapacity)
        tvSummaryCount    = findViewById(R.id.detailsSummaryCount)
        tvSummaryLastDate = findViewById(R.id.detailsSummaryLastDate)
        tvSummaryDiff     = findViewById(R.id.detailsSummaryDiff)

        // Кнопка «назад»
        findViewById<View>(R.id.detailsClose).setOnClickListener { finish() }

        loadDataFromDatabase()
    }

    private fun loadDataFromDatabase() {
        activityScope.launch {
            val measurements = withContext(Dispatchers.IO) {
                val repository = ChargingRepository(applicationContext)
                val records = repository.getAll()
                mapRecordsToMeasurements(records)
            }
            render(measurements)
        }
    }

    /**
     * Конвертация записей зарядок (ChargingRecord) в замеры SOH
     */
    private fun mapRecordsToMeasurements(records: List<ChargingRecord>): List<SohCalculator.Measurement> {
        return records.map { r ->
            // Расчет чистого прироста по остатку ячеек (Net) или через bmsDelta
            val netKwhAdded = r.bmsDelta ?: r.energyVehicleKwh

            val startSoc = r.startSoc?.toDouble() ?: 0.0
            val endSoc = r.endSoc?.toDouble() ?: 0.0
            val deltaSoc = endSoc - startSoc

            // Средняя температура ячеек за сессию
            val avgTemp = when {
                r.cellTempStartC != null && r.cellTempEndC != null -> (r.cellTempStartC + r.cellTempEndC) / 2.0
                r.cellTempEndC != null -> r.cellTempEndC
                else -> r.cellTempStartC
            }

            val isTempValid = avgTemp == null || (avgTemp in -10.0..38.0)

            // Валидность по правилам SohCalculator
            val isValid = deltaSoc >= 25.0 && netKwhAdded >= 3.0 && isTempValid

            val calculatedCapacity = if (deltaSoc > 0) (netKwhAdded / deltaSoc) * 100.0 else 0.0
            val calculatedSoh = if (cachedNominalKwh > 0) (calculatedCapacity / cachedNominalKwh) * 100.0 else 0.0

            SohCalculator.Measurement(
                ts = r.endedAt ?: r.startedAt,
                socStart = startSoc,
                socEnd = endSoc,
                kwhAddedNet = netKwhAdded,
                usableCapacityKwh = calculatedCapacity,
                sohPercent = calculatedSoh,
                batTempC = avgTemp,
                rejected = !isValid,
                rejectReason = when {
                    deltaSoc < 25.0 -> "ΔSOC < 25%"
                    netKwhAdded < 3.0 -> "Прирост < 3.0 кВт·ч"
                    !isTempValid -> "Темп. ВВБ вне (-10…38°C)"
                    else -> null
                }
            )
        }
    }

    private fun render(measurements: List<SohCalculator.Measurement>) {
        val valid = measurements.filter { !it.rejected }
        val all   = measurements

        val calculatedCurrentSoh = valid.firstOrNull()?.sohPercent ?: cachedCurrentSoh

        // ── Сводка ──
        tvSummarySoh.text = calculatedCurrentSoh?.let { "%.1f%%".format(it) } ?: "—"
        tvSummaryOem.text = cachedSohOem?.let { "$it%" } ?: "—"
        tvSummaryCount.text = "${valid.size} / ${all.size}"

        val lastValid = valid.firstOrNull()
        tvSummaryCapacity.text = lastValid?.let {
            "%.2f / %.1f кВт·ч".format(it.usableCapacityKwh, cachedNominalKwh)
        } ?: "—"

        tvSummaryLastDate.text = lastValid?.let {
            dateFmt.format(Date(it.ts))
        } ?: "нет замеров"

        if (calculatedCurrentSoh != null && cachedSohOem != null) {
            val diff = calculatedCurrentSoh - cachedSohOem!!
            val sign = if (diff >= 0) "+" else ""
            tvSummaryDiff.text = "%s%.1f%%".format(sign, diff)
            tvSummaryDiff.setTextColor(
                when {
                    Math.abs(diff) < 2.0 -> COLOR_SUCCESS
                    Math.abs(diff) < 5.0 -> COLOR_WARNING
                    else                 -> COLOR_DANGER
                }
            )
        } else {
            tvSummaryDiff.text = "—"
        }

        // ── Список замеров ──
        listContainer.removeAllViews()

        if (all.isEmpty()) {
            val empty = TextView(this).apply {
                text = "Замеров в базе пока нет.\n\nSOH рассчитывается автоматически\nпосле каждой зарядной сессии:\n\n• ΔSOC ≥ 25%\n• Прирост энергии ≥ 3.0 кВт·ч\n• Температура ВВБ: -10…+38°C"
                setTextColor(COLOR_TEXT_MUTED)
                textSize = 12f
                setPadding(24, 24, 24, 24)
                gravity = Gravity.CENTER
            }
            listContainer.addView(empty)
            return
        }

        val header = TextView(this).apply {
            text = "ЖУРНАЛ ЗАМЕРОВ (ИЗ БД)"
            setTextColor(COLOR_TEXT_MUTED)
            textSize = 11f
            letterSpacing = 0.08f
            setPadding(0, 8, 0, 12)
            typeface = Typeface.MONOSPACE
        }
        listContainer.addView(header)

        all.sortedByDescending { it.ts }.forEach { m ->
            listContainer.addView(buildRow(m))
        }
    }

    private fun buildRow(m: SohCalculator.Measurement): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(14, 12, 14, 12)
            background = getDrawable(R.drawable.bg_chip)

            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.bottomMargin = (6 * resources.displayMetrics.density).toInt()
            layoutParams = lp
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val tvDate = TextView(this).apply {
            text = dateFmt.format(Date(m.ts))
            setTextColor(COLOR_TEXT_MUTED)
            textSize = 11f
            typeface = Typeface.MONOSPACE
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        topRow.addView(tvDate)

        val tvSoh = TextView(this).apply {
            if (m.rejected) {
                text = "ОТКЛОНЁН"
                setTextColor(COLOR_DANGER)
                textSize = 12f
            } else {
                text = "%.1f%%".format(m.sohPercent)
                setTextColor(
                    when {
                        m.sohPercent >= 95 -> COLOR_SUCCESS
                        m.sohPercent >= 85 -> COLOR_INFO
                        m.sohPercent >= 75 -> COLOR_WARNING
                        else               -> COLOR_DANGER
                    }
                )
                textSize = 16f
            }
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
        }
        topRow.addView(tvSoh)

        root.addView(topRow)

        val tvDetails = TextView(this).apply {
            if (m.rejected) {
                text = "Причина: ${m.rejectReason ?: "—"}"
                setTextColor(COLOR_DANGER)
            } else {
                val tempStr = m.batTempC?.let { " · %.1f°C".format(it) } ?: ""
                text = "SOC: %.0f→%.0f%%   ·   +%.2f кВт·ч   ·   ёмкость: %.2f кВт·ч%s"
                    .format(m.socStart, m.socEnd, m.kwhAddedNet, m.usableCapacityKwh, tempStr)
                setTextColor(COLOR_TEXT_SECONDARY)
            }
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setPadding(0, 6, 0, 0)
        }
        root.addView(tvDetails)

        return root
    }
}