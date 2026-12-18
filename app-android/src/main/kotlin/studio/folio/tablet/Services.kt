package studio.folio.tablet

import android.view.Gravity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.view.View
import android.widget.*
import androidx.core.content.edit
import androidx.core.view.isVisible
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import folio.Backups
import folio.Doc
import folio.Store
import folio.assistant.*
import folio.transport.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyStore
import java.util.Base64
import java.util.concurrent.*
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private class TabletVault(private val file: File) {
    private val alias = "folio-peer-v1"
    private val ks get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun key() = ks.getKey(alias, null) as? SecretKey ?:
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    fun save(endpoint: Endpoint) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val bytes = cipher.iv + cipher.doFinal(endpoint.encode().toByteArray())
        val target = AtomicFile(file)
        val stream = target.startWrite()
        try { stream.write(bytes); target.finishWrite(stream) }
        catch (t: Throwable) { target.failWrite(stream); throw t }
    }
    fun read(): Endpoint? {
        if (!file.exists()) return null
        val bytes = AtomicFile(file).readFully()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        return Endpoint.parse(cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString())
    }
    fun clear() {
        ks.deleteEntry(alias)
        AtomicFile(file).delete()
    }
}

internal class Services(private val activity: MainActivity, private val store: Store,
                        private val connectedProfile: Boolean, private val refresh: () -> Unit) {
    private val io = Executors.newSingleThreadScheduledExecutor()
    private val worker = Executors.newSingleThreadExecutor()
    private val vault by lazy {
        check(connectedProfile)
        TabletVault(File(activity.noBackupFilesDir, "peer"))
    }
    @Volatile private var peer: Endpoint? = null
    @Volatile private var current: Peer? = null
    @Volatile private var assistantPeer: Peer? = null
    private val closer = Executors.newSingleThreadExecutor()
    @Volatile private var forgetting = false
    @Volatile private var closed = false
    private var info: TextView? = null
    private var message = "Offline · saved on this tablet"
    private var code: EditText? = null
    private val colors get() = activity.colors
    private fun dp(value: Int) = activity.dp(value)

    // Automatic sync. The coordinator runs exchanges on its own thread; `status` and the fields below
    // that the UI reads are only written on the main thread.
    @Volatile private var coordinator: SyncCoordinator? = null
    private var syncStatus = SyncStatus(Link.OFF)
    private var deferred = 0
    private var lastBackup = 0L
    private var backups = 0
    private var backingUp = false
    private var visible = false
    private var lastNetwork: Network? = null
    private var network: ConnectivityManager.NetworkCallback? = null
    private val statusWatchers = LinkedHashSet<() -> Unit>()
    private val nearby by lazy { Nearby(activity) { coordinator?.wake(true) } }
    private val backupFolder by lazy { File(activity.noBackupFilesDir, "backups") }
    private val paused get() = activity.prefs.getBoolean("sync.paused", false)
    /** True once a Mac is paired and its saved address was read. */
    val paired get() = coordinator != null
    private val clock: (Long) -> String = { time ->
        val date = java.util.Date(time)
        val hour = DateFormat.getTimeFormat(activity).format(date)
        if (DateUtils.isToday(time)) hour else DateFormat.getDateFormat(activity).format(date) + " " + hour
    }
    private fun background(task: () -> Unit) {
        if (!closed) try { io.execute(task) } catch (_: RejectedExecutionException) { /* closing */ }
    }

    init {
        if (connectedProfile) {
            io.execute {
                try { peer = vault.read() }
                catch (_: Exception) { report("Could not unlock pairing. Forget this Mac and pair again.") }
                if (peer != null) startSync()
                readBackups()
            }
        }
    }
    private fun ui(task: () -> Unit) = activity.runOnUiThread {
        if (!closed && !activity.isFinishing && !activity.isDestroyed) task()
    }
    private fun report(s: String) = ui { message = s; info?.text = s }

    /** Starts the coordinator for the saved Mac, once. Call off the main thread. */
    private fun startSync(): SyncCoordinator? = synchronized(this) {
        if (closed || forgetting || peer == null) return null
        coordinator?.let { return it }
        lateinit var started: SyncCoordinator
        started = SyncCoordinator(store,
            endpoint = { peer.takeUnless { forgetting || closed } },
            nearby = { nearby.addresses },
            relocated = { moved -> relocate(moved) },
            incoming = { count -> if (count > 0) ui(refresh) },
            status = { next ->
                val held = runCatching { store.deferredSyncChanges() }.getOrDefault(0)
                // A coordinator that was replaced or forgotten no longer speaks for this tablet.
                ui { if (coordinator === started) { deferred = held; syncStatus = next; announce() } }
            })
        coordinator = started
        if (paused) started.pause()
        ui { if (visible) { nearby.start(); started.wake(true) } }
        started
    }

    // Runs on the coordinator's thread after the Mac proved its pin and credential at a new address.
    private fun relocate(moved: Endpoint) {
        synchronized(vault) {
            if (closed || forgetting || peer == null) return
            peer = moved
            try { vault.save(moved) } catch (_: Exception) { /* the old address stays saved; nearby finds it again */ }
        }
    }

    private fun announce() {
        message = syncStatus.label("Mac", clock)
        info?.text = message
        for (watcher in statusWatchers.toList()) watcher()
        activity.updateState()
    }

    /** The one quiet status line, or null when this library cannot sync. */
    fun syncLabel(): String? = if (connectedProfile && paired) syncStatus.label("Mac", clock) else null

    /** A status line for the library screen that follows sync and opens Local sync when tapped. */
    fun statusLine(): View? {
        if (!connectedProfile) return null
        val line = activity.label("", 13, colors.soft).apply {
            setPadding(dp(12), dp(8), dp(12), dp(8))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setOnClickListener { activity.saved { sync() } }
        }
        val update = { line.text = syncLabel() ?: "Not paired · Pair and sync" }
        update()
        line.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { statusWatchers.add(update); update() }
            override fun onViewDetachedFromWindow(v: View) { statusWatchers.remove(update) }
        })
        return line
    }

    /** Called by the activity when it comes to the foreground or leaves it. Main thread. */
    fun foreground(shown: Boolean) {
        if (!connectedProfile || closed || visible == shown) return
        visible = shown
        if (shown) {
            listenToNetwork()
            coordinator?.let { nearby.start(); it.wake(true) }
            backupIfDue()
        } else {
            network?.let { runCatching { activity.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }
            network = null
            nearby.stop()
        }
    }

    private fun listenToNetwork() {
        if (network != null) return
        val manager = activity.getSystemService(ConnectivityManager::class.java) ?: return
        lastNetwork = manager.activeNetwork
        val callback = object : ConnectivityManager.NetworkCallback() {
            // The current network is reported at once; only a different one is news.
            override fun onAvailable(available: Network) = ui {
                if (network === this && available != lastNetwork) { lastNetwork = available; coordinator?.wake(true) }
            }
            override fun onLost(lost: Network) = ui { if (lost == lastNetwork) lastNetwork = null }
        }
        try { manager.registerDefaultNetworkCallback(callback); network = callback }
        catch (_: RuntimeException) { /* too many callbacks; foreground and save wakes still apply */ }
    }

    private fun readBackups() {
        val all = runCatching { Backups.list(backupFolder) }.getOrDefault(emptyList())
        val newest = all.firstOrNull()?.lastModified() ?: 0L
        ui { lastBackup = newest; backups = all.size; announce() }
    }

    private fun backupIfDue() = background {
        if (runCatching { Backups.due(backupFolder) }.getOrDefault(false)) ui { backUp(quiet = true) }
    }

    /** Writes a dated copy of the library on the database thread, behind any pending saves. Main thread. */
    private fun backUp(quiet: Boolean) {
        if (backingUp || closed) return
        backingUp = true
        if (!quiet) report("Backing up…")
        val folder = backupFolder
        activity.work({ Backups.write(store, folder) }, failure = {
            backingUp = false
            if (!quiet) report("Backup failed. Check free space and try again.")
        }) {
            backingUp = false
            background { readBackups() }
            if (!quiet) report("Backed up")
        }
    }

    private fun LinearLayout.detail(value: String, shade: Int = colors.soft, size: Int = 14) =
        activity.label(value, size, shade).also {
            it.setLineSpacing(0f, 1.15f)
            it.setPadding(0, dp(4), 0, dp(4))
            mount(it, FILL)
        }

    private fun LinearLayout.button(title: String, primary: Boolean = false, task: () -> Unit) =
        activity.button(title, primary, task).also { mount(it, FILL) }

    fun sync() {
        if (!connectedProfile) return activity.notice("Pairing is unavailable in the test library.")
        val body = activity.column()
        info = body.detail(message, colors.ink, 16).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        body.detail("On the same trusted Wi-Fi, open Local sync on your Mac. Paste its invitation or choose a QR image within five minutes.")
        val field = activity.field("Paste private invitation").apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled = false
        }
        code = field
        body.addView(field)
        body.button("Read QR from an image") {
            activity.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type = "image/*"; addCategory(Intent.CATEGORY_OPENABLE)
            }, 9620)
        }
        body.button("Pair and sync", true) {
            val endpoint = runCatching { Endpoint.parse(field.text.toString()) }.getOrNull()
            if (endpoint == null) { report("Paste the full invitation from Folio."); return@button }
            if (peer != null) { report("Forget the current Mac before pairing again."); return@button }
            val review = activity.column().apply {
                detail("Check the fingerprint on your Mac at ${endpoint.host}.")
                detail(endpoint.pin, colors.ink, 16).typeface = android.graphics.Typeface.MONOSPACE
                detail("All non-private notes will sync both ways.")
            }
            activity.dialog("Verify your Mac", review, "Trust and pair") {
                field.text.clear()
                report("Verifying Mac…")
                background {
                    if (peer == null && !closed && !forgetting) try {
                        val client = Peer(endpoint)
                        current = client
                        val paired = client.use { it.pair() }
                        if (closed || forgetting) return@background
                        vault.save(paired)
                        peer = paired
                        startSync()?.reauthorized()
                    } catch (_: Exception) { report("Could not pair. Check Wi-Fi or create a fresh invitation.") }
                    finally { current = null }
                }
            }
        }
        val details = activity.column()
        body.mount(details, FILL)
        val showDetails: () -> Unit = {
            details.removeAllViews()
            if (paired) for ((name, value) in syncDetails(syncStatus, deferred, lastBackup, clock))
                details.detail("$name · $value", if (name == "Problem" || name == "Mac version") colors.warn else colors.soft)
            else details.detail("Last backup · ${whenText(lastBackup, clock)}")
        }
        showDetails()
        statusWatchers.add(showDetails)
        body.button("Sync now") {
            val running = coordinator
            if (running == null) report("Pair a Mac first.") else running.syncNow()
        }
        val pause = body.button(if (paused) "Resume sync" else "Pause sync") {}
        pause.setOnClickListener {
            val running = coordinator ?: return@setOnClickListener report("Pair a Mac first.")
            val stop = !paused
            activity.prefs.edit { putBoolean("sync.paused", stop) }
            if (stop) running.pause() else running.resume()
            pause.text = if (stop) "Resume sync" else "Pause sync"
        }
        body.button("Back up now") { backUp(quiet = false) }
        body.button("Export diagnostics") { exportDiagnostics() }
        body.button("Forget this Mac") {
            activity.dialog("Forget this Mac?", activity.label("Local notes will stay on this tablet. To sync again, pair with a new invitation."), "Forget") {
                forgetting = true
                peer = null
                val running = synchronized(this) { coordinator.also { coordinator = null } }
                nearby.stop()
                syncStatus = SyncStatus(Link.OFF)
                deferred = 0
                announce()
                closer.execute {
                    running?.close(); current?.close(); assistantPeer?.close()
                    // After the coordinator stopped, so no exchange registers the Mac again.
                    activity.work({ store.forgetPeer(MAC) }, failure = {}) {}
                }
                background {
                    try { peer = null; synchronized(vault) { vault.clear() }; report("Disconnected. Revoke this tablet on the Mac as well.") }
                    catch (_: Exception) { report("Could not remove pairing. Revoke this tablet on the Mac.") }
                    finally { forgetting = false }
                }
            }
        }.setTextColor(colors.warn)
        val scroll = ScrollView(activity).apply { addView(body) }
        activity.dialog("Local sync", scroll).setOnDismissListener {
            code = null; info = null; statusWatchers.remove(showDetails)
        }
    }

    private fun exportDiagnostics() {
        val text = diagnosticsText(syncStatus, paired, paused, deferred, nearby.addresses.size, lastBackup, backups,
            BuildConfig.VERSION_NAME, "${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})",
            System.currentTimeMillis(), clock)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Folio sync diagnostics")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        try { activity.startActivity(Intent.createChooser(send, "Export diagnostics")) }
        catch (_: android.content.ActivityNotFoundException) { report("No app can receive the diagnostics.") }
    }

    fun readQr(uri: Uri) {
        if (!connectedProfile) return
        worker.execute {
            try {
                val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(activity.contentResolver, uri)) { decoder, desc, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetSampleSize(maxOf(1, maxOf(desc.size.width,desc.size.height) / 1200))
                }
                val w = bitmap.width
                val h = bitmap.height
                val pixels = IntArray(w*h)
                bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
                val value = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(w,h,pixels)))).text
                Endpoint.parse(value)
                ui { if (code == null) sync(); code?.setText(value); report("Invitation ready to verify.") }
            } catch (_: Exception) { report("Could not read a Folio QR code. Try a closer crop.") }
        }
    }

    private val gate = ReviewGate()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var reviewOffer: TextView? = null
    private val offer = Runnable {
        val owner = activity
        if (closed || !owner.hasWindowFocus() || owner.doc.localOnly || owner.textMode || owner.sheet.inputActive) return@Runnable
        val snapshot = owner.doc
        val stroke = snapshot.strokes.lastOrNull() ?: return@Runnable
        if (owner.page != stroke.page || !gate.offer(snapshot.id,android.os.SystemClock.elapsedRealtime())) return@Runnable
        val button = owner.button(owner.getString(R.string.review_recent), true) {
            hideOffer()
            if (snapshot === owner.doc && owner.page == stroke.page) owner.selection(listOf(stroke))
        }
        reviewOffer = button
        owner.panel.addView(button, FrameLayout.LayoutParams(-2,-2,android.view.Gravity.BOTTOM or android.view.Gravity.END))
        main.postDelayed({ if (reviewOffer === button) hideOffer() }, 8000)
    }
    fun hideOffer() {
        main.removeCallbacks(offer)
        reviewOffer?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
        reviewOffer = null
    }
    fun afterInk(doc: Doc) {
        hideOffer()
        if (gate.enabled(doc.id)) main.postDelayed(offer,3500)
    }
    fun ask(doc: Doc, selection: String, image: Bitmap? = null, strokeIds: Set<String> = emptySet(),
            contextNote: Doc? = null, requireSources: Boolean = false, apply: ((String) -> Unit)? = null,
            passageLabels: List<String> = emptyList()) {
        if (selection.isBlank() && image == null) {
            Toast.makeText(activity,"Select text or ink first.", Toast.LENGTH_SHORT).show()
            return
        }
        val body = activity.column()
        val scope = when {
            contextNote != null -> "Project memory · ${contextNote.title}"
            requireSources -> "Selected passages · ${doc.excerpts.size}"
            strokeIds.isNotEmpty() -> if (selection.isBlank()) "Selected ink" else "Selected ink and transcript"
            image != null -> "Selected page area"
            else -> "Selected text · ${selection.length} characters"
        }
        body.detail(scope)
        // Exactly which excerpts would be sent, named before anything is asked.
        if (passageLabels.isNotEmpty()) {
            body.detail(activity.getString(R.string.passages_leave), colors.soft, 13)
            body.detail(passageLabels.joinToString("\n") { "• $it" }, colors.ink, 14)
        }
        if (image != null) body.mount(ImageView(activity).apply {
            setImageBitmap(image)
            adjustViewBounds = true
            maxHeight = dp(148)
            contentDescription = scope
        }, FILL)
        if (selection.isNotBlank()) {
            val excerpt = body.detail(selection, colors.ink, 16).apply {
                setTextIsSelectable(true)
                maxLines = 4
                background = activity.round(colors.paper, 12, colors.rule)
                setPadding(dp(12), dp(8), dp(12), dp(8))
            }
            val expand = body.button("Show full selection") {
                excerpt.maxLines = Int.MAX_VALUE
            }
            excerpt.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                expand.visibility = if (excerpt.maxLines == 4 && excerpt.layout?.let {
                    it.lineCount > 4 || (it.lineCount > 0 && it.getLineEnd(it.lineCount - 1) < selection.length)
                } == true) View.VISIBLE else View.GONE
            }
        }
        val question = activity.field("Ask a question", prompts.first(), multi = true).apply {
            minLines = 1
            maxLines = 4
            setSelectAllOnFocus(true)
        }
        body.detail("Question").identifyField(question)
        body.mount(question, FILL)
        val promptsButton = body.button("Choose a prompt") {
            activity.choices("Prompts", prompts.map { value ->
                value to { question.setText(value); question.setSelection(value.length) }
            })
        }
        val remote = connectedProfile && !doc.localOnly
        var chosen = Provider.MOCK
        val model = activity.field("Compatible model name").apply { visibility = View.GONE }
        val route = activity.label("Offline demo · Nothing leaves this tablet.", 14, colors.soft)
        lateinit var provider: TextView
        provider = body.button(activity.getString(R.string.assistant_provider, chosen.title)) {
            activity.choices("Provider", Provider.entries.map { target ->
                val title = if (target == Provider.OLLAMA) "Ollama · paired Mac" else target.title
                title to {
                    if (target != chosen) model.text.clear()
                    chosen = target
                    provider.text = activity.getString(R.string.assistant_provider, title)
                    model.visibility = if (target == Provider.MOCK) View.GONE else View.VISIBLE
                    route.text = when {
                        target.cloud -> "Your question and selection go to the paired Mac for approval before reaching $title. API charges apply."
                        target == Provider.OLLAMA -> "Your question and selection go to Ollama on the paired Mac."
                        else -> "Offline demo · Nothing leaves this tablet."
                    }
                }
            })
        }
        if (!remote) { provider.isEnabled = false; provider.visibility = View.GONE }
        body.mount(model, FILL)
        body.mount(route, FILL)
        val evidence = doc.excerpts.filter { it.quote.isNotBlank() && selection.contains(it.quote) }.associate { it.id to it.quote }
        fun eligible(ids: Set<String>) = !store.isProtected(doc.project) &&
            store.get(doc.id)?.let { !it.localOnly && !it.deleted && it.project == doc.project } == true &&
            (contextNote == null || store.get(contextNote.id) == contextNote) &&
            doc.excerpts.filter { it.id in ids }.all { e ->
                store.get(e.sourceId)?.let { !it.localOnly && !it.deleted && (!requireSources || it.project == doc.project) &&
                    it.pdfHash == e.hash && e in it.excerpts } == true
            }
        fun checkBox(id: Int) = CheckBox(activity).apply {
            setText(id)
            textSize = 14f
            setTextColor(colors.ink)
            minHeight = dp(48)
            buttonTintList = android.content.res.ColorStateList.valueOf(colors.accent)
        }
        val cite = checkBox(R.string.require_citations)
        if (requireSources && evidence.isEmpty()) return activity.notice("Select passages with text first.")
        cite.isChecked = requireSources
        cite.isEnabled = !requireSources
        if (evidence.isNotEmpty()) body.mount(cite, FILL)
        val strict = checkBox(R.string.require_cost)
        var ceiling = 512
        val options = activity.column().apply { visibility = View.GONE }
        lateinit var limit: TextView
        limit = options.button(activity.getString(R.string.output_limit, ceiling)) {
            activity.choices(activity.getString(R.string.output_cap), listOf(128,256,512).map { value ->
                val label = activity.getString(R.string.output_limit, value)
                label to { ceiling = value; limit.text = label }
            })
        }
        if (remote) options.mount(strict, FILL)
        if (strokeIds.isNotEmpty() && !doc.localOnly) {
            options.mount(checkBox(R.string.pause_review).apply {
                isChecked = gate.enabled(doc.id)
                setOnCheckedChangeListener { _,checked -> hideOffer(); gate.enable(if (checked) doc.id else null) }
            }, FILL)
        }
        lateinit var more: TextView
        more = body.button(activity.getString(R.string.assistant_settings)) {
            options.isVisible = !options.isVisible
            more.setText(if (options.isVisible) R.string.assistant_hide_settings else R.string.assistant_settings)
        }
        body.mount(options, FILL)
        val controls = activity.column()
        body.mount(controls, FILL)
        val status = body.detail("").apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                if (view.height > 0 && text.isNotEmpty())
                    view.requestRectangleOnScreen(android.graphics.Rect(0, 0, view.width, view.height))
            }
        }
        val result = body.detail("", colors.ink, 16).apply { setTextIsSelectable(true) }
        val dialog = activity.dialog("Ask about selection", body)
        dialog.window?.apply {
            val width = activity.window.decorView.width
            if (width >= dp(840)) {
                setGravity(Gravity.END or Gravity.CENTER_VERTICAL)
                setLayout(dp(408), FILL)
                setDimAmount(.15f)
            } else {
                setGravity(Gravity.BOTTOM)
                setLayout(minOf(width, dp(560)), WRAP)
            }
        }
        var last: Pair<Request,Answer>? = null
        var active = Cancel()
        val actions = activity.column().apply { visibility = View.GONE }
        body.mount(actions, FILL)
        actions.button("Copy response") {
            val answer = last?.second ?: return@button
            val clip = ClipData.newPlainText("Folio response", answer.text).apply {
                description.extras = android.os.PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
            }
            activity.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip) ?: return@button
            status.setText(R.string.assistant_copied)
        }
        actions.button("Save as generated note") {
            val (r,a) = last ?: return@button
            worker.execute {
                // Accepting the preview: paragraphs without a verified source stay labelled in the note.
                try { store.save(a.copy(text = folio.research.labelUnsupported(a.text, r.evidence)).asNote(doc,r)); ui { refresh(); dialog.dismiss() } }
                catch (_: Exception) { ui { status.text = activity.getString(R.string.save_failed) } }
            }
        }
        val pin = actions.button("Pin to ink") {
            val owner = activity
            val (r,a) = last ?: return@button
            val response = a.asNote(doc,r)
            val linked = runCatching { doc.linkAnswer(strokeIds,response) }.getOrNull()
            if (linked == null || owner.doc !== doc) {
                status.setText(R.string.check_link)
                return@button
            }
            owner.work({ store.save(response) }) {
                if (owner.doc === doc) owner.edit(linked)
                else owner.notice(activity.getString(R.string.saved_separately))
                dialog.dismiss()
            }
        }
        pin.visibility = View.GONE
        val accept = actions.button("Review edit") {
            val answer = last?.second ?: return@button
            val review = activity.column().apply {
                detail("Original")
                detail(selection, colors.ink, 16)
                detail("Proposed")
                detail(answer.text, colors.ink, 16)
            }
            activity.dialog("Review replacement", review, "Replace") {
                apply?.invoke(answer.text)
                dialog.dismiss()
            }
        }
        accept.visibility = View.GONE
        fun stop() {
            active.stop()
            val client = assistantPeer
            if (client != null && !closed) closer.execute { client.close() }
        }
        val cancel = controls.button("Stop") { stop() }.apply { visibility = View.GONE }
        lateinit var run: TextView
        run = controls.button("Ask", true) {
            val endpoint = peer
            val useMac = chosen != Provider.MOCK
            if (useMac && !remote) return@button
            val capped = strict.isChecked
            if (chosen.cloud && capped) { status.setText(R.string.cost_unknown); return@button }
            pin.visibility = View.GONE
            val support = if (cite.isChecked) evidence else emptyMap()
            if (useMac && endpoint == null) { status.text = activity.getString(R.string.pair_first); return@button }
            val prompt = question.text.toString()
            val name = if (useMac) model.text.toString().trim() else ""
            if (useMac && name.isBlank()) { status.setText(R.string.assistant_model_required); return@button }
            if (prompt.isBlank() || prompt.length > 4000) { status.setText(R.string.assistant_question_limit); return@button }
            val cancellation = Cancel()
            active = cancellation
            result.text = ""; last = null; actions.visibility = View.GONE; accept.visibility = View.GONE
            run.visibility = View.GONE; cancel.visibility = View.VISIBLE; limit.isEnabled=false; strict.isEnabled=false
            listOf(provider, promptsButton, question, model, cite).forEach { it.isEnabled = false }
            status.text = if (chosen.cloud) "Confirm on the paired Mac within 45 seconds." else if (useMac) "Contacting paired Mac…" else "Offline example"
            worker.execute {
                try {
                    val png = image?.let {
                        val out = ByteArrayOutputStream()
                        it.compress(Bitmap.CompressFormat.PNG,100,out)
                        Base64.getEncoder().encodeToString(out.toByteArray())
                    }
                    if (useMac && !eligible(support.keys)) {
                        ui { status.setText(R.string.assistant_selection_changed) }
                        return@execute
                    }
                    val request = Request(selection,prompt,chosen,name,png,support,ceiling,doc.localOnly,capped)
                    request.validate()
                    cancellation.check()
                    val emit: (String) -> Unit = { chunk -> cancellation.check(); ui { result.append(chunk) } }
                    val answer = if (useMac) Peer(endpoint!!).use {
                        assistantPeer = it; cancellation.check(); check(!closed && !forgetting && peer === endpoint); it.ask(request,emit)
                    } else Assistant.run(request,cancellation = cancellation,emit = emit)
                    cancellation.check()
                    ui {
                        last = request to answer
                        status.text = if (useMac) "${chosen.title} · ${answer.usage.output ?: "?"} tokens" else "Offline example · generated"
                        if (support.isEmpty()) result.text = responseText(answer)
                        else {
                            result.text = reviewedText(answer, support)
                            result.movementMethod = android.text.method.LinkMovementMethod.getInstance()
                        }
                        actions.visibility = View.VISIBLE
                        if (strokeIds.isNotEmpty()) pin.visibility = View.VISIBLE
                        if (apply != null && image == null && editable(selection) && editable(answer.text) && support.isEmpty()) accept.visibility = View.VISIBLE
                    }
                } catch (error: Exception) {
                    val stopped = runCatching { cancellation.check() }.isFailure
                    ui {
                        result.text = ""
                        status.text = when {
                            stopped -> activity.getString(R.string.stopped)
                            error is AccessDenied -> "The Mac declined the request. Check pairing and sharing."
                            error is java.net.SocketException || error is java.net.SocketTimeoutException ->
                                "The Mac is offline or took too long. Check Wi-Fi and try again."
                            error is IllegalArgumentException -> "Check the model name and try a smaller selection."
                            chosen.cloud -> "Check the API key, model and rate limits on the Mac. Try again later."
                            useMac -> "Check that Ollama is running and the model is installed on your Mac."
                            else -> "Could not generate a response. Try a smaller selection."
                        }
                    }
                } finally {
                    assistantPeer = null
                    ui {
                        listOf(limit, strict, provider, promptsButton, question, model).forEach { it.isEnabled = true }
                        cite.isEnabled = !requireSources
                        run.text = if (last == null) "Retry" else "Ask again"
                        run.visibility = View.VISIBLE
                        cancel.visibility = View.GONE
                    }
                }
            }
        }
        if (remote) body.button("Share selection with another app…") {
            worker.execute {
                try {
                    fun canShare() = eligible(evidence.keys)
                    check(canShare())
                    val share = Intent(Intent.ACTION_SEND)
                    share.type = if (image == null) "text/plain" else "image/png"
                    if (selection.isNotBlank()) share.putExtra(Intent.EXTRA_TEXT,selection)
                    if (image != null) {
                        val dir = File(activity.cacheDir,"selected").apply { mkdirs() }
                        dir.listFiles()?.filter { System.currentTimeMillis()-it.lastModified() > 3600000 }?.forEach { it.delete() }
                        val file = File.createTempFile("folio-",".png",dir)
                        file.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG,100,it)) }
                        val uri = androidx.core.content.FileProvider.getUriForFile(activity,activity.packageName+".selection",file)
                        share.putExtra(Intent.EXTRA_STREAM,uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        share.clipData = android.content.ClipData.newRawUri("Selected ink",uri)
                    }
                    check(canShare())
                    ui { activity.startActivity(Intent.createChooser(share,"Share selection")) }
                } catch (_: Exception) { ui { status.text = activity.getString(R.string.share_error) } }
            }
        }
        dialog.setOnDismissListener { stop() }
    }
    /**
     * A compared answer, paragraph by paragraph. Each verified citation opens its passage; a
     * paragraph without one is labelled unsupported. A cited paragraph is never called true.
     */
    private fun reviewedText(answer: Answer, passages: Map<String, String>): CharSequence {
        val out = android.text.SpannableStringBuilder()
        val flag = android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        val paragraphs = runCatching { folio.research.reviewGenerated(answer.text, passages) }.getOrElse { return answer.text }
        for ((index, p) in paragraphs.withIndex()) {
            if (index > 0) out.append("\n\n")
            val start = out.length
            out.append(p.text)
            for (m in Regex("""\[([-a-zA-Z0-9_.]{1,128})]""").findAll(p.text)) {
                val id = m.groupValues[1]
                if (id !in p.ids) continue
                out.setSpan(object : android.text.style.ClickableSpan() {
                    override fun onClick(widget: View) = openPassage(id)
                }, start + m.range.first, start + m.range.last + 1, flag)
            }
            val label = "\n" + if (p.support == folio.research.ParagraphSupport.UNSUPPORTED) p.support.title
                else p.support.title + " · " + p.ids.joinToString(" ") { "[$it]" }
            val at = out.length
            out.append(label)
            out.setSpan(android.text.style.ForegroundColorSpan(
                if (p.support == folio.research.ParagraphSupport.UNSUPPORTED) colors.warn else colors.soft), at, out.length, flag)
            out.setSpan(android.text.style.RelativeSizeSpan(.82f), at, out.length, flag)
        }
        return out
    }

    /** Shows the cited passage on top of the preview, which stays open until accepted or closed. */
    private fun openPassage(id: String) = activity.work({
        store.list().firstNotNullOfOrNull { d -> d.excerpts.firstOrNull { it.id == id && it.sourceId == d.id }?.let { d to it } }
    }) { found ->
        if (found == null) activity.notice("Link unresolved. Check the source and Trash.")
        else activity.passageDetails(found.first, found.second)
    }

    // Only verified citations receive emphasis. Generated URLs stay inert.
    private fun responseText(answer: Answer) = android.text.SpannableString(answer.text).apply {
        val flag = android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        for (m in Regex("""```[\s\S]*?```|`[^`\n]+`""").findAll(answer.text)) {
            setSpan(android.text.style.TypefaceSpan("monospace"), m.range.first, m.range.last + 1, flag)
        }
        for (m in Regex("""\[([-a-zA-Z0-9_.]{1,128})]""").findAll(answer.text)) {
            if (m.groupValues[1] in answer.citations)
                setSpan(android.text.style.ForegroundColorSpan(colors.accent), m.range.first, m.range.last + 1, flag)
        }
    }

    fun close() {
        hideOffer()
        main.removeCallbacksAndMessages(null)
        if (visible) foreground(false)
        statusWatchers.clear()
        closed = true
        val running = synchronized(this) { coordinator.also { coordinator = null } }
        if (forgetting) io.shutdown() else io.shutdownNow()
        worker.shutdownNow()
        closer.execute { running?.close(); current?.close(); assistantPeer?.close() }
        closer.shutdown()
    }
}
