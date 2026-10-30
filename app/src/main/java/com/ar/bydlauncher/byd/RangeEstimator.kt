package com.ar.bydlauncher.byd

import com.ar.bydlauncher.db.DayStats
import com.ar.bydlauncher.weather.Weather
import java.util.Calendar

class RangeEstimator {

    companion object {
        const val NOMINAL_KWH = 44.9
        const val DEFAULT_CONSUMPTION = 13.5 // Если вообще нет данных

        // Пороги для heaterWarning
        const val HEATER_SOC_THRESHOLD = 30f
        const val HEATER_CELLV_THRESHOLD = 3.0
        const val HEATER_TEMP_THRESHOLD = 0

        // EMA сглаживание для прогноза
        private const val EMA_ALPHA = 0.15f
    }

    data class Factor(
        val label: String,
        val percent: Int,
        val severity: Severity
    )

    enum class Severity { OK, WARN, BAD }
    enum class Trend { UP, DOWN, FLAT }

    data class Estimate(
        val mainKm: Int,
        val consumption: Double,
        val heaterWarning: Boolean,
        val factors: List<Factor>,
        val favorable: Boolean,
        val routeProfile: RouteProfile,
        val kmPerPctCurrent: Double?,
        val kmPerPctWeekAvg: Double?,
        val kmPerPctTrend: Trend
    )

    // Внутренняя переменная для сглаживания
    private var smoothedMainKm: Float = 0f

    fun estimate(
        socPercent: Float,
        sohPercent: Int?,
        tempOutsideC: Int?,
        avgSpeedKmh: Float,
        maxCellV: Double? = null,
        battTempC: Int? = null,
        weather: Weather? = null,
        carBearing: Float? = null,
        routeProfile: RouteProfile = RouteProfile.UNKNOWN,
        dailyStats: List<DayStats>
    ): Estimate {

        val soc = socPercent
        val soh = sohPercent ?: 100

        // 1. Вычисляем доступную энергию
        val realCapacityKwh = NOMINAL_KWH * (soh / 100.0)
        val availableKwh = realCapacityKwh * (soc / 100.0)

        // 2. Находим статистику за сегодня, вчера и позавчера
        val todayStart = getTodayStart()
        val yesterdayStart = todayStart - 24 * 60 * 60 * 1000L
        val dayBeforeStart = yesterdayStart - 24 * 60 * 60 * 1000L

        val today = dailyStats.find { it.startOfDayMs == todayStart }
        val yesterday = dailyStats.find { it.startOfDayMs == yesterdayStart }
        val dayBefore = dailyStats.find { it.startOfDayMs == dayBeforeStart }

        fun getCons(stats: DayStats?): Double? {
            if (stats == null || stats.totalDistanceKm < 0.1) return null
            return (stats.totalEnergyKwh / stats.totalDistanceKm) * 100.0
        }

        var cToday = getCons(today)
        val cYesterday = getCons(yesterday)
        val cDayBefore = getCons(dayBefore)

        // Защита от скачков: если сегодня проехали мало (< 15 км),
        // сильно занижаем вес текущего расхода, чтобы не ломать прогноз
        if (today != null && today.totalDistanceKm < 15.0 && cToday != null) {
            // Смешиваем с дефолтным, чтобы сгладить
            cToday = (cToday * 0.5) + (DEFAULT_CONSUMPTION * 0.5)
        }

        // 3. Считаем базовый расход по весам
        var baseConsumption = DEFAULT_CONSUMPTION

        if (today != null && today.totalDistanceKm > 10.0 && cToday != null) {
            // Есть статистика за сегодня (>10 км): 50% сегодня, 35% вчера, 15% позавчера
            var sumWeights = 0.5
            var sumCons = cToday * 0.5

            if (cYesterday != null) {
                sumCons += cYesterday * 0.35
                sumWeights += 0.35
            }
            if (cDayBefore != null) {
                sumCons += cDayBefore * 0.15
                sumWeights += 0.15
            }
            baseConsumption = sumCons / sumWeights
        } else {
            // Нет статистики за сегодня: 70% вчера, 30% позавчера
            var sumWeights = 0.0
            var sumCons = 0.0

            if (cYesterday != null) {
                sumCons += cYesterday * 0.7
                sumWeights += 0.7
            }
            if (cDayBefore != null) {
                sumCons += cDayBefore * 0.3
                sumWeights += 0.3
            }

            if (sumWeights > 0) {
                baseConsumption = sumCons / sumWeights
            }
        }

        // 4. Накладываем погодные штрафы с учетом профиля
        val windRes = windCoefficient(weather, carBearing, routeProfile, avgSpeedKmh)
        val precipK = precipCoefficient(weather, routeProfile)

        val finalConsumption = baseConsumption * windRes.first * precipK

        // 5. Расчет "сырого" прогноза
        val rawMainKm = if (finalConsumption > 0.1) {
            (availableKwh / finalConsumption * 100).toFloat()
        } else 0f

        // 6. Сглаживание (EMA)
        if (smoothedMainKm <= 0f) {
            smoothedMainKm = rawMainKm
        } else {
            smoothedMainKm = smoothedMainKm * (1f - EMA_ALPHA) + rawMainKm * EMA_ALPHA
        }

        val mainKm = Math.round(smoothedMainKm)

        // 7. Факторы для UI
        val factors = mutableListOf<Factor>()
        if (windRes.first > 1.01) {
            factors.add(Factor("ВСТРЕЧНЫЙ ВЕТЕР", ((windRes.first - 1) * 100).toInt(), Severity.WARN))
        } else if (windRes.first < 0.99) {
            factors.add(Factor("ПОПУТНЫЙ ВЕТЕР", ((windRes.first - 1) * 100).toInt(), Severity.OK))
        }
        if (precipK > 1.01) {
            factors.add(Factor("ОСАДКИ", ((precipK - 1) * 100).toInt(), Severity.WARN))
        }
        if (tempOutsideC != null && tempOutsideC < 10) {
            factors.add(Factor("ХОЛОД", ((10 - tempOutsideC) * 2), Severity.WARN))
        }

        val heaterWarning = computeHeaterWarning(socPercent, maxCellV, battTempC)
        val favorable = mainKm > 0 && !heaterWarning && factors.isEmpty()

        val kmPerPctCurrent = if (finalConsumption > 0.1) (NOMINAL_KWH / finalConsumption) else null
        val kmPerPctWeekAvg = cYesterday?.let { NOMINAL_KWH / it }

        return Estimate(
            mainKm = mainKm,
            consumption = finalConsumption,
            heaterWarning = heaterWarning,
            factors = factors,
            favorable = favorable,
            routeProfile = routeProfile,
            kmPerPctCurrent = kmPerPctCurrent,
            kmPerPctWeekAvg = kmPerPctWeekAvg,
            kmPerPctTrend = Trend.FLAT
        )
    }

    private fun getTodayStart(): Long {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 6)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        if (System.currentTimeMillis() < cal.timeInMillis) {
            cal.add(Calendar.DAY_OF_MONTH, -1)
        }
        return cal.timeInMillis
    }

    private fun computeHeaterWarning(
        socPercent: Float,
        maxCellV: Double?,
        battTempC: Int?
    ): Boolean =
        socPercent <= HEATER_SOC_THRESHOLD + 10f &&
                (maxCellV ?: 5.0) < HEATER_CELLV_THRESHOLD + 0.10 &&
                (battTempC ?: 20) <= HEATER_TEMP_THRESHOLD + 3

    /**
     * Коэффициент ветра с учетом профиля дороги и скорости.
     * В городе ветер почти не влияет. На трассе — сильно.
     */
    private fun windCoefficient(
        weather: Weather?,
        carBearing: Float?,
        profile: RouteProfile,
        avgSpeedKmh: Float
    ): Pair<Double, String> {
        val speed = weather?.windSpeedMs ?: return 1.0 to ""
        val windDir = weather.windDirection

        // Если машина стоит или едет очень медленно, ветер не так важен
        if (speed < 3f || avgSpeedKmh < 15f) return 1.0 to ""

        // Базовая сила ветра (до учета направления)
        val basePenaltyPercent = when {
            speed < 7f  -> speed * 0.8f
            speed < 12f -> 5.6f + (speed - 7f) * 1.0f
            speed < 17f -> 10.6f + (speed - 12f) * 1.5f
            else        -> 18.1f + (speed - 17f) * 2.0f
        }

        // Определяем направление (встречный/попутный)
        val headwindFactor = if (windDir != null && carBearing != null) {
            val angleDeg = ((windDir - carBearing + 360f) % 360f).toDouble()
            Math.cos(Math.toRadians(angleDeg)).toFloat()
        } else 0f

        // Сырой штраф в процентах (если встречный)
        var signedPercent = if (headwindFactor > 0.1f) {
            basePenaltyPercent * headwindFactor
        } else if (headwindFactor < -0.1f) {
            basePenaltyPercent * headwindFactor * 0.6f // Попутный помогает меньше
        } else 0f

        // Ограничиваем максимальный штраф в зависимости от профиля
        val maxPenaltyPercent = when (profile) {
            RouteProfile.CITY    -> 2f   // Город: максимум 2%
            RouteProfile.MKAD    -> 10f  // МКАД: максимум 10%
            RouteProfile.HIGHWAY -> 20f  // Трасса: максимум 20%
            else                 -> 5f
        }

        // Применяем ограничение (если ветер встречный)
        if (signedPercent > maxPenaltyPercent) {
            signedPercent = maxPenaltyPercent
        }

        val k = 1.0 + signedPercent / 100.0
        val label = when {
            signedPercent > 1f  -> "ВСТРЕЧНЫЙ ВЕТЕР"
            signedPercent < -1f -> "ПОПУТНЫЙ ВЕТЕР"
            else                -> ""
        }
        return k to label
    }

    /**
     * Коэффициент осадков с учетом профиля дороги.
     * В городе дождь/снег влияют слабее, чем на трассе.
     */
    private fun precipCoefficient(weather: Weather?, profile: RouteProfile): Double {
        if (weather == null) return 1.0

        val snow = weather.snowfall ?: 0f
        val rain = weather.precipitation ?: 0f

        // Базовая надбавка к расходу (в процентах)
        var penaltyPercent = when {
            snow > 0.1f -> 15.0
            rain < 0.5f -> 0.0
            rain < 2.0f -> 5.0
            rain < 7.0f -> 10.0
            else        -> 15.0
        }

        // Корректируем в зависимости от профиля
        penaltyPercent = when (profile) {
            RouteProfile.CITY    -> Math.min(penaltyPercent, 5.0)  // Город: максимум 5%
            RouteProfile.MKAD    -> Math.min(penaltyPercent, 10.0) // МКАД: максимум 10%
            RouteProfile.HIGHWAY -> Math.min(penaltyPercent, 15.0) // Трасса: максимум 15%
            else                 -> penaltyPercent
        }

        return 1.0 + penaltyPercent / 100.0
    }
}