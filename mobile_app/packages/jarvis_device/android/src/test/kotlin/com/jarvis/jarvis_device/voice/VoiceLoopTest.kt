package com.jarvis.jarvis_device.voice

import com.jarvis.jarvis_device.policy.Bench
import com.jarvis.jarvis_device.policy.SendSms
import com.jarvis.jarvis_device.policy.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class VoiceLoopTest {
    private val bench = Bench()

    private var onWakeWord: (() -> Unit)? = null
    private var onHeard: ((Heard) -> Unit)? = null
    private var onSpoken: (() -> Unit)? = null
    private var said = ""

    /** The tool call that the matcher proposes next. */
    private var tool = "set_flashlight" to """{"on":true}"""
    private var onReply: (String) -> Unit = {}
    private var answersAtOnce = true
    private var commands = 0
    private var lastSession = ""

    private val ears = object : Ears {
        override fun waitForWakeWord(onHeard: () -> Unit) {
            assertNull("listening while speaking", onSpoken)
            onWakeWord = onHeard
        }

        override fun listen(onHeard: (Heard) -> Unit) {
            assertNull("listening while speaking", onSpoken)
            this@VoiceLoopTest.onHeard = onHeard
        }

        override fun close() {
            onWakeWord = null
            onHeard = null
        }
    }

    private val mouth = object : Mouth {
        override fun speak(text: String, onDone: () -> Unit) {
            assertFalse("speaking while listening", isListening)
            said = text
            onSpoken = onDone
        }

        override fun silence() {
            onSpoken = null
        }
    }

    private val brain = object : Brain {
        override fun handle(session: String, words: String, onReply: (String) -> Unit) {
            commands++
            lastSession = session
            this@VoiceLoopTest.onReply = onReply
            if (!answersAtOnce) return
            bench.engine.submit(session, tool.first, tool.second) {
                onReply(it.message ?: "Done.")
            }
        }
    }

    private val loop = VoiceLoop(bench.engine, ears, mouth, brain) { bench.mediaPlaying }

    private val isListening get() = onWakeWord != null || onHeard != null
    private fun wake() = onWakeWord!!.invoke()
    private fun hear(words: String) = onHeard!!.invoke(Heard.Words(words))
    private fun finishSpeaking() {
        val done = onSpoken!!
        onSpoken = null
        done()
    }

    @Before fun connect() {
        bench.onAsk = { question -> loop.ask(question) { bench.engine.shown(question.id) } }
        bench.onDismiss = loop::questionClosed
        bench.onStopped = { if (bench.store.stopped) loop.stop() }
        loop.start()
    }

    private fun askToOpenSite() {
        tool = "open_url" to """{"url":"https://example.com/a"}"""
        wake()
        hear("open that page")
    }

    @Test fun `a command needs the wake word every time`() {
        assertNull(onHeard)
        wake()
        hear("turn on the torch")
        assertEquals(listOf("torch true"), bench.phone.calls)
        assertEquals("Done.", said)
        assertFalse(isListening)

        finishSpeaking()
        assertNull(onHeard)
        assertTrue(onWakeWord != null)
    }

    @Test fun `silence goes back to waiting, and a problem is explained`() {
        wake()
        onHeard!!.invoke(Heard.Nothing)
        assertTrue(onWakeWord != null)
        wake()
        onHeard!!.invoke(Heard.Problem("No English."))
        assertEquals("No English.", said)
        finishSpeaking()
        assertTrue(onWakeWord != null)
        assertEquals(0, commands)
    }

    @Test fun `a spoken yes confirms, after the whole question was heard`() {
        askToOpenSite()
        assertEquals(
            "Open https://example.com/a in your browser. " +
                "Say yes, open, to go ahead. Or say no to cancel.",
            said,
        )
        assertFalse(isListening)
        bench.time += 60_000 // However long it takes to read out.
        finishSpeaking()
        hear("yes, open")
        assertEquals(listOf("browser https://example.com/a"), bench.phone.calls)
        assertEquals("Done.", said)
        finishSpeaking()
        assertTrue(onWakeWord != null)
    }

    @Test fun `unclear answers are asked for again, but not forever`() {
        askToOpenSite()
        finishSpeaking()
        repeat(4) { hear("what is the weather") }
        assertFalse(isListening)
        assertEquals(emptyList<String>(), bench.phone.calls)

        bench.engine.expire(bench.asked.single().id)
        assertEquals("I did not get a yes in time, so I did nothing.", said)
        finishSpeaking()
        assertTrue(onWakeWord != null)
    }

    @Test fun `touching the screen while it listens ends the question`() {
        askToOpenSite()
        finishSpeaking()
        val late = onHeard!!
        bench.engine.answer(bench.asked.single().id, false)
        assertEquals("Okay, cancelled.", said)
        late(Heard.Words("yes, open"))
        assertEquals(emptyList<String>(), bench.phone.calls)
        finishSpeaking()
        assertTrue(onWakeWord != null)
    }

    @Test fun `practising works by voice and then waits for the wake word`() {
        val replies = mutableListOf<Status>()
        bench.engine.practise { replies += it.status }
        finishSpeaking()
        hear("yes, send")
        assertEquals(listOf(Status.DONE), replies)
        assertTrue(onWakeWord != null)
        assertEquals(0, commands)
    }

    @Test fun `stop turns off the microphone at once, whatever is going on`() {
        wake()
        val late = onHeard!!
        bench.engine.stop()
        assertFalse(loop.isRunning || isListening)
        late(Heard.Words("turn on the torch"))
        assertEquals(0, commands)

        bench.engine.resume()
        loop.start()
        wake()
        hear("stop")
        assertTrue(bench.store.stopped)
        assertFalse(loop.isRunning || isListening)
        assertEquals(0, commands)
    }

    @Test fun `stop while a question is open runs nothing`() {
        askToOpenSite()
        finishSpeaking()
        hear("Jarvis stop")
        assertTrue(bench.store.stopped)
        assertFalse(loop.isRunning || isListening)
        assertNull(onSpoken)
        assertEquals(emptyList<String>(), bench.phone.calls)
    }

    @Test fun `music is noticed before listening pauses it`() {
        bench.mediaPlaying = true
        wake()
        bench.mediaPlaying = false
        hear("turn on the torch")
        assertEquals(emptyList<String>(), bench.phone.calls)
        assertTrue(said, "playing" in said)
    }

    @Test fun `a reply is spoken sentence by sentence as it arrives`() {
        wake()
        tool = "place_call" to """{"to":"Mom"}"""
        hear("call mom")
        val question = said
        loop.say(lastSession, "Not during a question.")
        assertEquals(question, said)
        finishSpeaking()
        hear("yes, call")

        // The brain in this test has already replied, so start again by hand.
        finishSpeaking()
        answersAtOnce = false
        wake()
        hear("tell me a story")
        loop.say(lastSession, "One.")
        loop.say(lastSession, "Two.")
        loop.say("another command", "Wrong.")
        assertEquals("One.", said)
        finishSpeaking()
        assertEquals("Two.", said)
        finishSpeaking()
        assertFalse(isListening)
        loop.say(lastSession, "Three.")
        onReply("")
        assertEquals("Three.", said)
        assertFalse(isListening)
        finishSpeaking()
        assertTrue(onWakeWord != null)
    }

    @Test fun `something missing is asked for once and joins the command`() {
        answersAtOnce = false
        wake()
        hear("send an sms")
        val answers = mutableListOf<String?>()
        loop.askMore("another command", "Who to?") { answers += it }
        assertEquals(listOf<String?>(null), answers)

        loop.askMore(lastSession, "Who to?") { answers += it }
        assertEquals("Who to?", said)
        assertFalse(isListening)
        finishSpeaking()
        hear("98111 11111")
        assertEquals("98111 11111", answers.last())
        assertFalse(isListening)
        // A number may only be used because the user said it.
        bench.submit(lastSession, "send_sms", """{"to":"9811111111","message":"hi"}""")
        assertEquals("Asha Rao", (bench.asked.single().action as SendSms).person?.name)
    }

    @Test fun `silence or stop is no answer to a question`() {
        answersAtOnce = false
        wake()
        hear("send an sms")
        val answers = mutableListOf<String?>()
        loop.askMore(lastSession, "Who to?") { answers += it }
        finishSpeaking()
        onHeard!!.invoke(Heard.Nothing)
        assertEquals(listOf<String?>(null), answers)

        loop.askMore(lastSession, "Who to?") { answers += it }
        finishSpeaking()
        hear("stop")
        assertEquals(listOf<String?>(null, null), answers)
        assertTrue(bench.store.stopped)
        assertFalse(loop.isRunning || isListening)
    }

    @Test fun `numbers in a question are read digit by digit`() {
        wake()
        tool = "place_call" to """{"to":"Mom"}"""
        hear("call mom")
        assertTrue(said, said.startsWith("Call Mom, Mobile, + 9 1 9 8 7 6 5 4 3 2 1 0."))
    }

    @Test fun `a command cannot do more once its reply was given`() {
        wake()
        hear("turn on the torch")
        val before = said
        onReply("Something else.")
        assertEquals(before, said)
        val more = bench.submit(lastSession, "set_flashlight", """{"on":false}""")
        assertEquals("no_session", more?.code)
        assertEquals(1, bench.phone.calls.size)
    }
}
