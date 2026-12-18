package studio.folio.tablet

import android.accessibilityservice.AccessibilityServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.transport.Endpoint
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The tablet half of the live two-device demonstration. It runs only on an emulator and only when the Mac half
 * (app-desktop LiveDeviceTest, started by scripts/check-live-sync.sh) passes an invitation as `-e liveInvite`.
 * It drives the real MainActivity: pairing through the app's own Local sync dialog, typing into the real editor
 * and drawing with stylus events on the real page, so the app's own save and sync code runs.
 *
 * Every observation is one logcat line under the tag FolioLive: `EVENT|device wall clock ms|detail`.
 * The Mac answers a `WAIT|t|step` line by creating cache/live/<step> through `run-as`.
 * Only synthetic notes are used; the library on the disposable emulator starts empty.
 */
class LiveDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val args: Bundle = InstrumentationRegistry.getArguments()
    private val context = instrumentation.targetContext
    private val control = File(context.cacheDir, "live")

    private fun log(event: String, detail: String = "") { Log.i(TAG, "$event|${System.currentTimeMillis()}|$detail") }

    private fun emulator(): Boolean {
        val qemu = runCatching {
            Runtime.getRuntime().exec(arrayOf("getprop", "ro.kernel.qemu")).inputStream.bufferedReader().readText().trim()
        }.getOrDefault("")
        return qemu == "1" || (qemu.isEmpty() && (Build.FINGERPRINT.contains("emu") || Build.FINGERPRINT.startsWith("generic")))
    }

    private fun guard() {
        assumeTrue("Runs only on an emulator", emulator())
        assumeTrue("Needs -e liveInvite from the Mac half", args.getString("liveInvite") != null || args.getString("liveStep") == "restart")
    }

    /** Waits for the Mac to create cache/live/[step]. */
    private fun await(step: String, timeout: Long = 180_000) {
        log("WAIT", step)
        val until = SystemClock.uptimeMillis() + timeout
        val file = File(control, step)
        while (!file.exists()) {
            check(SystemClock.uptimeMillis() < until) { "The Mac did not answer $step" }
            SystemClock.sleep(10)
        }
    }

    private fun <T> until(what: String, timeout: Long = 60_000, every: Long = 10, probe: () -> T?): T {
        val end = SystemClock.uptimeMillis() + timeout
        while (true) {
            probe()?.let { return it }
            if (SystemClock.uptimeMillis() > end) { log("TIMEOUT", what); fail("Timed out: $what") }
            SystemClock.sleep(every)
        }
    }

    // Accessibility ------------------------------------------------------------------------

    private val automation by lazy {
        instrumentation.uiAutomation.also { a ->
            a.serviceInfo = a.serviceInfo.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                    AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            }
        }
    }
    private fun nodes(): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null) return
            out += n
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        val roots = automation.windows.mapNotNull { it.root }.ifEmpty { listOfNotNull(automation.rootInActiveWindow) }
        roots.forEach(::walk)
        return out
    }
    private fun node(what: String, timeout: Long = 20_000, test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo =
        until(what, timeout, 50) { nodes().firstOrNull(test) }
    private fun AccessibilityNodeInfo.label() = (text ?: contentDescription)?.toString().orEmpty()
    private fun click(n: AccessibilityNodeInfo) {
        var target: AccessibilityNodeInfo? = n
        while (target != null && !target.isClickable) target = target.parent
        assertTrue("Click on ${n.label()}", requireNotNull(target).performAction(AccessibilityNodeInfo.ACTION_CLICK))
        instrumentation.waitForIdleSync()
    }

    // The app ------------------------------------------------------------------------------

    private class Shown(val text: String, val caret: Int, val editor: Int, val doc: String, val focused: Boolean)
    private lateinit var scenario: ActivityScenario<MainActivity>
    private fun <T> main(task: (MainActivity) -> T): T {
        var value: Result<T>? = null
        scenario.onActivity { a -> value = runCatching { task(a) } }
        return value!!.getOrThrow()
    }
    private fun shown(): Shown? = main { a ->
        a.editor?.let { e -> Shown(e.text.toString(), e.selectionEnd, System.identityHashCode(e), a.doc.id, e.hasFocus()) }
    }
    private fun label(): String = main { a -> a.services.syncLabel() ?: "unpaired" }
    private fun ready(): Boolean = main { a -> runCatching { a.services }.isSuccess && runCatching { a.sheet }.isSuccess }
    private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)

    /** Real key events into the focused editor, as a hardware keyboard sends them. */
    private fun type(value: String) {
        main { a -> a.editor!!.let { if (!it.hasFocus()) it.requestFocus() } }
        instrumentation.sendStringSync(value)
    }
    /** Puts the caret right after [marker] in the open editor, the way a tap would leave it. */
    private fun caretAfter(marker: String) = main { a ->
        val e = a.editor!!
        val at = e.text.indexOf(marker)
        check(at >= 0) { "$marker is not in the editor" }
        e.requestFocus(); e.setSelection(at + marker.length)
    }
    private fun waitEditor(what: String, timeout: Long = 60_000, test: (String) -> Boolean): Shown =
        until(what, timeout) { shown()?.takeIf { test(it.text) } }

    private fun launch(): ActivityScenario<MainActivity> {
        control.deleteRecursively(); control.mkdirs()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        until("the library to open", 30_000, 50) { ready().takeIf { it } }
        instrumentation.waitForIdleSync()
        return scenario
    }

    @Test fun live() {
        guard()
        assumeTrue(args.getString("liveStep") != "restart")
        val raw = args.getString("liveInvite")!!
        val invitation = String(android.util.Base64.decode(raw, android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP))
        val endpoint = Endpoint.parse(invitation)
        log("START", "fingerprint=${Build.FINGERPRINT} sdk=${Build.VERSION.SDK_INT}")
        launch().use {
            assertEquals("This run needs a tablet that is not paired yet", "unpaired", label())

            // a. Pairing through the app's own Local sync dialog.
            main { a -> a.library() }
            click(node("the library status line") { it.label() == "Not paired · Pair and sync" })
            val field = node("the invitation field") { it.className == "android.widget.EditText" && it.isPassword }
            assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, invitation)
            }))
            click(node("Pair and sync") { it.label() == "Pair and sync" })
            val pin = node("the fingerprint in Verify your Mac") { it.label() == endpoint.pin }
            log("PIN", "shown=${pin.label().take(12)} matches=${pin.label() == endpoint.pin}")
            val trust = System.currentTimeMillis()
            click(node("Trust and pair") { it.label() == "Trust and pair" })
            val synced = until("the first sync", 60_000) { label().takeIf { it.startsWith("Synced with Mac") } }
            log("PAIRED", "label=$synced sinceTrustMs=${System.currentTimeMillis() - trust}")
            val note7 = until("Seminar note 7 in the store", 30_000) { main { a -> a.store.list().firstOrNull { it.title == "Seminar note 7" } } }
            val note8 = until("Seminar note 8 in the store", 30_000) { main { a -> a.store.list().firstOrNull { it.title == "Seminar note 8" } } }
            log("ARRIVED", "notes=${main { a -> a.store.list().size }} note7=${note7.id.take(8)} note8=${note8.id.take(8)}")
            // The Local sync dialog now lists the diagnostics rows.
            val row = node("the diagnostics rows") { it.label().startsWith("Last confirmed by Mac · ") && !it.label().endsWith("Never") }
            log("DIAGNOSTICS", row.label())
            await("shot-diagnostics")
            automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            instrumentation.waitForIdleSync()
            // Reopen the library so it lists what arrived, with the status line in the sidebar.
            main { a -> a.librarySheet?.dismiss() }
            instrumentation.waitForIdleSync()
            SystemClock.sleep(300)
            main { a -> a.library() }
            val entry = node("Seminar note 7 in the library") { it.contentDescription?.startsWith("Seminar note 7") == true }
            val line = node("the status line") { it.label().startsWith("Synced with Mac") }
            log("LIBRARY", "entry=${entry.contentDescription?.toString()?.take(40)} status=${line.label()}")
            await("shot-library")
            click(entry)
            until("the note to open", 10_000) { main { a -> a.doc.id.takeIf { it == note7.id } } }
            main { a -> if (!a.textMode) a.toggleText() }
            instrumentation.waitForIdleSync()
            val first = waitEditor("the Mac's text in the editor", 10_000) { it.contains("Mac: M00") }
            log("OPENED", "doc=${first.doc.take(8)} textMode=true chars=${first.text.length}")

            // b and c. Ping-pong: the Mac adds M01, the tablet sees it in the open editor, types T01, and so on.
            caretAfter("T00")
            await("pingpong")
            var last = "T00"
            for (i in 1..20) {
                val m = "M%02d".format(i)
                val before = shown()!!
                val seen = waitEditor("$m in the editor") { Regex("\\b$m\\b").containsMatchIn(it) }
                val t1 = System.currentTimeMillis()
                val caretKept = seen.text.substring(0, seen.caret.coerceIn(0, seen.text.length)).endsWith(last)
                log("SEEN_M", "i=$i t=$t1 caretKept=$caretKept caret=${seen.caret} sameEditorView=${seen.editor == before.editor} sameDoc=${seen.doc == note7.id} focused=${seen.focused}")
                last = "T%02d".format(i)
                type(" $last")
                val t2 = System.currentTimeMillis()
                val after = shown()!!
                log("TYPED", "i=$i t=$t2 ok=${after.text.contains(last)}")
            }
            await("shot-note")

            // c. One stylus stroke on the page.
            await("ink")
            main { a -> if (a.textMode) a.toggleText() }
            instrumentation.waitForIdleSync()
            val stroke = main { a ->
                val page = a.sheet
                val before = a.doc.strokes.size
                val t = SystemClock.uptimeMillis()
                val x = page.width * .3f
                val y = page.height * .45f
                send(page, t, MotionEvent.ACTION_DOWN, x, y, 0)
                for (k in 1..14) send(page, t, MotionEvent.ACTION_MOVE, x + k * 18f, y + 40f * kotlin.math.sin(k * .45f), k * 12L)
                send(page, t, MotionEvent.ACTION_UP, x + 15 * 18f, y, 15 * 12L)
                assertEquals("one stroke was added", before + 1, a.doc.strokes.size)
                a.doc.strokes.last()
            }
            val s0 = stroke.samples.first(); val s1 = stroke.samples.last()
            log("STROKE", "id=${stroke.id} samples=${stroke.samples.size} first=${s0.x},${s0.y} last=${s1.x},${s1.y} tool=${stroke.tool}")
            await("ink-seen")
            main { a -> if (!a.textMode) a.toggleText() }
            instrumentation.waitForIdleSync()
            waitEditor("the editor after the stroke", 10_000) { it.contains("T20") }
            caretAfter("T20")

            // d. Both at once: the Mac edits note 8 while the tablet types into note 7.
            await("burst-notes")
            val dStart = System.currentTimeMillis()
            for (k in 1..5) { type(" E%02d".format(k)); SystemClock.sleep(150) }
            log("BURST_TYPED", "part=notes from=$dStart to=${System.currentTimeMillis()}")
            val n8 = until("the Mac's five edits to note 8", 60_000) {
                main { a -> a.store.get(note8.id)?.text?.takeIf { t -> (1..5).all { t.contains("D%02d".format(it)) } } }
            }
            log("BURST_SEEN", "part=notes note8=${sha(n8)} conflicts=${main { a -> a.store.conflicts().size }}")
            // d. Both at once in the same note, different paragraphs.
            await("burst-same")
            val sStart = System.currentTimeMillis()
            for (k in 1..5) { type(" Q%02d".format(k)); SystemClock.sleep(150) }
            log("BURST_TYPED", "part=same from=$sStart to=${System.currentTimeMillis()}")
            waitEditor("the Mac's P01..P05 in the editor") { t -> (1..5).all { t.contains("P%02d".format(it)) } }
            log("BURST_SEEN", "part=same")
            await("report-d")
            main { a -> a.flush() }
            SystemClock.sleep(200)
            log("STATE", "part=d note7=${sha(main { a -> a.store.get(note7.id)!!.text })} editor=${sha(shown()!!.text)} note8=${sha(main { a -> a.store.get(note8.id)!!.text })} conflicts=${main { a -> a.store.conflicts().size }} label=${label()}")

            // e. Offline: the Mac turns airplane mode on, both sides edit, then it comes back.
            for (round in 1..3) {
                val f = "F%02d".format(round); val g = "G%02d".format(round)
                await("offline-$round")
                val network = context.getSystemService(android.net.ConnectivityManager::class.java).activeNetwork
                type(" $f")
                log("OFFLINE_TYPED", "round=$round network=${network != null}")
                SystemClock.sleep(4_000)
                log("OFFLINE_LABEL", "round=$round label=${label()} hasG=${shown()!!.text.contains(g)}")
                await("restore-$round")
                val back = waitEditor("$g after the network returns", 330_000) { it.contains(g) }
                log("SEEN_G", "round=$round t=${System.currentTimeMillis()} label=${label()} hasF=${back.text.contains(f)}")
            }

            await("report-final")
            main { a -> a.flush() }
            SystemClock.sleep(200)
            log("STATE", "part=final note7=${sha(main { a -> a.store.get(note7.id)!!.text })} note8=${sha(main { a -> a.store.get(note8.id)!!.text })} conflicts=${main { a -> a.store.conflicts().size }} label=${label()}")
            await("end-live")
        }
        log("DONE", "live")
    }

    /** f. After a force-stop: the app comes back paired, without any pairing step, and catches up. */
    @Test fun restart() {
        guard()
        assumeTrue(args.getString("liveStep") == "restart")
        val expect = requireNotNull(args.getString("liveExpect"))
        val started = System.currentTimeMillis()
        launch().use {
            val paired = until("the saved pairing", 30_000) { label().takeIf { it != "unpaired" } }
            log("RESTART_PAIRED", "label=$paired sinceLaunchMs=${System.currentTimeMillis() - started}")
            val seen = until("$expect from the Mac", 120_000) { main { a -> a.doc.text.takeIf { it.contains(expect) }?.let { a.doc } } }
            log("RESTART_SEEN", "t=${System.currentTimeMillis()} sinceLaunchMs=${System.currentTimeMillis() - started} title=${seen.title} label=${label()}")
            main { a -> if (!a.textMode) a.toggleText() }
            waitEditor("the editor after restart", 10_000) { it.contains(expect) }
            caretAfter("T20")

            // g. Bytes for one small edit each way, counted by the Mac's proxy.
            await("bytes-mac")
            waitEditor("B1 from the Mac") { it.contains("B1") }
            log("SEEN_B1", "t=${System.currentTimeMillis()}")
            await("bytes-tablet")
            type("B")
            log("TYPED_B2", "t=${System.currentTimeMillis()}")
            await("end-restart")
        }
        log("DONE", "restart")
    }

    private fun send(page: android.view.View, t: Long, action: Int, x: Float, y: Float, ms: Long) {
        val properties = MotionEvent.PointerProperties().apply { id = 4; toolType = MotionEvent.TOOL_TYPE_STYLUS }
        val p = MotionEvent.PointerCoords().apply {
            this.x = x; this.y = y
            pressure = .3f + ms * .002f
            orientation = -.7f
            setAxisValue(MotionEvent.AXIS_TILT, .42f)
        }
        val event = MotionEvent.obtain(t, t + ms, action, 1, arrayOf(properties), arrayOf(p), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
        try { page.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    companion object { const val TAG = "FolioLive" }
}
