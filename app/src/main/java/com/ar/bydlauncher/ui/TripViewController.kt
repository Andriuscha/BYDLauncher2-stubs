package com.ar.bydlauncher.ui

import android.app.Activity
import android.location.Location
import android.util.Log
import com.ar.bydlauncher.backup.TelegramBackupUploader
import com.ar.bydlauncher.byd.BatterySnapshot
import com.ar.bydlauncher.byd.CalibrationRepository
import com.ar.bydlauncher.byd.RangeEstimator
import com.ar.bydlauncher.byd.RouteProfileDetector
import com.ar.bydlauncher.byd.TripDetector
import com.ar.bydlauncher.db.TripDaySummary
import com.ar.bydlauncher.db.TripRecord
import com.ar.bydlauncher.db.TripRepository
import com.ar.bydlauncher.location.CarLocationProvider
import kotlinx.coroutines.*

/**
 * Контроллер отслеживания, записи и сохранения поездок в базу данных.
 */
class TripViewController(
    private val activity: Activity,
    private val scope: CoroutineScope,
    private val tripRepository: TripRepository,
    private val calibrationRepo: CalibrationRepository,
    private val carLocationProvider: CarLocationProvider,
    private val routeProfileDetector: RouteProfileDetector,
    private val navigatorCaptionSetter: (String) -> Unit,
    private val captionMaskUpdater: (TripDetector.TripState, Double) -> Unit,
    private val daySummaryUiUpdater: (TripDaySummary) -> Unit
) {

    companion object {
        private const val TAG = "TripViewController"
        private const val LIVE_UPDATE_INTERVAL_MS = 30_000L
        private const val DAY_SUMMARY_REFRESH_MS = 30_000L
        private const val TRACK_WRITE_INTERVAL_MS = 5_000L
    }

    val tripDetector = TripDetector()

    @Volatile
    var lastTripState: TripDetector.TripState? = null
        private set

    private var currentTripId: Long? = null
    private var tripWasActive = false
    private var lastLiveUpdateTs = 0L
    private var endMarkerWritten = false

    private var tripTrackJob: Job? = null

    /**
     * Основной метод обработки снимка батареи для детектора поездок
     */
    suspend fun updateTrip(
        s: BatterySnapshot,
        lastKnownLocation: Location?,
        smoothedSpeedKmh: Float,
        lastEstimatedConsumption: Double,
        currentClimateMode: ClimateMode
    ) = withContext(Dispatchers.Main) {
        val trip = tripDetector.onSnapshot(
            ts = System.currentTimeMillis(),
            gearMode = s.gearMode,
            speedKmh = s.speedKmh,
            mileageKm = s.lifetimeKm,
            lifetimeKwh = s.lifetimeKwh,
            socPercent = s.socPercent,
            tempOutsideC = s.tempOutsideC,
            tempInsideC = s.tempInsideC,
            battTempC = s.maxBatTempC,
            driverBeltBuckled = s.driverBeltBuckled,
            routeProfile = routeProfileDetector.getProfile()
        )

        lastTripState = trip

        if (trip.active && !tripWasActive) {
            tripWasActive = true
            endMarkerWritten = false
            val loc = lastKnownLocation
            val record = TripRecord(
                startedAt = trip.startedAt,
                finished = false,
                startSoc = trip.startSoc,
                startOdometerKm = trip.startOdometerKm,
                startLat = loc?.latitude,
                startLon = loc?.longitude
            )
            scope.launch {
                try {
                    currentTripId = tripRepository.insertStart(record)
                    Log.i(TAG, "Trip started in DB, id=$currentTripId")

                    startTrackRecording(lastKnownLocation, smoothedSpeedKmh)

                    val summary = tripRepository.getTodaySummary()
                    withContext(Dispatchers.Main) { daySummaryUiUpdater(summary) }
                } catch (t: Throwable) {
                    Log.e(TAG, "insertStart failed", t)
                }
            }
        }

        if (trip.active && currentTripId != null) {
            val now = System.currentTimeMillis()
            val endPending = trip.endPendingSince != null
            val endMarkerChanged = endPending != endMarkerWritten

            if (endMarkerChanged || now - lastLiveUpdateTs >= LIVE_UPDATE_INTERVAL_MS) {
                lastLiveUpdateTs = now
                endMarkerWritten = endPending
                val loc = lastKnownLocation
                val record = TripRecord(
                    startedAt = trip.startedAt,
                    distanceKm = trip.distanceKm,
                    durationMin = trip.durationMin,
                    energyKwh = trip.energyKwh,
                    consumption = trip.consumptionPer100Km,
                    avgSpeedKmh = trip.avgSpeedKmh,
                    maxSpeedKmh = trip.maxSpeedKmh,
                    outsideTempAvgC = trip.outsideTempAvgC,
                    insideTempAvgC = trip.insideTempAvgC,
                    battTempAvgC = trip.battTempAvgC,
                    endedAt = trip.endPendingSince,
                    endSoc = trip.endSoc,
                    endOdometerKm = trip.endOdometerKm,
                    endLat = loc?.latitude,
                    endLon = loc?.longitude
                )
                val id = currentTripId!!
                scope.launch {
                    try { tripRepository.updateLive(id, record) }
                    catch (t: Throwable) { Log.e(TAG, "updateLive failed", t) }
                }
            }
        }

        if (!trip.active && tripWasActive) {
            handleClosedTrip(trip, lastKnownLocation, lastEstimatedConsumption)
        }

        navigatorCaptionSetter(if (trip.active) "АКТИВНА" else "СТОЯНКА")

        val currentPowerKw = if (s.hvVoltageV != null && s.hvCurrentA != null) {
            s.hvVoltageV.toDouble() * s.hvCurrentA.toDouble() / 1000.0
        } else 0.0

        captionMaskUpdater(trip, currentPowerKw)
    }

    fun handleClosedTrip(
        trip: TripDetector.TripState,
        lastKnownLocation: Location?,
        lastEstimatedConsumption: Double
    ) {
        if (!tripWasActive) return
        tripWasActive = false
        endMarkerWritten = false

        stopTrackRecording()

        val id = currentTripId
        currentTripId = null

        if (id != null) {
            val loc = lastKnownLocation
            val record = TripRecord(
                id = id,
                startedAt = trip.startedAt,
                endedAt = trip.endedAt,
                finished = true,
                startSoc = trip.startSoc,
                endSoc = trip.endSoc,
                startOdometerKm = trip.startOdometerKm,
                endOdometerKm = trip.endOdometerKm,
                distanceKm = trip.distanceKm,
                durationMin = trip.durationMin,
                energyKwh = trip.energyKwh,
                consumption = trip.consumptionPer100Km,
                avgSpeedKmh = trip.avgSpeedKmh,
                maxSpeedKmh = trip.maxSpeedKmh,
                outsideTempAvgC = trip.outsideTempAvgC,
                insideTempAvgC = trip.insideTempAvgC,
                battTempAvgC = trip.battTempAvgC,
                endLat = loc?.latitude,
                endLon = loc?.longitude,
                routeProfile = trip.routeProfile
            )

            val predictedForCalibration = lastEstimatedConsumption
            val profileAtEnd = routeProfileDetector.getProfile()
            val tripKm = trip.distanceKm
            val tAvg = trip.outsideTempAvgC
            val vAvg = trip.avgSpeedKmh
            val actual = trip.consumptionPer100Km

            if (predictedForCalibration > 0.5 && actual > 0.5) {
                calibrationRepo.addSample(
                    tripKm = tripKm,
                    tempAvgC = tAvg,
                    avgSpeedKmh = vAvg,
                    profile = profileAtEnd,
                    actualKwh100 = actual,
                    predictedKwh100 = predictedForCalibration
                )
            }

            scope.launch {
                tripRepository.finish(id, record)
                Log.i(TAG, "Trip finished in DB, id=$id")
                scope.launch { runCatching { TelegramBackupUploader.maybeAutoBackup(activity.applicationContext) } }

                val summary = tripRepository.getTodaySummary()
                withContext(Dispatchers.Main) { daySummaryUiUpdater(summary) }
            }
        }
    }

    private fun startTrackRecording(lastKnownLocation: Location?, smoothedSpeedKmh: Float) {
        tripTrackJob?.cancel()
        tripTrackJob = scope.launch {
            Log.i(TAG, "Started 10s track recording loop")
            while (isActive) {
                val id = currentTripId
                if (id != null) {
                    val loc = carLocationProvider.getCurrentLocation() ?: lastKnownLocation
                    if (loc != null) {
                        val now = System.currentTimeMillis()
                        tripRepository.insertTrackPoint(id, loc.latitude, loc.longitude, now, smoothedSpeedKmh)
                        Log.d(TAG, "Track point saved: ${loc.latitude}, ${loc.longitude}, speed=${smoothedSpeedKmh}")
                    } else {
                        Log.w(TAG, "Track recording: location is null")
                    }
                }
                delay(TRACK_WRITE_INTERVAL_MS)
            }
        }
    }

    private fun stopTrackRecording() {
        tripTrackJob?.cancel()
        tripTrackJob = null
        Log.i(TAG, "Stopped track recording loop")
    }

    suspend fun daySummaryLoop() {
        while (currentCoroutineContext().isActive) {
            try {
                val summary = tripRepository.getTodaySummary()
                withContext(Dispatchers.Main) {
                    daySummaryUiUpdater(summary)
                }
            } catch (t: Throwable) {
                Log.e(TAG, "daySummaryLoop failed", t)
            }
            delay(DAY_SUMMARY_REFRESH_MS)
        }
    }
}