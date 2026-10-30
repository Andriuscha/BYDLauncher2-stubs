package com.ar.bydlauncher.push

/**
 * Один FID, на который подписываемся. [devices] — кандидаты устройства по порядку:
 * registerListener молча игнорирует FID, которого нет в feature-map устройства
 * (результат "not in feature map"), поэтому демон пробует следующего кандидата.
 * Первое устройство — то, что подтверждено у BYDMate / в нашем чтении; остальные — запасные.
 */
internal class PushFid(val name: String, val fid: Int, val devices: IntArray) {
    val devicesCsv: String get() = devices.joinToString(",")
}

/** Все READ-FID: которые лаунчер читает опросом + расширенный набор по батарее, зарядке, энергии, TPMS и дворникам
 * (адреса и устройства — по каталогу прошивки Leopard 3 и FidMap BYDMate). SET-FID не подписываем. */
internal object PushFids {

    // Устройства (BYDAutoConstants)
    private const val AC = 1000
    private const val BODYWORK = 1001
    private const val LIGHT = 1004
    private const val POWER = 1005
    private const val ENERGY = 1006
    private const val INSTRUMENT = 1007
    private const val CHARGING = 1009
    private const val GEARBOX = 1011
    private const val ENGINE = 1012
    private const val SPEED = 1013
    private const val STATISTIC = 1014
    private const val SETTING = 1023
    private const val OTA = 1032
    private const val GB = 1039
    private const val WIPER = 1046
    private const val SAFETY_BELT = 1042

    private fun f(name: String, fid: Int, vararg dev: Int) = PushFid(name, fid, dev)

    val all: List<PushFid> = listOf(
        // ── BmsReader: батарея / BMS ───────────────────
        f("soh", 1145045032, STATISTIC),
        f("soc", 1246777400, STATISTIC),
        f("maxCellV", 1147142192, STATISTIC),
        f("minCellV", 1147142160, STATISTIC),
        f("maxBatTemp", 1148190752, STATISTIC),
        f("minBatTemp", 1148190736, STATISTIC),
        f("lifetimeKwh", 1032871984, STATISTIC),
        f("lifetimeKm", 1246765072, STATISTIC),
        f("hvVoltage", 1145045000, CHARGING),
        f("hvCurrent", 1145045016, CHARGING),
        f("bmsState", 876609560, CHARGING),
        f("voltage12v", 1128267816, BODYWORK, OTA),
        f("powerKw", 339738656, ENGINE),
        // ── ACC / TripDetector ─────────────────────────
        f("accStatus", -1728053193, POWER),
        f("gearMode", 555745336, GEARBOX),
        f("gearActual", 606076980, GEARBOX),
        f("speed", 339738632, STATISTIC, SPEED),
        f("beltMain", -1455423464, SAFETY_BELT, INSTRUMENT),
        f("beltInstr", 692060184, INSTRUMENT),
        f("beltLf", 692060180, SAFETY_BELT, INSTRUMENT),
        // ── Температуры (AC) ───────────────────────────
        f("tempOutside", 1077936184, AC),
        f("tempInside", 1031798832, AC),
        // ── Климат (ComfortPopup / ComfortActivity / ClimateModeScenario) ──
        f("defrostRear", 1128267825, AC),
        f("defrostFront", 1077936150, AC),
        f("recirc", 1077936148, AC),
        f("acPower", 1077936144, AC),
        f("compressor", 1077936137, AC),
        f("fanLevel", 1077936156, AC),
        f("tempMain", 1077936168, AC),
        f("autoAirMode", 1301291032, AC, SETTING),
        f("windDirection", 1077936152, AC),
        f("seatDriver", 1335885835, SETTING, AC),
        f("seatPassenger", 1335885843, SETTING, AC),
        // ── DhoParkingScenario ─────────────────────────
        f("drlState", 985661476, BODYWORK, LIGHT),

        // ── TPMS: Давление шин (bar) ────────────────────
        f("tirePressFL", -1728052956, INSTRUMENT, STATISTIC),
        f("tirePressFR", -1728052952, INSTRUMENT, STATISTIC),
        f("tirePressRL", -1728052948, INSTRUMENT, STATISTIC),
        f("tirePressRR", -1728052944, INSTRUMENT, STATISTIC),

        // ── TPMS: Температура шин (°C) ──────────────────
        f("tireTempFL", 1246797848, STATISTIC, INSTRUMENT),
        f("tireTempFR", 1246797860, STATISTIC, INSTRUMENT),
        f("tireTempRL", 1246797872, STATISTIC, INSTRUMENT),
        f("tireTempRR", 1246797884, STATISTIC, INSTRUMENT),

        // ── Зарядка ────────────────────────────────────
        f("chargeGunState", 876609586, CHARGING),
        f("chargingType", 876609592, CHARGING),
        f("chargerConnectState", 89128973, CHARGING),
        f("chargingCapacityKwh", 666894360, CHARGING),
        f("bmsMaxChargeKw", 877658136, STATISTIC),         // масштаб 0,1 кВт
        f("chargeConnectIndicator", 710934572, INSTRUMENT),
        // ── Остаток энергии, запас хода, расход ────────
        f("batteryRemainKwh", 882901008, POWER),            // float
        f("evRangeKm", 1246765118, STATISTIC),
        f("avgConsPer100", 1246761008, STATISTIC),          // float, кВт·ч/100 км
        f("bmsMaxDischargeAllowKw", 877658120, STATISTIC),  // масштаб 0,1 кВт
        f("bmsAvailablePower", 1145045048, STATISTIC),
        f("compressorW", 1031798840, AC, POWER),
        // ── Тяговая система ────────────────────────────
        f("motorCurrentFront", 1186988040, CHARGING),       // float, А
        f("driveMode", 555745294, ENERGY),
        f("workMode", 874512420, ENERGY),
        f("powerState", 315621408, SETTING),
        f("keyBatteryStatus", 402653200, STATISTIC),        // 0 = ок, не ноль = низкий заряд
        // ── Дворники ───────────────────────────────────
        f("wiperRelay", 1336934438, WIPER)                 // 0 = стоят, не ноль = работают
    )

    private val byFid: Map<Int, PushFid> = all.associateBy { it.fid }

    fun nameOf(fid: Int): String = byFid[fid]?.name ?: "fid$fid"
}