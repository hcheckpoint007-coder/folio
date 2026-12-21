package studio.folio.tablet

import android.os.Bundle
import folio.Doc
import folio.Kind

/**
 * Debug builds only, for the process-death check run from outside the app: its own throwaway library ("test-death"), never the person's.
 * step=start begins a presentation run and holds page 3 in flight; the checker then force-stops the app. step=reopen opens Unfinished work.
 */
internal class DeathFixtureActivity : MainActivity() {
    override val startsFresh get() = false
    override val profileName get() = "test-death"
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val step = intent.getStringExtra("step")
        fun go(tries: Int = 0) { if (!libraryOpen && tries < 100) { window.decorView.postDelayed({ go(tries + 1) }, 50); return }
            when (step) {
                "start" -> { runGate = { id -> if (id == "q3") Thread.sleep(600_000) }
                    val d = Doc(title = "Death test", kind = Kind.DRAFT, pages = 8, pageText = (1..8).map { "# Part $it\n- line $it" }, pageIds = (1..8).map { "q$it" }, project = "Trip")
                    store.save(d); open(d); presentationRun(d) }
                "reopen" -> unfinishedWork()
            } }
        window.decorView.post { go() }
    }
}
