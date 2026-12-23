package studio.folio.tablet

import android.Manifest
import android.content.pm.PackageManager
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** What a person corrects in a voice note stays corrected. The recognizer's part is played here: no sound, no permission. */
@RunWith(AndroidJUnit4::class)
internal class VoiceNoteTest : WindowWalk() {
    @Test fun aCorrectionIsNotReplacedByWhatComesLater() = walk {
        on {
            val box = EditText(this); val heard = Heard(box)
            heard.start(); assertFalse("Nothing can be corrected while words arrive", box.isEnabled)
            heard.partly("the grane"); assertEquals("the grane", box.text.toString())
            heard.stop(); assertTrue(box.isEnabled)
            box.setText("The grain")
            heard.partly("the grane grows"); heard.fully("the grane grows")
            assertEquals("The correction stays", "The grain", box.text.toString())
            heard.start(); heard.fully("it grows")
            assertEquals("The grain It grows.", box.text.toString())
        }
    }

    /** What opens depends on the device: the voice note, or why it cannot be made there. Either way something answers. */
    @Test fun allowingTheMicrophoneGoesOnToTheVoiceNote() = walk {
        fun answer(what: Int) = on { onRequestPermissionsResult(MICROPHONE, arrayOf(Manifest.permission.RECORD_AUDIO), intArrayOf(what)); sheets.size }
        val before = on { sheets.size }
        assertEquals("A no opens nothing", before, answer(PackageManager.PERMISSION_DENIED))
        assertEquals("A yes goes on", before + 1, answer(PackageManager.PERMISSION_GRANTED))
    }

    @Test fun theLastWordsAreTakenWhenNothingWasCorrected() = walk {
        on {
            val box = EditText(this); val heard = Heard(box)
            heard.start(); heard.fully("first"); heard.partly("sec"); heard.stop(); heard.fully("second")
            assertEquals("First. Second.", box.text.toString())
        }
    }
}
