package com.vani.app.executor

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.vani.app.VaniApp
import kotlinx.coroutines.*
import kotlin.coroutines.resume

/** Wraps AccessibilityNodeInfo as UiNode. Children are read lazily. */
class RealNode(private val n: AccessibilityNodeInfo, private val ctx: Context? = null) : UiNode {
    override val viewId get() = n.viewIdResourceName
    override val text get() = n.text?.toString()
    override val contentDesc get() = n.contentDescription?.toString()
    override val bounds: Bounds get() { val r = Rect(); n.getBoundsInScreen(r); return Bounds(r.left, r.top, r.right, r.bottom) }
    override val editable get() = n.isEditable
    override val password get() = n.isPassword
    override val scrollable get() = n.isScrollable
    override val children: List<UiNode> get() = (0 until n.childCount).mapNotNull { n.getChild(it)?.let { c -> RealNode(c, ctx) } }
    private fun clickableAncestor(): AccessibilityNodeInfo? { var c: AccessibilityNodeInfo? = n; while (c != null && !c.isClickable) c = c.parent; return c }
    override fun click() = clickableAncestor()?.performAction(AccessibilityNodeInfo.ACTION_CLICK) ?: false
    override fun longClick() = n.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
    override fun setText(value: String): Boolean {
        n.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        n.performAction(AccessibilityNodeInfo.ACTION_CLICK) // some fields (browser address bars) only accept text once tapped into
        val b = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
        if (n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)) return true
        // Fallback: clipboard paste, for fields that refuse ACTION_SET_TEXT.
        val c = ctx ?: return false
        if (!ClipboardPaste.copy(c, value)) return false
        n.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, n.text?.length ?: 0)
        })
        return n.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }
    override fun imeEnter(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    override fun scroll(forward: Boolean) = n.performAction(if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
}

class VaniAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile var instance: VaniAccessibilityService? = null
        val connected get() = instance != null
    }
    private var lastDown = 0L
    private var lastUpDownCombo = 0L
    @Volatile var recorder: ((AccessibilityEvent) -> Unit)? = null

    override fun onServiceConnected() { instance = this; VaniApp.get(this).overlay.attach(this) }
    override fun onUnbind(intent: Intent?): Boolean { instance = null; VaniApp.get(this).overlay.detach(); return super.onUnbind(intent) }
    override fun onInterrupt() {}
    override fun onAccessibilityEvent(e: AccessibilityEvent) { recorder?.invoke(e) }

    /** Volume-key triggers. Power button cannot be observed by any third-party app. */
    override fun onKeyEvent(ev: KeyEvent): Boolean {
        if (ev.action != KeyEvent.ACTION_DOWN) return false
        val app = VaniApp.get(this); val p = app.latestPrefs
        val now = System.currentTimeMillis()
        if (ev.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && p.volumeDoubleDown) {
            if (now - lastDown < 450) { lastDown = 0; app.controller.startListening("Volume Down ×2"); return true }
            lastDown = now
        }
        if (p.volumeUpDown && (ev.keyCode == KeyEvent.KEYCODE_VOLUME_UP || ev.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if (now - lastUpDownCombo < 350 && ev.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) { lastUpDownCombo = 0; app.controller.startListening("Volume Up + Down"); return true }
            if (ev.keyCode == KeyEvent.KEYCODE_VOLUME_UP) lastUpDownCombo = now
        }
        return false
    }

    fun driver(): ScreenDriver = object : ScreenDriver {
        // Never drive Vani's own window: text and taps meant for another app must not land in Vani's own UI.
                override suspend fun root(): UiNode? = rootInActiveWindow?.takeIf { it.packageName?.toString() != packageName }?.let { RealNode(it, this@VaniAccessibilityService) }
        override suspend fun currentPackage(): String? = rootInActiveWindow?.packageName?.toString()
        override suspend fun screenSize(): Pair<Int, Int> = resources.displayMetrics.let { it.widthPixels to it.heightPixels }
        override suspend fun tapAt(x: Int, y: Int) = gesture(Path().apply { moveTo(x.toFloat(), y.toFloat()) }, 60)
                override suspend fun longPressAt(x: Int, y: Int) = gesture(Path().apply { moveTo(x.toFloat(), y.toFloat()) }, 700)
                override suspend fun holdAt(x: Int, y: Int, durationMs: Long) = gesture(Path().apply { moveTo(x.toFloat(), y.toFloat()) }, durationMs.coerceIn(200, 10_000))
        override suspend fun swipe(direction: String): Boolean {
            val (w, h) = screenSize(); val p = Path()
            when (direction) {
                "up" -> { p.moveTo(w / 2f, h * .75f); p.lineTo(w / 2f, h * .25f) }
                "down" -> { p.moveTo(w / 2f, h * .25f); p.lineTo(w / 2f, h * .75f) }
                "left" -> { p.moveTo(w * .8f, h / 2f); p.lineTo(w * .2f, h / 2f) }
                else -> { p.moveTo(w * .2f, h / 2f); p.lineTo(w * .8f, h / 2f) }
            }
            return gesture(p, 300)
        }
        override suspend fun back() = performGlobalAction(GLOBAL_ACTION_BACK)
        override suspend fun launch(packageName: String): Boolean {
            val i = packageManager.getLaunchIntentForPackage(packageName) ?: return false
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            return runCatching { startActivity(i); true }.getOrDefault(false)
        }
        override suspend fun pause(ms: Long) = delay(ms)

        override suspend fun submit(): Boolean {
            val root = rootInActiveWindow ?: return tapKeyboardAction()
            // 1) the keyboard's own Enter/Search action on the focused field
            val field = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (field != null && RealNode(field, this@VaniAccessibilityService).imeEnter()) return true
            // 2) an on-screen Search / Go button
            val labels = listOf("Search", "Go", "Done")
            for (l in labels) {
                val hit = root.findAccessibilityNodeInfosByText(l)?.firstOrNull { (it.isClickable || it.parent?.isClickable == true) && (it.text?.toString().equals(l, true) || it.contentDescription?.toString().equals(l, true)) }
                if (hit != null && RealNode(hit, this@VaniAccessibilityService).click()) return true
            }
            // 3) last resort: tap where the keyboard's action key normally sits
            return tapKeyboardAction()
        }
        override suspend fun openUrl(url: String, packageName: String?) = IntentBypass.openUrl(this@VaniAccessibilityService, url, packageName)
        override suspend fun webSearch(query: String, packageName: String?) = IntentBypass.searchWeb(this@VaniAccessibilityService, query, packageName)
        override suspend fun ocrFind(label: String) = ScreenOcr.find(this@VaniAccessibilityService, label)

        private suspend fun tapKeyboardAction(): Boolean {
            val (w, h) = screenSize()
            return tapAt((w * 0.91f).toInt(), (h * 0.95f).toInt())
        }
    }

    private suspend fun gesture(path: Path, durMs: Long): Boolean = suspendCancellableCoroutine { c ->
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, durMs)).build()
        val ok = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { if (c.isActive) c.resume(true) }
            override fun onCancelled(d: GestureDescription?) { if (c.isActive) c.resume(false) }
        }, null)
        if (!ok && c.isActive) c.resume(false)
    }
}
