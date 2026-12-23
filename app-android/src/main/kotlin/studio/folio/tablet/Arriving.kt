package studio.folio.tablet

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle

private const val SHARED = "studio.folio.shared"

/**
 * Takes what another app shares and hands it to the Folio that is already open, or opens it. Android starts a share inside the sending app; a second
 * Folio screen there could not open the library, which only one screen at a time may hold, and the share would be lost.
 */
class ShareActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (state == null) runCatching { startActivity(arriving(this, intent)) }
            // The sender gave no leave to read its file: Folio opens and says that it cannot be read.
            .onFailure { startActivity(arriving(this, intent, grant = false)) }
        finish()
    }
}

/** What opens Folio with [given]: the same as a tap on its icon, so that Android finds the open screen, with the share inside. */
internal fun arriving(context: Context, given: Intent, grant: Boolean = true): Intent = Intent(context, MainActivity::class.java)
    .setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    .putExtra(SHARED, Intent(given.action).setType(given.type).apply {
        given.getCharSequenceExtra(Intent.EXTRA_TEXT)?.let { putExtra(Intent.EXTRA_TEXT, it.toString()) }
        given.getStringExtra(Intent.EXTRA_SUBJECT)?.let { putExtra(Intent.EXTRA_SUBJECT, it) }
        given.stream()?.let { putExtra(Intent.EXTRA_STREAM, it) }
    })
    .apply { if (grant) given.stream()?.let { clipData = ClipData.newRawUri("", it); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) } }

/** The share inside an intent made by [arriving], or the intent itself. */
internal fun Intent.arrived(): Intent = (if (Build.VERSION.SDK_INT >= 33) getParcelableExtra(SHARED, Intent::class.java)
    else @Suppress("DEPRECATION") getParcelableExtra<Intent>(SHARED)) ?: this

internal fun Intent.stream(): Uri? = if (Build.VERSION.SDK_INT >= 33) getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
    else @Suppress("DEPRECATION") getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
