package folio.assistant

import kotlinx.serialization.json.*
import java.net.*
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import kotlin.concurrent.thread
import kotlin.test.*

/** OpenAI's side is played here from its documentation. No request leaves, and no account exists. */
class ChatGptPlanTest {
    private val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val host = "urn:uuid:3f2504e0-4f89-41d3-9a0c-0305e82c3301"
    private fun b64(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    private fun big(v: java.math.BigInteger) = b64(v.toByteArray().dropWhile { it == 0.toByte() }.toByteArray())
    private fun token(nonce: String?, client: String = "oaiapp_1", sub: String = "user-1", issuer: String = "https://auth.openai.com", seconds: Long = 600, sign: java.security.PrivateKey = keys.private): String {
        val head = b64("""{"alg":"RS256","kid":"k1"}""".toByteArray())
        val body = b64(buildJsonObject { put("iss", issuer); put("aud", client); put("sub", sub); put("email", "someone@example.com"); put("exp", System.currentTimeMillis() / 1000 + seconds); nonce?.let { put("nonce", it) } }.toString().toByteArray())
        return "$head.$body." + b64(Signature.getInstance("SHA256withRSA").run { initSign(sign); update("$head.$body".toByteArray()); sign() })
    }
    private inner class Fake(val answer: (Map<String, String>) -> Pair<Int, String>) : ChatGptPlan.Web {
        val posts = mutableListOf<Pair<String, Map<String, String>>>()
        override fun get(url: String, token: String?): Pair<Int, String> = when (url) {
            "https://auth.openai.com/.well-known/openid-configuration" -> 200 to """{"jwks_uri":"https://auth.openai.com/keys","revocation_endpoint":"https://auth.openai.com/revoke"}"""
            "https://auth.openai.com/keys" -> 200 to (keys.public as RSAPublicKey).let { """{"keys":[{"kty":"RSA","kid":"k1","n":"${big(it.modulus)}","e":"${big(it.publicExponent)}"}]}""" }
            "https://api.openai.com/v1/models" -> { assertEquals("new-access", token); 200 to """{"models":[{"slug":"a","display_name":"Model A","visibility":"list"},{"slug":"b","visibility":"hide"}]}""" }
            else -> error(url)
        }
        override fun post(url: String, form: Map<String, String>) = answer(form).also { posts += url to form }
    }
    private fun query(page: String) = URI(page).rawQuery.split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
    private fun visit(url: String): Int = (URI(url).toURL().openConnection() as HttpURLConnection).run { try { responseCode } finally { disconnect() } }
    private fun answer(id: String, scope: String = ChatGptPlan.SCOPE) = """{"access_token":"new-access","refresh_token":"r1","id_token":"$id","token_type":"Bearer","expires_in":3600,"scope":"$scope"}"""

    private fun signIn(before: PlanAccount? = null, back: (Map<String, String>) -> String, web: (Map<String, String>) -> Fake): Pair<Result<PlanAccount>, Fake> {
        lateinit var asked: Map<String, String>
        val relay = object : ChatGptPlan.Web { lateinit var real: Fake; override fun get(url: String, token: String?) = real.get(url, token)
        override fun post(url: String, form: Map<String, String>) = real.post(url, form) }
        return PlanSignIn(host, before, relay).use { s ->
            asked = query(s.page); relay.real = web(asked)
            val visitor = thread { runCatching { visit(asked.getValue("redirect_uri") + "?" + back(asked)) } }
            (runCatching { s.await(5000) } to relay.real).also { visitor.join(5000) }
        }
    }

    @Test fun signsInTheWayOpenAiDocuments() {
        val (result, web) = signIn(back = { "code=c1&state=${it["state"]}&client_id=oaiapp_1&scope=x" }) { asked -> Fake { 200 to answer(token(asked["nonce"])) }.also {
            assertEquals("dynamic_agent_client", asked["client_id"]); assertEquals("Folio", asked["agent_name_hint"]); assertEquals(host, asked["ext_agent_host_id"])
            assertEquals("openid profile email offline_access resource.invoke chatgpt.tokens.use.direct", asked["scope"]); assertEquals("https://api.openai.com/v1", asked["resource"]); assertEquals("S256", asked["code_challenge_method"])
            assertTrue(Regex("http://127\\.0\\.0\\.1:\\d+/auth/callback").matches(asked.getValue("redirect_uri")))
        } }
        val account = result.getOrThrow()
        assertEquals(listOf("oaiapp_1", "user-1", "new-access", "r1"), listOf(account.client, account.subject, account.access, account.refresh))
        val (url, form) = web.posts.single()
        assertEquals("https://auth.openai.com/api/accounts/oauth/token", url); assertEquals("authorization_code", form["grant_type"]); assertEquals("oaiapp_1", form["client_id"]); assertNotNull(form["code_verifier"])
        assertEquals(listOf("a" to "Model A"), ChatGptPlan.models(account, web))
    }

    @Test fun refusesAnythingThatIsNotTheAnswerToItsOwnQuestion() {
        val good = { asked: Map<String, String> -> "code=c&state=${asked["state"]}&client_id=oaiapp_1" }
        val stranger = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private
        val wrong = mapOf<String, (Map<String, String>) -> String>(
            "another sign-in" to { _ -> token("other-nonce") }, "another app" to { a -> token(a["nonce"], client = "oaiapp_2") }, "another issuer" to { a -> token(a["nonce"], issuer = "https://example.com") },
            "expired" to { a -> token(a["nonce"], seconds = -600) }, "signed by someone else" to { a -> token(a["nonce"], sign = stranger) })
        for ((name, make) in wrong) assertTrue(signIn(back = good) { a -> Fake { 200 to answer(make(a)) } }.first.isFailure, name)
        assertTrue(signIn(back = good) { a -> Fake { 200 to answer(token(a["nonce"]), "openid profile email") } }.first.exceptionOrNull()!!.message!!.contains("did not allow"), "identity alone is not permission to use the plan")
        assertIs<PlanSignIn.Declined>(signIn(back = { "error=access_denied&state=${it["state"]}" }) { Fake { error("no exchange") } }.first.exceptionOrNull())
        assertTrue(signIn(back = { "code=c&state=${it["state"]}" }) { Fake { error("no exchange") } }.first.isFailure, "no issued id means the registration did not finish")
    }

    @Test fun aWrongStateIsIgnoredAndTheRealAnswerStillCounts() {
        val web = object { var nonce: String? = null }
        PlanSignIn(host, null, Fake { 200 to answer(token(web.nonce)) }).use { s ->
            val asked = query(s.page); web.nonce = asked["nonce"]; val at = asked.getValue("redirect_uri")
            val visitor = thread { assertEquals(400, visit("$at?code=c&state=guess&client_id=x")); assertEquals(404, visit(at.replace("/auth/callback", "/callback"))); visit("$at?code=c&state=${asked["state"]}&client_id=oaiapp_1") }
            assertEquals("user-1", s.await(5000).subject); visitor.join()
        }
        assertFailsWith<IllegalArgumentException> { PlanSignIn("not-an-id") }
    }

    private val held = PlanAccount(host, "oaiapp_1", "user-1", "old-access", "r0", "id", System.currentTimeMillis() + 60_000)
    @Test fun refreshingReplacesEverythingAndNeverPaysAnotherWay() {
        val lasting = held.copy(expires = Long.MAX_VALUE)
        assertSame(lasting, ChatGptPlan.fresh(lasting, Fake { error("not needed") }))
        val web = Fake { 200 to """{"access_token":"new-access","refresh_token":"r2","expires_in":3600}""" }
        val next = ChatGptPlan.fresh(held, web)
        assertEquals(listOf("new-access", "r2", "user-1"), listOf(next.access, next.refresh, next.subject)); assertEquals("refresh_token", web.posts.single().second["grant_type"]); assertNull(web.posts.single().second["scope"])
        // The old token is spent by now. Not reaching the keys must not throw the new one away.
        val blind = object : ChatGptPlan.Web { override fun get(url: String, token: String?): Pair<Int, String> = throw java.io.IOException("offline")
        override fun post(url: String, form: Map<String, String>) = 200 to answer(token(null)) }
        assertEquals("r1" to "id", ChatGptPlan.fresh(held, blind).let { it.refresh to it.idToken })
        assertFailsWith<ChatGptPlan.SignInAgain> { ChatGptPlan.fresh(held, Fake { 400 to """{"error":"refresh_token_reused"}""" }) }
        assertFailsWith<AssistantError>("another person's account") { ChatGptPlan.fresh(held, Fake { 200 to answer(token(null, sub = "user-2")) }) }
        assertTrue(ChatGptPlan.end(held, Fake { 200 to "" }))
        assertTrue("limit" in ChatGptPlan.problem(429, """{"error":{"code":"subscription_sharing_usage_limit_exceeded"}}""")); assertTrue("Nothing was charged elsewhere" in ChatGptPlan.problem(503, "{}"))
        assertTrue("another service" in ChatGptPlan.problem(403, """{"error":{"code":"subscription_sharing_user_not_eligible"}}"""))
    }

    @Test fun theRequestLeavesOutWhatThisRouteRefusesAndWaitsForPermission() {
        val body = Assistant.payload(Request("some words", "Explain", Provider.CHATGPT, "m"))
        assertEquals(setOf("model", "stream", "store", "instructions", "input"), body.keys); assertEquals("false", body["store"].toString())
        val before = Outside.allowed; Outside.allowed = false
        try {
            assertFailsWith<Outside.NotAllowed> { ChatGptPlan.Live.get("https://auth.openai.com/x") }
            assertFailsWith<Outside.NotAllowed> { Assistant.run(Request("some words", "Explain", Provider.CHATGPT, "m"), "t") {} }
            Outside.allowed = true; assertFailsWith<IllegalArgumentException> { ChatGptPlan.Live.get("https://openai.com.example.org/x") }
        } finally { Outside.allowed = before }
    }

    /** A renewal uses up the old token, so the new one is kept when only the check of who it is for could not be made. */
    @Test fun aRenewalThatCannotBeCheckedIsKeptAndOneForSomeoneElseIsNot() {
        val old = PlanAccount(host, "oaiapp_1", "user-1", "old", "r0", "id", 0)
        val fake = Fake { 200 to answer(token(null)) }
        val blind = object : ChatGptPlan.Web by fake { override fun get(url: String, token: String?): Pair<Int, String> = throw AssistantError("Not allowed now") }
        assertEquals("new-access", ChatGptPlan.fresh(old, blind).access)
        assertTrue(runCatching { ChatGptPlan.fresh(old, Fake { 200 to answer(token(null, client = "oaiapp_2")) }) }.isFailure)
    }

    @Test fun cancellingWhileTheAnswerIsOnItsWayEndsItAndKeepsNothing() {
        lateinit var s: PlanSignIn; lateinit var asked: Map<String, String>
        val fake = Fake { form -> if ("token_type_hint" in form) 200 to "" else { s.close(); 200 to answer(token(asked["nonce"])) } }
        s = PlanSignIn(host, null, fake); asked = query(s.page)
        thread { runCatching { visit(asked.getValue("redirect_uri") + "?code=c&state=${asked["state"]}&client_id=oaiapp_1") } }
        assertTrue(runCatching { s.await(5000) }.exceptionOrNull() is PlanSignIn.Declined)
        assertEquals("https://auth.openai.com/revoke", fake.posts.last().first)
    }
}
