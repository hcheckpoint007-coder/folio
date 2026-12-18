package studio.folio.tablet

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class AiVaultTest {
    @Test fun noBackupSlotsFailClosedAfterTamperingAndCanBeRemoved() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "test-" + UUID.randomUUID()
        val other = "$name-other"
        val vault = AiVault(context)
        val synthetic = "fixture-" + UUID.randomUUID()
        fun slot(id: String) = File(context.noBackupFilesDir,
            "folio-ai-v1-" + id.toByteArray().joinToString("") { "%02x".format(it) })
        try {
            assertNull(vault.read(name))
            vault.write(name, synthetic)
            val file = slot(name)
            assertTrue(file.isFile)
            val bytes = file.readBytes()
            assertFalse(bytes.decodeToString().contains(synthetic))
            assertEquals(synthetic, AiVault(context).read(name))
            vault.write(other, "isolated")
            slot(other).writeBytes(bytes)
            assertTrue(runCatching { vault.read(other) }.isFailure)
            bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
            file.writeBytes(bytes)
            assertTrue(runCatching { vault.read(name) }.isFailure)
            vault.write(name, "replacement")
            assertEquals("replacement", vault.read(name))
        } finally {
            vault.remove(name)
            vault.remove(other)
        }
        assertNull(vault.read(name))
        assertFalse(slot(name).exists())
    }
}
