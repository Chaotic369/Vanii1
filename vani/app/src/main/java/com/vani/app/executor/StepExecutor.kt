package com.vani.app.executor

import com.vani.app.data.InputTemplate
import com.vani.app.data.Step
import com.vani.app.data.StepType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.system.measureTimeMillis

class StepFailure(message: String) : Exception(message)

/** Runs steps through a [ScreenDriver]. Cancelling the calling coroutine aborts immediately (Stop button). */
class StepExecutor(
    private val driver: ScreenDriver,
    private val pollMs: Long = 250,
    private val aiStepRunner: (suspend (goal: String, screenSnapshot: String) -> Boolean)? = null,
) {

    /** @return null on success, otherwise the failure message. */
    suspend fun run(steps: List<Step>, inputs: Map<String, String>, onEvent: (StepEvent) -> Unit = {}): String? {
        val vars = inputs.toMutableMap()
        val missing = InputTemplate.missing(steps, vars)
        if (missing.isNotEmpty()) return "Missing inputs: ${missing.joinToString()}"
        var skipNextOnFalse = false
        var errorPolicy = "abort"
        var idx = 0
        while (idx < steps.size) {
            currentCoroutineContext().ensureActive()
            val raw = steps[idx]
            if (skipNextOnFalse) {
                skipNextOnFalse = false
                idx++
                continue
            }
            val step = InputTemplate.apply(raw, vars)
            onEvent(StepEvent.Started(idx, step, describeStep(step)))
            try {
                val note = runStep(step, vars) { nextSkip -> skipNextOnFalse = nextSkip } { policy -> errorPolicy = policy }
                onEvent(StepEvent.Done(idx, note))
            } catch (e: CancellationException) {
                throw e
            } catch (e: StepFailure) {
                onEvent(StepEvent.Failed(idx, e.message ?: "Step failed"))
                if (errorPolicy == "continue" || errorPolicy == "skip_next") {
                    if (errorPolicy == "skip_next") skipNextOnFalse = true
                    idx++
                    continue
                }
                onEvent(StepEvent.Finished)
                return "Step ${idx + 1} (${step.type.label}) failed: ${e.message}"
            }
            idx++
        }
        onEvent(StepEvent.Finished)
        return null
    }

    /** Runs one step with retries and self-healing fallback; used by the per-step Test button. */
        suspend fun runStep(step: Step): String {
            var last = "unknown error"
            repeat(step.retries.coerceAtLeast(0) + 1) { attempt ->
                currentCoroutineContext().ensureActive()
                try { return attemptStep(step) } catch (e: StepFailure) { last = e.message ?: last }
                if (attempt < step.retries) driver.pause(400)
            }
            // Self-healing attempt: if targeting a missing node, search by label across all screen text
            val t = step.target
            val label = t?.text?.takeIf { it.isNotBlank() } ?: t?.contentDesc?.takeIf { it.isNotBlank() }
            if (label != null) {
                val root = driver.root()
                val match = root?.walk()?.firstOrNull { n ->
                    (n.text?.contains(label, true) == true) || (n.contentDesc?.contains(label, true) == true)
                }
                if (match != null) {
                    val ok = when (step.type) {
                        StepType.TAP -> match.click() || driver.tapAt(match.bounds.cx, match.bounds.cy)
                        StepType.LONG_PRESS -> match.longClick() || driver.longPressAt(match.bounds.cx, match.bounds.cy)
                        else -> false
                    }
                    if (ok) return "${step.type.label} via self-healing fallback"
                }
            }
            throw StepFailure(last)
        },
            onSetErrorPolicy: (String) -> Unit = {},
        ): String {
            var last = "unknown error"
            repeat(step.retries.coerceAtLeast(0) + 1) { attempt ->
                currentCoroutineContext().ensureActive()
                try { return attemptStep(step, vars, onSetSkipNext, onSetErrorPolicy) } catch (e: StepFailure) { last = e.message ?: last }
                if (attempt < step.retries) driver.pause(400)
            }
            throw StepFailure(last)
        }

        private suspend fun settleWait(maxMs: Long = 1200) {
            var prev = driver.root()?.signature()
            var stable = 0L
            var elapsed = 0L
            while (elapsed < maxMs) {
                currentCoroutineContext().ensureActive()
                driver.pause(pollMs)
                elapsed += pollMs
                val cur = driver.root()?.signature()
                if (cur == prev) {
                    stable += pollMs
                    if (stable >= 500) return
                } else {
                    stable = 0L
                    prev = cur
                }
            }
        }

        private suspend fun attemptStep(
            step: Step,
            vars: MutableMap<String, String>,
            onSetSkipNext: (Boolean) -> Unit,
            onSetErrorPolicy: (String) -> Unit,
        ): String = when (step.type) {
            StepType.LAUNCH -> {
                val pkg = step.value ?: throw StepFailure("No package given")
                if (!driver.launch(pkg)) throw StepFailure("Could not launch $pkg (not installed or has no launcher activity)")
                waitFor(step.timeoutMs) { driver.currentPackage() == pkg } ?: throw StepFailure("$pkg did not come to the foreground within ${step.timeoutMs} ms")
                settleWait()
                "Opened $pkg"
            }
            StepType.TAP, StepType.LONG_PRESS, StepType.HOLD -> {
                val m = locate(step)
                val before = driver.root()?.signature()
                val pkgBefore = driver.currentPackage()
                val ok = when (step.type) {
                    StepType.TAP -> (m.node?.takeIf { it.bounds.r > it.bounds.l }?.click() ?: false) || driver.tapAt(m.x, m.y)
                    StepType.LONG_PRESS -> (m.node?.longClick() ?: false) || driver.longPressAt(m.x, m.y)
                    StepType.HOLD -> driver.holdAt(m.x, m.y, step.holdMs.coerceIn(200, 10_000)) || (m.node?.longClick() ?: false)
                    else -> false
                }
                if (!ok) throw StepFailure("The system rejected the ${step.type.label.lowercase()} at (${m.x}, ${m.y})")
                val changed = waitFor(minOf(step.timeoutMs, 2500)) { driver.root()?.signature() != before || driver.currentPackage() != pkgBefore }
                if (changed == null) throw StepFailure("${step.type.label} on ${step.target?.describe()} had no visible effect")
                settleWait()
                "${step.type.label} via ${m.how}"
            }
        StepType.SUBMIT -> {
            val before = driver.root()?.signature(); val pkgBefore = driver.currentPackage()
            if (!driver.submit()) throw StepFailure("Could not press Enter/Search (no focused field or search button found)")
            waitFor(minOf(step.timeoutMs, 2500)) { driver.root()?.signature() != before || driver.currentPackage() != pkgBefore }
                ?: throw StepFailure("Enter/Search had no visible effect")
            "Pressed Enter/Search"
        }
        StepType.OPEN_URL -> {
            val url = step.value?.takeIf { it.isNotBlank() } ?: throw StepFailure("Open URL needs an address")
            if (!driver.openUrl(url)) throw StepFailure("No app could open $url")
            driver.pause(600); "Opened $url"
        }
        StepType.WEB_SEARCH -> {
            val q = step.value?.takeIf { it.isNotBlank() } ?: throw StepFailure("Web search needs a query")
            if (!driver.webSearch(q)) throw StepFailure("No browser could run the search")
            driver.pause(600); "Searched the web"
        }
        StepType.SET_TEXT -> {
                    val value = step.value ?: ""
                    // Re-find, set and verify on every poll: the field may still be animating in or be replaced right after a tap (e.g. WhatsApp search).
                    val ok = waitFor(maxOf(step.timeoutMs, 4000)) {
                        val root = driver.root() ?: return@waitFor null
                        val m = step.target?.let { NodeFinder.find(root, it, driver.screenSize()) }
                        val n = m?.node?.takeIf { it.editable } ?: root.walk().firstOrNull { it.editable && it.password.not() }
                            ?: return@waitFor null
                        if (n.password) throw StepFailure("Refusing to set text in a password field")
                        if (!n.setText(value)) return@waitFor null
                        driver.pause(250)
                        // verify without ever logging the text
                        if (value.isEmpty() || driver.root()?.walk()?.any { it.editable && it.text?.contains(value) == true } == true) true else null
                    } ?: throw StepFailure("Text was not accepted by the field")
                    "Text set (${value.length} chars)"
                }
        StepType.SCROLL -> {
            val dir = step.value ?: "down"
            val root = driver.root() ?: throw StepFailure("No window content available")
            val sc = root.walk().filter { it.scrollable }.firstOrNull()
            val before = root.signature()
            val swipeDir = when (dir) { "down" -> "up"; "up" -> "down"; "left" -> "right"; else -> "left" }
                        // node scroll first; if the node refuses (nothing to scroll, WebView without scrollable node) fall back to a swipe gesture
                        val ok = (sc?.scroll(dir == "down" || dir == "right") ?: false) || driver.swipe(swipeDir)
                        if (!ok) throw StepFailure("Nothing could be scrolled $dir")
                        val moved = waitFor(1500) { driver.root()?.signature() != before }
                        // reaching the end of the page is not an error
                        if (moved == null) "Scrolled $dir (no change, end of page?)" else "Scrolled $dir"
        }
        StepType.SWIPE -> {
            val before = driver.root()?.signature()
            if (!driver.swipe(step.value ?: "up")) throw StepFailure("Swipe gesture was rejected")
            waitFor(1500) { driver.root()?.signature() != before } ?: throw StepFailure("Swipe had no visible effect")
            "Swiped ${step.value}"
        }
        StepType.BACK -> {
            val before = driver.root()?.signature(); val pkg = driver.currentPackage()
            if (!driver.back()) throw StepFailure("Back was rejected")
            waitFor(1500) { driver.root()?.signature() != before || driver.currentPackage() != pkg } ?: throw StepFailure("Back had no visible effect")
            "Back"
        }
        StepType.WAIT -> {
                    val ms = step.value?.toLongOrNull() ?: throw StepFailure("Wait needs a number of milliseconds")
                    driver.pause(ms.coerceIn(0, 60_000)); "Waited $ms ms"
                }
                StepType.WAIT_UNTIL -> {
                    val cond = step.value?.trim().orEmpty()
                    if (cond.isEmpty()) throw StepFailure("WAIT_UNTIL needs a condition or text")
                    if (cond.equals("settled", true)) {
                        settleWait(step.timeoutMs.coerceIn(500, 30_000))
                        "UI settled"
                    } else {
                        val found = waitFor(step.timeoutMs.coerceIn(500, 30_000)) {
                            val root = driver.root() ?: return@waitFor null
                            val matched = root.walk().any { n ->
                                (n.text?.contains(cond, true) == true) || (n.contentDesc?.contains(cond, true) == true)
                            }
                            if (matched) true else null
                        }
                        if (found == null) throw StepFailure("Timed out waiting for \"$cond\" within ${step.timeoutMs} ms")
                        vars["last_matched"] = cond
                        "Found \"$cond\""
                    }
                }
                StepType.IF_PRESENT -> {
                    val query = step.value?.trim().orEmpty()
                    val root = driver.root()
                    val present = query.isNotEmpty() && root != null && root.walk().any { n ->
                        (n.text?.contains(query, true) == true) || (n.contentDesc?.contains(query, true) == true)
                    }
                    if (!present && step.elseAction.equals("skip_next", true)) {
                        onSetSkipNext(true)
                    }
                    "Condition \"$query\" -> $present"
                }
                StepType.ON_ERROR -> {
                    val mode = step.value?.trim()?.lowercase() ?: "abort"
                    if (mode !in setOf("abort", "continue", "skip_next")) throw StepFailure("ON_ERROR mode must be abort, continue, or skip_next")
                    onSetErrorPolicy(mode)
                    "Error policy: $mode"
                }
                StepType.AI_STEP -> {
                    val goal = step.value?.trim()?.takeIf { it.isNotEmpty() } ?: throw StepFailure("AI_STEP needs a goal")
                    val runner = aiStepRunner ?: throw StepFailure("AI_STEP unavailable in this context")
                    val snap = driver.snapshot()
                    val ok = runner(goal, snap)
                    if (!ok) throw StepFailure("AI_STEP failed for goal: $goal")
                    settleWait()
                    "AI_STEP completed: $goal"
                }
            }

    private suspend fun locate(step: Step): Match {
        val t = step.target ?: throw StepFailure("This step has no target")
        waitFor(step.timeoutMs) {
            val root = driver.root() ?: return@waitFor null
            NodeFinder.find(root, t, driver.screenSize())
        }?.let { return it }
        // Last resort: the text may be drawn without an accessibility node (canvas, game, web view). Read it off a screenshot.
        val label = t.text?.takeIf { it.isNotBlank() } ?: t.contentDesc?.takeIf { it.isNotBlank() }
        if (label != null) driver.ocrFind(label)?.let { (x, y) -> return Match(null, x, y, "on-screen text (OCR)") }
        throw StepFailure("Could not find ${t.describe()} within ${step.timeoutMs} ms")
    }

    /** Polls [check] until it returns a non-null/true value or the timeout passes. */
    private suspend fun <T : Any> waitFor(timeoutMs: Long, check: suspend () -> T?): T? {
        var waited = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val r = check()
            if (r != null && r != false) return r
            if (waited >= timeoutMs) return null
            driver.pause(pollMs); waited += pollMs
        }
    }
}
