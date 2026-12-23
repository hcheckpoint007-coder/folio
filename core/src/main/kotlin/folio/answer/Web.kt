package folio.answer

import java.net.URI

/**
 * Pages a search service found, as the service itself listed them. A model's own links are never trusted: a link in its text
 * becomes a source mark only when it leads to one of these pages, and plain words otherwise. Nothing is opened by Folio.
 */
data class Page(val url: String, val title: String, /** The part of the page the service handed over. */ val text: String = "", val date: String = "")

object Web {
    private val link = Regex("""\[([^\]\n]{0,300})]\(\s*<?(https?://(?:[^()\s>]|\([^()\s>]*\)){1,600})>?(?:\s+"[^"\n]*")?\s*\)"""); private val bare = Regex("""(?<![\w(/])https?://(?:\([^\s()\]>"”]*\)|[^\s)\]>"”]){4,600}""")
    /** The same page whatever its scheme, "www.", closing slash, anchor or tracking words. */
    fun same(url: String): String = runCatching { val u = URI(plain(url.trim())); val q = u.rawQuery.orEmpty().split('&').filter { it.isNotEmpty() && !it.startsWith("utm_") && !it.startsWith("ref=") }.sorted().joinToString("&")
        (u.host ?: return url.lowercase()).lowercase().removePrefix("www.") + u.rawPath.orEmpty().trimEnd('/') + if (q.isEmpty()) "" else "?$q" }.getOrDefault(url.lowercase())
    /** Brackets written the way that cannot end a link in a note early. The page is the same. */
    private fun plain(url: String) = url.replace("(", "%28").replace(")", "%29").replace("[", "%5B").replace("]", "%5D").replace("%5b", "%5B").replace("%5d", "%5D")
    fun host(url: String): String = runCatching { URI(url).host.orEmpty().removePrefix("www.") }.getOrDefault("")
    /** Only an ordinary https address without a name or password in it may be kept in a note. */
    fun safe(url: String): String? = runCatching { val said = plain(url.trim()); val u = URI(said); if (u.scheme.equals("https", true) && u.userInfo == null && !u.host.isNullOrBlank() && said.length <= 600 && said.none { it in " <>\"()[]\n" }) said else null }.getOrNull()

    /** Duplicates go, the first stays. [from] is the number of the first alias. */
    fun sources(pages: List<Page>, from: Int, at: String): List<Source> = pages.mapNotNull { p -> safe(p.url)?.let { p.copy(url = it) } }.distinctBy { same(it.url) }.take(10).mapIndexed { i, p ->
        Source("E${from + i}", p.text.take(4000), (p.title.trim().replace(Regex("\\s+"), " ").take(140).ifBlank { host(p.url) }) + " · " + host(p.url) + (if (p.date.isBlank()) "" else " · ${p.date}"), "", url = p.url, found = at) }
    /** Puts source marks where the model linked one of the pages. Any other address loses its link and says so once. */
    fun cite(text: String, sources: List<Source>): String { val by = sources.filter { it.url.isNotEmpty() }.associate { same(it.url) to it.alias }
        fun mark(words: String, url: String): String { val a = by[same(url)]; val w = words.trim(); val own = w.isEmpty() || w.startsWith("http") || w.equals(host(url), true) || w.equals("www." + host(url), true) || w.all { it.isDigit() }
            return if (a == null) (if (own) host(url) else w) + " (not among the pages found)" else if (own) "[$a]" else "$w [$a]" }
        return bare.replace(link.replace(text) { mark(it.groupValues[1], it.groupValues[2]) }) { mark("", it.value.trimEnd('.', ',', ';')) + it.value.takeLastWhile { c -> c in ".,;" } } }
}
