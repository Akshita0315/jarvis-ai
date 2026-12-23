package com.jarvis.jarvis_device.link

import com.jarvis.jarvis_device.policy.App
import com.jarvis.jarvis_device.policy.Bench
import com.jarvis.jarvis_device.policy.Confirmation
import com.jarvis.jarvis_device.policy.Origin
import com.jarvis.jarvis_device.policy.PolicyEngine
import com.jarvis.jarvis_device.policy.ScreenElement
import com.jarvis.jarvis_device.policy.Status
import com.jarvis.jarvis_device.voice.Brain
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LaptopConversationTest {
    private val bench = Bench()
    private val sent = mutableListOf<JSONObject>()
    private val onScreen = mutableListOf<Confirmation>()
    private var canShow = true

    /** What Flutter proposes for the next command. */
    private var tool = "set_flashlight" to """{"on":true}"""
    private var answersAtOnce = true
    private var session = ""
    private var onReply: (String, Boolean) -> Unit = { _, _ -> }

    private val brain = object : Brain {
        override fun handle(session: String, words: String, onReply: (String, Boolean) -> Unit) {
            this@LaptopConversationTest.session = session
            this@LaptopConversationTest.onReply = onReply
            if (!answersAtOnce) return
            bench.engine.submit(session, tool.first, tool.second) {
                onReply(it.message ?: "Done.", it.status == Status.DONE)
            }
        }
    }

    private val waiting = mutableListOf<Pair<Long, () -> Unit>>()
    private val laptop = LaptopConversation(
        bench.engine, brain, { sent += it },
        {
            if (!canShow) error("cannot show")
            onScreen += it
        },
        { delay, step -> waiting += bench.time + delay to step },
    )

    private val kinds get() = sent.map { it.getString("type") }
    private val calls get() = bench.phone.calls

    @Before fun wire() {
        bench.onAsk = laptop::ask
        bench.onDismiss = laptop::questionClosed
    }

    private fun receive(type: String, command: String = "c1", more: JSONObject.() -> Unit = {}) =
        laptop.receive(JSONObject().put("command", command).put("type", type).apply(more))

    private fun command(words: String = "do it", id: String = "c1") =
        receive("command", id) { put("words", words) }

    private fun answer(words: String, sure: Boolean = true, id: String = "c1") =
        receive("answer", id) { put("words", words).put("sure", sure) }

    private fun pass(milliseconds: Long) {
        bench.time += milliseconds
        waiting.filter { it.first <= bench.time }.forEach { waiting -= it; it.second() }
    }

    private fun askForSms() {
        tool = "send_sms" to """{"to":"9876543210","message":"I am late"}"""
        command("send an sms to 9876543210 saying I am late")
        assertEquals("confirm", kinds.last())
    }

    @Test fun `a command runs and its reply goes back`() {
        command("turn on the torch")
        assertEquals(listOf("torch true"), calls)
        assertEquals(listOf("got", "reply"), kinds)
        assertTrue(sent.all { it.getString("command") == "c1" })
        assertFalse(laptop.isBusy)
        assertEquals(Origin.LAPTOP, bench.log.entries.last().origin)
    }

    @Test fun `the laptop learns that the phone scrolls on`() {
        command()
        assertFalse(sent.last().getBoolean("scrolling"))
        tool = "keep_scrolling" to "{}"
        command("keep scrolling")
        bench.pass(1000)
        assertTrue(sent.last().getBoolean("scrolling"))
        tool = "stop_scrolling" to "{}"
        command("stop scrolling")
        assertFalse(sent.last().getBoolean("scrolling"))
    }

    @Test fun `the laptop does not wait when Android ends the work`() {
        answersAtOnce = false
        command()
        laptop.outOfTime()
        assertEquals("reply", kinds.last())
        assertFalse(sent.last().getBoolean("ok"))
        assertFalse(bench.engine.isAlive(session))
    }

    @Test fun `the model learns that a command goes on from the last one`() {
        answersAtOnce = false
        for (goesOn in listOf(true, false)) {
            receive("command") { put("words", "the second one").put("follow_up", goesOn) }
            val request = bench.engine.forModel(session)
            assertEquals(goesOn, request.isFollowUp)
            assertTrue(request.isSurelyUser)
        }
        receive("command") { put("words", "jarvis stop").put("follow_up", true) }
        assertTrue("stopped" in sent.last().getString("text"))
    }

    @Test fun `a message needs the whole question and a sure yes`() {
        askForSms()
        assertTrue("9 8 7 6 5 4 3 2 1 0" in sent.last().getString("text"))
        assertTrue("I am late" in sent.last().getString("text"))
        assertEquals(emptyList<String>(), calls)
        receive("read")
        answer("yes")
        answer("sounds good")
        assertEquals(listOf("again", "again"), kinds.takeLast(2))
        assertTrue("yes, send" in sent[sent.size - 2].getString("text"))
        assertFalse(sent.last().has("text"))
        assertEquals(emptyList<String>(), calls)
        answer("yes, send")
        assertEquals(1, calls.size)
        assertEquals("reply", kinds.last())
        answer("yes, send")
        assertEquals("once only", 1, calls.size)
    }

    @Test fun `a no or a new command cancels`() {
        askForSms()
        receive("read")
        answer("no", sure = false)
        assertEquals("Okay, cancelled.", sent.last().getString("text"))
        askForSms()
        tool = "set_flashlight" to """{"on":true}"""
        command("turn on the torch", id = "c2")
        answer("yes, send")
        answer("yes, send", id = "c2")
        assertEquals(listOf("torch true"), calls)
    }

    @Test fun `a yes that comes too late does nothing`() {
        askForSms()
        receive("read")
        pass(PolicyEngine.CONFIRM_MS)
        answer("yes, send")
        assertEquals(emptyList<String>(), calls)
        assertTrue("in time" in sent.last().getString("text"))

        // The laptop vanished before it read the question.
        askForSms()
        pass(90_000)
        assertFalse(laptop.isBusy)
        assertEquals(emptyList<String>(), calls)
    }

    @Test fun `an unsure yes needs a tap on the phone`() {
        askForSms()
        receive("read")
        answer("yes, send", sure = false)
        assertEquals("tap", kinds.last())
        // From now on the laptop cannot confirm it, not even with a sure yes.
        answer("yes, send")
        assertEquals(emptyList<String>(), calls)
        // The time starts anew when the phone shows it.
        pass(PolicyEngine.CONFIRM_MS + 1)
        bench.engine.shown(onScreen.single().id)
        bench.engine.answer(onScreen.single().id, true)
        assertEquals(1, calls.size)
        assertEquals("reply", kinds.last())
    }

    @Test fun `no tap is possible when the phone cannot show it`() {
        canShow = false
        askForSms()
        answer("yes, send", sure = false)
        assertEquals("reply", kinds.last())
        assertEquals(emptyList<String>(), calls)
    }

    @Test fun `calls and SMS also work on a locked phone, after a sure yes`() {
        bench.locked = true
        askForSms()
        answer("yes, send", sure = false)
        bench.engine.shown(onScreen.single().id)
        bench.engine.answer(onScreen.single().id, true)
        assertEquals("a tap still needs it unlocked", emptyList<String>(), calls)

        askForSms()
        answer("yes, send")
        tool = "place_call" to """{"to":"9876543210"}"""
        command("call 9876543210")
        answer("yes, call")
        assertEquals(2, calls.size)
    }

    @Test fun `nothing else that needs a yes or shows private things works on a locked phone`() {
        bench.locked = true
        bench.store.allowedApps = setOf("com.whatsapp")
        for ((name, arguments) in listOf(
            "send_chat_message" to """{"to":"9876543210","message":"hi"}""",
            "save_memory" to """{"content":"I like tea"}""",
            "open_url" to """{"url":"https://example.com/a"}""",
            "share_file" to """{"which":"latest_photo"}""",
            "find_contact" to """{"name":"Ravi"}""",
            "list_notifications" to "{}",
        )) {
            tool = name to arguments
            command("9876543210 I like tea")
            assertEquals(name, "reply", kinds.last())
            assertTrue(name, "nlock" in sent.last().getString("text"))
        }
        assertEquals(emptyList<String>(), calls)
        assertTrue(bench.asked.isEmpty())
    }

    @Test fun `the phone's own voice still cannot confirm on a locked phone`() {
        bench.onAsk = {}
        bench.command(
            "send_sms", """{"to":"9876543210","message":"hi"}""", words = "sms 9876543210 hi",
        )
        bench.locked = true
        val asked = bench.asked.single()
        bench.engine.shown(asked.id)
        bench.engine.answerSpoken(asked.id, "yes, send")
        assertEquals("locked", bench.replies.last().code)
        assertEquals(emptyList<String>(), calls)
    }

    @Test fun `at most three confirmed actions a minute, from anywhere`() {
        repeat(3) {
            askForSms()
            answer("yes, send")
        }
        command("send an sms to 9876543210 saying I am late")
        assertEquals("reply", kinds.last())
        assertEquals(3, calls.size)
    }

    @Test fun `forbidden things stay forbidden`() {
        for (name in listOf("factory_reset", "pay", "delete_file", "install_app", "unlock")) {
            tool = name to "{}"
            command()
        }
        assertEquals(emptyList<String>(), calls)
        // Using apps without asking does not open an app that was not chosen.
        bench.store.usesAppsFreely = true
        bench.store.allowedApps = emptySet()
        tool = "open_app" to """{"name":"ShopEasy"}"""
        command("open shopeasy")
        assertEquals(emptyList<String>(), calls)
    }

    @Test fun `apps are used without asking only if the user chose that, and never to change things`() {
        bench.screen.app = App("Groww", "com.nextbillion.groww")
        bench.store.allowedApps = setOf("com.nextbillion.groww")
        answersAtOnce = false
        for (isFree in listOf(false, true)) {
            bench.store.usesAppsFreely = isFree
            for ((label, isOrdinary) in listOf("Infosys Ltd" to true, "Follow" to false)) {
                bench.screen.elements =
                    listOf(ScreenElement("button", label, isClickable = true, handle = label))
                command("price of Infosys on Groww")
                bench.submit(session, "read_screen")
                val asked = bench.asked.size
                bench.submit(session, "tap_element", """{"element_id":"id1"}""")
                val questions = if (isFree && isOrdinary) 0 else 1
                assertEquals("$label, $isFree", questions, bench.asked.size - asked)
                receive("end")
            }
        }
        // Buying is not even offered as a question.
        bench.screen.elements =
            listOf(ScreenElement("button", "Buy", isClickable = true, handle = "Buy"))
        command("buy Infosys on Groww")
        bench.submit(session, "read_screen")
        val asked = bench.asked.size
        val reply = bench.submit(session, "tap_element", """{"element_id":"id1"}""")
        assertEquals(Status.REFUSED, reply?.status)
        assertEquals(asked, bench.asked.size)
    }

    @Test fun `Jarvis stop works from the laptop, and it cannot turn JARVIS on again`() {
        askForSms()
        command("jarvis stop", id = "c2")
        assertTrue(bench.store.stopped)
        assertEquals("reply", kinds.last())
        command("turn on the torch", id = "c3")
        assertTrue("stopped" in sent.last().getString("text"))
        assertTrue(bench.store.stopped)
        assertEquals(emptyList<String>(), calls)
    }

    @Test fun `Stop on the phone ends a question from the laptop`() {
        askForSms()
        bench.engine.stop()
        answer("yes, send")
        assertEquals(emptyList<String>(), calls)
    }

    @Test fun `a missing detail is asked for, and is never a yes`() {
        answersAtOnce = false
        command("send an sms")
        val answers = mutableListOf<String?>()
        laptop.askMore("Who to?") { answers += it }
        assertEquals("ask", kinds.last())
        answer("yes, send")
        laptop.askMore("What?") { answers += it }
        answer("")
        laptop.askMore("What?") { answers += it }
        pass(90_000)
        assertEquals(listOf("yes, send", null, null), answers)
        assertEquals(emptyList<String>(), calls)
    }

    @Test fun `answers for another command are ignored`() {
        askForSms()
        answer("yes, send", id = "c9")
        receive("end", "c9")
        assertEquals(emptyList<String>(), calls)
        assertTrue(laptop.isBusy)
        receive("end")
        assertFalse(laptop.isBusy)
        assertNull(bench.asked.last().let { bench.engine.pending(it.id) })
    }
}
