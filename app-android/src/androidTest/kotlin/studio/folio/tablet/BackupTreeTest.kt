package studio.folio.tablet

import android.app.UiAutomation
import android.content.Intent
import android.os.SystemClock
import android.provider.DocumentsContract
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** F4: backups also go to a folder from Android's picker, after a preview, and the copy there restores. */
class BackupTreeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private val tree = DocumentsContract.buildTreeDocumentUri(instrumentation.context.packageName + ".folder", "root")

    private fun waitFor(scenario: ActivityScenario<DeskFixtureActivity>, what: String, condition: (DeskFixtureActivity) -> Boolean) {
        repeat(300) { instrumentation.waitForIdleSync(); var ok = false; scenario.onActivity { ok = condition(it) }; if (ok) return; SystemClock.sleep(50) }
        throw AssertionError("Not reached: $what")
    }
    private fun node(match: (String) -> Boolean): AccessibilityNodeInfo? {
        fun all(n: AccessibilityNodeInfo?): Sequence<AccessibilityNodeInfo> = if (n == null) emptySequence() else sequenceOf(n) + (0 until n.childCount).asSequence().flatMap { all(n.getChild(it)) }
        repeat(100) { all(automation.rootInActiveWindow).firstOrNull { match(it.text?.toString().orEmpty()) }?.let { return it }; SystemClock.sleep(100) }
        return null
    }
    /** Asks the test package, which owns the folder, to give it to Folio or take it back. */
    private fun folder(give: Boolean) {
        val done = java.util.concurrent.CountDownLatch(1); var code = 0
        val ask = Intent().setClassName(instrumentation.context.packageName, "studio.folio.tablet.TestFolderGrant").addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
            .putExtra("tree", tree.toString()).putExtra("to", context.packageName).putExtra("give", give)
        context.sendOrderedBroadcast(ask, null, object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: Intent) { code = resultCode; done.countDown() }
        }, null, 0, null, null)
        assertTrue("the folder answered", done.await(20, java.util.concurrent.TimeUnit.SECONDS) && code == 1)
    }
    private fun files(place: BackupPlace) = place.list("") to place.list("blobs")

    @Test fun nothingIsCopiedBeforeAYesAndTheCopyInTheFolderIsWhole() {
        // What Android's picker does when a person chooses a folder.
        folder(give = true)
        // All test profiles share one place for backups. One left by an earlier test would be copied instead of this library's.
        File(context.noBackupFilesDir, "backups").deleteRecursively()
        ActivityScenario.launch<DeskFixtureActivity>(Intent(context, DeskFixtureActivity::class.java).putExtra("fixture", uid())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
            waitFor(scenario, "the page") { it.pageReady }
            scenario.onActivity { a ->
                a.prefs.edit().remove("backup.tree").remove("backup.name").remove("backup.error").remove("backup.copied").commit()
                a.store.save(Doc(id = "paper", title = "A paper", kind = Kind.PDF, pdfHash = a.store.putBlob(ByteArray(300_000) { it.toByte() }.inputStream())))
                a.store.save(Doc(id = "mine", title = "Mine", text = "Only here", localOnly = true))
                a.services.offerBackupFolder(tree)
            }
            val preview = node { "not encrypted" in it }?.text?.toString()
            assertTrue("the preview names private content and retention: $preview", preview != null && "1 private document" in preview && "newest 7" in preview)
            var place: BackupPlace? = null
            scenario.onActivity { a -> place = TreePlace(a.contentResolver, tree, a.prefs.getString("backup.name", null)!!); assertNull(a.prefs.getString("backup.tree", null)) }
            assertEquals("nothing is written before a yes", emptyMap<String, Long>() to emptyMap<String, Long>(), files(place!!))
            assertTrue(node { it.equals("Copy backups here", true) }!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            waitFor(scenario, "the copy") { it.prefs.getLong("backup.copied", 0) > 0 || it.prefs.getString("backup.error", "")!!.isNotEmpty() }
            scenario.onActivity { assertEquals("", it.prefs.getString("backup.error", "")) }
            val (copies, pdfs) = files(place!!)
            assertEquals(1, copies.size); assertEquals(1, pdfs.size); assertEquals(300_000L, pdfs.values.single())
            // Bring the copy back as a person would, and open it.
            val back = File(context.cacheDir, "tree-" + uid()).apply { File(this, "blobs").mkdirs() }
            try {
                for ((dir, names) in listOf("" to copies, "blobs" to pdfs)) for (name in names.keys)
                    place!!.read(dir, name).use { input -> File(if (dir.isEmpty()) back else File(back, dir), name).outputStream().use { input.copyTo(it) } }
                var report: Backups.Report? = null
                scenario.onActivity { a -> report = Backups.check(Backups.list(back).single(), File(back, "scratch"), a.store) }
                assertTrue(report!!.summary, report!!.ok && report!!.privateDocuments == 1)
            } finally { back.deleteRecursively() }
            // The folder is taken away: the problem is named and the backup on the device is untouched.
            folder(give = false)
            scenario.onActivity { a -> a.services.offerBackupFolder(tree) }
            SystemClock.sleep(1500)
            assertNull("a folder Folio may not use is never offered", automation.rootInActiveWindow?.findAccessibilityNodeInfosByText("Copy backups here")?.firstOrNull())
            scenario.onActivity { it.services.stopCopying(); assertNull(it.services.folderState()) }
        }
    }

    private fun press(what: String, match: (String) -> Boolean) {
        val found = node(match) ?: throw AssertionError("Not on the screen: $what")
        assertTrue(what, generateSequence(found) { it.parent }.first { it.isClickable }.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    /** The daily copies on the tablet and those in a folder can both be brought back, with their PDFs, and nothing newer is replaced. */
    @Test fun aBackupComesBackFromTheTabletAndFromAFolder() {
        folder(give = true)
        val own = File(context.noBackupFilesDir, "backups").apply { deleteRecursively() }
        ActivityScenario.launch<DeskFixtureActivity>(Intent(context, DeskFixtureActivity::class.java).putExtra("fixture", uid())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
            waitFor(scenario, "the page") { it.pageReady }
            lateinit var pdf: File; lateinit var second: TreePlace; val named = "Folio Backups bring back"
            scenario.onActivity { a ->
                val hash = a.store.putBlob(ByteArray(200_000) { (it * 7).toByte() }.inputStream()); pdf = a.store.blob(hash)
                a.store.save(Doc(id = "lost-paper", title = "Lost paper", kind = Kind.PDF, pdfHash = hash))
                val then = a.store.save(Doc(id = "since", title = "Since", text = "Then")).doc
                Backups.write(a.store, own)
                a.store.save(then.copy(text = "Written since"), then)
                second = TreePlace(a.contentResolver, tree, named); Backups.mirror(own, second)
            }
            try {
                for (from in listOf("On this tablet", named)) {
                    assertTrue(pdf.delete())
                    scenario.onActivity { a -> assertEquals(listOf("lost-paper"), a.store.missingFiles()); if (from == named) a.findBackups(tree) else a.chooseBackup() }
                    press("the backup: $from") { from in it }
                    assertNotNull("it says what will happen first", node { "Nothing you wrote since is replaced" in it }); assertTrue("nothing before a yes", !pdf.exists())
                    press("Bring back") { it.equals("Bring back", true) }
                    assertNotNull("it says that it is back", node { "1 PDF was brought back" in it })
                    scenario.onActivity { a ->
                        assertEquals(200_000L, pdf.length()); assertEquals(emptyList<String>(), a.store.missingFiles()); assertEquals("Written since", a.store.get("since")!!.text)
                    }
                    press("Open Library") { it.equals("Open Library", true) }
                }
            } finally { for (dir in listOf("blobs", "")) second.list(dir).keys.forEach { second.delete(dir, it) }; folder(give = false) }
        }
    }
}
