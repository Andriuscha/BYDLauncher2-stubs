package com.ar.bydlauncher

import android.app.Activity
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import com.ar.bydlauncher.push.PushEvent
import com.ar.bydlauncher.push.PushHub
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.filter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TechActivity : Activity() {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    // ── FID Tester Views ──
    private lateinit var etTestFid: EditText
    private lateinit var btnStartFidTest: Button
    private lateinit var tvTestRawInt: TextView
    private lateinit var tvTestRawHex: TextView
    private lateinit var tvTestRawDbl: TextView
    private lateinit var tvTestHumanValue: TextView
    private lateinit var tvTestFormulaNote: TextView

    @Volatile
    private var activeTestFid: Int? = null

    // ── TPMS Views ──
    private lateinit var tpmsFL: TextView
    private lateinit var tpmsFR: TextView
    private lateinit var tpmsRL: TextView
    private lateinit var tpmsRR: TextView

    // TPMS State Cache
    private var pressFL = "--"; var tempFL = "--"
    private var pressFR = "--"; var tempFR = "--"
    private var pressRL = "--"; var tempRL = "--"
    private var pressRR = "--"; var tempRR = "--"

    // ── BMS & HV Views ──
    private lateinit var tvMaxChargeKw: TextView
    private lateinit var tvMaxDischargeKw: TextView
    private lateinit var tvHvCurrent: TextView
    private lateinit var tvHvVoltage: TextView
    private lateinit var tvBatterySoh: TextView
    private lateinit var tvBatteryRemainKwh: TextView
    private lateinit var tvCellDelta: TextView

    // BMS State Cache
    private var maxCellMv = 0
    private var minCellMv = 0

    // ── Motor & Powertrain Views ──
    private lateinit var tvMotorFront: TextView
    private lateinit var tvInverterFront: TextView
    private lateinit var tvClimatePower: TextView

    // ── Body & Systems Views ──
    private lateinit var tvDoorsStatus: TextView
    private lateinit var tvWiperStatus: TextView
    private lateinit var tvSeatBelts: TextView

    // Doors & Belts Cache
    private var doorRL = false
    private var doorFR = false
    private var beltPassenger = false

    // ── Trip Stats Views ──
    private lateinit var tvTripAvgConsumption: TextView
    private lateinit var tvTripAvgSpeed: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_tech)

        findViewById<TextView>(R.id.techClose).setOnClickListener { finish() }

        initViews()
        setupFidTester()
        subscribeToPushEvents()
    }

    private fun initViews() {
        // FID Tester
        etTestFid = findViewById(R.id.etTestFid)
        btnStartFidTest = findViewById(R.id.btnStartFidTest)
        tvTestRawInt = findViewById(R.id.tvTestRawInt)
        tvTestRawHex = findViewById(R.id.tvTestRawHex)
        tvTestRawDbl = findViewById(R.id.tvTestRawDbl)
        tvTestHumanValue = findViewById(R.id.tvTestHumanValue)
        tvTestFormulaNote = findViewById(R.id.tvTestFormulaNote)

        // TPMS
        tpmsFL = findViewById(R.id.tpmsFL)
        tpmsFR = findViewById(R.id.tpmsFR)
        tpmsRL = findViewById(R.id.tpmsRL)
        tpmsRR = findViewById(R.id.tpmsRR)

        // BMS
        tvMaxChargeKw = findViewById(R.id.tvMaxChargeKw)
        tvMaxDischargeKw = findViewById(R.id.tvMaxDischargeKw)
        tvHvCurrent = findViewById(R.id.tvHvCurrent)
        tvHvVoltage = findViewById(R.id.tvHvVoltage)
        tvBatterySoh = findViewById(R.id.tvBatterySoh)
        tvBatteryRemainKwh = findViewById(R.id.tvBatteryRemainKwh)
        tvCellDelta = findViewById(R.id.tvCellDelta)

        // Powertrain & Climate
        tvMotorFront = findViewById(R.id.tvMotorFront)
        tvInverterFront = findViewById(R.id.tvInverterFront)
        tvClimatePower = findViewById(R.id.tvClimatePower)

        // Body
        tvDoorsStatus = findViewById(R.id.tvDoorsStatus)
        tvWiperStatus = findViewById(R.id.tvWiperStatus)
        tvSeatBelts = findViewById(R.id.tvSeatBelts)

        // Trip
        tvTripAvgConsumption = findViewById(R.id.tvTripAvgConsumption)
        tvTripAvgSpeed = findViewById(R.id.tvTripAvgSpeed)
    }

    private fun setupFidTester() {
        btnStartFidTest.setOnClickListener {
            val input = etTestFid.text.toString().trim()
            val fid = input.toIntOrNull()
            if (fid != null) {
                activeTestFid = fid
                tvTestHumanValue.text = "Ожидание PUSH..."
                tvTestRawInt.text = "int: --"
                tvTestRawHex.text = "hex: 0x--"
                tvTestRawDbl.text = "dbl: --"
            } else {
                tvTestHumanValue.text = "Неверный FID"
            }
        }
    }

    private fun subscribeToPushEvents() {
        scope.launch {
            PushHub.events
                .filter { it.intValue != -10011 && it.intValue != 65535 }
                .collect { event ->
                    if (event.fid == activeTestFid) {
                        updateFidTesterUi(event)
                    }
                    handlePushEvent(event)
                }
        }
    }

    private fun updateFidTesterUi(event: PushEvent) {
        val rawInt = event.intValue
        val rawDbl = event.doubleValue
        val fid = event.fid

        tvTestRawInt.text = "int: $rawInt"
        tvTestRawHex.text = "hex: 0x${Integer.toHexString(rawInt).uppercase()}"
        tvTestRawDbl.text = String.format(Locale.US, "dbl: %.4f", rawDbl)

        val (humanText, formula) = parseToHumanReadable(fid, rawInt, rawDbl)
        tvTestHumanValue.text = humanText
        tvTestFormulaNote.text = "Формула: $formula"
    }

    private fun parseToHumanReadable(fid: Int, rawInt: Int, rawDbl: Double): Pair<String, String> {
        return when {
            rawInt in 2000..4500 -> {
                val volts = rawInt / 1000.0
                Pair(String.format(Locale.US, "%.3f В (Вольты)", volts), "rawInt / 1000.0")
            }

            rawInt in 150..350 && (fid < 0 || fid == 1128267880 || fid == 1128267884 || fid == 1128267888 || fid == 1128267892) -> {
                val bar = rawInt / 100.0
                Pair(String.format(Locale.US, "%.2f bar (Давление)", bar), "rawInt / 100.0")
            }

            rawInt > 100000 -> {
                val km = rawInt / 10.0
                Pair(String.format(Locale.US, "%,.1f км (Пробег)", km), "rawInt / 10.0")
            }

            rawInt in 30..150 && (fid == 1148190752 || fid == 1148190736) -> {
                val tempC = rawInt - 40
                Pair("$tempC °C (Температура)", "rawInt - 40")
            }

            rawDbl != 0.0 -> {
                Pair(String.format(Locale.US, "%.2f (Double)", rawDbl), "Прямое raw_dbl")
            }

            rawInt in 0..10 -> {
                val hexStr = "0x" + Integer.toHexString(rawInt).uppercase()
                Pair("Флаг: $rawInt ($hexStr)", "Enum / Флаг")
            }

            else -> {
                val hexStr = "0x" + Integer.toHexString(rawInt).uppercase()
                Pair("Raw: $rawInt | $hexStr", "Неизвестный FID")
            }
        }
    }

    private fun handlePushEvent(event: PushEvent) {
        val fid = event.fid
        val rawInt = event.intValue
        val rawDbl = event.doubleValue
        val valDbl = if (rawDbl != 0.0) rawDbl else rawInt.toDouble()

        // Берем время получения PUSH-события
        val timeStr = timeFmt.format(Date())

        when (fid) {
            // ── TPMS Давление шин (bar) ──
            -1728052956, 1128267880 -> { pressFL = String.format(Locale.US, "%.2f", valDbl / 100.0); updateTpmsUi() }
            -1728052952, 1128267884 -> { pressFR = String.format(Locale.US, "%.2f", valDbl / 100.0); updateTpmsUi() }
            -1728052948, 1128267888 -> { pressRL = String.format(Locale.US, "%.2f", valDbl / 100.0); updateTpmsUi() }
            -1728052944, 1128267892 -> { pressRR = String.format(Locale.US, "%.2f", valDbl / 100.0); updateTpmsUi() }

            // ── TPMS Температура шин (°C) ──
            1246797848 -> { tempFL = if (rawInt > 100) "${rawInt - 40}" else "$rawInt"; updateTpmsUi() }
            1246797860 -> { tempFR = if (rawInt > 100) "${rawInt - 40}" else "$rawInt"; updateTpmsUi() }
            1246797872 -> { tempRL = if (rawInt > 100) "${rawInt - 40}" else "$rawInt"; updateTpmsUi() }
            1246797884 -> { tempRR = if (rawInt > 100) "${rawInt - 40}" else "$rawInt"; updateTpmsUi() }

            // ── BMS Ограничения Мощности ──
            877658136 -> tvMaxChargeKw.text = String.format(Locale.US, "Макс. заряд: %.1f кВт [%s]", valDbl / 10.0, timeStr)
            877658120 -> tvMaxDischargeKw.text = String.format(Locale.US, "Макс. разряд: %.1f кВт [%s]", valDbl / 10.0, timeStr)

            // ── Электрические параметры ВВБ ──
            1145045016 -> tvHvCurrent.text = String.format(Locale.US, "Ток ВВБ: %.1f А [%s]", valDbl, timeStr)
            1145045000 -> tvHvVoltage.text = String.format(Locale.US, "Напряжение: %.0f В [%s]", valDbl, timeStr)
            1145045032 -> tvBatterySoh.text = "Здоровье ВВБ (SOH): $rawInt% [$timeStr]"
            882901008  -> tvBatteryRemainKwh.text = String.format(Locale.US, "Остаток энергии: %.1f кВт·ч [%s]", valDbl, timeStr)

            // ── Напряжения Ячеек (Разбаланс) ──
            1147142192 -> { maxCellMv = valDbl.toInt(); updateCellDelta(timeStr) }
            1147142160 -> { minCellMv = valDbl.toInt(); updateCellDelta(timeStr) }

            // ── Мотор и Климат ──
            1154482192 -> tvMotorFront.text = "Передний мотор: $rawInt°C [$timeStr]"
            1154482184 -> tvInverterFront.text = "Инвертор: $rawInt°C [$timeStr]"
            1031798840 -> tvClimatePower.text = String.format(Locale.US, "Мощность климата: %.2f кВт [%s]", valDbl / 1000.0, timeStr)

            // ── Двери ──
            692060172 -> { doorRL = (rawInt == 1); updateDoorsUi(timeStr) }
            692060170 -> { doorFR = (rawInt == 1); updateDoorsUi(timeStr) }

            // ── Дворники ──
            1196425224, 1336934438 -> tvWiperStatus.text = if (rawInt == 1) "Дворники: ВКЛ (Взмах) [$timeStr]" else "Дворники: Выключены [$timeStr]"

            // ── Ремни безопасности ──
            1335885843 -> { beltPassenger = (rawInt == 1); updateBeltsUi(timeStr) }

            // ── Метрики поездки ──
            1246761008 -> tvTripAvgConsumption.text = String.format(Locale.US, "Ср. расход: %.1f кВт·ч/100км [%s]", valDbl, timeStr)
            1032871984, 339738632 -> tvTripAvgSpeed.text = String.format(Locale.US, "Ср. скорость: %.0f км/ч [%s]", valDbl, timeStr)
        }
    }

    private fun updateTpmsUi() {
        tpmsFL.text = "ПЛ: $pressFL bar ($tempFL°C)"
        tpmsFR.text = "ПР: $pressFR bar ($tempFR°C)"
        tpmsRL.text = "ЗЛ: $pressRL bar ($tempRL°C)"
        tpmsRR.text = "ЗР: $pressRR bar ($tempRR°C)"
    }

    private fun updateCellDelta(timeStr: String) {
        if (maxCellMv > 0 && minCellMv > 0) {
            val delta = Math.abs(maxCellMv - minCellMv)
            tvCellDelta.text = "Разбаланс ячеек: $delta мВ [$timeStr]"
        }
    }

    private fun updateDoorsUi(timeStr: String) {
        val doors = mutableListOf<String>()
        if (doorFR) doors.add("ПП")
        if (doorRL) doors.add("ЗЛ")

        if (doors.isEmpty()) {
            tvDoorsStatus.text = "Двери: Закрыты [$timeStr]"
            tvDoorsStatus.setTextColor(0xFF28C76F.toInt())
        } else {
            tvDoorsStatus.text = "Двери: Открыты (${doors.joinToString(", ")}) [$timeStr]"
            tvDoorsStatus.setTextColor(0xFFEA5455.toInt())
        }
    }

    private fun updateBeltsUi(timeStr: String) {
        tvSeatBelts.text = if (beltPassenger) "Пассажир: Пристегнут [$timeStr]" else "Пассажир: Не пристегнут [$timeStr]"
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}