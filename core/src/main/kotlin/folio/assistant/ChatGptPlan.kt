package folio.assistant

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.io.Closeable
import java.io.IOException
import java.math.BigInteger
import java.net.*
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Base64

/** A ChatGPT sign-in as it is kept, in one piece, in this device's own keychain. [client] is the id OpenAI issued for this person and this app. */
@Serializable data class PlanAccount(val host: String, val client: String, val subject: String, val access: String, val refresh: String, val idToken: String, val expires: Long, val email: String = "")

/**
 * Using the person's own ChatGPT plan, by the way OpenAI documents for open-source and locally installed apps
 * (developers.openai.com/siwc/token-sharing-open-source, read 19 December 2026). The person signs in and agrees in
 * their own browser. There is no key and no secret in Folio; OpenAI issues an id for this person on this device, and
 * they can limit or end it in ChatGPT's settings. If the plan cannot be used, nothing else is charged instead.
 */
object ChatGptPlan {
    const val MANAGE = "https://chatgpt.com/settings/usage"
    internal const val ISSUER = "https://auth.openai.com"
    internal const val RESOURCE = "https://api.openai.com/v1"
    internal const val USE = "chatgpt.tokens.use.direct"
    internal const val SCOPE = "openid profile email offline_access resource.invoke $USE"
    internal val json = Json { ignoreUnknownKeys = true }
    internal fun encode(value: String) = URLEncoder.encode(value, "UTF-8")
    internal fun base64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    internal fun random(size: Int) = base64(ByteArray(size).also { SecureRandom().nextBytes(it) })

    /** The few requests this needs. Tests answer them; the app sends them to OpenAI, and only when it is allowed to contact AI services. */
    interface Web { fun get(url: String, token: String? = null): Pair<Int, String>; fun post(url: String, form: Map<String, String>): Pair<Int, String> }
    object Live : Web {
        private fun open(url: String): HttpURLConnection {
            Outside.check()
            val at = URI(url); require(at.scheme == "https" && (at.host == "openai.com" || at.host.endsWith(".openai.com"))) { "Not an OpenAI address" }
            return (at.toURL().openConnection() as HttpURLConnection).apply { instanceFollowRedirects = false; connectTimeout = 15_000; readTimeout = 30_000 }
        }
        private fun HttpURLConnection.answer(): Pair<Int, String> = try { responseCode to ((if (responseCode < 400) inputStream else errorStream)?.use { atMost(it, 2_000_000) }.orEmpty()) } finally { disconnect() }
        override fun get(url: String, token: String?) = open(url).apply { token?.let { setRequestProperty("Authorization", "Bearer $it") } }.answer()
        override fun post(url: String, form: Map<String, String>) = open(url).apply {
            requestMethod = "POST"; doOutput = true; setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            outputStream.use { it.write(form.entries.joinToString("&") { (k, v) -> "$k=${encode(v)}" }.toByteArray()) }
        }.answer()
    }

    /** Android has no InputStream.readNBytes before version 13. */
    internal fun atMost(input: java.io.InputStream, limit: Int): String {
        val out = java.io.ByteArrayOutputStream(); val buffer = ByteArray(8192)
        while (out.size() < limit) { val n = input.read(buffer, 0, minOf(buffer.size, limit - out.size())); if (n < 0) break; out.write(buffer, 0, n) }
        return out.toString("UTF-8")
    }

    /** An account as one piece of text, for a device's own protected storage, and back. */
    fun pack(a: PlanAccount): String = json.encodeToString(PlanAccount.serializer(), a)
    fun unpack(text: String): PlanAccount = json.decodeFromString(PlanAccount.serializer(), text)
    fun newHost(): String = "urn:uuid:" + java.util.UUID.randomUUID()

    private fun JsonObject.text(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

    /** The answer was checked and is not ours. Anything else that goes wrong only means it could not be checked. */
    private class NotOurs(message: String = "The sign-in answer did not belong to this sign-in.") : AssistantError(message)

    /** Signed by OpenAI, for this app, for this sign-in, and not expired. Anything else is refused. Returns the claims. */
    internal fun verify(token: String, client: String, nonce: String?, web: Web, now: Long = System.currentTimeMillis()): JsonObject {
        val parts = token.split('.'); if (parts.size != 3) throw AssistantError("The sign-in answer could not be read.")
        fun part(i: Int) = json.parseToJsonElement(Base64.getUrlDecoder().decode(parts[i]).decodeToString()).jsonObject
        val head = part(0); val body = part(1)
        if (head.text("alg") != "RS256") throw NotOurs("The sign-in answer uses a signature Folio does not accept.")
        val address = json.parseToJsonElement(web.get("$ISSUER/.well-known/openid-configuration").also { if (it.first != 200) throw IOException("OpenAI could not be reached.") }.second).jsonObject.text("jwks_uri").orEmpty()
        if (!address.startsWith("https://") || URI(address).host?.let { it == "openai.com" || it.endsWith(".openai.com") } != true) throw AssistantError("The sign-in answer could not be checked.")
        val keys = json.parseToJsonElement(web.get(address).also { if (it.first != 200) throw IOException("OpenAI could not be reached.") }.second).jsonObject["keys"]?.jsonArray.orEmpty().map { it.jsonObject }
        val key = keys.firstOrNull { it.text("kid") == head.text("kid") && it.text("kty") == "RSA" } ?: throw AssistantError("The sign-in answer could not be checked.")
        fun number(k: String) = BigInteger(1, Base64.getUrlDecoder().decode(key.text(k).orEmpty()))
        val good = Signature.getInstance("SHA256withRSA").run { initVerify(KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(number("n"), number("e")))); update("${parts[0]}.${parts[1]}".toByteArray()); verify(Base64.getUrlDecoder().decode(parts[2])) }
        val audience = body["aud"].let { a -> if (a is JsonArray) a.map { it.jsonPrimitive.content } else listOfNotNull((a as? JsonPrimitive)?.contentOrNull) }
        val expires = (body["exp"] as? JsonPrimitive)?.longOrNull ?: 0
        if (!good || body.text("iss")?.trimEnd('/') != ISSUER || client !in audience || expires * 1000 < now - 60_000 || nonce != null && body.text("nonce") != nonce || body.text("sub").isNullOrBlank())
            throw NotOurs()
        return body
    }

    internal fun account(host: String, client: String, answer: String, nonce: String?, web: Web, before: PlanAccount? = null): PlanAccount {
        val o = json.parseToJsonElement(answer).jsonObject
        val granted = o.text("scope")?.split(' ').orEmpty()
        if (before == null && USE !in granted) throw AssistantError("ChatGPT did not allow Folio to use your plan. Sign in again and allow it, or choose another service.")
        val id = o.text("id_token")
        // A renewal has already used up the old token. If only the check cannot be made now, the new one is still kept.
        val claims = if (id == null) null else try { verify(id, client, nonce, web) } catch (e: Exception) { if (before == null || e is NotOurs) throw e else null }
        if (before == null && claims == null) throw AssistantError("The sign-in answer could not be read.")
        if (before != null && claims != null && claims.text("sub") != before.subject) throw AssistantError("This is a different ChatGPT account. End the current sign-in first.")
        return PlanAccount(host, client, claims?.text("sub") ?: before!!.subject, o.text("access_token") ?: throw AssistantError("The sign-in answer could not be read."),
            o.text("refresh_token") ?: before?.refresh ?: throw AssistantError("ChatGPT did not allow Folio to stay signed in."), id?.takeIf { claims != null } ?: before!!.idToken,
            System.currentTimeMillis() + ((o["expires_in"] as? JsonPrimitive)?.longOrNull ?: 3600) * 1000, claims?.text("email") ?: before?.email.orEmpty())
    }

    class SignInAgain : AssistantError("Your ChatGPT sign-in has ended. Sign in again.")

    /** The same account with an access token that will last, asking for a new one only when needed. The answer replaces the stored account whole, because the old refresh token stops working. */
    fun fresh(a: PlanAccount, web: Web = Live, now: Long = System.currentTimeMillis()): PlanAccount {
        if (a.expires - now > 5 * 60_000) return a
        val (status, body) = web.post("$ISSUER/api/accounts/oauth/token", mapOf("grant_type" to "refresh_token", "client_id" to a.client, "refresh_token" to a.refresh, "resource" to RESOURCE))
        if (status != 200) throw if (status in 400..401) SignInAgain() else IOException("OpenAI could not be reached.")
        return account(a.host, a.client, body, null, web, a)
    }

    /** Ends the sign-in at OpenAI. The stored account is removed on this device whether or not this works. */
    fun end(a: PlanAccount, web: Web = Live): Boolean = runCatching {
        val at = json.parseToJsonElement(web.get("$ISSUER/.well-known/openid-configuration").second).jsonObject.text("revocation_endpoint") ?: return false
        web.post(at, mapOf("token" to a.refresh, "token_type_hint" to "refresh_token", "client_id" to a.client)).first == 200
    }.getOrDefault(false)

    /** The models this plan offers, as OpenAI lists them: the name to send and the name to show. */
    fun models(a: PlanAccount, web: Web = Live): List<Pair<String, String>> {
        val (status, body) = web.get("$RESOURCE/models", a.access)
        if (status != 200) throw AssistantError(problem(status, body))
        return json.parseToJsonElement(body).jsonObject["models"]?.jsonArray.orEmpty().map { it.jsonObject }.filter { it.text("visibility") == "list" }
            .mapNotNull { m -> m.text("slug")?.let { it to (m.text("display_name") ?: it) } }
    }

    /** What went wrong, in words. Folio never tries another way of paying. */
    fun problem(status: Int, body: String): String {
        val code = runCatching { json.parseToJsonElement(body).jsonObject["error"]?.jsonObject?.text("code") }.getOrNull().orEmpty()
        return when {
            code == "subscription_sharing_user_not_eligible" -> "This ChatGPT plan or workspace can’t be used in other apps. Choose another service instead."
            code == "subscription_sharing_usage_limit_exceeded" || status == 429 -> "You have reached your ChatGPT plan’s limit for now. See Manage usage, or try later."
            code == "subscription_sharing_unsupported_capability" -> "This model can’t take what was sent. Choose another model or a smaller selection."
            code == "subscription_sharing_invalid_user" || status == 401 -> "Your ChatGPT sign-in has ended. Sign in again."
            code.startsWith("chatpass_v2") -> "ChatGPT did not allow Folio to use your plan. Sign in again and allow it."
            status == 404 -> "Model unavailable. Choose another one."
            status in 500..599 -> "ChatGPT is not available right now. Nothing was charged elsewhere. Try later."
            else -> "ChatGPT refused the request (HTTP $status)."
        }
    }
}

/** One sign-in, for as long as the browser needs. It listens on this computer only (127.0.0.1) and believes only the answer to its own question. */
class PlanSignIn(private val host: String, private val before: PlanAccount? = null, private val web: ChatGptPlan.Web = ChatGptPlan.Live) : Closeable {
    class Declined : Exception("Sign-in was not finished.")
    init { require(Regex("urn:uuid:[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}").matches(host)) { "This device has no id yet" } }
    private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    private val verifier = ChatGptPlan.random(48); private val state = ChatGptPlan.random(24); private val nonce = ChatGptPlan.random(24)
    private val callback = "http://127.0.0.1:${server.localPort}/auth/callback"
    @Volatile private var closed = false

    val page: String get() = ChatGptPlan.ISSUER + "/api/accounts/authorize?" + (listOf("client_id" to (before?.client ?: "dynamic_agent_client")) +
        (if (before == null) listOf("agent_name_hint" to "Folio") else listOf("id_token_hint" to before.idToken)) + listOf(
            "ext_agent_host_id" to host, "response_type" to "code", "redirect_uri" to callback, "scope" to ChatGptPlan.SCOPE, "resource" to ChatGptPlan.RESOURCE,
            "state" to state, "nonce" to nonce, "code_challenge_method" to "S256", "code_challenge" to ChatGptPlan.base64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))))
        .joinToString("&") { (k, v) -> "$k=${ChatGptPlan.encode(v)}" }

    fun await(timeout: Long = 10 * 60_000L): PlanAccount {
        val end = System.nanoTime() + timeout * 1_000_000
        while (true) {
            val left = (end - System.nanoTime()) / 1_000_000
            if (closed || left <= 0) throw Declined()
            val socket = try { server.soTimeout = left.coerceIn(1, 60_000).toInt(); server.accept() } catch (_: SocketTimeoutException) { continue } catch (e: IOException) { if (closed) throw Declined(); throw e }
            socket.use(::serve)?.let { return it }
        }
    }

    private fun serve(socket: Socket): PlanAccount? {
        val path = runCatching { socket.soTimeout = 5000; request(socket) }.getOrNull()?.split(' ')?.takeIf { it.size >= 2 && it[0] == "GET" }?.get(1)
        val query = path?.substringAfter('?', "")?.split('&')?.filter { '=' in it }?.associate { runCatching { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }.getOrDefault("" to "") }.orEmpty()
        if (path?.substringBefore('?') != "/auth/callback") { answer(socket, 404, "Nothing here", ""); return null }
        // Only the answer to this sign-in counts, also when it says no.
        if (!MessageDigest.isEqual(query["state"].orEmpty().toByteArray(), state.toByteArray())) { answer(socket, 400, "This link does not belong to a sign-in Folio started", "Return to Folio and try again."); return null }
        if ("error" in query || query["code"].isNullOrEmpty()) { answer(socket, 200, "Not connected", "You can close this page and return to Folio."); throw Declined() }
        val issued = query["client_id"]
        if (before == null && issued.isNullOrBlank() || before != null && issued != null && issued != before.client) {
            answer(socket, 200, "Not connected", "The answer was not complete. Return to Folio and try again."); throw AssistantError("ChatGPT did not finish connecting Folio. Try again.")
        }
        val client = before?.client ?: issued!!
        return try {
            val (status, body) = web.post("${ChatGptPlan.ISSUER}/api/accounts/oauth/token", mapOf("grant_type" to "authorization_code", "client_id" to client, "code" to query.getValue("code"),
                "code_verifier" to verifier, "redirect_uri" to callback, "resource" to ChatGptPlan.RESOURCE))
            if (status != 200) throw AssistantError("ChatGPT did not accept the sign-in (HTTP $status). Try again.")
            ChatGptPlan.account(host, client, body, nonce, web).also {
                if (before != null && it.subject != before.subject) throw AssistantError("This is a different ChatGPT account. End the current sign-in first.")
                // Cancelled while the answer was on its way: it is ended at OpenAI too, not kept.
                if (closed) { ChatGptPlan.end(it, web); throw Declined() }
                answer(socket, 200, "Connected", "Folio can use your ChatGPT plan. Close this page to return to your note.")
            }
        } catch (e: Exception) { answer(socket, 200, "Not connected", "Return to Folio and try again."); throw e }
    }

    private fun request(socket: Socket): String {
        val out = StringBuilder(); val input = socket.getInputStream().buffered()
        while (out.length < 65_536 && !out.endsWith("\r\n\r\n") && !out.endsWith("\n\n")) { val c = input.read(); if (c < 0) break; out.append(c.toChar()) }
        return out.lineSequence().first().trim()
    }
    private fun answer(socket: Socket, status: Int, title: String, text: String) {
        val bytes = ("<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width'><title>Folio</title><body style='font:18px system-ui;max-width:32em;margin:20vh auto;padding:0 1.5em;text-align:center'>" +
            "<h1 style='font-size:1.5em'>$title</h1><p>$text").toByteArray()
        runCatching { socket.getOutputStream().apply { write("HTTP/1.1 $status ${if (status == 200) "OK" else "Error"}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray()); write(bytes); flush() } }
    }
    override fun close() { closed = true; runCatching { server.close() } }
}
