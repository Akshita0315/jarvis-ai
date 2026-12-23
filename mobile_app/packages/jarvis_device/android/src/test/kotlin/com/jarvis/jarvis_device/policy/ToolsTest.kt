package com.jarvis.jarvis_device.policy

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolsTest {
    // Tests run in this package's android folder.
    private val repository = File("../../../..")
    private fun shared(name: String) = JSONObject(File(repository, "shared/$name").readText())

    private val catalog = shared("tools.json").getJSONArray("tools").let { list ->
        (0 until list.length()).map { list.getJSONObject(it) }.associateBy { it.getString("name") }
    }
    private val phrases = shared("grammar_cases.json").getJSONArray("android").let { list ->
        (0 until list.length()).map { list.getJSONArray(it) }.filter { !it.isNull(1) }
    }

    @Test fun `every offline phrase makes a valid action in the catalog's tier`() {
        for (case in phrases) {
            val action = Tools.parse(case.getString(1), case.getJSONObject(2).toString())
            assertEquals(case.getString(0), case.getString(1), action.tool)
        }
    }

    /** Arguments for tools that have no offline phrase. */
    private val samples = mapOf(
        "get_weather" to """{"place":"Agra"}""",
        "find_contact" to """{"name":"mom"}""",
        "list_calendar_events" to """{"start":"2026-12-22","end":"2026-12-23"}""",
        "create_calendar_event" to
            """{"title":"x","start":"2026-12-22T10:00","end":"2026-12-22T11:00"}""",
        "update_calendar_event" to """{"event_id":"id1","title":"x"}""",
        "save_memory" to """{"content":"x"}""",
        "search_memories" to """{"query":"x"}""",
        "read_screen" to "{}",
        "tap_element" to """{"element_id":"id1"}""",
        "type_text" to """{"element_id":"id1","text":"x"}""",
        "wait_for_element" to """{"text":"x","seconds":2}""",
        "open_notification" to """{"notification_id":"id1"}""",
        "reply_to_notification" to """{"notification_id":"id1","message":"x"}""",
        "dismiss_notifications" to """{"notification_ids":["id1","id2"]}""",
    )

    @Test fun `every tool has the catalog's tier`() {
        val actions = phrases.map { Tools.parse(it.getString(1), it.getJSONObject(2).toString()) } +
            samples.map { (tool, arguments) -> Tools.parse(tool, arguments) }
        assertEquals(Tools.names, actions.map { it.tool }.toSet())
        for (action in actions) {
            val tier = catalog.getValue(action.tool).getInt("tier")
            assertEquals(action.tool, tier, action.tier.number)
            assertEquals(action.tool, action.tier == Tier.CONFIRM, action.tool in Tools.needYes)
        }
    }

    @Test fun `the engine knows exactly the finished phone tools`() {
        val finished = catalog.values.filter {
            it.has("tier") && it.getString("milestone") in "abdef"
        }
        assertEquals(finished.map { it.getString("name") }.toSet(), Tools.names)
    }

    @Test fun `bad arguments are refused`() {
        for ((tool, arguments) in listOf(
            "set_flashlight" to "{}", "set_flashlight" to """{"on":"yes"}""",
            "set_flashlight" to """{"on":null}""", "set_flashlight" to """{"on":true,"extra":1}""",
            "set_flashlight" to "[]", "set_flashlight" to "not json",
            "set_volume" to """{"stream":"media"}""",
            "set_volume" to """{"stream":"media","level":1,"change":1}""",
            "set_volume" to """{"stream":"media","level":101}""",
            "set_volume" to """{"stream":"media","level":50.5}""",
            "set_volume" to """{"stream":"MEDIA","level":50}""",
            "set_alarm" to """{"hour":24,"minute":0}""",
            "set_alarm" to """{"hour":7,"minute":0,"days":["someday"]}""",
            "set_timer" to """{"seconds":0}""", "set_timer" to """{"seconds":99999999999}""",
            "set_reminder" to """{"text":"x","at":"2026-13-01T10:00"}""",
            "open_app" to """{"name":"  "}""", "open_settings_panel" to """{"panel":"apps"}""",
            "web_search" to """{"query":"${"a".repeat(501)}"}""",
            "send_sms" to """{"to":"mom"}""",
            "reply_to_notification" to """{"message":"x"}""",
            "reply_to_notification" to """{"notification_id":"id1","from":"a","message":"x"}""",
            "global_action" to """{"action":"power_dialog"}""",
            "dismiss_notifications" to """{"notification_ids":[]}""",
            "dismiss_notifications" to """{"notification_ids":"id1"}""",
            "dismiss_notifications" to """{"notification_ids":[1]}""",
            "share_file" to """{"which":"/sdcard/x"}""",
            "wait_for_element" to """{"text":"x","seconds":11}""",
            "keep_scrolling" to """{"seconds":0}""", "keep_scrolling" to """{"direction":"left"}""",
            "open_feed" to "{}", "open_feed" to """{"feed":"payments"}""",
            "list_calendar_events" to """{"start":"2026-12-22","end":"2026-12-21"}""",
            "list_calendar_events" to """{"start":"2026-01-01","end":"2026-12-31"}""",
        )) {
            val error = assertThrows("$tool $arguments", ToolError::class.java) {
                Tools.parse(tool, arguments)
            }
            assertEquals("$tool $arguments", "invalid_arguments", error.code)
        }
    }

    @Test fun `actions reach the phone with the right values`() {
        val phone = FakePhone()
        val gate = AppGate(FakeStore(), { listOf() }, { setOf() })
        val screen = ScreenControl(gate, FakeScreen(), { false }, { false }, phone::openApp) { _, _ -> }
        val runner = ActionRunner(
            AppGate(FakeStore(), { emptyList() }, { emptySet() }),
            phone, screen, NotificationControl(gate, FakeNotifications()),
            ChatControl(gate, phone, FakeScreen(), { false }) { _, _ -> }, Memories({ null }, {}),
        ) { Bench.NOW }
        val session = CommandSession("", Origin.VOICE, "", 0)
        fun run(tool: String, arguments: String): Map<String, Any?> {
            var result: Result<Map<String, Any?>>? = null
            runner.run(Tools.parse(tool, arguments), session) { result = it }
            return result!!.getOrThrow()
        }

        phone.screenLevel = 95
        assertEquals(100, run("set_brightness", """{"change":20}""")["level"])
        assertEquals(35, run("set_volume", """{"stream":"media","change":-15}""")["level"])
        run("web_search", """{"query":"salt & pepper"}""")
        run("navigate_to", """{"destination":"India Gate","mode":"transit"}""")
        run("set_alarm", """{"hour":6,"minute":0,"days":["mon","sun"]}""")
        assertEquals(
            listOf(
                "brightness 100", "volume MEDIA 35",
                "browser https://www.google.com/search?q=salt+%26+pepper",
                "maps https://www.google.com/maps/dir/?api=1&destination=India+Gate" +
                    "&travelmode=transit&dir_action=navigate",
                "alarm 6:0 [MON, SUN]",
            ),
            phone.calls,
        )
        val past = assertThrows(ToolError::class.java) {
            run("set_reminder", """{"text":"x","at":"2026-12-22T10:00"}""")
        }
        assertEquals("in_the_past", past.code)
    }

    @Test fun `the app asks for no forbidden permission`() {
        val forbidden = listOf(
            "INSTALL_PACKAGES", "DELETE_PACKAGES", "BIND_DEVICE_ADMIN", "WRITE_SECURE_SETTINGS",
            "WRITE_CONTACTS", "READ_SMS", "RECEIVE_SMS", "MANAGE_EXTERNAL_STORAGE", "MANAGE_ACCOUNTS",
            "WRITE_CALL_LOG", "READ_CALL_LOG", "QUERY_ALL_PACKAGES", "RECEIVE_SENSITIVE_NOTIFICATIONS",
        )
        for (path in listOf("src/main", "../../../android/app/src/main")) {
            val manifest = File(path, "AndroidManifest.xml").readText()
            for (name in forbidden) assertFalse("$name in $path", name in manifest)
        }
    }

    @Test fun `the screen service hears nothing in the background`() {
        val settings = File("src/main/res/xml/screen_service.xml").readText()
        assertFalse("accessibilityEventTypes" in settings)
    }

    /** A finger could press anything without the checks that a button gets. */
    @Test fun `the only gesture is one swipe up or down`() {
        val sources = File("src/main/kotlin").walk().filter { it.extension == "kt" }.toList()
        fun uses(text: String) = sources.sumOf { it.readText().split(text).size - 1 }
        for (part in listOf("dispatchGesture(", "StrokeDescription(", "moveTo(", "lineTo(")) {
            assertEquals(part, 1, uses(part))
        }
        val service = sources.single { it.name == "ScreenService.kt" }.readText()
        // The finger never leaves its column.
        assertTrue("moveTo(x, if (direction == Direction.DOWN) low else high)" in service)
        assertTrue("lineTo(x, if (direction == Direction.DOWN) high else low)" in service)
        val users = sources.filter { "screen.scroll(" in it.readText() }.map { it.name }
        assertEquals(listOf("ScreenControl.kt"), users)
    }

    @Test fun `new notifications are ignored until the user asks`() {
        val service = File("src/main/kotlin/com/jarvis/jarvis_device/NotificationService.kt").readText()
        for (event in listOf("onNotificationPosted", "onNotificationRemoved", "onNotificationRanking")) {
            assertFalse(event, event in service)
        }
    }

    /** Catches a shortcut around the engine being added later. */
    @Test fun `only the engine can reach the phone`() {
        val sources = File("src/main/kotlin").walk().filter { it.extension == "kt" }.toList()
        fun usedIn(text: String) = sources.filter { text in it.readText() }.map { it.name }.toSet()

        assertEquals(setOf("AndroidPhone.kt", "Safety.kt"), usedIn("AndroidPhone("))
        for (part in listOf("ContactsAndCalls(", "PhoneCalendar(", "Pictures(")) {
            val name = part.replace("ContactsAndCalls(", "People.kt").replace("(", ".kt")
            assertEquals(setOf("AndroidPhone.kt", name), usedIn(part))
        }
        assertEquals(setOf("ActionRunner.kt", "Safety.kt"), usedIn("ActionRunner("))
        assertEquals(setOf("PolicyEngine.kt"), usedIn("runner.run("))
        assertEquals(setOf("ScreenService.kt", "Safety.kt"), usedIn("AndroidScreen("))
        assertEquals(setOf("ScreenControl.kt", "Safety.kt"), usedIn("ScreenControl("))
        assertEquals(setOf("ActionRunner.kt"), usedIn("screen.run("))
        assertEquals(setOf("ChatControl.kt", "Safety.kt"), usedIn("ChatControl("))
        assertEquals(setOf("ActionRunner.kt"), usedIn("chats.run("))
        assertEquals(setOf("ScreenControl.kt", "ChatControl.kt"), usedIn("screen.tap("))
        assertEquals(setOf("NotificationService.kt", "Safety.kt"), usedIn("AndroidNotifications("))
        assertEquals(setOf("NotificationControl.kt", "Safety.kt"), usedIn("NotificationControl("))
        assertEquals(setOf("ActionRunner.kt"), usedIn("notifications.run("))
        for (use in listOf("activeNotifications", "cancelNotification(", "addResultsToIntent(")) {
            assertEquals(setOf("NotificationService.kt"), usedIn(use))
        }
        for (use in listOf("performAction(", "performGlobalAction(", "rootInActiveWindow")) {
            assertEquals(setOf("ScreenService.kt"), usedIn(use))
        }
        assertEquals(setOf("PolicyEngine.kt", "ConfirmActivity.kt"), usedIn("answer("))
        assertEquals(
            setOf("PolicyEngine.kt", "VoiceLoop.kt", "LaptopConversation.kt"), usedIn("answerSpoken("),
        )
        assertEquals(setOf("PolicyEngine.kt", "VoiceLoop.kt"), usedIn("Origin.VOICE"))
        assertEquals(setOf("PolicyEngine.kt", "LaptopConversation.kt", "SafetyActivity.kt"), usedIn("Origin.LAPTOP"))
        // Only a message that was decrypted, fresh and new may reach the conversation.
        assertEquals(setOf("LinkService.kt"), usedIn("laptop?.receive("))
        assertEquals(setOf("LaptopLink.kt"), usedIn("inbox().open("))
        assertEquals(setOf("SafetyActivity.kt"), usedIn("engine.resume("))
        assertEquals(setOf("SafetyActivity.kt"), usedIn("dryRun = false"))
        assertEquals(setOf("SafetyActivity.kt"), usedIn("allowedApps +="))
        // What was learned can only be proposed to the engine.
        assertEquals(setOf("Safety.kt", "Replay.kt"), usedIn("Replay("))
        val learning = sources.filter { it.parentFile.name == "learning" }
        assertTrue(learning.size > 3)
        for (use in listOf("allowedApps", "SafetyStore", "dryRun", "PolicyEngine", "ActionRunner", "import android")) {
            assertEquals(use, emptyList<String>(), learning.filter { use in it.readText() }.map { it.name })
        }
        val bridge = File("../pigeon/device_api.dart").readText().substringAfter("@HostApi")
        for (word in listOf("confirm", "resume", "practise", "allow")) {
            assertTrue(word, word !in bridge.lines().filter { "(" in it }.joinToString())
        }
    }
}
