package studio.folio.tablet

import android.app.Activity
import android.os.Bundle
import androidx.core.content.edit
import folio.Doc

/** Exercises the actual editor and save queue in a fresh local profile without pairing. */
internal class DeskFixtureActivity : MainActivity() {
    override val startsFresh get() = false
    override val profileName: String
        get() = "test-" + java.util.UUID.fromString(intent.getStringExtra("fixture"))
}

/** Instrumentation-only surface. Never opens the user's profile. */
internal class FixtureActivity : Activity() {
    lateinit var page: InkPage
    var doc = Doc(id = "tablet-roundtrip", title = "Tablet round trip")

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        // A fresh launch starts from the same view every time. The zoom and scroll an earlier run
        // left for this note would otherwise carry into the next one and add up.
        if (state == null) getSharedPreferences("views", MODE_PRIVATE).edit {
            for (key in listOf("z", "x", "top")) remove("$key${doc.id}.0")
        }
        page = InkPage(this, PenSettings())
        page.show(doc, 0)
        page.onEdit = { doc = it; page.show(doc, 0) }
        setContentView(page)
    }
}
