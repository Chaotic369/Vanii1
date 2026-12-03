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
class StepExecutor(private val driver: ScreenDriver, private val pollMs: Long = 250) {

    /** @return null on success, otherwise the failure message. */
    suspend fun run(steps: List<Step>, inputs: Map<String, String>, onEvent: (StepEvent) -> Unit = {}): String? {
        val missing = InputTemplate.missing(steps, inputs)
        if (missing.isNotEmpty()) return "Missing inputs: ${missing.joinToString()}"
        steps.forEachIndexed { i, raw ->
            currentCoroutineContext().ensureActive()
            val step = InputTemplate.apply(raw, inputs)
            onEvent(StepEvent.Started(i, step, describeStep(step)))
            try {
                val note = runStep(step)
                onEvent(StepEvent.Done(i, note))
            } catch (e: CancellationException) {
                throw e
            } catch (e: StepFailure) {
                onEvent(StepEvent.Failed(i, e.message ?: "Step failed"))
                onEvent(StepEvent.Finished)
                return "Step ${i + 1} (${step.type.label}) failed: ${e.message}"
            }
        }
        onEvent(StepEvent.Finished)
        return null
    }

    /** Runs one step with retries; used by the per-step Test button. */
    suspend fun runStep(step: Step): String {
        var last = "unknown error"
        repeat(step.retries.coerceAtLeast(0) + 1) { attempt ->
            currentCoroutineContext().ensureActive()
            try { return attemptStep(step) } catch (e: StepFailure) { last = e.message ?: last }
            if (attempt < step.retries) driver.pause(400)
        }
        throw StepFailure(last)
    }

    private suspend fun attemptStep(step: Step): String = when (step.type) {
        StepType.LAUNCH -> {
            val pkg = step.value ?: throw StepFailure("No package given")
            if (!driver.launch(pkg)) throw StepFailure("Could not launch $pkg (not installed or has no launcher activity)")
            waitFor(step.timeoutMs) { driver.currentPackage() == pkg } ?: throw StepFailure("$pkg did not come to the foreground within ${step.timeoutMs} ms")
            "Opened $pkg"
        }
        StepType.TAP, StepType.LONG_PRESS -> {
            val m = locate(step)
            val before = driver.root()?.signature()
            val pkgBefore = driver.currentPackage()
            val ok = if (step.type == StepType.TAP) (m.node?.takeIf { it.bounds.r > it.bounds.l }?.click() ?: false) || driver.tapAt(m.x, m.y)
            else (m.node?.longClick() ?: false) || driver.longPressAt(m.x, m.y)
            if (!ok) throw StepFailure("The system rejected the ${step.type.label.lowercase()} at (${m.x}, ${m.y})")
            val changed = waitFor(minOf(step.timeoutMs, 2500)) { driver.root()?.signature() != before || driver.currentPackage() != pkgBefore }
            if (changed == null) throw StepFailure("${step.type.label} on ${step.target?.describe()} had no visible effect")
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
