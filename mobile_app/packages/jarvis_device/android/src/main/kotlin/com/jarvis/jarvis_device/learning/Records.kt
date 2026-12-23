package com.jarvis.jarvis_device.learning

import org.json.JSONArray
import org.json.JSONObject

/** How the phone was controlled. */
internal enum class Route(val spoken: String) {
    INTENT("Android itself"), ADAPTER("JARVIS's own steps for it"), ACCESSIBILITY("pressing through the screen"),
}

/** Who worked out what to do. */
internal enum class How { PHRASE, LEARNED, MODEL }

internal enum class End { SUCCESS, FAILED, CORRECTED, CANCELLED }

/**
 * Where a step pressed or typed. [label] is only kept when it is short and
 * harmless; with [slot], the element holds what the user named there.
 */
internal data class Target(
    val kind: String, val label: String?, val name: String, val slot: String?,
    /** How far down the list of controls it was, from 0 to 1. */
    val place: Double, val isField: Boolean,
) {
    fun isLike(other: Target) = copy(place = 0.0) == other.copy(place = 0.0)
}

/** One tool call. In a [Macro], values the user names each time are slots. */
internal data class Step(
    val tool: String, val args: Map<String, Any>, val target: Target?, val app: String?,
    val route: Route, val isOk: Boolean = true, val code: String? = null, val ms: Long = 0,
) {
    fun isLike(other: Step) = tool == other.tool && args.toString() == other.args.toString() &&
        (target == null && other.target == null || target != null && other.target?.let(target::isLike) == true)
}

internal fun List<Step>.isLike(other: List<Step>) =
    size == other.size && indices.all { this[it].isLike(other[it]) }

/** What went wrong. [screen] has the kinds and names of controls, not their contents. */
internal data class Failure(
    val tool: String, val expected: String, val why: String, val screen: List<String>,
)

/** One command and how it went. Never holds messages, codes or screens' texts. */
internal data class Episode(
    val id: Long, val time: Long,
    /** Empty when they could hold a message. */
    val words: String,
    val app: String?, val version: String?, val how: How, val end: End,
    /** Null when the user was asked something, since that takes as long as they do. */
    val ms: Long?,
    val modelCalls: Int, val steps: List<Step>,
    val phrase: Phrase? = null, val plan: List<Step> = emptyList(), val needsAnswer: Boolean = false,
    val failure: Failure? = null, val macro: Long? = null,
    /** What the user said was meant instead, and the episode that then did it. */
    val correction: String? = null, val rightOne: Long? = null,
    /** Choices that can become a preference, such as "volume" to "40". */
    val choices: Map<String, String> = emptyMap(),
)

internal enum class MacroState { ACTIVE, DEMOTED, ARCHIVED }

/** Steps that worked often enough to be repeated without the language model. */
internal data class Macro(
    val id: Long, val phrase: Phrase, val plan: List<Step>, val app: String?, val version: String?,
    /** The answer is on the last screen, so the model still has to word it. */
    val needsAnswer: Boolean,
    val backedBy: List<Long>, val modelCalls: Int, val since: Long, val lastUsed: Long,
    val state: MacroState = MacroState.ACTIVE, val uses: Int = 0, val missesInRow: Int = 0,
    val changes: List<String> = emptyList(),
) {
    val route get() = plan.maxOf { it.route }
}

internal enum class PreferenceKind { MUSIC, NAME, PLACE, VOLUME }

/** Saved only after the user's own spoken yes. */
internal data class Preference(val kind: PreferenceKind, val name: String, val value: String) {
    val key get() = "${kind.name.lowercase()}:${Phrasing.plain(name)}"
    val shown get() = when (kind) {
        PreferenceKind.MUSIC -> "Music: $value"
        PreferenceKind.NAME -> "\"$name\" means $value"
        PreferenceKind.PLACE -> "Favourite place: $value"
        PreferenceKind.VOLUME -> "Usual volume: $value percent"
    }
}

/** Everything that is kept, as one text. */
internal class Records(
    var isOn: Boolean = true,
    val episodes: MutableList<Episode> = mutableListOf(),
    val macros: MutableList<Macro> = mutableListOf(),
    val preferences: MutableList<Preference> = mutableListOf(),
    /** Preferences the user was asked about, so that it stays at once. */
    val asked: MutableSet<String> = mutableSetOf(),
    var nextId: Long = 1,
    var lastSummary: Long = 0,
) {
    fun toJson(): String = JSONObject()
        .put("on", isOn).put("next", nextId).put("summary", lastSummary)
        .put("episodes", JSONArray(episodes.map(::json)))
        .put("macros", JSONArray(macros.map(::json)))
        .put("preferences", JSONArray(preferences.map {
            JSONObject().put("kind", it.kind.name).put("name", it.name).put("value", it.value)
        }))
        .put("asked", JSONArray(asked)).toString()

    companion object {
        fun from(text: String?): Records {
            if (text == null) return Records()
            val saved = JSONObject(text)
            return Records(
                saved.getBoolean("on"),
                saved.getJSONArray("episodes").objects().map(::episode).toMutableList(),
                saved.getJSONArray("macros").objects().map(::macro).toMutableList(),
                saved.getJSONArray("preferences").objects().map {
                    Preference(
                        PreferenceKind.valueOf(it.getString("kind")), it.getString("name"), it.getString("value"),
                    )
                }.toMutableList(),
                saved.getJSONArray("asked").strings().toMutableSet(),
                saved.getLong("next"), saved.getLong("summary"),
            )
        }

        private fun json(it: Phrase) = JSONObject().put("words", JSONArray(it.words)).put("app", it.app)
        private fun phrase(it: JSONObject) = Phrase(it.getJSONArray("words").strings(), it.text("app"))

        private fun json(it: Step) = JSONObject()
            .put("tool", it.tool).put("args", JSONObject(it.args)).put("app", it.app)
            .put("route", it.route.name).put("ok", it.isOk).put("code", it.code).put("ms", it.ms)
            .put("target", it.target?.let { target ->
                JSONObject().put("kind", target.kind).put("label", target.label).put("name", target.name)
                    .put("slot", target.slot).put("place", target.place).put("field", target.isField)
            })

        private fun step(it: JSONObject) = Step(
            it.getString("tool"), it.getJSONObject("args").values(),
            it.optJSONObject("target")?.let { target ->
                Target(
                    target.getString("kind"), target.text("label"), target.getString("name"),
                    target.text("slot"), target.getDouble("place"), target.getBoolean("field"),
                )
            },
            it.text("app"), Route.valueOf(it.getString("route")), it.getBoolean("ok"), it.text("code"),
            it.getLong("ms"),
        )

        private fun json(it: Episode) = JSONObject()
            .put("id", it.id).put("time", it.time).put("words", it.words).put("app", it.app)
            .put("version", it.version).put("how", it.how.name).put("end", it.end.name).put("ms", it.ms)
            .put("calls", it.modelCalls).put("steps", JSONArray(it.steps.map(::json)))
            .put("phrase", it.phrase?.let(::json)).put("plan", JSONArray(it.plan.map(::json)))
            .put("answer", it.needsAnswer).put("macro", it.macro).put("correction", it.correction)
            .put("right", it.rightOne).put("choices", JSONObject(it.choices))
            .put("failure", it.failure?.let { failure ->
                JSONObject().put("tool", failure.tool).put("expected", failure.expected)
                    .put("why", failure.why).put("screen", JSONArray(failure.screen))
            })

        private fun episode(it: JSONObject) = Episode(
            it.getLong("id"), it.getLong("time"), it.getString("words"), it.text("app"), it.text("version"),
            How.valueOf(it.getString("how")), End.valueOf(it.getString("end")), it.number("ms"),
            it.getInt("calls"), it.getJSONArray("steps").objects().map(::step),
            it.optJSONObject("phrase")?.let(::phrase), it.getJSONArray("plan").objects().map(::step),
            it.getBoolean("answer"),
            it.optJSONObject("failure")?.let { failure ->
                Failure(
                    failure.getString("tool"), failure.getString("expected"), failure.getString("why"),
                    failure.getJSONArray("screen").strings(),
                )
            },
            it.number("macro"), it.text("correction"), it.number("right"),
            it.getJSONObject("choices").values().mapValues { (_, value) -> "$value" },
        )

        private fun json(it: Macro) = JSONObject()
            .put("id", it.id).put("phrase", json(it.phrase)).put("plan", JSONArray(it.plan.map(::json)))
            .put("app", it.app).put("version", it.version).put("answer", it.needsAnswer)
            .put("backed", JSONArray(it.backedBy)).put("calls", it.modelCalls).put("since", it.since)
            .put("used", it.lastUsed).put("state", it.state.name).put("uses", it.uses)
            .put("misses", it.missesInRow).put("changes", JSONArray(it.changes))

        private fun macro(it: JSONObject) = Macro(
            it.getLong("id"), phrase(it.getJSONObject("phrase")),
            it.getJSONArray("plan").objects().map(::step), it.text("app"), it.text("version"),
            it.getBoolean("answer"),
            it.getJSONArray("backed").let { list -> (0 until list.length()).map(list::getLong) },
            it.getInt("calls"), it.getLong("since"), it.getLong("used"),
            MacroState.valueOf(it.getString("state")), it.getInt("uses"), it.getInt("misses"),
            it.getJSONArray("changes").strings(),
        )

        private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)
        private fun JSONArray.strings() = (0 until length()).map(::getString)
        private fun JSONObject.values() = keys().asSequence().associateWith { get(it) }
        private fun JSONObject.text(key: String) = if (isNull(key)) null else getString(key)
        private fun JSONObject.number(key: String) = if (isNull(key)) null else getLong(key)
    }
}
