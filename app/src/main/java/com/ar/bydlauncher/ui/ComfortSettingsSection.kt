package com.ar.bydlauncher.ui

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.ar.bydlauncher.R
import com.ar.bydlauncher.adb.AdbClient
import com.ar.bydlauncher.service.HardKeyBridge
import com.ar.bydlauncher.service.HardKeyService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Блок настроек окна «Климат» для экрана настроек (в стиле остальных строк):
 *  • время автозакрытия, секунды (по умолчанию 10);
 *  • кнопка руля, которая открывает окно (режим «нажмите кнопку»);
 *  • состояние перехвата клавиш и кнопка его включения.
 */
object ComfortSettingsSection {

    private const val CAPTURE_TIMEOUT_MS = 20_000L
    private const val C_TITLE = 0xFFE8ECF4.toInt()
    private const val C_SUB = 0xFF6E7689.toInt()
    private const val C_WHITE = 0xFFFFFFFF.toInt()

    private val ui = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun create(activity: Activity, adb: AdbClient): View {
        val settings = ComfortSettings(activity)
        val d = activity.resources.displayMetrics.density
        fun dp(v: Float) = (v * d).toInt()

        fun text(t: String, sp: Float, color: Int, bold: Boolean, spacing: Float) = TextView(activity).apply {
            text = t
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            typeface = Typeface.create(Typeface.MONOSPACE, if (bold) Typeface.BOLD else Typeface.NORMAL)
            letterSpacing = spacing
        }

        fun row(): LinearLayout = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_settings_row)
            setPadding(dp(20f), dp(14f), dp(20f), dp(14f))
            isClickable = true
            isFocusable = true
        }

        fun textBlock(title: String, sub: TextView): LinearLayout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(title.uppercase(), 13f, C_TITLE, true, 0.05f))
            addView(sub, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(3f) })
        }

        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        root.addView(text("ОКНО «КЛИМАТ»", 18f, C_WHITE, true, 0.06f), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(30f) })
        root.addView(text("Всплывающее окно управления климатом", 12f, C_SUB, false, 0.04f),
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(22f) })

        // ── 1. автозакрытие ──
        val subAuto = text("", 11f, C_SUB, false, 0.04f)
        val valueAuto = text("", 16f, C_WHITE, true, 0.04f).apply {
            gravity = Gravity.CENTER
            minWidth = dp(64f)
        }
        fun refreshAuto() {
            val s = settings.autoCloseSec
            valueAuto.text = "$s с"
            subAuto.text = "Окно закроется через $s с без касаний (3–120)"
        }
        fun stepButton(label: String, delta: Int): TextView = text(label, 13f, C_WHITE, true, 0.02f).apply {
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_settings_btn_blue)
            isClickable = true
            setOnClickListener {
                settings.autoCloseSec = settings.autoCloseSec + delta
                refreshAuto()
            }
        }
        val autoRow = row().apply {
            addView(textBlock("Автозакрытие", subAuto), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            for ((label, delta) in listOf("−5" to -5, "−1" to -1)) {
                addView(stepButton(label, delta), LinearLayout.LayoutParams(dp(46f), dp(40f)).apply { marginStart = dp(6f) })
            }
            addView(valueAuto, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40f)).apply {
                marginStart = dp(6f)
            })
            for ((label, delta) in listOf("+1" to 1, "+5" to 5)) {
                addView(stepButton(label, delta), LinearLayout.LayoutParams(dp(46f), dp(40f)).apply { marginStart = dp(6f) })
            }
        }
        root.addView(autoRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        refreshAuto()

        // ── 2. кнопка руля ──
        val subKey = text("", 11f, C_SUB, false, 0.04f)
        fun refreshKey() { subKey.text = settings.wheelKeyDescription() + " · нажмите, чтобы назначить" }
        val keyRow = row().apply {
            addView(textBlock("Кнопка руля", subKey), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            setOnClickListener { showCaptureDialog(activity, settings) { refreshKey() } }
        }
        root.addView(keyRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8f) })
        refreshKey()

        // ── 3. перехват клавиш ──
        val subSvc = text("", 11f, C_SUB, false, 0.04f)
        fun refreshSvc() {
            subSvc.text = when {
                HardKeyService.isConnected ->
                    "Работает: «Назад» и кнопка руля ловятся при любом окне в фокусе"
                HardKeyService.isEnabled(activity) ->
                    "Включён в системе, но не подключён · нажмите, чтобы переподключить"
                else ->
                    "Выключен: клавиши видны только когда в фокусе лаунчер · нажмите, чтобы включить"
            }
        }
        val svcRow = row().apply {
            addView(textBlock("Перехват клавиш", subSvc), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            setOnClickListener {
                subSvc.text = "Подключаю…"
                ui.launch {
                    val ok = runCatching { HardKeyService.ensureEnabled(adb, activity, rebind = true) }
                        .getOrDefault(false)
                    withContext(Dispatchers.Main) {
                        refreshSvc()
                        Toast.makeText(
                            activity,
                            if (ok) "Перехват клавиш работает"
                            else "Не подключился: смотрите logcat, тег HardKeyService",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
        root.addView(svcRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8f) })
        refreshSvc()

        return root
    }

    /**
     * Диалог «нажмите кнопку на руле». Клавиша ловится двумя путями: глобально (через
     * HardKeyService, работает при любом окне в фокусе) и самим диалогом (если сервис выключен).
     */
    private fun showCaptureDialog(activity: Activity, settings: ComfortSettings, onDone: () -> Unit) {
        val handler = Handler(Looper.getMainLooper())
        var finished = false
        lateinit var dialog: AlertDialog

        fun finish() {
            if (finished) return
            finished = true
            handler.removeCallbacksAndMessages(null)
            HardKeyBridge.captureCallback = null
            runCatching { dialog.dismiss() }
            onDone()
        }

        fun accept(e: KeyEvent) {
            if (finished) return
            if (e.keyCode == KeyEvent.KEYCODE_BACK || e.keyCode == KeyEvent.KEYCODE_HOME) {
                Toast.makeText(activity, "Эту кнопку назначить нельзя", Toast.LENGTH_SHORT).show()
                return
            }
            settings.setWheelKey(e)
            Toast.makeText(activity, "Назначена: ${settings.wheelKeyDescription()}", Toast.LENGTH_LONG).show()
            finish()
        }

        dialog = AlertDialog.Builder(activity)
            .setTitle("Кнопка руля")
            .setMessage(
                "Нажмите кнопку на руле, которой нужно открывать окно «Климат».\n\n" +
                        "Ожидание 20 секунд. Отмена — «Назад» или кнопка ниже."
            )
            .setNegativeButton("Отмена") { _, _ -> finish() }
            .setNeutralButton("Сбросить") { _, _ -> settings.clearWheelKey(); finish() }
            .create()
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK) false
            else {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) accept(event)
                true
            }
        }
        dialog.setOnDismissListener { HardKeyBridge.captureCallback = null }

        HardKeyBridge.captureCallback = { e -> accept(e) }
        handler.postDelayed({ finish() }, CAPTURE_TIMEOUT_MS)
        dialog.show()
    }
}