package folio.capture

import folio.Doc
import folio.Kind
import folio.Source
import java.net.URI
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Something another app handed to Folio on the person's request: shared text, a selected passage, a link,
 * an image or a PDF. Only what the sender actually supplied is kept. Nothing here downloads a page, runs
 * HTML, follows a link or calls a model, and nothing about the sending app or its files is recorded.
 */
object Capture {
    const val INBOX = "Inbox"
    const val MAX_TEXT = 100_000
    const val MAX_TITLE = 240
    const val MAX_URL = 2_048
    /** A single shared image: its file, and the pixels it may decode to. */
    const val MAX_IMAGE_BYTES = 25L * 1024 * 1024
    const val MAX_IMAGE_PIXELS = 50_000_000L
    /** The longest side an image is kept at, which also bounds memory while it is placed on a page. */
    const val IMAGE_SIDE = 4096

    /** What was shared. `text` is the shared text or passage, `subject` the sender's title for it, if any. */
    data class Incoming(val text: String? = null, val subject: String? = null)

    /** The parts of a text share, before the person adds their own words. */
    data class Parts(val title: String, val quote: String, val url: String?) {
        val isLinkOnly get() = quote.isEmpty() && url != null
    }

    class Refused(message: String) : IllegalArgumentException(message)

    /**
     * An http or https address with a host, as typed, or null. No other scheme (javascript, file, content,
     * intent, data…) is ever stored as a source, and nothing is fetched to check it.
     */
    fun safeLink(raw: String?): String? {
        val s = raw?.trim() ?: return null
        if (s.isEmpty() || s.length > MAX_URL || s.any { it.isWhitespace() || it.isISOControl() }) return null
        val uri = runCatching { URI(s) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (uri.host.isNullOrBlank() || uri.rawUserInfo != null) return null
        return s
    }

    /**
     * Splits a shared text into a title, the quoted passage and a source link. A link counts as the source
     * only when the whole share is that link, or it stands alone on the last line (how browsers share a
     * selection with its page). A link inside the passage stays part of the passage.
     */
    fun parts(incoming: Incoming): Parts {
        val text = clean(incoming.text.orEmpty())
        if (text.length > MAX_TEXT) throw Refused("The shared text is longer than ${MAX_TEXT / 1000}k characters.")
        val lines = text.lines()
        val last = lines.lastOrNull { it.isNotBlank() }?.trim()
        val url = if (lines.count { it.isNotBlank() } >= 1) safeLink(last) else null
        val quote = (if (url != null) lines.dropLastWhile { it.isBlank() }.dropLast(1) else lines)
            .joinToString("\n").trim('\n', ' ')
        if (quote.isEmpty() && url == null) throw Refused("Nothing was shared.")
        val subject = clean(incoming.subject.orEmpty()).lines().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        val title = (subject.ifEmpty { quote.lines().firstOrNull { it.isNotBlank() }?.trim().orEmpty() }
            .ifEmpty { url?.let(::hostOf).orEmpty() }.ifEmpty { "Captured text" }).let(::shorten)
        return Parts(title, quote, url)
    }

    /**
     * The note a text share becomes: the capture time, the source link if one was supplied, the passage as a
     * quotation, then the person's own observation, so quoted words and theirs never run together.
     */
    fun note(parts: Parts, observation: String = "", project: String = INBOX, local: Boolean = false,
             now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault(), title: String = parts.title): Doc {
        val own = clean(observation).trim()
        val body = buildString {
            append("Captured ").append(stamp(now, zone))
            if (parts.url != null) append("\nSource: ").append(parts.url)
            if (parts.quote.isNotEmpty()) append("\n\n").append(parts.quote.lines().joinToString("\n") { if (it.isBlank()) ">" else "> $it" })
            if (own.isNotEmpty()) append("\n\n").append(own)
            append('\n')
        }
        return Doc(title = shorten(title.ifBlank { parts.title }), kind = Kind.NOTE, text = body, project = project.ifBlank { INBOX },
            localOnly = local, source = Source(url = parts.url.orEmpty()))
    }

    /** A shared file's title: its own name without the extension, or a plain description. Never a path. */
    fun fileTitle(displayName: String?, fallback: String): String =
        shorten(displayName?.substringAfterLast('/')?.substringAfterLast('\\')?.substringBeforeLast('.')?.let(::clean)?.trim()
            ?.takeIf { it.isNotBlank() } ?: fallback)

    /** Checks a shared image's declared size and decoded dimensions before any pixels are read. */
    fun checkImage(bytes: Long?, width: Int, height: Int) {
        if (bytes != null && bytes > MAX_IMAGE_BYTES) throw Refused("The image is larger than ${MAX_IMAGE_BYTES / (1024 * 1024)} MB.")
        if (width <= 0 || height <= 0) throw Refused("This file is not an image Folio can read.")
        if (width.toLong() * height > MAX_IMAGE_PIXELS) throw Refused("The image has more than ${MAX_IMAGE_PIXELS / 1_000_000} million pixels.")
    }

    /** The power-of-two step that brings the longer side to at most [IMAGE_SIDE] while decoding. */
    fun sampleSize(width: Int, height: Int): Int {
        var n = 1
        while (maxOf(width, height) / n > IMAGE_SIDE) n *= 2
        return n
    }

    /**
     * Inbox items grouped by the day they arrived, newest first: "Today", "Yesterday", then the date, with
     * the year only when it is not this year. `added` maps an item to when it was first saved.
     */
    fun byDay(added: Map<String, Long>, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): List<Pair<String, List<String>>> {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return added.entries.sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
            .groupBy { Instant.ofEpochMilli(it.value).atZone(zone).toLocalDate() }
            .map { (day, items) ->
                val label = when (day) {
                    today -> "Today"
                    today.minusDays(1) -> "Yesterday"
                    else -> DateTimeFormatter.ofPattern(if (day.year == today.year) "EEEE d MMMM" else "d MMMM yyyy", Locale.ENGLISH).format(day)
                }
                label to items.map { it.key }
            }
    }

    private fun hostOf(url: String) = runCatching { URI(url).host.removePrefix("www.") }.getOrNull().orEmpty()
    private fun shorten(s: String) = if (s.length <= MAX_TITLE) s else s.take(MAX_TITLE - 1).trimEnd() + "…"
    /** Line breaks made uniform; control characters other than tab and newline removed. */
    private fun clean(s: String) = s.replace("\r\n", "\n").replace('\r', '\n').filter { it == '\n' || it == '\t' || !it.isISOControl() }
    private fun stamp(now: Long, zone: ZoneId) =
        DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.ENGLISH).format(Instant.ofEpochMilli(now).atZone(zone))
}
