package folio.services

import folio.Doc
import folio.Store
import folio.assistant.*
import java.io.ByteArrayOutputStream
import java.io.File
import folio.transport.*
import java.net.InetAddress
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assume.assumeTrue
import kotlin.test.*

/** Isolated AVD integration. The ephemeral invitation is delivered through stdin, never argv. */
class TabletTest {
    @Test fun twoPlatforms() {
        assumeTrue(System.getenv("FOLIO_TLS_TEST") == "1")
        val serial = System.getenv("ANDROID_SERIAL")
        require(serial.matches(Regex("emulator-[0-9]+")))
        fun adb(vararg args:String, body:String?=null):String {
            val p = ProcessBuilder(listOf("adb","-s",serial)+args).redirectErrorStream(true).start()
            p.outputStream.use { if (body != null) it.write(body.toByteArray()) }
            if (!p.waitFor(80,TimeUnit.SECONDS)) { p.destroyForcibly(); error("Emulator timed out") }
            val output = p.inputStream.bufferedReader().readText()
            assertEquals(0,p.exitValue(),output)
            return output
        }
        val dir = Files.createTempDirectory("folio-peer").toFile()
        try {
            val backup = ByteArrayOutputStream()
            val origin = File(dir,"source")
            val expected = Store(origin).use { mac ->
                mac.sample()
                val draft = assertNotNull(mac.get("sample-draft"))
                val paragraph = "A longer interval halves the rate."
                mac.save(draft.copy(text=draft.text+"\n\n"+paragraph),draft)
                mac.save(Doc(id="mac-only",text="Mac paragraph"))
                val cert = HeldCertificate.Builder().commonName("Folio Test").build()
                val context = HandshakeCertificates.Builder().heldCertificate(cert).build().sslContext()
                val pairing = Pairing({})
                Host(context,InetAddress.getByName("127.0.0.1"),0,pairing,mac) {}.use { host ->
                    val port = adb("reverse","tcp:0","tcp:${host.port}").trim().toInt()
                    try {
                        val invite = Endpoint("127.0.0.1",port,fingerprint(cert.certificate),pairing.invite())
                        adb("shell","-T","run-as","studio.folio.tablet","sh","-c","'cat >files/fixture-invite'",body=invite.encode())
                        val model = System.getenv("FOLIO_TEST_LOCAL_MODEL")
                        val args = if (model == null) emptyArray() else {
                            require(model.matches(Regex("[a-zA-Z0-9_.:-]{1,100}")))
                            host.allowLocalInference = true
                            arrayOf("-e","localModel",model)
                        }
                        val output = adb("shell","am","instrument","-w",*args,"-e","class","studio.folio.tablet.ExchangeTest#pairedSync",
                            "studio.folio.tablet.test/androidx.test.runner.AndroidJUnitRunner")
                        println(output)
                        assertTrue("OK (1 test)" in output)
                        assertTrue(pairing.paired())
                        assertEquals("Offline observation",mac.get("tablet-only")?.text)
                        val paper = assertNotNull(mac.get("sample-paper"))
                        assertTrue(paper.strokes.any { it.page==1 && it.transcript=="A quiet interval changes the denominator" })
                        assertTrue(mac.search("quiet interval").any { it.doc.id == paper.id })
                        val saved = assertNotNull(mac.get(draft.id))
                        assertTrue(saved.text.endsWith(paragraph))
                        assertTrue(mac.conflicts().isEmpty())
                        val excerpt = paper.excerpts.single { it.id == "sample-counter" }
                        val evidence = Request("Quiet interval","Find counterevidence",
                            evidence=mapOf(excerpt.id to excerpt.quote))
                        val response = Assistant.run(evidence) {}
                        assertEquals(listOf(excerpt.id),response.citations)
                        mac.save(response.asNote(paper,evidence))
                        val edit = Assistant.run(Request("In order to test the evidence,   read the full passage.","Tighten prose")) {}
                        assertEquals(saved,mac.get(draft.id)) // rejected proposal
                        val applied = mac.save(saved.copy(text=saved.text.replace(paragraph,edit.text)),saved)
                        assertNotEquals(saved.text,applied.doc.text)
                        mac.save(saved,applied.doc)
                        assertEquals(saved,mac.get(draft.id))
                        mac.exportArchive(backup)
                    } finally {
                        adb("reverse","--remove","tcp:$port")
                        pairing.revoke()
                    }
                }
                mac.list().associateBy { it.id }
            }
            assertTrue(origin.renameTo(File(dir,"detached")))
            Store(File(dir,"restore")).use { restored ->
                restored.importArchive(backup.toByteArray().inputStream())
                assertEquals(expected,restored.list().associateBy { it.id })
                val hash = assertNotNull(expected["sample-paper"]?.pdfHash)
                val bytes = restored.blob(hash).readBytes()
                val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
                assertEquals(hash,digest.joinToString("") { "%02x".format(it) })
            }
        } finally { dir.deleteRecursively() }
    }
}
