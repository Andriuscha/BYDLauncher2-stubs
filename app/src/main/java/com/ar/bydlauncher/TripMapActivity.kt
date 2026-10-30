package com.ar.bydlauncher

import android.app.Activity
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.ar.bydlauncher.db.TripRepository
import kotlinx.coroutines.*
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline

class TripMapActivity : Activity() {

    companion object {
        private const val TAG = "TripMapActivity"
    }

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private lateinit var repo: TripRepository
    private lateinit var mapView: MapView
    private lateinit var container: FrameLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Инициализация конфигурации osmdroid
        Configuration.getInstance().userAgentValue = "BYDLauncher/2.0 (com.ar.bydlauncher)"

        repo = TripRepository(this)

        // Создаем нативную разметку программно
        container = FrameLayout(this).apply {
            setBackgroundColor(0xFF0A0E18.toInt())
        }

        mapView = MapView(this).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            isTilesScaledToDpi = true
        }
        container.addView(mapView)

        // Добавляем кастомную кнопку "Назад" в верхний левый угол
        val closeButton = ImageView(this).apply {
            setImageResource(android.R.drawable.ic_menu_revert)
            setColorFilter(0xFFFFFFFF.toInt())
            setBackgroundColor(0x80000000.toInt())
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = FrameLayout.LayoutParams(dp(48), dp(48)).apply {
                gravity = Gravity.TOP or Gravity.START
                topMargin = dp(16)
                leftMargin = dp(16)
            }
            setOnClickListener { finish() }
        }
        container.addView(closeButton)

        setContentView(container)

        val tripId = intent.getLongExtra("TRIP_ID", -1L)
        if (tripId == -1L) {
            finish()
            return
        }

        loadTrack(tripId)
    }

    private fun loadTrack(tripId: Long) {
        scope.launch {
            val points = repo.getTrackPoints(tripId)
            if (points.isEmpty()) {
                val emptyView = TextView(this@TripMapActivity).apply {
                    text = "Нет GPS-данных для этой поездки"
                    setTextColor(0xFFB0B4BD.toInt())
                    textSize = 16f
                    typeface = android.graphics.Typeface.MONOSPACE
                    gravity = Gravity.CENTER
                }
                container.removeAllViews()
                container.addView(emptyView)
                return@launch
            }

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

            // Увеличили толщину линии до 18dp для максимальной видимости
            val strokeWidthPx = dp(18).toFloat()

            // Отрисовка сегментов трека с градиентом скорости
            for (i in 0 until points.size - 1) {
                val p1 = points[i]
                val p2 = points[i + 1]

                // Расчет fallback-скорости, если speedKmh равен 0 или null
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
                Log.d(TAG, "Сегмент $i: speed = $speedKmh km/h, color = #${Integer.toHexString(color)}")

                // Создаем полилайн и принудительно задаем уникальный Paint, отключая разделяемые ресурсы
                val segmentPolyline = Polyline(mapView).apply {
                    setPoints(listOf(GeoPoint(p1.lat, p1.lon), GeoPoint(p2.lat, p2.lon)))
                    this.color = color

                    // Явное пересоздание и изоляция Paint для OsmDroid
                    val customPaint = Paint().apply {
                        this.color = color
                        this.strokeWidth = strokeWidthPx
                        this.strokeCap = Paint.Cap.ROUND // Скругление концов
                        this.strokeJoin = Paint.Join.ROUND // Сглаживание углов/стыков
                        this.isAntiAlias = true
                    }
                    // Устанавливаем принудительно через нативный метод библиотеки
                    this.outlinePaint.set(customPaint)
                }
                mapView.overlays.add(segmentPolyline)
            }

            // Маркер старта (Зеленый)
            val startPoint = GeoPoint(points.first().lat, points.first().lon)
            val startMarker = Marker(mapView).apply {
                position = startPoint
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                title = "Старт"
            }
            mapView.overlays.add(startMarker)

            // Маркер финиша (Красный)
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

    // Обновленная палитра: неоновые, яркие палитры для лучшего контраста на дисплее
    private fun getSpeedColor(speedKmh: Float): Int {
        return when {
            speedKmh <= 15f -> Color.parseColor("#00E676") // Насыщенный ярко-зеленый (неон)
            speedKmh <= 35f -> Color.parseColor("#AEEA00") // Контрастный салатовый
            speedKmh <= 60f -> Color.parseColor("#FFD600") // Сигнально-желтый
            speedKmh <= 90f -> Color.parseColor("#FF6D00") // Глубокий оранжевый
            else -> Color.parseColor("#FF1744")            // Сочный, кислотно-красный
        }
    }

    private fun calculateDistanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371000.0 // Радиус Земли в метрах
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
                Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) *
                Math.sin(dLon / 2) * Math.sin(dLon / 2)
        val c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
        return r * c
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onResume() {
        super.onResume()
        mapView.onResume()
    }

    override fun onPause() {
        mapView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        scope.cancel()
        repo.close()
        mapView.onDetach()
        super.onDestroy()
    }
}