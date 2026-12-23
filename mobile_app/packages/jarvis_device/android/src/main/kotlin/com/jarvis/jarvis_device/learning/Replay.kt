package com.jarvis.jarvis_device.learning

import com.jarvis.jarvis_device.policy.CommandSession
import com.jarvis.jarvis_device.policy.Reply
import com.jarvis.jarvis_device.policy.SeenElement
import com.jarvis.jarvis_device.policy.Status
import org.json.JSONObject

/** How repeating a macro went. */
internal sealed interface Replayed {
    /** There is nothing to repeat, or it did not work: the model has to work it out. */
    data object No : Replayed

    /** [tool] and [data] are those of the last step. With [needsAnswer], the model words the answer. */
    class Yes(val tool: String, val data: Map<String, Any?>, val needsAnswer: Boolean) : Replayed

    /** The command is over: the user said no, or a rule is in the way. */
    class Over(val message: String) : Replayed
}

/**
 * Repeats learned steps. It can do nothing by itself: each step is proposed to
 * the policy engine through [submit], as if the language model had asked for it,
 * so a step that needs a yes asks for it every time.
 */
internal class Replay(
    private val learning: Learning,
    private val submit: (session: String, tool: String, argumentsJson: String, reply: (Reply) -> Unit) -> Unit,
    private val later: (Long, () -> Unit) -> Unit,
) {
    fun run(session: CommandSession, done: (Replayed) -> Unit) {
        val ready = learning.ready(session) ?: return done(Replayed.No)
        Run(session, ready.macro, ready.values, done).next(0, null)
    }

    private inner class Run(
        val session: CommandSession, val macro: Macro, val values: Map<String, String>,
        val done: (Replayed) -> Unit,
    ) {
        private val plan = macro.plan.toMutableList()
        private var backsLeft = MOST_BACK
        private var hasPressed = false

        fun next(at: Int, last: Reply?) {
            if (at == plan.size) {
                learning.replayed(session, macro, plan.takeIf { it != macro.plan })
                return done(Replayed.Yes(plan.last().tool, last?.data.orEmpty(), macro.needsAnswer))
            }
            val step = plan[at]
            if (step.target == null) propose(at, emptyMap()) else find(at, MOST_LOOKS)
        }

        private fun propose(at: Int, more: Map<String, Any>) {
            val step = plan[at]
            val args = step.args.mapValues { (_, value) -> (value as? String)?.let(values::get) ?: value } + more
            // Whatever is on the screen now, the step may change it.
            session.screen = null
            submit(session.id, step.tool, JSONObject(args).toString()) { reply ->
                if (reply.status == Status.DONE) {
                    hasPressed = hasPressed || step.target != null
                    next(at + 1, reply)
                } else {
                    stop(step, reply)
                }
            }
        }

        private fun find(at: Int, looksLeft: Int) {
            val step = plan[at]
            val target = checkNotNull(step.target)
            val screen = session.screen ?: return look(step) { find(at, looksLeft) }
            // Without opening one first, it only makes sense in the app it was learned in.
            if (screen.app.label != step.app) return giveUp()
            when (val found = Selector.find(target, screen, values)) {
                is Selector.Found -> {
                    found.healed?.let { plan[at] = step.copy(target = it) }
                    val id = session.remember(SeenElement(screen, found.element))
                    propose(at, mapOf("element_id" to id))
                }
                Selector.Unclear -> giveUp()
                Selector.Missing -> when {
                    // Results come over the network.
                    looksLeft > 0 -> later(LOOK_MS) { look(step) { find(at, looksLeft - 1) } }
                    // The app opened where it was left, such as on the page of another stock.
                    !hasPressed && backsLeft > 0 && plan.take(at).any { it.tool == "open_app" } -> goBack(at, step)
                    else -> miss(step, "not found")
                }
            }
        }

        private fun look(step: Step, then: () -> Unit) = submit(session.id, "read_screen", "{}") { reply ->
            if (reply.status != Status.DONE) stop(step, reply)
            else if (session.screen == null) miss(step, "not found")
            else then()
        }

        private fun goBack(at: Int, step: Step) {
            backsLeft--
            submit(session.id, "global_action", """{"action":"back"}""") { reply ->
                if (reply.status != Status.DONE) return@submit stop(step, reply)
                later(LOOK_MS) {
                    submit(session.id, "read_screen", "{}") { seen ->
                        if (seen.status == Status.DONE) return@submit find(at, 0)
                        // That was its first page, so going back has closed the app.
                        backsLeft = 0
                        val app = step.app ?: return@submit stop(step, seen)
                        submit(session.id, "open_app", JSONObject(mapOf("name" to app)).toString()) { opened ->
                            if (opened.status == Status.DONE) look(step) { find(at, MOST_LOOKS) }
                            else stop(step, opened)
                        }
                    }
                }
            }
        }

        private fun stop(step: Step, reply: Reply) = when (reply.code) {
            in Learning.NOT_THE_ROUTE -> {
                done(Replayed.Over(reply.message ?: "That did not work."))
            }
            else -> miss(step, reply.code?.replace('_', ' ') ?: "unknown")
        }

        private fun miss(step: Step, why: String) {
            learning.missed(session, macro, step, why, session.screen)
            done(Replayed.No)
        }

        /** Not the macro's fault, so it stays as it is. */
        private fun giveUp() {
            learning.leftToModel(session)
            done(Replayed.No)
        }
    }

    private companion object {
        const val MOST_LOOKS = 2
        const val LOOK_MS = 700L
        const val MOST_BACK = 4
    }
}
