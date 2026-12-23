package studio.folio.tablet

import folio.transport.AccessDenied
import org.junit.Assert.*
import org.junit.Test

/** A Mac that does not answer questions is still paired, and the tablet does not suggest otherwise. */
class RefusedQuestionTest {
    @Test fun aRefusalClaimsNothingAboutThePairingAndSaysWhatToDo() {
        for (cloud in listOf(true, false)) {
            val said = questionFailed(AccessDenied(), cloud, useMac = true)
            for (wrong in listOf("Check pairing", "no longer paired", "expired", "revoked", "Pair again")) assertFalse(said, said.contains(wrong, ignoreCase = true))
            assertTrue(said, "it was not sent" in said && "may not answer questions from a tablet" in said && "Pairing and sync were not changed" in said)
            assertTrue(said, "AI connections" in said)
        }
    }

    @Test fun otherFailuresKeepTheirOwnReasons() {
        assertTrue("offline" in questionFailed(java.net.ConnectException(), cloud = false, useMac = true))
        assertTrue("API key" in questionFailed(java.io.IOException(), cloud = true, useMac = true))
        assertTrue("Ollama" in questionFailed(java.io.IOException(), cloud = false, useMac = true))
    }
}
