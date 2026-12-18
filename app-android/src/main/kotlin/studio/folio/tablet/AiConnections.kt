package studio.folio.tablet

import android.app.AlertDialog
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
import androidx.core.content.edit
import androidx.core.net.toUri
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import studio.folio.tablet.AiProvider.*

/** Model catalogs and generation checks belong to this activity and are cleared on account changes. */
internal class AiConnections(private val activity: MainActivity, private val identity: AiIdentity,
                             private val enabled: Boolean) {
    private class Connection {
        var revision = 0L
        var changing = false
        var account = AiAccount("Checking…")
        var models = emptyList<AiChoice>()
        var tested: AiChoice? = null
        var status: String? = null
    }
    private val connections = AiProvider.entries.associateWith { Connection() }
    private val io = Executors.newSingleThreadExecutor()
    private val vault = AiVault(activity.applicationContext)
    private var panel: LinearLayout? = null
    private var dialog: AlertDialog? = null
    private var expanded: AiProvider? = null
    private var working: AiProvider? = null
    private var closed = false
    @Volatile private var active: AiProviderClient? = null

    /** Tests substitute a local client here so that no request leaves the device. */
    internal var clients: (AiProvider, () -> Boolean) -> AiProviderClient = { provider, allowed ->
        AiHttp(provider, ::online, { credential(provider) }, stillAllowed = allowed,
            renew = if (provider == CLAUDE) null else { refused -> authorized(provider) { identity.renew(provider, refused) } })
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
        GEMINI -> "GEMINI.key"
        CHATGPT -> null
    }
    private fun validKey(provider: AiProvider, value: String) =
        if (provider == CLAUDE) looksLikeClaudeKey(value) else looksLikeGeminiKey(value)
    private fun savedKey(provider: AiProvider) = keySlot(provider)?.let(vault::read)

    private fun credential(provider: AiProvider): AiAccess {
        val key = try { savedKey(provider)?.also { check(validKey(provider, it)) } }
            catch (_: Exception) { throw AiFailure(AiIssue.STORAGE) }
        if (key != null) return AiAccess(key, personalKey = true)
        if (provider == CLAUDE) throw AiFailure(AiIssue.STORAGE)
        return authorized(provider) { identity.access(provider) }
    }
    private fun authorized(provider: AiProvider, get: () -> AiAccess): AiAccess = try { get() }
        catch (_: Exception) {
            throw AiFailure(if (identity.state(provider).authorized) AiIssue.NETWORK else AiIssue.AUTH)
        }

    private fun account(provider: AiProvider): AiAccount = try {
        if (savedKey(provider) != null) AiAccount("Key saved · check access", authorized = true, connected = true,
            hint = if (provider == GEMINI) "Personal key" else null, personalKey = true)
        else if (provider == CLAUDE) AiAccount("Disconnected")
        else identity.state(provider)
    } catch (_: Exception) {
        AiAccount(AiIssue.STORAGE.detail, connected = true)
    }

    private fun refresh(provider: AiProvider) {
        if (closed) return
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
                render()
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
        }).toString())
    }
    private fun recall(provider: AiProvider): List<AiChoice> = runCatching {
        val saved = JSONArray(activity.prefs.getString("ai.catalog.$provider", null) ?: return emptyList())
        List(saved.length()) { i ->
            val item = saved.getJSONObject(i)
            AiChoice(provider, item.getString("id"), item.getBoolean("vision"), item.getString("name"),
                item.getInt("limit"), item.getBoolean("low"))
        }
    }.getOrDefault(emptyList())

    /** Read saved connections without contacting a provider. Returns one that still needs Check access. */
    fun prepare(done: (AiProvider?) -> Unit) {
        if (!enabled || closed) return done(null)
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

    fun choices(): List<AiChoice> = if (!enabled || closed) emptyList() else
        AiProvider.entries.sortedByDescending { it.name == default }.flatMap { provider ->
            val current = preferred(provider)
            connections.getValue(provider).models.sortedByDescending { it === current }
        }

    fun cancel() {
        val request = active ?: return
        active = null
        request.cancel()
        working = null
        render()
    }

    fun close() {
        closed = true
        panel = null
        dialog?.dismiss()
        cancel()
        // A confirmed credential removal must finish even if the activity is immediately closed.
        io.shutdown()
    }

    fun ask(choice: AiChoice, question: String, text: String?, png: ByteArray?, stillAllowed: () -> Boolean,
            onDelta: (String) -> Unit, onDone: (String?) -> Unit) {
        if (closed) return
        if (activity.doc.localOnly || !enabled) return onDone("This note stays on this tablet.")
        if (choice !in choices()) return onDone("Check access again in AI connections.")
        run(choice.provider, choice, question, text, png, onDelta, onDone, stillAllowed)
    }

    private fun run(provider: AiProvider, choice: AiChoice? = null, question: String = "",
                    text: String? = null, png: ByteArray? = null, onDelta: (String) -> Unit = {},
                    onDone: (String?) -> Unit = {}, stillAllowed: () -> Boolean = { true }) {
        if (closed || !enabled) return
        cancel()
        val connection = connections.getValue(provider)
        if (!connection.account.authorized || choice != null && choice !in connection.models)
            return onDone("Check access again in AI connections.")
        val request = clients(provider, stillAllowed)
        active = request
        working = provider
        connection.status = null
        if (choice == null) {
            connection.models = emptyList()
            connection.tested = null
        }
        render()
        io.execute {
            var models = emptyList<AiChoice>()
            val failure = try {
                if (choice == null) models = request.discover()
                else request.stream(choice, question, text, png) { chunk ->
                    ui { if (active === request) onDelta(chunk) }
                }
                null
            } catch (error: AiFailure) { error.issue }
            catch (_: Exception) { AiIssue.NETWORK }
            if (active !== request) return@execute
            if ((request as? AiHttp)?.refusedAfterRenewal == true) runCatching { identity.invalid(provider) }
            ui {
                if (active !== request) return@ui
                active = null
                working = null
                when {
                    failure != null -> {
                        connection.status = failure.detail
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
                    }
                    else -> connection.tested = choice
                }
                render()
                onDone(failure?.detail)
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
        render()
        AiProvider.entries.forEach(::refresh)
    }

    private fun render() {
        val body = panel ?: return
        body.removeAllViews()
        with(activity) {
            val provider = AiProvider.entries.firstOrNull { it.name == default }
            body.mount(button("Default · ${provider?.label ?: "Choose provider"}") {
                choices("Default provider", AiProvider.entries.map {
                    it.label to {
                        prefs.edit { putString("ai.default", it.name) }
                        render()
                    }
                })
            }, FILL)
            for ((id, connection) in connections) {
                val model = preferred(id)
                val state = connection.account
                val opened = expanded == id
                val title = id.label + (state.hint?.let { " · $it" } ?: "")
                val status = when {
                    working == id -> "Contacting ${id.label}…"
                    connection.status != null -> connection.status.orEmpty()
                    model == null -> state.status
                    model === connection.tested -> "Ready · ${model.display} generated a response"
                    else -> "${connection.models.size} models · generation untested for ${model.display}"
                }
                body.mount(button("$title\n$status", opened) {
                    expanded = if (opened) null else id
                    render()
                }.apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setTextColor(colors.ink)
                    minHeight = dp(66)
                    contentDescription = "$title. $status. " + if (opened) "Collapse" else "Expand"
                }, FILL)
                if (!opened || connection.changing) continue
                if (working != null) {
                    body.mount(button("Stop") { cancel() }, FILL)
                    continue
                }
                if (state.authorized) {
                    if (model != null) {
                        body.mount(button("Model · ${model.display}") {
                            choices("Model for ${id.label}", connection.models.map { next ->
                                next.label to {
                                    prefs.edit { putString("ai.model.$id", next.model) }
                                    render()
                                }
                            })
                        }, FILL)
                    }
                    val actions = row()
                    actions.mount(button("Check access") { run(id) }, 0, WRAP, 1f)
                    if (model != null) actions.mount(button("Test") {
                        dialog("Test ${id.label}?", label("Send “Reply with OK” to ${model.display}. This uses plan allowance or API credit and may cost money. No note content is sent."), "Send test") {
                            run(id, model, "Reply with OK")
                        }
                    }, 0, WRAP, 1f)
                    body.mount(actions, FILL)
                    val message = when (id) {
                        CHATGPT -> "Using ChatGPT plan. Check access fetches your models."
                        GEMINI -> if (state.personalKey) "Google may charge for API use, and may use free-tier content to improve its products. Check access fetches your models."
                            else "Gemini API usage may be billed to your Cloud project. Check access fetches your models."
                        CLAUDE -> "Anthropic API charges may apply. Check access fetches your models."
                    }
                    body.mount(label(message, 14, colors.soft), FILL)
                }
                if (id == CHATGPT && state.connected) body.mount(button("Manage usage") {
                    try { startActivity(Intent(Intent.ACTION_VIEW, "https://chatgpt.com/settings/usage".toUri())) }
                    catch (_: android.content.ActivityNotFoundException) { notice("Open Usage in ChatGPT settings.") }
                }, FILL)
                val connect = when (id) {
                    CHATGPT -> "Continue with ChatGPT"
                    GEMINI -> "Continue with Google"
                    CLAUDE -> if (state.connected) "Replace Claude API key" else "Connect Claude API"
                }
                val action = button(connect) {
                    when {
                        id == CLAUDE -> enterKey(CLAUDE)
                        state.status.startsWith("Setup required") -> notice(state.status)
                        id == GEMINI && BuildConfig.GEMINI_PROJECT.isNotBlank() ->
                            dialog("Connect Gemini?", label("Google’s cloud-platform permission allows broad access to Cloud resources. Use a dedicated project and a least-privilege account. Gemini API usage may cost money."), "Continue") {
                                change(id, false)
                            }
                        else -> change(id, false)
                    }
                }
                if (id == GEMINI) {
                    action.setCompoundDrawablesRelativeWithIntrinsicBounds(
                        com.google.android.gms.base.R.drawable.googleg_standard_color_18, 0, 0, 0)
                    action.compoundDrawablePadding = dp(10)
                    action.setTextColor(colors.ink)
                    action.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                }
                if (!(id == GEMINI && state.personalKey)) body.mount(action, FILL)
                if (id == GEMINI && (state.personalKey || !state.connected))
                    body.mount(button(if (state.personalKey) "Replace Gemini API key" else "Use a personal Gemini API key") {
                        enterKey(GEMINI)
                    }, FILL)
                if (state.connected) body.mount(button(if (state.personalKey) "Remove key" else "Disconnect") {
                    val warning = when (id) {
                        GEMINI -> if (state.personalKey) "Remove this device’s copy. Delete the key separately in Google AI Studio."
                            else "This removes all Google grants for this OAuth project. Notes stay on this tablet."
                        CLAUDE -> "Remove this device’s copy. Revoke the key separately in the Anthropic console."
                        CHATGPT -> "Remove this connection and its credentials. Notes stay on this tablet."
                    }
                    dialog("Disconnect ${id.label}?", label(warning), "Disconnect") { change(id, true) }
                }, FILL)
            }
        }
    }

    private fun change(provider: AiProvider, remove: Boolean, key: String? = null) {
        if (closed || !enabled) return
        val connection = connections.getValue(provider)
        if (connection.changing) return
        cancel()
        val personal = connection.account.personalKey
        connection.revision++
        connection.changing = true
        remember(provider, emptyList())
        connection.models = emptyList()
        connection.tested = null
        connection.status = null
        connection.account = AiAccount(if (remove) "Disconnecting…" else if (key != null) "Saving…" else "Awaiting consent")
        render()
        fun completed() {
            connection.changing = false
            refresh(provider)
        }
        val slot = keySlot(provider)
        if (slot != null && (key != null || remove && (provider == CLAUDE || personal))) {
            io.execute {
                val failed = runCatching {
                    if (remove) vault.remove(slot) else vault.write(slot, checkNotNull(key))
                }.isFailure
                ui {
                    if (failed) connection.status = "Secure storage error. Try removing the key and reconnecting."
                    completed()
                }
            }
        } else if (remove) identity.disconnect(provider, ::completed)
        else identity.connect(provider, ::completed)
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
