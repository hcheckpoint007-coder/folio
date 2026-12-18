package studio.folio.desktop

import folio.Store
import folio.transport.Endpoint
import kotlinx.serialization.json.*
import org.junit.Assume.assumeTrue
import java.io.*
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.test.*

/**
 * The Mac half of the live two-device demonstration: the real helper on this Mac and the real tablet app on an
 * Android emulator. Skipped unless FOLIO_DEVICE_TEST=1 and ANDROID_SERIAL names an emulator. Run it through
 * scripts/check-live-sync.sh. The helper uses a temporary profile and in-memory secrets, so no Keychain item and
 * no personal library is touched. Every tablet connection passes through a local counting proxy.
 */
class LiveDeviceTest {
    private class Memory : Secrets {
        @Volatile var value: String? = null
        override fun read(delete: Boolean) = value.also { if (delete) value = null }
        override fun add(value: String) { this.value = value }
    }
    private class Client(profile: File, secrets: Secrets) : Closeable {
        private val toHelper = PipedOutputStream()
        private val fromHelper = PipedInputStream(1 shl 22)
        private val out = DataOutputStream(toHelper)
        private val input = DataInputStream(fromHelper)
        private val helper = Helper(profile, Wire(DataInputStream(PipedInputStream(toHelper, 1 shl 20)), DataOutputStream(PipedOutputStream(fromHelper))), 0, secrets, 600_000L)
        private val worker = thread { helper.serve() }
        private var last = 0L
        val events = CopyOnWriteArrayList<JsonObject>()
        private fun post(op: String, p: JsonObject): Long { val b = buildJsonObject { put("v", 1); put("id", ++last); put("op", op); put("p", p) }.toString().encodeToByteArray(); out.writeInt(b.size); out.write(b); out.flush(); return last }
        private fun next(): JsonObject { val b = ByteArray(input.readInt()); input.readFully(b); return Json.parseToJsonElement(b.decodeToString()).jsonObject }
        private fun answer(id: Long): JsonObject { while (true) { val m = next(); if ("event" in m) { if (events.size < 2000) events += m }; if (m["id"]?.jsonPrimitive?.long == id && "ok" in m) return m } }
        @Synchronized fun call(op: String, build: JsonObjectBuilder.() -> Unit = {}): JsonObject = answer(post(op, buildJsonObject(build))).also { assertTrue(it["ok"]!!.jsonPrimitive.boolean, "$op: $it") }["r"]!!.jsonObject
        override fun close() { out.close(); worker.join(20_000); helper.close() }
    }

    /** Forwards loopback connections to the helper and counts the bytes each way. */
    private class Proxy(private val target: Int) : Closeable {
        private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val port get() = server.localPort
        val toMac = AtomicLong(); val toTablet = AtomicLong(); val connections = AtomicInteger()
        private val open = CopyOnWriteArrayList<Socket>()
        private val accept = thread(isDaemon = true) {
            while (!server.isClosed) {
                val tablet = runCatching { server.accept() }.getOrNull() ?: break
                val mac = runCatching { Socket(InetAddress.getLoopbackAddress(), target) }.getOrNull() ?: run { tablet.close(); continue }
                tablet.tcpNoDelay = true; mac.tcpNoDelay = true
                connections.incrementAndGet(); open += tablet; open += mac
                pump(tablet, mac, toMac); pump(mac, tablet, toTablet)
            }
        }
        private fun pump(from: Socket, to: Socket, count: AtomicLong) = thread(isDaemon = true) {
            val buffer = ByteArray(65536)
            try {
                val input = from.getInputStream(); val output = to.getOutputStream()
                while (true) { val n = input.read(buffer); if (n < 0) break; count.addAndGet(n.toLong()); output.write(buffer, 0, n); output.flush() }
            } catch (_: IOException) { } finally { runCatching { to.shutdownOutput() }; runCatching { from.shutdownInput() } }
        }
        fun snapshot() = Triple(toMac.get(), toTablet.get(), connections.get())
        override fun close() { server.close(); open.forEach { runCatching { it.close() } } }
    }

    private val serial = System.getenv("ANDROID_SERIAL").orEmpty()
    private val adbPath = System.getenv("ADB") ?: System.getenv("ANDROID_HOME")?.let { "$it/platform-tools/adb" } ?: "adb"
    private val out = File(System.getenv("FOLIO_LIVE_OUT") ?: Files.createTempDirectory("folio-live").toString()).apply { mkdirs() }
    private val macLog = PrintWriter(FileWriter(File(out, "mac.log")), true)
    private val summary = StringBuilder()
    private fun note(line: String) { macLog.println("${System.currentTimeMillis()} $line"); summary.appendLine(line) }
    private fun trace(line: String) = macLog.println("${System.currentTimeMillis()} $line")

    private fun adb(vararg args: String, timeout: Long = 60): String {
        val p = ProcessBuilder(listOf(adbPath, "-s", serial) + args).redirectErrorStream(true).start()
        val text = p.inputStream.bufferedReader().readText()
        check(p.waitFor(timeout, TimeUnit.SECONDS)) { "adb ${args.joinToString(" ")} timed out" }
        return text.trim()
    }
    private fun shell(command: String) = adb("shell", command)

    /** A persistent `adb shell`, so reading the emulator clock costs one round trip, not a process start. */
    private inner class Clock : Closeable {
        private val p = ProcessBuilder(adbPath, "-s", serial, "shell").redirectErrorStream(true).start()
        private val w = p.outputStream.bufferedWriter()
        private val r = p.inputStream.bufferedReader()
        /** Offset = emulator clock − Mac clock in ms, with its ± half round trip, from the tightest of [n] samples. */
        fun offset(n: Int = 40): Pair<Double, Double> {
            var best = Double.MAX_VALUE to Double.MAX_VALUE
            repeat(n) {
                val a = System.nanoTime(); val wallA = System.currentTimeMillis()
                w.write("date +%s%N\n"); w.flush()
                val line = generateSequence { r.readLine() }.first { it.trim().matches(Regex("\\d{16,}")) }.trim()
                val b = System.nanoTime()
                val half = (b - a) / 2e6
                val device = line.toLong() / 1e6
                val mid = wallA + half
                if (half < best.second) best = (device - mid) to half
            }
            return best
        }
        override fun close() { runCatching { w.write("exit\n"); w.flush() }; p.destroy() }
    }

    /** Lines the tablet half logs under FolioLive, in order. */
    private class DeviceLine(val event: String, val time: Long, val detail: String) {
        fun field(name: String) = Regex("(?:^| )$name=(\\S*)").find(detail)?.groupValues?.get(1)
    }
    private val lines = CopyOnWriteArrayList<DeviceLine>()
    private val taken = HashMap<String, Int>()
    private var instrument: Process? = null
    private var instrumentOut = StringBuffer()
    private fun device(event: String, detail: String? = null, timeout: Long = 180_000): DeviceLine {
        val end = System.currentTimeMillis() + timeout
        val key = event + (detail ?: "")
        while (true) {
            val from = taken[key] ?: 0
            val index = (from until lines.size).firstOrNull { lines[it].event == event && (detail == null || lines[it].detail == detail) }
            if (index != null) { taken[key] = index + 1; return lines[index] }
            lines.lastOrNull { it.event == "TIMEOUT" }?.let { fail("The tablet timed out waiting for ${it.detail}") }
            if (instrument?.isAlive == false) fail("The tablet test ended before $event: ${instrumentOut.toString().takeLast(1500)}")
            if (System.currentTimeMillis() > end) fail("Timed out waiting for the tablet's $event $detail")
            Thread.sleep(5)
        }
    }
    /** Answers the tablet's WAIT for [step]. */
    private fun release(step: String, first: () -> Unit = {}) {
        device("WAIT", step); first()
        shell("run-as studio.folio.tablet sh -c 'mkdir -p cache/live && touch cache/live/$step'")
    }
    private fun screenshot(name: String) {
        val file = File(out, "$name.png")
        val p = ProcessBuilder(adbPath, "-s", serial, "exec-out", "screencap", "-p").redirectOutput(file).start()
        check(p.waitFor(30, TimeUnit.SECONDS))
        runCatching { ProcessBuilder("sips", "-Z", "1600", file.path).redirectErrorStream(true).start().waitFor(30, TimeUnit.SECONDS) }
        trace("screenshot $name ${file.length()} bytes")
    }
    private fun startInstrument(name: String, vararg extras: String) {
        instrumentOut = StringBuffer()
        val p = ProcessBuilder(listOf(adbPath, "-s", serial, "shell", "am", "instrument", "-w") + extras.toList() +
            "studio.folio.tablet.test/androidx.test.runner.AndroidJUnitRunner").redirectErrorStream(true).start()
        instrument = p
        val sink = instrumentOut
        thread(isDaemon = true) { p.inputStream.bufferedReader().forEachLine { sink.appendLine(it) }; File(out, "instrument-$name.txt").writeText(sink.toString()) }
    }
    private fun finishInstrument(name: String): String {
        val p = instrument!!
        check(p.waitFor(120, TimeUnit.SECONDS)) { "The $name instrumentation did not finish" }
        Thread.sleep(300)
        return instrumentOut.toString()
    }

    private fun JsonObject.s(key: String) = this[key]!!.jsonPrimitive.content
    private fun JsonObject.i(key: String) = this[key]!!.jsonPrimitive.int
    private fun status(c: Client) = c.call("sync").let { s -> "state=${s.s("state")} label=\"${s.s("label")}\" pending=${s.i("pending")} conflicts=${s.i("conflicts")} watching=${s.s("watching")}" }
    private fun waitMac(c: Client, what: String, timeout: Long = 60_000, test: (JsonObject) -> Boolean): Long {
        val end = System.currentTimeMillis() + timeout
        while (true) {
            if (test(c.call("sync"))) return System.currentTimeMillis()
            if (System.currentTimeMillis() > end) fail("Timed out on the Mac waiting for $what: ${status(c)}")
            Thread.sleep(20)
        }
    }
    /** Polls the helper's own read of the note every 5 ms; returns the Mac time it first contained [token]. */
    private fun waitText(c: Client, id: String, what: String, timeout: Long = 60_000, test: (String) -> Boolean): Pair<Long, String> {
        val end = System.currentTimeMillis() + timeout
        while (true) {
            val text = c.call("open") { put("id", id) }.s("text")
            if (test(text)) return System.currentTimeMillis() to text
            if (System.currentTimeMillis() > end) fail("Timed out on the Mac waiting for $what")
            Thread.sleep(5)
        }
    }
    /** The way a Mac editor saves: from the version it has open, replacing one paragraph. */
    private fun editParagraph(c: Client, id: String, prefix: String, add: String): JsonObject {
        val open = c.call("open") { put("id", id) }
        val text = open.s("text")
        val paragraphs = text.split("\n\n").toMutableList()
        val at = paragraphs.indexOfFirst { it.startsWith(prefix) }
        check(at >= 0) { "No paragraph starts with $prefix" }
        paragraphs[at] = paragraphs[at] + add
        val edited = c.call("edit") { put("id", id); put("token", open.s("token")); putJsonObject("patch") { put("text", paragraphs.joinToString("\n\n")) } }
        if (edited["conflict"]!!.jsonPrimitive.boolean) { editConflicts++; note("The helper answered a Mac edit ($add) with conflict=true") }
        return edited
    }
    private var editConflicts = 0
    private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)
    private fun stats(name: String, values: List<Double>): String {
        if (values.isEmpty()) return "$name: no samples"
        val sorted = values.sorted()
        fun q(p: Double) = sorted[((p * sorted.size).toInt().coerceAtMost(sorted.size - 1))]
        val median = if (sorted.size % 2 == 1) sorted[sorted.size / 2] else (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2
        return "$name: n=${sorted.size} median=${"%.0f".format(median)} p95=${"%.0f".format(q(.95))} max=${"%.0f".format(sorted.last())} min=${"%.0f".format(sorted.first())} ms"
    }

    @Test fun macAndEmulator() {
        assumeTrue("Set FOLIO_DEVICE_TEST=1", System.getenv("FOLIO_DEVICE_TEST") == "1")
        assumeTrue("ANDROID_SERIAL must name an emulator", Regex("emulator-\\d+").matches(serial))
        assertEquals("1", shell("getprop ro.kernel.qemu"), "Not an emulator")
        note("Run started ${java.time.ZonedDateTime.now()}")
        note("Emulator $serial: ${shell("getprop ro.build.fingerprint")} (Android ${shell("getprop ro.build.version.release")}, SDK ${shell("getprop ro.build.version.sdk")}), screen ${shell("wm size")}")
        note("App: ${shell("dumpsys package studio.folio.tablet 2>/dev/null | grep versionName").lines().first().trim()}")
        // A fresh helper cannot talk to a pairing left by an earlier run, so only then is the tablet reset.
        if (shell("run-as studio.folio.tablet ls no_backup/peer 2>/dev/null").contains("peer")) {
            // Clearing removes every note on that emulator. It happens only when the person running this says so.
            check(System.getenv("FOLIO_LIVE_RESET") == "1") {
                "The emulator's Folio is already paired. Set FOLIO_LIVE_RESET=1 to erase its library and pairing, or use a fresh emulator."
            }
            note("Tablet held an earlier pairing; cleared with pm clear: ${shell("pm clear studio.folio.tablet")}")
        }
        shell("cmd connectivity airplane-mode disable")

        val root = Files.createTempDirectory("folio-live-mac").toFile()
        val profile = File(root, "library")
        val clock = Clock()
        val proxyHolder = arrayOfNulls<Proxy>(1)
        try {
            val start = clock.offset()
            note("Clock offset at start (emulator − Mac): ${"%.1f".format(start.first)} ms ± ${"%.1f".format(start.second)} ms (tightest of 40 adb shell round trips)")
            Client(profile, Memory()).use { c ->
                val n7 = c.call("create") { put("kind", "NOTE"); put("title", "Seminar note 7"); put("project", "Inbox")
                    put("text", "Seminar note 7\n\nMac: M00\n\nTablet: T00\n\nEnd of the synthetic seminar note.") }.s("id")
                val n8 = c.call("create") { put("kind", "NOTE"); put("title", "Seminar note 8"); put("project", "Inbox")
                    put("text", "Seminar note 8\n\nReading list:") }.s("id")
                val ready = c.call("invite") { put("address", "10.0.2.2") }
                val helperPort = ready.i("port")
                val proxy = Proxy(helperPort).also { proxyHolder[0] = it }
                val given = Endpoint.parse(ready.s("invitation"))
                val viaProxy = Endpoint(given.host, proxy.port, given.pin, given.credential).encode()
                note("Helper listening on port $helperPort; tablet invited to 10.0.2.2:${proxy.port} (counting proxy on this Mac's loopback)")

                shell("logcat -c")
                val logcat = ProcessBuilder(adbPath, "-s", serial, "logcat", "-v", "raw", "-s", "FolioLive:I").redirectErrorStream(true).start()
                val deviceLog = PrintWriter(FileWriter(File(out, "device.log")), true)
                thread(isDaemon = true) {
                    logcat.inputStream.bufferedReader().forEachLine { l ->
                        val parts = l.split('|', limit = 3)
                        if (parts.size == 3 && parts[1].toLongOrNull() != null) {
                            lines += DeviceLine(parts[0], parts[1].toLong(), parts[2]); deviceLog.println(l)
                        }
                    }
                }
                try {
                    val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(viaProxy.toByteArray())
                    startInstrument("live", "-e", "class", "studio.folio.tablet.LiveDeviceTest#live", "-e", "liveInvite", encoded)

                    // a. Pairing through the tablet's UI.
                    val pin = device("PIN")
                    note("a. The tablet's Verify your Mac dialog showed the helper's fingerprint: ${pin.field("matches")} (shown ${pin.field("shown")}…, helper ${ready.s("fingerprint").take(12)}…)")
                    val paired = device("PAIRED")
                    waitMac(c, "a confirmed first sync") { it["paired"]!!.jsonPrimitive.boolean && it.s("state") == "SYNCED" }
                    note("a. Tablet: ${paired.detail}")
                    note("a. Helper sync status after pairing: ${status(c)}")
                    note("a. ${device("ARRIVED").detail}")
                    note("a. Tablet diagnostics row: ${device("DIAGNOSTICS").detail}")
                    release("shot-diagnostics") { screenshot("tablet-sync-diagnostics") }
                    note("b. Library on the tablet: ${device("LIBRARY").detail}")
                    release("shot-library") { screenshot("tablet-library-status") }
                    note("b. ${device("OPENED").detail}")

                    // b and c. Ping-pong through the note that is open on the tablet.
                    release("pingpong")
                    val macToTablet = ArrayList<Double>(); val tabletToMac = ArrayList<Double>(); val roundTrip = ArrayList<Double>(); val bothWays = ArrayList<Double>()
                    var caretKept = 0; var sameDoc = 0
                    val offsets = ArrayList<Double>()
                    for (i in 1..20) {
                        editParagraph(c, n7, "Mac:", " M%02d".format(i))
                        val t0 = System.currentTimeMillis()
                        val (t3, _) = waitText(c, n7, "T%02d".format(i)) { it.contains("T%02d".format(i)) }
                        val seen = device("SEEN_M"); val typed = device("TYPED")
                        assertEquals("$i", seen.field("i")); assertEquals("true", typed.field("ok"))
                        val t1 = seen.time.toDouble(); val t2 = typed.time.toDouble()
                        macToTablet += t1 - start.first - t0
                        tabletToMac += t3 - (t2 - start.first)
                        roundTrip += (t3 - t0).toDouble()
                        bothWays += (t3 - t0) - (t2 - t1)
                        if (seen.field("caretKept") == "true") caretKept++
                        if (seen.field("sameDoc") == "true") sameDoc++
                        trace("pingpong i=$i t0=$t0 t1dev=${seen.time} t2dev=${typed.time} t3=$t3 ${seen.detail}")
                        if (i % 5 == 0) offsets += clock.offset(10).first
                    }
                    note("b. 20 Mac edits shown in the open tablet editor: caret kept after the tablet's own last word in $caretKept/20, same note stayed open in $sameDoc/20")
                    note("b. " + stats("Mac commit -> shown in tablet editor (one-way, offset-corrected)", macToTablet))
                    note("c. " + stats("typed on tablet -> readable through the helper (one-way, offset-corrected)", tabletToMac))
                    note("b+c. " + stats("round trip on the Mac clock (Mac commit -> tablet reply readable on Mac, includes tablet typing)", roundTrip))
                    note("b+c. " + stats("sum of both one-way legs, independent of the clock offset (round trip minus the tablet's own dwell)", bothWays))
                    note("Clock offset re-sampled during b/c: ${offsets.joinToString { "%.1f".format(it) }} ms")
                    release("shot-note") { screenshot("tablet-note-with-mac-text") }

                    // c. One stylus stroke.
                    release("ink")
                    val stroke = device("STROKE")
                    val inkEnd = System.currentTimeMillis() + 60_000
                    while (c.call("open") { put("id", n7) }.i("strokes") < 1) { check(System.currentTimeMillis() < inkEnd) { "No stroke on the Mac" }; Thread.sleep(5) }
                    val inkAt = System.currentTimeMillis()
                    val ink = c.call("ink") { put("id", n7); put("page", 0) }["strokes"]!!.jsonArray.map { it.jsonObject }
                    val onMac = ink.firstOrNull { it.s("id") == stroke.field("id") }
                    note("c. Stroke drawn on the tablet (${stroke.detail}) readable on the Mac after ${"%.0f".format(inkAt - (stroke.time - start.first))} ms (offset-corrected); helper ink read: ${ink.size} stroke(s), same id=${onMac != null}, tool=${onMac?.s("tool")}, points array length=${onMac?.get("points")?.let { (it as? JsonArray)?.size ?: it.toString().length }}")
                    release("ink-seen")

                    // d. Both at once.
                                        release("burst-notes")
                    val macFrom = System.currentTimeMillis()
                    for (k in 1..5) { editParagraph(c, n8, "Reading list:", " D%02d".format(k)); Thread.sleep(150) }
                    val macTo = System.currentTimeMillis()
                    waitText(c, n7, "E01..E05") { t -> (1..5).all { t.contains("E%02d".format(it)) } }
                    val typedNotes = device("BURST_TYPED"); val seenNotes = device("BURST_SEEN")
                    note("d. Different notes at once: Mac edited note 8 from ${macFrom} to ${macTo} (Mac clock); tablet typed into note 7 from ${typedNotes.field("from")} to ${typedNotes.field("to")} (emulator clock, offset ${"%.0f".format(start.first)} ms). Tablet then had all of D01..D05 in note 8 (${seenNotes.detail}); Mac had E01..E05 in note 7.")
                                        release("burst-same")
                    val sameFrom = System.currentTimeMillis()
                    for (k in 1..5) { editParagraph(c, n7, "Mac:", " P%02d".format(k)); Thread.sleep(150) }
                    val sameTo = System.currentTimeMillis()
                    waitText(c, n7, "Q01..Q05") { t -> (1..5).all { t.contains("Q%02d".format(it)) } }
                    val typedSame = device("BURST_TYPED"); device("BURST_SEEN")
                    note("d. Same note, different paragraphs at once: Mac P01..P05 from $sameFrom to $sameTo; tablet Q01..Q05 from ${typedSame.field("from")} to ${typedSame.field("to")} (emulator clock)")
                    Thread.sleep(1500)
                    release("report-d")
                    val dState = device("STATE", null)
                    Thread.sleep(1500)
                    val mac7 = c.call("open") { put("id", n7) }.s("text"); val mac8 = c.call("open") { put("id", n8) }.s("text")
                    val conflictsD = c.call("library").i("conflicts")
                    note("d. After both bursts: tablet ${dState.detail}; Mac note7=${sha(mac7)} note8=${sha(mac8)} conflicts=$conflictsD. Same text both sides: note7=${dState.field("note7") == sha(mac7)} note8=${dState.field("note8") == sha(mac8)}")
                    trace("note7 on Mac after d: ${mac7.replace("\n", "\\n")}")

                    // e. Offline and back, three rounds.
                    val levels = ArrayList<Double>(); val tabletSees = ArrayList<Double>(); val macSees = ArrayList<Double>()
                    for (round in 1..3) {
                        val f = "F%02d".format(round); val g = "G%02d".format(round)
                        var airplane = ""
                        release("offline-$round") {
                            shell("cmd connectivity airplane-mode enable")
                            airplane = shell("settings get global airplane_mode_on")
                            Thread.sleep(1500)
                        }
                        editParagraph(c, n7, "Mac:", " $g")
                        device("OFFLINE_TYPED")
                        val label = device("OFFLINE_LABEL")
                        val leaked = c.call("open") { put("id", n7) }.s("text").contains(f)
                        note("e$round. Airplane mode on (setting=$airplane). Mac added $g, tablet typed $f. 4 s later: tablet ${label.detail}; Mac had $f already: $leaked; helper ${status(c)}")
                        assertFalse(leaked, "The tablet's offline edit reached the Mac while airplane mode was on")
                        var restore = 0L; var restored = 0L
                        release("restore-$round") {
                            restore = System.currentTimeMillis()
                            shell("cmd connectivity airplane-mode disable")
                            restored = System.currentTimeMillis()
                        }
                        val (macAt, _) = waitText(c, n7, f, 330_000) { it.contains(f) }
                        val tab = device("SEEN_G")
                        val tabAt = tab.time - start.first
                        macSees += (macAt - restore).toDouble(); tabletSees += tabAt - restore; levels += maxOf(macAt.toDouble(), tabAt) - restore
                        note("e$round. Airplane mode off at Mac $restore (command returned after ${restored - restore} ms). Mac read $f after ${macAt - restore} ms; tablet showed $g after ${"%.0f".format(tabAt - restore)} ms (offset-corrected); ${tab.detail}")
                    }
                    note("e. " + stats("network restored -> Mac has the tablet's offline edit", macSees))
                    note("e. " + stats("network restored -> tablet editor shows the Mac's offline edit", tabletSees))
                    note("e. " + stats("network restored -> both sides level", levels))
                    Thread.sleep(2000)
                    release("report-final")
                    val fin = device("STATE")
                    Thread.sleep(1500)
                    val final7 = c.call("open") { put("id", n7) }.s("text")
                    val final8 = c.call("open") { put("id", n8) }.s("text")
                    val tokens = (1..20).flatMap { listOf("M%02d".format(it), "T%02d".format(it)) } + (1..5).flatMap { listOf("E%02d".format(it), "P%02d".format(it), "Q%02d".format(it)) } + (1..3).flatMap { listOf("F%02d".format(it), "G%02d".format(it)) }
                    val missing = tokens.filterNot { final7.contains(it) } + (1..5).map { "D%02d".format(it) }.filterNot { final8.contains(it) }
                    note("Final after the live run: tablet ${fin.detail}; Mac note7=${sha(final7)} note8=${sha(final8)} conflicts=${c.call("library").i("conflicts")}; identical note7=${fin.field("note7") == sha(final7)} note8=${fin.field("note8") == sha(final8)}; tokens missing on the Mac: ${missing.ifEmpty { listOf("none") }}")
                    note("Helper status at the end of the live run: ${status(c)}")
                    trace("note7 final: ${final7.replace("\n", "\\n")}")
                    release("end-live")
                    device("DONE", "live")
                    val liveResult = finishInstrument("live")
                    note("Instrumentation (live): ${liveResult.lines().lastOrNull { it.startsWith("OK") || it.startsWith("FAILURES") || it.contains("Tests run") }}")

                    // f. Force-stop, a Mac change while the app is gone, relaunch without pairing.
                    shell("am force-stop studio.folio.tablet")
                    val pid = shell("pidof studio.folio.tablet")
                    editParagraph(c, n7, "Mac:", " R01")
                    val changed = System.currentTimeMillis()
                    Thread.sleep(500)
                    note("f. App force-stopped (pidof after stop: '${pid}'); Mac added R01 while it was stopped; helper ${status(c)}")
                    startInstrument("restart", "-e", "class", "studio.folio.tablet.LiveDeviceTest#restart", "-e", "liveStep", "restart", "-e", "liveExpect", "R01")
                    val launched = System.currentTimeMillis()
                    val again = device("RESTART_PAIRED"); val caught = device("RESTART_SEEN")
                    val idle = waitMac(c, "the tablet to confirm R01") { it.i("pending") == 0 && it.s("state") == "SYNCED" }
                    note("f. Relaunched ${launched - changed} ms after the change: ${again.detail}; ${caught.detail}; Mac confirmed after ${idle - launched} ms from launch; helper ${status(c)}")

                    // g. Bytes for one small edit each way.
                    Thread.sleep(3000)
                    val i0 = proxy.snapshot(); Thread.sleep(5000); val i1 = proxy.snapshot()
                    note("g. Idle 5 s with the app open: to Mac ${i1.first - i0.first} B, to tablet ${i1.second - i0.second} B, new connections ${i1.third - i0.third}")
                                        var b0 = proxy.snapshot()
                    release("bytes-mac") { b0 = proxy.snapshot() }
                    editParagraph(c, n7, "Mac:", " B1")
                    device("SEEN_B1"); Thread.sleep(3000)
                    val b1 = proxy.snapshot()
                    note("g. One Mac edit (\" B1\", 3 characters) until shown on the tablet + 3 s: to tablet ${b1.second - b0.second} B, to Mac ${b1.first - b0.first} B, new TCP connections ${b1.third - b0.third}")
                                        var b2 = proxy.snapshot()
                    release("bytes-tablet") { b2 = proxy.snapshot() }
                    device("TYPED_B2")
                    waitText(c, n7, "T20B") { it.contains("T20B") }
                    Thread.sleep(3000)
                    val b3 = proxy.snapshot()
                    note("g. One tablet keystroke (\"B\") until readable on the Mac + 3 s: to Mac ${b3.first - b2.first} B, to tablet ${b3.second - b2.second} B, new TCP connections ${b3.third - b2.third}")
                    release("end-restart")
                    device("DONE", "restart")
                    note("Instrumentation (restart): ${finishInstrument("restart").lines().lastOrNull { it.startsWith("OK") || it.startsWith("FAILURES") || it.contains("Tests run") }}")
                    val end = clock.offset()
                    note("Clock offset at end: ${"%.1f".format(end.first)} ms ± ${"%.1f".format(end.second)} ms")
                    note("Proxy totals: to Mac ${proxy.toMac.get()} B, to tablet ${proxy.toTablet.get()} B, ${proxy.connections.get()} TCP connections")
                    note("Helper status at the end: ${status(c)}; Mac edits answered with conflict=true: $editConflicts")
                } finally {
                    instrument?.let { if (it.isAlive) it.destroy() }
                    logcat.destroy()
                    deviceLog.close()
                    runCatching { shell("cmd connectivity airplane-mode disable") }
                }
            }
            // The stroke as stored on the Mac, read directly once the helper has closed the library.
            Store(profile).use { store ->
                val strokeLine = lines.firstOrNull { it.event == "STROKE" }
                val doc = store.list().first { it.title == "Seminar note 7" }
                val s = doc.strokes.firstOrNull { it.id == strokeLine?.field("id") }
                note("c. Stored on the Mac: stroke ${s?.id?.take(8)} samples=${s?.samples?.size} first=${s?.samples?.first()?.let { "${it.x},${it.y}" }} last=${s?.samples?.last()?.let { "${it.x},${it.y}" }} (tablet logged samples=${strokeLine?.field("samples")} first=${strokeLine?.field("first")} last=${strokeLine?.field("last")}); conflicts in the Mac store=${store.conflicts().size}")
            }
        } finally {
            proxyHolder[0]?.close()
            clock.close()
            File(out, "summary.txt").writeText(summary.toString())
            macLog.close()
            root.deleteRecursively()
        }
    }
}
