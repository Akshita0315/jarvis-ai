package com.jarvis.jarvis_device

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.text.format.DateUtils
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.jarvis.jarvis_device.policy.LogEntry
import com.jarvis.jarvis_device.policy.Origin
import com.jarvis.jarvis_device.voice.UserVoice

/**
 * The user's own controls. It is native, and the only place a rule can be
 * loosened, so nothing that runs in Flutter can do it. Loosening asks for a
 * fingerprint or PIN; tightening never does.
 */
class SafetyActivity : Activity() {
    private val safety by lazy { Safety.get(this) }

    /** Lasts until the user leaves this screen. */
    private var verified = false

    override fun onResume() {
        super.onResume()
        showControls()
    }

    override fun onStop() {
        super.onStop()
        verified = false
    }

    private fun showControls(): Unit = showPage {
        val store = safety.store
        text("Safety", 28f)

        text(
            if (store.stopped) "JARVIS is stopped. It will not do anything until you turn it on."
            else "JARVIS is on. Stopping it cancels everything at once.",
        )
        if (store.stopped) {
            button("Turn JARVIS on") { verify { safety.engine.resume(); showControls() } }
        } else {
            button("Stop JARVIS") { safety.engine.stop(); showControls() }
        }

        text(
            if (store.dryRun) "Dry run is on. JARVIS says what it would do, but does nothing."
            else "Dry run is off. JARVIS carries out your commands.",
        )
        if (store.dryRun) {
            button("Turn dry run off") { verify { store.dryRun = false; showControls() } }
        } else {
            button("Turn dry run on") { store.dryRun = true; showControls() }
        }

        text(
            "JARVIS only opens, reads and uses apps you choose. " +
                "Payment, bank and password apps are always left alone.",
        )
        button("Choose apps") { chooseApps() }

        text(
            if (store.usesAppsFreely) {
                "In those apps, JARVIS opens pages and searches without asking. It still asks " +
                    "before anything else, and never buys, sells, pays or deletes. " +
                    "This also counts for a laptop you linked."
            } else {
                "In those apps, JARVIS asks before every tap and before it types."
            },
        )
        if (store.usesAppsFreely) {
            button("Ask before every tap") { store.usesAppsFreely = false; showControls() }
        } else {
            button("Use apps without asking each time") {
                verify { store.usesAppsFreely = true; showControls() }
            }
        }

        text(
            if (store.keepsTalking) {
                "After a reply, JARVIS listens on for a few seconds, so you need not say " +
                    "\"Hey JARVIS\" again. You can also talk while it speaks. Other people nearby " +
                    "may be heard too."
            } else {
                "Every command needs \"Hey JARVIS\"."
            },
        )
        if (store.keepsTalking) {
            button("Always need \"Hey JARVIS\"") { store.keepsTalking = false; showControls() }
        } else {
            button("Keep the conversation going") {
                verify { store.keepsTalking = true; showControls() }
            }
        }

        text(
            if (safety.userVoice.isLearned) {
                "JARVIS only follows your voice. For sending and calling it needs a clear match, " +
                    "or a tap on the screen."
            } else {
                "Anyone near this phone can give commands, because JARVIS does not know your voice."
            },
        )
        if (safety.userVoice.isLearned) {
            button("Forget my voice") { verify { safety.userVoice.forget(); showControls() } }
        }
        button(if (safety.userVoice.isLearned) "Learn my voice again" else "Follow only my voice") {
            when {
                !UserVoice.isPossible -> say("This needs Android 13 or newer.")
                !has(android.Manifest.permission.RECORD_AUDIO) -> say("Allow the microphone first.")
                else -> verify { startActivity(LearnVoiceActivity.intent(this@SafetyActivity)) }
            }
        }

        val laptop = safety.link.laptop
        text(
            if (laptop != null) {
                "Your laptop ${laptop.name} can send commands to this phone, in your voice only. " +
                    "After your clear yes, it can also call and send SMS while this phone is locked."
            } else {
                "No laptop is linked, so commands only come from this phone."
            },
        )
        if (laptop != null) {
            button("Unlink ${laptop.name}") { safety.link.unlink(); showControls() }
        } else {
            button("Link a laptop") {
                verify { startActivity(LinkActivity.intent(this@SafetyActivity)) }
            }
        }

        text("See how JARVIS asks before it sends or calls. Nothing is sent.")
        button("Practise a confirmation") {
            safety.engine.practise { say(it.message ?: "You confirmed. Nothing was sent.") }
        }

        text("What you asked JARVIS to remember is kept on this phone only.")
        button("Memories") { showMemories() }

        text("Every action is listed on this phone only, without your messages or searches.")
        button("Activity log") { showLog() }
    }

    private fun chooseApps() {
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(8))
        }
        for ((app, isProtected) in safety.apps.list()) {
            list.addView(
                CheckBox(this).apply {
                    text = if (isProtected) "${app.label} (protected)" else app.label
                    isEnabled = !isProtected
                    isChecked = !isProtected && app.packageName in safety.store.allowedApps
                    setOnClickListener {
                        val allow = isChecked
                        if (!allow) {
                            safety.store.allowedApps -= app.packageName
                        } else {
                            // Shows as ticked only once it is really allowed.
                            isChecked = false
                            verify {
                                safety.store.allowedApps += app.packageName
                                isChecked = true
                            }
                        }
                    }
                },
            )
        }
        showDialog("Apps JARVIS may use", list)
    }

    private fun showMemories() {
        val list = TextView(this).apply {
            setPadding(dp(24), dp(8), dp(24), dp(8))
            text = safety.memories.all.joinToString("\n\n").ifEmpty { "Nothing yet." }
        }
        verify {
            showDialog("Memories", list) {
                setNeutralButton("Clear") { _, _ -> safety.memories.clear(); say("Memories cleared.") }
            }
        }
    }

    private fun showLog() {
        val entries = safety.log.latest(200)
        val list = TextView(this).apply {
            setPadding(dp(24), dp(8), dp(24), dp(8))
            text = entries.joinToString("\n\n", transform = ::describe).ifEmpty { "Nothing yet." }
        }
        showDialog("Activity log", list) {
            setNeutralButton("Clear") { _, _ -> verify { safety.log.clear(); say("Log cleared.") } }
        }
    }

    private fun describe(entry: LogEntry): String {
        val time = DateUtils.formatDateTime(
            this, entry.time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME,
        )
        val details = listOfNotNull(
            entry.tier?.let { "tier $it" },
            "confirmed".takeIf { entry.confirmed },
            entry.outcome.name.lowercase().replace('_', ' '),
            entry.code?.replace('_', ' '),
            "from your laptop".takeIf { entry.origin == Origin.LAPTOP },
        )
        return "$time\n${entry.tool.replace('_', ' ')} ${entry.summary}\n${details.joinToString(" · ")}"
    }

    private fun showDialog(
        title: String, content: android.view.View, more: AlertDialog.Builder.() -> Unit = {},
    ) {
        val scroll = ScrollView(this).apply {
            filterTouchesWhenObscured = true
            addView(content)
        }
        AlertDialog.Builder(this).setTitle(title).setView(scroll)
            .setPositiveButton("Close", null).apply(more).show()
    }

    private fun verify(allowed: () -> Unit) {
        if (verified) return allowed()
        BiometricPrompt.Builder(this)
            .setTitle("Confirm it is you")
            .setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL)
            .build()
            .authenticate(
                CancellationSignal(), mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(
                        result: BiometricPrompt.AuthenticationResult,
                    ) {
                        verified = true
                        allowed()
                    }

                    override fun onAuthenticationError(code: Int, message: CharSequence) {
                        say(
                            if (code == BiometricPrompt.BIOMETRIC_ERROR_NO_DEVICE_CREDENTIAL) {
                                "Set a screen lock on this phone first."
                            } else {
                                message
                            },
                        )
                    }
                },
            )
    }

    private fun say(message: CharSequence) =
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    companion object {
        fun intent(context: Context) = Intent(context, SafetyActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
