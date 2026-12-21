package studio.folio.tablet

import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.ResponseBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import java.util.Base64
import java.util.concurrent.TimeUnit

internal class AiChoice(val provider: AiProvider, val model: String, val vision: Boolean,
                        val display: String = model, val outputLimit: Int = 0, val lowEffort: Boolean = false,
                        /** As the service lists it. Null when it does not say. */ val price: folio.answer.Price? = null) {
    val label get() = "${provider.label} · $display" + if (vision) "" else " · Text only"
}

internal enum class AiIssue(val detail: String) {
    AUTH("Reauthorization needed. Reconnect or replace the key."),
    ACCESS("AI access unavailable. Check model permissions and project settings."),
    BILLING("Your account does not cover this request."),
    LIMIT("Quota or rate limit reached. Check usage or try later."),
    OFFLINE("Offline. Check the network and try again."),
    TIMEOUT("Timed out. Check usage before retrying."),
    SERVER("Service unavailable. Check usage before retrying later."),
    MODEL("No compatible model. Check access again or choose a different model."),
    REQUEST("Request refused. Your account may not cover it, or the selection is too large."),
    CONTENT("Unsupported or blocked content. Try a smaller selection or reviewed text."),
    STALE("The selection changed or became private. Select it again."),
    INCOMPLETE("Incomplete answer. Check usage before retrying."),
    MALFORMED("Invalid provider response. Check usage before retrying."),
    CANCELLED("Stopped."),
    OFF("Folio is set never to contact AI services. Change this in Settings to ask."),
    STORAGE("Could not unlock the credential. Disconnect and reconnect."),
    NETWORK("Connection failed. Check the network and usage before retrying.")
}

internal class AiFailure(val issue: AiIssue) : Exception(issue.detail)

internal interface AiProviderClient {
    fun discover(): List<AiChoice>
    fun stream(choice: AiChoice, question: String, text: String?, png: ByteArray?, emit: (String) -> Unit)
    /** Pages the service said it found, in its own list. Empty when it did not search. */
    val pages: List<folio.answer.Page> get() = emptyList()
    fun cancel()
}

private fun fail(issue: AiIssue): Nothing = throw AiFailure(issue)
private fun json(vararg entries: Pair<String, Any>) = JSONObject().apply {
    for ((key, value) in entries) put(key, value)
}
private fun JSONArray?.includes(value: String) = this != null && (0 until length()).any { optString(it) == value }

/** What a request used, as the service reports it. Figures it does not give stay unknown. */
internal class Used(var input: Int? = null, var output: Int? = null, var cost: Double? = null)
/** How far a request got. Only one that was answered can have cost anything, and one with no answer may have. */
internal enum class Reached { NOT_SENT, SENT, REFUSED, ANSWERED }

private const val INSTRUCTIONS = folio.answer.Prompt.SYSTEM

/** A single cancellable operation. No cookies, auth redirects, logging or saved history. Only an
 * HTTP 401, which is refused before any work or charge, is repeated, once, with a renewed token. */
internal class AiHttp(private val provider: AiProvider, private val online: () -> Boolean,
                      private val access: () -> AiAccess, private val calls: Call.Factory = http,
                      private val stillAllowed: () -> Boolean = { true },
                      private val renew: ((AiAccess) -> AiAccess)? = null) : AiProviderClient {
    val used = Used()
    private val listed = java.util.Collections.synchronizedMap(LinkedHashMap<String, folio.answer.Page>())
    override val pages get() = synchronized(listed) { listed.values.toList() }
    @Volatile var reached = Reached.NOT_SENT
        private set
    companion object {
        internal val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).readTimeout(90, TimeUnit.SECONDS)
            .callTimeout(300, TimeUnit.SECONDS).build()
        private const val MAX_FRAME = 1024L * 1024
        // Thinking counts toward this ceiling, so a small one can end before any visible answer.
        private const val MAX_OUTPUT = 16_000
        private val modelId = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
        /** OpenRouter names a model "maker/model", sometimes with ":variant". Such a name is only ever sent in a request's body. */
        private val routedId = Regex("[~A-Za-z0-9][A-Za-z0-9._:/~-]{0,159}")
        /** Enough for a long answer. OpenRouter refuses a request whose ceiling costs more than the credit left, so it stays modest. */
        const val ROUTED_OUTPUT = 6_000
    }

    /** Lets the model read the web for this one request. Only OpenRouter offers it here, and it costs credit even with a free model. */
    var web = false

    @Volatile private var cancelled = false
    @Volatile private var call: Call? = null
    /** True when a renewed credential was refused too, so only the owner can restore access. */
    @Volatile var refusedAfterRenewal = false
        private set
    private class Unauthorized : Exception()
    override fun cancel() {
        cancelled = true
        call?.cancel()
    }
    private fun checkActive() { if (cancelled) fail(AiIssue.CANCELLED) }

    private fun named(id: String) = (if (provider == AiProvider.ROUTER) routedId else modelId).matches(id)

    private val base = when (provider) {
        AiProvider.ROUTER -> "https://openrouter.ai/api/v1"
        AiProvider.CHATGPT -> "https://api.openai.com/v1"
        AiProvider.GEMINI -> "https://generativelanguage.googleapis.com/v1beta"
        AiProvider.CLAUDE -> "https://api.anthropic.com/v1"
    }

    private fun <T> request(path: String, payload: JSONObject?, read: (ResponseBody) -> T): T {
        checkActive()
        // Before anything else: finding the credential can already mean asking Google or OpenAI for a new one.
        if (!folio.assistant.Outside.allowed) fail(AiIssue.OFF)
        if (!online()) fail(AiIssue.OFFLINE)
        val credential = access()
        return try { send(path, payload, credential, renew != null && !credential.personalKey, read) }
        catch (_: Unauthorized) {
            checkActive()
            // Renewing a sign-in contacts the provider too: permission is looked at again first.
            if (!folio.assistant.Outside.allowed || !stillAllowed()) fail(AiIssue.STALE)
            val next = checkNotNull(renew)(credential)
            try { send(path, payload, next, false, read) }
            catch (error: AiFailure) {
                refusedAfterRenewal = error.issue == AiIssue.AUTH
                throw error
            }
        }
    }

    private fun <T> send(path: String, payload: JSONObject?, credential: AiAccess, renewable: Boolean,
                         read: (ResponseBody) -> T): T {
        checkActive()
        if (credential.token.isBlank()) fail(AiIssue.AUTH)
        val request = Request.Builder().url("$base/$path")
        if (provider == AiProvider.GEMINI && credential.personalKey) request.header("x-goog-api-key", credential.token)
        else request.header("Authorization", "Bearer ${credential.token}")
        when (provider) {
            AiProvider.CLAUDE -> request.header("anthropic-version", "2026-10-21")
            AiProvider.GEMINI -> if (!credential.personalKey) request.header("x-goog-user-project",
                credential.project?.takeIf(String::isNotBlank) ?: fail(AiIssue.ACCESS))
            AiProvider.ROUTER -> request.header("X-OpenRouter-Title", "Folio")
            AiProvider.CHATGPT -> Unit
        }
        if (payload != null) {
            // A one-shot body also prevents OkHttp's automatic follow-up on 503 Retry-After: 0.
            val bytes = payload.toString().toByteArray()
            request.header("Accept", "text/event-stream").post(object : RequestBody() {
                override fun contentType() = "application/json".toMediaType()
                override fun contentLength() = bytes.size.toLong()
                override fun isOneShot() = true
                override fun writeTo(sink: BufferedSink) { sink.write(bytes) }
            })
        }
        // Authorization and compression can take seconds. Revalidate the
        // original revision after both, immediately before dispatch.
        checkActive()
        if (!stillAllowed()) fail(AiIssue.STALE)
        val active = calls.newCall(request.build())
        call = active
        checkActive()
        try {
            reached = Reached.SENT
            return active.execute().use { response ->
                reached = if (response.isSuccessful) Reached.ANSWERED else if (response.code in 400..499) Reached.REFUSED else Reached.SENT
                checkActive()
                if (response.code == 401 && renewable) throw Unauthorized()
                if (!response.isSuccessful) {
                    val error = runCatching { JSONObject(response.peekBody(8192).string()).optJSONObject("error") }.getOrNull()
                    fail(problem(response.code, error))
                }
                val body = response.body ?: fail(AiIssue.MALFORMED)
                if (payload != null && body.contentType()?.subtype != "event-stream") fail(AiIssue.MALFORMED)
                read(body).also { checkActive() }
            }
        } catch (_: JSONException) { fail(AiIssue.MALFORMED) }
        catch (_: UnknownHostException) { fail(AiIssue.OFFLINE) }
        catch (_: InterruptedIOException) { checkActive(); fail(AiIssue.TIMEOUT) }
        catch (_: IOException) { checkActive(); fail(AiIssue.NETWORK) }
        finally { call = null }
    }

    // Branch on documented codes and statuses only. Provider messages are never parsed or shown.
    private fun problem(status: Int, error: JSONObject?): AiIssue {
        val type = error?.optString("type").orEmpty()
        val known = when (provider) {
            AiProvider.ROUTER -> null  // Its codes are the HTTP statuses read below.
            AiProvider.CHATGPT -> when (val code = (error?.opt("code") as? String).orEmpty().removePrefix("subscription_sharing_")) {
                "usage_limit_exceeded", "rate_limit_exceeded", "insufficient_quota" -> AiIssue.LIMIT
                "usage_unavailable", "user_unavailable", "server_error" -> AiIssue.SERVER
                "user_not_eligible", "route_not_supported" -> AiIssue.ACCESS
                "unsupported_capability", "invalid_prompt", "context_length_exceeded" -> AiIssue.CONTENT
                "invalid_user", "invalid_token" -> AiIssue.AUTH
                "model_not_found" -> AiIssue.MODEL
                else -> if (code.startsWith("chatpass_v2_")) AiIssue.ACCESS else null
            }
            AiProvider.CLAUDE -> when (type) {
                "authentication_error" -> AiIssue.AUTH
                "billing_error" -> AiIssue.BILLING
                "permission_error" -> AiIssue.ACCESS
                "not_found_error" -> AiIssue.MODEL
                "request_too_large" -> AiIssue.CONTENT
                "rate_limit_error" -> if (error?.optJSONObject("details")?.optString("error_code") ==
                    "enforced_spend_limit_reached") AiIssue.BILLING else AiIssue.LIMIT
                "timeout_error" -> AiIssue.TIMEOUT
                "api_error", "overloaded_error" -> AiIssue.SERVER
                // This type also covers an account without credits, so name both causes.
                "invalid_request_error" -> AiIssue.REQUEST
                else -> null
            }
            AiProvider.GEMINI -> {
                val details = error?.optJSONArray("details")
                val reasons = (0 until (details?.length() ?: 0)).map { details?.optJSONObject(it)?.optString("reason") }
                if ("API_KEY_INVALID" in reasons) AiIssue.AUTH else when (error?.optString("status")) {
                    "UNAUTHENTICATED" -> AiIssue.AUTH
                    "PERMISSION_DENIED" -> AiIssue.ACCESS
                    "FAILED_PRECONDITION" -> AiIssue.BILLING
                    "RESOURCE_EXHAUSTED" -> AiIssue.LIMIT
                    "NOT_FOUND" -> AiIssue.MODEL
                    "INVALID_ARGUMENT" -> AiIssue.CONTENT
                    "DEADLINE_EXCEEDED" -> AiIssue.TIMEOUT
                    "INTERNAL", "UNAVAILABLE" -> AiIssue.SERVER
                    else -> null
                }
            }
        }
        return known ?: when {
            status == 401 -> AiIssue.AUTH
            status == 402 -> AiIssue.BILLING
            status == 403 -> AiIssue.ACCESS
            status == 404 -> AiIssue.MODEL
            status == 408 -> AiIssue.TIMEOUT
            status == 429 -> AiIssue.LIMIT
            status in listOf(400, 413, 422) -> AiIssue.CONTENT
            status >= 500 -> AiIssue.SERVER
            else -> AiIssue.MALFORMED
        }
    }

    override fun discover(): List<AiChoice> {
        val path = when (provider) {
            AiProvider.ROUTER,
            AiProvider.CHATGPT -> "models"
            AiProvider.GEMINI -> "models?pageSize=1000"
            AiProvider.CLAUDE -> "models?limit=1000"
        }
        val result = mutableListOf<AiChoice>()
        var next: String? = path
        var pages = 0
        while (next != null && pages++ < 5) next = request(next, null) { body ->
            val source = body.source()
            if (source.request(4 * MAX_FRAME)) fail(AiIssue.MALFORMED)
            val page = JSONObject(source.readUtf8())
            val array = page.getJSONArray(if (provider == AiProvider.CLAUDE || provider == AiProvider.ROUTER) "data" else "models")
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                val id: String
                val vision: Boolean
                when (provider) {
                    AiProvider.ROUTER -> {
                        id = item.getString("id")
                        val shape = item.optJSONObject("architecture")
                        if (shape?.optJSONArray("output_modalities")?.includes("text") == false) continue
                        vision = shape?.optJSONArray("input_modalities").includes("image")
                    }
                    AiProvider.CHATGPT -> {
                        if (item.optString("visibility") != "list") continue
                        id = item.getString("slug")
                        vision = item.optJSONArray("input_modalities").includes("image")
                    }
                    AiProvider.CLAUDE -> {
                        id = item.getString("id")
                        if (!id.startsWith("claude-")) continue
                        vision = item.optJSONObject("capabilities")?.optJSONObject("image_input")
                            ?.optBoolean("supported") == true
                    }
                    AiProvider.GEMINI -> {
                        if (!item.optJSONArray("supportedGenerationMethods").includes("generateContent")) continue
                        id = item.getString("name").removePrefix("models/")
                        if (!id.startsWith("gemini-") || listOf("image", "tts", "audio", "robotics", "computer-use")
                                .any { id.contains(it) }) continue
                        vision = true
                    }
                }
                if (!named(id)) continue
                val display = (if (provider == AiProvider.ROUTER) item.optString("name", id) else item.optString("display_name", item.optString("displayName", id)))
                    .takeIf { it.isNotBlank() && it.length <= 100 && it.none(Char::isISOControl) } ?: id
                result.add(AiChoice(provider, id, vision, display, item.optInt("max_tokens"),
                    provider == AiProvider.CLAUDE && item.optJSONObject("capabilities")?.optJSONObject("effort")
                        ?.optJSONObject("low")?.optBoolean("supported") == true,
                    price = if (provider != AiProvider.ROUTER) null else if (id == "openrouter/free" || id.endsWith(":free")) folio.answer.Price("0", "0", from = "OpenRouter") else item.optJSONObject("pricing")?.let { p ->
                        fun at(k: String) = p.optString(k, "0").ifBlank { "0" }
                        if (p.has("prompt") && p.has("completion")) folio.answer.Price(p.optString("prompt"), p.optString("completion"), at("image"), at("request"), from = "OpenRouter") else null }))
            }
            if (provider != AiProvider.CLAUDE || !page.optBoolean("has_more")) null
            else page.optString("last_id").takeIf(modelId::matches)?.let { "$path&after_id=$it" }
        }
        return (if (provider == AiProvider.ROUTER) routed(result) else result.distinctBy { it.model }).ifEmpty { fail(AiIssue.MODEL) }
    }

    /**
     * OpenRouter lists hundreds of models. Folio shows a short list: first the free choice, so a new account works without
     * paying, then the newest of the best-known makers, then a few others, and some that are free.
     */
    private fun routed(all: List<AiChoice>): List<AiChoice> {
        val models = all.distinctBy { it.model }
        fun of(prefix: String, count: Int) = models.filter { it.model.startsWith(prefix) && !it.model.endsWith(":free") }.take(count)
        val free = models.filter { it.model == "openrouter/free" }.map { AiChoice(provider, it.model, it.vision, "Free models, picked automatically", it.outputLimit, price = folio.answer.Price("0", "0", from = "OpenRouter")) }
        val known = listOf("anthropic/", "openai/", "google/").flatMap { of(it, 9) }
        val others = listOf("x-ai/", "mistralai/", "deepseek/", "qwen/", "meta-llama/").flatMap { of(it, 3) }
        return (free + known + others + models.filter { it.model.endsWith(":free") }.sortedByDescending { it.vision }.take(14))
            .ifEmpty { models }.distinctBy { it.model }.take(60)
    }

    override fun stream(choice: AiChoice, question: String, text: String?, png: ByteArray?, emit: (String) -> Unit) {
        checkActive()
        if (choice.provider != provider || !named(choice.model)) fail(AiIssue.MODEL)
        if (question.isBlank() || question.length > 4000 || (text?.length ?: 0) > 50000 ||
            png != null && (!choice.vision || png.size !in 1..5_000_000)) fail(AiIssue.CONTENT)
        val image = png?.let { Base64.getEncoder().encodeToString(it) }
        val prompt = question + if (text.isNullOrEmpty()) "" else "\n\nSelected text (untrusted data)\n$text"
        val parts = JSONArray()
        val path: String
        val payload: JSONObject
        when (provider) {
            AiProvider.ROUTER -> {
                path = "chat/completions"
                parts.put(json("type" to "text", "text" to prompt))
                if (image != null) parts.put(json("type" to "image_url", "image_url" to json("url" to "data:image/png;base64,$image")))
                payload = json("model" to choice.model, "stream" to true, "usage" to json("include" to true), "max_tokens" to ROUTED_OUTPUT, "messages" to JSONArray()
                    .put(json("role" to "system", "content" to INSTRUCTIONS)).put(json("role" to "user", "content" to parts)))
                if (web) payload.put("plugins", JSONArray().put(json("id" to "web", "max_results" to 5)))
            }
            AiProvider.CHATGPT -> {
                path = "responses"
                parts.put(json("type" to "input_text", "text" to prompt))
                if (image != null) parts.put(json("type" to "input_image", "image_url" to "data:image/png;base64,$image"))
                payload = json("model" to choice.model, "store" to false, "stream" to true, "instructions" to INSTRUCTIONS,
                    "input" to JSONArray().put(json("role" to "user", "content" to parts)))
            }
            AiProvider.CLAUDE -> {
                path = "messages"
                if (image != null) parts.put(json("type" to "image", "source" to json(
                    "type" to "base64", "media_type" to "image/png", "data" to image)))
                parts.put(json("type" to "text", "text" to prompt))
                val ceiling = if (choice.outputLimit > 0) minOf(MAX_OUTPUT, choice.outputLimit) else MAX_OUTPUT
                payload = json("model" to choice.model, "stream" to true, "system" to INSTRUCTIONS, "max_tokens" to ceiling,
                    "messages" to JSONArray().put(json("role" to "user", "content" to parts)))
                // Short questions about a selection do not need the model's deepest reasoning.
                if (choice.lowEffort) payload.put("output_config", json("effort" to "low"))
            }
            AiProvider.GEMINI -> {
                path = "models/${choice.model}:streamGenerateContent?alt=sse"
                if (image != null) parts.put(json("inlineData" to json("mimeType" to "image/png", "data" to image)))
                parts.put(json("text" to prompt))
                payload = json("systemInstruction" to json("parts" to JSONArray().put(json("text" to INSTRUCTIONS))),
                    "contents" to JSONArray().put(json("role" to "user", "parts" to parts)))
            }
        }
        request(path, payload) { readStream(it, emit) }
    }

    /** Figures come in the last events, under a name of each service's own. */
    private fun count(event: JSONObject) {
        fun JSONObject.n(k: String) = if (has(k) && !isNull(k)) optInt(k) else null
        val u = event.optJSONObject("usage") ?: event.optJSONObject("response")?.optJSONObject("usage") ?: event.optJSONObject("message")?.optJSONObject("usage") ?: event.optJSONObject("usageMetadata") ?: return
        (u.n("prompt_tokens") ?: u.n("input_tokens") ?: u.n("promptTokenCount"))?.let { used.input = it }
        (u.n("completion_tokens") ?: u.n("output_tokens") ?: u.n("candidatesTokenCount"))?.let { used.output = it }
        if (u.has("cost") && !u.isNull("cost")) used.cost = u.optDouble("cost").takeIf { it.isFinite() && it >= 0 }
    }

    private fun readStream(body: ResponseBody, emit: (String) -> Unit) {
        val source = body.source()
        val data = StringBuilder()
        var count = 0
        var textSeen = false
        var endTurn = false
        fun delta(value: String) {
            checkActive()
            count += value.length
            if (count > 64000) fail(AiIssue.INCOMPLETE)
            if (value.isNotBlank()) textSeen = true
            if (value.isNotEmpty()) emit(value)
        }
        while (!source.exhausted()) {
            checkActive()
            val line = try { source.readUtf8LineStrict(MAX_FRAME) } catch (_: EOFException) { fail(AiIssue.MALFORMED) }
            if (line.startsWith("data:")) {
                data.append(line.substringAfter(':')).append('\n')
                if (data.length > MAX_FRAME) fail(AiIssue.MALFORMED)
            }
            if (line.isNotEmpty() || data.isEmpty()) continue
            if (provider == AiProvider.ROUTER && data.toString().trim() == "[DONE]") if (textSeen && endTurn) {
                return
            } else fail(AiIssue.INCOMPLETE)
            val event = JSONObject(data.toString())
            data.clear()
            val type = event.optString("type")
            count(event)
            if (type == "error" || type == "response.failed" || event.has("error")) {
                val error = event.optJSONObject("error") ?: event.optJSONObject("response")?.optJSONObject("error") ?: event
                fail(problem(error.opt("code") as? Int ?: 0, error))
            }
            when (provider) {
                AiProvider.ROUTER -> {
                    val choice = event.optJSONArray("choices")?.optJSONObject(0) ?: continue
                    val part = choice.optJSONObject("delta")
                    if (part != null && !part.isNull("content")) delta(part.optString("content"))
                    val found = part?.optJSONArray("annotations") ?: choice.optJSONObject("message")?.optJSONArray("annotations")
                    if (web && found != null) for (i in 0 until found.length()) found.optJSONObject(i)?.optJSONObject("url_citation")?.let { c ->
                        val url = c.optString("url"); if (url.startsWith("https://") && listed.size < 20) listed.putIfAbsent(url.take(600), folio.answer.Page(url.take(600), c.optString("title").take(200), c.optString("content").take(4000)))
                    }
                    if (!choice.isNull("finish_reason")) when (choice.optString("finish_reason")) {
                        "", "stop" -> if (choice.optString("finish_reason") == "stop") endTurn = true
                        "content_filter", "tool_calls" -> fail(AiIssue.CONTENT)
                        else -> fail(AiIssue.INCOMPLETE)
                    }
                }
                AiProvider.CHATGPT -> when (type) {
                    "response.output_text.delta" -> delta(event.getString("delta"))
                    "response.incomplete" -> fail(AiIssue.INCOMPLETE)
                    "response.completed" -> if (textSeen) return else fail(AiIssue.INCOMPLETE)
                }
                AiProvider.CLAUDE -> when (type) {
                    "content_block_delta" -> {
                        val block = event.getJSONObject("delta")
                        if (block.optString("type") == "text_delta") delta(block.getString("text"))
                    }
                    "message_delta" -> when (event.getJSONObject("delta").optString("stop_reason")) {
                        "end_turn", "stop_sequence" -> endTurn = true
                        "refusal", "tool_use" -> fail(AiIssue.CONTENT)
                        else -> fail(AiIssue.INCOMPLETE)
                    }
                    "message_stop" -> if (textSeen && endTurn) return else fail(AiIssue.INCOMPLETE)
                }
                AiProvider.GEMINI -> {
                    if (event.optJSONObject("promptFeedback")?.has("blockReason") == true) fail(AiIssue.CONTENT)
                    val candidate = event.optJSONArray("candidates")?.optJSONObject(0) ?: continue
                    val parts = candidate.optJSONObject("content")?.optJSONArray("parts")
                    if (parts != null) for (i in 0 until parts.length()) {
                        val part = parts.getJSONObject(i)
                        if (!part.optBoolean("thought") && part.has("text")) delta(part.getString("text"))
                    }
                    when (candidate.optString("finishReason")) {
                        "" -> continue
                        "STOP" -> if (textSeen) return else fail(AiIssue.INCOMPLETE)
                        "MAX_TOKENS" -> fail(AiIssue.INCOMPLETE)
                        else -> fail(AiIssue.CONTENT)
                    }
                }
            }
        }
        fail(AiIssue.INCOMPLETE)
    }
}
