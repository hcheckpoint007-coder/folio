package studio.folio.tablet

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import folio.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Android may end Folio while a picker is open. What was picked then arrives before the library is open. */
@RunWith(AndroidJUnit4::class)
internal class HeldAnswerTest {
    private val ins = InstrumentationRegistry.getInstrumentation()

    private fun waitFor(run: ActivityScenario<DeskFixtureActivity>, what: String, test: DeskFixtureActivity.() -> Boolean) {
        repeat(200) { ins.waitForIdleSync(); var ok = false; run.onActivity { ok = it.test() }; if (ok) return; SystemClock.sleep(50) }
        fail("Not reached: $what")
    }

    /** Gives the answer in the same turn in which the screen is made, so always before the library is open. */
    private fun early(code: Int, uri: (Activity) -> Uri, then: (ActivityScenario<DeskFixtureActivity>) -> Unit) {
        val app = ins.targetContext.applicationContext as Application; var held: Pair<Int, Uri>? = null; var given: Uri? = null
        val calls = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPostCreated(activity: Activity, state: Bundle?) {
                if (activity !is DeskFixtureActivity || given != null) return
                val picked = uri(activity); given = picked; activity.deliver(code, picked); held = activity.heldAnswer
            }
            override fun onActivityCreated(activity: Activity, state: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        }
        app.registerActivityLifecycleCallbacks(calls)
        try {
            val intent = Intent(app, DeskFixtureActivity::class.java).putExtra("fixture", uid()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ActivityScenario.launch<DeskFixtureActivity>(intent).use { run ->
                assertEquals("It waited", code to given, held)
                waitFor(run, "the library") { pageReady && heldAnswer == null }
                then(run)
            }
        } finally { app.unregisterActivityLifecycleCallbacks(calls) }
    }

    @Test fun aPictureOfACodeWaitsForTheLibrary() = early(9620, { it.pickedFile("code-${uid()}.png").second }) { run ->
        run.onActivity { assertTrue(it.libraryOpen) }
    }

    @Test fun aBackupFolderWaitsForTheLibrary() {
        // The first thing done with a folder is a backup on the device, to say what would be copied.
        val backups = File(ins.targetContext.noBackupFilesDir, "backups").apply { deleteRecursively() }
        early(9621, { Uri.parse("content://studio.folio.synthetic/tree/none") }) { run ->
            waitFor(run, "the backup to be described") { Backups.list(backups).isNotEmpty() }
        }
    }

    @Test fun anArchiveIsBroughtInWithoutWaitingForAnEdit() {
        val root = File(ins.targetContext.cacheDir, "source-${uid()}"); var archive: File? = null
        try {
            early(PICK_ARCHIVE, { a ->
                val (file, uri) = a.pickedFile("archive-${uid()}.folio"); archive = file
                val source = Store(root)
                try { source.save(Doc(id = "brought", title = "Synthetic")); file.outputStream().use { source.exportArchive(it) } } finally { source.close() }
                uri
            }) { run ->
                waitFor(run, "the note from the archive") { store.get("brought") != null }
                run.onActivity { assertEquals(1, it.store.history("brought").size) }
            }
        } finally { root.deleteRecursively(); archive?.delete() }
    }
}
