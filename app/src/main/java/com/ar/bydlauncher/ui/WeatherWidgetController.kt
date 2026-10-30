package com.ar.bydlauncher.ui

import android.app.Activity
import android.location.Geocoder
import android.location.Location
import android.util.Log
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import coil.ImageLoader
import coil.decode.SvgDecoder
import coil.load
import com.ar.bydlauncher.R
import com.ar.bydlauncher.weather.Weather
import com.ar.bydlauncher.weather.WeatherClient
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Контроллер виджета погоды.
 * Управляет подгрузкой данных Open-Meteo, обратным геокодированием (Nominatim/Geocoder)
 * и отображением температуры / иконок.
 */
class WeatherWidgetController(
    private val activity: Activity,
    private val scope: CoroutineScope
) {

    companion object {
        private const val TAG = "WeatherWidgetController"
        private const val METEO_BASE = "https://cdn.jsdelivr.net/npm/@meteocons/svg@0.1.0/fill/"

        private const val WEATHER_REFRESH_MS = 30 * 60_000L
        private const val WEATHER_RETRY_MS = 15_000L
        private const val WEATHER_MAX_RETRY_MS = 60_000L
    }

    // UI View References
    val weatherCard: View = activity.findViewById(R.id.weatherCard)
    val wIcon: ImageView = activity.findViewById(R.id.wIcon)
    val wLocName: TextView = activity.findViewById(R.id.wLocName)
    val wTemp: TextView = activity.findViewById(R.id.wTemp)
    val wCond: TextView = activity.findViewById(R.id.wCond)
    val wDay: TextView = activity.findViewById(R.id.wDay)
    val wNight: TextView = activity.findViewById(R.id.wNight)
    val wOut: TextView = activity.findViewById(R.id.wOut)
    val wIn: TextView = activity.findViewById(R.id.wIn)
    val wExtra: TextView = activity.findViewById(R.id.wExtra)

    private val coilLoader = ImageLoader.Builder(activity)
        .components { add(SvgDecoder.Factory()) }
        .build()

    @Volatile
    var lastWeather: Weather? = null
        private set

    /**
     * Основной цикл фонового обновления погоды
     */
    suspend fun weatherLoop(
        getLastKnownLocation: () -> Location?,
        gpsReadySignal: Channel<Unit>
    ) {
        while (currentCoroutineContext().isActive) {
            val ok = weatherTickWithRetry(getLastKnownLocation)
            if (ok) {
                withTimeoutOrNull(WEATHER_REFRESH_MS) { gpsReadySignal.receive() }
            } else {
                delay(WEATHER_RETRY_MS)
            }
        }
    }

    private suspend fun weatherTickWithRetry(getLastKnownLocation: () -> Location?): Boolean {
        var attempt = 0
        while (currentCoroutineContext().isActive) {
            attempt++

            val location = getLastKnownLocation()
            if (location == null) {
                Log.w(TAG, "Weather attempt #$attempt: no cached location yet")
                withContext(Dispatchers.Main) { wLocName.text = "Ожидание GPS..." }
                delay(minOf(WEATHER_RETRY_MS * (1L shl minOf(attempt - 1, 4)), WEATHER_MAX_RETRY_MS))
                continue
            }

            val ok = loadWeatherFor(location)
            if (ok) {
                Log.i(TAG, "Weather OK after $attempt attempt(s)")
                return true
            }

            val backoff = minOf(
                WEATHER_RETRY_MS * (1L shl minOf(attempt - 1, 4)),
                WEATHER_MAX_RETRY_MS
            )
            Log.w(TAG, "Weather attempt #$attempt failed, retry in ${backoff / 1000} с...")
            withContext(Dispatchers.Main) {
                wLocName.text = "Погода недоступна, повтор через ${backoff / 1000} с..."
            }
            delay(backoff)
        }
        return false
    }

    private suspend fun loadWeatherFor(location: Location): Boolean {
        val locationName = getLocationName(location)

        withContext(Dispatchers.Main) {
            wLocName.text = locationName
            wCond.text = "Загрузка…"
        }

        val w = WeatherClient.fetch(activity, location.latitude, location.longitude)
        if (w == null) {
            withContext(Dispatchers.Main) { wCond.text = "Нет данных" }
            return false
        }

        lastWeather = w
        Log.i(
            TAG,
            "Weather cached: t=${w.temperature}° " +
                    "wind=${w.windSpeedMs}m/s @${w.windDirection}° " +
                    "precip=${w.precipitation} snow=${w.snowfall} " +
                    "isDay=${w.isDay}"
        )

        withContext(Dispatchers.Main) {
            wLocName.text = locationName
            wTemp.text    = "%.0f°".format(w.temperature)
            wCond.text    = w.description.uppercase()
            wDay.text     = "%.0f°".format(w.tempMax)
            wNight.text   = "%.0f°".format(w.tempMin)
            wOut.text     = "%.0f°".format(w.temperature)

            val windStr = w.windSpeedMs?.let { "💨 %.0f м/с".format(it) }
            val precipStr = when {
                (w.snowfall ?: 0f) > 0.1f -> "❄ %.1f мм".format(w.snowfall)
                (w.precipitation ?: 0f) > 0.1f -> "💧 %.1f мм".format(w.precipitation)
                else -> "💧 0 мм"
            }
            wExtra.text = listOfNotNull(windStr, precipStr).joinToString(" · ")

            val iconFile = weatherIconName(w.icon, w.description)
            val url = METEO_BASE + iconFile

            wIcon.load(url, coilLoader) {
                placeholder(R.drawable.ic_weather_placeholder)
                error(R.drawable.ic_weather_placeholder)
                crossfade(true)
            }
        }
        return true
    }

    private fun weatherIconName(iconRaw: String?, description: String): String {
        val d = (description + " " + (iconRaw ?: "")).lowercase()

        return when {
            d.contains("гроза") || d.contains("thunder")   -> "thunderstorms.svg"
            d.contains("ливень") || d.contains("shower")   -> "rain.svg"
            d.contains("дождь") || d.contains("rain")      -> "rain.svg"
            d.contains("морось") || d.contains("drizzle")  -> "drizzle.svg"
            d.contains("снег") || d.contains("snow")       -> "snow.svg"
            d.contains("иней") || d.contains("sleet")      -> "sleet.svg"
            d.contains("туман") || d.contains("fog")       -> "fog.svg"
            d.contains("облач") || d.contains("cloud")     -> "overcast.svg"
            d.contains("перемен") || d.contains("partly")  -> "partly-cloudy-day.svg"
            else -> "clear-day.svg"
        }
    }

    private suspend fun getLocationName(location: Location): String {
        fetchCityFromNominatim(location.latitude, location.longitude)?.let { return it }
        tryGeocoder(location)?.let { return it }
        return String.format(Locale.US, "%.4f, %.4f", location.latitude, location.longitude)
    }

    private suspend fun fetchCityFromNominatim(lat: Double, lon: Double): String? =
        withContext(Dispatchers.IO) {
            try {
                val url = URL(
                    "https://nominatim.openstreetmap.org/reverse" +
                            "?format=json&lat=$lat&lon=$lon" +
                            "&zoom=10&accept-language=ru"
                )
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 5000
                    readTimeout = 5000
                    setRequestProperty("User-Agent", "BYDLauncher/1.0 (android)")
                }
                if (conn.responseCode != 200) {
                    conn.disconnect()
                    return@withContext null
                }
                val body = conn.inputStream.bufferedReader().readText()
                conn.disconnect()

                val json = JSONObject(body)
                val address = json.optJSONObject("address") ?: return@withContext null

                address.optString("city").takeIf { it.isNotBlank() }
                    ?: address.optString("town").takeIf { it.isNotBlank() }
                    ?: address.optString("village").takeIf { it.isNotBlank() }
                    ?: address.optString("municipality").takeIf { it.isNotBlank() }
                    ?: address.optString("county").takeIf { it.isNotBlank() }
                    ?: address.optString("state").takeIf { it.isNotBlank() }
                    ?: address.optString("country").takeIf { it.isNotBlank() }
            } catch (e: Exception) {
                Log.e(TAG, "Nominatim failed: ${e.message}")
                null
            }
        }

    private suspend fun tryGeocoder(location: Location): String? =
        withContext(Dispatchers.IO) {
            try {
                if (!Geocoder.isPresent()) return@withContext null
                @Suppress("DEPRECATION")
                val geocoder = Geocoder(activity, Locale.getDefault())
                val addresses = geocoder.getFromLocation(location.latitude, location.longitude, 1)
                val address = addresses?.firstOrNull()
                address?.locality
                    ?: address?.subAdminArea
                    ?: address?.adminArea
                    ?: address?.countryName
            } catch (e: Exception) {
                Log.w(TAG, "Geocoder failed: ${e.message}")
                null
            }
        }
}