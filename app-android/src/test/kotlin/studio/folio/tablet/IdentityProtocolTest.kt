package studio.folio.tablet

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class IdentityProtocolTest {
    private val redirect = "https://test.invalid/oauth/openai/callback"
    private val now = 1700000000000L
    private val pending = JSONObject().put("redirect", redirect).put("started", now)
        .put("state", "correct").put("client", "public")
    private val url = "$redirect?state=correct&code=test"

    @Test fun callbackHasStrictOriginStateExpiryAndSingleUse() {
        var persisted: String? = pending.toString()
        fun receive(link: String = url) = IdentityCallbacks.consume(link, now, { persisted }, { persisted = null })
        assertThrows(IllegalArgumentException::class.java) { receive(url.replace("correct", "wrong")) }
        assertNotNull(persisted)
        assertEquals("test", receive().second)
        assertThrows(IllegalArgumentException::class.java) { receive() }
        for (wrong in listOf(
            url.replace("correct", "wrong"), url.replace("https:", "http:"),
            url.replace("test.invalid", "test.invalid.evil"), url.replace("callback", "callback/"),
            "$url&%73tate=correct", "$url&client_id=other", "$url&iss=other", "$url#extra"
        )) assertThrows(IllegalArgumentException::class.java) { callbackCode(wrong, pending, now) }
        assertThrows(IllegalArgumentException::class.java) { callbackCode(url, pending, now + 600001) }
        assertNull(callbackCode("$redirect?error=access_denied&state=correct", pending, now))
    }

    @Test fun onlyADeniedConsentReadsAsTheOwnersChoice() {
        val unapproved = "$redirect?error=invalid_scope&state=correct"
        assertNull(callbackCode(unapproved, pending, now))
        assertFalse(callbackDeclined(unapproved))
        assertTrue(callbackDeclined("$redirect?state=correct&error=access_denied"))
        assertFalse(callbackDeclined(url))
        assertThrows(IllegalArgumentException::class.java) {
            callbackCode("$redirect?error=access_denied&state=wrong", pending, now)
        }
    }

    @Test fun revocationRepeatsOnlyAfterTransientFaults() {
        val waits = mutableListOf<Long>()
        var calls = 0
        retrying(waits::add) { if (++calls < 3) throw IOException() }
        assertEquals(3, calls)
        assertEquals(listOf(500L, 1500L), waits)
        calls = 0
        assertThrows(IOException::class.java) { retrying({}) { calls++; throw IOException() } }
        assertEquals(3, calls)
        calls = 0
        assertThrows(AuthorizationRejected::class.java) { retrying({}) { calls++; throw AuthorizationRejected() } }
        assertEquals(1, calls)
    }

    @Test fun requireBothPlanPermissions() {
        assertFalse(granted(IDENTITY))
        assertFalse(granted("chatgpt.tokens.use.direct"))
        assertFalse(granted("resource.invoke chatgpt.tokens.use.directly"))
        assertTrue(granted("$IDENTITY $PLAN"))
        assertTrue(randomValue().matches(Regex("[A-Za-z0-9_-]{43}")))
        assertNotEquals(randomValue(), randomValue())
    }

    @Test fun identityAloneNeverGrantsInferenceAndRotationReplacesTokens() {
        val response = JSONObject().put("token_type", "Bearer").put("expires_in", 3600)
            .put("access_token", "first").put("refresh_token", "old").put("scope", IDENTITY)
        val account = JSONObject()
        IdentityProtocol.credentials(account, response, true)
        assertFalse(account.getBoolean("authorized"))
        assertFalse(account.has("access"))
        response.put("scope", PLAN)
        IdentityProtocol.credentials(account, response, false)
        assertFalse(account.getBoolean("authorized"))
        IdentityProtocol.credentials(account, response, true)
        assertTrue(account.getBoolean("authorized"))
        assertEquals("first", account.getString("access"))
        response.remove("scope")
        response.put("access_token", "next").put("refresh_token", "new")
        IdentityProtocol.credentials(account, response, true)
        assertTrue(account.getBoolean("authorized"))
        assertEquals("next", account.getString("access"))
        assertEquals("new", account.getString("refresh"))
        IdentityProtocol.credentials(account, response.put("scope", IDENTITY), true)
        assertFalse(account.getBoolean("authorized"))
        assertFalse(account.has("access"))
    }

    @Test fun validateSignatureIssuerAudienceTimeNonceAndReturningSubject() {
        val key = RSAKeyGenerator(2048).keyID("one").generate()
        val keys = JWKSet(key.toPublicJWK())
        val claims = JWTClaimsSet.Builder().issuer(OPENAI).audience("public").subject("owner")
            .claim("nonce", "abc").issueTime(Date(now)).expirationTime(Date(now + 30000)).build()
        val signed = SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID("one").build(), claims)
        signed.sign(RSASSASigner(key))
        fun checkToken(issuer: String = OPENAI, client: String = "public", nonce: String = "abc",
                       time: Long = now, expected: String = "owner", jwks: JWKSet = keys) =
            verifiedIdentity(signed.serialize(), jwks, issuer, client, nonce, time, expected)
        assertEquals("owner", checkToken().getString("subject"))
        assertThrows(IllegalArgumentException::class.java) { checkToken(nonce = "wrong") }
        assertThrows(DifferentAccount::class.java) { checkToken(expected = "stranger") }
        assertThrows(IllegalArgumentException::class.java) { checkToken(issuer = "other") }
        assertThrows(IllegalArgumentException::class.java) { checkToken(client = "other") }
        assertThrows(IllegalArgumentException::class.java) { checkToken(time = now + 30000) }
        assertThrows(IllegalArgumentException::class.java) {
            checkToken(jwks = JWKSet(RSAKeyGenerator(2048).keyID("one").generate().toPublicJWK()))
        }
    }

    @Test fun googleMayOmitTheSchemeOfItsIssuerButOthersMayNot() {
        val key = RSAKeyGenerator(2048).keyID("one").generate()
        val keys = JWKSet(key.toPublicJWK())
        fun check(claimed: String, issuer: String) = SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID("one").build(),
            JWTClaimsSet.Builder().issuer(claimed).audience("public").subject("owner").claim("nonce", "abc")
                .issueTime(Date(now)).expirationTime(Date(now + 30000)).build())
            .apply { sign(RSASSASigner(key)) }
            .let { verifiedIdentity(it.serialize(), keys, issuer, "public", "abc", now) }
        assertEquals("owner", check("accounts.google.com", GOOGLE).getString("subject"))
        assertEquals("owner", check(GOOGLE, GOOGLE).getString("subject"))
        for (wrong in listOf("http://accounts.google.com", "accounts.google.com.invalid", OPENAI)) {
            assertThrows(IllegalArgumentException::class.java) { check(wrong, GOOGLE) }
        }
        assertThrows(IllegalArgumentException::class.java) { check(OPENAI.removePrefix("https://"), OPENAI) }
    }

    @Test fun rotationsSerializeAndDisconnectRejectsStaleResults() {
        val session = IdentitySession()
        val version = session.version()
        val count = AtomicInteger()
        var expired = true
        val pool = Executors.newFixedThreadPool(4)
        try {
            List(10) {
                pool.submit {
                    session.current(version) {
                        if (expired) {
                            count.incrementAndGet()
                            expired = false
                        }
                    }
                }
            }.forEach { it.get() }
            assertEquals(1, count.get())
            session.disconnect { expired = true }
            assertThrows(IllegalStateException::class.java) { session.current(version) { expired = false } }
            assertTrue(expired)
        } finally { pool.shutdownNow() }
    }
}
