package com.jarvis.jarvis_device.learning

import com.jarvis.jarvis_device.policy.App
import com.jarvis.jarvis_device.policy.AppGate
import com.jarvis.jarvis_device.policy.Screen
import com.jarvis.jarvis_device.policy.ScreenElement
import com.jarvis.jarvis_device.policy.ScreenRules
import com.jarvis.jarvis_device.policy.Sensitive
import com.jarvis.jarvis_device.policy.ToolError
import com.jarvis.jarvis_device.policy.Tools
import org.json.JSONObject

/**
 * Goes through a plan without doing anything, before it becomes a macro. This
 * only keeps useless plans out: when a macro runs, the policy engine still
 * checks every step, and asks wherever it always asks.
 */
internal class PlanCheck(private val apps: AppGate) {
    /** Why [plan] may not be repeated, or null. */
    fun problem(plan: List<Step>): String? = try {
        if (plan.isEmpty()) throw ToolError("empty", "It has no steps.")
        plan.forEach(::check)
        null
    } catch (error: ToolError) {
        error.message
    }

    private fun check(step: Step) {
        if (step.tool !in REPEATABLE) throw ToolError("not_repeatable", "${step.tool} depends on the moment.")
        val sample = step.args.mapValues { (_, value) ->
            if (value is String) value.replace(Phrase.SLOT, "sample") else value
        }
        if (sample.values.any { it is String && Sensitive.isIn(it) }) {
            throw ToolError("sensitive", "It holds a code.")
        }
        val target = step.target
        val arguments = JSONObject(sample + if (target == null) emptyMap() else mapOf("element_id" to "id1"))
        Tools.parse(step.tool, arguments.toString())
        if (step.tool == "open_app" || step.tool == "open_feed") {
            apps.find(sample["name"] as? String ?: checkNotNull(step.app))
        }
        if (target == null) return
        val app = apps.find(checkNotNull(step.app))
        val element = ScreenElement(
            target.kind, target.label ?: target.name.replace('_', ' ').ifBlank { "sample" }, name = target.name,
            isClickable = !target.isField, isEditable = target.isField,
        )
        if (target.isField) {
            ScreenRules.checkType(element, sample["text"] as String, sample["search"] == true)
        } else {
            ScreenRules.checkTap(element, Screen(app, 0, listOf(element)))
        }
    }

    companion object {
        /** One call that does all of it, can be undone and tells nothing that must be worded. */
        val DIRECT = setOf(
            "set_flashlight", "set_volume", "set_brightness", "set_do_not_disturb", "media_control",
            "open_app", "open_settings_panel", "open_feed", "keep_scrolling", "scroll", "global_action",
            "web_search", "navigate_to", "set_timer",
        )

        /** Not here: anything with a date, or with an id that is only good once. */
        val REPEATABLE = DIRECT +
            setOf("tap_element", "type_text", "send_chat_message", "send_sms", "place_call")
    }
}
