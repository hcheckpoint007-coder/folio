package studio.folio.tablet

import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import studio.folio.tablet.AiProvider.*
import java.util.concurrent.TimeUnit

class AiProviderTest {
    private val server = MockWebServer()
    private val requests = mutableListOf<Request>()
    private val local = AiHttp.http.newBuilder()
        .callTimeout(4, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val request = chain.request()
            requests += request
            // Never resolve or connect to any production host, even when a test fails.
            val url = server.url(request.url.encodedPath).newBuilder().query(request.url.query).build()
            chain.proceed(request.newBuilder().url(url).build())
        }.build()

    @Before fun start() { server.start(); folio.assistant.Outside.allowed = true }
    @After fun end() { server.shutdown(); folio.assistant.Outside.allowed = false }

    /** The default of a new install: the request is refused here, before anything is opened. */
    @Test fun nothingIsSentUntilOutsideAiIsAllowed() {
        folio.assistant.Outside.allowed = false
        issue(AiIssue.OFF) { client(CLAUDE).discover() }
        assertEquals(0, server.requestCount)
    }
    private fun client(provider: AiProvider) = AiHttp(provider, { true }, {
        AiAccess("mock-credential", if (provider == GEMINI) "mock-project" else null)
    }, local)
    private fun events(vararg frames: String) = server.enqueue(MockResponse()
        .setHeader("Content-Type", "text/event-stream; charset=utf-8")
        .setChunkedBody(frames.joinToString("") { "data: $it\r\n\r\n" }, 7))
    private fun issue(expected: AiIssue, block: () -> Unit) {
        val error = assertThrows(AiFailure::class.java, block)
        assertEquals(expected, error.issue)
        assertFalse(error.toString().contains("mock-credential"))
    }
    private val delta = """{"type":"response.output_text.delta","delta":"Aβ"}"""
    private val done = """{"type":"response.completed"}"""
    private val choice = AiChoice(CHATGPT, "visible", true)

    @Test fun accidentalForeignAndPrivilegedPastesStayLocal() {
        assertTrue(looksLikeClaudeKey("sk-ant-fixture-only"))
        for (invalid in listOf("sk-project-fixture-only", "unrelated-fixture", "sk-ant-admin-fixture",
            "sk-ant-oat-fixture", "sk-ant-sid-fixture", "sk-ant-contains spaces", "sk-ant-\nfixture-only")) {
            assertFalse(looksLikeClaudeKey(invalid))
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun oneAccountListsAShortChoiceWithTheFreeOneFirstAndAnswers() {
        val client = client(ROUTER)
        fun model(id: String, vararg input: String, out: String = "text") = """{"id":"$id","name":"N $id","architecture":{"input_modalities":[${input.joinToString(",") { "\"$it\"" }}],"output_modalities":["$out"]}}"""
        server.enqueue(MockResponse().setBody("""{"data":[${(listOf(model("openai/gpt-x", "text", "image"), model("other/y", "text"), model("maker/painter", "text", out = "image"),
            model("maker/small:free", "text"), model("openrouter/free", "text", "image"), model("bad id", "text")) + (1..30).map { model("anthropic/claude-$it", "text", "image") }).joinToString(",")}]}"""))
        val models = client.discover()
        assertEquals("openrouter/free", models.first().model)
        assertEquals(9, models.count { it.model.startsWith("anthropic/") })
        assertTrue(models.any { it.model == "maker/small:free" && !it.vision } && models.any { it.model == "openai/gpt-x" && it.vision })
        assertTrue(models.none { it.model in listOf("maker/painter", "bad id") })
        assertEquals("/models", server.takeRequest().path!!.substringBefore('?').let { "/" + it.substringAfterLast('/') })
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(": OPENROUTER PROCESSING\n\n" +
            """data: {"choices":[{"delta":{"role":"assistant","content":""},"finish_reason":null}]}""" + "\n\n: OPENROUTER PROCESSING\n\n" +
            """data: {"choices":[{"delta":{"content":"Aβ","reasoning":"hidden"},"finish_reason":null}]}""" + "\n\n" +
            """data: {"choices":[{"delta":{"content":null},"finish_reason":"stop"}]}""" + "\n\n" + """data: {"choices":[],"usage":{"total_tokens":3}}""" + "\n\ndata: [DONE]\n\n"))
        val answer = StringBuilder()
        client.stream(models.first(), "Explain", "selected", byteArrayOf(1, 2)) { answer.append(it) }
        assertEquals("Aβ", answer.toString())
        val sent = server.takeRequest(); val body = JSONObject(sent.body.readUtf8())
        assertEquals("Bearer mock-credential", sent.getHeader("Authorization"))
        val parts = body.getJSONArray("messages").getJSONObject(1).getJSONArray("content")
        assertTrue(parts.getJSONObject(1).getJSONObject("image_url").getString("url").startsWith("data:image/png;base64,"))
        assertTrue("selected" in parts.getJSONObject(0).getString("text"))
    }

    @Test fun oneAccountSaysWhenCreditIsMissingOrTheAnswerBreaksOff() {
        val model = AiChoice(ROUTER, "openrouter/free", true)
        server.enqueue(MockResponse().setResponseCode(402).setBody("""{"error":{"code":402,"message":"Insufficient credits"}}"""))
        issue(AiIssue.BILLING) { client(ROUTER).stream(model, "Explain", "x", null) {} }
        events("""{"choices":[{"delta":{"content":"half"}}]}""", """{"error":{"code":502,"message":"gone"},"choices":[{"delta":{"content":""},"finish_reason":"error"}]}""")
        issue(AiIssue.SERVER) { client(ROUTER).stream(model, "Explain", "x", null) {} }
        events("""{"choices":[{"delta":{"content":"half"},"finish_reason":"length"}]}""", "[DONE]")
        issue(AiIssue.INCOMPLETE) { client(ROUTER).stream(model, "Explain", "x", null) {} }
        events("""{"choices":[{"delta":{"content":"half"}}]}""", "[DONE]")
        issue(AiIssue.INCOMPLETE) { client(ROUTER).stream(model, "Explain", "x", null) {} }
    }

    @Test fun planUsesOnlyListedModelsAndCompletes() {
        val client = client(CHATGPT)
        server.enqueue(MockResponse().setBody("""{"models":[
            {"visibility":"hide","slug":"other"},
            {"visibility":"list","display_name":"Shown","slug":"visible","input_modalities":["image"]}]}"""))
        val model = client.discover().single()
        assertEquals("Shown", model.display)
        assertTrue(model.vision)
        assertEquals("https://api.openai.com/v1/models", requests.single().url.toString())
        events(delta, done)
        val answer = StringBuilder()
        client.stream(model, "Explain", "selected", byteArrayOf(1, 2)) { answer.append(it) }
        assertEquals("Aβ", answer.toString())
        server.takeRequest()
        val req = server.takeRequest()
        assertEquals("/v1/responses", req.path)
        assertEquals("Bearer mock-credential", req.getHeader("Authorization"))
        assertNull(req.getHeader("x-goog-user-project"))
        val body = JSONObject(req.body.readUtf8())
        assertFalse(body.getBoolean("store"))
        assertTrue(body.getBoolean("stream"))
        assertEquals("visible", body.getString("model"))
        val parts = body.getJSONArray("input").getJSONObject(0).getJSONArray("content")
        assertTrue(parts.getJSONObject(0).getString("text").endsWith("selected"))
        assertEquals("data:image/png;base64,AQI=", parts.getJSONObject(1).getString("image_url"))
        assertFalse(body.has("tools"))
    }

    @Test fun anthropicSendsPersonalCredentialAndImageOnlyToMessages() {
        val client = client(CLAUDE)
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"claude-test","capabilities":{"image_input":{"supported":true}}}]}"""))
        val model = client.discover().single()
        assertTrue(model.vision)
        events("""{"type":"ping"}""",
            """{"type":"content_block_delta","delta":{"type":"text_delta","text":"OK"}}""",
            """{"type":"message_delta","delta":{"stop_reason":"end_turn"}}""",
            """{"type":"message_stop"}""")
        val answer = StringBuilder()
        client.stream(model, "Transcribe", null, byteArrayOf(7)) { answer.append(it) }
        assertEquals("OK", answer.toString())
        assertEquals("https://api.anthropic.com/v1/messages", requests.last().url.toString())
        repeat(2) {
            val req = server.takeRequest()
            assertEquals("2026-10-21", req.getHeader("anthropic-version"))
            assertEquals("Bearer mock-credential", req.getHeader("Authorization"))
            if (it == 1) {
                val raw = req.body.readUtf8()
                assertFalse(raw.contains("mock-credential"))
                val image = JSONObject(raw).getJSONArray("messages").getJSONObject(0)
                    .getJSONArray("content").getJSONObject(0).getJSONObject("source")
                assertEquals("image/png", image.getString("media_type"))
                assertEquals("Bw==", image.getString("data"))
            }
        }
    }

    @Test fun geminiScopesProjectAndOmitsThoughts() {
        val client = client(GEMINI)
        server.enqueue(MockResponse().setBody("""{"models":[
            {"name":"models/gemini-a","supportedGenerationMethods":["embedContent"]},
            {"name":"models/gemini-b","supportedGenerationMethods":["generateContent"]}]}"""))
        val model = client.discover().single()
        events("""{"candidates":[{"content":{"parts":[{"thought":true,"text":"hidden"},{"text":"reply"}]},"finishReason":"STOP"}]}""")
        val answer = StringBuilder()
        client.stream(model, "Explain", null, byteArrayOf(1)) { answer.append(it) }
        assertEquals("reply", answer.toString())
        assertEquals("https://generativelanguage.googleapis.com/v1beta/models/gemini-b:streamGenerateContent?alt=sse",
            requests.last().url.toString())
        repeat(2) {
            val req = server.takeRequest()
            assertEquals("mock-project", req.getHeader("x-goog-user-project"))
            assertEquals("Bearer mock-credential", req.getHeader("Authorization"))
            if (it == 1) assertTrue(req.body.readUtf8().contains("inlineData"))
        }
    }

    @Test fun typedFailuresRedactServerBodiesAndRejectRedirects() {
        for ((status, issue) in listOf(401 to AiIssue.AUTH, 403 to AiIssue.ACCESS, 429 to AiIssue.LIMIT,
            500 to AiIssue.SERVER, 503 to AiIssue.SERVER, 307 to AiIssue.MALFORMED)) {
            server.enqueue(MockResponse().setResponseCode(status).setHeader("Location", "https://invalid.invalid/")
                .setHeader("Retry-After", "0").setBody("""{"error":{"message":"mock-credential"}}"""))
            issue(issue) { client(CHATGPT).stream(choice, "test", null, null) {} }
        }
        assertEquals(6, server.requestCount)
    }

    @Test fun aRefusedTokenIsRenewedOnceAndOnlyBeforeAnyAnswer() {
        val used = mutableListOf<String>()
        fun renewing() = AiHttp(CHATGPT, { true }, { AiAccess("expired-early") }, local, renew = { refused ->
            used += refused.token
            AiAccess("renewed")
        })
        server.enqueue(MockResponse().setResponseCode(401))
        events(delta, done)
        val answer = StringBuilder()
        val first = renewing()
        first.stream(choice, "test", null, null) { answer.append(it) }
        assertEquals("Aβ", answer.toString())
        assertFalse(first.refusedAfterRenewal)
        assertEquals("Bearer expired-early", server.takeRequest().getHeader("Authorization"))
        assertEquals("Bearer renewed", server.takeRequest().getHeader("Authorization"))
        repeat(2) { server.enqueue(MockResponse().setResponseCode(401)) }
        val second = renewing()
        issue(AiIssue.AUTH) { second.stream(choice, "test", null, null) {} }
        assertTrue(second.refusedAfterRenewal)
        assertEquals(listOf("expired-early", "expired-early"), used)
        // Work may already be charged once a stream has started, so it is never repeated.
        events(delta, """{"type":"response.failed","response":{"error":{"code":"invalid_token"}}}""")
        val third = renewing()
        issue(AiIssue.AUTH) { third.stream(choice, "test", null, null) {} }
        assertFalse(third.refusedAfterRenewal)
        assertEquals(5, server.requestCount)
        // A personal key has nothing to renew.
        server.enqueue(MockResponse().setResponseCode(401))
        val key = AiHttp(GEMINI, { true }, { AiAccess("personal-fixture", personalKey = true) }, local, renew = { error("renewed a key") })
        issue(AiIssue.AUTH) { key.discover() }
        assertEquals(6, server.requestCount)
    }

    @Test fun renewalStopsWhenTheSelectionBecomesPrivate() {
        var allowed = true
        val client = AiHttp(CHATGPT, { true }, { AiAccess("expired") }, local, { allowed }, {
            allowed = false
            AiAccess("renewed")
        })
        server.enqueue(MockResponse().setResponseCode(401))
        issue(AiIssue.STALE) { client.stream(choice, "test", "selection", null) {} }
        assertEquals(1, server.requestCount)
    }

    @Test fun documentedErrorCodesNameTheRightNextStep() {
        fun http(provider: AiProvider, status: Int, body: String, expected: AiIssue) {
            server.enqueue(MockResponse().setResponseCode(status).setBody("""{"error":$body}"""))
            issue(expected) { client(provider).discover() }
        }
        for ((code, expected) in listOf(
            "subscription_sharing_usage_unavailable" to AiIssue.SERVER, "user_unavailable" to AiIssue.SERVER,
            "subscription_sharing_user_not_eligible" to AiIssue.ACCESS, "chatpass_v2_not_enabled" to AiIssue.ACCESS,
            "route_not_supported" to AiIssue.ACCESS, "unsupported_capability" to AiIssue.CONTENT,
            "subscription_sharing_usage_limit_exceeded" to AiIssue.LIMIT, "subscription_sharing_invalid_user" to AiIssue.AUTH)) {
            events("""{"type":"response.failed","response":{"error":{"code":"$code"}}}""")
            issue(expected) { client(CHATGPT).stream(choice, "test", null, null) {} }
        }
        http(CHATGPT, 503, """{"code":"subscription_sharing_usage_unavailable"}""", AiIssue.SERVER)
        http(GEMINI, 400, """{"code":400,"status":"FAILED_PRECONDITION"}""", AiIssue.BILLING)
        http(GEMINI, 403, """{"code":403,"status":"PERMISSION_DENIED"}""", AiIssue.ACCESS)
        http(GEMINI, 429, """{"code":429,"status":"RESOURCE_EXHAUSTED"}""", AiIssue.LIMIT)
        http(GEMINI, 400, """{"code":400,"status":"INVALID_ARGUMENT"}""", AiIssue.CONTENT)
        http(GEMINI, 400, """{"code":400,"status":"INVALID_ARGUMENT","details":[{"reason":"API_KEY_INVALID"}]}""", AiIssue.AUTH)
        http(CLAUDE, 400, """{"type":"invalid_request_error","message":"mock-credential"}""", AiIssue.REQUEST)
        http(CLAUDE, 402, """{"type":"billing_error"}""", AiIssue.BILLING)
        http(CLAUDE, 413, """{"type":"request_too_large"}""", AiIssue.CONTENT)
        http(CLAUDE, 429, """{"type":"rate_limit_error"}""", AiIssue.LIMIT)
        http(CLAUDE, 429, """{"type":"rate_limit_error","details":{"error_code":"enforced_spend_limit_reached"}}""", AiIssue.BILLING)
        for ((type, expected) in listOf("overloaded_error" to AiIssue.SERVER, "timeout_error" to AiIssue.TIMEOUT,
            "not_found_error" to AiIssue.MODEL, "something_new" to AiIssue.MALFORMED)) {
            events("""{"type":"error","error":{"type":"$type"}}""")
            issue(expected) { client(CLAUDE).stream(AiChoice(CLAUDE, "claude-test", true), "test", null, null) {} }
        }
    }

    @Test fun claudeReadsEveryModelPageAndLeavesRoomForThinking() {
        val client = client(CLAUDE)
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"claude-a","max_tokens":128000,
            "capabilities":{"effort":{"supported":true,"low":{"supported":true}}}}],"has_more":true,"last_id":"claude-a"}"""))
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"claude-b","max_tokens":4096}],"has_more":false,"last_id":"claude-b"}"""))
        val (large, small) = client.discover()
        server.takeRequest()
        assertEquals("/v1/models?limit=1000&after_id=claude-a", server.takeRequest().path)
        fun payload(model: AiChoice): JSONObject {
            events("""{"type":"message_delta","delta":{"stop_reason":"refusal"}}""")
            issue(AiIssue.CONTENT) { client.stream(model, "test", null, null) {} }
            return JSONObject(server.takeRequest().body.readUtf8())
        }
        val modern = payload(large)
        assertEquals(16000, modern.getInt("max_tokens"))
        assertEquals("low", modern.getJSONObject("output_config").getString("effort"))
        assertFalse(modern.has("thinking"))
        val older = payload(small)
        assertEquals(4096, older.getInt("max_tokens"))
        assertFalse(older.has("output_config"))
    }

    @Test fun aPersonalGeminiKeyUsesItsOwnHeaderAndNeverTheUrl() {
        val client = AiHttp(GEMINI, { true }, { AiAccess("personal-fixture", personalKey = true) }, local)
        server.enqueue(MockResponse().setBody("""{"models":[{"name":"models/gemini-b","supportedGenerationMethods":["generateContent"]}]}"""))
        client.discover()
        val request = server.takeRequest()
        assertEquals("personal-fixture", request.getHeader("x-goog-api-key"))
        assertNull(request.getHeader("Authorization"))
        assertNull(request.getHeader("x-goog-user-project"))
        assertFalse(requests.single().url.toString().contains("personal-fixture"))
        assertTrue(looksLikeGeminiKey("fixture-only-not-a-real-key"))
        for (other in listOf("short", "sk-ant-fixture-only-value", "ya29.fixture-only-access-token",
            "GOCSPX-fixture-only-secret", "123456789-fixture.apps.googleusercontent.com", "fixture only with spaces")) {
            assertFalse(looksLikeGeminiKey(other))
        }
    }

    @Test fun malformedOrIncompleteStreamsNeverSucceed() {
        for ((frames, issue) in listOf(listOf(delta) to AiIssue.INCOMPLETE,
            listOf(done) to AiIssue.INCOMPLETE, listOf("{") to AiIssue.MALFORMED,
            listOf(delta, """{"type":"response.failed","response":{"error":{"code":"subscription_sharing_usage_limit_exceeded"}}}""") to AiIssue.LIMIT)) {
            events(*frames.toTypedArray())
            issue(issue) { client(CHATGPT).stream(choice, "test", null, null) {} }
        }
    }

    @Test fun missingVisionAndBlockedContentAreExplicit() {
        val chat = client(CHATGPT)
        server.enqueue(MockResponse().setBody("""{"models":[{"visibility":"list","slug":"text-only"}]}"""))
        val limited = chat.discover().single()
        assertFalse(limited.vision)
        issue(AiIssue.CONTENT) { chat.stream(limited, "test", null, byteArrayOf(1)) {} }
        val claude = client(CLAUDE)
        events("""{"type":"message_delta","delta":{"stop_reason":"max_tokens"}}""")
        issue(AiIssue.INCOMPLETE) { claude.stream(AiChoice(CLAUDE, "claude-test", true), "test", null, null) {} }
        val gemini = client(GEMINI)
        events("""{"promptFeedback":{"blockReason":"SAFETY"}}""")
        issue(AiIssue.CONTENT) { gemini.stream(AiChoice(GEMINI, "gemini-test", true), "test", null, null) {} }
        assertEquals(3, server.requestCount)
    }

    @Test fun bearerStaysAtOriginalOriginAndDoesNotFollowRedirects() {
        assertFalse(AiHttp.http.followRedirects)
        assertFalse(AiHttp.http.followSslRedirects)
        assertFalse(AiHttp.http.retryOnConnectionFailure)
        val destination = MockWebServer()
        destination.start()
        destination.use {
            server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", it.url("/elsewhere")))
            issue(AiIssue.MALFORMED) { client(CLAUDE).discover() }
            assertEquals(0, it.requestCount)
        }
    }

    @Test fun cancellingDuringStreamDropsAllLaterEvents() {
        val client = client(CHATGPT)
        events(delta, delta, done)
        var chunks = 0
        issue(AiIssue.CANCELLED) {
            client.stream(choice, "test", null, null) { chunks++; client.cancel() }
        }
        assertEquals(1, chunks)
    }

    @Test fun offlineOrInvalidChoiceNeverConnects() {
        val offline = AiHttp(GEMINI, { false }, { error("should not access credential") }, local)
        issue(AiIssue.OFFLINE) { offline.discover() }
        val client = client(CHATGPT)
        issue(AiIssue.MODEL) { client.stream(AiChoice(CHATGPT, "../", true), "test", null, null) {} }
        issue(AiIssue.MODEL) { client.stream(AiChoice(GEMINI, "unused", true), "test", null, null) {} }
        issue(AiIssue.CONTENT) { client.stream(AiChoice(CHATGPT, "text", false), "test", null, byteArrayOf(1)) {} }
        client.cancel()
        issue(AiIssue.CANCELLED) { client.discover() }
        assertEquals(0, server.requestCount)
        assertTrue(requests.isEmpty())
        assertFalse(AiAccess("mock-credential").toString().contains("mock-credential"))
    }

    @Test fun privateRevisionDuringAuthorizationNeverReachesTransport() {
        var allowed=true
        val blocked=AiHttp(GEMINI, { true }, {
            allowed=false
            AiAccess("mock-credential","mock-project")
        }, stillAllowed={allowed},calls=okhttp3.Call.Factory { throw AssertionError("dispatched stale content") })
        issue(AiIssue.STALE) {
            blocked.stream(AiChoice(GEMINI,"gemini-test",true),"Explain","selection",null) {}
        }
        assertEquals(0,server.requestCount)
    }
}
