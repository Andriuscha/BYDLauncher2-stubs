package com.ar.bydlauncher.service

import android.content.Context
import android.view.KeyEvent
import com.ar.bydlauncher.ui.ComfortPopup
import com.ar.bydlauncher.ui.ComfortSettings

/**
 * Единая точка обработки аппаратных клавиш для окна «Климат».
 */
object HardKeyBridge {

    interface Host {
        fun isPopupShowing(): Boolean
        fun togglePopup()
        fun dismissPopup()
        fun getPopup(): ComfortPopup?
    }

    @Volatile private var host: Host? = null
    @Volatile private var settings: ComfortSettings? = null

    @Volatile var captureCallback: ((KeyEvent) -> Unit)? = null

    fun attach(context: Context, h: Host) {
        settings = ComfortSettings(context.applicationContext)
        host = h
    }

    fun detach(h: Host) {
        if (host === h) host = null
    }

    /** @return true — клавиша обработана и дальше не передаётся. */
    fun onKey(e: KeyEvent): Boolean {
        val capture = captureCallback
        if (capture != null) {
            if (e.keyCode == KeyEvent.KEYCODE_BACK) return false
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) capture(e)
            return true
        }

        val h = host ?: return false
        val s = settings ?: return false

        // 1. ЕСЛИ ОКНО КЛИМАТА ОТКРЫТО:
        if (h.isPopupShowing()) {
            val popup = h.getPopup()
            if (popup != null) {
                // Если кнопка относится к климату (громкость, треки, назад) - отдаем поп-апу
                if (popup.dispatchKeyEvent(e)) {
                    return true // Поглощаем событие! Громкость магнитолы НЕ изменится.
                }
            }

            if (e.keyCode == KeyEvent.KEYCODE_BACK) {
                if (e.action == KeyEvent.ACTION_UP) h.dismissPopup()
                return true
            }
        }

        // 2. ОТКРЫТИЕ / ЗАКРЫТИЕ по заданной кнопке руля (нажатие колеса)
        if (s.matchesWheelKey(e)) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) h.togglePopup()
            return true
        }
        return false
    }
}