package com.jarvis.jarvis_device

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.widget.TextView
import com.jarvis.jarvis_device.policy.Confirmation
import com.jarvis.jarvis_device.policy.Confirmer
import com.jarvis.jarvis_device.policy.PolicyEngine
import java.lang.ref.WeakReference

/** Asks on screen, and aloud while the microphone is on. */
internal class ScreenConfirmer(private val context: Context) : Confirmer {
    override fun ask(confirmation: Confirmation) {
        context.requireCanShow()
        context.startActivity(
            Intent(context, ConfirmActivity::class.java)
                .putExtra(ConfirmActivity.EXTRA_ID, confirmation.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        // In case the screen never appears or the phone is not unlocked.
        Handler(Looper.getMainLooper()).postDelayed(
            {
                if (ConfirmActivity.shownId != confirmation.id) {
                    Safety.get(context).engine.expire(confirmation.id)
                }
            },
            UNLOCK_MS,
        )
    }

    override fun dismiss() {
        ConfirmActivity.current.get()?.finish()
        Safety.get(context).voice?.questionClosed()
    }

    private companion object {
        const val UNLOCK_MS = 45_000L
    }
}

class ConfirmActivity : Activity() {
    private val engine by lazy { Safety.get(this).engine }
    private var id = ""
    private var timer: CountDownTimer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = WeakReference(this)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        open(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        open(intent)
    }

    private fun open(intent: Intent) {
        timer?.cancel()
        id = intent.getStringExtra(EXTRA_ID).orEmpty()
        val question = engine.pending(id) ?: return finish()
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (!keyguard.isKeyguardLocked) return showQuestion(question)

        // The question stays hidden until Android itself has unlocked the phone.
        showPage { text("Unlock your phone to continue", 22f) }
        keyguard.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = showQuestion(question)
                override fun onDismissCancelled() = answer(false)
                override fun onDismissError() = answer(false)
            },
        )
    }

    private fun showQuestion(question: Confirmation) {
        if (engine.pending(question.id) == null) return finish()
        shownId = question.id
        // The 15 seconds start once it has been read out, but touch works at once.
        val voice = Safety.get(this).voice
        if (voice == null) engine.shown(question.id)
        showPage {
            text("Confirm", 28f)
            text(question.action.description, 20f)
            val remaining = text("")
            button("Confirm") {
                engine.shown(question.id)
                answer(true)
            }
            button("Cancel") { answer(false) }
            if (voice == null) countDown(question, remaining)
            else voice.ask(question) {
                engine.shown(question.id)
                countDown(question, remaining)
            }
        }
    }

    private fun countDown(question: Confirmation, remaining: TextView) {
        if (engine.pending(question.id) == null) return
        timer = object : CountDownTimer(PolicyEngine.CONFIRM_MS, 500) {
            override fun onTick(left: Long) {
                remaining.text = "Cancels in ${(left + 999) / 1000} seconds"
            }

            override fun onFinish() {
                engine.expire(question.id)
                finish()
            }
        }.start()
    }

    private fun answer(yes: Boolean) {
        engine.answer(id, yes)
        finish()
    }

    /** Leaving the question unanswered means no. */
    override fun onStop() {
        super.onStop()
        if (shownId == id) answer(false)
    }

    override fun onDestroy() {
        super.onDestroy()
        timer?.cancel()
        if (isFinishing) engine.answer(id, false)
    }

    companion object {
        const val EXTRA_ID = "id"
        internal var current = WeakReference<ConfirmActivity>(null)

        /** The question the user can see, or saw last. */
        internal var shownId = ""
    }
}
