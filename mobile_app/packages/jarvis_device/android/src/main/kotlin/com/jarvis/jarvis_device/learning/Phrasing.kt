package com.jarvis.jarvis_device.learning

/**
 * What the user asked for, without the parts that differ each time: "price {1}"
 * and the app Groww, for "What's the price of Infosys on Groww?"
 */
internal data class Phrase(val words: List<String>, val app: String?) {
    override fun toString() =
        (words + listOfNotNull(app?.let { "on $it" })).joinToString(" ").replace(SLOT, "...")

    companion object {
        /** The one slot that may hold anything, since the user hears it before a yes. */
        const val MESSAGE = "{message}"
        val SLOT = Regex("\\{[a-z0-9]+\\}")
    }
}

/** Compares commands offline, so that two ways of asking the same are found. */
internal object Phrasing {
    /** [plain] has no capitals and no doubled letters: "Groww" is often heard as "grow". */
    class Word(val plain: String, val range: IntRange)

    fun plain(text: String) = all(text).joinToString(" ") { it.plain }

    private fun all(text: String) = WORD.findAll(text).map {
        val plain = it.value.lowercase().replace(Regex("['’]"), "").replace(Regex("(\\p{L})\\1+"), "$1")
        Word(plain, it.range)
    }.filter { it.plain.isNotEmpty() }.toList()

    private fun meaning(words: List<Word>): List<Word> {
        var rest = words
        while (true) {
            val opening = OPENINGS.find { said -> rest.size > said.size && rest.startsWith(said) } ?: break
            rest = rest.drop(opening.size)
        }
        return rest.filter { it.plain !in FILLERS }
    }

    private fun List<Word>.startsWith(words: List<String>, at: Int = 0) =
        at + words.size <= size && words.indices.all { this[at + it].plain == words[it] }

    private fun List<Word>.indexOf(words: List<String>) =
        if (words.isEmpty()) -1 else indices.firstOrNull { startsWith(words, it) } ?: -1

    /** The words that matter and the app that was named. Null when several apps were. */
    private fun split(text: String, apps: List<String>): Pair<List<Word>, String?>? {
        var words = meaning(all(text))
        var named: String? = null
        for (app in apps.sortedByDescending { it.length }) {
            val name = all(app).map { it.plain }
            val at = words.indexOf(name)
            if (at < 0) continue
            if (named != null) return null
            named = app
            val from = if (at > 0 && words[at - 1].plain in BEFORE_APP) at - 1 else at
            words = words.take(from) + words.drop(at + name.size)
        }
        return words to named
    }

    /** The one app that [text] names. */
    fun appIn(text: String, apps: List<String>) = split(text, apps)?.second

    /** Whether [value] stands in [text], word for word. */
    fun says(text: String, value: String) =
        all(text).indexOf(all(value).map { it.plain }) >= 0

    /** [text] with [new] in place of the words [old], or null when they are not in it. */
    fun replace(text: String, old: String, new: String): String? {
        val words = all(text)
        val wanted = all(old)
        val at = words.indexOf(wanted.map { it.plain })
        if (at < 0) return null
        return text.replaceRange(words[at].range.first, words[at + wanted.size - 1].range.last + 1, new)
    }

    /**
     * [text] with a slot for each of [values]. Null when it cannot be told
     * apart from other commands, or only makes sense after the one before.
     */
    fun phrase(text: String, values: Map<String, String>, apps: List<String>): Phrase? {
        if ('|' in text) return null
        // An app's name can be part of a message.
        val (words, app) = split(text, if (Phrase.MESSAGE in values) emptyList() else apps) ?: return null
        val result = words.toMutableList()
        for ((slot, value) in values.entries.sortedByDescending { it.value.length }) {
            val wanted = meaningOfValue(value)
            val at = result.indexOf(wanted)
            if (at < 0) return null
            repeat(wanted.size) { result.removeAt(at) }
            result.add(at, Word(slot, IntRange.EMPTY))
        }
        val plain = result.map { it.plain }
        val isSlot = plain.map(Phrase.SLOT::matches)
        val isClear = false in isSlot && isSlot.zipWithNext().none { (one, next) -> one && next }
        val needsContext = plain.firstOrNull() in GOES_ON || plain.withIndex().any { (at, word) ->
            word in POINTS_BACK || word == "that" && isSlot.getOrNull(at + 1) != true
        }
        return if (isClear && !needsContext) Phrase(plain, app) else null
    }

    /** What [text] has in the slots of [phrase], or null when it is another command. */
    fun match(phrase: Phrase, text: String, apps: List<String>): Map<String, String>? {
        val hasMessage = Phrase.MESSAGE in phrase.words
        val (words, app) = split(text, if (hasMessage) emptyList() else apps) ?: return null
        if (app != phrase.app) return null
        val slots = mutableMapOf<String, IntRange>()

        fun fits(at: Int, from: Int): Boolean {
            if (at == phrase.words.size) return from == words.size
            val wanted = phrase.words[at]
            if (!Phrase.SLOT.matches(wanted)) {
                return words.getOrNull(from)?.plain == wanted && fits(at + 1, from + 1)
            }
            val longest = if (wanted == Phrase.MESSAGE) words.size else from + LONGEST_NAME
            for (end in from + 1..minOf(words.size, longest)) {
                // "Infosys and TCS" is more than one name.
                if (wanted != Phrase.MESSAGE && words[end - 1].plain in JOINS) return false
                slots[wanted] = from until end
                if (fits(at + 1, end)) return true
            }
            return false
        }
        if (!fits(0, 0)) return null
        return slots.mapValues { (slot, range) ->
            var start = words[range.first].range.first
            var end = words[range.last].range.last + 1
            if (slot == Phrase.MESSAGE) {
                // Small words were left out above, but belong to the message.
                start = if (range.first == 0) 0 else words[range.first - 1].range.last + 1
                end = words.getOrNull(range.last + 1)?.range?.first ?: text.length
            }
            text.substring(start, end).trim(' ', ',', ':')
        }
    }

    private fun meaningOfValue(value: String) =
        all(value).map { it.plain }.let { words -> words.filter { it !in FILLERS }.ifEmpty { words } }

    /** 0 to 1. Counts shared groups of three letters, so spelling may differ a little. */
    fun likeness(one: String, other: String): Double {
        fun parts(text: String) = " ${plain(text)} ".windowed(3).toSet()
        val a = parts(one)
        val b = parts(other)
        if (a.isEmpty() || b.isEmpty()) return 0.0
        return 2.0 * a.intersect(b).size / (a.size + b.size)
    }

    private val WORD = Regex("[\\p{L}\\p{M}\\p{N}'’]+")
    private const val LONGEST_NAME = 6
    private val OPENINGS = listOf(
        "hey", "ok", "okay", "jarvis", "please", "can you", "could you", "would you", "will you",
        "i want you to", "i want to", "i want to know", "let me know", "tell me", "show me", "give me",
        "get me", "check", "find out", "whats", "what is",
    ).map { plain(it).split(" ") }.sortedByDescending { it.size }
    /** As [plain] writes them, like the sets below. */
    private val FILLERS = setOf("a", "an", "the", "my", "please", "now", "jarvis", "of", "for", "me", "curent")
    private val BEFORE_APP = setOf("on", "in", "inside", "from", "using", "with", "via")
    private val JOINS = BEFORE_APP + setOf("and", "then", "to", "if", "when", "but", "also", "or", "after")
    private val GOES_ON = setOf("and", "also", "then", "yes", "no", "but", "so", "or")
    private val POINTS_BACK = setOf(
        "it", "this", "these", "those", "him", "her", "them", "there", "again", "same", "one", "another", "more",
    )
}

/** What the user says when the last command went wrong. */
internal sealed interface Correction {
    /** [text] is what they wanted, or a part of it. */
    data class Meant(val text: String) : Correction
    data class WrongApp(val right: String?) : Correction

    companion object {
        private fun regex(pattern: String) = Regex("\\s*(?:$pattern)[\\s.!]*", RegexOption.IGNORE_CASE)
        private val MEANT = regex(
            "(?:(?:no|nope|not that|wrong)[\\s,.]+i\\s+(?:meant|mean|said|wanted)|i\\s+meant)" +
                "(?:\\s+to\\s+say)?[\\s,:]+(.+?)",
        )
        private val LIKE_THIS = regex(
            "(?:no[\\s,.]+)?(?:do|try)\\s+(?:it|that)\\s+(?:like\\s+this|this\\s+way)[\\s,:.]+(.+?)",
        )
        private val WRONG_APP = regex(
            "(?:no[\\s,.]+)?(?:(?:that(?:['’]s| is| was)|it(?:['’]s| is| was))\\s+)?(?:the\\s+)?wrong\\s+app" +
                "(?:[\\s,.]+(?:i\\s+meant\\s+|use\\s+|open\\s+|it(?:['’]s| is)\\s+|try\\s+)?(.+?))?",
        )

        fun of(words: String): Correction? {
            WRONG_APP.matchEntire(words)?.let { return WrongApp(it.groups[1]?.value) }
            val found = MEANT.matchEntire(words) ?: LIKE_THIS.matchEntire(words) ?: return null
            return Meant(found.groupValues[1])
        }
    }
}
