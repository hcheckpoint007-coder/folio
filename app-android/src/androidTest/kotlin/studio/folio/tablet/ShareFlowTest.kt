package studio.folio.tablet

import android.app.UiAutomation
import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** A share as Android delivers it: through the share sheet's own entry, to the app closed and to the app open. Nothing is saved here. */
class ShareFlowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)

    private fun share(text: String) = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    /** The one screen Android offers for a share to Folio, started the way the share sheet starts it: in a new task, not in the one of the app that shares. */
    private fun send(text: String) {
        val at = context.packageManager.queryIntentActivities(share(text).setPackage(context.packageName), 0).map { it.activityInfo.name }
        assertEquals(listOf(ShareActivity::class.java.name), at)
        context.startActivity(share(text).setClassName(context.packageName, at.single()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK))
    }
    private fun screens(): List<MainActivity> { var all = emptyList<MainActivity>()
        instrumentation.runOnMainSync { val m = ActivityLifecycleMonitorRegistry.getInstance(); all = Stage.entries.filter { it != Stage.DESTROYED }.flatMap(m::getActivitiesInStage).filterIsInstance<MainActivity>() }
        return all }
    private fun shows(text: String): AccessibilityNodeInfo? = automation.rootInActiveWindow?.findAccessibilityNodeInfosByText(text)?.firstOrNull()
    private fun <T : Any> until(what: String, get: () -> T?): T {
        val end = SystemClock.uptimeMillis() + 30_000
        while (SystemClock.uptimeMillis() < end) { get()?.let { return it }; SystemClock.sleep(50) }
        throw AssertionError("Not reached: $what")
    }
    @After fun close() { val open = screens(); instrumentation.runOnMainSync { open.forEach { it.finishAndRemoveTask() } }; until("Folio is closed") { screens().isEmpty().takeIf { it } } }

    @Test fun aShareReachesFolioClosedAndOpenAndNeverOpensASecondOne() {
        send("Shared while closed 4182.")
        until("the share is shown") { shows("Shared while closed 4182.") }
        val first = screens().single()
        automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        until("the preview is gone") { (shows("Shared while closed 4182.") == null).takeIf { it } }
        // Open, with its library in use: a second screen could not open it.
        send("Shared while open 9305.")
        until("the second share is shown") { shows("Shared while open 9305.") }
        assertSame("the Folio that was open took it", first, screens().single())
        var kept = -1; instrumentation.runOnMainSync { kept = first.store.list(true).count { "4182" in it.text || "9305" in it.text } }
        assertEquals("only shown: nothing is saved before Save", 0, kept)
    }
}
