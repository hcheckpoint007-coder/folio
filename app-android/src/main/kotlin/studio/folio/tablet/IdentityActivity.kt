package studio.folio.tablet

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import java.security.MessageDigest
import android.content.pm.verify.domain.DomainVerificationManager
import android.content.pm.verify.domain.DomainVerificationUserState
import androidx.core.net.toUri
import androidx.credentials.exceptions.NoCredentialException
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.ProgressBar
import android.widget.Toast
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.tasks.Tasks
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import kotlinx.coroutines.runBlocking
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.ResponseTypeValues
import org.json.JSONObject
import java.util.concurrent.TimeUnit

private val registeredUri get() = "https://${BuildConfig.CHAT_HOST}$CALLBACK_PATH"

@Suppress("DEPRECATION")
private fun Activity.verifiedLink(checkCertificate: Boolean = false): Boolean {
    if (Build.VERSION.SDK_INT >= 31) {
        val state = getSystemService(DomainVerificationManager::class.java)
            .getDomainVerificationUserState(packageName) ?: return false
        return state.isLinkHandlingAllowed &&
            state.hostToStateMap[BuildConfig.CHAT_HOST] == DomainVerificationUserState.DOMAIN_STATE_VERIFIED
    }
    val view = Intent(Intent.ACTION_VIEW, registeredUri.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
    if (view.resolveActivity(packageManager)?.packageName != packageName) return false
    if (!checkCertificate) return true
    // API 29–30 cannot distinguish verified links from manual selection.
    val signer = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        .signingInfo?.apkContentsSigners?.singleOrNull() ?: return false
    val fingerprint = MessageDigest.getInstance("SHA-256").digest(signer.toByteArray())
        .joinToString(":") { "%02X".format(it) }
    return IdentityProtocol.linked(BuildConfig.CHAT_HOST, packageName, fingerprint)
}

// Never route untrusted extras, flags or a query string to the notebook activity.
class IdentityRedirect : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.dataString
        val action = intent.action
        intent = Intent()
        if (action == Intent.ACTION_VIEW && url != null && url.length <= 16384 &&
            url.substringBefore('?') == registeredUri && runCatching { verifiedLink() }.getOrDefault(false)) {
            // An explicit intent can bypass App Link filters. Reject an unsolicited
            // callback here, before it can close a legitimate Custom Tab.
            identityIo.execute {
                val valid = runCatching {
                    val saved = JSONObject(requireNotNull(AiVault(applicationContext).read(PENDING)))
                    require(saved.getString("client") == BuildConfig.CHAT_CLIENT)
                    callbackCode(url, saved, System.currentTimeMillis())
                }.isSuccess
                runOnUiThread {
                    if (valid && !isFinishing && !isDestroyed) {
                        startActivity(Intent(this, IdentityActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            .putExtra("callback", url))
                    }
                    finish()
                }
            }
            return
        }
        finish()
    }
}

class IdentityActivity : Activity() {
    private val vault by lazy { AiVault(applicationContext) }
    private lateinit var identity: AiIdentity
    private var provider = AiProvider.CHATGPT
    private var browser = false
    @Volatile private var completed = false
    private var exchanging = false
    private var waitingForConsent = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        identity = AiIdentity(this)
        setContentView(ProgressBar(this))
        val url = intent.getStringExtra("callback")
        provider = if (intent.getStringExtra("provider") == AiProvider.GEMINI.name) AiProvider.GEMINI else AiProvider.CHATGPT
        intent = Intent(this, IdentityActivity::class.java).putExtra("provider", provider.name)
        when {
            url != null -> exchange(url)
            savedInstanceState != null && provider == AiProvider.CHATGPT -> browser = true
            savedInstanceState != null -> end("Sign-in interrupted · reconnect")
            provider == AiProvider.GEMINI -> google()
            else -> startChat()
        }
    }

    override fun onNewIntent(data: Intent) {
        super.onNewIntent(data)
        if (provider == AiProvider.CHATGPT) data.getStringExtra("callback")?.let { exchange(it) }
    }

    override fun onResume() {
        super.onResume()
        if (browser) window.decorView.post { if (browser && !completed) end("Sign-in cancelled") }
    }

    override fun onDestroy() {
        if (!completed && isFinishing) end("Sign-in cancelled")
        super.onDestroy()
    }

    private fun end(message: String? = null) {
        if (completed) return
        completed = true
        if (provider == AiProvider.CHATGPT && browser) runCatching { vault.remove(PENDING) }
        AiIdentity.complete(provider, message)
        if (message != null) Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }

    private fun worker(block: () -> Unit) {
        identityIo.execute {
            try { block() }
            catch (_: GetCredentialCancellationException) { runOnUiThread { end("Sign-in cancelled") } }
            catch (_: DifferentAccount) {
                runOnUiThread { end("Different account · disconnect the current one first") }
            }
            catch (_: Exception) {
                runOnUiThread { end("Sign-in failed · check setup, account and network, then reconnect") }
            }
        }
    }

    private fun startChat() = worker {
        val browserPackage = CustomTabsClient.getPackageName(this, null)
        if (browserPackage == null || !verifiedLink(checkCertificate = true)) {
            runOnUiThread { end("Setup required · verify the Android App Link and install a Custom Tabs browser") }
            return@worker
        }
        val client = BuildConfig.CHAT_CLIENT
        val state = randomValue()
        val verifier = randomValue()
        val nonce = randomValue()
        val request = AuthorizationRequest.Builder(
            AuthorizationServiceConfiguration("$OPENAI/api/accounts/authorize".toUri(),
                "$OPENAI/api/accounts/oauth/token".toUri()), client, ResponseTypeValues.CODE, registeredUri.toUri()
        ).setScope(if (BuildConfig.CHAT_PLAN) "$IDENTITY $PLAN" else IDENTITY)
            .setState(state).setNonce(nonce).setCodeVerifier(verifier).apply {
                if (BuildConfig.CHAT_PLAN) setAdditionalParameters(mapOf("resource" to RESOURCE))
            }.build()
        check(request.codeVerifierChallengeMethod == "S256")
        vault.write(PENDING, JSONObject().put("started", System.currentTimeMillis())
            .put("client", client).put("redirect", registeredUri).put("state", state)
            .put("nonce", nonce).put("verifier", verifier).toString())
        runOnUiThread {
            if (isFinishing || isDestroyed) {
                runCatching { vault.remove(PENDING) }
                return@runOnUiThread
            }
            browser = true
            runCatching {
                val tab = CustomTabsIntent.Builder().build()
                tab.intent.setPackage(browserPackage)
                tab.launchUrl(this, request.toUri())
            }.onFailure { end("Unable to open sign-in browser") }
        }
    }

    private fun exchange(url: String) {
        if (exchanging || completed) return
        exchanging = true
        browser = false
        worker {
            val (pending, code) = IdentityCallbacks.consume(url, System.currentTimeMillis(),
                { vault.read(PENDING) }, { vault.remove(PENDING) })
            require(pending.getString("client") == BuildConfig.CHAT_CLIENT)
            require(pending.getString("redirect") == registeredUri)
            if (code == null) {
                runOnUiThread { end(if (callbackDeclined(url)) "ChatGPT consent declined" else
                    "ChatGPT refused this app’s request · check client approval and permissions") }
                return@worker
            }
            val account = IdentityProtocol.exchange(pending, code, identity.expected(provider))
            if (!isFinishing && !isDestroyed) identity.save(provider, account)
            runOnUiThread { end() }
        }
    }

    private fun google() = worker {
        val nonce = randomValue()
        val option = GetSignInWithGoogleOption.Builder(BuildConfig.GOOGLE_CLIENT).setNonce(nonce).build()
        val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
        val credential = try {
            runBlocking { CredentialManager.create(this@IdentityActivity)
                .getCredential(this@IdentityActivity, request).credential } as CustomCredential
        } catch (_: NoCredentialException) {
            runOnUiThread { end("Add a Google account on this device, then reconnect.") }
            return@worker
        }
        require(credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL)
        val token = GoogleIdTokenCredential.createFrom(credential.data)
        val account = IdentityProtocol.google(token.idToken, nonce, identity.expected(provider))
        val email = account.getString("email")
        require(email.equals(token.id, ignoreCase = true))
        if (isFinishing || isDestroyed) return@worker
        identity.save(provider, account)
        if (BuildConfig.GEMINI_PROJECT.isEmpty()) {
            runOnUiThread { end() }
            return@worker
        }
        val requestAccess = Identity.getAuthorizationClient(this).authorize(googleRequest(email))
        val auth = Tasks.await(requestAccess, 30, TimeUnit.SECONDS)
        if (auth.hasResolution()) {
            val sender = requireNotNull(auth.pendingIntent).intentSender
            runOnUiThread {
                waitingForConsent = true
                runCatching { startIntentSenderForResult(sender, 1, null, 0, 0, 0) }
                    .onFailure { end("Google authorization unavailable · reconnect") }
            }
        } else {
            account.put("authorized", googleAccess(auth) != null)
            if (!isFinishing && !isDestroyed) identity.save(provider, account)
            runOnUiThread { end() }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 1 || !waitingForConsent) return
        waitingForConsent = false
        if (resultCode != RESULT_OK || data == null) return end()
        worker {
            val auth = Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(data)
            val account = JSONObject(requireNotNull(vault.read(provider.name)))
            account.put("authorized", googleAccess(auth) != null)
            if (!isFinishing && !isDestroyed) identity.save(provider, account)
            runOnUiThread { end() }
        }
    }
}
