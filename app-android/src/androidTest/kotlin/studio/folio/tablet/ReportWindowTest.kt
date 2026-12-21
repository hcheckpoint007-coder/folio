package studio.folio.tablet

import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.RadioButton
import android.widget.TextView
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

/** The window that reports a generated answer. Nothing leaves the device here: what would be sent is caught. */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
internal class ReportWindowTest : WindowWalk() {
    private val before = Triple(Reports.address, Reports.send, Reports.store)

    @After fun back() {
        Reports.address = before.first
        Reports.send = before.second
        Reports.store = before.third
    }

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()

    @Test fun whatIsSentIsWhatStandsThereAndNothingIsLostOnRefusal() = walk {
        val sent = CopyOnWriteArrayList<String>()
        var reply: Reports.Outcome = Reports.Outcome.Unreached
        Reports.address = "https://example.test/report"
        Reports.send = { _, what -> sent += what; reply }
        val sheet = on { reportAnswer("A wrong sentence. A private one.", "Some Model")!! }
        val parts = { all(sheet.window!!.decorView) }
        val press = { name: String -> on { parts().filterIsInstance<TextView>().first { it.text.toString() == name }.performClick() } }
        val says = { part: String -> until(part) { parts().filterIsInstance<TextView>().any { part in it.text && it.isShown } } }
        press("Send report")
        says("Choose a reason first")
        assertTrue(sent.isEmpty())
        on {
            parts().filterIsInstance<RadioButton>().first { it.text.toString() == "Wrong or made up" }.isChecked = true
            parts().filterIsInstance<EditText>().single().setText("A wrong sentence.")
        }
        assertFalse("the request goes once it is met", on { parts().filterIsInstance<TextView>().any { "Choose a reason first" in it.text && it.isShown } })
        snap("report")
        press("Send report")
        says("could not be sent")
        assertEquals("A wrong sentence.", on { parts().filterIsInstance<EditText>().single().text.toString() })
        reply = Reports.Outcome.Received("R-1234")
        press("Send report")
        says("R-1234")
        assertEquals(2, sent.size)
        for (s in sent) {
            assertFalse("what was removed stays here", "private" in s)
            assertEquals("A wrong sentence.", org.json.JSONObject(s).getString("text"))
        }
        on { sheet.dismiss() }
    }

    @Test fun withoutAnAddressAStoreBuildHasNoGeneratedAnswers() = walk {
        Reports.address = null
        Reports.store = false
        assertNull(on { reportAnswer("Words", "m") })
        assertTrue(Reports.mayGenerate)
        Reports.store = true
        assertFalse(Reports.mayGenerate)
        on {
            try {
                prefs.edit().putBoolean("ai.outside", true).commit()
                readOutside()
                assertFalse(folio.assistant.Outside.allowed)
                assertTrue(directAI.choices().isEmpty())
            } finally {
                prefs.edit().remove("ai.outside").commit()
            }
        }
        Reports.address = "https://example.test/report"
        assertTrue(Reports.mayGenerate)
    }
}
