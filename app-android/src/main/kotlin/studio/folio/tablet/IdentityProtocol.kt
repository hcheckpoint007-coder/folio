package studio.folio.tablet

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.crypto.RSASSAVerifier
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.KeyUse
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jwt.SignedJWT
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

internal const val OPENAI = "https://auth.openai.com"
internal const val RESOURCE = "https://api.openai.com/v1"
internal const val CLOUD = "https://www.googleapis.com/auth/cloud-platform"
internal const val GOOGLE = "https://accounts.google.com"
internal const val IDENTITY = "openid profile email"
internal const val PLAN = "offline_access resource.invoke chatgpt.tokens.use.direct"
internal const val CALLBACK_PATH = "/oauth/openai/callback"

internal fun randomValue() = Base64.getUrlEncoder().withoutPadding()
    .encodeToString(ByteArray(32).also(SecureRandom()::nextBytes))

internal fun granted(scope: String): Boolean {
    val permissions = scope.split(" ")
    return "resource.invoke" in permissions && "chatgpt.tokens.use.direct" in permissions
}

// No callback URI, token or authorization error text in exception messages.
internal fun callbackCode(url: String, pending: JSONObject, now: Long): String? {
    require(url.length <= 16384 && '#' !in url && url.substringBefore('?') == pending.getString("redirect"))
    require(now - pending.getLong("started") in 0L..600_000L)
    fun decode(s: String) = URLDecoder.decode(s, "UTF-8")
    val values = mutableMapOf<String, String>()
    for (pair in url.substringAfter('?', "").split('&')) {
        require('=' in pair)
        require(values.put(decode(pair.substringBefore('=')), decode(pair.substringAfter('='))) == null)
    }
    require(values["state"] == pending.getString("state"))
    require(values["client_id"] == null || values["client_id"] == pending.getString("client"))
    require(values["iss"] == null || values["iss"] == OPENAI)
    if ("error" in values) return null
    return requireNotNull(values["code"]).also { require(it.isNotBlank()) }
}

// A provider error is not always the owner's choice. Read only the standard code.
internal fun callbackDeclined(url: String) = "error=access_denied" in url.substringAfter('?', "").split('&')

internal class DifferentAccount : IllegalArgumentException()

internal fun verifiedIdentity(
    raw: String, keys: JWKSet, issuer: String, client: String, nonce: String, now: Long,
    expected: String? = null
): JSONObject {
    require(raw.length in 1..65536 && client.isNotBlank() && nonce.isNotBlank())
    val jwt = SignedJWT.parse(raw)
    val header = jwt.header
    require(header.algorithm == JWSAlgorithm.RS256 && !header.keyID.isNullOrBlank())
    val key = keys.getKeyByKeyId(header.keyID) as RSAKey
    require(key.keyUse == null || key.keyUse == KeyUse.SIGNATURE)
    require(key.algorithm == null || key.algorithm == JWSAlgorithm.RS256)
    require(key.size() >= 2048 && jwt.verify(RSASSAVerifier(key)))
    val claims = jwt.jwtClaimsSet
    // Google documents both forms of its issuer.
    require(claims.issuer == issuer || issuer == GOOGLE && claims.issuer == GOOGLE.removePrefix("https://"))
    require(claims.audience == listOf(client))
    require(claims.getStringClaim("azp")?.let { it == client } != false || issuer == GOOGLE)
    require(claims.expirationTime.time > now && claims.issueTime.time in (now - 660_000)..(now + 60_000))
    require(claims.notBeforeTime?.time?.let { it <= now + 60_000 } != false)
    require(claims.getStringClaim("nonce") == nonce)
    require(!claims.subject.isNullOrBlank())
    if (expected != null && expected != claims.subject) throw DifferentAccount()
    val email = claims.getStringClaim("email").takeIf { claims.getBooleanClaim("email_verified") == true }
    return JSONObject().put("subject", claims.subject).put("client", client).put("email", email)
}

// Serialize credential rotation and make late results fail closed after disconnect.
internal class IdentitySession {
    @Volatile private var epoch = 0L

    fun version() = epoch
    @Synchronized fun <T> current(version: Long, block: () -> T): T {
        check(version == epoch)
        return block()
    }

    @Synchronized fun disconnect(block: () -> Unit) {
        epoch++
        block()
    }
}

internal object IdentityCallbacks {
    @Synchronized fun consume(url: String, now: Long, read: () -> String?, remove: () -> Unit): Pair<JSONObject, String?> {
        val saved = JSONObject(requireNotNull(read()))
        val code = callbackCode(url, saved, now)
        remove()
        return saved to code
    }
}

internal class AuthorizationRejected : Exception()

// Revocation is safe to repeat after a network or server fault. A refusal is final.
internal fun retrying(pause: (Long) -> Unit = Thread::sleep, block: () -> Unit) {
    for (wait in longArrayOf(500, 1500)) {
        try { return block() }
        catch (_: IOException) { pause(wait) }
    }
    block()
}

internal object IdentityProtocol {
    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(15, TimeUnit.SECONDS).build()

    private fun fetch(url: String, body: FormBody? = null): String {
        folio.assistant.Outside.check()
        val request = Request.Builder().url(url).apply {
            // A rotating refresh token and authorization code must never be replayed.
            if (body != null) post(object : RequestBody() {
                override fun contentType() = body.contentType()
                override fun contentLength() = body.contentLength()
                override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
                override fun isOneShot() = true
            })
        }.build()
        return http.newCall(request).execute().use {
            if (it.code == 400 || it.code == 401) throw AuthorizationRejected()
            if (it.code >= 500) throw IOException("Provider unavailable")
            check(it.code == 200)
            val source = requireNotNull(it.body).source()
            require(!source.request(1_048_577))
            source.readUtf8()
        }
    }

    fun linked(host: String, packageName: String, fingerprint: String): Boolean {
        val statements = JSONArray(fetch("https://$host/.well-known/assetlinks.json"))
        for (i in 0 until statements.length()) {
            val statement = statements.optJSONObject(i) ?: continue
            val target = statement.optJSONObject("target") ?: continue
            if (target.optString("namespace") != "android_app" || target.optString("package_name") != packageName) continue
            val relations = statement.optJSONArray("relation") ?: continue
            val certs = target.optJSONArray("sha256_cert_fingerprints") ?: continue
            if ((0 until relations.length()).any { relations.optString(it) == "delegate_permission/common.handle_all_urls" } &&
                (0 until certs.length()).any { certs.optString(it).equals(fingerprint, ignoreCase = true) }) return true
        }
        return false
    }

    fun google(token: String, nonce: String, expected: String?): JSONObject = verifiedIdentity(
        token, JWKSet.parse(fetch("https://www.googleapis.com/oauth2/v3/certs")),
        GOOGLE, BuildConfig.GOOGLE_CLIENT, nonce, System.currentTimeMillis(), expected
    )

    private fun discovery() = JSONObject(fetch("$OPENAI/.well-known/openid-configuration")).also {
        require(it.getString("issuer") == OPENAI)
        require(it.getString("authorization_endpoint") == "$OPENAI/api/accounts/authorize")
        require(it.getString("token_endpoint") == "$OPENAI/api/accounts/oauth/token")
        require(it.getString("jwks_uri") == "$OPENAI/.well-known/jwks.json")
    }

    fun exchange(pending: JSONObject, code: String, expected: String?): JSONObject {
        val config = discovery()
        val form = FormBody.Builder().add("grant_type", "authorization_code").add("code", code)
            .add("client_id", BuildConfig.CHAT_CLIENT).add("code_verifier", pending.getString("verifier"))
            .add("redirect_uri", pending.getString("redirect"))
        if (BuildConfig.CHAT_PLAN) form.add("resource", RESOURCE)
        val response = JSONObject(fetch(config.getString("token_endpoint"), form.build()))
        val account = verifiedIdentity(response.getString("id_token"), JWKSet.parse(fetch(config.getString("jwks_uri"))),
            OPENAI, BuildConfig.CHAT_CLIENT, pending.getString("nonce"), System.currentTimeMillis(), expected)
        return credentials(account, response)
    }

    fun refresh(account: JSONObject): JSONObject {
        val form = FormBody.Builder().add("grant_type", "refresh_token")
            .add("client_id", BuildConfig.CHAT_CLIENT).add("resource", RESOURCE)
            .add("refresh_token", account.getString("refresh")).build()
        return credentials(account, JSONObject(fetch("$OPENAI/api/accounts/oauth/token", form)))
    }

    internal fun credentials(account: JSONObject, response: JSONObject, approved: Boolean = BuildConfig.CHAT_PLAN): JSONObject {
        val scopes = response.optString("scope", account.optString("scope"))
        val access = response.optString("access_token")
        val seconds = response.optLong("expires_in")
        val allowed = approved && granted(scopes) && access.isNotBlank() &&
            seconds in 1..31_536_000 && response.optString("token_type").equals("Bearer", true)
        return account.apply {
            put("authorized", allowed)
            put("scope", scopes)
            put("access", access.takeIf { allowed })
            put("expires", System.currentTimeMillis() + seconds * 1000)
            if (response.has("refresh_token")) put("refresh", response.getString("refresh_token"))
        }
    }

    fun revoke(account: JSONObject) {
        // The documented public-client revocation contract requires a refresh token.
        check(account.optString("refresh").isNotBlank())
        val url = discovery().getString("revocation_endpoint")
        require(url == "$OPENAI/api/accounts/oauth/revoke")
        fetch(url, FormBody.Builder().add("token", account.getString("refresh"))
            .add("token_type_hint", "refresh_token").add("client_id", account.getString("client")).build())
    }
}
