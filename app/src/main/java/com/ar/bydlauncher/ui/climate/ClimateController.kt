package com.ar.bydlauncher.ui.climate

import android.util.Log
import com.ar.bydlauncher.adb.AdbClient
import com.ar.bydlauncher.byd.AutoserviceClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Управление состоянием климат-контроля и оптимизированной отправкой команд через ADB.
 */
class ClimateController(
    private val adb: AdbClient
) {

    companion object {
        private const val TAG = "ClimateController"

        private const val DEV_AC = AutoserviceClient.DEV_AC
        private const val DEV_SETTING = AutoserviceClient.DEV_SETTING

        // FID-ы климата
        private const val FID_DEFROST_READ = 1128267825
        private const val FID_DEFROST_SET = 501219357
        private const val FID_DEFROST_FRONT_READ = 1077936150
        private const val FID_DEFROST_FRONT_SET = 501219362
        private const val FID_RECIRC_READ = 1077936148
        private const val FID_RECIRC_SET = 501219355
        private const val FID_AC_POWER_READ = 1077936144
        private const val FID_AC_POWER_SET = 501219364
        private const val FID_COMPRESSOR_READ = 1077936137
        private const val FID_COMPRESSOR_SET = 501219344
        private const val FID_FAN_READ = 1077936156
        private const val FID_FAN_SET = 501219340
        private const val FID_TEMP_READ = 1077936168
        private const val FID_TEMP_SET = 501219368
        private const val FID_AUTO_AIR_READ = 1301291032
        private const val FID_AUTO_AIR_SET = 1311768588
        private const val FID_WIND_READ = 1077936152
        private const val FID_WIND_SET = 501219336

        // Сиденья
        private const val FID_SEAT_DRV_READ = 1335885835
        private const val FID_SEAT_DRV_SET = 1125122068
        private const val FID_SEAT_PSG_READ = 1335885843
        private const val FID_SEAT_PSG_SET = 1125122076
        private val SEAT_VALUES = intArrayOf(1, 2, 3)

        // Константы температуры и зон
        const val TEMP_MIN = 17
        const val TEMP_MAX = 32
        const val TEMP_STEPS = TEMP_MAX - TEMP_MIN + 3
        private const val TEMP_LO_RAW = 16
        private const val TEMP_HI_RAW = 33

        const val FAN_MAX = 7
        const val Z_WIND = 1
        const val Z_FACE = 2
        const val Z_FEET = 4
        const val MODE_ECO = 1
        const val MODE_COMFORT = 2

        private const val FRESH_MS = 2500L
        private const val BYD_CLIMATE_PKG = "com.byd.airconditioning"
        private const val BYD_CLIMATE_ACT = "com.byd.airconditioning.mainactivity.FullScreenMainActivity"
    }

    data class State(
        val acPowerOn: Boolean = true,
        val fanLevel: Int = 3,
        val tempIdx: Int = 6,
        val compressorOn: Boolean = true,
        val recircOn: Boolean = false,
        val defrostOn: Boolean = false,
        val frontBlowOn: Boolean = false,
        val autoMode: Int = MODE_COMFORT,
        val windMode: Int = 1,
        val seatDrv: Int = 0,
        val seatPsg: Int = 0,
        val loadedOnce: Boolean = false
    )

    var state = State()
        private set

    var onStateChanged: ((State) -> Unit)? = null

    private val ac = AutoserviceClient(adb)
    private val ioScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val cmdMutex = Mutex()

    private var pendingFanJob: Job? = null
    private var pendingTempJob: Job? = null
    private val lastEdit = HashMap<String, Long>()

    private fun updateState(transform: (State) -> State) {
        state = transform(state)
        onStateChanged?.invoke(state)
    }

    private fun mark(key: String) { lastEdit[key] = System.currentTimeMillis() }
    private fun fresh(key: String): Boolean =
        System.currentTimeMillis() - (lastEdit[key] ?: 0L) < FRESH_MS

    // ── Управление температурой ──
    fun setTemp(idx: Int) {
        mark("temp")
        val targetIdx = idx.coerceIn(0, TEMP_STEPS - 1)
        updateState { it.copy(tempIdx = targetIdx) }

        pendingTempJob?.cancel()
        pendingTempJob = ioScope.launch {
            delay(150)
            cmdMutex.withLock {
                log("temp=$targetIdx", ac.setInt(DEV_AC, FID_TEMP_SET, tempRaw(targetIdx)))
            }
        }
    }

    fun adjustTemp(delta: Int) {
        setTemp(state.tempIdx + delta)
    }

    // ── Управление вентилятором ──
    fun setFan(idx: Int) {
        mark("fan")
        val targetIdx = idx.coerceIn(0, FAN_MAX)
        val wasOn = state.acPowerOn
        val newPower = targetIdx > 0
        val newFanLevel = if (targetIdx > 0) targetIdx else state.fanLevel

        updateState { it.copy(acPowerOn = newPower, fanLevel = newFanLevel) }

        pendingFanJob?.cancel()
        pendingFanJob = ioScope.launch {
            delay(150)
            cmdMutex.withLock {
                if (targetIdx == 0) {
                    log("power=0", ac.setInt(DEV_AC, FID_AC_POWER_SET, 0))
                } else {
                    if (!wasOn) {
                        log("power=1", ac.setInt(DEV_AC, FID_AC_POWER_SET, 1))
                        delay(80)
                    }
                    log("fan=$targetIdx", ac.setInt(DEV_AC, FID_FAN_SET, targetIdx))
                }
            }
        }
    }

    fun adjustFan(delta: Int) {
        val current = if (state.acPowerOn) state.fanLevel else 0
        setFan(current + delta)
    }

    fun toggleFanPower() {
        val curPower = state.acPowerOn
        val curFan = state.fanLevel
        setFan(if (curPower && curFan > 0) 0 else if (curFan > 0) curFan else 3)
    }

    // ── Функция тумблеров и сидений ──
    fun cycleSeat(driver: Boolean) {
        val key = if (driver) "seatDrv" else "seatPsg"
        mark(key)
        val current = if (driver) state.seatDrv else state.seatPsg
        val next = (current + 1) % 3

        if (driver) updateState { it.copy(seatDrv = next) }
        else updateState { it.copy(seatPsg = next) }

        sendSet(DEV_SETTING, if (driver) FID_SEAT_DRV_SET else FID_SEAT_PSG_SET, SEAT_VALUES[next])
    }

    fun toggleDefrost() {
        mark("defrost")
        val next = !state.defrostOn
        updateState { it.copy(defrostOn = next) }
        sendSet(DEV_AC, FID_DEFROST_SET, if (next) 1 else 0)
    }

    fun toggleFront() {
        mark("front")
        val next = !state.frontBlowOn
        updateState { it.copy(frontBlowOn = next) }
        sendSet(DEV_AC, FID_DEFROST_FRONT_SET, if (next) 1 else 0)
    }

    fun toggleRecirc() {
        mark("recirc")
        val next = !state.recircOn
        updateState { it.copy(recircOn = next) }
        sendSet(DEV_AC, FID_RECIRC_SET, if (next) 1 else 0)
    }

    fun toggleCompressor() {
        mark("comp")
        val next = !state.compressorOn
        updateState { it.copy(compressorOn = next) }
        sendSet(DEV_AC, FID_COMPRESSOR_SET, if (next) 1 else 0)
    }

    fun toggleZone(zone: Int) {
        val cur = zonesOfMode(state.windMode)
        var z = cur xor zone
        if (z == 0) return
        var m = modeOfZones(z)
        if (m == 0) { z = zone; m = modeOfZones(z) }
        mark("wind")
        updateState { it.copy(windMode = m) }
        sendSet(DEV_AC, FID_WIND_SET, m)
    }

    fun toggleMode() {
        mark("mode")
        val next = if (state.autoMode == MODE_ECO) MODE_COMFORT else MODE_ECO
        updateState { it.copy(autoMode = next) }
        sendSet(DEV_AC, FID_AUTO_AIR_SET, next)
    }

    fun openFactoryApp() {
        ioScope.launch {
            adb.shell("am start -n $BYD_CLIMATE_PKG/$BYD_CLIMATE_ACT")
        }
    }

    // ── Синхронизация с CAN-шиной ──
    suspend fun readAllState() {
        val none = Int.MIN_VALUE
        val r = withContext(Dispatchers.IO) {
            intArrayOf(
                ac.getInt(DEV_AC, FID_DEFROST_READ) ?: none,
                ac.getInt(DEV_AC, FID_RECIRC_READ) ?: none,
                ac.getInt(DEV_AC, FID_COMPRESSOR_READ) ?: none,
                ac.getInt(DEV_AC, FID_AC_POWER_READ) ?: none,
                ac.getInt(DEV_AC, FID_TEMP_READ) ?: none,
                ac.getInt(DEV_AC, FID_FAN_READ) ?: none,
                ac.getInt(DEV_SETTING, FID_SEAT_DRV_READ) ?: none,
                ac.getInt(DEV_SETTING, FID_SEAT_PSG_READ) ?: none,
                ac.getInt(DEV_AC, FID_DEFROST_FRONT_READ) ?: none,
                ac.getInt(DEV_AC, FID_AUTO_AIR_READ) ?: none,
                ac.getInt(DEV_AC, FID_WIND_READ) ?: none
            )
        }

        var s = state
        if (r[0] != none && !fresh("defrost")) s = s.copy(defrostOn = r[0] == 1)
        if (r[8] != none && !fresh("front")) s = s.copy(frontBlowOn = r[8] == 1)
        if (r[1] != none && !fresh("recirc")) s = s.copy(recircOn = r[1] == 1)
        if (r[2] != none && !fresh("comp")) s = s.copy(compressorOn = r[2] != 0)
        if (r[3] != none && !fresh("fan")) s = s.copy(acPowerOn = r[3] == 1)
        if (r[4] != none && !fresh("temp")) s = s.copy(tempIdx = tempIdxFromRaw(r[4]))
        if (r[5] != none && !fresh("fan") && r[5] > 0) s = s.copy(fanLevel = r[5].coerceIn(1, FAN_MAX))
        if (r[6] != none && !fresh("seatDrv")) s = s.copy(seatDrv = seatLevelFromRaw(r[6]))
        if (r[7] != none && !fresh("seatPsg")) s = s.copy(seatPsg = seatLevelFromRaw(r[7]))
        if (r[10] in 1..5 && !fresh("wind")) s = s.copy(windMode = r[10])
        if ((r[9] == MODE_ECO || r[9] == MODE_COMFORT) && !fresh("mode")) s = s.copy(autoMode = r[9])

        s = s.copy(loadedOnce = true)
        updateState { s }
    }

    fun release() {
        pendingFanJob?.cancel()
        pendingTempJob?.cancel()
        ioScope.cancel()
    }

    // ── Помогаторы типов и формул ──
    private fun sendSet(dev: Int, fid: Int, value: Int) {
        ioScope.launch {
            cmdMutex.withLock { log("dev=$dev fid=$fid val=$value", ac.setInt(dev, fid, value)) }
        }
    }

    private fun log(what: String, ok: Boolean) = Log.i(TAG, "set $what ok=$ok")

    fun tempText(idx: Int): String = when (idx) {
        0 -> "LO"
        TEMP_STEPS - 1 -> "HI"
        else -> "${idx + TEMP_MIN - 1}°"
    }

    private fun tempRaw(idx: Int): Int = when (idx) {
        0 -> TEMP_LO_RAW
        TEMP_STEPS - 1 -> TEMP_HI_RAW
        else -> idx + TEMP_MIN - 1
    }

    private fun tempIdxFromRaw(raw: Int): Int = when {
        raw < TEMP_MIN -> 0
        raw > TEMP_MAX -> TEMP_STEPS - 1
        else -> raw - TEMP_MIN + 1
    }

    private fun seatLevelFromRaw(raw: Int): Int = when (raw) {
        SEAT_VALUES[2] -> 2
        SEAT_VALUES[1] -> 1
        else -> 0
    }

    fun zonesOfMode(m: Int): Int = when (m) {
        1 -> Z_FACE
        2 -> Z_FACE or Z_FEET
        3 -> Z_FEET
        4 -> Z_FEET or Z_WIND
        5 -> Z_WIND
        else -> Z_FACE
    }

    private fun modeOfZones(z: Int): Int = when (z) {
        Z_FACE -> 1
        Z_FACE or Z_FEET -> 2
        Z_FEET -> 3
        Z_FEET or Z_WIND -> 4
        Z_WIND -> 5
        else -> 0
    }
}