package com.ar.bydlauncher

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.ar.bydlauncher.adb.AdbClient
import com.ar.bydlauncher.byd.AutoserviceClient
import com.ar.bydlauncher.byd.BatterySnapshot
import com.ar.bydlauncher.byd.BmsReader
import com.ar.bydlauncher.byd.SohCalculator
import com.ar.bydlauncher.byd.FullChargeTracker
import com.ar.bydlauncher.byd.RangeEstimator
import com.ar.bydlauncher.location.CarLocationProvider
import com.ar.bydlauncher.ui.BmsDashboardController
import com.ar.bydlauncher.ui.WeatherWidgetController
import com.ar.bydlauncher.ui.TripViewController
import com.ar.bydlauncher.ui.CaptionMaskOverlay
import com.ar.bydlauncher.ui.ClimateMode
import com.ar.bydlauncher.service.HardKeyBridge
import com.ar.bydlauncher.service.HardKeyService
import com.ar.bydlauncher.ui.ComfortPopup
import com.ar.bydlauncher.ui.NavigatorPanelController
import com.ar.bydlauncher.push.PushHub
import com.ar.bydlauncher.push.PushEvent
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.filter
import java.io.File
import java.util.Locale
import com.ar.bydlauncher.db.TripRecord
import com.ar.bydlauncher.db.TripRepository
import com.ar.bydlauncher.db.TripDaySummary
import com.ar.bydlauncher.db.ChargingRecord
import com.ar.bydlauncher.db.ChargingRepository
import com.ar.bydlauncher.service.BydBackgroundService
import com.ar.bydlauncher.byd.RouteProfile
import com.ar.bydlauncher.byd.RouteProfileDetector
import com.ar.bydlauncher.byd.CalibrationRepository
import com.ar.bydlauncher.scenario.ScenarioEngine
import com.ar.bydlauncher.scenario.ScenarioSettingsRepository

class MainActivity : Activity() {

    private lateinit var adb: AdbClient
    private lateinit var ac: AutoserviceClient
    private lateinit var reader: BmsReader

    // ── Контроллеры Модулей ──
    private lateinit var bmsDashboard: BmsDashboardController
    private lateinit var weatherWidget: WeatherWidgetController
    private lateinit var tripController: TripViewController

    private lateinit var navContainer: FrameLayout
    private lateinit var navPlaceholder: TextView

    private lateinit var btnNav: LinearLayout
    private lateinit var btnCar: LinearLayout
    private lateinit var btnClimate: LinearLayout
    private lateinit var btnTrip: LinearLayout

    private lateinit var labelNav: TextView
    private lateinit var labelCar: TextView
    private lateinit var labelClimate: TextView
    private lateinit var labelTrip: TextView

    private lateinit var sohCalc: SohCalculator
    private lateinit var fullChargeTracker: FullChargeTracker
    private lateinit var captionMask: CaptionMaskOverlay
    private lateinit var chargingRepository: ChargingRepository
    private val rangeEstimator = RangeEstimator()
    private val routeProfileDetector = RouteProfileDetector()
    private lateinit var calibrationRepo: CalibrationRepository

    // ── Сценарии ──
    private lateinit var scenarioSettings: ScenarioSettingsRepository
    private lateinit var scenarioEngine: ScenarioEngine

    @Volatile
    private var lastEstimatedConsumption: Double = 0.0

    @Volatile
    private var smoothedSpeedKmh: Float = 50f

    @Volatile
    private var currentClimateMode: ClimateMode = ClimateMode.ECO

    private lateinit var carLocationProvider: CarLocationProvider
    private lateinit var tripRepository: TripRepository
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var lastSohOem: Int? = null

    private lateinit var navigator: NavigatorPanelController
    private lateinit var comfortPopup: ComfortPopup

    /** Индикация статуса службы кнопок руля */
    private var lastHardKeyConnectedState: Boolean? = null

    /** Связь с перехватом клавиш */
    private val hardKeyHost = object : HardKeyBridge.Host {
        override fun isPopupShowing() = comfortPopup.isShowing
        override fun togglePopup() = comfortPopup.toggle()
        override fun dismissPopup() = comfortPopup.dismiss()
        override fun getPopup(): ComfortPopup? = comfortPopup
    }

    @Volatile
    private var lastKnownLocation: Location? = null

    private val gpsReadySignal = Channel<Unit>(Channel.CONFLATED)

    companion object {
        private const val TAG = "MainActivity"

        private const val POLL_INTERVAL_MS = 1000L
        private const val RECONNECT_DELAY_MS = 3000L
        private const val MAX_CONSECUTIVE_FAILURES = 3
        private const val NOMINAL_KWH = 44.9

        private const val GPS_REFRESH_MS = 5 * 60_000L
        private const val GPS_RETRY_MS = 15_000L
        private const val GPS_MAX_RETRY_MS = 60_000L

        private const val LOCATION_PERMISSION_REQUEST = 1001

        private const val COLOR_OK      = 0xFF28C76F.toInt()
        private const val COLOR_WARN    = 0xFFFF9F43.toInt()
        private const val COLOR_BAD     = 0xFFEA5455.toInt()
        private const val COLOR_NEUTRAL = 0xFFFFFFFF.toInt()

        private const val CAPTION_HEIGHT_PX = 80
    }

    // ==================================================
    // Lifecycle
    // ==================================================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Инициализируем контроллеры
        bmsDashboard  = BmsDashboardController(this)
        weatherWidget = WeatherWidgetController(this, scope)

        navContainer   = findViewById(R.id.navContainer)
        navPlaceholder = findViewById(R.id.navPlaceholder)

        btnNav     = findViewById(R.id.btnNav)
        btnCar     = findViewById(R.id.btnCar)
        btnClimate = findViewById(R.id.btnClimate)
        btnTrip    = findViewById(R.id.btnTrip)

        labelNav     = btnNav.findViewById(R.id.labelNav)
        labelCar     = btnCar.findViewById(R.id.labelCar)
        labelClimate = btnClimate.findViewById(R.id.labelClimate)
        labelTrip    = btnTrip.findViewById(R.id.labelTrip)

        adb = AdbClient.ensureConnected(this)
        ac = AutoserviceClient(adb)
        reader = BmsReader(ac)
        sohCalc = SohCalculator(File(filesDir, "soh_data.json"), nominalKwh = NOMINAL_KWH)

        carLocationProvider = CarLocationProvider(this)
        tripRepository = TripRepository(this)
        calibrationRepo = CalibrationRepository(this)
        chargingRepository = ChargingRepository(this)

        tripController = TripViewController(
            activity = this,
            scope = scope,
            tripRepository = tripRepository,
            calibrationRepo = calibrationRepo,
            carLocationProvider = carLocationProvider,
            routeProfileDetector = routeProfileDetector,
            navigatorCaptionSetter = { navigator.captionText = it },
            captionMaskUpdater = { trip, currentPowerKw ->
                captionMask.updateTrip(
                    active = trip.active,
                    distanceKm = trip.distanceKm,
                    energyKwh = trip.energyKwh,
                    consumption = trip.consumptionPer100Km,
                    durationMin = trip.durationMin.toInt(),
                    powerKw = currentPowerKw,
                    avgSpeedKmH = trip.avgSpeedKmh,
                    battery12v = 13.8,
                    climateMode = currentClimateMode
                )
            },
            daySummaryUiUpdater = { updateDaySummaryUi(it) }
        )

        sohCalc.listener = object : SohCalculator.ChargingListener {
            override fun onChargingFinished(
                startTs: Long, endTs: Long, socStart: Double, socEnd: Double,
                energyKwh: Double, bmsStart: Double?, bmsEnd: Double?, cellTempStart: Double?,
                cellTempEnd: Double?, tempOutsideStart: Double?, tempOutsideEnd: Double?,
                odometerKm: Double?, acDc: String?, accepted: Boolean, rejectReason: String?
            ) {
                scope.launch {
                    try {
                        var noteText: String? = null
                        if (!accepted) {
                            noteText = "Отклонена SohCalculator: $rejectReason"
                        }
                        val record = ChargingRecord(
                            startedAt = startTs, endedAt = endTs,
                            durationMin = (endTs - startTs) / 60_000L, acDc = acDc,
                            energyVehicleKwh = energyKwh, bmsCounterStart = bmsStart,
                            bmsCounterEnd = bmsEnd, cellTempStartC = cellTempStart,
                            cellTempEndC = cellTempEnd, tempOutsideStartC = tempOutsideStart,
                            tempOutsideEndC = tempOutsideEnd, odometerKm = odometerKm,
                            startSoc = socStart.toInt(), endSoc = socEnd.toInt(),
                            notes = noteText
                        )
                        chargingRepository.insert(record)
                    } catch (e: Exception) { Log.e(TAG, "Failed to save charging", e) }
                }
            }
        }

        fullChargeTracker = FullChargeTracker(this)
        captionMask = CaptionMaskOverlay(this)
        navigator = NavigatorPanelController(this, scope, adb, captionMask, navPlaceholder, labelNav)

        comfortPopup = ComfortPopup(this, adb) { navigator.popupRect() }.apply {
            onShown = { selectDockButton(btnClimate); navigator.onOverlayShown() }
            onDismissed = { selectDockButton(btnNav); navigator.onOverlayDismissed() }
        }

        HardKeyBridge.attach(this, hardKeyHost)
        scope.launch {
            delay(3000)
            var attempt = 0
            while (isActive) {
                val connected = HardKeyService.isConnected

                if (connected != lastHardKeyConnectedState) {
                    lastHardKeyConnectedState = connected
                    withContext(Dispatchers.Main) { updateDockLabelsState(connected) }
                }

                if (!connected) {
                    runCatching {
                        when (attempt) {
                            0 -> { HardKeyService.ensureEnabled(adb, this@MainActivity, rebind = false) }
                            1 -> { HardKeyService.ensureEnabled(adb, this@MainActivity, rebind = true) }
                            else -> {
                                HardKeyService.ensureEnabled(adb, this@MainActivity, rebind = false)
                                if (!HardKeyService.isConnected) {
                                    HardKeyService.recoverByForceStop(adb, this@MainActivity)
                                }
                                Unit
                            }
                        }
                    }.onFailure { Log.w(TAG, "HardKeyService recovery failed: ${it.message}") }
                    attempt++
                } else {
                    attempt = 0
                }

                val delayMs: Long = when {
                    HardKeyService.isConnected -> 60_000L
                    attempt < 3                -> 5_000L
                    attempt < 10               -> 15_000L
                    else                       -> 300_000L
                }
                delay(delayMs)
            }
        }

        scenarioSettings = ScenarioSettingsRepository(this)
        scenarioEngine = ScenarioEngine(scenarioSettings, ac) {
            runOnUiThread {
                android.widget.Toast.makeText(this@MainActivity, "Сценарий климата отключён", android.widget.Toast.LENGTH_LONG).show()
            }
        }

        scope.launch {
            try {
                val orphans = tripRepository.getUnfinished()
                if (orphans.isNotEmpty()) {
                    for (o in orphans) {
                        val fallbackEnd = o.endedAt ?: (o.startedAt + maxOf(o.durationMin * 60_000L, 60_000L))
                        val rec = TripRecord(
                            id = o.id, startedAt = o.startedAt, endedAt = fallbackEnd, finished = true,
                            startSoc = o.startSoc, endSoc = o.endSoc, startOdometerKm = o.startOdometerKm,
                            endOdometerKm = o.endOdometerKm, distanceKm = o.distanceKm, durationMin = o.durationMin,
                            energyKwh = o.energyKwh, consumption = o.consumption, routeProfile = o.routeProfile
                        )
                        tripRepository.finish(o.id, rec)
                    }
                }
                val summary = tripRepository.getTodaySummary()
                withContext(Dispatchers.Main) { updateDaySummaryUi(summary) }
            } catch (t: Throwable) { Log.e(TAG, "onCreate init DB failed: ${t.message}", t) }
        }

        try { BydBackgroundService.start(this) } catch (t: Throwable) { Log.e(TAG, "BydBackgroundService failed", t) }

        // ── Реактивная подписка на PUSH-события с фильтрацией шума ──
        scope.launch {
            PushHub.events
                .filter { event ->
                    event.intValue != -10011 && event.intValue != 65535
                }
                .collect { event ->
                    withContext(Dispatchers.Main) {
                        bmsDashboard.handlePushEvent(event) { sohOem -> lastSohOem = sohOem }

                        // 1. Динамическое обновление мощности (powerKw) в верхнем оверлее
                        if (event.fid == 339738656) {
                            val powerKw = if (event.doubleValue != 0.0) event.doubleValue else event.intValue.toDouble()
                            tripController.lastTripState?.let { trip ->
                                captionMask.updateTrip(
                                    active = trip.active,
                                    distanceKm = trip.distanceKm,
                                    energyKwh = trip.energyKwh,
                                    consumption = trip.consumptionPer100Km,
                                    durationMin = trip.durationMin.toInt(),
                                    powerKw = powerKw,
                                    avgSpeedKmH = trip.avgSpeedKmh,
                                    battery12v = 13.8,
                                    climateMode = currentClimateMode
                                )
                            }
                        }

                        // 2. Обработка PUSH-события режима кондиционера (autoAirMode, FID 1301291032)
                        if (event.fid == 1301291032) {
                            val rawMode = event.intValue
                            val newMode = when (rawMode) {
                                1 -> ClimateMode.ECO
                                2 -> ClimateMode.COMFORT
                                else -> ClimateMode.OFF
                            }
                            currentClimateMode = newMode
                            captionMask.setClimateMode(newMode)

                            tripController.lastTripState?.let { trip ->
                                captionMask.updateTrip(
                                    active = trip.active,
                                    distanceKm = trip.distanceKm,
                                    energyKwh = trip.energyKwh,
                                    consumption = trip.consumptionPer100Km,
                                    durationMin = trip.durationMin.toInt(),
                                    avgSpeedKmH = trip.avgSpeedKmh,
                                    battery12v = 13.8,
                                    climateMode = currentClimateMode
                                )
                            }
                        }
                    }
                }
        }

        setupWidgetClicks()
        setupBottomButtons()
        requestLocationPermissionIfNeeded()

        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }

        navigator.start()
        scope.launch { gpsLoop() }
        scope.launch { weatherWidget.weatherLoop({ lastKnownLocation }, gpsReadySignal) }
        scope.launch { runLoop() }
        scope.launch { tripController.daySummaryLoop() }
        // =================================================================
        // 🚀 ПРОВЕРКА ПОЛУЧЕНИЯ IBINDER ОТ DiCarServer (BYD)
        // =================================================================
        val binder = BydBinderHelper.getServiceBinder(contentResolver, "auto_device")

        if (binder != null) {
            Log.d("BYD_TEST", ">>> УРА! IBinder от DiCarServer успешно получен: $binder <<<")
        } else {
            Log.e("BYD_TEST", ">>> ОШИБКА! IBinder равен null. Проверьте BydBinderHelper <<<")
        }
    }

    private fun updateDockLabelsState(isConnected: Boolean) {
        var targetColor = COLOR_WARN
        if (isConnected) {
            targetColor = COLOR_NEUTRAL
        }
        labelNav.setTextColor(targetColor)
        labelCar.setTextColor(targetColor)
        labelClimate.setTextColor(targetColor)
        labelTrip.setTextColor(targetColor)
    }

    override fun onResume() {
        super.onResume()

        var statusText = "СТОЯНКА"
        val state = tripController.lastTripState
        if (state != null && state.active) {
            statusText = "АКТИВНА"
        }

        captionMask.show(
            top = 0,
            captionHeightPx = CAPTION_HEIGHT_PX,
            text = statusText
        )

        if (navigator.onResume()) return

        scope.launch {
            try {
                val summary = tripRepository.getTodaySummary()
                withContext(Dispatchers.Main) { updateDaySummaryUi(summary) }
            } catch (t: Throwable) { Log.e(TAG, "onResume failed", t) }
        }
    }

    override fun onPause() {
        super.onPause()
        comfortPopup.dismiss(animated = false)
        runCatching { captionMask.hide() }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (comfortPopup.isShowing) comfortPopup.dismiss() else super.onBackPressed()
    }

    private fun setupWidgetClicks() {
        weatherWidget.weatherCard.setOnClickListener {
            val loc = lastKnownLocation
            WeatherDetailsActivity.cachedLat = loc?.latitude ?: Double.NaN
            WeatherDetailsActivity.cachedLon = loc?.longitude ?: Double.NaN
            WeatherDetailsActivity.cachedLocationName = weatherWidget.wLocName.text?.toString()
            openInternalActivity(Intent(this@MainActivity, WeatherDetailsActivity::class.java))
        }

        bmsDashboard.bmsChipTop.setOnClickListener { openInternalActivity(Intent(this@MainActivity, ChargingHistoryActivity::class.java)) }
        bmsDashboard.bmsChipMiddle.setOnClickListener { openSohDetails() }
        bmsDashboard.bmsChipBottom.setOnClickListener { openInternalActivity(Intent(this@MainActivity, TripsActivity::class.java)) }
        bmsDashboard.sohBlock.setOnClickListener { openSohDetails() }
    }

    private fun openSohDetails() {
        BatteryDetailsActivity.cachedCurrentSoh   = sohCalc.getCurrentSoh()
        BatteryDetailsActivity.cachedNominalKwh   = NOMINAL_KWH
        BatteryDetailsActivity.cachedSohOem       = lastSohOem

        openInternalActivity(Intent(this@MainActivity, BatteryDetailsActivity::class.java))
    }

    private fun openInternalActivity(intent: Intent) {
        comfortPopup.dismiss(animated = false)
        navigator.onBeforeOpenExternal()
        startActivity(intent)
    }

    private fun setupBottomButtons() {
        btnNav.setOnClickListener { comfortPopup.dismiss(); selectDockButton(btnNav); navigator.onNavDockClicked() }
        btnCar.setOnClickListener { selectDockButton(btnCar); openInternalActivity(Intent(this@MainActivity, LauncherSettingsActivity::class.java)) }
        btnClimate.setOnClickListener { comfortPopup.toggle() }
        btnTrip.setOnClickListener { selectDockButton(btnTrip); openInternalActivity(Intent(this@MainActivity, TechActivity::class.java)) }

        btnNav.isSelected = true
    }

    private fun selectDockButton(active: View) {
        listOf(btnNav, btnCar, btnClimate, btnTrip).forEach { it.isSelected = false }
        active.isSelected = true
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_UP && !comfortPopup.isShowing && !isOnView(btnClimate, ev)) {
            navigator.onUserTouchUp()
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun isOnView(v: View, ev: MotionEvent): Boolean {
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return ev.rawX >= loc[0] && ev.rawX <= loc[0] + v.width && ev.rawY >= loc[1] && ev.rawY <= loc[1] + v.height
    }

    private fun requestLocationPermissionIfNeeded() {
        val fineGranted = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarseGranted = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

        if (!fineGranted && !coarseGranted) {
            weatherWidget.wLocName.text = "Ожидание разрешения GPS..."
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), LOCATION_PERMISSION_REQUEST)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != LOCATION_PERMISSION_REQUEST) return
        if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
            weatherWidget.wLocName.text = "Получаю GPS..."
            scope.launch { gpsTickWithRetry() }
        } else {
            weatherWidget.wLocName.text = "Нет разрешения на GPS"
        }
    }

    private suspend fun gpsLoop() {
        while (currentCoroutineContext().isActive) {
            val ok = gpsTickWithRetry()
            var nextDelay = GPS_RETRY_MS
            if (ok) {
                nextDelay = GPS_REFRESH_MS
            }
            delay(nextDelay)
        }
    }

    private suspend fun gpsTickWithRetry(): Boolean {
        var attempt = 0
        while (currentCoroutineContext().isActive) {
            attempt++
            val location = carLocationProvider.getCurrentLocation()

            if (location != null) {
                lastKnownLocation = location
                withContext(Dispatchers.Main) {
                    weatherWidget.wLocName.text = "%.4f, %.4f".format(location.latitude, location.longitude)
                }
                gpsReadySignal.trySend(Unit)
                return true
            }

            val backoff = minOf(GPS_RETRY_MS * (1L shl minOf(attempt - 1, 4)), GPS_MAX_RETRY_MS)
            withContext(Dispatchers.Main) { weatherWidget.wLocName.text = "GPS ГУ недоступен..." }
            delay(backoff)
        }
        return false
    }

    private suspend fun CoroutineScope.runLoop() {
        while (isActive) {
            if (!connectWithRetry()) return

            var fails = 0
            pollLoop@ while (isActive) {
                val snap = try { reader.read() } catch (t: Throwable) { Log.e(TAG, "read() threw", t); null }

                if (snap == null) {
                    fails++
                    if (fails >= MAX_CONSECUTIVE_FAILURES) {
                        if (::scenarioEngine.isInitialized) {
                            val t = Thread { runCatching { scenarioEngine.resetAll() } }
                            t.start()
                            t.join(1500)
                        }
                        adb.disconnect()
                        break@pollLoop
                    }
                } else {
                    fails = 0
                    sohCalc.onSnapshot(snap)
                    fullChargeTracker.onSnapshot(snap.socPercent, snap.lifetimeKm)

                    snap.speedKmh?.let { routeProfileDetector.addSpeed(System.currentTimeMillis(), it) }

                    val tripState = tripController.lastTripState
                    if (snap.gearMode == null && tripState != null && tripState.active) {
                        val closedTrip = tripController.tripDetector.onIgnitionOff(
                            ts = System.currentTimeMillis(),
                            routeProfile = routeProfileDetector.getProfile()
                        )
                        tripController.handleClosedTrip(closedTrip, lastKnownLocation, lastEstimatedConsumption)
                    } else {
                        tripController.updateTrip(snap, lastKnownLocation, smoothedSpeedKmh, lastEstimatedConsumption, currentClimateMode)
                    }

                    updateBmsDashboard(snap)
                    updateTemperatures(snap)

                    runCatching { scenarioEngine.onSnapshot(snap) }.onFailure { Log.e(TAG, "scenarioEngine failed", it) }
                }
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    private suspend fun updateTemperatures(s: BatterySnapshot) = withContext(Dispatchers.Main) {
        s.tempOutsideC?.let { weatherWidget.wOut.text = "$it°" }
        s.tempInsideC?.let  { weatherWidget.wIn.text  = "$it°" }
    }

    private suspend fun updateBmsDashboard(s: BatterySnapshot) = withContext(Dispatchers.Main) {
        val rawSpeed = s.speedKmh ?: 0f
        smoothedSpeedKmh = smoothedSpeedKmh * 0.985f + rawSpeed * 0.015f

        val carBearing = carLocationProvider.getCurrentBearing()
        val routeProfile = routeProfileDetector.getProfile()

        val tripAvgSpeed = tripController.lastTripState?.avgSpeedKmh ?: 0.0

        var avgSpeedText = "—"
        if (tripAvgSpeed > 0.5) {
            avgSpeedText = String.format(Locale.US, "%.0f", tripAvgSpeed)
        }
        bmsDashboard.bmsRouteProfile.text = avgSpeedText

        val profileLabel = when (routeProfile) {
            RouteProfile.CITY    -> "ГОРОД"
            RouteProfile.MKAD    -> "МКАД"
            RouteProfile.HIGHWAY -> "ТРАССА"
            else                 -> "—"
        }
        bmsDashboard.bmsRouteProfileBadge.text = profileLabel

        val (bgRes, badgeColor) = when (routeProfile) {
            RouteProfile.CITY    -> R.drawable.bg_profile_city    to 0xFF4FD1C5.toInt()
            RouteProfile.MKAD    -> R.drawable.bg_profile_mkad    to 0xFF5B9CFF.toInt()
            RouteProfile.HIGHWAY -> R.drawable.bg_profile_highway to 0xFFA88BFF.toInt()
            else                 -> R.drawable.bg_profile_unknown to 0xFFB0B4BD.toInt()
        }
        bmsDashboard.bmsRouteProfileBadge.setBackgroundResource(bgRes)
        bmsDashboard.bmsRouteProfileBadge.setTextColor(badgeColor)

        val dailyStats = tripRepository.getDailyStats()

        val est = rangeEstimator.estimate(
            socPercent        = s.socPercent ?: 0f,
            sohPercent        = s.sohPercent,
            tempOutsideC      = s.tempOutsideC,
            avgSpeedKmh       = smoothedSpeedKmh,
            maxCellV          = s.maxCellV,
            battTempC         = s.maxBatTempC,
            weather           = weatherWidget.lastWeather,
            carBearing        = carBearing,
            routeProfile      = routeProfile,
            dailyStats        = dailyStats
        )

        lastEstimatedConsumption = est.consumption
        com.ar.bydlauncher.rangelog.RangeLogger.onUpdate(
            s, est, smoothedSpeedKmh, routeProfile, weatherWidget.lastWeather, carBearing
        )

        val sinceFull = fullChargeTracker.getDistanceSinceFullCharge(s.lifetimeKm)
        bmsDashboard.updateFromSnapshot(s, est, sinceFull)

        lastSohOem = s.sohPercent
    }

    private fun updateDaySummaryUi(s: TripDaySummary) {
        bmsDashboard.bmsTripDistance.text    = String.format(Locale.US, "%.1f км", s.distanceKm)
        bmsDashboard.bmsTripConsumption.text = String.format(Locale.US, "%.1f кВт·ч", s.consumptionKwh100)
        bmsDashboard.bmsTripEnergy.text      = String.format(Locale.US, "%.1f кВт·ч", s.energyKwh)

        bmsDashboard.bmsTripConsumption.setTextColor(
            when {
                s.consumptionKwh100 <= 0.1 -> COLOR_NEUTRAL
                s.consumptionKwh100 < 15.0 -> COLOR_OK
                s.consumptionKwh100 < 25.0 -> COLOR_WARN
                else                       -> COLOR_BAD
            }
        )
    }

    private suspend fun CoroutineScope.connectWithRetry(): Boolean {
        while (isActive) {
            if (adb.connect()) return true
            delay(RECONNECT_DELAY_MS)
        }
        return false
    }

    override fun onDestroy() {
        runCatching { HardKeyBridge.detach(hardKeyHost) }
        runCatching { comfortPopup.release() }
        runCatching { captionMask.hide() }
        if (::scenarioEngine.isInitialized) {
            val t = Thread { runCatching { scenarioEngine.resetAll() } }
            t.start()
            t.join(1500)
        }
        scope.cancel()

        runCatching { gpsReadySignal.close() }
        runCatching { tripRepository.close() }
        runCatching { chargingRepository.close() }

        super.onDestroy()
    }
}