package com.ar.bydlauncher.push

import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import java.lang.reflect.Method

internal const val OUTCOME_OK = "OK"
internal const val OUTCOME_SENT = "sent"
internal const val OUTCOME_NOT_IN_FEATURE_MAP = "not in feature map"
internal const val OUTCOME_UNSUPPORTED = "unsupported"

internal data class PushResult(val fid: Int, val device: Int, val outcome: String) {
    val live: Boolean get() = outcome == OUTCOME_OK || outcome == OUTCOME_SENT
}

/**
 * Контекст для getInstance(): BYDAutoBodyworkDevice.getInstance проверяет
 * enforceCallingOrSelfPermission на переданном Context. uid=shell — не пакет, локальная проверка
 * не авторитетна: разрешение на enableDevice проверяет сам autoservice, и его вердикт
 * попадает в таблицу результатов.
 */
internal class PermissiveContext(base: Context) : ContextWrapper(base) {
    override fun enforceCallingOrSelfPermission(permission: String, message: String?) = Unit
}

/**
 * Сторона демона: создаёт устройства BYDAuto, вешает на них слушатели и пробрасывает события в
 * [sink]. Всё — рефлексия, вызовы вендора; потокобезопасность таблиц держит [lock].
 */
internal class PushRegistry(
    private val context: Context,
    private val sink: PushSink,
) {
    private class Handle(
        val dev: Int,
        val device: Any,
        val listener: Any,
        val register: Method,
        val unregister: Method,
    )

    private val lock = Any()
    private val handles = HashMap<Int, Handle>()
    private val handleErrors = HashMap<Int, String>()

    /** Подписывается на все [subs] (fid → кандидаты устройств). Вызывать вне [lock] вендора. */
    fun subscribe(subs: List<Pair<Int, IntArray>>): List<PushResult> {
        unsubscribeAll()
        val out = ArrayList<PushResult>(subs.size)
        for ((fid, devices) in subs) {
            var last = PushResult(fid, devices.firstOrNull() ?: 0, OUTCOME_UNSUPPORTED)
            var done = false
            for (dev in devices) {
                val handle = handleFor(dev)
                if (handle == null) {
                    last = PushResult(fid, dev, handleErrors[dev] ?: OUTCOME_UNSUPPORTED)
                    continue
                }
                val outcome = runCatching {
                    handle.register.invoke(handle.device, handle.listener, intArrayOf(fid))
                    confirmRegistration(handle.device, fid)
                }.getOrElse {
                    Log.e(TAG, "Failed register FID $fid on DEV$dev", it)
                    describe(it)
                }
                Log.i(TAG, "register dev=$dev fid=$fid ->$outcome")
                last = PushResult(fid, dev, outcome)
                if (last.live) {
                    done = true
                    break
                }
            }
            out += last
            if (!done) Log.w(TAG, "fid=$fid not registered anywhere, last outcome:${last.outcome}")
        }
        return out
    }

    fun unsubscribeAll() {
        val taken = synchronized(lock) {
            val list = handles.values.toList()
            handles.clear()
            handleErrors.clear()
            list
        }
        for (h in taken) {
            runCatching { h.unregister.invoke(h.device, h.listener) }
                .onFailure { Log.w(TAG, "unregister dev=${h.dev} failed:${describe(it)}") }
        }
    }

    private fun handleFor(dev: Int): Handle? {
        synchronized(lock) {
            handles[dev]?.let { return it }
            if (handleErrors.containsKey(dev)) return null
        }
        val className = PUSH_DEVICE_CLASSES[dev]
        val listener = runCatching { pushListenerFor(dev, sink) }.getOrElse {
            Log.e(TAG, "pushListenerFor failed on dev=$dev", it)
            null
        }
        if (className == null || listener == null) {
            synchronized(lock) { handleErrors[dev] = OUTCOME_UNSUPPORTED }
            return null
        }
        return runCatching {
            val type = Class.forName(className)
            val device = type.getMethod("getInstance", Context::class.java).invoke(null, context)
                ?: error("getInstance(context) returned null")
            Handle(
                dev, device, listener,
                findListenerMethod(device, listener, "registerListener", withFeatureIds = true),
                findListenerMethod(device, listener, "unregisterListener", withFeatureIds = false),
            )
        }.onSuccess { h ->
            synchronized(lock) { handles[dev] = h }
        }.onFailure { t ->
            val text = describe(t)
            Log.w(TAG, "device $dev unavailable:$text", t)
            synchronized(lock) { handleErrors[dev] = text }
        }.getOrNull()
    }

    private companion object {
        const val TAG = "PushDaemon"
    }
}

/**
 * registerListener() молча возвращается, если checkDeviceFeatures отверг FID.
 */
internal fun confirmRegistration(device: Any, fid: Int): String {
    val map = listenerMapOf(device) ?: return OUTCOME_SENT
    val contains = runCatching {
        val m = map.javaClass.getMethod("containsId", Int::class.javaPrimitiveType)
        m.isAccessible = true
        m.invoke(map, fid) as? Boolean
    }.getOrNull() ?: return OUTCOME_SENT
    return if (contains) OUTCOME_OK else OUTCOME_NOT_IN_FEATURE_MAP
}

private fun listenerMapOf(device: Any): Any? {
    var type: Class<*>? = device.javaClass
    while (type != null) {
        val field = runCatching { type?.getDeclaredField("mIBYDAutoListenerMap") }.getOrNull()
        if (field != null) {
            return runCatching {
                field.isAccessible = true
                field.get(device)
            }.getOrNull()
        }
        type = type.superclass
    }
    return null
}

internal fun findListenerMethod(target: Any, listener: Any, name: String, withFeatureIds: Boolean): Method =
    target.javaClass.methods.firstOrNull { matchesListenerMethod(it, listener, name, withFeatureIds) }
        ?: throw NoSuchMethodException(name)

private fun matchesListenerMethod(m: Method, listener: Any, name: String, withFeatureIds: Boolean): Boolean {
    if (m.name != name) return false
    val p = m.parameterTypes
    if (p.size != (if (withFeatureIds) 2 else 1)) return false
    if (!p[0].isAssignableFrom(listener.javaClass)) return false
    return !withFeatureIds || p[1] == IntArray::class.java
}

internal fun describe(t: Throwable): String {
    val root = generateSequence(t) { it.cause }.last()
    return "${root.javaClass.simpleName}:${root.message ?: "(no message)"}"
}