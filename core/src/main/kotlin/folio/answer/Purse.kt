package folio.answer

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.time.Instant
import java.time.ZoneId

/** How far Folio may go for an answer. Nothing moves from one to the next by itself. */
@Serializable enum class Reach(val title: String, val says: String) {
    LOCAL("On this device", "Uses only what is on this device. Nothing is sent and nothing is downloaded."),
    BALANCED("Balanced", "Looks here first, then sends one short request when you press Send."),
    DEEP("Deep", "Looks here first, then sends up to two requests: the answer, and once more for what speaks against it. It stops at your limit."),
}

/** Money in billionths of a dollar, so that a price for one token is a whole number and sums are exact. */
typealias Nano = Long

/** Prices as the service states them, in dollars for one token, one picture, one request and one web search. Null means not known. */
@Serializable data class Price(val input: String, val output: String, val picture: String = "0", val request: String = "0", val search: String = "0", /** Where the price is from. */ val from: String = "") {
    val free get() = listOf(input, output, picture, request).all { (it.toBigDecimalOrNull() ?: return false).signum() == 0 }
    /** The most a request can cost: every byte of text taken for a token, and the longest reply. Null when any price is missing. */
    fun most(bytes: Int, reply: Int, pictures: Int = 0, searches: Int = 0): Nano? {
        fun d(t: String) = t.toBigDecimalOrNull()?.takeIf { it.signum() >= 0 }
        val i = d(input) ?: return null; val o = d(output) ?: return null; val p = d(picture) ?: return null; val r = d(request) ?: return null; val s = d(search) ?: return null
        // A picture is counted as words too: services differ, and 6,000 tokens is more than any of them takes for one this size.
        val sum = i * BigDecimal(bytes + 6_000 * pictures) + o * BigDecimal(reply) + p * BigDecimal(pictures) + r + s * BigDecimal(searches)
        return sum.movePointRight(9).setScale(0, RoundingMode.CEILING).toBigInteger().let { if (it.bitLength() > 62) null else it.toLong() }
    }
}

/**
 * One line in the record of requests. It holds no words from any note. A request whose outcome is not known keeps its
 * reservation, because it may have been charged.
 */
@Serializable data class Spent(val id: String, val at: Long, val route: String, val model: String, /** Reserved before it was sent. */ val reserved: Nano, val actual: Nano? = null, val input: Int? = null, val output: Int? = null,
                               val ms: Long? = null, val state: State = State.RESERVED, /** Answered from this device without a request. */ val again: Boolean = false, /** Paid by a plan the person already has. */ val plan: Boolean = false,
                               /** Sent without a known price, as the person allowed. */ val unpriced: Boolean = false) {
    @Serializable enum class State { RESERVED, DONE, FAILED, UNKNOWN, FREED }
    /** What counts towards the limit. */
    val counts: Nano get() = when (state) { State.FREED -> 0; State.DONE, State.FAILED -> actual ?: reserved; else -> reserved }
    /** What it cost, for the record. A request nobody knew the price of is never called free, in older records too: there it can only be told by who was asked. */
    val cost: String get() { val open = actual == null && !plan && (unpriced || reserved == 0L && route in ASKED_WITHOUT_PRICES); return when {
        again -> "Opened again, nothing sent"; plan -> "Your plan"; state == State.FREED -> "Not sent"; state == State.FAILED -> "Refused, nothing charged"
        open -> if (state == State.RESERVED) "On its way, cost not known" else "Cost not known. Your account shows it"
        state == State.UNKNOWN -> "Not known, up to ${Purse.dollars(reserved)}"; state == State.RESERVED -> "On its way, up to ${Purse.dollars(reserved)}"
        actual != null -> Purse.dollars(actual); reserved == 0L -> "Free"; else -> "Up to ${Purse.dollars(reserved)}" } }
}

/** Services that state neither a price beforehand nor a cost afterwards. */
private val ASKED_WITHOUT_PRICES = setOf("Claude", "OpenAI", "Gemini")

class OverLimit(message: String) : Exception(message)

/**
 * The limits a person set, and what was spent under them. A request takes its most possible cost out before it is sent, in
 * one step, so two at once cannot both use the last of the allowance. If the cost cannot be known beforehand, it is not sent
 * unless the person has allowed that for this route.
 */
class Purse(private val file: File, private val now: () -> Long = System::currentTimeMillis, private val zone: ZoneId = ZoneId.systemDefault()) {
    @Serializable data class Book(val one: Nano = 250_000_000, val month: Nano = 5_000_000_000, val unpriced: Set<String> = emptySet(), val entries: List<Spent> = emptyList())
    private val json = Json { ignoreUnknownKeys = true }
    private var book: Book? = null
    private fun load(): Book = book ?: (if (!file.exists()) Book() else try { json.decodeFromString(Book.serializer(), file.readText()) } catch (e: Exception) { throw OverLimit("The record of requests cannot be read, so nothing that costs money is sent. Clear it in AI connections to begin again.") }).also { book = it }
    private fun write(b: Book) = try { put(b) } catch (e: java.io.IOException) { throw OverLimit("The record of requests cannot be written, so nothing that costs money is sent. Free some space and try again.") }
    private fun put(b: Book) { file.parentFile?.mkdirs(); val half = File(file.path + ".part"); half.writeText(json.encodeToString(Book.serializer(), b)); Files.move(half.toPath(), file.toPath(), REPLACE_EXISTING); book = b }
    private fun month(at: Long) = Instant.ofEpochMilli(at).atZone(zone).let { it.year * 12 + it.monthValue }

    /** The newest [MOST], and before them everything that still counts against this month: a limit that forgets is no limit. */
    private fun trimmed(all: List<Spent>): List<Spent> { val m = month(now()); return if (all.size <= MOST) all else all.dropLast(MOST).filter { it.counts > 0 && month(it.at) == m } + all.takeLast(MOST) }

    @Synchronized fun limits() = load().let { it.one to it.month }
    @Synchronized fun setLimits(one: Nano, month: Nano) { require(one >= 0 && month >= 0); write(load().copy(one = one, month = month)) }
    /** False also when the record cannot be read: then nothing may be spent at all. */
    @Synchronized fun allows(route: String) = runCatching { route in load().unpriced }.getOrDefault(false)
    /** The person accepts that Folio cannot say what this route costs. */
    @Synchronized fun allow(route: String, yes: Boolean) = write(load().let { it.copy(unpriced = if (yes) it.unpriced + route else it.unpriced - route) })
    @Synchronized fun entries() = load().entries
    @Synchronized fun spent(): Nano = load().entries.filter { month(it.at) == month(now()) }.sumOf { it.counts }
    /** The record goes; the limits stay. What this month has cost already is kept as one line, or clearing would be a way past the limit. */
    @Synchronized fun clear() { val b = runCatching { load() }.getOrDefault(Book()); val sum = b.entries.filter { month(it.at) == month(now()) }.sumOf { it.counts }
        write(b.copy(entries = if (sum > 0) listOf(Spent("cleared-" + now(), now(), "Earlier this month", "", sum, sum, state = Spent.State.DONE)) else emptyList())) }

    /** Takes [most] out before the request goes. Null [most] means the cost is not known. Throws in words a person can act on. */
    @Synchronized fun reserve(id: String, route: String, model: String, most: Nano?, plan: Boolean = false): Spent {
        val b = load(); b.entries.firstOrNull { it.id == id }?.let { throw OverLimit("This request was already sent.") }
        if (!plan) {
            val gone = b.entries.filter { month(it.at) == month(now()) }.sumOf { it.counts }
            // Allowed or not, a cost nobody can name is not added to a month that is used up.
            if (most == null) { if (route in b.unpriced && gone >= b.month) throw OverLimit("Your ${dollars(b.month)} for this month is used up."); if (route !in b.unpriced) throw OverLimit("Folio cannot say beforehand what this costs, so it is not sent. You can allow it for $route in AI connections.") }
            else if (most > 0) {
                if (most > b.one) throw OverLimit("This could cost up to ${dollars(most)}. Your limit for one request is ${dollars(b.one)}.")
                val left = b.month - gone
                if (most > left) throw OverLimit("This could cost up to ${dollars(most)}, and ${dollars(maxOf(0, left))} of your ${dollars(b.month)} for this month is left.")
            }
        }
        val e = Spent(id, now(), route, model, if (plan) 0 else most ?: 0, plan = plan, unpriced = most == null && !plan); write(b.copy(entries = trimmed(b.entries + e))); return e
    }
    private fun change(id: String, f: (Spent) -> Spent) { val b = load(); write(b.copy(entries = b.entries.map { if (it.id == id) f(it) else it })) }
    /** It was never sent, so nothing is owed. */
    @Synchronized fun free(id: String) = change(id) { it.copy(state = Spent.State.FREED) }
    @Synchronized fun done(id: String, actual: Nano?, input: Int?, output: Int?, ms: Long) = change(id) { it.copy(state = Spent.State.DONE, actual = actual ?: it.actual, input = input, output = output, ms = ms) }
    /** It went out and did not come back whole. It may have been charged: the reservation stays until a figure is known. */
    @Synchronized fun unknown(id: String, ms: Long) = change(id) { it.copy(state = Spent.State.UNKNOWN, ms = ms) }
    /** Refused before any work was done. */
    @Synchronized fun refused(id: String, ms: Long) = change(id) { it.copy(state = Spent.State.FAILED, actual = 0, ms = ms) }
    /** Opened again from this device. It is written down because not paying twice is the point. */
    @Synchronized fun again(route: String, model: String) { val b = load(); write(b.copy(entries = trimmed(b.entries + Spent("again-" + java.util.UUID.randomUUID(), now(), route, model, 0, 0, state = Spent.State.DONE, again = true)))) }

    companion object {
        private const val MOST = 2000
        fun nano(dollars: Double): Nano = BigDecimal(dollars).movePointRight(9).setScale(0, RoundingMode.HALF_UP).toLong()
        fun dollars(n: Nano): String { val d = BigDecimal(n).movePointLeft(9); return "$" + if (d.signum() == 0) "0" else if (d < BigDecimal("0.01")) "0.01".let { if (d < BigDecimal("0.001")) "0.001" else d.setScale(3, RoundingMode.CEILING).toPlainString() } else d.setScale(2, RoundingMode.CEILING).toPlainString() }
    }
}
