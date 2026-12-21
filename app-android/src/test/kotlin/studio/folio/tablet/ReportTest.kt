package studio.folio.tablet

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReportTest {
    @Test fun aReportHoldsOnlyWhatItsWindowNames() {
        val o = JSONObject(Reports.body("  the words  ", Reports.Reason.FALSE, "Some Model", "n-1"))
        assertEquals(setOf("kind", "id", "reason", "text", "model", "folio"), o.keys().asSequence().toSet())
        assertEquals("the words", o.getString("text"))
        assertEquals("false", o.getString("reason"))
        assertEquals(Reports.MOST, JSONObject(Reports.body("x".repeat(50_000), Reports.Reason.OTHER, "m", "n")).getString("text").length)
    }

    @Test fun onlyAConfirmationWithANumberIsAReceipt() {
        assertEquals(Reports.Outcome.Received("R-1234"), Reports.read(200, """{"received":true,"number":"R-1234"}"""))
        for (reply in listOf("", "OK", "<html>signed in</html>", "{}", """{"received":true}""", """{"received":false,"number":"R-1234"}""", """{"received":true,"number":"<b>"}"""))
            assertEquals(reply, Reports.Outcome.Refused, Reports.read(200, reply))
        assertEquals(Reports.Outcome.Refused, Reports.read(500, """{"received":true,"number":"R-1234"}"""))
    }

    @Test fun onlyAnHttpsAddressCounts() {
        for (bad in listOf("", "http://example.test/report", "not an address")) assertNull(bad, Reports.usable(bad))
        assertEquals("https://example.test/report", Reports.usable("https://example.test/report"))
    }

    @Test fun itGoesOutOnceAndSaysWhatCameBack() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("""{"received":true,"number":"R-77AB"}"""))
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://example.test/"))
        server.start()
        val to = server.url("/report").toString()
        assertEquals(Reports.Outcome.Received("R-77AB"), Reports.send(to, Reports.body("w", Reports.Reason.HATE, "m", "n")))
        val sent = server.takeRequest()
        assertEquals("POST", sent.method)
        assertNull(sent.getHeader("Authorization"))
        assertNull(sent.getHeader("Cookie"))
        assertEquals("w", JSONObject(sent.body.readUtf8()).getString("text"))
        assertEquals("a redirect is no receipt", Reports.Outcome.Refused, Reports.send(to, "{}"))
        assertEquals(2, server.requestCount)
        server.shutdown()
        assertEquals(Reports.Outcome.Unreached, Reports.send(to, "{}"))
    }
}
