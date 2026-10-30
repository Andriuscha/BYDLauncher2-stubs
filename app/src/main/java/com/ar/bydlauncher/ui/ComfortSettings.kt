package com.ar.bydlauncher.ui

import android.content.Context
import android.view.KeyEvent

/**
 * Настройки окна «Климат»: время автозакрытия и кнопка руля, которая его открывает.
 * Хранятся в отдельном prefs-файле.
 */
class ComfortSettings(context: Context) {

    companion object {
        const val DEFAULT_AUTO_CLOSE_SEC = 10
        const val MIN_AUTO_CLOSE_SEC = 3
        const val MAX_AUTO_CLOSE_SEC = 120

        private const val PREFS = "comfort_popup"
        private const val K_AUTO_CLOSE = "auto_close_sec"
        private const val K_HAS_KEY = "wheel_key_set"
        private const val K_KEY_CODE = "wheel_key_code"
        private const val K_SCAN_CODE = "wheel_scan_code"
    }

    private val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Через сколько секунд без касаний окно закрывается само. */
    var autoCloseSec: Int
        get() = p.getInt(K_AUTO_CLOSE, DEFAULT_AUTO_CLOSE_SEC)
            .coerceIn(MIN_AUTO_CLOSE_SEC, MAX_AUTO_CLOSE_SEC)
        set(v) {
            p.edit().putInt(K_AUTO_CLOSE, v.coerceIn(MIN_AUTO_CLOSE_SEC, MAX_AUTO_CLOSE_SEC)).apply()
        }

    val hasWheelKey: Boolean get() = p.getBoolean(K_HAS_KEY, false)
    val wheelKeyCode: Int get() = p.getInt(K_KEY_CODE, KeyEvent.KEYCODE_UNKNOWN)
    val wheelScanCode: Int get() = p.getInt(K_SCAN_CODE, 0)

    fun setWheelKey(e: KeyEvent) {
        p.edit()
            .putBoolean(K_HAS_KEY, true)
            .putInt(K_KEY_CODE, e.keyCode)
            .putInt(K_SCAN_CODE, e.scanCode)
            .apply()
    }

    fun clearWheelKey() {
        p.edit().remove(K_HAS_KEY).remove(K_KEY_CODE).remove(K_SCAN_CODE).apply()
    }

    /** Совпадает ли нажатая клавиша с назначенной: код клавиши и, если он был записан, скан-код. */
    fun matchesWheelKey(e: KeyEvent): Boolean {
        if (!hasWheelKey) return false
        // Если keyCode не совпадает, проверяем scanCode (для нестандартных кнопок)
        if (e.keyCode != wheelKeyCode) {
            return wheelScanCode != 0 && e.scanCode == wheelScanCode
        }
        val scan = wheelScanCode
        return scan == 0 || e.scanCode == scan
    }

    fun wheelKeyDescription(): String {
        if (!hasWheelKey) return "не назначена"
        val name = KeyEvent.keyCodeToString(wheelKeyCode).removePrefix("KEYCODE_")
        val scan = wheelScanCode
        return if (scan != 0) "$name (код $wheelKeyCode, скан $scan)" else "$name (код $wheelKeyCode)"
    }
}