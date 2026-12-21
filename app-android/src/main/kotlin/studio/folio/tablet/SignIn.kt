package studio.folio.tablet

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import folio.assistant.ChatGptPlan
import folio.assistant.PlanAccount
import folio.assistant.PlanSignIn
import org.json.JSONObject

/**
 * Keeps Folio awake while someone signs in in their browser. Android stops an app about a minute after it leaves the
 * screen; a password and a code often take longer, and the browser's answer would then reach nobody and hang.
 * It does no work of its own, and ends with the sign-in.
 */
class SignInService : Service() {
    private val end = Runnable { stopSelf() }
    private val main = Handler(Looper.getMainLooper())
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val channel = "sign-in"
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, "Sign-in", NotificationManager.IMPORTANCE_LOW))
        val back = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        val notice = Notification.Builder(this, channel).setSmallIcon(R.drawable.icon).setContentTitle("Finish signing in")
            .setContentText("Then come back to Folio.").setContentIntent(back).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(7, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(7, notice)
        // Android ends an app whose service stops before it has shown itself, so a sign-in that is already over stops here.
        if (!wanted) { stopSelf(); return START_NOT_STICKY }
        running = this
        main.removeCallbacks(end); main.postDelayed(end, LIMIT)
        return START_NOT_STICKY
    }
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()
    override fun onTaskRemoved(rootIntent: Intent?) = stopSelf()
    override fun onDestroy() { if (running === this) running = null; main.removeCallbacks(end); super.onDestroy() }

    companion object {
        /** A little longer than a sign-in waits for its answer. */
        private const val LIMIT = 11 * 60_000L
        /** Asked for while Folio is on the screen. If Android refuses, a quick sign-in still works. */
        fun start(context: Context) { wanted = true; runCatching { ContextCompat.startForegroundService(context, Intent(context, SignInService::class.java)) } }
        fun stop() { wanted = false; running?.stopSelf() }
        // Both only on the main thread.
        private var wanted = false
        private var running: SignInService? = null
    }
}

/** One sign-in that is waiting for the browser: the page to open, the wait, and what to keep when it is done. */
internal class BrowserSignIn(val page: String, val await: () -> Unit, val close: () -> Unit)

/**
 * The person's own ChatGPT plan on this tablet, by the way OpenAI documents for open-source apps that run on the
 * person's own device. The account is kept in the vault in one piece, because each renewal makes the old one useless.
 */
internal class ChatPlan(private val vault: AiVault, private val web: ChatGptPlan.Web = ChatGptPlan.Live) {
    companion object {
        const val SLOT = "CHATGPT.plan"
        const val HOST = "CHATGPT.host"
        private val lock = Any()
        // A renewed account that could not be saved is still the only one that works.
        @Volatile private var unsaved: PlanAccount? = null
    }

    private class Saved(val account: PlanAccount, val ended: Boolean)
    private fun read(): Saved? = unsaved?.let { Saved(it, false) } ?: vault.read(SLOT)?.let { JSONObject(it) }
        ?.let { Saved(ChatGptPlan.unpack(it.getString("account")), it.optBoolean("ended")) }
    private fun write(account: PlanAccount, ended: Boolean = false) =
        vault.write(SLOT, JSONObject().put("account", ChatGptPlan.pack(account)).put("ended", ended).toString())

    /** Without the lock, which a renewal can hold while it waits for the network: the screen asks for this. */
    fun state(): AiAccount {
        val saved = read() ?: return AiAccount("Use your Plus or Pro plan")
        return if (saved.ended) AiAccount("Your sign-in has ended · sign in again", connected = true, hint = saved.account.email.ifBlank { null })
        else AiAccount("Signed in · check access", authorized = true, connected = true, hint = saved.account.email.ifBlank { null })
    }

    fun signIn(): BrowserSignIn {
        val kept = runCatching { vault.read(HOST) }.getOrNull()
        val host = kept ?: (read()?.account?.host ?: ChatGptPlan.newHost()).also { vault.remove(HOST); vault.write(HOST, it) }
        val attempt = PlanSignIn(host, read()?.account, web)
        return BrowserSignIn(attempt.page, { val account = attempt.await(); synchronized(lock) { unsaved = null; write(account) } }, attempt::close)
    }

    /** A token that works. [refused] is one OpenAI has just turned down, so it is not handed out again. */
    fun access(refused: String? = null): AiAccess = synchronized(lock) {
        folio.assistant.Outside.check()
        val saved = checkNotNull(read()); check(!saved.ended)
        val now = if (refused == saved.account.access) saved.account.expires else System.currentTimeMillis()
        val account = try { ChatGptPlan.fresh(saved.account, web, now) }
            catch (e: ChatGptPlan.SignInAgain) { end(); throw e }
        if (account != saved.account || unsaved != null) { unsaved = account; runCatching { write(account); unsaved = null } }
        AiAccess(account.access)
    }

    /** Kept, but no longer used: OpenAI wants the same app id at the next sign-in. */
    fun end(): Unit = synchronized(lock) { val saved = read() ?: return; unsaved = null; write(saved.account, true) }

    /** Ends the sign-in at OpenAI when Folio may ask, and always forgets it here. Returns what is left for the person to do. */
    fun remove(): String? = synchronized(lock) {
        val account = runCatching { read()?.account }.getOrNull()
        val told = account != null && folio.assistant.Outside.allowed && ChatGptPlan.end(account, web)
        unsaved = null; vault.remove(SLOT)
        if (told) null else "Removed from this tablet · end it in ChatGPT’s settings too"
    }
}
