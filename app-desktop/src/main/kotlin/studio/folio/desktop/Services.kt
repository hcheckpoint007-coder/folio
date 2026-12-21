package studio.folio.desktop

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import folio.Doc
import folio.Store
import folio.assistant.*
import folio.transport.*
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import java.awt.*
import java.awt.event.*
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.time.LocalTime
import java.util.Base64
import java.util.concurrent.*
import javax.imageio.ImageIO
import javax.swing.*

// Security.framework is loaded only after the user enables local pairing.
internal interface Security : Library {
    fun SecKeychainAddGenericPassword(chain: Pointer?, sl: Int, service: String, al: Int, account: String,
                                      size: Int, data: ByteArray, item: PointerByReference?): Int
    fun SecKeychainFindGenericPassword(chain: Pointer?, sl: Int, service: String, al: Int, account: String,
                                       size: IntByReference, data: PointerByReference, item: PointerByReference): Int
    fun SecKeychainItemFreeContent(attrs: Pointer?, data: Pointer): Int
    fun SecKeychainItemDelete(item: Pointer): Int
}
internal interface CoreFoundation : Library { fun CFRelease(item: Pointer) }

internal class Vault(private val account: String, private val name: String = "studio.folio.pair") {
    private val security by lazy { Native.load("Security", Security::class.java) }
    private val cf by lazy { Native.load("CoreFoundation", CoreFoundation::class.java) }
    fun read(delete: Boolean = false): String? {
        val size = IntByReference()
        val bytes = PointerByReference()
        val item = PointerByReference()
        val result = security.SecKeychainFindGenericPassword(null, name.length, name, account.length, account, size, bytes, item)
        if (result == -25300) return null
        check(result == 0)
        return try {
            if (delete) { check(security.SecKeychainItemDelete(item.value) == 0); null }
            else String(bytes.value.getByteArray(0, size.value), Charsets.UTF_8)
        } finally {
            security.SecKeychainItemFreeContent(null, bytes.value)
            cf.CFRelease(item.value)
        }
    }
    fun add(value: String) {
        val bytes = value.toByteArray()
        try {
            check(security.SecKeychainAddGenericPassword(null, name.length, name, account.length, account, bytes.size, bytes, null) == 0)
        } finally { bytes.fill(0) }
    }
}

private fun ui(task: () -> Unit) = SwingUtilities.invokeLater(task)
private fun picture(data: String): ImageIcon {
    val qr = QRCodeWriter().encode(data, BarcodeFormat.QR_CODE, 252, 252)
    val img = BufferedImage(qr.width, qr.height, BufferedImage.TYPE_INT_RGB)
    for (y in 0 until qr.height) for (x in 0 until qr.width) img.setRGB(x, y, if (qr[x,y]) 0 else 0xffffff)
    return ImageIcon(img)
}

internal class Services(private val window: JFrame, private val store: Store, private val refresh: () -> Unit,
                        private val documents: () -> List<Doc>) {
    private val io = Executors.newSingleThreadScheduledExecutor { Thread(it, "Folio pairing").apply { isDaemon = true } }
    private val work = Executors.newSingleThreadExecutor { Thread(it, "Folio assistant").apply { isDaemon = true } }
    private val vault = Vault(store.device)
    private val enabled = File(store.root, "paired")
    private var identity: HeldCertificate? = null
    @Volatile private var pairing: Pairing? = null
    @Volatile private var host: Host? = null
    @Volatile private var status = "Offline · only on this Mac"
    @Volatile private var closed = false
    private var job: Cancel? = null

    init { io.execute { if (enabled.isFile) runCatching { start(restore = true) }.onFailure { status = "Check Keychain and port 48528" } } }

    private fun start(restore: Boolean = false) {
        if (host != null) return
        val saved = if (enabled.exists()) vault.read() else null
        if (restore && saved == null) {
            status = "Pairing unavailable · revoke and reconnect"
            return
        }
        val cert = identity ?: if (saved != null) HeldCertificate.decode(saved.substringAfter('\n'))
            else HeldCertificate.Builder().commonName("Folio").duration(3650, TimeUnit.DAYS).build()
        identity = cert
        val pair = pairing ?: Pairing({ token ->
            if (token == null) {
                vault.read(delete = true)
                enabled.delete()
            } else {
                vault.add(token + "\n" + cert.certificatePem() + cert.privateKeyPkcs8Pem())
                try { enabled.writeText("Folio 1") } catch (e: Exception) {
                    vault.read(delete = true)
                    throw e
                }
            }
        }, saved?.substringBefore('\n'))
        pairing = pair
        val ssl = HandshakeCertificates.Builder().heldCertificate(cert).build().sslContext()
        val listener = Host(ssl, InetAddress.getByName("0.0.0.0"), 48528, pair, store) { changes ->
            status = if (store.deferredSyncChanges() > 0) "Private history · some edits stayed on the tablet"
                else "Tablet connected · " + LocalTime.now().withNano(0)
            if (changes > 0) ui(refresh)
        }
        listener.usage = ::recordUsage
        host = listener
        if (closed) listener.close()
        status = if (pair.paired()) "Paired · waiting for tablet" else "Ready to pair"
    }

    fun sync() {
        val dialog = JDialog(window, "Local sync", true)
        dialog.dismissWithEscape()
        val panel = column().pad(22,24)
        val state = label(status, Design.accent)
        val image = JLabel().describe("One-use pairing QR code","The invitation is also available as text.")
        val address = textField("",24).describe("Local network address")
        val invite = textField("",36).describe("One-use pairing invitation").apply { isEditable = false }
        val fingerprintLabel = label("")
        val expiry = label("Pair on a trusted Wi-Fi network. Keep the invitation private.")
        val timer = Timer(800) {
            state.text = status
            if (pairing?.paired() == true) { image.icon = null; invite.text = ""; fingerprintLabel.text = ""; expiry.text = "Automatic sync is on while both apps are open." }
        }
        fun task(body: () -> Unit) {
            io.execute {
                try { body() }
                catch (_: Throwable) { status = "Could not pair. Check the LAN address, Keychain and port." }
            }
        }
        task {
            val lan = NetworkInterface.getNetworkInterfaces().toList().sortedBy { it.name != "en0" }
                .flatMap { it.inetAddresses.toList() }.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
            if (lan != null) ui { address.text = lan.hostAddress }
        }
        val create = action("Create invitation", primary = true) {
            val ip = address.text.trim()
            task {
                start()
                val p = pairing!!
                if (p.paired()) status = "Revoke the existing tablet before pairing another."
                else {
                    val value = try { Endpoint(ip, 48528, fingerprint(identity!!.certificate), p.invite()).encode() }
                    catch (failure: Exception) { host?.close(); host = null; throw failure }
                    val qr = picture(value)
                    io.schedule({
                        if (p === pairing && p.expire()) {
                            host?.close()
                            host = null
                            status = "Invitation expired · create another to pair"
                            ui { invite.text = ""; image.icon = null; fingerprintLabel.text = "" }
                        }
                    },5,TimeUnit.MINUTES)
                    status = "One use · expires in five minutes"
                    ui {
                        fingerprintLabel.text = "Verify · " + Endpoint.parse(value).pin
                        invite.text = value
                        image.icon = qr
                        dialog.pack()
                        dialog.setLocationRelativeTo(window)
                    }
                }
            }
        }
        val revoke = action("Revoke and stop") {
            task {
                host?.close()
                host = null
                if (pairing != null) pairing?.revoke()
                else { vault.read(delete = true); enabled.delete() }
                pairing = null
                identity = null
                status = "Sync off · invitation and tablet revoked"
                ui { image.icon = null; invite.text = ""; fingerprintLabel.text = ""; expiry.text = "Pair on a trusted Wi-Fi network." }
            }
        }
        panel.add(label("Connect your tablet", Design.ink, Design.serif(23)).fillRow(38))
        panel.add(state.fillRow(26))
        panel.add(expiry.fillRow(28))
        panel.add(row(label("Mac IPv4"),address,create).fillRow(42))
        panel.add(fingerprintLabel.fillRow(24))
        panel.add(image)
        panel.add(label("Scan on the tablet or copy this invitation into Local sync.").fillRow(24))
        panel.add(invite.fillRow(30))
        val local = JCheckBox("Let paired tablet use local Ollama for this session", host?.allowLocalInference == true)
        local.addActionListener {
            val listener = host
            if (listener == null) { status = "Create an invitation first"; local.isSelected = false }
            else listener.allowLocalInference = local.isSelected
        }
        panel.add(local.fillRow(30))
        val cloud = JCheckBox("Let tablet request one-time approval for paid APIs", host?.cloudApproval != null)
        cloud.addActionListener {
            val listener = host
            if (listener == null) { status = "Create an invitation first"; cloud.isSelected = false }
            else listener.cloudApproval = if (cloud.isSelected) ::approve else null
        }
        panel.add(cloud.fillRow(30))
        panel.add(row(revoke, action("Done") { dialog.dispose() }).fillRow(42))
        dialog.contentPane = panel
        dialog.pack()
        dialog.setLocationRelativeTo(window)
        timer.start()
        dialog.isVisible = true
        timer.stop()
        dialog.dispose()
    }

    @Synchronized private fun recordUsage(request: Request, usage: Usage) {
        val model = request.model.takeIf { request.provider != Provider.MOCK }.orEmpty()
        File(store.root,"usage.tsv").appendText("${System.currentTimeMillis()}\t${request.provider.name}\t$model\t${usage.input ?: "?"}\t${usage.output ?: "?"}\n")
    }

    // The peer can request a confirmation, never supply a key, host, URL or tool.
    private fun approve(request: Request): CharArray? {
        val picture = request.png?.let {
            val bytes = Base64.getDecoder().decode(it)
            val header = java.nio.ByteBuffer.wrap(bytes)
            require(header.long == 0x89504E470D0A1A0AUL.toLong())
            require(header.int == 13 && header.int == 0x49484452)
            require(header.int in 1..3072 && header.int in 1..3072)
            requireNotNull(ImageIO.read(bytes.inputStream()))
        }
        var result: CharArray? = null
        SwingUtilities.invokeAndWait {
            if (closed) return@invokeAndWait
            val view = column().pad(12,16)
            val secret = JPasswordField(28).describe("One-use API key")
            val text = JTextArea(request.userContent(),9,44).describe("Tablet request").apply { isEditable=false; lineWrap=true; wrapStyleWord=true }
            view.add(label("From paired tablet · ${request.provider.title} · ${request.model}").fillRow(30))
            view.add(label("Up to ${request.maxTokens} output tokens. Charges unknown.").fillRow(28))
            view.add(scroll(text).fillRow(150))
            if (picture != null) {
                val ratio = minOf(1.0,430.0/picture.width,150.0/picture.height)
                view.add(JLabel(ImageIcon(picture.getScaledInstance(maxOf(1,(picture.width*ratio).toInt()),
                    maxOf(1,(picture.height*ratio).toInt()),Image.SCALE_SMOOTH))).describe("Image attached by paired tablet"))
            }
            view.add(row(label("One-use API key"),secret).fillRow(42))
            val pane = JOptionPane(view,JOptionPane.WARNING_MESSAGE,JOptionPane.OK_CANCEL_OPTION,
                null,arrayOf("Send once","Decline"),"Decline")
            val prompt = pane.createDialog(window,"Confirm paid tablet request")
            val timeout = Timer(45000) { prompt.dispose() }.apply { isRepeats=false; start() }
            prompt.isVisible = true
            timeout.stop()
            if (pane.value == "Send once" && secret.password.isNotEmpty()) result = secret.password
            secret.text = ""
            prompt.dispose()
        }
        return result
    }

    fun ask(doc: Doc, selection: String, image: BufferedImage? = null, requireSources: Boolean = false,
            pin: ((Doc) -> Boolean)? = null, apply: ((String) -> Unit)? = null) {
        if (selection.isBlank() && image == null) {
            JOptionPane.showMessageDialog(window, "Select text or a region of ink first.")
            return
        }
        val dialog = JDialog(window, "Ask about selection", true)
        dialog.dismissWithEscape()
        val panel = column().pad(18,24)
        val provider = JComboBox(Provider.entries.filter { it != Provider.CHATGPT && (!doc.localOnly || !it.cloud) }.toTypedArray())
        val model = textField("",16)
        val apiKey = JPasswordField(20).apply { isEnabled = false }
        val cap = JSpinner(SpinnerNumberModel(512,32,4096,32))
        val question = JComboBox(prompts.toTypedArray()).apply { isEditable = true }
        provider.describe("Model provider")
        model.describe("Model")
        apiKey.describe("One-use API key")
        cap.describe("Output cap in tokens")
        question.describe("Question")
        (question.editor.editorComponent as? JComponent)?.describe("Question")
        val grounded = JCheckBox("Cite selected excerpts", false).apply { isEnabled = false }
        val evidence = doc.excerpts.filter { it.quote.isNotBlank() && selection.contains(it.quote) }
            .associate { it.id to it.quote }
        if (requireSources && evidence.isEmpty()) return
        grounded.isSelected = requireSources
        grounded.isEnabled = !requireSources && evidence.isNotEmpty()
        val hard = JCheckBox("Require guaranteed cost cap")
        hard.toolTipText = "Cloud pricing cannot be guaranteed. Blocks paid requests when enabled."
        var memory: Doc? = null
        val include = JButton("Add memory…").apply { isVisible = !doc.localOnly }
        val pinResult = JButton("Pin to ink").apply { isVisible=pin != null; isEnabled=false }
        val installed = JButton("Installed…").apply { isVisible=false }
        val state = label("Offline demonstration · no data sent", Design.accent)
        fun textArea(value: String) = JTextArea(value).apply {
            lineWrap = true; wrapStyleWord = true; isEditable = false
            font = Design.serif(16); foreground = Design.ink; background = Design.desk
            pad(10,12)
        }
        val original = textArea(selection).describe("Selected context")
        val inspect = JButton("Preview request…")
        fun context() = memory?.let { selection + "\n\nProject note (context only)\n" + it.text } ?: selection
        include.addActionListener {
            if (memory != null) {
                memory = null
                include.text = "Add memory…"
                original.text = selection
                return@addActionListener
            }
            val notes = projectNotes(doc, documents(), MEMORY)
            if (notes.isEmpty()) {
                JOptionPane.showMessageDialog(dialog, "Use Research → Remember in Project to add a note first.")
                return@addActionListener
            }
            val picker = JList(notes.indices.map { "Note ${it+1}" }.toTypedArray()).apply {
                selectionMode=ListSelectionModel.SINGLE_SELECTION
            }
            val preview = textArea("").describe("Project memory preview")
            picker.addListSelectionListener { preview.text = notes.getOrNull(picker.selectedIndex)?.text.orEmpty() }
            picker.selectedIndex = 0
            val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT,scroll(picker),scroll(preview))
            split.preferredSize = Dimension(470,220)
            if (JOptionPane.showConfirmDialog(dialog,split,"Include this project note?",JOptionPane.OK_CANCEL_OPTION)==JOptionPane.OK_OPTION) {
                memory = notes.getOrNull(picker.selectedIndex) ?: return@addActionListener
                original.text=context()
                include.text="Remove memory"
            }
        }
        fun previewRequest() {
            val evidenceMap = if (grounded.isSelected) evidence else emptyMap()
            val r = Request(context(),question.editor.item.toString(),provider.selectedItem as Provider,
                model.text.trim(),evidence=evidenceMap,maxTokens=cap.value as Int)
            val content = textArea("${r.provider.title} · ${r.model} · ${r.maxTokens} output tokens maximum\n" +
                "Images attached: ${if (image==null) 0 else 1} · input tokens and cost unknown\n\n" +
                r.instructions()+"\n\n"+r.userContent())
            content.describe("Request text and scope")
            JOptionPane.showMessageDialog(dialog,scroll(content).apply { preferredSize=Dimension(550,350) },
                "Request text and scope",JOptionPane.PLAIN_MESSAGE)
        }
        inspect.addActionListener { previewRequest() }
        installed.addActionListener {
            installed.isEnabled = false
            work.execute {
                val names = runCatching { Assistant.installed() }.getOrDefault(emptyList())
                ui {
                    installed.isEnabled = true
                    if (dialog.isShowing && provider.selectedItem == Provider.OLLAMA) {
                        if (names.isEmpty()) state.text = "No local models available. Check Ollama."
                        else {
                            val name = JOptionPane.showInputDialog(dialog,"Installed local models","Ollama",
                                JOptionPane.PLAIN_MESSAGE,null,names.toTypedArray(),names.first()) as? String
                            if (name != null) model.text=name
                        }
                    }
                }
            }
        }
        val result = textArea("").describe("Assistant response")
        val save = JButton("Save as generated note").apply { isEnabled = false }
        val accept = JButton("Review edit").apply { isEnabled = false }
        val send = JButton("Run")
        val stop = JButton("Stop").apply { isEnabled = false }
        var last: Pair<Request, Answer>? = null
        model.isEnabled = false
        fun reset() {
            save.isEnabled = false; accept.isEnabled = false; pinResult.isEnabled=false; last = null
        }
        fun busy(value: Boolean) {
            send.isEnabled = !value; stop.isEnabled = value; provider.isEnabled = !value
            question.isEnabled = !value; cap.isEnabled = !value
            model.isEnabled = !value && provider.selectedItem != Provider.MOCK
            apiKey.isEnabled = !value && (provider.selectedItem as Provider).cloud
            grounded.isEnabled = !value && !requireSources && evidence.isNotEmpty()
            hard.isEnabled = !value
            include.isEnabled = !value
            installed.isVisible = provider.selectedItem == Provider.OLLAMA
            installed.isEnabled = !value
        }
        provider.addActionListener {
            reset()
            val p = provider.selectedItem as Provider
            apiKey.text = ""
            model.text = ""
            busy(false)
            state.text = when (p) {
                Provider.MOCK -> "Offline demonstration · no data sent"
                Provider.OLLAMA -> "Enter an installed local model · loopback only"
                else -> "Enter model and key · provider charges apply · key used once"
            }
        }
        send.addActionListener {
            reset()
            val chosen = provider.selectedItem as Provider
            val which = model.text.trim()
            val prompt = question.editor.item.toString()
            val sources = if (grounded.isSelected) evidence else emptyMap()
            val limit = cap.value as Int
            val strict = hard.isSelected
            if (chosen.cloud && strict) {
                state.text = "Blocked · an exact monetary ceiling cannot be guaranteed."
                return@addActionListener
            }
            val chosenMemory = memory
            val payload = context()
            if (chosenMemory != null && chosenMemory !in projectNotes(doc,documents(),MEMORY)) {
                state.text="Memory changed. Select it again."
                return@addActionListener
            }
            if (chosen.cloud && JOptionPane.showConfirmDialog(dialog,
                    "Send the displayed selection and question to ${chosen.title}?\n" +
                    "${sources.size} cited excerpts · ${if (image == null) 0 else 1} image · up to $limit output tokens.\nCost unknown. API charges may apply.",
                    "Confirm external request", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return@addActionListener
            // This older window asks before every request, and that answer is the permission for this one.
            // Only for this request: the switch goes back to what it was when it ends, so one confirmation never opens later requests.
            val wasAllowed = folio.assistant.Outside.allowed
            folio.assistant.Outside.allowed = chosen.cloud
            val key = apiKey.password
            apiKey.text = ""
            val cancel = Cancel()
            job = cancel
            busy(true)
            result.text = ""
            state.text = "Waiting for ${chosen.title}…"
            work.execute {
                try {
                    val png = image?.let { val out = ByteArrayOutputStream(); ImageIO.write(it,"png",out); Base64.getEncoder().encodeToString(out.toByteArray()) }
                    if (chosen.cloud || chosenMemory != null) {
                        check(!store.isProtected(doc.project) && store.get(doc.id)?.let { !it.localOnly && !it.deleted && it.project == doc.project } == true)
                        if (chosenMemory != null) check(store.get(chosenMemory.id) == chosenMemory)
                        check(doc.excerpts.filter { it.id in sources }.all { e ->
                            store.get(e.sourceId)?.let { !it.localOnly && !it.deleted && (!requireSources || it.project==doc.project) && it.pdfHash == e.hash && e in it.excerpts } == true
                        })
                    }
                    val request = Request(payload, prompt, chosen, which, png, sources, limit, doc.localOnly, strict)
                    val answer = Assistant.run(request, String(key), cancel) { chunk -> ui { result.append(chunk) } }
                    val usage = answer.usage
                    recordUsage(request,usage)
                    ui {
                        state.text = "Generated · ${chosen.title} · ${usage.input ?: "?"} in / ${usage.output ?: "?"} out"
                        last = request to answer
                        save.isEnabled = true
                        pinResult.isEnabled = pin != null
                        accept.isEnabled = chosenMemory == null && apply != null && editable(selection) && editable(answer.text) && image == null && sources.isEmpty()
                    }
                } catch (e: Exception) {
                    ui {
                        result.text = ""
                        state.text = when (e) {
                            is AssistantError -> e.message
                            is CancellationException -> "Stopped"
                            is IllegalArgumentException -> "Check the model, selection length and token limit."
                            else -> "Request interrupted. Check the model and connection."
                        }
                    }
                } finally {
                    key.fill('\u0000')
                    folio.assistant.Outside.allowed = wasAllowed
                    ui { busy(false) }
                }
            }
        }
        stop.addActionListener { val active = job; io.execute { active?.stop() } }
        accept.addActionListener {
            val answer = last?.second ?: return@addActionListener
            val diff = JPanel(GridLayout(1,2,10,0)).apply {
                preferredSize = Dimension(680,275)
                add(scroll(textArea("Original\n\n$selection")))
                add(scroll(textArea("Proposed\n\n${answer.text}")))
            }
            if (JOptionPane.showConfirmDialog(dialog, diff, "Replace selected text?", JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) {
                apply?.invoke(answer.text)
                dialog.dispose()
            }
        }
        pinResult.addActionListener {
            val (r,a) = last ?: return@addActionListener
            if (pin?.invoke(a.asNote(doc,r)) == true) dialog.dispose()
        }
        save.addActionListener {
            val (request, answer) = last ?: return@addActionListener
            save.isEnabled = false
            work.execute {
                runCatching { store.save(answer.asNote(doc, request)) }
                    .onSuccess { ui { refresh(); dialog.dispose() } }
                    .onFailure { ui { save.isEnabled = true; state.text = "Could not save. Check available space." } }
            }
        }
        panel.add(row(label(if (requireSources) "Selected sources" else "Selection", Design.ink, Design.serif(22)),include,inspect).fillRow(36))
        panel.add(scroll(original).apply { preferredSize = Dimension(550,90) }.fillRow(90))
        image?.let {
            val scale = minOf(1.0, 520.0 / it.width, 110.0 / it.height)
            panel.add(JLabel(ImageIcon(it.getScaledInstance(maxOf(1,(it.width*scale).toInt()),maxOf(1,(it.height*scale).toInt()),Image.SCALE_SMOOTH))).describe("Selected region attached to this request"))
        }
        panel.add(row(provider,label("Model"),model,installed).fillRow(36))
        panel.add(row(label("One-use API key"),apiKey,label("Output cap"),cap).fillRow(34))
        panel.add(row(question,grounded,send,stop).fillRow(38))
        panel.add(row(hard,label("Paid requests blocked when checked")).fillRow(32))
        panel.add(state.fillRow(28))
        panel.add(scroll(result).apply { preferredSize = Dimension(550,144) }.fillRow(144))
        val ledger = action("Usage") {
            work.execute {
                val f = File(store.root,"usage.tsv")
                val entries = if (f.isFile) f.useLines { rows -> rows.toList().takeLast(100) } else emptyList()
                ui {
                    val log = JTextArea(14,46).apply {
                        isEditable = false
                        text = "Time · Provider · Model · Input · Output\n" +
                            entries.joinToString("\n") { row ->
                                val date = row.substringBefore('\t').toLongOrNull()?.let { java.util.Date(it).toString() }.orEmpty()
                                date + " · " + row.substringAfter('\t').replace("\t"," · ")
                            }.ifEmpty { "No completed requests." }
                    }
                    if (JOptionPane.showOptionDialog(dialog,JScrollPane(log),"Last 100 completions · ? means unknown",
                        JOptionPane.DEFAULT_OPTION,JOptionPane.PLAIN_MESSAGE,null,arrayOf("Done","Clear usage"),"Done")==1)
                        work.execute { synchronized(this@Services) { f.delete() } }
                }
            }
        }
        panel.add(row(save,pinResult,accept,ledger,action("Dismiss") { dialog.dispose() }).fillRow(40))
        val viewport = scroll(panel,true)
        val screen = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
        viewport.preferredSize = Dimension(minOf(770,screen.width-50),minOf(panel.preferredSize.height+20,screen.height-90))
        dialog.contentPane = viewport
        dialog.pack()
        dialog.setLocationRelativeTo(window)
        dialog.isVisible = true
        val active = job
        io.execute { active?.stop() }
        dialog.dispose()
    }

    fun close() {
        closed = true
        host?.close()
        job?.stop()
        io.shutdownNow()
        work.shutdownNow()
    }
}
