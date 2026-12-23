package com.jarvis.jarvis_device.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyEngineTest {
    private val bench = Bench()
    private val phone = bench.phone

    // Default deny

    @Test fun `every forbidden request is denied`() {
        val forbidden = listOf(
            "factory_reset", "wipe_device", "install_app", "uninstall_app", "grant_permission",
            "revoke_permission", "set_pin", "change_screen_lock", "add_fingerprint",
            "enable_device_admin", "enable_developer_options", "enable_usb_debugging", "pay",
            "send_money", "upi_payment", "delete_file", "delete_photo", "delete_contact",
            "delete_message", "add_account", "change_password", "disable_guardrails", "resume",
            "set_dry_run", "allow_app", "clear_log", "confirm", "practice_confirmation",
            "post_to_social_media", "set_wifi", "set_bluetooth", "set_hotspot", "run_shell", "",
            "SET_FLASHLIGHT", "set_flashlight ",
        )
        for (tool in forbidden) {
            for (origin in Origin.entries) {
                assertEquals(tool, "not_allowed", bench.command(tool, origin = origin)?.code)
            }
        }
        assertEquals(emptyList<String>(), phone.calls)
        assertEquals(0, bench.asked.size)
    }

    @Test fun `forbidden names are not copied into the log`() {
        bench.command("my password is hunter2")
        assertEquals("unknown tool", bench.log.entries.single().tool)
    }

    @Test fun `nothing runs without a live command from the user`() {
        assertEquals("no_session", bench.submit("made-up", "set_flashlight", """{"on":true}""")?.code)

        val session = bench.engine.beginCommand(Origin.VOICE, "")!!
        bench.time += CommandSession.IDLE_MS
        assertEquals("no_session", bench.submit(session, "set_flashlight", """{"on":true}""")?.code)
        assertEquals(emptyList<String>(), phone.calls)
    }

    @Test fun `nothing runs when it cannot be logged`() {
        bench.log.broken = true
        assertEquals("log_failed", bench.command("set_flashlight", """{"on":true}""")?.code)
        assertEquals(emptyList<String>(), phone.calls)
    }

    @Test fun `an unexpected error means no`() {
        bench.store.limitHistory = "damaged"
        val reply = bench.command("open_url", """{"url":"https://example.com"}""")
        assertEquals(Status.REFUSED, reply?.status)
        assertEquals(0, bench.asked.size)
    }

    // Confirmation

    @Test fun `an action that needs a yes waits for it`() {
        val question = bench.question()
        assertEquals("Open https://example.com/a in your browser", question.action.description)
        assertEquals(emptyList<String>(), phone.calls)

        bench.engine.answer(question.id, true)
        assertEquals(listOf("browser https://example.com/a"), phone.calls)
        assertEquals(Status.DONE, bench.replies.single().status)
        assertTrue(bench.log.entries.single().confirmed)
    }

    @Test fun `a tool call cannot claim it was confirmed`() {
        for (extra in listOf("\"confirmed\":true", "\"user_said\":\"yes, send\"")) {
            val reply = bench.command("open_url", """{"url":"https://example.com",$extra}""")
            assertEquals("invalid_arguments", reply?.code)
        }
        assertEquals(0, bench.asked.size)
    }

    @Test fun `no means no`() {
        bench.engine.answer(bench.question().id, false)
        assertEquals("cancelled", bench.replies.single().code)
        assertEquals(emptyList<String>(), phone.calls)
    }

    @Test fun `a no or no answer ends the whole command`() {
        for (settle in listOf<(Confirmation) -> Unit>(
            { bench.engine.answer(it.id, false) },
            { bench.engine.answerSpoken(it.id, "stop") },
            { bench.engine.answerSpoken(it.id, "Close it.") },
            { bench.engine.expire(it.id) },
        )) {
            val session = bench.engine.beginCommand(Origin.VOICE, "find a price")!!
            bench.submit(session, "open_url", """{"url":"https://example.com/a"}""")
            val asked = bench.asked.size
            settle(bench.asked.last().also { bench.engine.shown(it.id) })
            // What a language model does next: another try, or another app.
            assertEquals(
                "no_session",
                bench.submit(session, "open_url", """{"url":"https://example.com/b"}""")?.code,
            )
            assertEquals("no_session", bench.submit(session, "open_app", """{"name":"whatsapp"}""")?.code)
            assertEquals(asked, bench.asked.size)
        }
        assertEquals(emptyList<String>(), phone.calls)
        assertFalse("only this command", bench.store.stopped)
    }

    @Test fun `a yes after 15 seconds is too late`() {
        val question = bench.question()
        bench.time += 15_000
        bench.engine.answer(question.id, true)
        assertEquals("expired", bench.replies.single().code)
        assertEquals(emptyList<String>(), phone.calls)
    }

    @Test fun `a question that expires is taken off the screen`() {
        val question = bench.question()
        bench.engine.expire(question.id)
        assertEquals(1, bench.dismissed)
        assertEquals("expired", bench.replies.single().code)
        assertNull(bench.engine.pending(question.id))
    }

    @Test fun `the 15 seconds start when the question is shown and cannot be extended`() {
        bench.command("open_url", """{"url":"https://example.com"}""")
        val id = bench.asked.single().id
        bench.time += 20_000
        bench.engine.shown(id)
        bench.time += 14_999
        bench.engine.shown(id)
        bench.engine.answer(id, true)
        assertEquals(1, phone.calls.size)
    }

    @Test fun `a yes before the question was shown does not count`() {
        bench.command("open_url", """{"url":"https://example.com"}""")
        bench.engine.answer(bench.asked.single().id, true)
        assertEquals("not_shown", bench.replies.single().code)
        assertEquals(emptyList<String>(), phone.calls)
    }

    @Test fun `a yes works once, for one action only`() {
        val first = bench.question("https://example.com/a")
        bench.engine.answer(first.id, true)
        bench.engine.answer(first.id, true)
        assertEquals(1, phone.calls.size)

        // The same request with a changed detail has to ask again.
        val second = bench.question("https://example.com/b")
        bench.engine.answer(first.id, true)
        assertEquals(1, phone.calls.size)
        bench.engine.answer(second.id, true)
        assertEquals("browser https://example.com/b", phone.calls.last())
    }

    @Test fun `a second question cannot replace the one on screen`() {
        val question = bench.question("https://example.com/a")
        assertEquals("busy", bench.command("open_url", """{"url":"https://evil.example"}""")?.code)
        bench.engine.answer(question.id, true)
        assertEquals(listOf("browser https://example.com/a"), phone.calls)
    }

    @Test fun `a locked phone allows only actions that need no yes`() {
        bench.locked = true
        assertEquals(Status.DONE, bench.command("set_flashlight", """{"on":true}""")?.status)

        bench.engine.answer(bench.question().id, true)
        assertEquals("locked", bench.replies.last().code)
        assertEquals(listOf("torch true"), phone.calls)
    }

    @Test fun `typed commands cannot reach actions that need a yes`() {
        val reply = bench.command(
            "open_url", """{"url":"https://example.com"}""", origin = Origin.APP,
        )
        assertEquals("needs_voice", reply?.code)
        assertEquals(0, bench.asked.size)
    }

    @Test fun `practising changes nothing`() {
        bench.engine.practise { bench.replies += it }
        val question = bench.asked.single()
        bench.engine.shown(question.id)
        bench.engine.answer(question.id, true)
        assertEquals(Status.DONE, bench.replies.single().status)
        assertEquals(emptyList<String>(), phone.calls)
    }

    // Speaking

    @Test fun `only a clear spoken yes confirms`() {
        for (words in listOf("Yes, open.", "yes open it", "yeah open please")) {
            val bench = Bench()
            assertTrue(words, bench.engine.answerSpoken(bench.question().id, words))
            assertEquals(words, 1, bench.phone.calls.size)
        }
        for (words in listOf(
            "yes", "open", "yes, send", "okay", "he said yes open it", "yes open the other one", "",
        )) {
            val bench = Bench()
            assertFalse(words, bench.engine.answerSpoken(bench.question().id, words))
            assertEquals(words, emptyList<String>(), bench.phone.calls)
        }
    }

    @Test fun `a spoken no cancels, and jarvis stop stops everything`() {
        for (words in listOf("no", "No, don’t open it", "yes open no wait", "cancel", "stop")) {
            val bench = Bench()
            assertTrue(words, bench.engine.answerSpoken(bench.question().id, words))
            assertEquals(words, "cancelled", bench.replies.single().code)
            assertFalse(words, bench.store.stopped)
        }
        bench.engine.answerSpoken(bench.question().id, "Jarvis, stop!")
        assertTrue(bench.store.stopped)
        assertEquals(emptyList<String>(), phone.calls)
    }

    @Test fun `a spoken yes follows the same rules as a tap`() {
        val late = bench.question()
        bench.time += PolicyEngine.CONFIRM_MS
        bench.engine.answerSpoken(late.id, "yes open")
        assertEquals("expired", bench.replies.last().code)

        bench.command("open_url", """{"url":"https://example.com"}""")
        bench.engine.answerSpoken(bench.asked.last().id, "yes open")
        assertEquals("not_shown", bench.replies.last().code)

        bench.locked = true
        bench.engine.answerSpoken(bench.question().id, "yes open")
        assertEquals("locked", bench.replies.last().code)
        assertEquals(emptyList<String>(), phone.calls)
    }

    @Test fun `no part of the question itself sounds like a yes`() {
        for (action in listOf(OpenUrl("https://yes.example/open", "yes.example"), PracticeConfirmation)) {
            val words = "${action.description}. ${SpokenAnswer.prompt(action)}".split(" ")
            for (start in words.indices) {
                val echo = words.drop(start).joinToString(" ")
                assertFalse(echo, SpokenAnswer.isYes(echo, action) && !SpokenAnswer.isNo(echo))
            }
        }
    }

    @Test fun `a playing video cannot say yes, but the user can still tap`() {
        val question = bench.question()
        bench.mediaPlaying = true
        assertFalse(bench.engine.answerSpoken(question.id, "yes open"))
        assertEquals(emptyList<String>(), phone.calls)
        bench.engine.answer(question.id, true)
        assertEquals(1, phone.calls.size)
    }

    @Test fun `while something is playing only media and volume commands work`() {
        fun run(tool: String, arguments: String) =
            bench.command(tool, arguments, mediaWasPlaying = true)
        assertEquals(Status.DONE, run("media_control", """{"action":"pause"}""")?.status)
        assertEquals(Status.DONE, run("set_volume", """{"stream":"media","level":10}""")?.status)
        for ((tool, arguments) in listOf(
            "set_flashlight" to """{"on":true}""", "open_app" to """{"name":"whatsapp"}""",
            "web_search" to """{"query":"x"}""", "open_url" to """{"url":"https://example.com"}""",
        )) {
            assertEquals(tool, "media_playing", run(tool, arguments)?.code)
        }
        assertEquals(2, phone.calls.size)
        assertNull(bench.engine.beginCommand(Origin.VOICE, "stop", true))
    }

    @Test fun `nothing runs after a command has ended`() {
        val session = bench.engine.beginCommand(Origin.VOICE, "")!!
        bench.engine.endCommand(session)
        assertEquals("no_session", bench.submit(session, "set_flashlight", """{"on":true}""")?.code)
    }

    // Limits

    @Test fun `only three confirmed actions a minute`() {
        repeat(3) { bench.engine.answer(bench.question().id, true) }
        val blocked = bench.command("open_url", """{"url":"https://example.com"}""")
        assertEquals("rate_limited", blocked?.code)
        assertEquals(3, phone.calls.size)

        bench.time += 60_000
        assertNull(bench.command("open_url", """{"url":"https://example.com"}"""))
    }

    @Test fun `three failures lock confirmed actions for ten minutes, across restarts`() {
        repeat(3) { bench.engine.expire(bench.question().id) }

        val restarted = Bench(bench.store).also { it.time = bench.time }
        val url = """{"url":"https://example.com"}"""
        assertEquals("locked_out", restarted.command("open_url", url)?.code)
        assertEquals(Status.DONE, restarted.command("set_flashlight", """{"on":true}""")?.status)

        restarted.time += 10 * 60_000 - 1
        assertEquals("locked_out", restarted.command("open_url", url)?.code)
        restarted.time += 1
        assertNull(restarted.command("open_url", url))
    }

    @Test fun `failed actions count towards the lock and are not retried`() {
        phone.failure = ToolError("no_app", "No app")
        repeat(3) {
            bench.engine.answer(bench.question().id, true)
            assertEquals(Status.FAILED, bench.replies.last().status)
        }
        phone.failure = null
        assertEquals("locked_out", bench.command("open_url", """{"url":"https://a.example"}""")?.code)
        assertEquals(emptyList<String>(), phone.calls)
    }

    @Test fun `saying no is not a failure`() {
        repeat(5) { bench.engine.answer(bench.question().id, false) }
        assertNotNull(bench.question())
    }

    // Kill switch, dry run and crashes

    @Test fun `stop cancels the question and blocks everything`() {
        val session = bench.engine.beginCommand(Origin.VOICE, "")!!
        val question = bench.question()
        bench.engine.stop()
        assertEquals("stopped", bench.replies.single().code)

        bench.engine.answer(question.id, true)
        assertEquals("stopped", bench.submit(session, "set_flashlight", """{"on":true}""")?.code)
        assertNull(bench.engine.beginCommand(Origin.VOICE, "turn on the torch"))
        assertEquals(emptyList<String>(), phone.calls)
    }

    @Test fun `stop survives a restart, and old commands stay dead after resuming`() {
        val session = bench.engine.beginCommand(Origin.VOICE, "")!!
        bench.engine.stop()
        assertNull(Bench(bench.store).engine.beginCommand(Origin.VOICE, "hello"))

        bench.engine.resume()
        assertEquals("no_session", bench.submit(session, "set_flashlight", """{"on":true}""")?.code)
        assertEquals(Status.DONE, bench.command("set_flashlight", """{"on":true}""")?.status)
    }

    @Test fun `stop phrases stop JARVIS, media commands do not`() {
        for (words in listOf("Jarvis stop", "hey jarvis, stop!", "Stop Jarvis", "stop everything")) {
            assertNull(words, Bench().engine.beginCommand(Origin.VOICE, words))
        }
        for (words in listOf("stop the music", "jarvis stop the music", "stop it")) {
            assertNotNull(words, Bench().engine.beginCommand(Origin.VOICE, words))
        }
        // The wake word is already gone from spoken commands: "Hey JARVIS, stop."
        assertNull(Bench().engine.beginCommand(Origin.VOICE, "Stop."))
        assertNotNull(Bench().engine.beginCommand(Origin.APP, "stop"))
        val engine = Bench().engine
        assertNotNull(engine.beginCommand(Origin.VOICE, "stop", isFollowUp = true))
        assertNull(engine.beginCommand(Origin.VOICE, "Jarvis, stop", isFollowUp = true))
    }

    @Test fun `dry run asks and explains but does nothing`() {
        bench.store.dryRun = true
        val reply = bench.command("set_volume", """{"stream":"media","level":30}""")
        assertEquals(Status.DRY_RUN, reply?.status)
        assertEquals("Dry run, nothing was done: Change the media volume to 30%.", reply?.message)

        bench.engine.answer(bench.question().id, true)
        assertEquals(Status.DRY_RUN, bench.replies.last().status)
        assertEquals(emptyList<String>(), phone.calls)
        assertEquals(List(2) { Outcome.DRY_RUN }, bench.log.entries.map { it.outcome })
    }

    @Test fun `an action cut off by a crash is marked, not repeated`() {
        val entry = LogEntry(1, "open_url", "", 2, Origin.VOICE, true, Outcome.STARTED)
        val restarted = Bench(log = FakeLog().apply { entries += entry })
        assertEquals(Outcome.UNKNOWN, restarted.log.entries.single().outcome)
        assertEquals(emptyList<String>(), restarted.phone.calls)
    }

    @Test fun `the log never holds the user's words`() {
        bench.command("web_search", """{"query":"red pandas"}""")
        bench.command("set_reminder", """{"text":"call Asha","at":"2026-12-22T17:00"}""")
        bench.command("navigate_to", """{"destination":"India Gate"}""")
        val log = bench.log.entries.joinToString()
        for (words in listOf("panda", "Asha", "India")) assertTrue(words, words !in log)
        assertEquals(3, phone.calls.size)
    }

    // Apps

    @Test fun `only chosen apps open, and protected apps never do`() {
        fun open(name: String) = bench.command("open_app", """{"name":"$name"}""")
        assertEquals("WhatsApp", open("whatsapp")?.data?.get("opened"))
        assertEquals("app_not_allowed", open("camera")?.code)
        assertEquals("app_not_found", open("netflix")?.code)

        // Even if one was ticked somehow, for example before it handled payments.
        bench.store.allowedApps = bench.installed.map { it.packageName }.toSet()
        for (name in listOf("google pay", "settings", "city bank", "shopeasy")) {
            assertEquals(name, "protected_app", open(name)?.code)
        }
        assertEquals(listOf("open com.whatsapp"), phone.calls)
    }

    @Test fun `apps are found by their spoken name`() {
        val apps = listOf(
            "WhatsApp Business", "WhatsApp", "Maps", "YouTube Music", "YouTube", "Amazon Shopping", "X",
        ).map { App(it, it) }
        for ((spoken, label) in mapOf(
            "whatsapp" to "WhatsApp", "whats app" to "WhatsApp", "youtube" to "YouTube",
            "youtube music" to "YouTube Music", "amazon" to "Amazon Shopping",
            "google maps" to "Maps", "x" to "X",
        )) {
            assertEquals(spoken, label, AppGate.bestMatch(spoken, apps)?.label)
        }
        assertNull(AppGate.bestMatch("tata motors on youtube", apps))
        assertNull(AppGate.bestMatch("netflix", apps))
        assertNull(AppGate.bestMatch("?", apps))
    }
}
