package com.ar.bydlauncher

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.ar.bydlauncher.db.*
import kotlinx.coroutines.*
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.text.SimpleDateFormat
import java.util.*

class TripsActivity : Activity() {

    companion object {
        private const val TAG = "TripsActivity"
    }

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private lateinit var tripRepository: TripRepository
    private lateinit var listContainer: LinearLayout
    private lateinit var mainScrollView: ScrollView

    private val expandedMonths = mutableSetOf<Long>()
    private val expandedWeeks = mutableSetOf<Long>()
    private val expandedDays = mutableSetOf<Long>()

    private val tripDateFmt = SimpleDateFormat("EEE, dd.MM · HH:mm", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        Configuration.getInstance().userAgentValue = "BYDLauncher/2.0 (com.ar.bydlauncher)"
        setContentView(R.layout.activity_trips)

        tripRepository = TripRepository(this)
        listContainer = findViewById(R.id.tripsList)
        mainScrollView = findViewById(R.id.tripsScroll) ?: run {
            listContainer.parent as ScrollView
        }

        findViewById<View>(R.id.tripsClose).setOnClickListener { finish() }

        loadTrips()
    }

    private fun loadTrips() {
        scope.launch {
            val monthGroups = tripRepository.getGroupedByMonthAndWeek()
            Log.i(TAG, "Loaded ${monthGroups.size} month groups")
            renderTrips(monthGroups)
        }
    }

    private fun renderTrips(monthGroups: List<TripMonthGroup>) {
        listContainer.removeAllViews()

        if (monthGroups.isEmpty()) {
            val empty = TextView(this).apply {
                text = getString(R.string.trips_empty)
                setTextColor(0xFF6B7180.toInt())
                textSize = 13f
                gravity = Gravity.CENTER
                setPadding(dp(20), dp(40), dp(20), dp(40))
                typeface = android.graphics.Typeface.MONOSPACE
            }
            listContainer.addView(empty)
            return
        }

        for (monthGroup in monthGroups) {
            listContainer.addView(buildMonthGroupRow(monthGroup))
        }
    }

    // ════════════════════════════════════════════════════════════
    //  УРОВЕНЬ 1: МЕСЯЧНЫЙ СПОЙЛЕР
    // ════════════════════════════════════════════════════════════
    private fun buildMonthGroupRow(mGroup: TripMonthGroup): View {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }

        val headerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundColor(0xFF1E232D.toInt())
            isClickable = true
            isFocusable = true
        }

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleView = TextView(this).apply {
            text = mGroup.stats.title
            setTextColor(0xFF00E5FF.toInt())
            textSize = 15f
            typeface = android.graphics.Typeface.MONOSPACE
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleRow.addView(titleView)

        val arrow = TextView(this).apply {
            text = if (expandedMonths.contains(mGroup.stats.periodStartMs)) "▲" else "▼"
            setTextColor(0xFF00E5FF.toInt())
            textSize = 14f
            typeface = android.graphics.Typeface.MONOSPACE
        }
        titleRow.addView(arrow)
        headerCard.addView(titleRow)

        val summary = TextView(this).apply {
            text = formatStatsString(mGroup.stats)
            setTextColor(0xFFD0D4DC.toInt())
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(0, dp(6), 0, 0)
        }
        headerCard.addView(summary)
        container.addView(headerCard)

        val weeksContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (expandedMonths.contains(mGroup.stats.periodStartMs)) View.VISIBLE else View.GONE
            setPadding(dp(8), dp(4), 0, 0)
        }

        for (wGroup in mGroup.weeks) {
            weeksContainer.addView(buildWeekGroupRow(wGroup))
        }
        container.addView(weeksContainer)

        headerCard.setOnClickListener {
            val isExpanded = weeksContainer.visibility == View.VISIBLE
            weeksContainer.visibility = if (isExpanded) View.GONE else View.VISIBLE
            arrow.text = if (isExpanded) "▼" else "▲"

            if (isExpanded) expandedMonths.remove(mGroup.stats.periodStartMs)
            else expandedMonths.add(mGroup.stats.periodStartMs)
        }

        return container
    }

    // ════════════════════════════════════════════════════════════
    //  УРОВЕНЬ 2: НЕДЕЛЬНЫЙ СПОЙЛЕР
    // ════════════════════════════════════════════════════════════
    private fun buildWeekGroupRow(wGroup: TripWeekGroup): View {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }

        val headerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setBackgroundColor(0xFF161A22.toInt())
            isClickable = true
            isFocusable = true
        }

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleView = TextView(this).apply {
            text = wGroup.stats.title
            setTextColor(0xFFE0E0E0.toInt())
            textSize = 13f
            typeface = android.graphics.Typeface.MONOSPACE
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleRow.addView(titleView)

        val arrow = TextView(this).apply {
            text = if (expandedWeeks.contains(wGroup.stats.periodStartMs)) "▲" else "▼"
            setTextColor(0xFF2E93FA.toInt())
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
        }
        titleRow.addView(arrow)
        headerCard.addView(titleRow)

        val summary = TextView(this).apply {
            text = formatStatsString(wGroup.stats)
            setTextColor(0xFF4FD1C5.toInt())
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(0, dp(4), 0, 0)
        }
        headerCard.addView(summary)
        container.addView(headerCard)

        val daysContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (expandedWeeks.contains(wGroup.stats.periodStartMs)) View.VISIBLE else View.GONE
            setPadding(dp(6), dp(2), 0, 0)
        }

        for (dGroup in wGroup.days) {
            daysContainer.addView(buildDayGroupRow(dGroup))
        }
        container.addView(daysContainer)

        headerCard.setOnClickListener {
            val isExpanded = daysContainer.visibility == View.VISIBLE
            daysContainer.visibility = if (isExpanded) View.GONE else View.VISIBLE
            arrow.text = if (isExpanded) "▼" else "▲"

            if (isExpanded) expandedWeeks.remove(wGroup.stats.periodStartMs)
            else expandedWeeks.add(wGroup.stats.periodStartMs)
        }

        return container
    }

    // ════════════════════════════════════════════════════════════
    //  УРОВЕНЬ 3: ЕЖЕДНЕВНЫЙ СПОЙЛЕР С ВЫДЕЛЕНИЕМ ВЫХОДНЫХ
    // ════════════════════════════════════════════════════════════
    private fun buildDayGroupRow(dGroup: TripDayGroup): View {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(4) }
        }

        val headerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setBackgroundColor(0xFF0F1218.toInt())
            isClickable = true
            isFocusable = true
        }

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val cal = Calendar.getInstance()
        cal.timeInMillis = dGroup.stats.periodStartMs
        val dayOfWeek = cal.get(Calendar.DAY_OF_WEEK)
        val isWeekend = dayOfWeek == Calendar.SATURDAY || dayOfWeek == Calendar.SUNDAY

        val titleColor = if (isWeekend) 0xFFEA5455.toInt() else 0xFF00E5FF.toInt()

        val titleView = TextView(this).apply {
            text = dGroup.stats.title
            setTextColor(titleColor)
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleRow.addView(titleView)

        val arrow = TextView(this).apply {
            text = if (expandedDays.contains(dGroup.stats.periodStartMs)) "▲" else "▼"
            setTextColor(titleColor)
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
        }
        titleRow.addView(arrow)
        headerCard.addView(titleRow)

        val summary = TextView(this).apply {
            text = formatStatsString(dGroup.stats)
            setTextColor(0xFF9094A0.toInt())
            textSize = 10f
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(0, dp(3), 0, 0)
        }
        headerCard.addView(summary)
        container.addView(headerCard)

        val tripsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (expandedDays.contains(dGroup.stats.periodStartMs)) View.VISIBLE else View.GONE
            setPadding(0, dp(2), 0, 0)
        }

        for (trip in dGroup.trips) {
            tripsContainer.addView(buildTripDetailRow(trip))
        }
        container.addView(tripsContainer)

        headerCard.setOnClickListener {
            val isExpanded = tripsContainer.visibility == View.VISIBLE
            tripsContainer.visibility = if (isExpanded) View.GONE else View.VISIBLE
            arrow.text = if (isExpanded) "▼" else "▲"

            if (isExpanded) expandedDays.remove(dGroup.stats.periodStartMs)
            else expandedDays.add(dGroup.stats.periodStartMs)
        }

        return container
    }

    // ════════════════════════════════════════════════════════════
    //  УРОВЕНЬ 4: КАРТОЧКА ПОЕЗДКИ С НАТИВНОЙ КАРТОЙ OSMDROID
    // ════════════════════════════════════════════════════════════
    @SuppressLint("ClickableViewAccessibility")
    private fun buildTripDetailRow(t: TripRecord): View {
        val cal = Calendar.getInstance()
        cal.timeInMillis = t.startedAt
        val dayOfWeek = cal.get(Calendar.DAY_OF_WEEK)
        val isWeekend = dayOfWeek == Calendar.SATURDAY || dayOfWeek == Calendar.SUNDAY

        val rawDate = tripDateFmt.format(Date(t.startedAt))
        val startTime = rawDate.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
        val endTime = t.endedAt?.let { SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(it)) } ?: "—"

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setBackgroundColor(0xFF0A0C10.toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(2) }
            isClickable = true
            isFocusable = true
        }

        val timeRow = TextView(this).apply {
            text = "$startTime → $endTime"
            setTextColor(if (isWeekend) 0xFFFF4D4D.toInt() else 0xFFB0B4BD.toInt())
            textSize = 10.5f
            typeface = android.graphics.Typeface.MONOSPACE
            letterSpacing = 0.05f
        }
        card.addView(timeRow)

        val metrics = TextView(this).apply {
            text = "%.1f км · %.1f кВт·ч · %.1f кВт·ч/100км · %d мин"
                .format(t.distanceKm, t.energyKwh, t.consumption, t.durationMin)
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 11.5f
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(0, dp(2), 0, dp(2))
        }
        card.addView(metrics)

        val sub1 = StringBuilder()
        if (t.startSoc != null || t.endSoc != null) {
            sub1.append("SOC: ${t.startSoc ?: "—"}% → ${t.endSoc ?: "—"}%  ")
        }
        if (t.avgSpeedKmh != null || t.maxSpeedKmh != null) {
            sub1.append("Скорость: ср %.1f / макс %.1f км/ч".format(t.avgSpeedKmh ?: 0.0, t.maxSpeedKmh ?: 0.0))
        }
        if (sub1.isNotEmpty()) {
            card.addView(TextView(this).apply {
                text = sub1.toString()
                setTextColor(0xFF8E939D.toInt())
                textSize = 9.5f
                typeface = android.graphics.Typeface.MONOSPACE
            })
        }

        val mapContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(280).toInt()
            ).apply { topMargin = dp(8) }
            visibility = View.GONE
            setBackgroundColor(0xFFF5F5F5.toInt())
        }

        var isMapLoaded = false

        card.setOnClickListener {
            if (mapContainer.visibility == View.GONE) {
                mapContainer.visibility = View.VISIBLE
                if (!isMapLoaded) {
                    isMapLoaded = true
                    val mapView = MapView(this@TripsActivity).apply {
                        layoutParams = FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT
                        )
                        setTileSource(TileSourceFactory.MAPNIK)
                        setMultiTouchControls(true)
                        isTilesScaledToDpi = true

                        setOnTouchListener { _, event ->
                            when (event.action) {
                                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                                    mainScrollView.requestDisallowInterceptTouchEvent(true)
                                }
                                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                    mainScrollView.requestDisallowInterceptTouchEvent(false)
                                }
                            }
                            false
                        }
                    }

                    mapContainer.addView(mapView)
                    loadOsmTrack(mapView, t.id)
                }
            } else {
                mapContainer.visibility = View.GONE
            }
        }

        card.addView(mapContainer)
        return card
    }

    // ════════════════════════════════════════════════════════════
    //  ЗАГРУЗКА НАТИВНОГО ТРЕКА В OSMDROID С ОКРАСКОЙ ПО СКОРОСТИ
    // ════════════════════════════════════════════════════════════
    private fun loadOsmTrack(mapView: MapView, tripId: Long) {
        scope.launch {
            val points = tripRepository.getTrackPoints(tripId)
            if (points.isEmpty()) return@launch

            var minLat = 90.0
            var maxLat = -90.0
            var minLon = 180.0
            var maxLon = -180.0

            for (p in points) {
                if (p.lat < minLat) minLat = p.lat
                if (p.lat > maxLat) maxLat = p.lat
                if (p.lon < minLon) minLon = p.lon
                if (p.lon > maxLon) maxLon = p.lon
            }

            // Увеличили толщину линии инлайн-предпросмотра до 18dp для соответствия
            val strokeWidthPx = dp(18).toFloat()

            // Отрисовка цветных сегментов
            for (i in 0 until points.size - 1) {
                val p1 = points[i]
                val p2 = points[i + 1]

                // Fallback для скорости
                var speedKmh = p1.speedKmh ?: 0f
                if (speedKmh <= 0.1f && p2.ts > p1.ts) {
                    val distMeters = calculateDistanceMeters(p1.lat, p1.lon, p2.lat, p2.lon)
                    val timeSec = (p2.ts - p1.ts) / 1000.0
                    if (timeSec > 0) {
                        val calculatedSpeed = (distMeters / timeSec) * 3.6
                        if (calculatedSpeed in 0.5..160.0) {
                            speedKmh = calculatedSpeed.toFloat()
                        }
                    }
                }

                val color = getSpeedColor(speedKmh)
                Log.d(TAG, "Трасса $i: speed = $speedKmh km/h, color = #${Integer.toHexString(color)}")

                val segmentPolyline = Polyline(mapView).apply {
                    setPoints(listOf(GeoPoint(p1.lat, p1.lon), GeoPoint(p2.lat, p2.lon)))

                    outlinePaint.apply {
                        this.color = color
                        this.strokeWidth = strokeWidthPx
                        this.strokeCap = Paint.Cap.ROUND
                        this.strokeJoin = Paint.Join.ROUND
                        this.isAntiAlias = true
                    }

                    this.color = color
                }
                mapView.overlays.add(segmentPolyline)
            }

            // Маркер старта
            val startPoint = GeoPoint(points.first().lat, points.first().lon)
            val startMarker = Marker(mapView).apply {
                position = startPoint
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                title = "Старт"
            }
            mapView.overlays.add(startMarker)

            // Маркер финиша
            if (points.size > 1) {
                val endPoint = GeoPoint(points.last().lat, points.last().lon)
                val endMarker = Marker(mapView).apply {
                    position = endPoint
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                    title = "Финиш"
                }
                mapView.overlays.add(endMarker)
            }

            // Автоматическое масштабирование камеры
            val boundingBox = BoundingBox(maxLat, maxLon, minLat, minLon)
            mapView.post {
                mapView.zoomToBoundingBox(boundingBox, true, dp(40))
            }

            mapView.invalidate()
        }
    }

    // Сочные, неоновые цвета для максимальной яркости
    private fun getSpeedColor(speedKmh: Float): Int {
        return when {
            speedKmh <= 15f -> Color.parseColor("#00E676") // Насыщенный ярко-зеленый (неон)
            speedKmh <= 35f -> Color.parseColor("#AEEA00") // Контрастный салатовый
            speedKmh <= 60f -> Color.parseColor("#FFD600") // Сигнально-желтый
            speedKmh <= 90f -> Color.parseColor("#FF6D00") // Глубокий оранжевый
            else -> Color.parseColor("#FF1744")            // Кислотно-красный
        }
    }

    private fun calculateDistanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371000.0 // в метрах
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
                Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) *
                Math.sin(dLon / 2) * Math.sin(dLon / 2)
        val c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
        return r * c
    }

    private fun formatStatsString(s: TripGroupStats): String {
        val h = s.totalDurationMin / 60
        val m = s.totalDurationMin % 60
        val avgTripH = s.avgTripDurationMin.toInt() / 60
        val avgTripM = s.avgTripDurationMin.toInt() % 60
        val avgDurationStr = if (avgTripH > 0) "${avgTripH}ч ${avgTripM}м" else "${avgTripM}мин"

        return "🚗 %.1f км  ·  ⏱ %dч %02dм  ·  ⚡ %.1f кВт·ч (%.1f кВт·ч/100км)\n"
            .format(s.totalDistanceKm, h, m, s.totalEnergyKwh, s.avgConsumption) +
                "📊 Ср. поездка: %.1f км  ·  %s  ·  Поездок: %d"
                    .format(s.avgTripDistanceKm, avgDurationStr, s.tripCount)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        scope.cancel()
        tripRepository.close()
        super.onDestroy()
    }
}