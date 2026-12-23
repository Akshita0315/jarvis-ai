package com.jarvis.jarvis_device.learning

import com.jarvis.jarvis_device.policy.App
import com.jarvis.jarvis_device.policy.AppGate
import com.jarvis.jarvis_device.policy.Screen
import com.jarvis.jarvis_device.policy.ScreenElement
import com.jarvis.jarvis_device.policy.ScreenRules
import com.jarvis.jarvis_device.policy.Sensitive
import kotlin.math.abs

/** Finds a saved [Target] on the screen again, also after an app has changed a little. */
internal object Selector {
    sealed interface Match
    /** [healed] is the target as it is now, if that differs from what was saved. */
    data class Found(val element: ScreenElement, val healed: Target?) : Match
    data object Missing : Match

    /** Several fit, such as Tata Motors and Tata Steel for "Tata". Never guess. */
    data object Unclear : Match

    /** What to remember about [element]. Null when nothing harmless tells it apart. */
    fun describe(element: ScreenElement, screen: Screen, values: Map<String, String>): Target? {
        val slot = values.entries.firstOrNull { (slot, value) ->
            slot != Phrase.MESSAGE && !element.isEditable && Phrasing.says(element.label, value)
        }?.key
        val label = if (slot == null) harmless(element.label, screen.app, MOST_WORDS) else null
        if (slot == null && label == null && element.name.isBlank()) return null
        val same = like(element.isEditable, screen)
        val place = same.indexOf(element).coerceAtLeast(0) / same.size.coerceAtLeast(1).toDouble()
        return Target(element.kind, label, element.name, slot, place, element.isEditable)
    }

    fun find(target: Target, screen: Screen, values: Map<String, String>): Match {
        val controls = like(target.isField, screen)
        if (target.slot != null) return named(controls, values.getValue(target.slot), target)

        val same = controls.filter {
            it.name == target.name && it.kind == target.kind &&
                (target.label == null || Phrasing.plain(it.label) == Phrasing.plain(target.label))
        }
        if (same.size == 1) return Found(same.single(), null)
        if (same.size > 1) {
            // Buttons that look the same are only told apart by where they are.
            if (target.label == null) return Unclear
            return Found(same.minBy { abs(placeOf(it, controls) - target.place) }, null)
        }
        val best = controls.map { it to score(it, target, controls) }.sortedByDescending { it.second }
        val (element, score) = best.firstOrNull() ?: return Missing
        if (score < CLOSE_ENOUGH) return Missing
        if (best.size > 1 && score - best[1].second < CLEARLY_BETTER) return Unclear
        val healed = describe(element, screen, emptyMap()) ?: return Missing
        return Found(element, healed)
    }

    /** An entry that holds what the user named. Nothing else will do, however similar. */
    private fun named(controls: List<ScreenElement>, value: String, target: Target): Match {
        val hits = controls.filter { Phrasing.says(it.label, value) }
        if (hits.isEmpty()) return Missing
        val wanted = Phrasing.plain(value)
        val exact = hits.filter {
            Phrasing.plain(it.label).removeSuffix(" ltd").removeSuffix(" limited") == wanted
        }
        val fitting = exact.ifEmpty { hits }
        if (fitting.distinctBy { Phrasing.plain(it.label) }.size > 1) return Unclear
        return Found(fitting.find { it.name == target.name } ?: fitting.first(), null)
    }

    private fun score(element: ScreenElement, target: Target, controls: List<ScreenElement>): Double {
        val parts = listOfNotNull(
            target.label?.let { 0.45 to Phrasing.likeness(it, element.label) },
            if (target.name.isBlank()) null else 0.3 to Phrasing.likeness(
                target.name.replace('_', ' '), element.name.replace('_', ' '),
            ),
            0.1 to if (element.kind == target.kind) 1.0 else 0.0,
            0.15 to 1 - abs(placeOf(element, controls) - target.place),
        )
        return parts.sumOf { it.first * it.second } / parts.sumOf { it.first }
    }

    private fun like(isField: Boolean, screen: Screen) =
        screen.elements.filter { it.isControl && it.isEditable == isField && !it.isPassword }

    private fun placeOf(element: ScreenElement, controls: List<ScreenElement>) =
        controls.indexOf(element) / controls.size.toDouble()

    /**
     * [text] from a screen if it may be kept. Other people write on screens, so only
     * the few words of a button are, and never from a chat app.
     */
    private fun harmless(text: String, app: App, mostWords: Int): String? = text.trim().takeIf {
        it.isNotEmpty() && it.length <= 40 && it.split(Regex("\\s+")).size <= mostWords &&
            it.none(Char::isDigit) && !AppGate.isWhatsApp(app) &&
            Sensitive.redact(it) == it && !ScreenRules.isPrivate(it)
    }

    /** The screen for a [Failure]: which controls there were, not what they held. */
    fun outline(screen: Screen) = screen.elements.filter { it.isControl && !it.isPassword }.take(30).map {
        listOfNotNull(it.kind, it.name.ifBlank { null }, harmless(it.label, screen.app, 2)).joinToString(" ")
    }

    private const val MOST_WORDS = 4
    private const val CLOSE_ENOUGH = 0.6
    private const val CLEARLY_BETTER = 0.1
}
