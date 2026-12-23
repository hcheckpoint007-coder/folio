package studio.folio.tablet

import android.widget.EditText
import folio.Doc
import folio.Kind
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** A corrected number with two readings is asked about before anything is changed or offered for change. */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
internal class CorrectionReadingTest : WindowWalk() {
    private val plan = "Print 15 copies at €8 each"

    @Test fun aNumberWithTwoReadingsIsRefusedBeforeAnythingIsWritten() = walk {
        on { create(Doc(title = "Print job", kind = Kind.DRAFT, text = plan)) }; until("the note") { doc.title == "Print job" }
        for ((number, wrote) in listOf("15" to "12,50", "8" to "12,50", "8" to "1.200")) {
            on { correctNumber() }; tap("$number  ·  “$plan”")
            on { views().filterIsInstance<EditText>().last { it.contentDescription == "Correct value" }.setText(wrote) }
            assertEquals("Every sign that was typed is there", wrote, on { views().filterIsInstance<EditText>().last { it.contentDescription == "Correct value" }.text.toString() })
            tap("Change the plan")
            assertFalse("No review opens for $wrote", on { texts().any { "Nothing Folio made uses this number." in it || "Review changes" in it } })
            assertTrue("The question stays open", on { texts().any { it == "Correct $number" } })
            assertEquals(plan, on { doc.text })
            on { sheets.toList().forEach { it.dismiss() } }; until("closed") { sheets.none { it.isShowing } }
        }
        on { correctNumber() }; tap("15  ·  “$plan”")
        on { views().filterIsInstance<EditText>().last { it.contentDescription == "Correct value" }.setText("1,250") }; tap("Change the plan")
        sees("Nothing Folio made uses this number.")
    }
}
