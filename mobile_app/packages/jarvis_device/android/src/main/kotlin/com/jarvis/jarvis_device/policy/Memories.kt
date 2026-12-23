package com.jarvis.jarvis_device.policy

import org.json.JSONArray

/** What the user asked JARVIS to remember. It stays on this phone, encrypted. */
internal class Memories(
    private val load: () -> String?, private val save: (String?) -> Unit,
) {
    val all: List<String>
        get() = load()?.let(::JSONArray)?.let { list ->
            (0 until list.length()).map(list::getString)
        }.orEmpty()

    fun add(text: String) {
        val now = all
        if (now.any { it.equals(text, ignoreCase = true) }) return
        if (now.size >= MOST) {
            throw ToolError("memory_full", "I cannot remember more. Clear my memories in Safety first.")
        }
        save(JSONArray(now + text).toString())
    }

    /** Best match first. Without [query], the newest. */
    fun search(query: String?): List<String> {
        val newest = all.reversed()
        if (query == null) return newest.take(MOST_FOUND)
        val wanted = words(query)
        return newest.map { it to words(it).intersect(wanted).size }.filter { it.second > 0 }
            .sortedByDescending { it.second }.map { it.first }.take(MOST_FOUND)
    }

    fun clear() = save(null)

    private fun words(text: String) = People.words(text).filter { it.length >= 3 }.toSet()

    private companion object {
        const val MOST = 500
        const val MOST_FOUND = 20
    }
}
