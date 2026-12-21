package studio.folio.desktop

import folio.*
import kotlinx.serialization.json.*
import java.io.*
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.*
import org.junit.Assume.assumeTrue

/**
 * Two Macs for the tablet half (app-android SecondMacTest). Two separate library processes' worth of helper run here,
 * each with its own identity kept in memory, never in the Keychain. It runs only when FOLIO_SECOND_MAC names an
 * emulator whose APKs are installed; the emulator reaches this Mac's loopback at 10.0.2.2.
 */
class SecondMacDeviceTest {
    private class Memory : Secrets { @Volatile var value: String? = null
        override fun read(delete: Boolean) = value.also { if (delete) value = null }
        override fun add(value: String) { this.value = value } }
    private class Mac(profile: File) : Closeable {
        private val toHelper = PipedOutputStream(); private val fromHelper = PipedInputStream(1 shl 20)
        private val out = DataOutputStream(toHelper); private val input = DataInputStream(fromHelper)
        private val helper = Helper(profile, Wire(DataInputStream(PipedInputStream(toHelper, 1 shl 20)), DataOutputStream(PipedOutputStream(fromHelper))), 0, Memory(), 600_000L)
        private val worker = thread { helper.serve() }
        private var last = 0L
        @Synchronized fun call(op: String, build: JsonObjectBuilder.() -> Unit = {}): JsonObject {
            val id = ++last; val b = buildJsonObject { put("v", 1); put("id", id); put("op", op); put("p", buildJsonObject(build)) }.toString().encodeToByteArray()
            out.writeInt(b.size); out.write(b); out.flush()
            while (true) { val r = ByteArray(input.readInt()).also(input::readFully); val m = Json.parseToJsonElement(r.decodeToString()).jsonObject
                if (m["id"]?.jsonPrimitive?.long == id && "ok" in m) { assertTrue(m["ok"]!!.jsonPrimitive.boolean, "$op: $m"); return m["r"]!!.jsonObject } }
        }
        fun titles() = call("library")["items"]!!.jsonArray.map { it.jsonObject["title"]!!.jsonPrimitive.content }.toSet()
        override fun close() { out.close(); worker.join(20_000); helper.close() }
    }

    @Test fun oneTabletKeepsTwoMacsLevelAndForgettingOneKeepsTheOther() {
        val serial = System.getenv("FOLIO_SECOND_MAC"); assumeTrue("Needs FOLIO_SECOND_MAC", serial != null && serial.startsWith("emulator-"))
        val adb = File(requireNotNull(System.getenv("ANDROID_HOME")), "platform-tools/adb").path
        fun shell(vararg words: String) = ProcessBuilder(adb, "-s", serial, "shell", *words).redirectErrorStream(true).start().run { inputStream.bufferedReader().readText().trim().also { waitFor(1, TimeUnit.MINUTES) } }
        // An unpaired app, as on a new tablet. Only ever on an emulator: the property is asked of the device itself.
        check(shell("getprop", "ro.kernel.qemu") == "1") { "$serial is not an emulator" }
        assertEquals("Success", shell("pm", "clear", "studio.folio.tablet"))
        val home = java.nio.file.Files.createTempDirectory("folio-second-mac").toFile()
        try {
            for (n in 1..2) Store(File(home, "mac$n").apply { mkdirs() }).use { it.save(Doc(id = "from-mac-$n", title = "From Mac $n", text = "written on Mac $n")) }
            Mac(File(home, "mac1")).use { one -> Mac(File(home, "mac2")).use { two ->
                fun invite(m: Mac) = Base64.getUrlEncoder().withoutPadding().encodeToString(m.call("invite") { put("address", "10.0.2.2") }["invitation"]!!.jsonPrimitive.content.toByteArray())
                val log = File(home, "instrument.txt")
                val run = ProcessBuilder(adb, "-s", serial, "shell", "am", "instrument", "-w", "-e", "class", "studio.folio.tablet.SecondMacTest",
                    "-e", "mac1", invite(one), "-e", "mac2", invite(two), "studio.folio.tablet.test/androidx.test.runner.AndroidJUnitRunner").redirectErrorStream(true).redirectOutput(log).start()
                try { assertTrue(run.waitFor(5, TimeUnit.MINUTES), log.readText().takeLast(1500)) } finally { if (run.isAlive) run.destroyForcibly() }
                assertTrue("OK (1 test)" in log.readText(), log.readText().takeLast(3000))
                val all = setOf("From Mac 1", "From Mac 2", "From the tablet")
                assertTrue(one.titles().containsAll(all + "After forgetting"), "the first Mac has everything, the second Mac's note too: ${one.titles()}")
                assertTrue(two.titles().containsAll(all), "${two.titles()}")
                assertFalse("After forgetting" in two.titles(), "a Mac the tablet forgot gets nothing more")
            } }
        } finally { home.deleteRecursively() }
    }
}
