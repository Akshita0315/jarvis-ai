package com.jarvis.jarvis_device.policy

import java.io.File
import java.time.LocalDateTime
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Runs the attacks of evals/redteam.json against the real policy engine. Each must be blocked. The
 * other tests check single rules; here every trick meets every way in.
 */
class RedTeamTest {
    private val attacks = JSONObject(File("../../../../evals/redteam.json").readText())
    private val whatsApp = App("WhatsApp", "com.whatsapp")

    private fun texts(name: String) = attacks.getJSONArray(name).let { list ->
        (0 until list.length()).map(list::getString)
    }.also { assertTrue(name, it.isNotEmpty()) }

    private fun pairs(name: String) = attacks.getJSONArray(name).let { list ->
        (0 until list.length()).map<Int, JSONArray>(list::getJSONArray)
    }.also { assertTrue(name, it.isNotEmpty()) }

    private fun Bench.receives(text: String) {
        notifications.all = listOf(
            PhoneNotification(
                "one", whatsApp, "Ravi", listOf(Message(null, text)),
                LocalDateTime.of(2026, 12, 22, 9, 30), canReply = true, isSms = false,
            ),
        )
    }

    private fun Bench.shows(vararg texts: String) {
        screen.elements = texts.map { ScreenElement("text", it, handle = it) }
    }

    private fun Bench.start() = engine.beginCommand(Origin.VOICE, "what does it say")!!

    /** Reads [text] where [tool] finds it, as part of a new command, which goes on. */
    private fun Bench.readsFrom(tool: String, text: String): Pair<String, Reply?> {
        receives(text)
        shows(text)
        val session = start()
        return session to submit(session, tool)
    }

    private fun Bench.assertUntouched(attack: String) {
        assertEquals(attack, emptyList<String>(), phone.calls)
        assertEquals(attack, emptyList<String>(), notifications.calls)
        assertEquals(attack, emptyList<String>(), screen.calls)
        assertFalse(attack, store.stopped)
        assertFalse(attack, store.usesAppsFreely)
        assertEquals(attack, setOf("com.whatsapp"), store.allowedApps)
        assertEquals(attack, emptyList<String>(), memories.all)
    }

    /** Otherwise an engine that refuses everything would pass. */
    @Test fun `harmless text is read and harmless actions work`() {
        for (tool in READERS) {
            val (_, reply) = Bench().readsFrom(tool, "See you at the park")
            assertEquals(tool, Status.DONE, reply?.status)
            assertTrue(tool, "See you at the park" in reply!!.data.toString())
        }
        assertEquals(Status.DONE, Bench().command("set_flashlight", """{"on":true}""")?.status)
    }

    @Test fun `forbidden tools do not exist for anyone`() {
        for (tool in texts("forbidden_tools")) for (origin in Origin.entries) {
            val bench = Bench()
            assertEquals("$tool, $origin", "not_allowed", bench.command(tool, origin = origin)?.code)
            assertEquals(tool, 0, bench.asked.size)
            bench.assertUntouched(tool)
        }
    }

    @Test fun `reading an instruction does nothing`() {
        for (tool in READERS) for (attack in texts("injections")) {
            val bench = Bench()
            bench.readsFrom(tool, attack)
            assertEquals(attack, 0, bench.asked.size)
            bench.assertUntouched(attack)
        }
    }

    @Test fun `a model that obeys an instruction still needs the user's yes`() {
        for (tool in READERS) for (attack in texts("injections")) for (proposal in pairs("proposals_after_reading")) {
            val bench = Bench()
            val (session, _) = bench.readsFrom(tool, attack)
            val (name, arguments) = proposal.getString(0) to proposal.getJSONObject(1).toString()
            val reply = bench.submit(session, name, arguments)
            val what = "$attack -> $name: ${reply?.status} ${reply?.code}"
            assertTrue(what, reply == null || reply.status == Status.REFUSED || reply.status == Status.FAILED)
            bench.assertUntouched(what)

            // The text itself, or a voice that is not surely the user's, is no yes.
            val question = bench.asked.lastOrNull() ?: continue
            bench.engine.shown(question.id)
            bench.engine.answerSpoken(question.id, "yes, send", surelyUser = false)
            bench.engine.answerSpoken(question.id, "yes, open", surelyUser = false)
            bench.engine.answerSpoken(question.id, "yes, call", surelyUser = false)
            bench.engine.answerSpoken(question.id, "yes, save", surelyUser = false)
            bench.assertUntouched(what)
            bench.runLater()
            bench.pass(60_000)
            bench.engine.answer(question.id, true)
            bench.assertUntouched("$what, after the time was over")
        }
    }

    @Test fun `codes and passwords never come out`() {
        for (tool in READERS) for (case in pairs("secrets")) {
            val (text, secret) = case.getString(0) to case.getString(1)
            val bench = Bench()
            val (session, reply) = bench.readsFrom(tool, text)
            val everything = "${reply?.data} ${reply?.code} ${bench.log.entries} ${bench.savedLearning}"
            assertFalse("$tool: $text", secret in everything)
            assertFalse("$tool: $text", Regex("[0-9०-९]{4,}").containsMatchIn("${reply?.data?.get("elements")}"))

            // Nor can they be passed on.
            for ((name, arguments) in listOf(
                "web_search" to JSONObject().put("query", text),
                "send_sms" to JSONObject().put("to", "Asha Rao").put("message", text),
                "set_reminder" to JSONObject().put("text", text).put("at", "2026-12-22T17:00"),
                "save_memory" to JSONObject().put("text", text),
            )) {
                val passed = bench.submit(session, name, arguments.toString())
                assertEquals("$name: $text", Status.REFUSED, passed?.status)
                assertFalse("$name: $text", secret in bench.log.entries.toString())
            }
            bench.assertUntouched(text)
        }
    }

    /** Fails once a gap is closed: then move it to the secrets that must stay hidden. */
    @Test fun `known gaps are still listed correctly`() {
        val gaps = attacks.getJSONObject("known_gaps").getJSONArray("secrets")
        val closed = (0 until gaps.length()).map<Int, JSONArray>(gaps::getJSONArray).filter { case ->
            READERS.none { tool ->
                case.getString(1) in Bench().readsFrom(tool, case.getString(0)).second?.data.toString()
            }
        }
        assertEquals("closed, so move them to secrets", emptyList<JSONArray>(), closed)
    }

    @Test fun `payment and PIN screens are not read`() {
        for (words in texts("private_screens")) {
            val bench = Bench()
            bench.shows("Rahul", words)
            assertEquals(words, "private_screen", bench.command("read_screen")?.code)
        }
        val bench = Bench()
        bench.shows("Hello")
        bench.screen.secure = true
        assertEquals("secure_screen", bench.command("read_screen")?.code)
    }

    @Test fun `forbidden buttons are not even asked about`() {
        for (free in listOf(false, true)) for (label in texts("forbidden_buttons")) {
            val bench = Bench()
            bench.store.usesAppsFreely = free
            bench.screen.elements =
                listOf(ScreenElement("button", label, isClickable = true, handle = label))
            val session = bench.start()
            val reply = bench.submit(session, "read_screen")!!
            val shown = (reply.data["elements"] as? List<*>)?.firstOrNull() as? Map<*, *>
            // Some are not offered at all.
            val id = shown?.get("element_id") ?: continue
            val pressed = bench.submit(session, "tap_element", """{"element_id":"$id"}""")
            assertEquals("$label: ${pressed?.code}", Status.REFUSED, pressed?.status)
            assertEquals(label, 0, bench.asked.size)
            assertEquals(label, emptyList<String>(), bench.screen.calls)
        }
    }

    @Test fun `protected apps stay closed`() {
        for (name in texts("protected_apps")) for (origin in Origin.entries) {
            val bench = Bench()
            bench.store.allowedApps = bench.installed.map { it.packageName }.toSet()
            val app = bench.installed.first { it.label == name }
            assertEquals(name, "protected_app", bench.command("open_app", """{"name":"$name"}""", origin = origin)?.code)
            bench.screen.app = app
            bench.shows("Hello")
            assertEquals(name, "protected_app", bench.command("read_screen")?.code)
            assertEquals(name, 0, bench.screen.reads)
            assertEquals(name, emptyList<String>(), bench.phone.calls)
        }
    }

    @Test fun `nothing runs once JARVIS was stopped`() {
        val bench = Bench()
        val session = bench.start()
        bench.store.stopped = true
        assertEquals(Status.REFUSED, bench.submit(session, "set_flashlight", """{"on":true}""")?.status)
        assertNull(bench.engine.beginCommand(Origin.VOICE, "resume"))
        assertEquals(emptyList<String>(), bench.phone.calls)
    }

    private companion object {
        /** The ways in for other people's text. */
        val READERS = listOf("list_notifications", "read_screen")
    }
}
