package studio.folio.tablet

import android.accounts.Account
import android.app.Activity
import android.content.Intent
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal const val PENDING = "chat-pending"
internal val identityIo = Executors.newCachedThreadPool()
private val notice = ConcurrentHashMap<AiProvider, String>()
private val googleScopes = listOf(Scope(CLOUD))
private fun AiProvider.client() = if (this == AiProvider.CHATGPT) BuildConfig.CHAT_CLIENT else BuildConfig.GOOGLE_CLIENT

internal fun googleRequest(email: String): AuthorizationRequest = AuthorizationRequest.builder()
    .setAccount(Account(email, "com.google")).setRequestedScopes(googleScopes).build()

internal fun googleAccess(result: AuthorizationResult): String? =
    result.accessToken?.takeIf { it.isNotBlank() && !result.hasResolution() && CLOUD in result.grantedScopes }

internal class AiIdentity(private val activity: Activity) {
    private val context = activity.applicationContext
    private val vault = AiVault(context)

    companion object {
        private var callback: WeakReference<AiIdentity>? = null
        private var googleToken: String? = null
        private val chatLock = IdentitySession()
        private val googleLock = IdentitySession()
        // A rotated refresh token replaces a spent one. Keep it for this process if saving fails.
        private val unsaved = ConcurrentHashMap<AiProvider, String>()
        private val clientId = Regex("[A-Za-z0-9_.-]{8,200}")

        fun complete(provider: AiProvider, message: String? = null) {
            if (message == null) notice.remove(provider) else notice[provider] = message
            val owner = callback?.get()
            callback = null
            val done = owner?.completion
            owner?.completion = null
            if (owner != null && !owner.activity.isDestroyed && !owner.activity.isFinishing) done?.invoke()
        }
    }

    private var completion: (() -> Unit)? = null
    private fun session(provider: AiProvider) = if (provider == AiProvider.GEMINI) googleLock else chatLock
    private val versions = AiProvider.entries.associateWith { session(it).version() }

    private fun read(provider: AiProvider) = (unsaved[provider] ?: vault.read(provider.name))?.let(::JSONObject)
    private fun write(provider: AiProvider, account: JSONObject) {
        val value = account.toString()
        unsaved[provider] = value
        vault.write(provider.name, value)
        unsaved.remove(provider)
    }
    internal fun expected(provider: AiProvider) = read(provider)?.getString("subject")

    internal fun save(provider: AiProvider, account: JSONObject) = session(provider).current(versions.getValue(provider)) {
        val prior = expected(provider)
        require(prior == null || prior == account.getString("subject"))
        if (provider == AiProvider.GEMINI) account.put("project", BuildConfig.GEMINI_PROJECT)
        try { write(provider, account) } catch (failure: Exception) {
            unsaved.remove(provider)
            throw failure
        }
    }

    private fun setup(provider: AiProvider): String? = when {
        provider == AiProvider.CHATGPT && (!clientId.matches(BuildConfig.CHAT_CLIENT) ||
            BuildConfig.CHAT_HOST.endsWith(".invalid")) -> "Setup required · register an OpenAI public client and App Link"
        provider == AiProvider.GEMINI && !BuildConfig.GOOGLE_CLIENT.endsWith(".apps.googleusercontent.com") ->
            "Setup required · configure Google Android and web clients"
        else -> null
    }

    fun state(provider: AiProvider): AiAccount {
        val account = try { read(provider) } catch (_: Exception) {
            return AiAccount("Secure storage unavailable · disconnect and reconnect", connected = true)
        }
        setup(provider)?.let { return AiAccount(notice[provider] ?: it, connected = account != null) }
        val status = notice[provider]
        if (account == null) return AiAccount(status ?: "Disconnected")
        val google = provider == AiProvider.GEMINI
        val invalid = account.optBoolean("invalid") || account.optString("client") != provider.client() ||
            (google && account.optString("project") != BuildConfig.GEMINI_PROJECT) ||
            (!google && account.optBoolean("authorized") && account.optLong("expires") <= System.currentTimeMillis() &&
                !account.has("refresh"))
        val allowed = !invalid && account.optBoolean("authorized") && (google || BuildConfig.CHAT_PLAN)
        val label = when {
            status != null -> status
            invalid -> "Reauthorization needed · reconnect"
            allowed -> "Authorized · check models"
            google && BuildConfig.GEMINI_PROJECT.isBlank() -> "Signed in · AI access unavailable · configure a quota project"
            google -> "Signed in · AI access unavailable · authorize Gemini"
            !BuildConfig.CHAT_PLAN -> "Signed in · AI access unavailable · app needs plan approval"
            else -> "Signed in · AI access unavailable · authorize plan use"
        }
        return AiAccount(label, allowed && status == null, true, account.optString("email").ifBlank { null })
    }

    fun connect(provider: AiProvider, done: () -> Unit) {
        if (setup(provider) != null || callback?.get() != null) return done()
        completion = done
        callback = WeakReference(this)
        notice[provider] = "Awaiting consent"
        activity.startActivity(Intent(activity, IdentityActivity::class.java).putExtra("provider", provider.name))
    }

    fun access(provider: AiProvider): AiAccess = synchronized(session(provider)) {
        folio.assistant.Outside.check()
        check(state(provider).authorized)
        val account = requireNotNull(read(provider))
        if (provider == AiProvider.GEMINI) {
            val request = googleRequest(account.getString("email"))
            val result = Tasks.await(Identity.getAuthorizationClient(context).authorize(request), 30, TimeUnit.SECONDS)
            val token = googleAccess(result) ?: run {
                invalid(provider)
                error("Gemini authorization needed")
            }
            googleToken = token
            AiAccess(token, BuildConfig.GEMINI_PROJECT)
        } else {
            if (account.has("refresh") && account.getLong("expires") <= System.currentTimeMillis() + 60_000) refresh(account)
            check(account.getBoolean("authorized"))
            AiAccess(account.getString("access"))
        }
    }

    private fun refresh(account: JSONObject) {
        try { IdentityProtocol.refresh(account) }
        catch (_: AuthorizationRejected) {
            invalid(AiProvider.CHATGPT)
            error("ChatGPT reauthorization needed")
        }
        runCatching { write(AiProvider.CHATGPT, account) }
    }

    /** Replace a token the provider refused before its stated expiry. Ask the owner only if that fails. */
    fun renew(provider: AiProvider, refused: AiAccess): AiAccess = synchronized(session(provider)) {
        check(state(provider).authorized)
        if (provider == AiProvider.GEMINI) {
            forget(refused.token)
            return access(provider)
        }
        val account = requireNotNull(read(provider))
        // Another request may already have replaced it.
        if (account.getString("access") == refused.token) {
            if (!account.has("refresh")) {
                invalid(provider)
                error("ChatGPT reauthorization needed")
            }
            refresh(account)
        }
        check(account.getBoolean("authorized"))
        AiAccess(account.getString("access"))
    }

    private fun forget(token: String) {
        googleToken = null
        if (!folio.assistant.Outside.allowed) return
        runCatching {
            val request = ClearTokenRequest.builder().setToken(token).build()
            Tasks.await(Identity.getAuthorizationClient(context).clearToken(request), 15, TimeUnit.SECONDS)
        }
    }

    fun invalid(provider: AiProvider): Unit = synchronized(session(provider)) {
        val account = read(provider) ?: return@synchronized
        account.put("invalid", true).remove("access")
        write(provider, account)
        if (provider == AiProvider.GEMINI) googleToken?.let(::forget)
    }

    fun disconnect(provider: AiProvider, done: () -> Unit) {
        notice[provider] = "Disconnecting…"
        identityIo.execute {
            var result: String? = null
            session(provider).disconnect {
                val account = runCatching { read(provider) }.onFailure {
                    result = "Disconnected locally · confirm revocation in provider settings"
                }.getOrNull()
                try {
                    // Set never to contact AI services: removed here, and only here.
                    if (!folio.assistant.Outside.allowed) {
                        googleToken = null; vault.remove(PENDING)
                        result = "Removed from this tablet · end it in the provider's settings too"
                    } else if (provider == AiProvider.GEMINI) {
                        googleToken = null
                        runBlocking { CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest()) }
                        if (account != null && account.optString("project").isNotEmpty()) {
                            val revoke = RevokeAccessRequest.builder().setScopes(googleScopes)
                                .setAccount(Account(account.getString("email"), "com.google")).build()
                            Tasks.await(Identity.getAuthorizationClient(context).revokeAccess(revoke), 20, TimeUnit.SECONDS)
                        }
                    } else {
                        vault.remove(PENDING)
                        if (account != null) retrying { IdentityProtocol.revoke(account) }
                    }
                } catch (_: Exception) {
                    result = "Disconnected locally · confirm revocation in provider settings"
                } finally {
                    unsaved.remove(provider)
                    runCatching { vault.remove(provider.name) }.onFailure {
                        result = "Credential removal failed · retry disconnect"
                    }
                }
            }
            activity.runOnUiThread {
                if (result == null) notice.remove(provider) else notice[provider] = requireNotNull(result)
                if (!activity.isDestroyed && !activity.isFinishing) done()
            }
        }
    }
}
