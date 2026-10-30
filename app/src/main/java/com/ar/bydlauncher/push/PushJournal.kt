package com.ar.bydlauncher.push

import android.content.Context
import android.os.Environment
import android.util.Log
import com.ar.bydlauncher.byd.BatterySnapshot
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Журнал событий с точным временем — чтобы сравнить, КОГДА о событии узнаёт пуш и когда — опрос.
 *
 * Пишет в CSV только «медленные» сигналы (передача, ремни, климат, SOC, остаток энергии, пробег…);
 * шумные (напряжения ячеек, токи, мощности, скорость как число) не пишет.
 *
 *   src = push — событие от демона (время рождения события, а не получения: lag_ms показывает,
 *                сколько оно ехало до приложения);
 *   src = poll — значение изменилось в снимке опроса (приходит из RangeLogger раз в секунду);
 *   src = conn — подключение/обрыв/запуск демона.
 *
 * Одно и то же имя (name) у пуша и опроса — строки сравниваются напрямую по времени.
 * moving = 1, если скорость ≥ 1 км/ч (у пуша выводится из события скорости, у опроса — из снимка).
 * same = 1 у пуша означает, что пришло то же значение, что и в прошлый раз (повторная отправка).
 *
 * Файл: <Download-папка приложения>/push_journal/push_journal_ГГГГ-ММ.csv
 * Координат и персональных данных нет. Запись — в фоновом потоке, ошибки глотаются.
 */
object PushJournal {

    private const val TAG = "PushJournal"
    private const val DIR_NAME = "push_journal"
    private const val MAX_FILE_BYTES = 20L * 1024 * 1024
    private const val KEEP_DAYS = 400
    private const val ODO_STEP_KM = 1.0
    private const val MOVING_KMH = 1.0
    private const val HEADER = "ts_ms,time_local,src,name,fid,val,raw_int,raw_dbl,same,lag_ms,note"

    /** Какие FID пишем в журнал (имена из [PushFids]). */
    private val NAMES = setOf(
        "gearMode", "gearActual", "accStatus", "beltMain", "beltInstr", "beltLf", "bmsState",
        "soc", "soh", "batteryRemainKwh", "evRangeKm", "lifetimeKm", "lifetimeKwh",
        "tempOutside", "tempInside",
        "acPower", "defrostFront", "defrostRear", "recirc", "fanLevel", "compressor", "tempMain",
        "autoAirMode", "windDirection", "seatDriver", "seatPassenger", "compressorW", "drlState",
        "chargeGunState", "chargingType", "chargerConnectState", "chargingCapacityKwh",
        "chargeConnectIndicator", "driveMode", "workMode", "powerState",
        "wiperRelay", "autoWipers", "keyBatteryStatus",
    )
    private val journalFids: Set<Int> by lazy {
        PushFids.all.filter { it.name in NAMES }.map { it.fid }.toSet()
    }
    private val speedFid: Int by lazy { PushFids.all.first { it.name == "speed" }.fid }

    @Volatile private var ctx: Context? = null
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "push-journal").apply { isDaemon = true }
    }

    private val lastPush = ConcurrentHashMap<String, Double>()
    @Volatile private var lastPushMoving: Double? = null

    private val pollLock = Any()
    private val pollLast = HashMap<String, Double>()

    // SimpleDateFormat не потокобезопасен — используется только на потоке executor.
    private val timeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private val monthFmt = SimpleDateFormat("yyyy-MM", Locale.US)

    fun init(context: Context) {
        if (ctx != null) return
        ctx = context.applicationContext
        executor.execute {
            runCatching {
                val dir = dir(context.applicationContext)
                val cutoff = System.currentTimeMillis() - KEEP_DAYS * 86_400_000L
                dir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
                Log.i(TAG, "init, dir=${dir.absolutePath}")
            }
        }
    }

    // ─────────────────────────────────────────────
    //  Источник 1: пуш (из PushHub)
    // ─────────────────────────────────────────────

    /** [evTs] — время рождения события по elapsedRealtime демона, [nowElapsed] — время получения. */
    fun onPushEvent(fid: Int, rawInt: Int, rawDbl: Double, evTs: Long?, nowElapsed: Long) {
        if (ctx == null) return
        try {
            val lag = if (evTs != null) nowElapsed - evTs else null
            val wall = System.currentTimeMillis() - (lag ?: 0L)

            if (fid == speedFid) {
                // Скорость как число — шум; в журнал идёт только переход «стоим ↔ едем».
                val mv = if (rawInt >= MOVING_KMH) 1.0 else 0.0
                if (lastPushMoving != mv) {
                    lastPushMoving = mv
                    post(wall, "push", "moving", fid, mv, rawInt, rawDbl, same = false, lag = lag, note = "")
                }
                return
            }
            if (fid !in journalFids) return

            val name = PushFids.nameOf(fid)
            val value = when {
                name == "lifetimeKm" -> rawInt * 0.1          // сырое значение в 0,1 км
                rawDbl != 0.0 -> rawDbl                         // дробные FID приходят в double
                else -> rawInt.toDouble()
            }
            val prev = lastPush.put(name, value)
            post(wall, "push", name, fid, value, rawInt, rawDbl, same = (prev != null && prev == value), lag = lag, note = "")
        } catch (t: Throwable) {
            Log.w(TAG, "onPushEvent failed: ${t.message}")
        }
    }

    fun conn(note: String) {
        if (ctx == null) return
        post(System.currentTimeMillis(), "conn", "daemon", null, null, null, null, same = false, lag = null, note = note)
    }

    // ─────────────────────────────────────────────
    //  Источник 2: опрос (из RangeLogger, ~1 Гц)
    // ─────────────────────────────────────────────

    /** Пишет строку, только если значение в снимке опроса изменилось. Первый снимок — baseline. */
    fun pollSample(s: BatterySnapshot, nowMs: Long) {
        if (ctx == null) return
        try {
            synchronized(pollLock) {
                pollChange("gearMode", s.gearMode?.toDouble(), nowMs)
                pollChange("gearActual", s.gearActualRaw?.toDouble(), nowMs)
                pollChange("accOn", s.accOn?.let { if (it) 1.0 else 0.0 }, nowMs)
                pollChange("soc", s.socPercent?.toDouble(), nowMs)
                pollChange("beltMain", s.beltMainRaw?.toDouble(), nowMs)
                pollChange("beltInstr", s.beltInstrRaw?.toDouble(), nowMs)
                pollChange("beltLf", s.beltLfRaw?.toDouble(), nowMs)
                pollChange("bmsState", s.bmsState?.toDouble(), nowMs)
                pollChange("tempOutside", s.tempOutsideC?.toDouble(), nowMs)
                pollChange("tempInside", s.tempInsideC?.toDouble(), nowMs)
                pollChange("moving", s.speedKmh?.let { if (it >= MOVING_KMH) 1.0 else 0.0 }, nowMs)
                // Одометр меняется постоянно — пишем не чаще, чем раз в ODO_STEP_KM.
                s.lifetimeKm?.let { odo ->
                    val last = pollLast["odoKm"]
                    if (last == null || abs(odo - last) >= ODO_STEP_KM) {
                        pollLast["odoKm"] = odo.toDouble()
                        post(nowMs, "poll", "odoKm", null, odo.toDouble(), null, null, same = false, lag = null,
                            note = if (last == null) "baseline" else "")
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "pollSample failed: ${t.message}")
        }
    }

    private fun pollChange(name: String, v: Double?, nowMs: Long) {
        if (v == null) return
        val prev = pollLast[name]
        if (prev == null || prev != v) {
            pollLast[name] = v
            post(nowMs, "poll", name, null, v, null, null, same = false, lag = null,
                note = if (prev == null) "baseline" else "")
        }
    }

    // ─────────────────────────────────────────────
    //  Запись
    // ─────────────────────────────────────────────

    private fun post(
        ts: Long, src: String, name: String, fid: Int?, value: Double?,
        rawInt: Int?, rawDbl: Double?, same: Boolean, lag: Long?, note: String,
    ) {
        val c = ctx ?: return
        executor.execute {
            try {
                val file = File(dir(c), "push_journal_${monthFmt.format(Date(ts))}.csv")
                if (file.exists() && file.length() > MAX_FILE_BYTES) return@execute
                val needHeader = !file.exists() || file.length() == 0L
                val line = listOf(
                    ts.toString(),
                    timeFmt.format(Date(ts)),
                    src,
                    name,
                    fid?.toString() ?: "",
                    fmtVal(value),
                    rawInt?.toString() ?: "",
                    rawDbl?.let { fmtVal(it) } ?: "",
                    if (src == "push") (if (same) "1" else "0") else "",
                    lag?.toString() ?: "",
                    note.replace(',', ';'),
                ).joinToString(",")
                file.appendText(if (needHeader) "$HEADER\n$line\n" else "$line\n")
            } catch (t: Throwable) {
                Log.w(TAG, "write failed: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
    }

    private fun fmtVal(v: Double?): String = when {
        v == null -> ""
        v == Math.rint(v) && abs(v) < 1e12 -> v.toLong().toString()
        else -> String.format(Locale.US, "%.3f", v)
    }

    fun dir(c: Context): File {
        val base = c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: c.filesDir
        return File(base, DIR_NAME).apply { mkdirs() }
    }
}