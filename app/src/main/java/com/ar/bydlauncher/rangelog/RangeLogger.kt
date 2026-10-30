package com.ar.bydlauncher.rangelog

import android.content.Context
import android.location.LocationManager
import android.os.Environment
import android.os.SystemClock
import android.util.Log
import com.ar.bydlauncher.adb.AdbClient
import com.ar.bydlauncher.byd.AutoserviceClient
import com.ar.bydlauncher.byd.AutoserviceClient.FieldRequest
import com.ar.bydlauncher.byd.AutoserviceClient.ValueType
import com.ar.bydlauncher.byd.BatterySnapshot
import com.ar.bydlauncher.byd.RangeEstimator
import com.ar.bydlauncher.byd.RouteProfile
import com.ar.bydlauncher.push.PushJournal
import com.ar.bydlauncher.weather.Weather
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.cos

/**
 * Лог для построения модели запаса хода. ВЕРСИЯ 2 (schema = 2) с поддержкой TPMS.
 */
object RangeLogger {

    private const val TAG = "RangeLogger"
    private const val SCHEMA = 2
    private const val DIR_NAME = "range_log"

    private const val DRIVE_WINDOW_MS = 60_000L
    private const val PARK_WINDOW_MS = 5 * 60_000L
    private const val MAX_DT_MS = 5_000L
    private const val SESSION_GAP_MS = 10 * 60_000L
    private const val KEEP_DAYS = 400
    private const val KE_SMOOTH = 0.4
    private const val HEAD_MIN_SPEED_KMH = 5f

    private const val PREFS = "range_log_meta"
    private const val K_SESSION = "session"
    private const val K_LAST_DRIVE_MS = "last_drive_ms"

    private val COLUMNS = listOf(
        "schema", "ts_ms", "time_local", "session", "phase",
        "odo_km", "soc", "soh", "remain_kwh", "life_kwh", "car_range_km",
        "win_s", "win_covered_s", "win_km_odo", "win_km_speed",
        "win_kwh_pos", "win_kwh_neg", "win_avg_kw", "win_avg_kmh", "win_max_kmh", "win_stop_pct",
        "t_out", "t_in", "batt_t_min", "batt_t_max",
        "press_fl", "press_fr", "press_rl", "press_rr",
        "temp_fl", "temp_fr", "temp_rl", "temp_rr",
        "gear", "acc", "hv_v",
        "ac_power", "ac_auto_mode", "ac_set_temp", "fan_level", "recirc",
        "defrost_front", "defrost_rear", "wind_dir_mode", "seat_drv", "seat_psg", "compressor_w",
        "drive_mode", "work_mode", "max_charge_kw", "wiper_relay",
        "forecast_km", "forecast_kwh100", "avg_speed_smooth", "route_profile",
        "wind_ms", "wind_from_deg", "bearing_deg", "wind_head_ms",
        "precip_mm", "snow_cm", "weather_code", "weather_age_min",
        "alt_m", "alt_age_s",
        "win_v3_mean", "win_ke_pos_jkg", "win_ke_neg_jkg", "win_head_ms_mean",
        "spd_now_kmh", "gps_kmh_now", "forecast_factors", "forecast_heater",
    )
    private val HEADER = COLUMNS.joinToString(",")

    private fun i(dev: Int, fid: Int) = FieldRequest(dev, fid, ValueType.INT)
    private fun fl(dev: Int, fid: Int) = FieldRequest(dev, fid, ValueType.FLOAT)

    private val EXTRAS: List<Pair<String, FieldRequest>> = listOf(
        "ac_power" to i(1000, 1077936144),
        "ac_auto_mode" to i(1000, 1301291032),
        "ac_set_temp" to i(1000, 1077936168),
        "fan_level" to i(1000, 1077936156),
        "recirc" to i(1000, 1077936148),
        "defrost_front" to i(1000, 1077936150),
        "defrost_rear" to i(1000, 1128267825),
        "wind_dir_mode" to i(1000, 1077936152),
        "seat_drv" to i(1023, 1335885835),
        "seat_psg" to i(1023, 1335885843),
        "compressor_w" to i(1000, 1031798840),
        "drive_mode" to i(1006, 555745294),
        "work_mode" to i(1006, 874512420),
        "max_charge_kw_raw" to i(1014, 877658136),
        "car_range_km" to i(1014, 1246765118),
        "remain_kwh" to fl(1005, 882901008),
        "wiper_relay" to i(1046, 1336934438),
        "press_fl_raw" to i(1007, -1728052956),
        "press_fr_raw" to i(1007, -1728052952),
        "press_rl_raw" to i(1007, -1728052948),
        "press_rr_raw" to i(1007, -1728052944),
        "temp_fl_raw" to i(1014, 1246797848),
        "temp_fr_raw" to i(1014, 1246797860),
        "temp_rl_raw" to i(1014, 1246797872),
        "temp_rr_raw" to i(1014, 1246797884),
    )

    private class Acc {
        var startMs = 0L
        var lastMs = 0L
        var startActive = false
        var samples = 0
        var coveredMs = 0L
        var kwhPos = 0.0
        var kwhNeg = 0.0
        var powerKwMs = 0.0
        var kmBySpeed = 0.0
        var speedMax = 0f
        var stopMs = 0L
        var tOutSum = 0.0
        var tOutN = 0
        var tInSum = 0.0
        var tInN = 0
        var battMin: Int? = null
        var battMax: Int? = null
        var odoStart: Float? = null
        var last: BatterySnapshot? = null
        var forecastKm = 0
        var forecastCons = 0.0
        var factors = ""
        var heater = false
        var avgSpeed = 0f
        var profile: RouteProfile = RouteProfile.UNKNOWN
        var weather: Weather? = null
        var bearing: Float? = null

        var v3Ms = 0.0
        var kePos = 0.0
        var keNeg = 0.0
        var vSm: Double? = null
        var headSum = 0.0
        var headMs = 0L
    }

    @Volatile private var appContext: Context? = null
    private val lock = Any()
    private var acc = Acc()
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "range-log").apply { isDaemon = true }
    }

    fun init(context: Context) {
        if (appContext != null) return
        appContext = context.applicationContext
        executor.execute {
            runCatching {
                val dir = logDir(context.applicationContext)
                val cutoff = System.currentTimeMillis() - KEEP_DAYS * 86_400_000L
                dir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
                Log.i(TAG, "init v$SCHEMA, dir=${dir.absolutePath}")
            }
        }
    }

    fun onUpdate(
        s: BatterySnapshot,
        est: RangeEstimator.Estimate,
        avgSpeedSmoothedKmh: Float,
        profile: RouteProfile,
        weather: Weather?,
        bearing: Float?,
    ) {
        val factors = try {
            est.factors.joinToString("|") {
                it.label.replace(',', ';').replace('|', '/').replace('\n', ' ') + "=" + it.percent
            }
        } catch (t: Throwable) {
            ""
        }
        ingest(s, est.mainKm, est.consumption, factors, est.heaterWarning, avgSpeedSmoothedKmh, profile, weather, bearing)
    }

    fun onUpdate(
        s: BatterySnapshot,
        forecastKm: Int,
        forecastKwh100: Double,
        avgSpeedSmoothedKmh: Float,
        profile: RouteProfile,
        weather: Weather?,
        bearing: Float?,
    ) {
        ingest(s, forecastKm, forecastKwh100, "", false, avgSpeedSmoothedKmh, profile, weather, bearing)
    }

    private fun ingest(
        s: BatterySnapshot,
        forecastKm: Int,
        forecastKwh100: Double,
        factors: String,
        heater: Boolean,
        avgSpeedSmoothedKmh: Float,
        profile: RouteProfile,
        weather: Weather?,
        bearing: Float?,
    ) {
        val ctx = appContext ?: return
        try {
            val now = System.currentTimeMillis()
            PushJournal.pollSample(s, now)
            val activeNow = isActive(s)
            var done: Acc? = null
            synchronized(lock) {
                var a = acc
                if (a.samples > 0 && a.startActive != activeNow) {
                    done = a
                    a = Acc()
                    acc = a
                }
                if (a.startMs == 0L) {
                    a.startMs = now
                    a.startActive = activeNow
                    a.odoStart = s.lifetimeKm
                }
                val dt = if (a.lastMs == 0L) 0L else minOf(now - a.lastMs, MAX_DT_MS)
                val contiguous = a.lastMs != 0L && now - a.lastMs <= MAX_DT_MS
                a.lastMs = now
                a.samples++
                if (dt > 0) {
                    a.coveredMs += dt
                    val v = s.hvVoltageV
                    val cur = s.hvCurrentA
                    if (v != null && cur != null) {
                        val kw = v * cur / 1000.0
                        if (kw >= 0) a.kwhPos += kw * dt / 3_600_000.0
                        else a.kwhNeg += -kw * dt / 3_600_000.0
                    }
                    s.powerKw?.let { a.powerKwMs += it.toDouble() * dt }
                    val sp = s.speedKmh ?: 0f
                    a.kmBySpeed += sp * dt / 3_600_000.0
                    if (sp > a.speedMax) a.speedMax = sp
                    if (sp < 1f) a.stopMs += dt

                    val vMs = sp / 3.6
                    a.v3Ms += vMs * vMs * vMs * dt
                    val prev = a.vSm
                    if (prev == null) {
                        a.vSm = vMs
                    } else {
                        val next = prev + KE_SMOOTH * (vMs - prev)
                        if (contiguous) {
                            val d = 0.5 * (next * next - prev * prev)
                            if (d > 0) a.kePos += d else a.keNeg += -d
                        }
                        a.vSm = next
                    }
                    val ws = weather?.windSpeedMs
                    val wd = weather?.windDirection
                    if (ws != null && wd != null && bearing != null && sp > HEAD_MIN_SPEED_KMH) {
                        a.headSum += headComponent(ws, wd, bearing) * dt
                        a.headMs += dt
                    }
                }
                s.tempOutsideC?.let { a.tOutSum += it; a.tOutN++ }
                s.tempInsideC?.let { a.tInSum += it; a.tInN++ }
                s.maxBatTempC?.let { t -> a.battMax = maxOf(a.battMax ?: t, t) }
                s.minBatTempC?.let { t -> a.battMin = minOf(a.battMin ?: t, t) }
                a.last = s
                a.forecastKm = forecastKm
                a.forecastCons = forecastKwh100
                a.factors = factors
                a.heater = heater
                a.avgSpeed = avgSpeedSmoothedKmh
                a.profile = profile
                a.weather = weather
                a.bearing = bearing

                val target = if (activeNow) DRIVE_WINDOW_MS else PARK_WINDOW_MS
                if (done == null && now - a.startMs >= target) {
                    done = a
                    acc = Acc()
                }
            }
            val w = done
            if (w != null) executor.execute { writeRow(ctx, w, now) }
        } catch (t: Throwable) {
            Log.w(TAG, "onUpdate failed: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun isActive(s: BatterySnapshot): Boolean =
        s.accOn == true || (s.speedKmh ?: 0f) > 1f || (s.gearMode != null && s.gearMode != 1)

    private fun headComponent(windSpeed: Float, windFromDeg: Float, bearingDeg: Float): Double {
        val ang = ((windFromDeg - bearingDeg + 360f) % 360f).toDouble()
        return windSpeed * cos(Math.toRadians(ang))
    }

    private fun writeRow(ctx: Context, w: Acc, endMs: Long) {
        try {
            val last = w.last ?: return
            if (w.samples < 2) return

            val moving = w.speedMax >= 3f
            val phase = when {
                !w.startActive -> "park"
                moving -> "drive"
                else -> "idle"
            }

            val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            var session = prefs.getInt(K_SESSION, 0)
            val lastDrive = prefs.getLong(K_LAST_DRIVE_MS, 0L)
            if (moving) {
                if (lastDrive == 0L || w.startMs - lastDrive > SESSION_GAP_MS) session++
                prefs.edit().putInt(K_SESSION, session).putLong(K_LAST_DRIVE_MS, endMs).apply()
            }

            val ex = readExtras(ctx)
            val row = HashMap<String, String>()

            row["schema"] = SCHEMA.toString()
            row["ts_ms"] = endMs.toString()
            row["time_local"] = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(endMs))
            row["session"] = session.toString()
            row["phase"] = phase

            row["odo_km"] = fmt(last.lifetimeKm, 1)
            row["soc"] = fmt(last.socPercent, 2)
            row["soh"] = last.sohPercent?.toString() ?: ""
            row["remain_kwh"] = fmt(ex["remain_kwh"] as? Number, 2)
            row["life_kwh"] = fmt(last.lifetimeKwh, 1)
            row["car_range_km"] = (ex["car_range_km"] as? Number)?.toInt()?.toString() ?: ""

            val windowS = (endMs - w.startMs) / 1000.0
            val coveredH = w.coveredMs / 3_600_000.0
            row["win_s"] = fmt(windowS, 0)
            row["win_covered_s"] = fmt(w.coveredMs / 1000.0, 0)
            val odoStart = w.odoStart
            val odoEnd = last.lifetimeKm
            row["win_km_odo"] = if (odoStart != null && odoEnd != null) fmt(odoEnd - odoStart, 2) else ""
            row["win_km_speed"] = fmt(w.kmBySpeed, 3)
            row["win_kwh_pos"] = fmt(w.kwhPos, 4)
            row["win_kwh_neg"] = fmt(w.kwhNeg, 4)
            row["win_avg_kw"] = if (w.coveredMs > 0) fmt(w.powerKwMs / w.coveredMs, 2) else ""
            row["win_avg_kmh"] = if (coveredH > 0) fmt(w.kmBySpeed / coveredH, 1) else ""
            row["win_max_kmh"] = fmt(w.speedMax, 0)
            row["win_stop_pct"] = if (w.coveredMs > 0) fmt(100.0 * w.stopMs / w.coveredMs, 0) else ""

            row["t_out"] = if (w.tOutN > 0) fmt(w.tOutSum / w.tOutN, 1) else ""
            row["t_in"] = if (w.tInN > 0) fmt(w.tInSum / w.tInN, 1) else ""
            row["batt_t_min"] = w.battMin?.toString() ?: ""
            row["batt_t_max"] = w.battMax?.toString() ?: ""

            // TPMS
            row["press_fl"] = (ex["press_fl_raw"] as? Number)?.let { fmt(it.toDouble() / 100.0, 2) } ?: ""
            row["press_fr"] = (ex["press_fr_raw"] as? Number)?.let { fmt(it.toDouble() / 100.0, 2) } ?: ""
            row["press_rl"] = (ex["press_rl_raw"] as? Number)?.let { fmt(it.toDouble() / 100.0, 2) } ?: ""
            row["press_rr"] = (ex["press_rr_raw"] as? Number)?.let { fmt(it.toDouble() / 100.0, 2) } ?: ""

            row["temp_fl"] = (ex["temp_fl_raw"] as? Number)?.let { parseTemp(it.toInt()) } ?: ""
            row["temp_fr"] = (ex["temp_fr_raw"] as? Number)?.let { parseTemp(it.toInt()) } ?: ""
            row["temp_rl"] = (ex["temp_rl_raw"] as? Number)?.let { parseTemp(it.toInt()) } ?: ""
            row["temp_rr"] = (ex["temp_rr_raw"] as? Number)?.let { parseTemp(it.toInt()) } ?: ""

            row["gear"] = last.gearMode?.toString() ?: ""
            row["acc"] = when (last.accOn) { true -> "1"; false -> "0"; null -> "" }
            row["hv_v"] = last.hvVoltageV?.toString() ?: ""

            for (k in listOf(
                "ac_power", "ac_auto_mode", "ac_set_temp", "fan_level", "recirc",
                "defrost_front", "defrost_rear", "wind_dir_mode", "seat_drv", "seat_psg",
                "compressor_w", "drive_mode", "work_mode", "wiper_relay",
            )) {
                row[k] = (ex[k] as? Number)?.toInt()?.toString() ?: ""
            }
            row["max_charge_kw"] = (ex["max_charge_kw_raw"] as? Number)?.let { fmt(it.toDouble() * 0.1, 1) } ?: ""

            row["forecast_km"] = w.forecastKm.toString()
            row["forecast_kwh100"] = fmt(w.forecastCons, 2)
            row["avg_speed_smooth"] = fmt(w.avgSpeed, 1)
            row["route_profile"] = w.profile.name

            val wx = w.weather
            val brg = w.bearing
            row["wind_ms"] = fmt(wx?.windSpeedMs, 1)
            row["wind_from_deg"] = fmt(wx?.windDirection, 0)
            row["bearing_deg"] = fmt(brg, 0)
            val ws = wx?.windSpeedMs
            val wd = wx?.windDirection
            row["wind_head_ms"] = if (ws != null && wd != null && brg != null) {
                fmt(headComponent(ws, wd, brg), 1)
            } else ""
            row["precip_mm"] = fmt(wx?.precipitation, 1)
            row["snow_cm"] = fmt(wx?.snowfall, 1)
            row["weather_code"] = wx?.weatherCode?.toString() ?: ""
            row["weather_age_min"] = wx?.let { fmt((endMs - it.fetchedAtMs) / 60_000.0, 0) } ?: ""

            val fix = lastGpsFix(ctx)
            row["alt_m"] = fmt(fix?.altM, 1)
            row["alt_age_s"] = fmt(fix?.ageS, 0)

            row["win_v3_mean"] = if (w.coveredMs > 0) fmt(w.v3Ms / w.coveredMs, 0) else ""
            row["win_ke_pos_jkg"] = if (w.coveredMs > 0) fmt(w.kePos, 1) else ""
            row["win_ke_neg_jkg"] = if (w.coveredMs > 0) fmt(w.keNeg, 1) else ""
            row["win_head_ms_mean"] = if (w.headMs > 0) fmt(w.headSum / w.headMs, 1) else ""
            row["spd_now_kmh"] = fmt(last.speedKmh, 1)
            row["gps_kmh_now"] = fmt(fix?.speedKmh, 1)
            row["forecast_factors"] = w.factors
            row["forecast_heater"] = if (w.heater) "1" else "0"

            append(ctx, endMs, COLUMNS.joinToString(",") { row[it] ?: "" })
            Log.i(
                TAG,
                "row $phase s=$session km=${row["win_km_odo"]} " +
                        "kwh+=${row["win_kwh_pos"]} v=${row["win_avg_kmh"]} head=${row["win_head_ms_mean"]} " +
                        "climate=${row["ac_power"]}",
            )
        } catch (t: Throwable) {
            Log.w(TAG, "writeRow failed: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun parseTemp(v: Int): String = if (v > 100) "${v - 40}" else "$v"

    private fun readExtras(ctx: Context): Map<String, Any?> {
        return try {
            val adb = AdbClient.get(ctx)
            if (!adb.isConnected()) return emptyMap()
            val res = AutoserviceClient(adb).getBatch(EXTRAS.map { it.second }) ?: return emptyMap()
            EXTRAS.associate { (key, req) -> key to res[req] }
        } catch (t: Throwable) {
            Log.w(TAG, "readExtras failed: ${t.javaClass.simpleName}: ${t.message}")
            emptyMap()
        }
    }

    private class Fix(val altM: Double?, val ageS: Double, val speedKmh: Double?)

    private fun lastGpsFix(ctx: Context): Fix? {
        return try {
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val loc = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) ?: return null
            val ageS = (SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos) / 1e9
            Fix(
                altM = if (loc.hasAltitude()) loc.altitude else null,
                ageS = ageS,
                speedKmh = if (loc.hasSpeed()) loc.speed * 3.6 else null,
            )
        } catch (t: Throwable) {
            null
        }
    }

    private fun logDir(ctx: Context): File {
        val base = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: ctx.filesDir
        return File(base, DIR_NAME).apply { mkdirs() }
    }

    private fun append(ctx: Context, tsMs: Long, line: String) {
        val month = SimpleDateFormat("yyyy-MM", Locale.US).format(Date(tsMs))
        val file = File(logDir(ctx), "range_log_v2_$month.csv")
        val needHeader = !file.exists() || file.length() == 0L
        file.appendText(if (needHeader) "$HEADER\n$line\n" else "$line\n")
    }

    fun readRecentCsv(context: Context, days: Int = 60): String {
        return try {
            val files = logDir(context).listFiles { f ->
                f.name.startsWith("range_log_") && f.name.endsWith(".csv")
            }?.toList() ?: return ""
            if (files.isEmpty()) return ""
            val cutoff = System.currentTimeMillis() - days * 86_400_000L
            val need = COLUMNS.size - 1
            val rows = ArrayList<Pair<Long, String>>()
            for (f in files) {
                f.useLines { lines ->
                    lines.drop(1).forEach { line ->
                        val ts = line.split(',', limit = 3).getOrNull(1)?.toLongOrNull()
                        if (ts != null && ts >= cutoff) {
                            val have = line.count { it == ',' }
                            rows += ts to (if (have < need) line + ",".repeat(need - have) else line)
                        }
                    }
                }
            }
            rows.sortBy { it.first }
            val sb = StringBuilder(HEADER).append('\n')
            for ((_, line) in rows) sb.append(line).append('\n')
            sb.toString()
        } catch (t: Throwable) {
            Log.w(TAG, "readRecentCsv failed: ${t.message}")
            ""
        }
    }

    private fun fmt(v: Number?, digits: Int): String =
        if (v == null) "" else String.format(Locale.US, "%.${digits}f", v.toDouble())
}