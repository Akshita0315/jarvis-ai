package com.jarvis.jarvis_device.link

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class EnvelopeTest {
    /** The laptop's tests use the same file. */
    private val cases = JSONObject(File("../../../../shared/link_cases.json").readText())
    private val keys = LinkKeys(
        cases.getString("secret").chunked(2).map { it.toInt(16).toByte() }.toByteArray(),
    )
    private var now = 1_000_000L
    private var lastTime = 0L
    private val inbox = Inbox(keys.toPhone, { now }, { lastTime }, { lastTime = it })

    private fun message(time: Long) =
        Envelope.seal(keys.toPhone, JSONObject().put("time", time).put("words", "hello"))

    @Test fun `the phone and the laptop agree`() {
        assertEquals(cases.getString("box"), keys.box)
        for ((name, key) in listOf("to_phone" to keys.toPhone, "to_laptop" to keys.toLaptop)) {
            val case = cases.getJSONObject(name)
            val opened = Envelope.open(key, case.getString("sealed"))!!
            assertEquals(name, case.getJSONObject("message").toString(), opened.toString())
        }
    }

    @Test fun `nothing else opens`() {
        val sealed = message(now)
        assertFalse("hello" in sealed)
        assertNull(Envelope.open(keys.toLaptop, sealed))
        assertNull(Envelope.open(LinkKeys(ByteArray(32)).toPhone, sealed))
        val changed = StringBuilder(sealed).also { it[20] = if (it[20] == 'A') 'B' else 'A' }
        assertNull(Envelope.open(keys.toPhone, changed.toString()))
        for (junk in listOf("", "x", "????", "{}", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA")) {
            assertNull(junk, Envelope.open(keys.toPhone, junk))
        }
    }

    @Test fun `a message counts once, and only while it is fresh`() {
        val first = message(now)
        assertNotNull(inbox.open(first))
        assertNull("a copy", inbox.open(first))
        assertNull("an older one", inbox.open(message(now - 1)))
        assertNotNull(inbox.open(message(now + 1)))

        now += 100_000
        assertNull("too old", inbox.open(message(now - Inbox.OLDEST_MS - 1)))
        assertNull("from the future", inbox.open(message(now + Inbox.CLOCK_DIFFERENCE_MS + 1)))
        assertNull("without a time", inbox.open(Envelope.seal(keys.toPhone, JSONObject())))
        assertNotNull(inbox.open(message(now - 5_000)))
    }

    @Test fun `a copy stays out after a restart`() {
        val first = message(now)
        inbox.open(first)
        assertNull(Inbox(keys.toPhone, { now }, { lastTime }, { lastTime = it }).open(first))
    }
}
