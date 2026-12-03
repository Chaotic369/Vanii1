package com.vani.app.executor

import com.vani.app.data.Step
import com.vani.app.data.StepType
import com.vani.app.data.Target

data class Bounds(val l: Int, val t: Int, val r: Int, val b: Int) {
    val cx get() = (l + r) / 2
    val cy get() = (t + b) / 2
}

/** Abstraction over AccessibilityNodeInfo so the executor can be tested with a fake tree. */
interface UiNode {
    val viewId: String?
    val text: String?
    val contentDesc: String?
    val bounds: Bounds
    val editable: Boolean
    val password: Boolean
    val scrollable: Boolean
    val children: List<UiNode>
    fun click(): Boolean
    fun longClick(): Boolean
    fun setText(value: String): Boolean
    fun scroll(forward: Boolean): Boolean
    /** Fires the keyboard's Enter/Search action on this field (Android 11+). */
    fun imeEnter(): Boolean = false
}

interface ScreenDriver {
    suspend fun root(): UiNode?
    suspend fun currentPackage(): String?
    suspend fun screenSize(): Pair<Int, Int>
    suspend fun tapAt(x: Int, y: Int): Boolean
        suspend fun longPressAt(x: Int, y: Int): Boolean
        suspend fun holdAt(x: Int, y: Int, durationMs: Long = 700): Boolean = longPressAt(x, y)
        suspend fun swipe(direction: String): Boolean
        suspend fun back(): Boolean
        suspend fun launch(packageName: String): Boolean
        suspend fun pause(ms: Long)
        /** Returns a compact text snapshot of the current UI hierarchy for AI inspection. */
        suspend fun snapshot(): String = root()?.walk()?.take(80)?.mapNotNull { n ->
            val label = n.text?.takeIf { it.isNotBlank() } ?: n.contentDesc?.takeIf { it.isNotBlank() } ?: n.viewId?.substringAfter(":id/")
            label?.let { "[${if (n.editable) "input" else "node"}] $it (${n.bounds.cx},${n.bounds.cy})" }
        }?.joinToString("\n")?.take(2500).orEmpty()
        /** Presses Enter/Search: IME action on the focused field, then a search/go button, then a tap near the keyboard's action key. */
        suspend fun submit(): Boolean = false
        suspend fun openUrl(url: String, packageName: String? = null): Boolean = false
        suspend fun webSearch(query: String, packageName: String? = null): Boolean = false
        /** Screenshot + OCR lookup of visible text; returns its centre in screen pixels, or null. */
        suspend fun ocrFind(label: String): Pair<Int, Int>? = null
    }

fun UiNode.walk(): Sequence<UiNode> = sequence { yield(this@walk); for (c in children) yieldAll(c.walk()) }

fun UiNode.signature(): Int = walk().fold(17) { h, n -> 31 * h + (n.text ?: "").hashCode() + 7 * (n.viewId ?: "").hashCode() + n.bounds.hashCode() }

data class Match(val node: UiNode?, val x: Int, val y: Int, val how: String)

object NodeFinder {
    /** viewId -> text -> contentDescription -> relative position. */
    fun find(root: UiNode, t: Target, screen: Pair<Int, Int>): Match? {
        val all = root.walk().toList()
        t.viewId?.takeIf { it.isNotBlank() }?.let { id ->
            val short = id.substringAfter(":id/")
            all.firstOrNull { it.viewId == id } ?: all.firstOrNull { n -> n.viewId?.endsWith(":id/$short") == true }
        }?.let { return Match(it, it.bounds.cx, it.bounds.cy, "view id") }
        t.text?.takeIf { it.isNotBlank() }?.let { s ->
            (all.firstOrNull { it.text.equals(s, true) } ?: all.firstOrNull { it.text?.contains(s, true) == true })
        }?.let { return Match(it, it.bounds.cx, it.bounds.cy, "text") }
        t.contentDesc?.takeIf { it.isNotBlank() }?.let { s ->
            (all.firstOrNull { it.contentDesc.equals(s, true) } ?: all.firstOrNull { it.contentDesc?.contains(s, true) == true })
        }?.let { return Match(it, it.bounds.cx, it.bounds.cy, "description") }
        if (t.relX != null && t.relY != null) {
            val x = (t.relX * screen.first).toInt(); val y = (t.relY * screen.second).toInt()
            return Match(all.filter { it.bounds.l <= x && x <= it.bounds.r && it.bounds.t <= y && y <= it.bounds.b && it.children.isEmpty() }
                .minByOrNull { (it.bounds.r - it.bounds.l) * (it.bounds.b - it.bounds.t) }, x, y, "position")
        }
        return null
    }
}

sealed interface StepEvent {
    data class Started(val index: Int, val step: Step, val label: String) : StepEvent
    data class Done(val index: Int, val note: String) : StepEvent
    data class Failed(val index: Int, val message: String) : StepEvent
    data object Finished : StepEvent
}

fun describeStep(s: Step): String = when (s.type) {
    StepType.LAUNCH -> "Launch ${s.value}"
    StepType.TAP -> "Tap ${s.target?.describe()}"
    StepType.LONG_PRESS -> "Long-press ${s.target?.describe()}"
    StepType.HOLD -> "Hold ${s.target?.describe()} (${s.holdMs} ms)"
    // never echo text into the log: it may be a secret
    StepType.SET_TEXT -> "Type text into ${s.target?.describe()} (${s.value?.length ?: 0} chars)"
    StepType.SCROLL -> "Scroll ${s.value}"
    StepType.SWIPE -> "Swipe ${s.value}"
    StepType.BACK -> "Press Back"
    StepType.WAIT -> "Wait ${s.value} ms"
    StepType.WAIT_UNTIL -> "Wait until \"${s.value}\""
    StepType.IF_PRESENT -> "If present \"${s.value}\""
    StepType.ON_ERROR -> "On error -> ${s.value}"
    StepType.AI_STEP -> "AI step: \"${s.value}\""
    StepType.SUBMIT -> "Press Enter / Search"
    StepType.OPEN_URL -> "Open ${s.value}"
    StepType.WEB_SEARCH -> "Search the web for \"${s.value}\""
}
