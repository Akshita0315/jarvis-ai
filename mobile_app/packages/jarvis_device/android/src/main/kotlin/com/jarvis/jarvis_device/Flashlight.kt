package com.jarvis.jarvis_device

import android.content.Context
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper

/** Torch control. Android needs no camera permission for this. */
internal class Flashlight(context: Context) {
    private val cameras = context.getSystemService(CameraManager::class.java)

    private val cameraId: String? by lazy {
        try {
            cameras.cameraIdList.firstOrNull {
                cameras.getCameraCharacteristics(it)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        } catch (_: CameraAccessException) {
            null
        }
    }

    /** Follows the real torch, including changes made from quick settings. */
    var isOn = false
        private set

    val isAvailable get() = cameraId != null

    private val callback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(id: String, enabled: Boolean) {
            if (id == cameraId) isOn = enabled
        }
    }

    init {
        cameras.registerTorchCallback(callback, Handler(Looper.getMainLooper()))
    }

    fun set(on: Boolean) {
        val id = cameraId
            ?: throw FlutterError("no_flashlight", "This phone has no flashlight.")
        try {
            cameras.setTorchMode(id, on)
            isOn = on
        } catch (_: CameraAccessException) {
            throw FlutterError(
                "flashlight_busy", "Another app is using the camera.",
            )
        }
    }

    fun close() = cameras.unregisterTorchCallback(callback)
}
