package folio.assistant

import java.net.HttpURLConnection
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.test.*

/** The browser and OpenRouter are stood in for here. Nothing leaves this computer. */
class RouterSignInTest {
    private val key = "sk-or-v1-" + "a1".repeat(32)
    private fun query(url: String) = url.substringAfter('?').split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
    private fun get(url: String): Int = (URI(url.replace("localhost", "127.0.0.1")).toURL().openConnection() as HttpURLConnection).run { try { responseCode } finally { disconnect() } }
    private fun waiting(s: RouterSignIn) = CompletableFuture.supplyAsync { s.await(15_000) }

    @Test fun theBrowsersCodeIsExchangedOnceWithTheSecretThatOnlyThisDeviceHas() {
        val sent = ArrayList<String>()
        RouterSignIn { sent += it; 200 to """{"key":"$key","user_id":"u"}""" }.use { s ->
            val q = query(s.page)
            assertTrue(s.page.startsWith("https://openrouter.ai/auth?")); assertEquals("S256", q["code_challenge_method"]); assertEquals("10", q["limit"])
            val back = q.getValue("callback_url"); assertTrue(Regex("http://localhost:\\d+/callback").matches(back), back)
            val result = waiting(s)
            assertEquals(404, get(back.replace("/callback", "/favicon.ico")))
            assertEquals(400, get("$back?code=stolen&state=wrong")); assertEquals(400, get("$back?code=stolen"))
            assertTrue(sent.isEmpty(), "a code without this sign-in's state is never used")
            assertEquals(200, get("$back?code=abc%2B1&state=${q["state"]}"))
            assertEquals(key, result.get(5, TimeUnit.SECONDS))
            val verifier = Regex("\"code_verifier\":\"([^\"]+)\"").find(sent.single())!!.groupValues[1]
            assertTrue("\"code\":\"abc+1\"" in sent.single())
            assertEquals(q["code_challenge"], Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())))
            assertFalse(verifier in s.page, "the secret is never in the address")
        }
    }

    @Test fun theBrowserGetsAWholePageHoweverLongItsRequestIs() = RouterSignIn { 200 to """{"key":"$key"}""" }.use { s ->
        val q = query(s.page); val result = waiting(s)
        java.net.Socket("127.0.0.1", URI(q.getValue("callback_url")).port).use { c ->
            c.getOutputStream().write(("GET /callback?code=x&state=${q["state"]} HTTP/1.1\r\nHost: localhost\r\nCookie: " + "c".repeat(20_000) + "\r\n\r\n").toByteArray())
            val page = c.getInputStream().readBytes().decodeToString()
            assertTrue(page.startsWith("HTTP/1.1 200 OK") && "Connected" in page && key !in page)
        }
        assertEquals(key, result.get(5, TimeUnit.SECONDS))
    }

    @Test fun declinedRefusedAndCancelledSignInsEndWithoutAKey() {
        fun outcome(answer: Pair<Int, String>, visit: (RouterSignIn, String, String) -> Unit): Throwable? = RouterSignIn { answer }.use { s ->
            val q = query(s.page); val result = waiting(s); visit(s, q.getValue("callback_url"), q.getValue("state"))
            assertFailsWith<ExecutionException> { result.get(5, TimeUnit.SECONDS) }.cause
        }
        assertIs<RouterSignIn.Declined>(outcome(200 to "{}") { _, back, _ -> get("$back?error=access_denied") })
        assertEquals(403, assertIs<RouterSignIn.Refused>(outcome(403 to "{}") { _, back, state -> get("$back?code=x&state=$state") }).status)
        assertIs<RouterSignIn.Refused>(outcome(200 to """{"key":"not a key"}""") { _, back, state -> get("$back?code=x&state=$state") })
        assertIs<RouterSignIn.Declined>(outcome(200 to "{}") { s, _, _ -> s.close() })
        RouterSignIn { 200 to "{}" }.use { s -> assertFailsWith<RouterSignIn.Declined> { s.await(50) } }
    }
}
