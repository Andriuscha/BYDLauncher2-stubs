package com.ar.bydlauncher.byd

import android.content.Context
import android.util.Log
import com.ar.bydlauncher.push.PushEvent
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Расчет чистой химической емкости (Usable Capacity) и SOH батареи.
 * Превалирующий источник энергии — дельта остатка энергии ячеек (batteryRemainKwh).
 * Устойчив к выключению/засыпанию машины во время зарядки и сбоям HAL BYD.
 */
class SohCalculator(
    private val dataFile: File,
    private val nominalKwh: Double = 44.9,
    private val appContext: Context? = null
) {

    data class Measurement(
        val ts: Long,
        val socStart: Double,
        val socEnd: Double,
        val kwhAddedNet: Double,
        val usableCapacityKwh: Double,
        val sohPercent: Double,
        val batTempC: Double?,
        val rejected: Boolean = false,
        val rejectReason: String? = null
    )

    interface ChargingListener {
        fun onChargingFinished(
            startTs: Long, endTs: Long, socStart: Double, socEnd: Double,
            energyKwh: Double, bmsStart: Double?, bmsEnd: Double?, cellTempStart: Double?,
            cellTempEnd: Double?, tempOutsideStart: Double?, tempOutsideEnd: Double?,
            odometerKm: Double?, acDc: String?, accepted: Boolean, rejectReason: String?
        )
    }

    companion object {
        private const val TAG = "SohCalculator"

        // Известные мусорные значения/заглушки BYD HAL (Sentinels)
        private const val INVALID_VALUE = -10011.0
        private const val COMMAND_FAILED = -2147482648.0
        private const val COMMAND_INVALID_VALUE = -2147482645.0

        // Фильтры валидности расчетов
        private const val MIN_DELTA_SOC = 25.0       // Не менее 25% заряда
        private const val MIN_NET_KWH = 3.0          // Не менее 3 кВт·ч чистой энергии
        private const val MIN_BAT_TEMP = -10.0       // Нижний порог температуры ячеек (зима)
        private const val MAX_BAT_TEMP = 38.0        // Верхний порог температуры ячеек
        private const val MAX_PHYSICAL_POWER_KW = 230.0 // Физический предел мощности зарядки (отсечение скачков remainKwh)

        // Порог тока зарядки (в Амперах)
        private const val MIN_CHARGING_CURRENT_A = -2.5f

        // Грациозный интервал ожидания перед закрытием сессии (Debounce)
        private const val DEBOUNCE_DELAY_MS = 60_000L

        /**
         * Проверка показателя датчика на валидность (отсечение фиктивных значений BYD).
         */
        fun isValidSensorValue(value: Double?): Boolean {
            if (value == null || value.isNaN()) return false
            if (value == INVALID_VALUE || value == COMMAND_FAILED || value == COMMAND_INVALID_VALUE) return false
            if (value < 0.0) return false
            if (value > 10000.0) return false // Отсечка байтовых переполнений (65535, 104857.5)
            return true
        }
    }

    var listener: ChargingListener? = null

    private val measurements = mutableListOf<Measurement>()
    private val pendingSessionFile = File(dataFile.parentFile, "pending_charging_session.json")

    // Переменные сессии зарядки
    private var isCharging = false
    private var startTs = 0L
    private var startSoc = 0.0
    private var startRemainKwh: Double? = null
    private var startLifetimeKwh: Double? = null
    private var startBatTemp: Double? = null
    private var startOutTemp: Double? = null
    private var startOdometer: Double? = null

    // Текущие валидированные значения
    private var currentRemainKwh: Double? = null
    private var currentLifetimeKwh: Double? = null

    // Поток для задержки закрытия сессии (Grace check)
    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    private var pendingDebounceTask: ScheduledFuture<*>? = null

    init {
        loadHistory()
        restorePendingSession()
    }

    fun onPushEvent(event: PushEvent) {
        val valDbl = if (event.doubleValue != 0.0) event.doubleValue else event.intValue.toDouble()
        if (!isValidSensorValue(valDbl)) return

        when (event.fid) {
            882901008 -> currentRemainKwh = valDbl
            1032871984 -> currentLifetimeKwh = valDbl
        }
    }

    fun onSnapshot(snap: BatterySnapshot) {
        val snapTs = snap.timestamp

        val rem = snap.batteryRemainKwh?.toDouble()
        if (isValidSensorValue(rem)) {
            currentRemainKwh = rem
        }

        val life = snap.lifetimeKwh?.toDouble()
        if (isValidSensorValue(life)) {
            currentLifetimeKwh = life
        }

        checkAndResolvePendingSessionOnFirstSnapshot(snap)

        val charging = isChargingSnapshot(snap)

        if (charging) {
            // Если пришел сигнал активной зарядки — отменяем таймер отложенного закрытия
            pendingDebounceTask?.cancel(false)
            pendingDebounceTask = null

            if (!isCharging) {
                // ── СТАРТ ЗАРЯДКИ ──
                isCharging = true
                startTs = snapTs
                startSoc = snap.socPercent?.toDouble() ?: 0.0
                startRemainKwh = currentRemainKwh
                startLifetimeKwh = currentLifetimeKwh
                startBatTemp = snap.maxBatTempC?.toDouble()
                startOutTemp = snap.tempOutsideC?.toDouble()
                startOdometer = snap.lifetimeKm?.toDouble()

                savePendingSession()
                Log.i(TAG, "Зарядка началась (пистолет подключен). SOC: $startSoc%, RemainKwh: $startRemainKwh")
            }
        } else if (!charging && isCharging) {
            // ── ПОТЕНЦИАЛЬНЫЙ ФИНИШ ЗАРЯДКИ (Запуск Grace Debounce) ──
            if (pendingDebounceTask == null) {
                Log.i(TAG, "Зафиксировано возможное отключение зарядки. Ожидание $DEBOUNCE_DELAY_MS мс (Grace Debounce)...")
                pendingDebounceTask = scheduler.schedule({
                    synchronized(this) {
                        finalizeChargingSession(snap, snapTs)
                    }
                }, DEBOUNCE_DELAY_MS, TimeUnit.MILLISECONDS)
            }
        }
    }

    private fun finalizeChargingSession(snap: BatterySnapshot, endTs: Long) {
        synchronized(this) {
            pendingDebounceTask = null
            if (!isCharging) return

            val localStartRemain = startRemainKwh
            val localEndRemain = currentRemainKwh

            isCharging = false
            val endSoc = snap.socPercent?.toDouble() ?: 0.0
            val endRemainKwh = currentRemainKwh
            val endLifetimeKwh = currentLifetimeKwh
            val endBatTemp = snap.maxBatTempC?.toDouble()
            val endOutTemp = snap.tempOutsideC?.toDouble()
            val endOdometer = snap.lifetimeKm?.toDouble()

            clearPendingSession()

            val hasPositiveSocDelta = endSoc > startSoc
            val hasPositiveEnergyDelta = (localEndRemain != null && localStartRemain != null && localEndRemain > localStartRemain)

            if (!hasPositiveSocDelta && !hasPositiveEnergyDelta) {
                Log.w(TAG, "Сессия зарядки отменена: отсутствует прирост энергии (startSoc=$startSoc%, endSoc=$endSoc%)")
                return
            }

            processChargingSession(
                startTs = startTs, endTs = endTs,
                socStart = startSoc, socEnd = endSoc,
                remStart = localStartRemain, remEnd = endRemainKwh,
                lifeStart = startLifetimeKwh, lifeEnd = endLifetimeKwh,
                tempStart = startBatTemp, tempEnd = endBatTemp,
                outTempStart = startOutTemp, outTempEnd = endOutTemp,
                odo = endOdometer
            )
        }
    }

    private fun isChargingSnapshot(snap: BatterySnapshot): Boolean {
        val gunConnected = snap.chargingGunConnected
        val current = snap.hvCurrentA ?: 0f

        return if (gunConnected != null) {
            gunConnected && (current < MIN_CHARGING_CURRENT_A || snap.bmsState == 2)
        } else {
            (current < MIN_CHARGING_CURRENT_A) && (snap.bmsState == 2)
        }
    }

    private fun savePendingSession() {
        runCatching {
            val json = JSONObject().apply {
                put("startTs", startTs)
                put("startSoc", startSoc)
                startRemainKwh?.let { put("startRemainKwh", it) }
                startLifetimeKwh?.let { put("startLifetimeKwh", it) }
                startBatTemp?.let { put("startBatTemp", it) }
                startOutTemp?.let { put("startOutTemp", it) }
                startOdometer?.let { put("startOdometer", it) }
            }
            pendingSessionFile.writeText(json.toString())
        }.onFailure { Log.e(TAG, "Failed to save pending charging session", it) }
    }

    private fun restorePendingSession() {
        if (!pendingSessionFile.exists()) return
        runCatching {
            val json = JSONObject(pendingSessionFile.readText())
            startTs = json.optLong("startTs", 0L)
            startSoc = json.optDouble("startSoc", 0.0)

            val rKwh = if (json.has("startRemainKwh")) json.getDouble("startRemainKwh") else null
            startRemainKwh = if (isValidSensorValue(rKwh)) rKwh else null

            val lKwh = if (json.has("startLifetimeKwh")) json.getDouble("startLifetimeKwh") else null
            startLifetimeKwh = if (isValidSensorValue(lKwh)) lKwh else null

            startBatTemp = if (json.has("startBatTemp")) json.getDouble("startBatTemp") else null
            startOutTemp = if (json.has("startOutTemp")) json.getDouble("startOutTemp") else null
            startOdometer = if (json.has("startOdometer")) json.getDouble("startOdometer") else null

            isCharging = true
            Log.i(TAG, "Восстановлена незавершенная сессия зарядки от ${startSoc}% SOC")
        }.onFailure { Log.e(TAG, "Failed to restore pending session", it) }
    }

    private fun clearPendingSession() {
        runCatching {
            if (pendingSessionFile.exists()) {
                pendingSessionFile.delete()
            }
        }
    }

    private fun checkAndResolvePendingSessionOnFirstSnapshot(snap: BatterySnapshot) {
        if (!isCharging || !pendingSessionFile.exists()) return

        val currentlyCharging = isChargingSnapshot(snap)
        if (!currentlyCharging) {
            val snapTs = snap.timestamp
            Log.i(TAG, "Финализация прерванной сессии зарядки при первом снимке!")
            finalizeChargingSession(snap, snapTs)
        }
    }

    private fun processChargingSession(
        startTs: Long, endTs: Long,
        socStart: Double, socEnd: Double,
        remStart: Double?, remEnd: Double?,
        lifeStart: Double?, lifeEnd: Double?,
        tempStart: Double?, tempEnd: Double?,
        outTempStart: Double?, outTempEnd: Double?,
        odo: Double?
    ) {
        val deltaSoc = socEnd - socStart
        val avgTemp = if (tempStart != null && tempEnd != null) (tempStart + tempEnd) / 2.0 else tempEnd

        val netKwh: Double? = when {
            isValidSensorValue(remStart) && isValidSensorValue(remEnd) && remEnd!! > remStart!! -> {
                remEnd - remStart
            }
            isValidSensorValue(lifeStart) && isValidSensorValue(lifeEnd) && lifeEnd!! > lifeStart!! -> {
                lifeEnd - lifeStart
            }
            else -> null
        }

        val durationHours = ((endTs - startTs) / 1000.0) / 3600.0
        val avgPowerKw = if (netKwh != null && durationHours > 0.001) netKwh / durationHours else 0.0

        var rejectReason: String? = null

        if (netKwh == null) {
            rejectReason = "Нет валидных данных счетчиков энергии ВВБ (batteryRemainKwh/lifetimeKwh)"
        } else if (deltaSoc < MIN_DELTA_SOC) {
            rejectReason = "Малый прирост SOC: %.1f%% < %.1f%%".format(deltaSoc, MIN_DELTA_SOC)
        } else if (netKwh < MIN_NET_KWH) {
            rejectReason = "Мало чистой энергии: %.2f кВт·ч < %.1f кВт·ч".format(netKwh, MIN_NET_KWH)
        } else if (avgTemp != null && (avgTemp < MIN_BAT_TEMP || avgTemp > MAX_BAT_TEMP)) {
            rejectReason = "Неоптимальная температура ВВБ: %.1f°C (норма -10...38°C)".format(avgTemp)
        } else if (avgPowerKw > MAX_PHYSICAL_POWER_KW) {
            rejectReason = "Аномальный скачок мощности зарядки: %.1f кВт > %.1f кВт (ошибка гистерезиса)".format(avgPowerKw, MAX_PHYSICAL_POWER_KW)
        }

        val accepted = (rejectReason == null)
        var usableCap = 0.0
        var soh = 0.0

        if (accepted && netKwh != null) {
            usableCap = (netKwh / deltaSoc) * 100.0
            soh = (usableCap / nominalKwh) * 100.0

            val m = Measurement(
                ts = endTs,
                socStart = socStart,
                socEnd = socEnd,
                kwhAddedNet = netKwh,
                usableCapacityKwh = usableCap,
                sohPercent = soh,
                batTempC = avgTemp,
                rejected = false
            )
            measurements.add(m)
            saveHistory()

            Log.i(TAG, "Успешный замер SOH! Чистая ёмкость: %.2f кВт·ч, SOH: %.2f%%".format(usableCap, soh))
        } else {
            val m = Measurement(
                ts = endTs,
                socStart = socStart,
                socEnd = socEnd,
                kwhAddedNet = netKwh ?: 0.0,
                usableCapacityKwh = 0.0,
                sohPercent = 0.0,
                batTempC = avgTemp,
                rejected = true,
                rejectReason = rejectReason
            )
            measurements.add(m)
            saveHistory()

            Log.w(TAG, "Замер SOH отклонен: $rejectReason")
        }

        listener?.onChargingFinished(
            startTs = startTs, endTs = endTs,
            socStart = socStart, socEnd = socEnd,
            energyKwh = netKwh ?: 0.0,
            bmsStart = remStart ?: lifeStart, bmsEnd = remEnd ?: lifeEnd,
            cellTempStart = tempStart, cellTempEnd = tempEnd,
            tempOutsideStart = outTempStart, tempOutsideEnd = outTempEnd,
            odometerKm = odo, acDc = if (deltaSoc > 40 || avgPowerKw > 22.0) "DC" else "AC",
            accepted = accepted, rejectReason = rejectReason
        )
    }

    fun getCurrentSoh(): Double? {
        val valid = measurements.filter { !it.rejected }
        if (valid.isEmpty()) return null
        val recent = valid.takeLast(10)
        return recent.map { it.sohPercent }.average()
    }

    fun getAllMeasurements(): List<Measurement> = measurements.toList()

    private fun loadHistory() {
        measurements.clear()
        if (!dataFile.exists()) return
        runCatching {
            val json = JSONObject(dataFile.readText())
            val arr = json.optJSONArray("measurements") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                measurements.add(
                    Measurement(
                        ts = obj.getLong("ts"),
                        socStart = obj.getDouble("socStart"),
                        socEnd = obj.getDouble("socEnd"),
                        kwhAddedNet = obj.optDouble("kwhAddedNet", obj.optDouble("kwhAdded", 0.0)),
                        usableCapacityKwh = obj.getDouble("usableCapacityKwh"),
                        sohPercent = obj.getDouble("sohPercent"),
                        batTempC = if (obj.has("batTempC")) obj.getDouble("batTempC") else null,
                        rejected = obj.optBoolean("rejected", false),
                        rejectReason = obj.optString("rejectReason", null)
                    )
                )
            }
        }.onFailure { Log.e(TAG, "Failed to load SOH history", it) }
    }

    private fun saveHistory() {
        runCatching {
            val arr = JSONArray()
            measurements.forEach { m ->
                val obj = JSONObject().apply {
                    put("ts", m.ts)
                    put("socStart", m.socStart)
                    put("socEnd", m.socEnd)
                    put("kwhAddedNet", m.kwhAddedNet)
                    put("usableCapacityKwh", m.usableCapacityKwh)
                    put("sohPercent", m.sohPercent)
                    m.batTempC?.let { put("batTempC", it) }
                    put("rejected", m.rejected)
                    m.rejectReason?.let { put("rejectReason", it) }
                }
                arr.put(obj)
            }
            val root = JSONObject().apply { put("measurements", arr) }
            dataFile.writeText(root.toString())
        }.onFailure { Log.e(TAG, "Failed to save SOH history", it) }
    }
}