package com.ar.bydlauncher.ui.climate

import android.view.KeyEvent

/**
 * Контроллер перехвата и маппинга физических кнопок руля для окна климата.
 */
class ComfortKeyHandler(
    private val controller: ClimateController,
    private val onKeyHandled: () -> Unit
) {

    companion object {
        // Коды и скан-коды BYD
        private const val KEYCODE_AUTO_VOLUME_UP = 291
        private const val KEYCODE_AUTO_VOLUME_DOWN = 292
        private const val SCANCODE_AUTO_VOLUME_UP = 115
        private const val SCANCODE_AUTO_VOLUME_DOWN = 114

        private const val SCANCODE_MEDIA_NEXT = 270
        private const val SCANCODE_MEDIA_PREVIOUS = 268
    }

    /**
     * Обработка события нажатия клавиши.
     * @return true, если клавиша перехвачена и её не нужно отдавать системе.
     */
    fun dispatchKeyEvent(event: KeyEvent, isShowing: Boolean): Boolean {
        if (!isShowing) return false

        // Глушим ACTION_UP, удержания и повторы
        if (event.action != KeyEvent.ACTION_DOWN) {
            return isHandledKey(event.keyCode, event.scanCode)
        }

        onKeyHandled()

        val code = event.keyCode
        val scan = event.scanCode

        return when {
            // ── Вентилятор (Обдув): Колёсико / Кнопки громкости ──
            code == KeyEvent.KEYCODE_VOLUME_UP ||
                    code == KEYCODE_AUTO_VOLUME_UP ||
                    scan == SCANCODE_AUTO_VOLUME_UP -> {
                controller.adjustFan(+1)
                true
            }

            code == KeyEvent.KEYCODE_VOLUME_DOWN ||
                    code == KEYCODE_AUTO_VOLUME_DOWN ||
                    scan == SCANCODE_AUTO_VOLUME_DOWN -> {
                controller.adjustFan(-1)
                true
            }

            code == KeyEvent.KEYCODE_VOLUME_MUTE -> {
                controller.toggleFanPower()
                true
            }

            // ── Температура: Переключатели треков (Вперед -> Т+, Назад -> Т-) ──
            code == KeyEvent.KEYCODE_MEDIA_NEXT ||
                    scan == SCANCODE_MEDIA_NEXT ||
                    code == KeyEvent.KEYCODE_NAVIGATE_NEXT ||
                    code == KeyEvent.KEYCODE_CHANNEL_UP -> {
                controller.adjustTemp(+1)
                true
            }

            code == KeyEvent.KEYCODE_MEDIA_PREVIOUS ||
                    scan == SCANCODE_MEDIA_PREVIOUS ||
                    code == KeyEvent.KEYCODE_NAVIGATE_PREVIOUS ||
                    code == KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                controller.adjustTemp(-1)
                true
            }

            else -> false
        }
    }

    private fun isHandledKey(keyCode: Int, scanCode: Int): Boolean {
        return keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
                keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
                keyCode == KEYCODE_AUTO_VOLUME_UP ||
                keyCode == KEYCODE_AUTO_VOLUME_DOWN ||
                scanCode == SCANCODE_AUTO_VOLUME_UP ||
                scanCode == SCANCODE_AUTO_VOLUME_DOWN ||
                keyCode == KeyEvent.KEYCODE_VOLUME_MUTE ||
                keyCode == KeyEvent.KEYCODE_MEDIA_NEXT ||
                keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS ||
                scanCode == SCANCODE_MEDIA_NEXT ||
                scanCode == SCANCODE_MEDIA_PREVIOUS ||
                keyCode == KeyEvent.KEYCODE_NAVIGATE_NEXT ||
                keyCode == KeyEvent.KEYCODE_NAVIGATE_PREVIOUS ||
                keyCode == KeyEvent.KEYCODE_CHANNEL_UP ||
                keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN
    }
}