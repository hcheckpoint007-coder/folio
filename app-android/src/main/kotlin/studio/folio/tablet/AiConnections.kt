package studio.folio.tablet

import android.app.AlertDialog
import folio.policy.Gate
import folio.policy.MaxCost
import folio.policy.Moment
import folio.policy.Outbound
import folio.policy.Purpose
import folio.policy.Reason
import folio.policy.Stage
import folio.policy.Verdict
import android.content.Intent
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.ActionMode
import android.view.Gravity
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.edit
import androidx.core.net.toUri
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import studio.folio.tablet.AiProvider.*

/** Model catalogs and generation checks belong to this activity and are cleared on account changes. */
/** What a request is about, so that the gate can see at every step whether it is still the same. */
internal class AiAbout(val document: String, val selection: String, val revision: String, val now: () -> AiNow)
/** How that document and selection stand at this moment. */
internal class AiNow(val present: Boolean, val private: Boolean, val selection: String?, val revision: String?)

internal class AiConnections(private val activity: MainActivity, private val identity: AiIdentity,
                             private val enabled: Boolean) {
    private companion object {
        /** More than OpenRouter's web plugin charges for the five results Folio asks for. */
        const val SEARCH = "0.05"
        /** What Test sends. Nothing of a note goes with it. */
        const val PROBE = "Reply with OK"
        /** Stands for a request that never came to be. */
        val NotSent = AiHttp(CLAUDE, { false }, { error("") })
    }
    private class Connection {
        var revision = 0L
        var changing = false
        var account = AiAccount("Checking…")
        var models = emptyList<AiChoice>()
        var tested: AiChoice? = null
        /** OpenRouter refused for want of funds, and the ways on are shown. */
        var funding = false
        var status: String? = null
    }
    private val connections = AiProvider.entries.associateWith { Connection() }
    private val io = Executors.newSingleThreadExecutor()
    private val vault = AiVault(activity.applicationContext)
    internal var panel: LinearLayout? = null
        private set
    private var dialog: AlertDialog? = null
    private var expanded: AiProvider? = null
    /** OpenRouter and any other intermediary wait under Advanced, opened only on purpose. */
    private var advanced = false
    /** On until the person turns it off; it stays on after AI is allowed. Only a route that certainly costs nothing extra is offered while it is on. */
    // Read as a raw value: a missing or damaged setting means never spend, and never crashes.
    internal val noSpend get() = folio.policy.Flags.noSpend(runCatching { activity.prefs.all["ai.noSpend"] }.getOrNull())
    internal fun cost(c: AiChoice) = AiRoutes.cost(c, planned)
    /** The last operation sent, kept so that what it produced can be checked once more before it is applied. */
    @Volatile internal var sent: Outbound? = null
    private fun host(p: AiProvider) = when (p) { ROUTER -> "openrouter.ai"; CHATGPT -> "api.openai.com"; GEMINI -> "generativelanguage.googleapis.com"; CLAUDE -> "api.anthropic.com" }
    /** Everything an operation must say about itself. The account is a fingerprint of which kind of sign-in it is, never a token. */
    internal fun outbound(provider: AiProvider, choice: AiChoice?, purpose: Purpose, web: Boolean, about: AiAbout?) = Outbound(
        purpose = purpose, vault = activity.vaultName, context = activity.policyContext, document = about?.document, selection = about?.selection, revision = about?.revision,
        account = provider.name + if (connections.getValue(provider).account.personalKey) ":key" else ":sign-in", provider = provider.name, model = choice?.model,
        destination = host(provider), tools = if (web) setOf("web_search") else emptySet(),
        maxCost = if (choice == null) MaxCost.NONE else when (cost(choice)) { RouteCost.COVERED -> MaxCost.INCLUDED; RouteCost.FREE -> MaxCost.NONE; RouteCost.SEPARATE -> MaxCost.PAID; RouteCost.UNKNOWN -> MaxCost.UNKNOWN },
        privacyGeneration = folio.policy.Generations.privacy, authorizationGeneration = folio.policy.Generations.authorization)
    /** The app as it stands at this moment, read fresh for every decision. */
    internal fun moment(provider: AiProvider, about: AiAbout?): Moment { val n = about?.now?.invoke()
        return Moment(vault = activity.vaultName, context = activity.policyContext, aiEnabled = Reports.mayGenerate, externalProviders = folio.assistant.Outside.allowed, neverSpend = noSpend,
            credentialValid = connections.getValue(provider).account.authorized, online = online(), privacyGeneration = folio.policy.Generations.privacy,
            authorizationGeneration = folio.policy.Generations.authorization, documentPrivate = n?.private ?: false, documentPresent = n?.present ?: true, selectionNow = n?.selection, revisionNow = n?.revision) }
    internal fun decide(o: Outbound, provider: AiProvider, about: AiAbout?, stage: Stage): Verdict = Gate.decide(o, moment(provider, about), stage)
    /** Signing in contacts the provider too, so it passes the same gate: what it says when it may not, or null. */
    private fun signInHeld(provider: AiProvider): String? = (decide(outbound(provider, null, Purpose.AUTHENTICATION, false, null), provider, null, Stage.DISPATCH) as? Verdict.Deny)?.reason?.says
    /** Before an answer is put into a note: the operation it came from must still be allowed as it was made. */
    internal fun mayApply(o: Outbound?, about: AiAbout?): Verdict = if (o == null) Verdict.Allow else decide(o, AiProvider.valueOf(o.provider), about, Stage.APPLY)
    private var working: AiProvider? = null
    private var closed = false
    @Volatile private var active: AiProviderClient? = null

    /** Tests substitute a local client here so that no request leaves the device. */
    internal var clients: (AiProvider, () -> Boolean) -> AiProviderClient = { provider, allowed ->
        AiHttp(provider, ::online, { credential(provider) }, stillAllowed = allowed,
            renew = if (provider.keyOnly) null else { refused -> authorized(provider) { if (provider == CHATGPT && planned) plan.access(refused.token) else identity.renew(provider, refused) } })
    }

    /** Connected by a key this tablet holds, never by an identity of its own. OpenRouter's key comes from its sign-in page. */
    private val AiProvider.keyOnly get() = this == CLAUDE || this == ROUTER
    /** The sign-in that is waiting for the browser. Tests hand out their own. */
    private var signIn: BrowserSignIn? = null
    /** Without an app id of its own from OpenAI, Folio uses the way open to open-source apps: the person's own plan. */
    private val planned = BuildConfig.CHAT_CLIENT.isBlank()
    private val noGoogle = !BuildConfig.GOOGLE_CLIENT.endsWith(".apps.googleusercontent.com")
    internal var plan = ChatPlan(vault)
    internal var signIns: () -> folio.assistant.RouterSignIn = { folio.assistant.RouterSignIn() }
    internal var browse: (String) -> Boolean = { page ->
        // A panel over Folio, not another app. It is still the browser's own page, so Folio never sees a password.
        runCatching { CustomTabsIntent.Builder().setShowTitle(true).setShareState(CustomTabsIntent.SHARE_STATE_OFF).setUrlBarHidingEnabled(false)
            .setDefaultColorSchemeParams(CustomTabColorSchemeParams.Builder().setToolbarColor(activity.colors.paper).build())
            .build().launchUrl(activity, page.toUri()) }.isSuccess
    }

    private fun ui(action: () -> Unit) = activity.runOnUiThread {
        if (!closed && !activity.isFinishing && !activity.isDestroyed) action()
    }

    private fun online(): Boolean {
        val manager = activity.getSystemService(ConnectivityManager::class.java) ?: return false
        return manager.getNetworkCapabilities(manager.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    // ChatGPT has no key of its own here. Gemini accepts either a Google account or a personal key.
    private fun keySlot(provider: AiProvider) = when (provider) {
        CLAUDE -> CLAUDE.name
        ROUTER -> "ROUTER.key"
        GEMINI -> "GEMINI.key"
        CHATGPT -> null
    }
    private fun validKey(provider: AiProvider, value: String) =
        when (provider) {
            CLAUDE -> looksLikeClaudeKey(value)
            ROUTER -> folio.assistant.RouterSignIn.looksLikeKey(value)
            else -> looksLikeGeminiKey(value)
        }
    private fun savedKey(provider: AiProvider) = keySlot(provider)?.let(vault::read)

    private fun credential(provider: AiProvider): AiAccess {
        check(enabled) { "no AI in this profile" }
        val key = try { savedKey(provider)?.also { check(validKey(provider, it)) } }
            catch (_: Exception) { throw AiFailure(AiIssue.STORAGE) }
        if (key != null) return AiAccess(key, personalKey = true)
        if (provider.keyOnly) throw AiFailure(AiIssue.STORAGE)
        return authorized(provider) { if (provider == CHATGPT && planned) plan.access() else identity.access(provider) }
    }
    private fun authorized(provider: AiProvider, get: () -> AiAccess): AiAccess = try { get() }
        catch (_: Exception) {
            throw AiFailure(if (account(provider).authorized) AiIssue.NETWORK else AiIssue.AUTH)
        }

    private fun account(provider: AiProvider): AiAccount = try {
        if (savedKey(provider) != null) AiAccount(if (provider == ROUTER) "Connected · check access" else "Key saved · check access", authorized = true, connected = true,
            hint = if (provider == GEMINI) "Personal key" else null, personalKey = true)
        else if (provider == ROUTER) AiAccount("Optional · billed separately by OpenRouter")
        else if (provider == CLAUDE) AiAccount("Not connected · needs a Claude developer key")
        else if (provider == CHATGPT && planned) plan.state()
        else if (provider == GEMINI) identity.state(GEMINI).let { if (noGoogle) AiAccount("Not connected · needs a Gemini developer key", connected = it.connected) else it }
        else identity.state(provider)
    } catch (_: Exception) {
        AiAccount(AiIssue.STORAGE.detail, connected = true, personalKey = provider == GEMINI)
    }

    private fun refresh(provider: AiProvider) {
        // A profile without AI (practice) never reads a stored credential, whatever calls this.
        if (closed || !enabled) return
        val connection = connections.getValue(provider)
        val revision = connection.revision
        io.execute {
            val state = account(provider)
            ui {
                if (revision != connection.revision || connection.changing) return@ui
                if (!state.authorized) {
                    connection.models = emptyList()
                    connection.tested = null
                } else if (connection.models.isEmpty() && connection.status == null) connection.models = recall(provider)
                connection.account = state
                draw()
            }
        }
    }

    // Model names are not private. Keeping them lets a saved connection work after a restart
    // without contacting the provider. Any account change or refused credential clears them.
    private fun remember(provider: AiProvider, models: List<AiChoice>) = activity.prefs.edit {
        if (models.isEmpty()) return@edit remove("ai.catalog.$provider").let { }
        putString("ai.catalog.$provider", JSONArray(models.take(60).map {
            JSONObject().put("id", it.model).put("name", it.display).put("vision", it.vision)
                .put("limit", it.outputLimit).put("low", it.lowEffort)
                .apply { it.price?.let { p -> put("price", JSONArray(listOf(p.input, p.output, p.picture, p.request, p.from))) } }
        }).toString())
    }
    private fun recall(provider: AiProvider): List<AiChoice> = runCatching {
        val saved = JSONArray(activity.prefs.getString("ai.catalog.$provider", null) ?: return emptyList())
        List(saved.length()) { i ->
            val item = saved.getJSONObject(i)
            AiChoice(provider, item.getString("id"), item.getBoolean("vision"), item.getString("name"),
                item.getInt("limit"), item.getBoolean("low"),
                item.optJSONArray("price")?.let { folio.answer.Price(it.getString(0), it.getString(1), it.getString(2), it.getString(3), from = it.getString(4)) })
        }
    }.getOrDefault(emptyList())

    /** Read saved connections without contacting a provider. Returns one that still needs Check access. */
    fun prepare(done: (AiProvider?) -> Unit) {
        if (!enabled || closed || !folio.assistant.Outside.allowed) return done(null)
        AiProvider.entries.forEach(::refresh)
        io.execute { ui { done(connections.entries.filter { it.value.account.authorized && it.value.models.isEmpty() }
            .sortedByDescending { it.key.name == default }.firstOrNull()?.key) } }
    }
    fun check(provider: AiProvider, done: (String?) -> Unit) = run(provider, onDone = done)

    private val default get() = activity.prefs.getString("ai.default", null)
    private fun preferred(provider: AiProvider): AiChoice? {
        val models = connections.getValue(provider).models
        val name = activity.prefs.getString("ai.model.$provider", null)
        return models.firstOrNull { it.model == name } ?: models.firstOrNull()
    }

    fun choices(): List<AiChoice> = if (!enabled || closed || !folio.assistant.Outside.allowed) emptyList() else
        AiProvider.entries.sortedByDescending { it.name == default }.flatMap { provider ->
            val current = preferred(provider)
            connections.getValue(provider).models.sortedByDescending { it === current }
        }.filter { !noSpend || AiRoutes.spendsNothing(cost(it)) }

    fun cancel() {
        val request = active ?: return
        rest()
        active = null
        request.cancel()
        working = null
        draw()
    }

    fun close() {
        closed = true
        signIn?.close?.invoke(); SignInService.stop()
        panel = null
        dialog?.dismiss()
        cancel()
        // A confirmed credential removal must finish even if the activity is immediately closed.
        io.shutdown()
    }

    /** What a request can cost at most. [most] is null when the service does not say what it charges. */
    class Cost(val most: Long?, val plan: Boolean) {
        val words get() = when { plan -> "uses your plan"; most == null -> "cost not known"; most == 0L -> "free"; else -> "up to ${folio.answer.Purse.dollars(most)}" }
    }
    /** Every byte counts as a token here, which is more than any service takes, so the real cost is lower. */
    fun cost(choice: AiChoice, question: String, text: String?, picture: Boolean, web: Boolean = false): Cost {
        if (choice.provider == CHATGPT) return Cost(null, true)
        val bytes = question.toByteArray().size + (text?.toByteArray()?.size ?: 0) + folio.answer.Prompt.SYSTEM.length + 400
        val price = choice.price?.let { if (web) it.copy(search = SEARCH) else it }
        return Cost(price?.most(bytes, AiHttp.ROUTED_OUTPUT, if (picture) 1 else 0, if (web) 1 else 0), false)
    }
    /** Where the limits and the record of requests are kept. Never synced, exported or backed up. */
    val purse get() = activity.purse

    /** Pages found for the question that is being answered, or was last. */
    @Volatile var pages: List<folio.answer.Page> = emptyList()
        private set

    fun ask(choice: AiChoice, question: String, text: String?, png: ByteArray?, stillAllowed: () -> Boolean,
            onDelta: (String) -> Unit, web: Boolean = false, about: AiAbout? = null, onDone: (String?) -> Unit) {
        if (closed) return
        if (activity.doc.localOnly || !enabled) return onDone("This note stays on this tablet.")
        if (noSpend && choice in connections.getValue(choice.provider).models && !AiRoutes.spendsNothing(cost(choice))) return onDone(Reason.SPEND.says)
        if (choice !in choices()) return onDone("Check access again in AI connections.")
        if (web && noSpend) return onDone("A web search is charged by OpenRouter, so it is off while Never spend additional money is on.")
        counted(choice, question, text, png, stillAllowed, onDelta, web, if (web) Purpose.WEB_SEARCH else Purpose.INFERENCE, about, onDone)
    }

    /** Sends one short question to see whether a model answers. It can cost like any other, so it is set aside and written down like any other. */
    internal fun test(choice: AiChoice, onDone: (String?) -> Unit = {}) {
        if (closed || !enabled) return
        counted(choice, PROBE, null, null, purpose = Purpose.CONNECTION_TEST) { said ->
            if (said != null) { connections.getValue(choice.provider).status = said; draw() }
            onDone(said)
        }
    }

    /** Every request that can cost something goes through here. */
    private fun counted(choice: AiChoice, question: String, text: String?, png: ByteArray?, stillAllowed: () -> Boolean = { true },
                        onDelta: (String) -> Unit = {}, web: Boolean = false, purpose: Purpose, about: AiAbout? = null, onDone: (String?) -> Unit) {
        // The most it can cost is set aside before anything is sent, in one step, so that two requests cannot share the last of a limit.
        val cost = cost(choice, question, text, png != null, web); val id = folio.uid(); val route = choice.provider.label; val began = android.os.SystemClock.elapsedRealtime()
        try { purse.reserve(id, route, choice.model, cost.most, cost.plan) } catch (limit: folio.answer.OverLimit) { return onDone(limit.message) }
        run(choice.provider, choice, question, text, png, onDelta, onDone, web, stillAllowed, purpose, about) { request, failure ->
            val ms = android.os.SystemClock.elapsedRealtime() - began; val http = request as? AiHttp; val actual = http?.used?.cost?.let(folio.answer.Purse::nano)
            runCatching { when {
                failure == null -> purse.done(id, actual, http?.used?.input, http?.used?.output, ms)
                http != null && http.reached == Reached.NOT_SENT -> purse.free(id)
                http != null && http.reached == Reached.REFUSED -> purse.refused(id, ms)
                actual != null -> purse.done(id, actual, http.used.input, http.used.output, ms)
                else -> purse.unknown(id, ms)
            } }
        }
    }

    private fun run(provider: AiProvider, choice: AiChoice? = null, question: String = "",
                    text: String? = null, png: ByteArray? = null, onDelta: (String) -> Unit = {},
                    onDone: (String?) -> Unit = {}, web: Boolean = false, stillAllowed: () -> Boolean = { true },
                    purpose: Purpose = if (choice == null) Purpose.DISCOVERY else Purpose.INFERENCE, about: AiAbout? = null,
                    /** Told once how it ended, also when nobody waits for the answer any more. */ settle: (AiProviderClient, AiIssue?) -> Unit = { _, _ -> }) {
        if (closed || !enabled) return
        if (!folio.assistant.Outside.allowed) return onDone(AiIssue.OFF.detail).also { settle(NotSent, AiIssue.OFF) }
        // The operation says what it is once, now, with the permission it is made under. The gate is asked here, again at the last moment before the
        // network, again as each part of the answer arrives, and the operation is kept so that it can be asked once more before anything is applied.
        val o = outbound(provider, choice, purpose, web, about)
        (decide(o, provider, about, Stage.DISPATCH) as? Verdict.Deny)?.let { return onDone(it.reason.says).also { _ -> settle(NotSent, AiIssue.STALE) } }
        cancel()
        val connection = connections.getValue(provider)
        if (!connection.account.authorized || choice != null && choice !in connection.models)
            return onDone("Check access again in AI connections.").also { settle(NotSent, AiIssue.ACCESS) }
        var held: Reason? = null
        val request = clients(provider) { stillAllowed() && decide(o, provider, about, Stage.DISPATCH).let { v -> held = (v as? Verdict.Deny)?.reason; v.allowed } }
        sent = o
        if (web) (request as? AiHttp)?.web = true
        pages = emptyList()
        active = request
        working = provider
        connection.status = null
        if (choice == null) {
            connection.models = emptyList()
            connection.tested = null
        }
        draw()
        io.execute {
            var models = emptyList<AiChoice>()
            val failure = try {
                if (choice == null) models = request.discover()
                else request.stream(choice, question, text, png) { chunk ->
                    ui { if (active === request) {
                        // Taking the answer: permission and the selection are looked at again, and an answer that may no longer be had is stopped.
                        val v = decide(o, provider, about, Stage.ACCEPT)
                        if (v is Verdict.Deny) { held = v.reason; request.cancel() } else { pages = request.pages; onDelta(chunk) }
                    } }
                }
                null
            } catch (error: AiFailure) { error.issue }
            catch (_: Exception) { AiIssue.NETWORK }
            settle(request, if (active !== request && failure == null) null else failure)
            if (active !== request) return@execute
            if ((request as? AiHttp)?.refusedAfterRenewal == true) runCatching { if (provider == CHATGPT && planned) plan.end() else identity.invalid(provider) }
            ui {
                if (active !== request) return@ui
                pages = request.pages
                active = null
                working = null
                val said = if (held != null) held!!.says else if (failure == null) null else if (provider == ROUTER && failure == AiIssue.BILLING) AiRoutes.funding(choice?.model, (request as? AiHttp)?.reached ?: Reached.SENT).also { connection.funding = true } else if (provider != CHATGPT) failure.detail else when (failure) {
                    AiIssue.AUTH -> "Your ChatGPT sign-in has ended. Sign in again in AI connections."
                    AiIssue.ACCESS -> "This ChatGPT plan or workspace can’t be used in other apps. Choose another account, or continue offline."
                    else -> failure.detail
                }
                when {
                    failure != null -> {
                        connection.status = said
                        connection.tested = null
                        if (failure in listOf(AiIssue.AUTH, AiIssue.STORAGE, AiIssue.ACCESS, AiIssue.MODEL)) {
                            connection.models = emptyList()
                            remember(provider, emptyList())
                        }
                        if (failure == AiIssue.AUTH || failure == AiIssue.STORAGE) refresh(provider)
                    }
                    choice == null -> {
                        connection.models = models
                        connection.tested = null
                        remember(provider, models)
                        if (provider == ROUTER) maker?.let(::choose)
                    }
                    else -> connection.tested = choice
                }
                draw()
                onDone(said)
            }
        }
    }

    fun show(onClosed: () -> Unit = {}) {
        if (closed || dialog?.isShowing == true) return
        if (!enabled) {
            activity.dialog("AI connections", activity.label("This profile stays offline."))
            return
        }
        val body = activity.column()
        panel = body
        dialog = activity.dialog("AI connections", body).apply {
            window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            setOnDismissListener {
                if (panel === body) {
                    panel = null
                    dialog = null
                    cancel()
                    if (!closed) onClosed()
                }
            }
        }
        draw()
        AiProvider.entries.forEach(::refresh)
    }

    /** Opens or closes Advanced, where optional providers such as OpenRouter wait. */
    private fun toggleAdvanced() { advanced = !advanced; if (!advanced && expanded == ROUTER) expanded = null; draw() }
    // Not called render: inside with(activity) that name means the whole library, and a tap here would change nothing.
    private fun draw() {
        val body = panel ?: return
        body.removeAllViews()
        with(activity) {
            val provider = AiProvider.entries.firstOrNull { it.name == default }
            body.mount(button("Default · ${provider?.label ?: "Choose provider"}") {
                choices("Default provider", AiProvider.entries.map {
                    it.label to {
                        prefs.edit { putString("ai.default", it.name) }
                        draw()
                    }
                })
            }, FILL)
            body.mount(button("${activity.reach.title} · limits and record") { activity.aiLimits { draw() } }, FILL)
            // By the names people look for. What each maker allows is said where it is tapped, not hidden behind a setup notice.
            // Where an answer can come from, in the order of what leaves the tablet: here, your own Mac, then each maker by its own name.
            body.mount(label("Where answers come from", Scale.CAPTION, colors.soft).apply { setPadding(dp(4), dp(12), 0, dp(4)) }, FILL)
            body.mount(label("On this device\nAvailable on this device · Nothing leaves the tablet · No charge", 14, colors.ink).apply { setPadding(dp(12), dp(8), dp(12), dp(8)) }, FILL)
            if (activity.services.paired) body.mount(label("My Mac\nPaired · Your words go only to your own Mac · No charge from Folio", 14, colors.ink).apply { setPadding(dp(12), dp(8), dp(12), dp(8)) }, FILL)
            body.mount(switch("Never spend additional money", noSpend).apply {
                setOnCheckedChangeListener { _, on -> if (on) { prefs.edit { putBoolean("ai.noSpend", true) }; folio.policy.Generations.authorizationChanged(); draw() } else dialog("Allow routes that may cost money?", label("Folio will then also offer routes it cannot confirm are free, such as a developer key or a paid model. Each still asks before it runs and stops at your limits."), "Allow") { prefs.edit { putBoolean("ai.noSpend", false) }; folio.policy.Generations.authorizationChanged(); draw() }.setOnDismissListener { draw() } }
            }, FILL)
            body.mount(label((if (folio.assistant.Outside.allowed) "Provider calls are allowed. " else "No provider API calls: Folio contacts no AI service until you allow it. ") +
                (if (noSpend) "Only routes that certainly cost nothing extra are offered." else "Routes that may be billed are offered too, each with its cost before it runs."), 13, colors.soft).apply { setPadding(dp(12), 0, dp(12), dp(8)) }, FILL)
            val shown = listOf(CHATGPT, CLAUDE, GEMINI) + if (advanced) listOf(ROUTER) else emptyList()
            for (id in shown) {
                if (id == ROUTER) body.mount(label("Optional providers · billed separately", Scale.CAPTION, colors.soft).apply { setPadding(dp(4), dp(10), 0, dp(4)) }, FILL)
                val connection = connections.getValue(id)
                val model = preferred(id)
                val state = connection.account
                val opened = expanded == id
                val title = id.label + (state.hint?.let { " · $it" } ?: "")
                // Four things said apart: who you are signed in as, whether it has answered, what it can cost, and what happened last.
                val identity = when { !state.authorized -> state.status; model != null && model === connection.tested -> "Signed in · answered a test"; else -> "Signed in · access unverified" }
                val price = when { model != null -> cost(model).says; id == ROUTER -> RouteCost.SEPARATE.says; id == CHATGPT && planned -> RouteCost.COVERED.says; else -> RouteCost.UNKNOWN.says }
                val status = when {
                    working == id -> "Contacting ${id.label}…"
                    connection.status != null -> connection.status.orEmpty()
                    else -> "$identity\n$price" + if (model != null && noSpend && !AiRoutes.spendsNothing(cost(model))) " · held back while Never spend additional money is on" else ""
                }
                body.mount(button("$title\n$status", opened) {
                    expanded = if (opened) null else id
                    draw()
                }.apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setTextColor(colors.ink)
                    minHeight = dp(66)
                    contentDescription = "$title. $status. " + if (opened) "Collapse" else "Expand"
                }, FILL)
                if (opened && connection.changing && signIn != null) {
                    body.mount(label("Finish on the page that opened. Folio comes back by itself.", 14, colors.soft), FILL)
                    body.mount(button("Cancel sign-in") { signIn?.close?.invoke() }, FILL)
                }
                if (!opened || connection.changing) continue
                if (working != null) {
                    body.mount(button("Stop") { cancel() }, FILL)
                    continue
                }
                if (state.authorized) {
                    if (model != null) {
                        body.mount(button("Model · ${model.display}") {
                            // While Never spend additional money is on, only what certainly costs nothing extra can be chosen.
                            choices("Model for ${id.label}", connection.models.filter { !noSpend || AiRoutes.spendsNothing(cost(it)) }.ifEmpty { notice("No model here is certainly free. Turn off Never spend additional money to choose one that may be billed."); return@button }.map { next ->
                                next.label to {
                                    prefs.edit { putString("ai.model.$id", next.model) }
                                    draw()
                                }
                            })
                        }, FILL)
                    }
                    val actions = row()
                    actions.mount(button("Check access") { allowOutside { run(id) } }, 0, WRAP, 1f)
                    if (model != null && (!noSpend || AiRoutes.spendsNothing(cost(model)))) actions.mount(button("Test") {
                        // Where the cost is not known, sending is allowed in words first, as it is for a question.
                        val loose = cost(model, PROBE, null, false).let { it.most == null && !it.plan } && !purse.allows(id.label)
                        dialog("Test ${id.label}?", label("Send “$PROBE” to ${model.display}. This uses plan allowance or API credit and may cost money. No note content is sent." +
                            if (loose) "\n\n${id.label} does not say beforehand what a request costs. This also allows unknown cost for later questions to ${id.label}. You can stop that in Limits and record." else ""), if (loose) "Allow and send test" else "Send test") {
                            if (loose) runCatching { purse.allow(id.label, true) }
                            test(model)
                        }
                    }, 0, WRAP, 1f)
                    body.mount(actions, FILL)
                    val message = when (id) {
                        CHATGPT -> "Using ChatGPT plan. Check access fetches your models."
                        GEMINI -> if (state.personalKey) "Google may charge for API use, and may use free-tier content to improve its products. Check access fetches your models."
                            else "Gemini API usage may be billed to your Cloud project. Check access fetches your models."
                        CLAUDE -> "Anthropic API charges may apply. Check access fetches your models."
                        ROUTER -> "Free models have a daily limit. Other models are charged to your OpenRouter account, up to the limit you chose there."
                    }
                    body.mount(label(message, 14, colors.soft), FILL)
                }
                if (id == CHATGPT && state.connected) body.mount(button("Manage usage") {
                    if (!browse("https://chatgpt.com/settings/usage")) notice("Open Usage in ChatGPT settings.")
                }, FILL)
                if (id == ROUTER && !state.connected) body.mount(label("One account for Claude, GPT, Gemini and other models. Free models cost nothing and have a daily limit; Claude and GPT models are charged to that account. Its page opens over Folio, where you choose Google or another way to sign in. " +
                    "There is no key to copy. Later, what you choose to send goes to OpenRouter, which passes it to the model’s maker.", 14, colors.soft).apply { setPadding(dp(12), dp(8), dp(12), dp(8)) }, FILL)
                if (id == ROUTER && state.connected) body.mount(button("Usage at OpenRouter") {
                    if (!browse("https://openrouter.ai/activity")) notice("Open openrouter.ai in a browser.")
                }, FILL)
                if (id == CHATGPT && planned && !state.authorized) body.mount(label("For ChatGPT Plus and Pro. OpenAI’s own sign-in page opens over Folio, and you choose what Folio may use. Questions then count toward your plan’s limits; nothing is billed separately. " +
                    "On a free plan, use OpenRouter instead.", 14, colors.soft).apply { setPadding(dp(12), dp(8), dp(12), dp(8)) }, FILL)
                val closedOff = !state.connected && (id == CLAUDE || id == GEMINI && noGoogle)
                // What each maker's plan does and does not cover, from its own pages; nothing is assumed for this account.
                body.mount(label(AiRoutes.benefits(id), 14, colors.soft).apply { setPadding(dp(12), dp(8), dp(12), dp(8)) }, FILL)
                if (id == ROUTER && connection.funding) {
                    val ways = row()
                    for (w in AiRoutes.fundingWays(preferred(ROUTER)?.model)) ways.mount(button(w) {
                        val about = connection.status.orEmpty(); connection.funding = false; connection.status = null
                        when {
                            w.startsWith("Check direct") -> expanded = if ("Claude" in w) CLAUDE else GEMINI
                            w == "Use an eligible free model" -> connection.models.firstOrNull { AiRoutes.spendsNothing(cost(it)) }?.let { prefs.edit { putString("ai.model.$ROUTER", it.model) } } ?: notice("No free model is listed now. Check access again later.")
                            w == "Check included benefits" -> expanded = if ("Gemini" in about) GEMINI else CLAUDE
                            else -> dialog?.dismiss()
                        }
                        draw()
                    }, 0, WRAP, 1f)
                    body.mount(ways, FILL)
                }
                val connect = when (id) {
                    ROUTER -> "Sign in with Google · OpenRouter"
                    CHATGPT -> if (state.connected) "Sign in again" else "Continue with ChatGPT"
                    GEMINI -> "Continue with Google"
                    CLAUDE -> if (state.connected) "Replace Claude API key" else "I have a developer key"
                }
                val go = {
                    when {
                        id == CLAUDE -> enterKey(CLAUDE)
                        id == ROUTER -> routerSignIn()
                        id == CHATGPT && planned -> planSignIn()
                        state.status.startsWith("Setup required") -> notice(state.status)
                        id == GEMINI && BuildConfig.GEMINI_PROJECT.isNotBlank() ->
                            dialog("Connect Gemini?", label("Google’s cloud-platform permission allows broad access to Cloud resources. Use a dedicated project and a least-privilege account. Gemini API usage may cost money."), "Continue") {
                                change(id, false)
                            }
                        else -> change(id, false)
                    }
                }
                val action = if (id == CHATGPT && !state.authorized) primary(connect) { go() } else button(connect) { go() }
                if (id == GEMINI || id == ROUTER) {
                    action.setCompoundDrawablesRelativeWithIntrinsicBounds(
                        com.google.android.gms.base.R.drawable.googleg_standard_color_18, 0, 0, 0)
                    action.compoundDrawablePadding = dp(10)
                    action.setTextColor(colors.ink)
                    action.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                }
                if (!(id == GEMINI && (state.personalKey || noGoogle)) && !(id == ROUTER && state.connected)) body.mount(action, FILL)
                if (id == GEMINI && (state.personalKey || !state.connected))
                    body.mount(button(if (state.personalKey) "Replace Gemini API key" else if (closedOff) "I have a developer key" else "Use a personal Gemini API key") {
                        enterKey(GEMINI)
                    }, FILL)
                if (state.connected) body.mount(button(if (state.personalKey && id != ROUTER) "Remove key" else "Disconnect") {
                    val warning = when (id) {
                        ROUTER -> "This removes the connection from this tablet. To end it at OpenRouter too, delete the key named Folio at openrouter.ai/settings/keys."
                        GEMINI -> if (state.personalKey) "Remove this device’s copy. Delete the key separately in Google AI Studio."
                            else "This removes all Google grants for this OAuth project. Notes stay on this tablet."
                        CLAUDE -> "Remove this device’s copy. Revoke the key separately in the Anthropic console."
                        CHATGPT -> "Remove this connection and its credentials. Notes stay on this tablet."
                    }
                    dialog("Disconnect ${id.label}?", label(warning), "Disconnect") { change(id, true) }
                }, FILL)
            }
            body.mount(button(if (advanced) "Advanced · hide optional providers" else "Advanced · optional providers") { toggleAdvanced() }.apply { setTextColor(colors.soft) }, FILL)
        }
    }

    private fun change(provider: AiProvider, remove: Boolean, key: String? = null) {
        if (closed || !enabled) return
        val connection = connections.getValue(provider)
        if (connection.changing) return
        // Removing a saved key works without asking anyone. Everything else here would contact the service.
        if (!remove && !folio.assistant.Outside.allowed) return activity.allowOutside { change(provider, remove, key) }
        if (!remove) signInHeld(provider)?.let { return activity.notice(it) }
        // Signing in, out or replacing a key changes who answers: anything made before is withdrawn.
        folio.policy.Generations.authorizationChanged()
        cancel()
        val personal = connection.account.personalKey
        connection.revision++
        connection.changing = true
        remember(provider, emptyList())
        connection.models = emptyList()
        connection.tested = null
        connection.status = null
        connection.account = AiAccount(if (remove) "Disconnecting…" else if (key != null) "Saving…" else "Awaiting consent")
        draw()
        fun completed() {
            connection.changing = false
            refresh(provider)
        }
        val slot = keySlot(provider)
        if (slot != null && (key != null || remove && (provider.keyOnly || personal))) {
            io.execute {
                val failed = runCatching {
                    if (remove) vault.remove(slot) else vault.write(slot, checkNotNull(key))
                }.isFailure
                ui {
                    if (failed) connection.status = "Secure storage error. Try removing the key and reconnecting."
                    completed()
                }
            }
        } else if (remove && provider == CHATGPT && planned) io.execute {
            val left = try { plan.remove() } catch (_: Exception) { "Secure storage error. Try disconnecting again." }
            ui { connection.status = left; completed() }
        } else if (remove) identity.disconnect(provider, ::completed)
        else identity.connect(provider, ::completed)
    }

    /** Opens OpenRouter in the browser and waits for its answer on this tablet. The key goes straight to the vault, never to the screen. */
    internal fun routerSignIn() { maker = null; routerPage() }
    private fun routerPage() = browserSignIn(ROUTER) {
        val attempt = signIns()
        BrowserSignIn(attempt.page, { vault.write(checkNotNull(keySlot(ROUTER)), attempt.await()) }, attempt::close)
    }

    /** The same, at OpenAI, for the plan the person already has. */
    internal fun planSignIn() = browserSignIn(CHATGPT) { plan.signIn() }

    /** Claude or Gemini, answering in Folio: one sign-in if there is none yet, and then the model is already chosen. */
    private var maker: AiProvider? = null
    internal fun useMaker(wanted: AiProvider) {
        val router = connections.getValue(ROUTER)
        if (router.changing) return
        maker = wanted
        when {
            !router.account.authorized -> routerPage()
            !folio.assistant.Outside.allowed -> activity.allowOutside { useMaker(wanted) }
            router.models.isEmpty() -> { expanded = ROUTER; run(ROUTER) }
            else -> { choose(wanted); draw() }
        }
    }
    /** A model of the middle size, which costs far less than the largest. The person can choose any other. */
    private fun choose(wanted: AiProvider) {
        maker = null
        val router = connections.getValue(ROUTER)
        val theirs = router.models.filter { it.model.startsWith(if (wanted == CLAUDE) "anthropic/" else "google/gemini") && !it.model.endsWith(":free") }
        val model = theirs.firstOrNull { (if (wanted == CLAUDE) "sonnet" else "flash") in it.model } ?: theirs.firstOrNull()
        expanded = ROUTER
        if (model == null) { router.status = "OpenRouter lists no ${wanted.label} model now. Choose another model."; return }
        activity.prefs.edit { putString("ai.default", ROUTER.name); putString("ai.model.$ROUTER", model.model) }
        router.status = "${model.display} is chosen · charged to your OpenRouter account"
    }

    /** Closes the page that covers Folio, so that the note is there again without being looked for. */
    private fun comeBack() {
        if (closed || activity.isFinishing || activity.window.decorView.windowVisibility == View.VISIBLE) return
        runCatching { activity.startActivity(Intent(activity, activity.javaClass).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)) }
    }

    private fun rest() { if (signIn == null) SignInService.stop() }

    private fun browserSignIn(provider: AiProvider, begin: () -> BrowserSignIn) {
        val connection = connections.getValue(provider)
        if (closed || !enabled || connection.changing) return
        if (!folio.assistant.Outside.allowed) return activity.allowOutside { browserSignIn(provider, begin) }
        signInHeld(provider)?.let { return activity.notice(it) }
        signIn?.close?.invoke()  // Only one browser page can be the one to finish.
        val attempt = try { begin() } catch (_: Exception) { connection.status = "Could not start the sign-in. Try again."; return draw() }
        cancel()
        signIn = attempt
        connection.revision++; connection.changing = true; connection.status = null
        connection.account = AiAccount("Signing in…")
        expanded = provider
        draw()
        if (!browse(attempt.page)) {
            attempt.close(); signIn = null; connection.changing = false; connection.status = "No browser is available on this tablet."
            return refresh(provider)
        }
        SignInService.start(activity)
        Thread({
            val result = runCatching { attempt.await() }
            attempt.close()
            // Also when the window has gone. After a yes it stays awake for the list of models, which the browser still hides.
            activity.runOnUiThread { if (signIn === attempt) { signIn = null; comeBack(); if (closed || result.isFailure) SignInService.stop() } }
            ui {
                connection.changing = false; connection.revision++
                val problem = result.exceptionOrNull()
                if (problem == null) {
                    connection.account = account(provider)
                    remember(provider, emptyList()); connection.models = emptyList()
                    if (activity.prefs.getString("ai.default", null) == null) activity.prefs.edit { putString("ai.default", provider.name) }
                    // Load the models at once, so the next thing to do is ask. A question that is being answered goes first.
                    if (active == null) run(provider, onDone = { rest() }) else { rest(); draw() }
                } else {
                    connection.status = when (problem) {
                        is folio.assistant.RouterSignIn.Declined, is folio.assistant.PlanSignIn.Declined -> "Sign-in was not finished."
                        is folio.assistant.RouterSignIn.Refused -> "OpenRouter did not accept the sign-in. Try again."
                        is folio.assistant.AssistantError -> problem.message
                        is java.io.IOException -> AiIssue.NETWORK.detail
                        else -> "Secure storage error. Try again."
                    }
                    refresh(provider)
                }
            }
        }, "browser-sign-in").apply { isDaemon = true }.start()
    }

    private fun enterKey(provider: AiProvider) = with(activity) {
        val input = field(if (provider == CLAUDE) "Personal Anthropic API key" else "Personal Gemini API key").apply {
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
            }
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            transformationMethod = PasswordTransformationMethod.getInstance()
            // A revealed key can be read, but not copied to the clipboard other apps can see.
            val pasteOnly = object : ActionMode.Callback {
                override fun onCreateActionMode(mode: ActionMode, menu: Menu) = true
                override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
                    listOf(android.R.id.copy, android.R.id.cut, android.R.id.shareText).forEach(menu::removeItem)
                    return true
                }
                override fun onActionItemClicked(mode: ActionMode, item: MenuItem) = false
                override fun onDestroyActionMode(mode: ActionMode) {}
            }
            customSelectionActionModeCallback = pasteOnly
            customInsertionActionModeCallback = pasteOnly
            setOnKeyListener { _, code, event -> event.isCtrlPressed && (code == KeyEvent.KEYCODE_C || code == KeyEvent.KEYCODE_X) }
        }
        val body = column()
        val source = if (provider == CLAUDE) "Create a key for one workspace in the Anthropic Console." else
            "Create a key in Google AI Studio. Google may use free-tier content to improve its products."
        body.mount(label("$source Android Keystore protects the saved copy. A compromised device or keyboard can still expose it. Never enter a shared key.", 14, colors.soft), FILL)
        body.mount(input, FILL)
        lateinit var reveal: android.widget.TextView
        reveal = button("Reveal key") {
            val show = input.transformationMethod != null
            input.transformationMethod = if (show) null else PasswordTransformationMethod.getInstance()
            input.setSelection(input.length())
            reveal.text = if (show) "Hide key" else "Reveal key"
        }
        body.mount(reveal, FILL)
        val entry = dialog("Connect ${if (provider == CLAUDE) "Claude API" else "Gemini"}", body, "Save key")
        entry.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        entry.setOnDismissListener { input.text.clear() }
        entry.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value = input.text.toString().trim()
            if (!validKey(provider, value)) {
                input.error = if (provider == CLAUDE) "Enter a personal Anthropic Developer API key starting with sk-ant-."
                    else "Enter a Gemini API key from Google AI Studio."
            } else {
                change(provider, false, value)
                entry.dismiss()
            }
        }
    }
}
