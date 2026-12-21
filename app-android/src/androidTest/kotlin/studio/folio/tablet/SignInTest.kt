package studio.folio.tablet

import android.app.ActivityManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.assistant.ChatGptPlan
import folio.assistant.Outside
import folio.uid
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.math.BigInteger
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/** The accounts screen as it is tapped, and the ChatGPT plan on this tablet. OpenAI is stood in for; nothing is contacted. */
class SignInTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val vault = AiVault(ins.targetContext)
    private val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val posts = CopyOnWriteArrayList<Pair<String, Map<String, String>>>()
    private val opened = CopyOnWriteArrayList<String>()
    @Volatile private var nonce = ""
    @Volatile private var refused = 0
    @Volatile private var visits = 0

    private fun b64(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    private fun big(v: BigInteger) = b64(v.toByteArray().dropWhile { it == 0.toByte() }.toByteArray())
    private fun token(): String {
        val head = b64("""{"alg":"RS256","kid":"k1"}""".toByteArray())
        val body = b64(JSONObject().put("iss", "https://auth.openai.com").put("aud", "oaiapp_1").put("sub", "user-1").put("email", "someone@example.com")
            .put("exp", System.currentTimeMillis() / 1000 + 600).put("nonce", nonce).toString().toByteArray())
        return "$head.$body." + b64(Signature.getInstance("SHA256withRSA").run { initSign(keys.private); update("$head.$body".toByteArray()); sign() })
    }
    private val web = object : ChatGptPlan.Web {
        override fun get(url: String, token: String?) = when (url) {
            "https://auth.openai.com/.well-known/openid-configuration" -> 200 to """{"jwks_uri":"https://auth.openai.com/keys","revocation_endpoint":"https://auth.openai.com/revoke"}"""
            "https://auth.openai.com/keys" -> 200 to JSONObject().put("keys", JSONArray().put((keys.public as RSAPublicKey).let { JSONObject().put("kty", "RSA").put("kid", "k1").put("n", big(it.modulus)).put("e", big(it.publicExponent)) })).toString()
            else -> error(url)
        }
        override fun post(url: String, form: Map<String, String>): Pair<Int, String> {
            posts += url to form
            if (url.endsWith("/revoke")) return 200 to ""
            if (refused != 0) return refused to "{}"
            val n = posts.size
            return 200 to JSONObject().put("access_token", "access-$n").put("refresh_token", "refresh-$n").put("id_token", token()).put("expires_in", 3600).put("scope", "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct").toString()
        }
    }
    private class Models(val provider: AiProvider) : AiProviderClient {
        override fun discover() = if (provider != AiProvider.ROUTER) listOf(AiChoice(provider, "fixture", false, "Fixture model", 1000, false)) else
            listOf("openrouter/free" to "Free models", "anthropic/claude-big" to "Claude Big", "anthropic/claude-sonnet-x" to "Claude Sonnet X", "google/gemini-flash-x" to "Gemini Flash X")
                .map { (id, name) -> AiChoice(provider, id, false, name, 1000, false, price = if (id == "openrouter/free") folio.answer.Price("0", "0", from = "OpenRouter") else folio.answer.Price("0.000003", "0.000015", from = "OpenRouter")) }
        override fun stream(choice: AiChoice, question: String, text: String?, png: ByteArray?, emit: (String) -> Unit) = error("Nothing is asked here")
        override fun cancel() {}
    }

    @Before fun free() = assumeTrue("Uses only an emulator without accounts", listOf("CHATGPT.plan", "ROUTER.key", "CLAUDE", "GEMINI.key").all { vault.read(it) == null })
    @After fun tidy() { for (slot in listOf("CHATGPT.plan", "CHATGPT.host")) runCatching { vault.remove(slot) } }

    private inner class On(val run: ActivityScenario<DeskFixtureActivity>) {
        fun act(fn: DeskFixtureActivity.() -> Unit) { run.onActivity { it.fn() } }
        fun DeskFixtureActivity.views(): List<View> {
            val found = mutableListOf<View>()
            fun walk(v: View) { if (v.visibility == View.VISIBLE) { found += v; if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) } }
            directAI.panel?.let(::walk); return found
        }
        fun DeskFixtureActivity.words() = views().filterIsInstance<TextView>().map { it.text.toString() }
        fun waitFor(what: String, check: DeskFixtureActivity.() -> Boolean) {
            val end = SystemClock.uptimeMillis() + 10_000
            while (SystemClock.uptimeMillis() < end) { var ok = false; act { ok = check() }; if (ok) return; SystemClock.sleep(40) }
            var seen = ""; act { seen = words().toString() }; fail("Timed out waiting for $what. Visible: $seen")
        }
        fun says(text: String) = waitFor(text) { words().any { text in it } }
        fun tap(start: String) = act { views().first { it is TextView && it.text.startsWith(start) }.performClick() }
        fun photo(name: String) { ins.waitForIdleSync(); act { val v = directAI.panel!!
            val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); Canvas(b).apply { drawColor(colors.paper); v.draw(this) }
            File(filesDir, "gallery").apply { mkdirs() }.resolve("e-$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } } }
    }

    /** The browser: follows the address back to this tablet with [query]. */
    private fun browser(page: String, query: (Map<String, String>) -> String) {
        opened += page
        val q = URI(page).rawQuery.split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        nonce = q["nonce"].orEmpty()
        Thread {
            val back = URI(q["redirect_uri"] ?: q.getValue("callback_url"))
            Socket("127.0.0.1", back.port).use { s -> s.getOutputStream().write("GET ${back.path}?${query(q)} HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray()); s.getInputStream().readBytes() }
            visits++
        }.start()
    }
    private fun launch(reply: ((Map<String, String>) -> String)?, body: On.() -> Unit) {
        val intent = Intent(ins.targetContext, DeskFixtureActivity::class.java).putExtra("fixture", uid()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<DeskFixtureActivity>(intent).use { run ->
            On(run).apply {
                val end = SystemClock.uptimeMillis() + 10_000
                while (SystemClock.uptimeMillis() < end) { var ok = false; act { ok = status != null && shelf?.isLaidOut == true }; if (ok) break; SystemClock.sleep(40) }
                act {
                    directAI.close(); Outside.allowed = true
                    directAI = AiConnections(this, AiIdentity(this), true).apply {
                        clients = { provider, _ -> Models(provider) }; plan = ChatPlan(vault, web)
                        browse = { page -> if (reply != null) browser(page, reply) else opened += page; true }
                    }
                    directAI.show()
                }
                body()
            }
        }
    }
    private fun awake() = ins.targetContext.getSystemService(ActivityManager::class.java)
        .let { @Suppress("DEPRECATION") it.getRunningServices(50) }.any { it.service.className == SignInService::class.java.name && it.foreground }

    @Test fun everyNameOpensWhenTappedAndSaysWhatIsPossible() = launch(null) {
        says("Where answers come from"); says("Never spend additional money"); photo("list")
        tap("ChatGPT"); says("For ChatGPT Plus and Pro"); says("Continue with ChatGPT"); photo("chatgpt")
        tap("ChatGPT"); waitFor("closed again") { words().none { it.startsWith("Continue with ChatGPT") } }
        tap("Claude"); says("not by apps billed through linked billing"); says("I have a developer key"); photo("claude")
        tap("Gemini"); says("Signing in with Google proves neither access nor cover"); photo("gemini")
        act { assertTrue("OpenRouter waits under Advanced and never stands for Claude or Gemini", words().none { it.startsWith("OpenRouter") || "Use Claude in Folio" in it || "Use Gemini in Folio" in it || "through OpenRouter" in it }) }
        tap("Advanced · optional providers"); tap("OpenRouter"); says("billed separately"); says("Sign in with Google · OpenRouter"); photo("openrouter")
        assertTrue("Looking opens no page and asks no one", opened.isEmpty() && posts.isEmpty())
        act { assertTrue("No dead end, and nobody is sent to another app", words().none { "Setup required" in it || "Claude app" in it || "Gemini app" in it }) }
    }

    @Test fun signsInWithTheirOwnChatGptPlanKeepsItAndEndsIt() = launch({ "code=c1&state=${it["state"]}&client_id=oaiapp_1" }) {
        says("Use your Plus or Pro plan"); tap("ChatGPT"); says("Continue with ChatGPT"); tap("Continue with ChatGPT")
        waitFor("a model of the plan") { directAI.choices().any { it.provider == AiProvider.CHATGPT } }
        says("someone@example.com"); photo("chatgpt-in")
        assertTrue(opened.single().startsWith("https://auth.openai.com/api/accounts/authorize?"))
        assertEquals("authorization_code", posts.single().second["grant_type"])
        assertFalse("Nothing stays awake afterwards", awake())
        // A new window finds it again; a good token is used as it is, and a refused or old one is renewed once and kept.
        val plan = ChatPlan(vault, web)
        assertTrue(plan.state().authorized); assertEquals("access-1", plan.access().token); assertEquals(1, posts.size)
        assertEquals("access-2", plan.access("access-1").token); assertEquals("refresh-1", posts.last().second["refresh_token"])
        assertEquals("access-2", plan.access("access-1").token); assertEquals("Not renewed twice", 2, posts.size)
        // When OpenAI ends it, Folio says so and asks for a new sign-in with the same app id.
        refused = 401; assertTrue(runCatching { plan.access("access-2") }.exceptionOrNull() is ChatGptPlan.SignInAgain); refused = 0
        assertFalse(plan.state().authorized); assertTrue("ended" in plan.state().status)
        plan.signIn().run { assertTrue("client_id=oaiapp_1" in page); close() }
        assertNull(plan.remove()); assertNull(vault.read("CHATGPT.plan")); assertTrue(posts.last().first.endsWith("/revoke"))
    }

    @Test fun sayingNoLeavesNothingAndStrictModeAsksNoOne() = launch({ "error=access_denied&state=${it["state"]}" }) {
        says("Use your Plus or Pro plan"); tap("ChatGPT"); says("Continue with ChatGPT"); tap("Continue with ChatGPT"); says("Sign-in was not finished.")
        assertNull(vault.read("CHATGPT.plan")); assertTrue(posts.isEmpty())
        act { Outside.allowed = false }
        assertTrue(runCatching { ChatPlan(vault, web).access() }.isFailure); assertTrue(posts.isEmpty())
    }

    @Test fun folioStaysAwakeOnlyWhileTheBrowserHasTheSignIn() = launch(null) {
        says("Use your Plus or Pro plan"); tap("Advanced · optional providers"); tap("OpenRouter"); says("Sign in with Google · OpenRouter"); tap("Sign in with Google"); says("Finish on the page that opened")
        waitFor("staying awake") { awake() }
        tap("Cancel sign-in"); says("Sign-in was not finished."); waitFor("at rest again") { !awake() }
        tap("ChatGPT"); says("Continue with ChatGPT"); tap("Continue with ChatGPT"); says("Finish on the page that opened"); waitFor("awake for the other") { awake() }
        act { directAI.close() }; val end = SystemClock.uptimeMillis() + 5000
        while (awake() && SystemClock.uptimeMillis() < end) SystemClock.sleep(50); assertFalse(awake())
    }

    /** Android ends an app whose foreground service stops before it has shown itself, so this crashed instead of saying why. */
    @Test fun withoutABrowserItSaysSoAndASignInEndedAtOnceDoesNoHarm() = launch(null) {
        act { directAI.browse = { false } }
        says("Use your Plus or Pro plan"); tap("ChatGPT"); says("Continue with ChatGPT"); tap("Continue with ChatGPT"); says("No browser is available")
        act { directAI.browse = { true } }
        repeat(5) {
            says("Continue with ChatGPT"); act { directAI.planSignIn(); views().first { it is TextView && it.text.startsWith("Cancel sign-in") }.performClick() }
            says("Sign-in was not finished.")
        }
        SystemClock.sleep(6000)
        waitFor("at rest") { !awake() }; assertNull(vault.read("CHATGPT.plan"))
    }

    @Test fun aLostDeviceNameOrAFailedSaveDoesNotLockAnyoneOut() = launch({ "code=c1&state=${it["state"]}&client_id=oaiapp_1" }) {
        File(ins.targetContext.noBackupFilesDir, "").walk().filter { it.isFile && it.name.endsWith("CHATGPT.host".toByteArray().joinToString("") { b -> "%02x".format(b) }) }.forEach { it.writeBytes(ByteArray(64)) }
        says("Use your Plus or Pro plan"); tap("ChatGPT"); says("Continue with ChatGPT"); tap("Continue with ChatGPT"); says("someone@example.com")
    }

    /** The owner's report: Claude or Gemini through OpenRouter asked for money. OpenRouter is now its own account, chosen on purpose, and only its free models are offered while Never spend additional money is on. */
    @Test fun openRouterNeverStandsForClaudeOrGeminiAndOnlyFreeModelsAreOfferedByDefault() {
        try {
            launch({ "code=one&state=${it["state"]}" }) {
                act { directAI.signIns = { folio.assistant.RouterSignIn { 200 to "{\"key\":\"sk-or-v1-${"0f".repeat(32)}\"}" } } }
                says("Where answers come from"); tap("Advanced · optional providers"); tap("OpenRouter"); tap("Sign in with Google · OpenRouter")
                waitFor("signed in and listed") { var n = 0; run.onActivity { n = it.directAI.choices().size }; n > 0 }; photo("router-in")
                act {
                    assertEquals("only the free model while Never spend additional money is on", listOf("openrouter/free"), directAI.choices().map { it.model })
                    assertTrue("the OpenRouter sign-in is never Claude's or Gemini's", directAI.choices().none { it.provider == AiProvider.CLAUDE || it.provider == AiProvider.GEMINI })
                    prefs.edit().putBoolean("ai.noSpend", false).commit()
                    val routed = directAI.choices().filter { it.model.startsWith("anthropic/") || it.model.startsWith("google/") }
                    assertTrue(routed.isNotEmpty()); assertTrue(routed.all { it.provider == AiProvider.ROUTER && directAI.cost(it) == RouteCost.SEPARATE })
                    prefs.edit().remove("ai.noSpend").commit()
                }
                assertEquals("one sign-in page, for OpenRouter only", 1, opened.size)
            }
        } finally { vault.remove("ROUTER.key") }
    }
}
