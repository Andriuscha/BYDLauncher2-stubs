package com.ar.bydlauncher.ui

import android.app.Activity
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import com.ar.bydlauncher.R
import com.ar.bydlauncher.byd.BatterySnapshot
import com.ar.bydlauncher.byd.RangeEstimator
import com.ar.bydlauncher.byd.RangeEstimator.Estimate
import com.ar.bydlauncher.byd.RangeEstimator.Trend
import com.ar.bydlauncher.byd.RangeEstimator.Severity
import com.ar.bydlauncher.push.PushEvent
import java.util.Locale

/**
 * Контроллер виджета BMS Dashboard в левой панели.
 * Отвечает за инициализацию View, первичную отрисовку снимка BMS и реактивные PUSH-обновления.
 */
class BmsDashboardController(private val activity: Activity) {

    // Colors
    private val COLOR_OK      = 0xFF28C76F.toInt()
    private val COLOR_WARN    = 0xFFFF9F43.toInt()
    private val COLOR_BAD     = 0xFFEA5455.toInt()
    private val COLOR_BLUE    = 0xFF2E93FA.toInt()
    private val COLOR_NEUTRAL = 0xFFFFFFFF.toInt()
    private val COLOR_MUTED   = 0xFFB0B4BD.toInt()
    private val BMS_STATE_CHARGING = 1

    // View References
    val bmsSoc: TextView = activity.findViewById(R.id.bmsSoc)
    val bmsPower: TextView = activity.findViewById(R.id.bmsPower)
    val bmsPowerState: TextView = activity.findViewById(R.id.bmsPowerState)
    val bmsRange: TextView = activity.findViewById(R.id.bmsRange)
    val bmsRangeMax: TextView = activity.findViewById(R.id.bmsRangeMax)
    val bmsRangeMin: TextView = activity.findViewById(R.id.bmsRangeMin)
    val bmsRangeFactors: TextView = activity.findViewById(R.id.bmsRangeFactors)
    val bmsCellMax: TextView = activity.findViewById(R.id.bmsCellMax)
    val bmsCellMin: TextView = activity.findViewById(R.id.bmsCellMin)
    val bmsTempMax: TextView = activity.findViewById(R.id.bmsTempMax)
    val bmsTempMin: TextView = activity.findViewById(R.id.bmsTempMin)
    val bmsSoh: TextView = activity.findViewById(R.id.bmsSoh)
    val bmsDelta: TextView = activity.findViewById(R.id.bmsDelta)
    val bmsHv: TextView = activity.findViewById(R.id.bmsHv)
    val bmsCurrent: TextView = activity.findViewById(R.id.bmsCurrent)
    val bmsV12: TextView = activity.findViewById(R.id.bmsV12)
    val bmsTripDistance: TextView = activity.findViewById(R.id.bmsTripDistance)
    val bmsTripConsumption: TextView = activity.findViewById(R.id.bmsTripConsumption)
    val bmsTripEnergy: TextView = activity.findViewById(R.id.bmsTripEnergy)
    val bmsFullRange: TextView = activity.findViewById(R.id.bmsFullRange)
    val bmsOdometer: TextView = activity.findViewById(R.id.bmsOdometer)
    val bmsLifetimeKwh: TextView = activity.findViewById(R.id.bmsLifetimeKwh)
    val bmsRouteProfile: TextView = activity.findViewById(R.id.bmsRouteProfile)
    val bmsRouteProfileBadge: TextView = activity.findViewById(R.id.bmsRouteProfileBadge)
    val bmsKmPerPctTrendIcon: ImageView = activity.findViewById(R.id.bmsKmPerPctTrendIcon)

    // Containers
    val bmsChipTop: View = activity.findViewById(R.id.bmsChipTop)
    val bmsChipMiddle: View = activity.findViewById(R.id.bmsChipMiddle)
    val bmsChipBottom: View = activity.findViewById(R.id.bmsChipBottom)
    val sohBlock: View = activity.findViewById(R.id.sohBlock)

    /**
     * Обработка реактивных событий PUSH из PushHub с фильтрацией сентинелов
     * и безопасным извлечением float/double значений.
     */
    fun handlePushEvent(event: PushEvent, onSohOemUpdated: (Int) -> Unit) {
        val fid = event.fid
        val rawInt = event.intValue
        val rawDbl = event.doubleValue

        // Фильтр от сентинелов CAN-демона (0xffffd8e5 / -10011 и 0x0000ffff / 65535)
        if (rawInt == -10011 || rawInt == 65535) return

        // Безопасное получение вещественного значения (fallback на rawDbl)
        val valDbl = if (rawDbl != 0.0) rawDbl else rawInt.toDouble()

        when (fid) {
            1246777400 -> { // soc (заряд ВВБ): забираем valDbl, т.к. rawInt равен 0
                val soc = valDbl.toInt()
                bmsSoc.text = soc.toString()
                bmsSoc.setTextColor(
                    when {
                        soc > 60 -> COLOR_OK
                        soc > 30 -> COLOR_WARN
                        else     -> COLOR_BAD
                    }
                )
            }
            1145045032 -> { // soh
                bmsSoh.text = "$rawInt%"
                onSohOemUpdated(rawInt)
            }
            1147142192 -> { // maxCellV (мВ -> В)
                val maxV = valDbl / 1000.0
                bmsCellMax.text = String.format(Locale.US, "%.3f", maxV)
                updateCellDeltaUi()
            }
            1147142160 -> { // minCellV (мВ -> В)
                val minV = valDbl / 1000.0
                bmsCellMin.text = String.format(Locale.US, "%.3f", minV)
                updateCellDeltaUi()
            }
            1148190752 -> bmsTempMax.text = "${rawInt - 40}"
            1148190736 -> bmsTempMin.text = "${rawInt - 40}"
            1145045000 -> bmsHv.text = String.format(Locale.US, "%.0f В", valDbl)
            1145045016 -> bmsCurrent.text = String.format(Locale.US, "%.0f А", Math.abs(valDbl))
            1128267816 -> { // voltage12v (малый АКБ 12V)
                bmsV12.text = String.format(Locale.US, "%.2f", valDbl)
            }
            1246765072 -> { // lifetimeKm (пробег в 100м -> км)
                val odoKm = valDbl / 10.0
                bmsOdometer.text = String.format(Locale.US, "%,.1f", odoKm)
            }
            1032871984 -> bmsLifetimeKwh.text = String.format(Locale.US, "%.1f", valDbl)
            339738656 -> { // powerKw
                val pKw = valDbl
                val absKw = Math.abs(pKw)
                bmsPower.text = when {
                    absKw >= 10.0 -> String.format(Locale.US, "%+.1f", pKw)
                    else          -> String.format(Locale.US, "%+.2f", pKw)
                }
                when {
                    pKw > 0.2 -> {
                        bmsPower.setTextColor(COLOR_WARN)
                        bmsPowerState.text = "РАЗРЯД"
                        bmsPowerState.setTextColor(COLOR_WARN)
                    }
                    pKw < -0.2 -> {
                        bmsPower.setTextColor(COLOR_BLUE)
                        bmsPowerState.text = "РЕКУПЕРАЦИЯ"
                        bmsPowerState.setTextColor(COLOR_BLUE)
                    }
                    else -> {
                        bmsPower.setTextColor(COLOR_NEUTRAL)
                        bmsPowerState.text = "ПОКОЙ"
                        bmsPowerState.setTextColor(COLOR_MUTED)
                    }
                }
            }
        }
    }

    /**
     * Первичная отрисовка снимка BMS из опроса (fallback при старте)
     */
    fun updateFromSnapshot(s: BatterySnapshot, est: Estimate, sinceFullChargeKm: Double?) {
        val soc: Int = (s.socPercent ?: 0f).toInt()
        bmsSoc.text = soc.toString()
        bmsSoc.setTextColor(
            when {
                soc > 60 -> COLOR_OK
                soc > 30 -> COLOR_WARN
                else     -> COLOR_BAD
            }
        )

        val powerKw: Double? = if (s.hvVoltageV != null && s.hvCurrentA != null) {
            s.hvVoltageV.toDouble() * s.hvCurrentA.toDouble() / 1000.0
        } else null

        val isChargingFromStation = (s.bmsState == BMS_STATE_CHARGING)

        if (powerKw != null) {
            val absKw = Math.abs(powerKw)
            bmsPower.text = when {
                absKw >= 10.0 -> String.format(Locale.US, "%+.1f", powerKw)
                else          -> String.format(Locale.US, "%+.2f", powerKw)
            }
            when {
                isChargingFromStation -> {
                    bmsPower.setTextColor(COLOR_OK)
                    bmsPowerState.text = "ЗАРЯДКА"
                    bmsPowerState.setTextColor(COLOR_OK)
                }
                powerKw > 0.2 -> {
                    bmsPower.setTextColor(COLOR_WARN)
                    bmsPowerState.text = "РАЗРЯД"
                    bmsPowerState.setTextColor(COLOR_WARN)
                }
                powerKw < -0.2 -> {
                    bmsPower.setTextColor(COLOR_BLUE)
                    bmsPowerState.text = "РЕКУПЕРАЦИЯ"
                    bmsPowerState.setTextColor(COLOR_BLUE)
                }
                else -> {
                    bmsPower.setTextColor(COLOR_NEUTRAL)
                    bmsPowerState.text = "ПОКОЙ"
                    bmsPowerState.setTextColor(COLOR_MUTED)
                }
            }
        } else {
            bmsPower.text = "—"
            bmsPower.setTextColor(COLOR_MUTED)
            if (isChargingFromStation) {
                bmsPowerState.text = "ЗАРЯДКА"
                bmsPowerState.setTextColor(COLOR_OK)
            } else {
                bmsPowerState.text = "нет данных"
                bmsPowerState.setTextColor(COLOR_MUTED)
            }
        }

        bmsSoh.text = "${s.sohPercent ?: 0}%"
        s.lifetimeKm?.let { bmsOdometer.text = String.format(Locale.US, "%,.1f", it) } ?: run { bmsOdometer.text = "—" }
        s.lifetimeKwh?.let { bmsLifetimeKwh.text = String.format(Locale.US, "%.1f", it) } ?: run { bmsLifetimeKwh.text = "—" }

        bmsRange.text = est.mainKm.toString()
        bmsRangeMax.text = est.kmPerPctCurrent?.let { String.format(Locale.US, "%.1f", it) } ?: "—"
        bmsRangeMin.text = est.kmPerPctWeekAvg?.let { String.format(Locale.US, "%.1f", it) } ?: "—"

        val trendColor = when (est.kmPerPctTrend) {
            Trend.UP   -> COLOR_OK
            Trend.DOWN -> COLOR_BAD
            else       -> COLOR_MUTED
        }
        bmsRangeMin.setTextColor(trendColor)

        val trendIconRes = when (est.kmPerPctTrend) {
            Trend.UP   -> R.drawable.ic_trend_up
            Trend.DOWN -> R.drawable.ic_trend_down
            else       -> R.drawable.ic_trend_flat
        }
        bmsKmPerPctTrendIcon.setImageResource(trendIconRes)
        bmsRange.setTextColor(if (est.heaterWarning) COLOR_WARN else COLOR_NEUTRAL)

        if (est.favorable) {
            bmsRangeFactors.visibility = View.VISIBLE
            bmsRangeFactors.text = "✓ БЛАГОПРИЯТНЫЕ УСЛОВИЯ"
            bmsRangeFactors.setTextColor(COLOR_OK)
        } else if (est.factors.isEmpty()) {
            bmsRangeFactors.text = ""
            bmsRangeFactors.visibility = View.GONE
        } else {
            bmsRangeFactors.visibility = View.VISIBLE
            bmsRangeFactors.text = est.factors.joinToString(" · ") {
                "${if (it.percent >= 0) "+" else ""}${it.percent}% ${it.label}"
            }
            val worst = est.factors.maxByOrNull { Math.abs(it.percent) }
            bmsRangeFactors.setTextColor(
                when (worst?.severity) {
                    Severity.BAD  -> COLOR_BAD
                    Severity.WARN -> COLOR_WARN
                    else          -> COLOR_MUTED
                }
            )
        }

        bmsCellMax.text = s.maxCellV?.let { String.format(Locale.US, "%.3f", it) } ?: "—"
        bmsCellMin.text = s.minCellV?.let { String.format(Locale.US, "%.3f", it) } ?: "—"

        val deltaMv = s.cellDeltaMv ?: 0
        bmsDelta.text = "$deltaMv мВ"
        bmsDelta.setTextColor(
            when {
                deltaMv < 10 -> COLOR_OK
                deltaMv < 30 -> COLOR_WARN
                else         -> COLOR_BAD
            }
        )

        bmsTempMax.text = s.maxBatTempC?.toString() ?: "—"
        bmsTempMin.text = s.minBatTempC?.toString() ?: "—"
        bmsHv.text = s.hvVoltageV?.let { "$it В" } ?: "— В"
        bmsCurrent.text = s.hvCurrentA?.let { String.format(Locale.US, "%.0f А", Math.abs(it)) } ?: "— А"
        bmsV12.text = s.voltage12v?.let { String.format(Locale.US, "%.2f", it) } ?: "—"

        bmsFullRange.text = when {
            sinceFullChargeKm == null -> "— км"
            else -> String.format(Locale.US, "%.0f км", sinceFullChargeKm)
        }
    }

    private fun updateCellDeltaUi() {
        val maxV = bmsCellMax.text.toString().toDoubleOrNull() ?: return
        val minV = bmsCellMin.text.toString().toDoubleOrNull() ?: return
        val deltaMv = Math.round((maxV - minV) * 1000).toInt()

        bmsDelta.text = "$deltaMv мВ"
        bmsDelta.setTextColor(
            when {
                deltaMv < 10 -> COLOR_OK
                deltaMv < 30 -> COLOR_WARN
                else         -> COLOR_BAD
            }
        )
    }
}