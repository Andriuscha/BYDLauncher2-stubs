package com.ar.bydlauncher.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.ar.bydlauncher.adb.AdbClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class HardKeyService : AccessibilityService() {

    override fun onKeyEvent(event: KeyEvent): Boolean {
        Log.d(TAG, "onKeyEvent: keyCode=${event.keyCode}, scanCode=${event.scanCode}, action=${event.action}")
        return HardKeyBridge.onKey(event)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onServiceConnected() {
        super.onServiceConnected()

        // Принудительно запрашиваем перехват и фильтрацию аппаратных клавиш на системном уровне
        val info = serviceInfo ?: AccessibilityServiceInfo()
        info.flags = info.flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        serviceInfo = info

        isConnected = true
        markBound(this)
        Log.i(TAG, "connected with KEY_EVENTS filter")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        isConnected = false
        Log.i(TAG, "unbound")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        isConnected = false
        Log.i(TAG, "destroyed")
        super.onDestroy()
    }

    companion object {
        private const val TAG = "HardKeyService"

        @Volatile
        var isConnected = false
            private set

        fun componentName(context: Context) =
            ComponentName(context.packageName, HardKeyService::class.java.name)

        fun isEnabled(context: Context): Boolean {
            val me = componentName(context)
            val enabled = Settings.Secure.getInt(
                context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0
            ) == 1
            if (!enabled) return false
            return currentList(context).any { ComponentName.unflattenFromString(it) == me }
        }

        private fun currentList(context: Context): List<String> =
            Settings.Secure.getString(
                context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty().split(':').filter { it.isNotBlank() }

        private const val RECOVERY_PREFS = "hardkey_recovery"
        private const val KEY_LAST_ATTEMPT_MS = "last_attempt_elapsed_ms"
        private const val KEY_FAIL_STREAK = "fail_streak"
        private const val MAX_QUICK_ATTEMPTS = 2
        private const val MIN_INTERVAL_MS = 10 * 60 * 1000L

        private fun markBound(context: Context) {
            val p = context.getSharedPreferences(RECOVERY_PREFS, Context.MODE_PRIVATE)
            if (p.getInt(KEY_FAIL_STREAK, 0) != 0) p.edit().putInt(KEY_FAIL_STREAK, 0).apply()
        }

        private fun recoveryAllowed(streak: Int, last: Long, now: Long): Boolean =
            streak < MAX_QUICK_ATTEMPTS || last == 0L || now < last || now - last >= MIN_INTERVAL_MS

        private fun shq(s: String) = "'" + s.replace("'", "'\\''") + "'"

        suspend fun recoverByForceStop(adb: AdbClient, context: Context): Boolean =
            withContext(Dispatchers.IO) {
                if (isConnected) return@withContext false
                val prefs = context.getSharedPreferences(RECOVERY_PREFS, Context.MODE_PRIVATE)
                val now = SystemClock.elapsedRealtime()
                val streak = prefs.getInt(KEY_FAIL_STREAK, 0)
                val last = prefs.getLong(KEY_LAST_ATTEMPT_MS, 0L)
                if (!recoveryAllowed(streak, last, now)) {
                    Log.i(TAG, "recover: пропуск, ограничитель частоты (streak=$streak)")
                    return@withContext false
                }
                val saved = prefs.edit()
                    .putLong(KEY_LAST_ATTEMPT_MS, now)
                    .putInt(KEY_FAIL_STREAK, streak + 1)
                    .commit()
                if (!saved) {
                    Log.w(TAG, "recover: не удалось сохранить отметку попытки, отмена")
                    return@withContext false
                }

                val me = componentName(context)
                val others = currentList(context)
                    .filter { ComponentName.unflattenFromString(it) != me }
                    .joinToString(":")
                val withMe = if (others.isEmpty()) me.flattenToString() else "$others:${me.flattenToString()}"
                val pkg = context.packageName
                val script = listOf(
                    "am force-stop $pkg",
                    "sleep 1",
                    "settings put secure enabled_accessibility_services ${shq(others)}",
                    "sleep 1",
                    "settings put secure enabled_accessibility_services ${shq(withMe)}",
                    "settings put secure accessibility_enabled 1",
                    "sleep 2",
                    "am start -n $pkg/.MainActivity"
                ).joinToString("; ")
                Log.w(TAG, "recover: force-stop + повторное включение + перезапуск (streak=${streak + 1})")
                val reply = try {
                    adb.shell("nohup sh -c ${shq(script)} >/dev/null 2>&1 &")
                } catch (e: Exception) {
                    Log.w(TAG, "recover: adb.shell упал: ${e.message}")
                    null
                }
                Log.i(TAG, "recover: команда отправлена, ответ adb=$reply")
                delay(4000)
                Log.w(TAG, "recover: процесс жив через 4 с — команда не сработала, попытка не засчитана")
                prefs.edit()
                    .putInt(KEY_FAIL_STREAK, streak)
                    .putLong(KEY_LAST_ATTEMPT_MS, last)
                    .commit()
                false
            }

        fun canWriteSecure(context: Context): Boolean =
            context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) ==
                    PackageManager.PERMISSION_GRANTED

        private fun putList(adb: AdbClient, context: Context, items: List<String>) {
            val value = items.joinToString(":")
            if (canWriteSecure(context)) {
                try {
                    Settings.Secure.putString(
                        context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, value
                    )
                    return
                } catch (e: SecurityException) {
                    Log.w(TAG, "putList: прямая запись не удалась, пробую через ADB", e)
                }
            }
            if (value.isEmpty()) adb.shell("settings delete secure enabled_accessibility_services")
            else adb.shell("settings put secure enabled_accessibility_services $value")
        }

        private fun putEnabledFlag(adb: AdbClient, context: Context) {
            if (canWriteSecure(context)) {
                try {
                    Settings.Secure.putInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
                    return
                } catch (e: SecurityException) {
                    Log.w(TAG, "putEnabledFlag: прямая запись не удалась, пробую через ADB", e)
                }
            }
            adb.shell("settings put secure accessibility_enabled 1")
        }

        suspend fun ensureEnabled(adb: AdbClient, context: Context, rebind: Boolean = false): Boolean =
            withContext(Dispatchers.IO) {
                if (isConnected) return@withContext true

                val me = componentName(context)
                val others = currentList(context)
                    .filter { ComponentName.unflattenFromString(it) != me }
                val enabledInSystem = isEnabled(context)
                Log.i(
                    TAG,
                    "ensureEnabled: enabledInSystem=$enabledInSystem connected=$isConnected " +
                            "rebind=$rebind directWrite=${canWriteSecure(context)}"
                )

                if (enabledInSystem && !rebind) return@withContext false

                if (enabledInSystem) {
                    Log.i(TAG, "rebind: запись есть, службы нет → recoverByForceStop")
                    recoverByForceStop(adb, context)
                    return@withContext false
                }
                putList(adb, context, others + me.flattenToString())
                putEnabledFlag(adb, context)

                repeat(20) {
                    if (isConnected) return@withContext true
                    delay(250)
                }
                Log.w(TAG, "ensureEnabled: служба не подключилась за 5 с")
                isConnected
            }
    }
}