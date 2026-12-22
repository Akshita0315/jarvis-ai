package com.jarvis.jarvis_device

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.provider.Settings.System.SCREEN_BRIGHTNESS
import android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE
import android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
import com.jarvis.jarvis_device.policy.ToolError
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Screen brightness as the percentage shown on Android's own slider.
 *
 * The stored value (1 to 255) is not what the slider shows: Android maps it
 * through the curve below, so 50% on the slider is a much lower stored value.
 */
internal class Brightness(private val context: Context) {
    val isAllowed get() = Settings.System.canWrite(context)

    fun openPermission() = context.startActivity(
        Intent(
            Settings.ACTION_MANAGE_WRITE_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )

    fun get(): Int {
        val stored = Settings.System.getInt(context.contentResolver, SCREEN_BRIGHTNESS, MAX)
        val x = (stored - MIN).coerceIn(0, MAX - MIN) * 12.0 / (MAX - MIN)
        val slider = if (x <= 1) sqrt(x) * R else A * ln(x - B) + C
        return (slider * 100).roundToInt().coerceIn(0, 100)
    }

    fun set(percent: Int): Int {
        if (!isAllowed) {
            throw ToolError(
                "needs_permission", "Allow changing brightness in JARVIS setup first.",
            )
        }
        val slider = percent / 100.0
        val x = if (slider <= R) (slider / R) * (slider / R) else exp((slider - C) / A) + B
        val stored = MIN + (x / 12 * (MAX - MIN)).roundToInt()
        val settings = context.contentResolver
        // Automatic brightness would soon undo the change.
        Settings.System.putInt(settings, SCREEN_BRIGHTNESS_MODE, SCREEN_BRIGHTNESS_MODE_MANUAL)
        Settings.System.putInt(settings, SCREEN_BRIGHTNESS, stored.coerceIn(MIN, MAX))
        return percent
    }

    private companion object {
        const val MIN = 1
        const val MAX = 255

        // Hybrid log-gamma constants, as in Android's BrightnessUtils.
        const val R = 0.5
        const val A = 0.17883277
        const val B = 0.28466892
        const val C = 0.55991073
    }
}
