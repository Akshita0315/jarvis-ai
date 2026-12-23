package com.jarvis.jarvis_device.learning

import com.jarvis.jarvis_device.policy.Action
import com.jarvis.jarvis_device.policy.ChatAction
import com.jarvis.jarvis_device.policy.CommandSession
import com.jarvis.jarvis_device.policy.NavigateTo
import com.jarvis.jarvis_device.policy.OpenApp
import com.jarvis.jarvis_device.policy.OpenFeed
import com.jarvis.jarvis_device.policy.Origin
import com.jarvis.jarvis_device.policy.PlaceCall
import com.jarvis.jarvis_device.policy.ReadChat
import com.jarvis.jarvis_device.policy.Reply
import com.jarvis.jarvis_device.policy.ReplyToNotification
import com.jarvis.jarvis_device.policy.Screen
import com.jarvis.jarvis_device.policy.ScreenAction
import com.jarvis.jarvis_device.policy.ScreenRules
import com.jarvis.jarvis_device.policy.SendChatMessage
import com.jarvis.jarvis_device.policy.SendSms
import com.jarvis.jarvis_device.policy.Sensitive
import com.jarvis.jarvis_device.policy.SetVolume
import com.jarvis.jarvis_device.policy.SpokenAnswer
import com.jarvis.jarvis_device.policy.Status
import com.jarvis.jarvis_device.policy.Stream
import com.jarvis.jarvis_device.policy.TapElement
import com.jarvis.jarvis_device.policy.TypeText
import kotlin.math.abs
import org.json.JSONObject

/** Asked once, after a command. [preference] is saved after a yes. */
internal class Suggestion(val text: String, val preference: Preference)

/** A line for the "Jarvis memory" screen. */
internal class LearnedItem(val id: String, val kind: String, val title: String, val detail: String)

/**
 * Gets better with use: remembers what worked, what did not, and what the user
 * corrected.
 *
 * It learns from the user's own words and from which steps worked. What screens,
 * notifications and web pages say is never taken as a wish, and never kept
 * beyond the short name of a button. It has no access to the allowed apps, the
 * tiers, the protected apps or the confirmation rules, and what it learned is
 * only ever a proposal to the policy engine.
 */
internal class Learning(
    load: () -> String? = { null },
    private val save: (String) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    /** Milliseconds that never jump. */
    private val uptime: () -> Long = clock,
    /** The apps the user ticked in Safety. */
    private val apps: () -> List<String> = { emptyList() },
    private val versionOf: (packageName: String) -> String? = { null },
    /** Why a plan may not become a macro. See [PlanCheck]. */
    private val problemWith: (List<Step>) -> String? = { "Nothing is learned here." },
    /** Takes the weekly summary, which holds no words of the user. */
    private val onSummary: (String) -> Unit = {},
) {
    private val records = try {
        Records.from(load())
    } catch (_: org.json.JSONException) {
        Records()
    }

    /** A command that is still running. */
    private class Draft(val session: CommandSession, val startedAt: Long) {
        val steps = mutableListOf<Step>()
        val used = mutableListOf<Used>()
        var version: String? = null
        var wasAsked = false
        var isDry = false
        var cancelled = false
        var failure: Failure? = null
        var macro: Macro? = null
        var healed: List<Step>? = null
        var missed = false

        /** Where the steps begin that worked, after a macro that did not. */
        var planFrom = 0
        var corrects: Long? = null
        val choices = mutableMapOf<String, String>()
    }

    /** A step with what cannot be saved: real names, texts and elements. */
    private class Used(val action: Action?, val args: Map<String, Any>, val data: Map<String, Any?>)

    /** The last command, for a correction. Only in memory. */
    private class Last(val words: String, val names: List<String>, val episode: Long, val time: Long)

    private val drafts = LinkedHashMap<String, Draft>()
    private var last: Last? = null

    /** A name that no single contact had, until the user says who it is. */
    private var unknownName: Pair<String, Long>? = null

    var isOn: Boolean
        get() = records.isOn
        set(value) {
            records.isOn = value
            drafts.clear()
            store()
        }

    // While a command runs. Only the policy engine calls these.

    fun began(session: CommandSession) {
        // Something that was playing may have said it.
        if (!isOn || session.words.isBlank() || session.mediaWasPlaying) return
        drafts[session.id] = Draft(session, uptime())
        if (drafts.size > MOST_DRAFTS) drafts.remove(drafts.keys.first())
    }

    fun step(
        session: CommandSession, action: Action?, tool: String, argumentsJson: String, reply: Reply,
        ms: Long, wasAsked: Boolean,
    ) {
        val draft = drafts[session.id] ?: return
        draft.wasAsked = draft.wasAsked || wasAsked
        if (reply.status == Status.DRY_RUN) draft.isDry = true
        if (reply.code in GIVEN_UP) draft.cancelled = true
        if (action == null) return
        val args = try {
            JSONObject(argumentsJson).let { json -> json.keys().asSequence().associateWith { json.get(it) } }
        } catch (_: org.json.JSONException) {
            return
        }
        val app = when (action) {
            is OpenApp -> action.app
            is OpenFeed -> action.app
            is TapElement -> action.target?.screen?.app
            is TypeText -> action.target?.screen?.app
            is SendChatMessage -> action.app
            is ReadChat -> action.app
            is ScreenAction -> session.workingIn
            else -> null
        }
        if (app != null) draft.version = versionOf(app.packageName)
        val isOk = reply.status == Status.DONE
        draft.steps += Step(tool, emptyMap(), null, app?.label, routeOf(action), isOk, reply.code, ms)
        draft.used += Used(action, args, reply.data)
        if (isOk) {
            choiceIn(action)?.let { draft.choices += it }
        } else {
            val screen = if (reply.code in PROTECTED) null else screenOf(action) ?: session.screen
            draft.failure = Failure(
                tool, expected(action), why(reply.code), screen?.let(Selector::outline).orEmpty(),
            )
            if (reply.code in NOT_A_CONTACT) nameIn(args)?.let { unknownName = it to uptime() }
        }
    }

    // What was learned

    /** The steps to repeat for a command, with what the user named this time. */
    class Ready(val macro: Macro, val values: Map<String, String>)

    /** The best macro for the command, or null when somebody has to work it out. */
    fun ready(session: CommandSession): Ready? {
        if (!isOn || drafts[session.id] == null) return null
        val words = session.meant ?: session.words
        return records.macros.filter { it.state == MacroState.ACTIVE }.mapNotNull { macro ->
            Phrasing.match(macro.phrase, words, apps())?.let { Ready(macro, it) }
        }.filter { !isFailing(it.macro.app, it.macro.route) }.maxWithOrNull(
            compareBy<Ready> { ready ->
                routes(ready.macro.app).indexOfFirst { it.route == ready.macro.route }.let { if (it < 0) 9 else it }
            }.reversed().thenBy { it.macro.lastUsed },
        )
    }

    /** [healed] is the plan with targets that had moved or were renamed. */
    fun replayed(session: CommandSession, macro: Macro, healed: List<Step>?) {
        val draft = drafts[session.id] ?: return
        draft.macro = macro
        draft.healed = healed
    }

    /** It could not be repeated, so the model takes over. */
    fun missed(session: CommandSession, macro: Macro, step: Step, why: String, screen: Screen?) {
        val draft = drafts[session.id] ?: return
        val isNewer = macro.version != null && draft.version != null && macro.version != draft.version
        draft.failure = Failure(
            step.tool, step.target?.let(::shown) ?: step.tool, if (isNewer) "$why, app updated" else why,
            screen?.let(Selector::outline).orEmpty(),
        )
        draft.macro = macro
        draft.missed = true
        draft.planFrom = draft.steps.size
        miss(macro.id)
        store()
    }

    /** Several things fitted, so the model decides from here on. The macro stays. */
    fun leftToModel(session: CommandSession) {
        drafts[session.id]?.let { it.planFrom = it.steps.size }
    }

    private fun miss(id: Long) = change(id) {
        val misses = it.missesInRow + 1
        if (misses < MOST_MISSES) it.copy(missesInRow = misses)
        else it.copy(missesInRow = misses, state = MacroState.DEMOTED, since = clock())
    }

    private fun change(id: Long, change: (Macro) -> Macro) = records.macros.replaceAll {
        if (it.id == id) change(it) else it
    }

    // Corrections

    /**
     * What the user wants instead of the last command, or null when these words
     * correct nothing. Empty when they did not say it.
     */
    fun correctionIn(session: CommandSession): String? {
        val draft = drafts[session.id] ?: return null
        val before = last?.takeIf { uptime() - it.time < CORRECTION_MS } ?: return null
        val said = Correction.of(session.words) ?: return null
        val wrongApp = Phrasing.appIn(before.words, apps())
        val (meant, part) = when (said) {
            is Correction.WrongApp -> {
                val right = said.right
                (if (right == null) "" else wrongApp?.let { Phrasing.replace(before.words, it, right) }
                    ?: "${before.words} on $right") to right
            }
            is Correction.Meant -> {
                val isApp = wrongApp != null && apps().any { Phrasing.plain(it) == Phrasing.plain(said.text) }
                val old = if (isApp) wrongApp
                    else before.names.filter { wrongApp == null || Phrasing.plain(it) != Phrasing.plain(wrongApp) }.singleOrNull()
                val isPart = said.text.trim().split(Regex("\\s+")).size <= 4 &&
                    Phrasing.plain(said.text).substringBefore(' ') !in ORDERS
                ((old?.takeIf { isPart }?.let { Phrasing.replace(before.words, it, said.text) }) ?: said.text) to
                    said.text
            }
        }
        session.meant = meant.ifEmpty { null }
        draft.corrects = before.episode
        val at = records.episodes.indexOfFirst { it.id == before.episode }
        if (at >= 0) {
            val wrong = records.episodes[at]
            records.episodes[at] = wrong.copy(end = End.CORRECTED, correction = part?.let(::withoutMessage).orEmpty())
            // It did what the user did not want, so it must earn its place again.
            for (macro in records.macros.filter { it.id == wrong.macro || wrong.id in it.backedBy }) {
                change(macro.id) { it.copy(state = MacroState.DEMOTED, since = clock()) }
            }
            store()
        }
        return meant
    }

    // At the end of a command

    /**
     * [reply] is what the user is told. Only whether it sounds like a failure
     * matters, and it is not kept. Returns what to ask the user, at most.
     */
    fun finished(
        sessionId: String, isOk: Boolean, how: How, modelCalls: Int, reply: String,
    ): Suggestion? {
        val draft = drafts.remove(sessionId) ?: return null
        val session = draft.session
        val words = session.meant ?: session.words
        // Not meant for JARVIS, or something that must never be kept.
        if (!isOn || draft.isDry || reply.isEmpty() && !isOk || Sensitive.isIn(session.words) || Sensitive.isIn(words)) {
            return null
        }
        val end = when {
            draft.cancelled -> End.CANCELLED
            isOk && draft.steps.lastOrNull()?.isOk != false && !SOUNDS_FAILED.containsMatchIn(reply) -> End.SUCCESS
            else -> End.FAILED
        }
        val names = draft.used.flatMap { namesIn(it.args) }.distinct().filter { Phrasing.says(words, it) }
        val safeWords = if (draft.steps.isEmpty()) "" else withoutMessage(words, draft)
        val (phrase, plan) = learnable(draft, words)
            ?.takeIf { (phrase, _) -> safeWords.isNotEmpty() || Phrase.MESSAGE in phrase.words }
            ?: (null to emptyList())
        val id = records.nextId++
        val main = draft.steps.lastOrNull { it.app != null }?.app
        val episode = Episode(
            id, clock(), safeWords, main,
            draft.version, how, end,
            if (draft.wasAsked) null else uptime() - draft.startedAt, modelCalls,
            draft.steps.toList(), phrase, plan, needsAnswer(plan, reply), draft.failure, draft.macro?.id,
            choices = draft.choices.toMap(),
        )
        records.episodes += episode
        draft.corrects?.let { wrong ->
            records.episodes.replaceAll {
                if (it.id == wrong && end == End.SUCCESS) it.copy(rightOne = id) else it
            }
        }
        last = Last(words, names, id, uptime())

        draft.macro?.takeIf { !draft.missed }?.let { macro ->
            when (end) {
                End.SUCCESS -> change(macro.id) { worked(it, draft.healed, draft.version, modelCalls) }
                End.FAILED -> miss(macro.id)
                else -> Unit
            }
        }
        if (end == End.SUCCESS && how == How.MODEL) promote(episode)
        val suggestion = if (end == End.SUCCESS && session.origin != Origin.APP) suggest(draft) else null
        tidy()
        store()
        return suggestion
    }

    private fun worked(macro: Macro, healed: List<Step>?, version: String?, calls: Int): Macro {
        val used = macro.copy(
            uses = macro.uses + 1, missesInRow = 0, lastUsed = clock(),
            modelCalls = maxOf(macro.modelCalls, calls),
        )
        if (healed == null) return used.copy(version = version ?: macro.version)
        val changes = macro.plan.zip(healed).filter { (old, new) -> old.target != new.target }.map { (old, new) ->
            "${old.target?.let(::shown)} is now ${new.target?.let(::shown)}"
        }
        return used.copy(plan = healed, version = version, changes = (macro.changes + changes).takeLast(5))
    }

    /** The command and its steps with slots. Null when they are only good once. */
    private fun learnable(draft: Draft, words: String): Pair<Phrase, List<Step>>? {
        val steps = draft.steps.zip(draft.used).drop(draft.planFrom).filter { (step, _) -> step.isOk }
        val kept = mutableListOf<Pair<Step, Used>>()
        for ((step, used) in steps) {
            if (step.tool in ONLY_LOOKS) continue
            val isBack = step.tool == "global_action" && used.args["action"] == "back"
            if (isBack && kept.isNotEmpty()) {
                // Undoes a wrong turn, or leaves the page where the app was left.
                if (kept.last().first.tool == "tap_element") kept.removeAt(kept.lastIndex)
                continue
            }
            kept += step to used
        }
        if (kept.isEmpty()) return null

        val values = mutableMapOf<String, String>()
        for ((_, used) in kept) {
            for ((key, value) in used.args) {
                if (key !in SAID || value !is String || value in values.values) continue
                if (!Phrasing.says(words, value)) {
                    // Not the user's words, unless they said them in a correction.
                    if (key in PERSONAL || !Phrasing.says(draft.session.words, value)) return null
                    continue
                }
                values[if (key == "message") Phrase.MESSAGE else "{${values.size + 1}}"] = value
            }
        }
        val phrase = Phrasing.phrase(words, values, apps()) ?: return null
        val plan = kept.map { (step, used) ->
            val args = used.args.filterKeys { it != "element_id" }.toSortedMap().mapValues { (key, value) ->
                values.entries.find { key in SAID && it.value == value }?.key
                    ?: if (key == "name" && step.app != null) step.app else value
            }
            val target = when (val action = used.action) {
                is TapElement -> action.target ?: return null
                is TypeText -> action.target ?: return null
                else -> null
            }?.let { Selector.describe(it.element, it.screen, values) ?: return null }
            step.copy(args = args, target = target, ms = 0)
        }
        return phrase to plan
    }

    /** After [episode] worked: makes a macro once it has worked often enough. */
    private fun promote(episode: Episode) {
        val phrase = episode.phrase ?: return
        val known = records.macros.find { it.phrase == phrase && it.plan.isLike(episode.plan) }
        if (known?.state == MacroState.ACTIVE) return
        val since = if (known?.state == MacroState.DEMOTED) known.since else 0
        val same = records.episodes.filter {
            it.end == End.SUCCESS && it.how == How.MODEL && it.time >= since && it.phrase == phrase &&
                it.plan.isLike(episode.plan)
        }
        val isPhrase = episode.plan.size == 1 && episode.plan.single().tool in PlanCheck.DIRECT
        // One that was wrong before has to prove itself, however simple it is.
        val needed = if (isPhrase && known?.state != MacroState.DEMOTED) 1 else SUCCESSES
        if (same.size < needed || problemWith(episode.plan) != null) return
        records.macros.remove(known)
        records.macros += Macro(
            known?.id ?: records.nextId++, phrase, episode.plan, episode.app, episode.version,
            needsAnswer = same.any { it.needsAnswer }, backedBy = same.takeLast(SUCCESSES).map { it.id },
            modelCalls = same.maxOf { it.modelCalls }, since = clock(), lastUsed = clock(),
            uses = known?.uses ?: 0, changes = known?.changes.orEmpty(),
        )
    }

    // Preferences

    /** Called with the user's own words, straight from the microphone. */
    fun answered(suggestion: Suggestion, words: String?): String? = when {
        words == null -> null
        YES.matches(words) && !SpokenAnswer.isNo(words) -> {
            records.preferences.removeAll {
                it.key == suggestion.preference.key ||
                    it.kind == suggestion.preference.kind && it.kind in ONLY_ONE
            }
            records.preferences += suggestion.preference
            store()
            "Okay, I will remember that."
        }
        else -> "Okay, I will not."
    }

    /** Who the user means by [name], if they told JARVIS. */
    fun contactFor(name: String): String? = records.preferences.takeIf { isOn }?.find {
        it.kind == PreferenceKind.NAME && Phrasing.plain(it.name) == Phrasing.plain(name)
    }?.value

    private fun suggest(draft: Draft): Suggestion? {
        val recent = records.episodes.filter { it.end == End.SUCCESS }
        val found = mutableListOf<Suggestion>()
        for ((kind, value) in draft.choices) {
            val choices = recent.mapNotNull { it.choices[kind] }.takeLast(OFTEN_OF)
            when (kind) {
                "music" -> if (choices.count { it == value } >= OFTEN) {
                    found += Suggestion(
                        "Should I always use $value for music?", Preference(PreferenceKind.MUSIC, value, value),
                    )
                }
                "volume" -> if (choices.count { abs(it.toInt() - value.toInt()) <= 5 } >= OFTEN) {
                    found += Suggestion(
                        "Should I remember $value percent as your usual volume?",
                        Preference(PreferenceKind.VOLUME, "", value),
                    )
                }
                "place" -> if (choices.count { Phrasing.plain(it) == Phrasing.plain(value) } >= OFTEN) {
                    found += Suggestion(
                        "Should I remember $value as a favourite place?", Preference(PreferenceKind.PLACE, value, value),
                    )
                }
            }
        }
        val person = draft.used.zip(draft.steps).lastOrNull { (_, step) -> step.isOk }?.first?.action?.let {
            when (it) {
                is SendChatMessage -> it.person
                is SendSms -> it.person
                is PlaceCall -> it.person
                else -> null
            }
        }
        val asked = unknownName?.takeIf { uptime() - it.second < CORRECTION_MS }?.first
        if (person != null && person.name.isNotBlank()) {
            unknownName = null
            if (asked != null && Phrasing.plain(asked) != Phrasing.plain(person.name)) {
                found += Suggestion(
                    "When you say $asked, should I use ${person.name}?",
                    Preference(PreferenceKind.NAME, asked, person.name),
                )
            }
        }
        return found.firstOrNull { it.preference.key !in records.asked }?.also {
            records.asked += it.preference.key
        }
    }

    // For the language model

    /**
     * What helps the model with this command. It holds only the user's own words that the
     * model has seen before and names of tools and apps, never text from a screen.
     */
    fun notesFor(session: CommandSession): String? {
        if (!isOn) return null
        val words = session.meant ?: session.words
        val lines = mutableListOf<String>()
        drafts[session.id]?.corrects?.let { id ->
            val wrong = records.episodes.find { it.id == id }
            val before = wrong?.takeIf { it.how == How.MODEL }?.words?.ifEmpty { null }
            lines += "The user is correcting the last command" +
                (if (before == null) "" else ", \"$before\"") +
                (wrong?.app?.let { ", which used $it" } ?: "") + ". " +
                if (session.meant == null) "That was the wrong app. Do it again in the right one, or ask which."
                else "Do it again the way they say now, not the way it was done."
        }
        examples(words).mapTo(lines) { it }
        Phrasing.appIn(words, apps())?.let(::routeHint)?.let { lines += it }
        val wishes = records.preferences.filter {
            // Where the user goes is their own business until they ask for the way.
            it.kind != PreferenceKind.NAME && (it.kind != PreferenceKind.PLACE || ABOUT_THE_WAY.containsMatchIn(words))
        }
        if (wishes.isNotEmpty()) {
            lines += "The user's preferences: ${wishes.joinToString("; ") { it.shown }}."
        }
        return lines.joinToString("\n").ifEmpty { null }
    }

    private fun examples(words: String): List<String> = records.episodes
        .filter { it.how == How.MODEL && it.words.isNotEmpty() }
        .mapNotNull { episode ->
            val right = episode.rightOne?.let { id -> records.episodes.find { it.id == id } }
                ?.takeIf { it.how == How.MODEL }
            val done = when (episode.end) {
                End.SUCCESS -> episode
                End.CORRECTED -> right ?: return@mapNotNull null
                else -> return@mapNotNull null
            }
            val line = if (right == null) {
                "\"${episode.words}\" was done with: ${shown(done)}"
            } else {
                "\"${episode.words}\" was done wrong at first. The user said they meant " +
                    "\"${episode.correction}\". Right was: ${shown(done)}"
            }
            val score = Phrasing.likeness(words, episode.words)
            if (score < SIMILAR) null else Triple(episode, line, score + if (right == null) 0.0 else 0.2)
        }
        .sortedWith(compareByDescending<Triple<Episode, String, Double>> { it.third }.thenByDescending { it.first.time })
        .distinctBy { Phrasing.plain(it.first.words) }.take(MOST_EXAMPLES)
        .map { "Earlier, ${it.second}." }

    /** The steps without anything that the user did not say themselves. */
    private fun shown(episode: Episode): String {
        val steps = episode.plan.ifEmpty { episode.steps.filter { it.isOk && it.tool !in ONLY_LOOKS } }
        return steps.joinToString(", ") { step ->
            // A slot stands for the user's words, and other values for a choice such as "on".
            val args = step.args.filterKeys { it != "name" }.map { (key, value) ->
                if (value is String && Phrase.SLOT.matches(value)) "$key as they said it" else "$key $value"
            }
            listOfNotNull(step.tool, step.app?.let { "in $it" }).plus(args).joinToString(" ")
        }
    }

    private fun shown(target: Target) = when {
        target.slot != null -> "the entry you named"
        target.label != null -> "\"${target.label}\""
        else -> "\"${target.name}\""
    }

    // Routes

    class RouteStats(val route: Route, val tries: List<Pair<Boolean, Long?>>) {
        val successRate = tries.count { it.first } / tries.size.toDouble()
        val p50 = percentile(tries.mapNotNull { it.second }, 50)
        val p95 = percentile(tries.mapNotNull { it.second }, 95)
    }

    /** The routes used in [app], the best first. */
    fun routes(app: String?, since: Long = 0): List<RouteStats> {
        if (app == null) return emptyList()
        val tries = mutableMapOf<Route, MutableList<Pair<Boolean, Long?>>>()
        for (episode in records.episodes) {
            if (episode.app != app || episode.end == End.CANCELLED || episode.time < since) continue
            val steps = episode.steps.filter { it.code !in NOT_THE_ROUTE }.groupBy { it.route }
            for ((route, done) in steps) {
                // Opening the app is only the way to the rest.
                if (route == Route.INTENT && steps.size > 1) continue
                val time = if (episode.ms == null) null else done.sumOf { it.ms }
                tries.getOrPut(route, ::mutableListOf) += (done.last().isOk && episode.end == End.SUCCESS) to time
            }
        }
        return tries.map { (route, all) -> RouteStats(route, if (since > 0) all else all.takeLast(RECENT_TRIES)) }
            .sortedWith(compareByDescending<RouteStats> { it.successRate }.thenBy { it.p50 ?: Long.MAX_VALUE })
    }

    /** Whether [route] has stopped working in [app], for example after an update. */
    private fun isFailing(app: String?, route: Route): Boolean {
        val tries = routes(app).find { it.route == route }?.tries ?: return false
        return tries.size >= FAILS_IN_ROW && tries.takeLast(FAILS_IN_ROW).none { it.first }
    }

    private fun routeHint(app: String): String? {
        val known = routes(app).filter { it.tries.size >= FEWEST_TRIES }
        if (known.size < 2 || known.first().successRate - known.last().successRate < 0.3) return null
        return "In $app, " + known.joinToString(" and ") { one ->
            "${one.route.spoken} worked ${one.tries.count { it.first }} of ${one.tries.size} times"
        } + ". Try ${known.first().route.spoken} first."
    }

    // Looking after what is kept

    private fun tidy() {
        val now = clock()
        records.macros.replaceAll {
            if (it.state == MacroState.ACTIVE && now - it.lastUsed > UNUSED_MS) it.copy(state = MacroState.ARCHIVED) else it
        }
        val needed = records.macros.filter { it.state == MacroState.ACTIVE }.flatMap { it.backedBy }.toSet()
        records.episodes.removeAll { now - it.time > KEPT_MS && it.id !in needed }
        val tooMany = records.episodes.size - MOST_EPISODES
        if (tooMany > 0) records.episodes.removeAll(records.episodes.filter { it.id !in needed }.take(tooMany).toSet())
        if (records.lastSummary == 0L) records.lastSummary = now
        if (now - records.lastSummary >= WEEK_MS) {
            onSummary(summary())
            records.lastSummary = now
        }
    }

    /** The last seven days in numbers. It holds names of apps, but none of the user's words. */
    fun summary(): String {
        val from = clock() - WEEK_MS
        val week = records.episodes.filter { it.time >= from }
        if (week.isEmpty()) return "No commands in the last 7 days."
        val replayed = week.filter { it.how == How.LEARNED }
        val saved = replayed.sumOf { episode ->
            val before = records.macros.find { it.id == episode.macro }?.modelCalls ?: 0
            (before - episode.modelCalls).coerceAtLeast(0)
        }
        val judged = week.filter { it.end != End.CANCELLED }
        val lines = mutableListOf(
            "${week.size} commands in 7 days, ${percent(judged.count { it.end == End.SUCCESS }, judged.size)} worked.",
            "Learned steps answered ${percent(replayed.size, week.size)} and saved $saved model calls.",
        )
        for (app in week.mapNotNull { it.app }.distinct().sorted()) {
            for (one in routes(app, from)) {
                lines += "$app, ${one.route.name.lowercase()}: ${percent(one.tries.count { it.first }, one.tries.size)}" +
                    " of ${one.tries.size}" + if (one.p50 == null) "" else ", p50 ${one.p50} ms, p95 ${one.p95} ms"
            }
        }
        val failures = week.mapNotNull { episode -> episode.failure?.let { "${it.tool} (${it.why})" } }
            .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(3)
        if (failures.isNotEmpty()) lines += "Failed most: ${failures.joinToString { "${it.key} ${it.value}x" }}."
        return lines.joinToString("\n")
    }

    fun items(): List<LearnedItem> = records.preferences.map {
        LearnedItem("p${it.key}", "Preferences", it.shown, "You said yes to this")
    } + records.macros.sortedByDescending { it.lastUsed }.map {
        val isPhrase = it.plan.size == 1
        val state = when (it.state) {
            MacroState.ACTIVE -> "Used ${it.uses} times"
            MacroState.DEMOTED -> "Off, because it went wrong"
            MacroState.ARCHIVED -> "Off, not used for 60 days"
        }
        val steps = "${it.plan.size} step${if (isPhrase) "" else "s"}${it.app?.let { app -> " in $app" }.orEmpty()}"
        LearnedItem(
            "m${it.id}", if (isPhrase) "Phrases" else "Macros", it.phrase.toString(),
            (listOf(steps, state) + it.changes.takeLast(1)).joinToString(" · "),
        )
    }

    fun forget(id: String) {
        records.preferences.removeAll { "p${it.key}" == id }
        records.macros.find { "m${it.id}" == id }?.let { macro ->
            records.macros.remove(macro)
            // Or the next success would bring it back at once.
            records.episodes.removeAll { it.phrase == macro.phrase }
        }
        store()
    }

    fun reset() {
        val isOn = records.isOn
        records.episodes.clear()
        records.macros.clear()
        records.preferences.clear()
        records.asked.clear()
        records.isOn = isOn
        last = null
        unknownName = null
        drafts.clear()
        store()
    }

    private fun store() = save(records.toJson())

    // Reading a step

    private fun routeOf(action: Action) = when (action) {
        is ChatAction, is OpenFeed, is ReplyToNotification -> Route.ADAPTER
        is ScreenAction -> Route.ACCESSIBILITY
        else -> Route.INTENT
    }

    private fun screenOf(action: Action) = when (action) {
        is TapElement -> action.target?.screen
        is TypeText -> action.target?.screen
        else -> null
    }

    private fun expected(action: Action) = when (action) {
        is TapElement, is TypeText -> screenOf(action)?.let { screen ->
            val element = (action as? TapElement)?.target?.element ?: (action as TypeText).target!!.element
            Selector.describe(element, screen, emptyMap())?.let(::shown)
        } ?: "an element"
        else -> action.tool
    }

    private fun why(code: String?) = when (code) {
        "not_found", "no_feed", "contact_not_found", "app_not_found" -> "not found"
        "timeout", "not_opened" -> "timeout"
        "screen_changed", "left_app", "app_not_allowed", "no_screen" -> "wrong screen"
        else -> code?.replace('_', ' ') ?: "unknown"
    }

    private fun choiceIn(action: Action): Pair<String, String>? = when {
        action is OpenApp && action.app?.packageName in MUSIC_APPS -> "music" to action.app!!.label
        action is SetVolume && action.stream == Stream.MEDIA && action.level != null -> "volume" to "${action.level}"
        action is NavigateTo -> "place" to action.destination
        else -> null
    }

    private fun nameIn(args: Map<String, Any>) = (args["to"] ?: args["from"]) as? String
    private fun namesIn(args: Map<String, Any>) =
        args.filter { (key, value) -> (key in SAID || key == "name") && key != "message" && value is String }
            .values.map { it as String }

    /** [words] without the text of a message. Empty when it is unclear where that is. */
    private fun withoutMessage(words: String, draft: Draft): String {
        var rest = words
        for (used in draft.used) {
            val field = (used.action as? TypeText)?.target?.element
            // Outside a search field, it may be a message as well.
            val key = if (field != null && !ScreenRules.isSearch(field)) "text"
                else if ("message" in used.args) "message" else "content"
            val text = used.args[key] as? String ?: continue
            rest = Phrasing.replace(rest, text, "...") ?: return ""
        }
        return if (rest == words) withoutMessage(words) else rest
    }

    private fun withoutMessage(words: String) =
        if (ABOUT_MESSAGE.containsMatchIn(words) || Sensitive.isIn(words)) "" else words

    private fun needsAnswer(plan: List<Step>, reply: String) = plan.any { it.target != null } &&
        (reply.any(Char::isDigit) || !SOUNDS_DONE.containsMatchIn(reply))

    companion object {
        private const val DAY_MS = 24 * 3_600_000L
        const val KEPT_MS = 90 * DAY_MS
        const val UNUSED_MS = 60 * DAY_MS
        const val WEEK_MS = 7 * DAY_MS
        const val SUCCESSES = 3
        const val MOST_MISSES = 2
        private const val CORRECTION_MS = 10 * 60_000L
        private const val MOST_DRAFTS = 20
        /** All of them are read and saved at once, so this keeps that quick. */
        private const val MOST_EPISODES = 1000
        private const val MOST_EXAMPLES = 4
        private const val SIMILAR = 0.35
        private const val RECENT_TRIES = 20
        private const val FEWEST_TRIES = 3
        private const val FAILS_IN_ROW = 4
        /** A choice becomes a question after three of the last five. */
        private const val OFTEN = 3
        private const val OFTEN_OF = 5

        private val ONLY_LOOKS = setOf(
            "read_screen", "wait_for_element", "find_contact", "search_phone", "get_time", "get_device_status",
        )
        /** Arguments in the user's own words. */
        private val SAID = setOf("text", "query", "destination", "message", "to", "from", "label", "place", "content")
        private val PERSONAL = setOf("message", "to", "content")
        private val ONLY_ONE = setOf(PreferenceKind.MUSIC, PreferenceKind.VOLUME)
        private val GIVEN_UP = setOf("cancelled", "expired", "stopped", "left_app")
        private val NOT_A_CONTACT = setOf("contact_not_found", "several_contacts")
        private val PROTECTED = setOf("secure_screen", "private_screen", "protected_app", "sensitive")
        /** Refused by a rule or by the user, which says nothing about the route. */
        val NOT_THE_ROUTE = GIVEN_UP + PROTECTED + NOT_A_CONTACT + setOf(
            "locked", "needs_voice", "needs_permission", "app_not_allowed", "media_playing", "busy", "no_session",
            "rate_limited", "locked_out", "not_shown", "invalid_arguments",
        )
        private val ORDERS = setOf(
            "open", "cal", "play", "search", "send", "set", "turn", "mesage", "text", "go", "check", "find", "tel", "show",
            "read", "scrol", "navigate", "stop", "start", "take", "remind", "wake",
        )
        private val MUSIC_APPS = setOf(
            "com.spotify.music", "com.google.android.apps.youtube.music", "com.jio.media.jiobeats", "com.gaana",
            "com.amazon.mp3", "com.apple.android.music", "com.bsbportal.music", "com.soundcloud.android",
        )
        private val ABOUT_MESSAGE = Regex(
            "(?<!\\p{L})(?:message|text|tell(?!\\s+me(?!\\p{L}))|say|saying|reply|send|write|whatsapp|sms|msg|remember|note|comment|post|caption|type)(?!\\p{L})",
            RegexOption.IGNORE_CASE,
        )
        private val ABOUT_THE_WAY = Regex(
            "(?<!\\p{L})(?:navigate|directions?|route|way|drive|take me|go(?:ing)? to|reach|map|maps|far)(?!\\p{L})",
            RegexOption.IGNORE_CASE,
        )
        private val YES = Regex(
            "\\s*(?:yes|yeah|yep|sure|ok|okay|please do|do it|always)(?:[\\s,]+[\\p{L}' ]{0,30})?[\\s.!]*",
            RegexOption.IGNORE_CASE,
        )
        private val SOUNDS_FAILED = Regex(
            "(?:could|can|did|do|was|am|is)(?: not|n['’]t)|cannot|unable|sorry|not (?:find|found|sure)|no longer|\\?\\s*$",
            RegexOption.IGNORE_CASE,
        )
        private val SOUNDS_DONE = Regex(
            "^\\W*(?:done|ok|okay|opened|playing|started|i (?:have |'ve )?(?:opened|started|played|searched|pressed|sent))",
            RegexOption.IGNORE_CASE,
        )

        fun percentile(values: List<Long>, percent: Int): Long? =
            values.sorted().let { if (it.isEmpty()) null else it[(it.size * percent + 99) / 100 - 1] }

        private fun percent(part: Int, whole: Int) = if (whole == 0) "0%" else "${part * 100 / whole}%"
    }
}
