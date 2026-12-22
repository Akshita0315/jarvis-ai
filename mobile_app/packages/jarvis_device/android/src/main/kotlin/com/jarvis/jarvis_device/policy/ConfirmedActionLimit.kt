package com.jarvis.jarvis_device.policy

/**
 * Limits actions that need a yes: 3 a minute, and a 10-minute lock after
 * 3 failures in 5 minutes. Saved, so restarting the app does not reset it.
 */
internal class ConfirmedActionLimit(
    private val store: SafetyStore,
    private val now: () -> Long,
) {
    /** Throws while no more confirmed actions are allowed. */
    fun check() {
        val events = read()
        if (events.any { it.first == LOCKED }) {
            throw ToolError(
                "locked_out", "Too many attempts failed. Try actions like that again in 10 minutes.",
            )
        }
        if (events.count { it.first == RAN } >= MAX_PER_MINUTE) {
            throw ToolError("rate_limited", "That is too many actions at once. Wait a minute.")
        }
    }

    fun ran() = write(read() + (RAN to now()))

    fun failed() {
        val events = read() + (FAILED to now())
        write(
            if (events.count { it.first == FAILED } < MAX_FAILURES) events
            else events.filter { it.first == RAN } + (LOCKED to now()),
        )
    }

    /** Events that still matter. Times in the future count, in case the clock moved back. */
    private fun read(): List<Pair<Char, Long>> = store.limitHistory.split(',')
        .filter { it.isNotEmpty() }
        .map { it[0] to it.drop(1).toLong() }
        .filter { (kind, time) -> now() - time < LASTS.getValue(kind) }

    private fun write(events: List<Pair<Char, Long>>) {
        store.limitHistory = events.joinToString(",") { "${it.first}${it.second}" }
    }

    companion object {
        const val MAX_PER_MINUTE = 3
        const val MAX_FAILURES = 3
        private const val RAN = 'r'
        private const val FAILED = 'f'
        private const val LOCKED = 'l'
        private const val MINUTE = 60_000L
        private val LASTS = mapOf(RAN to MINUTE, FAILED to 5 * MINUTE, LOCKED to 10 * MINUTE)
    }
}
