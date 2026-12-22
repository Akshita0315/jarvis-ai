package com.jarvis.jarvis_device

import android.content.Context
import android.os.BatteryManager
import android.os.Build
import io.flutter.embedding.engine.plugins.FlutterPlugin

/** Connects the Pigeon interface to the classes that do the work. */
class JarvisDevicePlugin : FlutterPlugin, JarvisDeviceApi {
    private lateinit var context: Context
    private lateinit var flashlight: Flashlight
    private lateinit var sound: Sound
    private lateinit var brightness: Brightness
    private lateinit var launcher: Launcher

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        context = binding.applicationContext
        flashlight = Flashlight(context)
        sound = Sound(context)
        brightness = Brightness(context)
        launcher = Launcher(context)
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

    override fun getVolume(stream: VolumeStream) = sound.getVolume(stream)
    override fun setVolume(stream: VolumeStream, percent: Long) = sound.setVolume(stream, percent)
    override fun setDoNotDisturb(on: Boolean) = sound.setDoNotDisturb(on)
    override fun mediaControl(action: MediaAction) = sound.control(action)

    override fun getBrightness() = brightness.get()
    override fun setBrightness(percent: Long) = brightness.set(percent)
    override fun canSetBrightness() = brightness.isAllowed
    override fun openBrightnessPermission() = brightness.openPermission()

    override fun getInstalledApps() = launcher.installedApps()
    override fun openApp(packageName: String) = launcher.openApp(packageName)
    override fun openSettingsPanel(panel: SettingsPanel) = launcher.openPanel(panel)
    override fun openUrl(url: String) = launcher.openUrl(url)
    override fun setAlarm(hour: Long, minute: Long, label: String?, days: List<Long>) =
        launcher.setAlarm(hour, minute, label, days)
    override fun setTimer(seconds: Long, label: String?) = launcher.setTimer(seconds, label)
}
