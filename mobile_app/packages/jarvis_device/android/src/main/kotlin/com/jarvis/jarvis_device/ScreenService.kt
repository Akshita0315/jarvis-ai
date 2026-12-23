package com.jarvis.jarvis_device

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import com.jarvis.jarvis_device.policy.App
import com.jarvis.jarvis_device.policy.Direction
import com.jarvis.jarvis_device.policy.GlobalKey
import com.jarvis.jarvis_device.policy.Screen
import com.jarvis.jarvis_device.policy.ScreenAccess
import com.jarvis.jarvis_device.policy.ScreenElement
import com.jarvis.jarvis_device.policy.ScreenNode
import com.jarvis.jarvis_device.policy.ScreenTree
import com.jarvis.jarvis_device.policy.ToolError

/**
 * Lets JARVIS see and use the screen. It asks Android for no events, so it
 * learns nothing in the background: it only answers [AndroidScreen].
 */
class ScreenService : AccessibilityService() {
    override fun onServiceConnected() {
        current = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) = Unit
    override fun onInterrupt() = Unit

    override fun onDestroy() {
        super.onDestroy()
        if (current === this) current = null
    }

    internal companion object {
        /** Null while the user has not turned it on in Android's settings. */
        var current: ScreenService? = null
            private set
    }
}

internal class AndroidScreen(private val context: Context) : ScreenAccess {
    private val service
        get() = ScreenService.current
            ?: throw ToolError("needs_permission", "Turn on screen control for JARVIS first, in JARVIS setup.")

    private fun root(): AccessibilityNodeInfo? = service.rootInActiveWindow

    override fun currentApp(): App? = root()?.packageName?.toString()?.let(context::appOf)

    override val canRead
        get() = ScreenService.current != null &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    override fun requireReading() {
        service
        if (!canRead) {
            throw ToolError("old_android", "Reading the screen needs Android 14 or newer.")
        }
    }

    override fun tree(): ScreenTree? = service.withEveryView {
        service.clearCache()
        val root = root() ?: return@withEveryView null
        val budget = Budget(MOST_NODES)
        fun node(from: AccessibilityNodeInfo): ScreenNode? {
            if (budget.nodes-- <= 0 || !from.isVisibleToUser) return null
            return ScreenNode(
                describe(from),
                isList = from.isScrollable || from.collectionInfo != null,
                children = (0 until from.childCount).mapNotNull { from.getChild(it)?.let(::node) },
            )
        }
        node(root)?.let { ScreenTree(context.appOf(root.packageName.toString()), root.windowId, it) }
    }

    /** Some apps mark the text inside a row as unimportant, which hides it. */
    private fun <T> ScreenService.withEveryView(look: () -> T): T {
        val before = serviceInfo.flags
        fun use(flags: Int) {
            serviceInfo = serviceInfo.apply { this.flags = flags }
        }
        use(before or AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS)
        try {
            return look()
        } finally {
            use(before)
        }
    }

    override fun read(): Screen {
        requireReading()
        // Without events, Android does not notice that its copy is out of date.
        service.clearCache()
        val root = root() ?: throw ToolError("no_screen", "I cannot see the screen now.")
        val elements = mutableListOf<ScreenElement>()
        collect(root, elements, Budget(MOST_NODES), insideControl = false)
        return Screen(context.appOf(root.packageName.toString()), root.windowId, elements)
    }

    private class Budget(var nodes: Int)

    /** Text inside a control is part of its label, so it is not listed again. */
    private fun collect(
        node: AccessibilityNodeInfo, into: MutableList<ScreenElement>, budget: Budget,
        insideControl: Boolean,
    ) {
        if (budget.nodes-- <= 0 || !node.isVisibleToUser) return
        val element = describe(node)
        if (element.isControl || !insideControl && element.label.isNotBlank()) into += element
        for (index in 0 until node.childCount) {
            node.getChild(index)?.let { collect(it, into, budget, insideControl || element.isControl) }
        }
    }

    private fun describe(node: AccessibilityNodeInfo): ScreenElement {
        val own = node.text?.toString().orEmpty().takeUnless { node.isShowingHintText }.orEmpty()
        val description = node.contentDescription?.toString().orEmpty()
        val hint = node.hintText?.toString().orEmpty()
        val isControl = node.isClickable || node.isEditable
        val label = when {
            node.isEditable -> hint.ifBlank { description }.ifBlank {
                node.labeledBy?.text?.toString().orEmpty()
            }.ifBlank { textInside(node) }
            else -> own.ifBlank { description }.ifBlank { if (isControl) textInside(node) else "" }
        }
        val type = node.className?.toString().orEmpty()
        return ScreenElement(
            kind = when {
                node.isEditable -> "field"
                node.isCheckable -> "switch"
                type.endsWith("Button") -> "button"
                node.isClickable -> "item"
                type.endsWith("ImageView") -> "image"
                else -> "text"
            },
            label = label.trim(),
            // Android already masks passwords; this keeps even their length out.
            value = if (node.isEditable && !node.isPassword) own else "",
            name = node.viewIdResourceName?.substringAfterLast('/').orEmpty(),
            isClickable = node.isClickable && node.isEnabled,
            isEditable = node.isEditable && node.isEnabled,
            isPassword = node.isPassword,
            isChecked = node.isChecked.takeIf { node.isCheckable },
            window = node.windowId,
            handle = node,
        )
    }

    private fun textInside(node: AccessibilityNodeInfo): String {
        val texts = mutableListOf<String>()
        fun visit(child: AccessibilityNodeInfo, depth: Int) {
            if (texts.size >= 8 || depth > 6) return
            (child.text ?: child.contentDescription)?.toString()?.trim()
                ?.takeIf { it.isNotEmpty() }?.let { texts += it }
            for (index in 0 until child.childCount) child.getChild(index)?.let { visit(it, depth + 1) }
        }
        for (index in 0 until node.childCount) node.getChild(index)?.let { visit(it, 0) }
        return texts.joinToString(", ")
    }

    /** Android has no question for this, but it refuses pictures of such windows. */
    override fun isSecure(window: Int, done: (Boolean?) -> Unit) = probe(window, 2, done)

    private fun probe(window: Int, triesLeft: Int, done: (Boolean?) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return done(null)
        service.takeScreenshotOfWindow(
            window, context.mainExecutor,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                    // Only that it was possible matters. The picture is never looked at.
                    screenshot.hardwareBuffer.close()
                    done(false)
                }

                override fun onFailure(error: Int) = when {
                    error == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> done(true)
                    error == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT &&
                        triesLeft > 0 -> {
                        Handler(Looper.getMainLooper()).postDelayed(
                            {
                                try {
                                    probe(window, triesLeft - 1, done)
                                } catch (_: Exception) {
                                    // Screen control was turned off in between.
                                    done(null)
                                }
                            },
                            BETWEEN_PICTURES_MS,
                        )
                        Unit
                    }
                    else -> done(null)
                }
            },
        )
    }

    override fun refresh(element: ScreenElement): ScreenElement? {
        val node = element.handle as? AccessibilityNodeInfo ?: return null
        return if (node.refresh() && node.isVisibleToUser) describe(node) else null
    }

    override fun tap(element: ScreenElement) =
        (element.handle as AccessibilityNodeInfo).performAction(AccessibilityNodeInfo.ACTION_CLICK)

    override fun type(element: ScreenElement, text: String) =
        (element.handle as AccessibilityNodeInfo).performAction(
            AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            },
        )

    override fun search(element: ScreenElement) =
        (element.handle as AccessibilityNodeInfo).performAction(AccessibilityAction.ACTION_IME_ENTER.id)

    /** Hashes only: enough to tell whether something moved, and nothing to read. */
    override fun layout(): Any? {
        if (!canRead) return null
        service.clearCache()
        val seen = mutableListOf<Int>()
        val budget = Budget(MOST_NODES)
        val area = Rect()
        // Clocks and counters change by themselves.
        fun words(text: CharSequence?) = text?.filterNot(Char::isDigit)?.toString()
        fun visit(node: AccessibilityNodeInfo) {
            if (budget.nodes-- <= 0 || !node.isVisibleToUser) return
            node.getBoundsInScreen(area)
            seen += listOf(
                node.viewIdResourceName, words(node.text), words(node.contentDescription),
                area.left, area.top,
            ).hashCode()
            for (index in 0 until node.childCount) node.getChild(index)?.let(::visit)
        }
        visit(root() ?: return null)
        return seen
    }

    /**
     * Up and down, this is a swipe like the user's own. Android's scroll action
     * is not enough: some apps, such as Instagram, accept it and do not move.
     * Sideways it stays with that action, because a swipe over a list entry can
     * delete or archive it.
     */
    override fun scroll(direction: Direction, done: (Boolean) -> Unit) {
        val canSwipe = service.serviceInfo.capabilities and
            AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES != 0
        val isUpright = direction == Direction.UP || direction == Direction.DOWN
        if (!isUpright || !canSwipe) return done(scrollByAction(direction))

        val window = Rect().also { (root() ?: return done(false)).getBoundsInScreen(it) }
        // The keyboard or a bar can cover the rest of the window.
        val area = scrollables().firstOrNull()?.let { node -> Rect().also(node::getBoundsInScreen) }
            ?.takeIf { it.intersect(window) && it.height() > window.height() / 3 } ?: window
        val low = area.top + area.height() * 0.72f
        val high = area.top + area.height() * 0.27f
        val x = area.exactCenterX()
        val finger = Path().apply {
            moveTo(x, if (direction == Direction.DOWN) low else high)
            lineTo(x, if (direction == Direction.DOWN) high else low)
        }
        val swipe = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(finger, 0, SWIPE_MS)).build()
        val result = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gesture: GestureDescription?) = done(true)
            // The user touched the screen meanwhile.
            override fun onCancelled(gesture: GestureDescription?) = done(false)
        }
        if (!service.dispatchGesture(swipe, result, null)) done(false)
    }

    /** What can be scrolled, the largest first. */
    private fun scrollables(): List<AccessibilityNodeInfo> {
        val found = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()
        val budget = Budget(MOST_NODES)
        fun visit(node: AccessibilityNodeInfo) {
            if (budget.nodes-- <= 0 || !node.isVisibleToUser) return
            if (node.isScrollable) {
                val area = Rect().also(node::getBoundsInScreen)
                found += area.width() * area.height() to node
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let(::visit)
        }
        root()?.let(::visit)
        return found.sortedByDescending { it.first }.map { it.second }
    }

    private fun scrollByAction(direction: Direction): Boolean {
        val exact = when (direction) {
            Direction.UP -> AccessibilityAction.ACTION_SCROLL_UP
            Direction.DOWN -> AccessibilityAction.ACTION_SCROLL_DOWN
            Direction.LEFT -> AccessibilityAction.ACTION_SCROLL_LEFT
            Direction.RIGHT -> AccessibilityAction.ACTION_SCROLL_RIGHT
        }
        val general = when (direction) {
            Direction.UP, Direction.LEFT -> AccessibilityAction.ACTION_SCROLL_BACKWARD
            Direction.DOWN, Direction.RIGHT -> AccessibilityAction.ACTION_SCROLL_FORWARD
        }
        return scrollables().any { node ->
            val action = listOf(exact, general).firstOrNull { it in node.actionList }
            action != null && node.performAction(action.id)
        }
    }

    override fun takeScreenshot() =
        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT)

    override fun press(key: GlobalKey) = service.performGlobalAction(
        when (key) {
            GlobalKey.BACK -> AccessibilityService.GLOBAL_ACTION_BACK
            GlobalKey.HOME -> AccessibilityService.GLOBAL_ACTION_HOME
            GlobalKey.RECENTS -> AccessibilityService.GLOBAL_ACTION_RECENTS
            GlobalKey.NOTIFICATIONS -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            GlobalKey.QUICK_SETTINGS -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            GlobalKey.LOCK_SCREEN -> AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
        },
    )

    private companion object {
        const val MOST_NODES = 3000
        const val BETWEEN_PICTURES_MS = 400L

        /** Slow enough that a list does not fly past what was not seen yet. */
        const val SWIPE_MS = 400L
    }
}
