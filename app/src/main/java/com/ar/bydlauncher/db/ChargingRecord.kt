package com.ar.bydlauncher.db

/**
 * Запись о зарядной сессии.
 */
data class ChargingRecord(
    val id: Long = 0,

    // Время
    val startedAt: Long,
    val endedAt: Long? = null,
    val durationMin: Long? = null,

    // Тип зарядки
    val acDc: String? = null,          // "AC" / "DC"

    // Энергия
    val energyVehicleKwh: Double = 0.0,
    val energyStationKwh: Double? = null,

    // Остаток энергии в ячейках (batteryRemainKwh)
    val batteryRemainStartKwh: Double? = null,
    val batteryRemainEndKwh: Double? = null,

    // Счётчик BMS (lifetimeKwh)
    val bmsCounterStart: Double? = null,
    val bmsCounterEnd: Double? = null,

    // Температуры (средние по ячейкам)
    val cellTempStartC: Double? = null,
    val cellTempEndC: Double? = null,

    // Внешняя температура
    val tempOutsideStartC: Double? = null,
    val tempOutsideEndC: Double? = null,

    // Место и стоимость
    val location: String? = null,
    val costPerKwh: Double? = null,
    val totalCost: Double? = null,

    // Авто
    val odometerKm: Double? = null,

    // SOC
    val startSoc: Int? = null,
    val endSoc: Int? = null,

    // Заметки
    val notes: String? = null
) {
    /** BMS-дельта за зарядку (по остатку ячеек или lifetimeKwh). */
    val bmsDelta: Double?
        get() = when {
            batteryRemainStartKwh != null && batteryRemainEndKwh != null ->
                batteryRemainEndKwh - batteryRemainStartKwh
            bmsCounterStart != null && bmsCounterEnd != null ->
                bmsCounterEnd - bmsCounterStart
            else -> null
        }

    /** Эффективность: сколько машина приняла от того, что станция отдала. */
    val efficiency: Double?
        get() = if (energyStationKwh != null && energyStationKwh > 0.1)
            energyVehicleKwh / energyStationKwh else null

    /** Стоимость за кВт·ч, если введена только общая. */
    val effectiveCostPerKwh: Double?
        get() = when {
            costPerKwh != null -> costPerKwh
            totalCost != null && energyStationKwh != null && energyStationKwh > 0.1 ->
                totalCost / energyStationKwh
            else -> null
        }
}