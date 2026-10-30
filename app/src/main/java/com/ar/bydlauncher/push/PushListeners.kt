package com.ar.bydlauncher.push

import android.hardware.bydauto.BYDAutoEventValue
import android.hardware.bydauto.ac.AbsBYDAutoAcListener
import android.hardware.bydauto.bodywork.AbsBYDAutoBodyworkListener
import android.hardware.bydauto.charging.AbsBYDAutoChargingListener
import android.hardware.bydauto.energy.AbsBYDAutoEnergyListener
import android.hardware.bydauto.engine.AbsBYDAutoEngineListener
import android.hardware.bydauto.gb.AbsBYDAutoGBListener
import android.hardware.bydauto.gearbox.AbsBYDAutoGearboxListener
import android.hardware.bydauto.instrument.AbsBYDAutoInstrumentListener
import android.hardware.bydauto.light.AbsBYDAutoLightListener
import android.hardware.bydauto.ota.AbsBYDAutoOtaListener
import android.hardware.bydauto.power.AbsBYDAutoPowerListener
import android.hardware.bydauto.safetybelt.AbsBYDAutoSafetyBeltListener
import android.hardware.bydauto.setting.AbsBYDAutoSettingListener
import android.hardware.bydauto.speed.AbsBYDAutoSpeedListener
import android.hardware.bydauto.statistic.AbsBYDAutoStatisticListener
import android.hardware.bydauto.wiper.AbsBYDAutoWiperListener
import android.os.SystemClock
import android.util.Log

/**
 * Прошивка отвергает dynamic Proxy над IBYDAutoListener — нужен настоящий подкласс Abs-класса
 * своего устройства. onDataChanged там final, поэтому хук — onDataEventChanged: его eventType
 * и есть FID. Колбэки приходят на binder-потоке внутри кода вендора: только передаём числа
 * в [PushSink] и НИКОГДА не даём throwable выйти наружу.
 */
internal fun interface PushSink {
    fun onEvent(fid: Int, intValue: Int, doubleValue: Double, tsElapsed: Long)
}

private const val TAG = "PushDaemon"

private inline fun safeDispatch(eventType: Int, eventValue: BYDAutoEventValue?, block: () -> Unit) {
    try {
        block()
    } catch (t: Throwable) {
        // Ловим любые исключения прошивки (включая SecurityException из-за uid=shell)
        Log.w(TAG, "Vendor callback SecurityException/Error suppressed for fid=$eventType: ${t.javaClass.simpleName}: ${t.message}")
    }
}

private fun PushSink.dispatch(eventType: Int, value: BYDAutoEventValue?) {
    try {
        onEvent(eventType, value?.intValue ?: 0, value?.doubleValue ?: 0.0, SystemClock.elapsedRealtime())
    } catch (t: Throwable) {
        Log.w(TAG, "sink failed for fid=$eventType: $t")
    }
}

internal class AcPushListener(private val s: PushSink) : AbsBYDAutoAcListener() {
    override fun onDataEventChanged(eventType: Int, eventValue: BYDAutoEventValue?) =
        safeDispatch(eventType, eventValue) { s.dispatch(eventType, eventValue) }
}

internal class BodyworkPushListener(private val s: PushSink) : AbsBYDAutoBodyworkListener() {
    override fun onDataEventChanged(eventType: Int, eventValue: BYDAutoEventValue?) =
        safeDispatch(eventType, eventValue) { s.dispatch(eventType, eventValue) }
}

internal class LightPushListener(private val s: PushSink) : AbsBYDAutoLightListener() {
    override fun onDataEventChanged(eventType: Int, eventValue: BYDAutoEventValue?) =
        safeDispatch(eventType, eventValue) { s.dispatch(eventType, eventValue) }
}

internal class PowerPushListener(private val s: PushSink) : AbsBYDAutoPowerListener() {
    override fun onDataEventChanged(eventType: Int, eventValue: BYDAutoEventValue?) =
        safeDispatch(eventType, eventValue) { s.dispatch(eventType, eventValue) }
}

internal class InstrumentPushListener(private val s: PushSink) : AbsBYDAutoInstrumentListener() {
    override fun onDataEventChanged(eventType: Int, eventValue: BYDAutoEventValue?) =
        safeDispatch(eventType, eventValue) { s.dispatch(eventType, eventValue) }
}

internal class ChargingPushListener(private val s: PushSink) : AbsBYDAutoChargingListener() {
    override fun onDataEventChanged(eventType: Int, eventValue: BYDAutoEventValue?) =
        safeDispatch(eventType, eventValue) { s.dispatch(eventType, eventValue) }
}

internal class GearboxPushListener(private val s: PushSink) : AbsBYDAutoGearboxListener() {
    override fun onDataEventChanged(eventType: Int, eventValue: BYDAutoEventValue?) =
        safeDispatch(eventType, eventValue) { s.dispatch(eventType, eventValue) }
}

internal class EnginePushListener(private val s: PushSink) : AbsBYDAutoEngineListener() {
    override fun onDataEventChanged(eventType: Int, eventValue: BYDAutoEventValue?) =
        safeDispatch(eventType, eventValue) { s.dispatch(eventType, eventValue) }
}

internal class SpeedPushListener(private val s: PushSink) : AbsBYDAutoSpeedListener() {
    override fun onDataEventChanged(eventType: Int, eventValue: BYDAutoEventValue?) =
        safeDispatch(eventType, eventValue) { s.dispatch(eventType, eventValue) }
}

internal class StatisticPushListener(private val s: PushSink) : AbsBYDAutoStatisticListener() {
    override fun onDataEventChanged(eventType: Int, eventValue: BYDAutoEventValue?) =
        safeDispatch(eventType, eventValue) { s.dispatch(eventType, eventValue) }
}

internal class SettingPushListener(private val s: PushSink) : AbsBYDAutoSettingListener() {
    override fun onDataEventChanged(eventType: Int, eventValue: BYDAutoEventValue?) =
        safeDispatch(eventType, eventValue) { s.dispatch(eventType, eventValue) }
}

internal class OtaPushListener(private val s: PushSink) : AbsBYDAutoOtaListener() {
    override fun onDataEventChanged(eventType: Int, eventValue: BYDAutoEventValue?) =
        safeDispatch(eventType, eventValue) { s.dispatch(eventType, eventValue) }
}

internal class GbPushListener(private val s: PushSink) : AbsBYDAutoGBListener() {
    override fun onDataEventChanged(eventType: Int, eventValue: BYDAutoEventValue?) =
        safeDispatch(eventType, eventValue) { s.dispatch(eventType, eventValue) }
}

internal class SafetyBeltPushListener(private val s: PushSink) : AbsBYDAutoSafetyBeltListener() {
    override fun onDataEventChanged(eventType: Int, eventValue: BYDAutoEventValue?) =
        safeDispatch(eventType, eventValue) { s.dispatch(eventType, eventValue) }
}

internal class EnergyPushListener(private val s: PushSink) : AbsBYDAutoEnergyListener() {
    override fun onDataEventChanged(eventType: Int, eventValue: BYDAutoEventValue?) =
        safeDispatch(eventType, eventValue) { s.dispatch(eventType, eventValue) }
}

internal class WiperPushListener(private val s: PushSink) : AbsBYDAutoWiperListener() {
    override fun onDataEventChanged(eventType: Int, eventValue: BYDAutoEventValue?) =
        safeDispatch(eventType, eventValue) { s.dispatch(eventType, eventValue) }
}

/** Класс устройства, который демон создаёт рефлексией (getInstance(Context)). */
internal val PUSH_DEVICE_CLASSES: Map<Int, String> = mapOf(
    1000 to "android.hardware.bydauto.ac.BYDAutoAcDevice",
    1001 to "android.hardware.bydauto.bodywork.BYDAutoBodyworkDevice",
    1004 to "android.hardware.bydauto.light.BYDAutoLightDevice",
    1005 to "android.hardware.bydauto.power.BYDAutoPowerDevice",
    1006 to "android.hardware.bydauto.energy.BYDAutoEnergyDevice",
    1007 to "android.hardware.bydauto.instrument.BYDAutoInstrumentDevice",
    1009 to "android.hardware.bydauto.charging.BYDAutoChargingDevice",
    1011 to "android.hardware.bydauto.gearbox.BYDAutoGearboxDevice",
    1012 to "android.hardware.bydauto.engine.BYDAutoEngineDevice",
    1013 to "android.hardware.bydauto.speed.BYDAutoSpeedDevice",
    1014 to "android.hardware.bydauto.statistic.BYDAutoStatisticDevice",
    1023 to "android.hardware.bydauto.setting.BYDAutoSettingDevice",
    1032 to "android.hardware.bydauto.ota.BYDAutoOtaDevice",
    1039 to "android.hardware.bydauto.gb.BYDAutoGBDevice",
    1042 to "android.hardware.bydauto.safetybelt.BYDAutoSafetyBeltDevice",
    1046 to "android.hardware.bydauto.wiper.BYDAutoWiperDevice",
)

/** Слушатель, подходящий устройству, или null — для устройства нет подкласса. */
internal fun pushListenerFor(device: Int, sink: PushSink): Any? = when (device) {
    1000 -> AcPushListener(sink)
    1001 -> BodyworkPushListener(sink)
    1004 -> LightPushListener(sink)
    1005 -> PowerPushListener(sink)
    1006 -> EnergyPushListener(sink)
    1007 -> InstrumentPushListener(sink)
    1009 -> ChargingPushListener(sink)
    1011 -> GearboxPushListener(sink)
    1012 -> EnginePushListener(sink)
    1013 -> SpeedPushListener(sink)
    1014 -> StatisticPushListener(sink)
    1023 -> SettingPushListener(sink)
    1032 -> OtaPushListener(sink)
    1042 -> SafetyBeltPushListener(sink)
    1046 -> WiperPushListener(sink)
    else -> null
}