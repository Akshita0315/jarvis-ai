package com.jarvis.jarvis_device

import android.app.Activity
import android.content.Context
import android.content.Intent
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.jarvis.jarvis_device.link.LaptopCode

/** Links the user's laptop. Safety opens it after a fingerprint or PIN. */
class LinkActivity : Activity() {
    private val safety by lazy { Safety.get(this) }

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        explain()
    }

    private fun explain() = showPage {
        text("Link a laptop", 28f)
        text(
            "Only one laptop can be linked. When you ask it to in your own voice, it can do on " +
                "this phone what you can do here by voice, from anywhere.",
        )
        text(
            "Messages and calls are still read out to you first, and need your clear yes. After " +
                "that, calls and SMS also work while this phone is locked.",
        )
        text("On the laptop, run: python -m voice.phone_link pair. Then scan the code it shows.")
        button("Scan the code") { scan() }
        button("Not now") { finish() }
    }

    /** Google Play services scans it, so JARVIS needs no access to the camera. */
    private fun scan() {
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        GmsBarcodeScanning.getClient(this, options).startScan()
            .addOnSuccessListener { result ->
                val code = result.rawValue?.let(LaptopCode::of)
                if (code == null) showResult("That is not a code from JARVIS on your laptop.") else check(code)
            }
            .addOnFailureListener { showResult("The scanner did not start. Try again in a minute.") }
    }

    private fun check(code: LaptopCode) = showPage {
        text("Link ${code.name}?", 28f)
        text("Only go on if this is your own laptop, in front of you.")
        button("Link it") {
            showPage { text("One moment...", 22f) }
            safety.link.link(code) { problem ->
                runOnUiThread {
                    showResult(problem ?: "Linked. Say to your laptop: turn on the torch on my phone.")
                }
            }
        }
        button("Cancel") { finish() }
    }

    private fun showResult(message: String) = showPage {
        text(message, 22f)
        button("Close") { finish() }
    }

    internal companion object {
        fun intent(context: Context) = Intent(context, LinkActivity::class.java)
    }
}
