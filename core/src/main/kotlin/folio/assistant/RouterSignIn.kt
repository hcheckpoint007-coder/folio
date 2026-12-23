package folio.assistant

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.Closeable
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Connects an OpenRouter account in the person's own browser, where they choose Google or another way to sign in. Folio
 * never sees a password. The browser returns a one-time code to this device only (a listener on 127.0.0.1 that lives as
 * long as the sign-in), and the code is worth nothing without the secret kept here (PKCE). The result is a key of the
 * person's own account, which they can limit or remove at openrouter.ai.
 */
class RouterSignIn(private val exchange: (String) -> Pair<Int, String> = ::post) : Closeable {
    class Declined : Exception("Sign-in was not finished.")
    class Refused(val status: Int) : Exception("OpenRouter did not accept the sign-in ($status).")

    private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    private val verifier = random(48)
    private val state = random(24)
    @Volatile private var closed = false

    /** The page to open in the browser. The limit is only a suggestion the person can change there. */
    val page: String = "https://openrouter.ai/auth?callback_url=" + encode("http://localhost:${server.localPort}/callback") +
        "&code_challenge=" + base64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())) +
        "&code_challenge_method=S256&state=$state&key_label=Folio&limit=$SUGGESTED_LIMIT"

    /** Waits for the browser and returns the key. Throws when declined, refused, closed or out of time. */
    fun await(timeout: Long = 10 * 60_000L): String {
        val end = System.nanoTime() + timeout * 1_000_000
        while (true) {
            val left = (end - System.nanoTime()) / 1_000_000
            if (closed || left <= 0) throw Declined()
            val socket = try { server.soTimeout = left.coerceIn(1, 60_000).toInt(); server.accept() }
                catch (_: SocketTimeoutException) { continue } catch (e: IOException) { if (closed) throw Declined(); throw e }
            val key = socket.use(::serve)
            if (key != null) return key
        }
    }

    /** Null for anything that is not this sign-in's answer: a wrong state, an icon request, another program. */
    private fun serve(socket: Socket): String? {
        val path = runCatching { socket.soTimeout = 5000; request(socket) }.getOrNull()?.split(' ')?.takeIf { it.size >= 2 && it[0] == "GET" }?.get(1)
        val query = path?.substringAfter('?', "")?.split('&')?.filter { '=' in it }
            ?.associate { runCatching { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }.getOrDefault("" to "") }.orEmpty()
        if (path?.substringBefore('?') != "/callback") { answer(socket, 404, "Nothing here", ""); return null }
        // A refusal with another sign-in's state is not this one's. Without any it is taken as the person saying no.
        if ("error" in query && query["state"].let { it == null || MessageDigest.isEqual(it.toByteArray(), state.toByteArray()) }) { answer(socket, 200, "Not connected", "You can close this page and return to Folio."); throw Declined() }
        val code = query["code"].orEmpty()
        if (code.isEmpty() || !MessageDigest.isEqual(query["state"].orEmpty().toByteArray(), state.toByteArray())) {
            answer(socket, 400, "This link does not belong to a sign-in Folio started", "Return to Folio and try again."); return null
        }
        val (status, body) = try {
            exchange(buildJsonObject { put("code", code); put("code_verifier", verifier); put("code_challenge_method", "S256") }.toString())
        } catch (e: IOException) { answer(socket, 200, "Not connected", "OpenRouter could not be reached. Return to Folio and try again."); throw e }
        val key = if (status in 200..299) runCatching { Json.parseToJsonElement(body).jsonObject["key"]?.jsonPrimitive?.contentOrNull }.getOrNull() else null
        if (key == null || !looksLikeKey(key)) { answer(socket, 200, "Not connected", "Return to Folio and try again."); throw Refused(status) }
        if (closed) { answer(socket, 200, "Not connected", "The sign-in was cancelled in Folio."); throw Declined() }
        answer(socket, 200, "Connected", "Folio is connected to AI. Close this page to return to your note.")
        return key
    }

    /** The first line of a request. The rest is read too: closing with part of it unread resets the connection, and the browser shows an error. */
    private fun request(socket: Socket): String {
        val out = StringBuilder(); val input = socket.getInputStream().buffered()
        while (out.length < 65_536 && !out.endsWith("\r\n\r\n") && !out.endsWith("\n\n")) { val c = input.read(); if (c < 0) break; out.append(c.toChar()) }
        return out.lineSequence().first().trim()
    }

    private fun answer(socket: Socket, status: Int, title: String, text: String) {
        val page = "<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width'><title>Folio</title>" +
            "<body style='font:18px system-ui;max-width:32em;margin:20vh auto;padding:0 1.5em;text-align:center'><h1 style='font-size:1.5em'>$title</h1><p>$text</p>"
        val bytes = page.toByteArray()
        runCatching {  // The browser may already be gone; the sign-in does not depend on it seeing this page.
            socket.getOutputStream().apply {
                write("HTTP/1.1 $status ${if (status == 200) "OK" else "Error"}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n".toByteArray())
                write(bytes); flush()
            }
        }
    }

    override fun close() { closed = true; runCatching { server.close() } }

    companion object {
        /** US dollars, shown as the starting limit on OpenRouter's page. */
        const val SUGGESTED_LIMIT = 10
        fun looksLikeKey(value: String) = Regex("sk-or-[A-Za-z0-9_-]{16,400}").matches(value)
        private fun base64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        private fun random(size: Int) = base64(ByteArray(size).also { SecureRandom().nextBytes(it) })
        private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")
        private fun post(body: String): Pair<Int, String> {
            Outside.check()
            val http = URI("https://openrouter.ai/api/v1/auth/keys").toURL().openConnection() as HttpURLConnection
            try {
                http.requestMethod = "POST"; http.instanceFollowRedirects = false; http.connectTimeout = 15_000; http.readTimeout = 30_000; http.doOutput = true
                http.setRequestProperty("Content-Type", "application/json")
                http.outputStream.use { it.write(body.toByteArray()) }
                val status = http.responseCode
                val text = (if (status < 400) http.inputStream else http.errorStream)?.use { it.readNBytesSafely(65_536) } ?: ""
                return status to text
            } finally { http.disconnect() }
        }
        private fun java.io.InputStream.readNBytesSafely(limit: Int): String {
            val out = java.io.ByteArrayOutputStream(); val part = ByteArray(8192)
            while (out.size() < limit) { val n = read(part, 0, minOf(part.size, limit - out.size())); if (n < 0) break; out.write(part, 0, n) }
            return out.toString("UTF-8")
        }
    }
}
