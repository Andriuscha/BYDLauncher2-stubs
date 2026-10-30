package com.ar.bydlauncher // Укажите ваш основной пакет приложения

import android.content.ContentResolver
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import com.byd.spi.ipc.cursor.BinderCursor

object BydBinderHelper {

    private const val TAG = "BydBinderHelper"

    // Системный URI ContentProvider в DiCarServer
    private val BYD_PROVIDER_URI = Uri.parse("content://com.byd.car.carserver.provider")

    /**
     * Запрашивает IBinder системного сервиса BYD.
     *
     * @param resolver Context.contentResolver
     * @param serviceName Имя сервиса (например: "auto_device" или "climate")
     * @return IBinder объект или null в случае ошибки
     */
    fun getServiceBinder(resolver: ContentResolver, serviceName: String): IBinder? {
        return try {
            val extras = Bundle().apply {
                putString("service_name", serviceName)
            }

            // 1. Делаем IPC вызов в DiCarServer
            val response = resolver.call(
                BYD_PROVIDER_URI,
                "get_service_binder",
                serviceName,
                extras
            )

            if (response != null) {
                // 2. ВАЖНО: Указываем ClassLoader нашего BinderCursor
                response.classLoader = BinderCursor.BinderParcelable::class.java.classLoader

                // 3. Вытаскиваем Parcelable по ключу "binder"
                val parcelable = response.getParcelable<BinderCursor.BinderParcelable>(BinderCursor.KEY_BINDER)

                if (parcelable != null) {
                    val binder = parcelable.binder
                    Log.d(TAG, "Успешно получен IBinder для сервиса: $serviceName")
                    return binder
                }
            }
            null
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка при получении IBinder для $serviceName", e)
            null
        }
    }
}