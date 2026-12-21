package studio.folio.tablet

import folio.transport.SyncStatus
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress

// Pure helpers for automatic sync. Nothing here touches Android, the network or the database.

/** The most addresses offered to the sync coordinator after a failed attempt at the saved one. */
internal const val NEARBY_LIMIT = 8

/**
 * Addresses a discovered service may be tried at. Only private IPv4 addresses on the local network are
 * kept. A service's name or address proves nothing: the coordinator checks the pinned certificate and
 * the saved credential before it sends or accepts anything.
 */
internal fun nearbyAddresses(hosts: List<InetAddress?>, port: Int): List<InetSocketAddress> =
    if (port !in 1..65535) emptyList()
    else hosts.asSequence().filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }.distinct()
        .map { InetSocketAddress(it, port) }.take(NEARBY_LIMIT).toList()

/** All addresses of all services found, without repeats and within [NEARBY_LIMIT]. */
internal fun mergeNearby(found: Collection<List<InetSocketAddress>>): List<InetSocketAddress> =
    found.asSequence().flatten().distinct().take(NEARBY_LIMIT).toList()

/**
 * Where the caret belongs after the text under it was replaced by a copy changed on another device. If
 * the text before the caret is unchanged it stays put; if only text before it changed, it keeps its
 * distance from the end; otherwise it stays at the same offset, within the new text.
 */
internal fun keepCaret(before: String, after: String, caret: Int): Int {
    val at = caret.coerceIn(0, before.length)
    val place = when {
        after.length >= at && after.regionMatches(0, before, 0, at) -> at
        (before.length - at).let { tail -> after.length >= tail && after.regionMatches(after.length - tail, before, at, tail) } -> after.length - (before.length - at)
        else -> at.coerceAtMost(after.length)
    }
    return wholeLetter(after, place)
}

/** `i`, or the end of the letter it falls inside, so a caret never splits a Telugu syllable or an emoji. */
internal fun wholeLetter(text: String, i: Int): Int {
    if (i <= 0 || i >= text.length) return i.coerceIn(0, text.length)
    val letters = java.text.BreakIterator.getCharacterInstance().apply { setText(text) }
    return if (letters.isBoundary(i)) i else letters.following(i)
}

/** True when a remote change may replace the open document now. */
internal fun mayRefresh(stroke: Boolean, composing: Boolean) = !stroke && !composing

/** "Never" for 0, otherwise the time as `clock` writes it. */
internal fun whenText(time: Long, clock: (Long) -> String) = if (time <= 0L) "Never" else clock(time)

/** The rows of the Local sync dialog, as label and value. Counts, times and plain-language states only. */
internal fun syncDetails(status: SyncStatus, deferred: Int, backup: Long, clock: (Long) -> String): List<Pair<String, String>> {
    val rows = mutableListOf(
        "Last confirmed by Mac" to whenText(status.confirmed, clock),
        "Changes waiting" to status.pending.toString(),
        "Last change received" to whenText(status.received, clock),
        "Conflicts" to status.conflicts.toString(),
        "Live updates from Mac" to if (status.listening) "Connected" else "Not connected"
    )
    if (status.attempts > 0) rows += "Retry attempts" to status.attempts.toString()
    if (status.problem.isNotBlank()) rows += "Problem" to status.problem
    if (status.older) rows += "Mac version" to "The Mac runs an older Folio"
    if (deferred > 0) rows += "Held on Mac" to "$deferred because of private history"
    rows += "Last backup" to whenText(backup, clock)
    return rows
}

/**
 * The text shared by Export diagnostics. It holds counts, times, versions and states only: never a note
 * title or content, a credential, a certificate pin, an address or a device name.
 */
internal fun diagnosticsText(
    status: SyncStatus, paired: Boolean, paused: Boolean, deferred: Int, nearby: Int, backup: Long,
    backups: Int, app: String, android: String, now: Long, clock: (Long) -> String
): String = buildString {
    appendLine("Folio tablet sync diagnostics")
    appendLine("Created: ${clock(now)}")
    appendLine("App version: $app")
    appendLine("Android: $android")
    appendLine("Paired with a Mac: ${if (paired) "yes" else "no"}")
    appendLine("Sync paused: ${if (paused) "yes" else "no"}")
    appendLine("State: ${status.link.name.lowercase()}")
    appendLine("Status: ${status.label("Mac", clock)}")
    for ((name, value) in syncDetails(status, deferred, backup, clock)) appendLine("$name: $value")
    appendLine("Nearby Macs found: $nearby")
    append("Backups kept: $backups")
}

/** What turning on copies into a chosen folder means, in plain words. `size` writes a byte count. */
internal fun folderPreview(documents: Int, private: Int, plan: folio.MirrorPlan, size: (Long) -> String): String {
    fun n(count: Int, one: String, many: String = one + "s") = "$count ${if (count == 1) one else many}"
    return buildString {
        append("The whole library with its history: ${n(documents, "document")}, ${size(plan.bytes)} to copy now. After that, each daily backup is copied too, and the newest ${plan.keeps} are kept.")
        if (private > 0) append(" This includes ${n(private, "private document")}.")
        append(" The files are not encrypted: anyone who can open that folder can read them.")
        if (plan.removes.isNotEmpty()) append(" ${n(plan.removes.size, "older copy", "older copies")} Folio made there would be removed.")
    }
}
