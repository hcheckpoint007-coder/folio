package studio.folio.tablet

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal enum class AiProvider(val label: String, val company: String) {
    /** One account for models of many makers. Signed in to in the browser, for example with Google; no key is ever typed. */
    ROUTER("OpenRouter", "OpenRouter and the model’s maker"),
    CHATGPT("ChatGPT", "OpenAI"), GEMINI("Gemini", "Google"), CLAUDE("Claude", "Anthropic")
}

internal class AiAccount(val status: String, val authorized: Boolean = false,
                         val connected: Boolean = false, val hint: String? = null,
                         val personalKey: Boolean = false)

// No generated toString, equals or copy on sensitive data.
internal class AiAccess(val token: String, val project: String? = null, val personalKey: Boolean = false)

// Catch accidental cross-provider pastes and privileged/session credentials before any network use.
// Only authenticated discovery can establish whether a developer key actually works.
internal fun looksLikeClaudeKey(value: String): Boolean =
    value.length in 16..512 && value.startsWith("sk-ant-") &&
        listOf("admin", "oat", "sid").none { value.startsWith(it, 7, ignoreCase = true) } &&
        value.all { it.code in 33..126 }

// Google publishes no key format. Refuse values that are clearly another credential.
internal fun looksLikeGeminiKey(value: String): Boolean =
    value.length in 20..512 && listOf("sk-", "ya29.", "GOCSPX-", "1//", "eyJ").none(value::startsWith) &&
        !value.endsWith(".apps.googleusercontent.com") && value.all { it.code in 33..126 }

/** A distinct non-exportable key per slot. Missing or invalidated keys fail closed. */
internal class AiVault(private val context: Context) {
    private companion object { val lock = Any() }

    private fun slot(name: String): String {
        require(name.matches(Regex("[a-zA-Z0-9_.-]{1,80}")))
        return "folio-ai-v1-" + name.toByteArray().joinToString("") { "%02x".format(it) }
    }

    private fun target(alias: String) = AtomicFile(File(context.noBackupFilesDir, alias))
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun read(name: String): String? = synchronized(lock) {
        val alias = slot(name)
        val bytes = try { target(alias).readFully() } catch (_: FileNotFoundException) { return null }
        require(bytes.size >= 28)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val key = checkNotNull(store().getKey(alias, null) as? SecretKey)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(alias.toByteArray())
        val plain = cipher.doFinal(bytes, 12, bytes.size - 12)
        try { plain.decodeToString(throwOnInvalidSequence = true) } finally { plain.fill(0) }
    }

    fun write(name: String, value: String) = synchronized(lock) {
        val alias = slot(name)
        val key = store().getKey(alias, null) as? SecretKey ?:
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
                generateKey()
            }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(alias.toByteArray())
        check(cipher.iv.size == 12)
        val plain = value.toByteArray()
        val encrypted = try { cipher.iv + cipher.doFinal(plain) } finally { plain.fill(0) }
        val file = target(alias)
        val stream = file.startWrite()
        try {
            stream.write(encrypted)
            file.finishWrite(stream)
        } catch (failure: Throwable) {
            file.failWrite(stream)
            throw failure
        }
        check(file.readFully().contentEquals(encrypted))
    }

    fun remove(name: String) = synchronized(lock) {
        val alias = slot(name)
        val file = target(alias)
        try { store().deleteEntry(alias) } finally {
            file.delete()
            check(!file.baseFile.exists())
        }
    }
}
