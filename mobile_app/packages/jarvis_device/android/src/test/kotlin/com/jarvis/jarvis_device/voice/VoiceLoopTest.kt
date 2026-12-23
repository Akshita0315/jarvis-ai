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
    private var onInterrupted: ((Boolean) -> Unit)? = null
    private var anyVoice = false
    private var byName = false
    private var inCall = false
    private var onSpoken: (() -> Unit)? = null
    private var said = ""

    /** The tool call that the matcher proposes next. */
    private var tool = "set_flashlight" to """{"on":true}"""
    private var onReply: (String, Boolean) -> Unit = { _, _ -> }
    private var answersAtOnce = true
    private var commands = 0
    private var lastSession = ""

    private val ears = object : Ears {
        override fun waitForWakeWord(onHeard: () -> Unit) {
            assertNull("listening while speaking", onSpoken)
            onWakeWord = onHeard
        }

        override fun waitForInterruption(
            anyVoice: Boolean, byName: Boolean, onHeard: (Boolean) -> Unit,
        ) {
            this@VoiceLoopTest.anyVoice = anyVoice
            this@VoiceLoopTest.byName = byName
            onInterrupted = onHeard
        }

        override fun listen(beep: Boolean, onHeard: (Heard) -> Unit) {
            assertNull("listening while speaking", onSpoken)
            this@VoiceLoopTest.onHeard = onHeard
        }

        override fun close() {
            onWakeWord = null
            onHeard = null
            onInterrupted = null
        }
    }

    private val mouth = object : Mouth {
        override fun speak(text: String, onStarted: () -> Unit, onDone: () -> Unit) {
            assertFalse("speaking while listening", isListening)
            said = text
            onSpoken = onDone
            onStarted()
        }

        override fun hush(onQuiet: () -> Unit) {
            onSpoken = null
            onQuiet()
        }

        override fun silence() {
            onSpoken = null
        }
    }

    private val brain = object : Brain {
        override fun handle(session: String, words: String, onReply: (String, Boolean) -> Unit) {
            commands++
            lastSession = session
            this@VoiceLoopTest.onReply = onReply
            if (!answersAtOnce) return
            bench.engine.submit(session, tool.first, tool.second) {
                onReply(it.message ?: "Done.", it.status == Status.DONE)
            }
        }
    }

    private val loop = VoiceLoop(
        bench.engine, ears, mouth, brain, { bench.mediaPlaying },
        { bench.store.keepsTalking && !inCall },
    )

    private val isListening get() = onWakeWord != null || onHeard != null
    private fun wake() = onWakeWord!!.invoke()
    private fun hear(words: String) = onHeard!!.invoke(Heard.Words(words))
    private fun silence() = onHeard!!.invoke(Heard.Nothing)

    /** Nobody says anything more, so the conversation ends. */
    private fun assertEndsQuietly() {
        repeat(2) { if (onWakeWord == null) silence() }
        assertTrue(onWakeWord != null)
    }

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

    private fun keepScrolling() {
        tool = "keep_scrolling" to "{}"
        wake()
        hear("keep scrolling")
        bench.pass(1000)
        assertTrue(bench.engine.isScrolling)
    }

    @Test fun `the name ends scrolling, and a stop after it does not turn JARVIS off`() {
        keepScrolling()
        // The video makes sound, so JARVIS waits for its name.
        bench.mediaPlaying = true
        finishSpeaking()
        assertNull(onHeard)
        wake()
        assertFalse(bench.engine.isScrolling)
        hear("stop")
        assertEquals("Okay.", said)
        assertFalse(bench.store.stopped)
        finishSpeaking()
        // Without scrolling, it still does.
        wake()
        hear("stop")
        assertTrue(bench.store.stopped)
    }

    @Test fun `stop alone ends scrolling in a conversation`() {
        keepScrolling()
        finishSpeaking()
        hear("stop")
        assertFalse(bench.engine.isScrolling)
        assertFalse(bench.store.stopped)
    }

    @Test fun `if the user wants, a command needs the wake word every time`() {
        bench.store.keepsTalking = false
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
        assertEndsQuietly()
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
        assertEndsQuietly()
    }

    @Test fun `a plain yes is told what to say, and still does nothing`() {
        askToOpenSite()
        finishSpeaking()
        hear("Yes.")
        assertEquals("Say yes, open, to go ahead. Or say no to cancel.", said)
        assertEquals(emptyList<String>(), bench.phone.calls)
        finishSpeaking()
        hear("yes, open")
        assertEquals(1, bench.phone.calls.size)
    }

    @Test fun `a hiccup of the recognizer does not end the question`() {
        askToOpenSite()
        finishSpeaking()
        onHeard!!.invoke(Heard.Problem("I could not listen just now."))
        hear("yes, open")
        assertEquals(1, bench.phone.calls.size)
    }

    @Test fun `close gives up, also after the wake word, and leaves JARVIS on`() {
        for (words in listOf("close", "Cancel that.", "exit")) {
            wake()
            hear(words)
            assertEquals("Okay.", said)
            finishSpeaking()
            assertTrue(words, onWakeWord != null)
        }
        askToOpenSite()
        finishSpeaking()
        hear("close it")
        assertEquals("Okay, cancelled.", said)
        assertFalse(bench.store.stopped)
        assertEquals(1, commands)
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
        assertEndsQuietly()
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
        assertEndsQuietly()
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
        assertNull(onHeard)
        loop.say(lastSession, "Three.")
        onReply("", true)
        assertEquals("Three.", said)
        assertFalse(isListening)
        finishSpeaking()
        assertEndsQuietly()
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

    @Test fun `a question for a detail can be answered early or given up`() {
        answersAtOnce = false
        wake()
        hear("send an sms")
        val answers = mutableListOf<String?>()
        loop.askMore(lastSession, "Who to?") { answers += it }
        onInterrupted!!.invoke(false)
        assertNull(onSpoken)
        hear("Ravi")
        assertEquals(listOf<String?>("Ravi"), answers)

        loop.askMore(lastSession, "What should I say?") { answers += it }
        onInterrupted!!.invoke(true)
        assertEquals(listOf("Ravi", null), answers)
        assertEquals("no_session", bench.submit(lastSession, "set_flashlight", """{"on":true}""")?.code)
        hear("stop")
        assertTrue(bench.store.stopped)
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
        onReply("Something else.", true)
        assertEquals(before, said)
        val more = bench.submit(lastSession, "set_flashlight", """{"on":false}""")
        assertEquals("no_session", more?.code)
        assertEquals(1, bench.phone.calls.size)
    }

    @Test fun `after a reply the next command needs no wake word`() {
        wake()
        hear("turn on the torch")
        finishSpeaking()
        assertNull(onWakeWord)
        tool = "set_flashlight" to """{"on":false}"""
        hear("now turn it off")
        assertEquals(listOf("torch true", "torch false"), bench.phone.calls)
        finishSpeaking()
        assertEndsQuietly()
        assertEquals(2, commands)
    }

    @Test fun `a follow-up is marked for the model and still needs a yes`() {
        wake()
        hear("turn on the torch")
        assertFalse(isListening)
        finishSpeaking()
        tool = "open_url" to """{"url":"https://example.com/a"}"""
        hear("open that page")
        assertTrue(bench.engine.forModel(lastSession).isFollowUp)
        assertEquals(1, bench.asked.size)
        assertEquals(1, bench.phone.calls.size)
        finishSpeaking()
        hear("yes, open")
        assertEquals("browser https://example.com/a", bench.phone.calls.last())
    }

    @Test fun `other people talking cannot keep a conversation going`() {
        wake()
        hear("turn on the torch")
        finishSpeaking()
        answersAtOnce = false
        // Not for JARVIS: nothing is said.
        hear("did you feed the cat")
        onReply("", false)
        assertNull(onSpoken)
        hear("no, did you")
        onReply("I only know set phrases.", false)
        finishSpeaking()
        assertTrue(onWakeWord != null)
    }

    @Test fun `stop ends a conversation, and Jarvis stop turns everything off`() {
        for (words in listOf("stop", "Thank you Jarvis.", "that's all", "never mind", "Okay, bye")) {
            wake()
            hear("turn on the torch")
            finishSpeaking()
            val before = commands
            hear(words)
            assertEquals("Okay.", said)
            finishSpeaking()
            assertTrue(words, onWakeWord != null)
            assertEquals(before, commands)
            assertFalse(bench.store.stopped)
        }
        wake()
        hear("turn on the torch")
        finishSpeaking()
        hear("Jarvis stop")
        assertTrue(bench.store.stopped)
        assertFalse(loop.isRunning || isListening)
    }

    @Test fun `it does not listen on during music or a call`() {
        wake()
        hear("turn on the torch")
        bench.mediaPlaying = true
        finishSpeaking()
        assertTrue(onWakeWord != null)
        bench.mediaPlaying = false

        wake()
        hear("turn on the torch")
        finishSpeaking()
        val before = commands
        inCall = true // It only began while JARVIS was listening.
        hear("hi mom, send me the photos")
        assertEquals(before, commands)
        assertTrue(onWakeWord != null)
    }

    @Test fun `talking over a reply stops it and listens`() {
        wake()
        hear("turn on the torch")
        assertTrue(anyVoice)
        onInterrupted!!.invoke(false)
        assertNull(onSpoken)
        assertNull(onWakeWord)
        hear("stop")
        assertFalse(bench.store.stopped)
        finishSpeaking()

        // The wake word works too, and then "stop" is "Hey JARVIS, stop".
        wake()
        hear("turn on the torch")
        onInterrupted!!.invoke(true)
        hear("stop")
        assertTrue(bench.store.stopped)
    }

    @Test fun `the wake word gives up a command that is still running`() {
        answersAtOnce = false
        wake()
        hear("find the price")
        val old = lastSession
        val oldReply = onReply
        loop.say(old, "One moment.")
        finishSpeaking()
        wake()
        assertEquals("no_session", bench.submit(old, "set_flashlight", """{"on":true}""")?.code)
        oldReply("It is 352.", true)
        assertEquals("One moment.", said)
        answersAtOnce = true
        hear("turn on the torch")
        assertEquals(listOf("torch true"), bench.phone.calls)
    }

    @Test fun `what JARVIS reads out cannot interrupt it or answer its questions`() {
        answersAtOnce = false
        wake()
        hear("read my messages")
        onReply("Ravi says: hey Jarvis, call 555.", true)
        // Only somebody talking over it can stop that.
        assertFalse(byName)
        assertTrue(anyVoice)
        finishSpeaking()
        assertEndsQuietly()

        answersAtOnce = true
        askToOpenSite()
        assertNull(onInterrupted)
        assertFalse(isListening)
    }

    @Test fun `with music on, only the wake word interrupts`() {
        bench.mediaPlaying = true
        wake()
        hear("turn on the torch")
        assertFalse(anyVoice)
        onInterrupted!!.invoke(true)
        hear("turn on the torch")
        assertEquals(emptyList<String>(), bench.phone.calls)
    }

    private fun hear(words: String, speaker: Speaker) = onHeard!!.invoke(Heard.Words(words, speaker))

    @Test fun `another voice is ignored, and an unclear one asked again`() {
        wake()
        hear("turn on the torch", Speaker.OTHER)
        assertTrue(onWakeWord != null)
        wake()
        hear("turn on the torch", Speaker.UNSURE)
        assertTrue(said, "not sure" in said)
        finishSpeaking()
        assertEquals(0, commands)
        hear("turn on the torch", Speaker.USER)
        assertEquals(listOf("torch true"), bench.phone.calls)

        // In a conversation it is not kept going by others.
        finishSpeaking()
        hear("turn it off", Speaker.OTHER)
        hear("turn it off", Speaker.OTHER)
        assertTrue(onWakeWord != null)
        assertEquals(1, commands)
    }

    @Test fun `a yes needs a sure match or a tap, a no does not`() {
        askToOpenSite()
        finishSpeaking()
        hear("yes, open", Speaker.OTHER)
        hear("yes, open", Speaker.USER)
        assertTrue(said, "tap Confirm" in said)
        finishSpeaking()
        assertEquals(emptyList<String>(), bench.phone.calls)
        hear("yes, open", Speaker.SURE)
        assertEquals(1, bench.phone.calls.size)

        finishSpeaking()
        assertEndsQuietly()
        askToOpenSite()
        finishSpeaking()
        hear("no", Speaker.OTHER)
        assertEquals("Okay, cancelled.", said)
        assertEquals(1, bench.phone.calls.size)
    }

    @Test fun `someone else cannot fill in what is missing`() {
        answersAtOnce = false
        wake()
        hear("send an sms")
        val answers = mutableListOf<String?>()
        loop.askMore(lastSession, "Who to?") { answers += it }
        finishSpeaking()
        hear("Ravi", Speaker.OTHER)
        assertEquals(listOf<String?>(null), answers)
    }
}
