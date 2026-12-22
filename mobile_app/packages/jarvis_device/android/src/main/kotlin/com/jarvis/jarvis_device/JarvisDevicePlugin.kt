package com.jarvis.jarvis_device

import android.content.Context
import android.os.BatteryManager
import android.os.Build
import io.flutter.embedding.engine.plugins.FlutterPlugin

/** Connects the Pigeon interface to the classes that do the work. */
class JarvisDevicePlugin : FlutterPlugin, JarvisDeviceApi {
    private lateinit var context: Context
    private lateinit var flashlight: Flashlight

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        context = binding.applicationContext
        flashlight = Flashlight(context)
        JarvisDeviceApi.setUp(binding.binaryMessenger, this)
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        JarvisDeviceApi.setUp(binding.binaryMessenger, null)
        flashlight.close()
    }

    override fun setFlashlight(on: Boolean) = flashlight.set(on)

    override fun getDeviceStatus(): DeviceStatus {
        val battery = context.getSystemService(BatteryManager::class.java)
        val percent = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return DeviceStatus(
            batteryPercent = percent.takeIf { it in 0..100 }?.toLong(),
            charging = battery.isCharging,
            hasFlashlight = flashlight.isAvailable,
            flashlightOn = flashlight.isOn,
            model = "${Build.MANUFACTURER} ${Build.MODEL}",
            androidVersion = Build.VERSION.RELEASE,
        )
    }
}
