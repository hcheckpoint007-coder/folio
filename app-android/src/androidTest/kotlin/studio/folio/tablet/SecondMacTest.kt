package studio.folio.tablet

import android.accessibilityservice.AccessibilityServiceInfo
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.Doc
import folio.transport.Endpoint
import folio.transport.macPeer
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * One tablet and two Macs, through the app's own Local sync dialog. The Mac half (app-desktop SecondMacDeviceTest)
 * starts two separate libraries and passes their invitations. Emulator only, and only synthetic notes.
 */
class SecondMacTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val args: Bundle = InstrumentationRegistry.getArguments()
    private val automation by lazy { instrumentation.uiAutomation.also { a -> a.serviceInfo = a.serviceInfo.apply {
        flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS } } }
    private lateinit var scenario: ActivityScenario<MainActivity>
    private var expected = ""
    private fun <T> main(task: (MainActivity) -> T): T { var r: Result<T>? = null; scenario.onActivity { a -> r = runCatching { task(a) } }; return r!!.getOrThrow() }
    private fun <T : Any> until(what: String, timeout: Long = 60_000, probe: () -> T?): T {
        val end = SystemClock.uptimeMillis() + timeout
        while (true) { probe()?.let { return it }; if (SystemClock.uptimeMillis() > end) throw AssertionError("Not reached: $what. State: " + runCatching { main { a ->
            a.store.list(true).map { it.title }.toString() + " first=" + a.store.peerState("mac") + " second=" + a.store.peerState(expected) + " expected=" + expected } } + " On screen: " + nodes().mapNotNull { it.text }.take(60)); SystemClock.sleep(50) }
    }
    private fun nodes(): List<AccessibilityNodeInfo> { val out = ArrayList<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo?) { if (n == null) return; out += n; for (i in 0 until n.childCount) walk(n.getChild(i)) }
        automation.windows.mapNotNull { it.root }.forEach(::walk); return out }
    private fun press(text: String) { val n = until("button $text") { nodes().firstOrNull { it.text?.toString().equals(text, true) && it.isClickable } }
        // A button far down the dialog has to be on screen before it can be pressed.
        n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id); assertTrue(text, n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) }

    private fun pair(invitation: String) {
        main { it.services.sync() }
        val field = until("the invitation field") { nodes().firstOrNull { it.className?.contains("EditText") == true && it.isPassword } }
        assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, invitation) }))
        press("Pair and sync")
        val pin = Endpoint.parse(invitation).pin
        until("the Mac's own fingerprint to check") { nodes().firstOrNull { it.text?.toString() == pin } }
        press("Trust and pair")
    }

    @Test fun aSecondMacIsAddedBesideTheFirstAndForgettingOneKeepsTheOther() {
        assumeTrue("Needs two invitations from the Mac half", args.getString("mac1") != null && args.getString("mac2") != null)
        assumeTrue("Runs only on an emulator", Runtime.getRuntime().exec(arrayOf("getprop", "ro.kernel.qemu")).inputStream.bufferedReader().readText().trim() == "1")
        val (one, two) = listOf("mac1", "mac2").map { String(Base64.decode(args.getString(it), Base64.URL_SAFE)) }
        val second = macPeer(Endpoint.parse(two).pin)
        expected = second
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            scenario = s
            until("the app") { main { if (it.pageReady) true else null } }
            main { it.store.save(Doc(id = "from-tablet", title = "From the tablet", text = "tablet text")) }
            fun waiting(peer: String) = main { it.store.peerState(peer)?.pending }
            pair(one)
            until("the first Mac's note, and its receipt") { main { it.store.get("from-mac-1") }?.takeIf { waiting("mac") == 0 } }
            pair(two)
            until("the second Mac's note, and both receipts") { main { it.store.get("from-mac-2") }?.takeIf { waiting("mac") == 0 && waiting(second) == 0 } }
            // The dialog names both, and only the second is forgotten.
            main { it.services.sync() }
            until("both Macs in the dialog") { nodes().firstOrNull { it.text?.contains("Synced with 2 Macs") == true } }
            println("SECONDMAC both")
            val forget = until("a way to forget the second Mac") { nodes().filter { it.text?.startsWith("Forget the Mac at") == true && it.isClickable }.takeIf { it.size >= 2 } }
            forget.last().let { it.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id); assertTrue(it.performAction(AccessibilityNodeInfo.ACTION_CLICK)) }
            press("Forget")
            until("only one Mac left") { main { a -> true.takeIf { a.store.peerState(second) == null } } }
            main { it.store.save(Doc(id = "after", title = "After forgetting", text = "only the first Mac gets this")) }
            until("the first Mac still confirms") { true.takeIf { waiting("mac") == 0 && main { it.store.get("after") } != null } }
            println("SECONDMAC done")
        }
    }
}
