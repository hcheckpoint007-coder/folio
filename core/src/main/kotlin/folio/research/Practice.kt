package folio.research

/*
 * Working a step out for oneself. Any history that fits is right, not only the one Folio would show. A sentence in a
 * person's own words is answered with a question about its source and is never graded.
 */

/** What is wrong with an answer, or nothing. [row] is the sum that does not come out, to look at first. */
data class Tried(val fits: Boolean, val says: String, val row: String? = null)

/** Checks four counts a person wrote against two totals, in an order that points at one thing at a time. */
fun Paired.tried(answer: History): Tried {
    val who = people.ifBlank { "people" }
    if (listOf(answer.both, answer.started, answer.stopped, answer.neither).any { it < 0 }) return Tried(false, "A count cannot be below zero.", "below")
    if (answer.total != total) return Tried(false, "Your four rows add up to ${answer.total}. There are $total $who.", "all")
    if (answer.both + answer.stopped != before) return Tried(false, "In your table ${answer.both + answer.stopped} are counted for ${first.ifBlank { "the first time" }}. The record says $before.", "first")
    if (answer.both + answer.started != after) return Tried(false, "In your table ${answer.both + answer.started} are counted for ${second.ifBlank { "the second time" }}. The record says $after.", "second")
    return Tried(true, "This fits. ${answer.started} ${inWords(Quantity.STARTED)} and ${answer.stopped} ${inWords(Quantity.STOPPED)}, and the net change is still $net.")
}

/** Two nudges and then, only when asked for, one way through. The first says what stays the same, the second where to begin. */
fun Paired.hints(answer: History? = null): List<String> = listOf(
    "Everyone is in exactly one row, so the four rows add up to $total.",
    when (answer?.let(::tried)?.row) {
        "first" -> "Look at ${name(Quantity.BOTH).lowercase()} and ${name(Quantity.STOPPED).lowercase()}. Together they are everyone counted for ${first.ifBlank { "the first time" }}."
        "second" -> "Look at ${name(Quantity.BOTH).lowercase()} and ${name(Quantity.STARTED).lowercase()}. Together they are everyone counted for ${second.ifBlank { "the second time" }}."
        else -> "Choose how many are in “${name(Quantity.BOTH)}” first. The other three then follow from the totals."
    })

/** One worked answer, not the only one. It is in the middle, so it is not mistaken for a limit. */
fun Fit.Open.worked(): History = paired.history(low + (high - low) / 2)

/** A new task of the same shape with other numbers, so that what is practised is the step and not this answer. The same seed gives the same task. */
fun fresh(seed: Long): Paired {
    val r = kotlin.random.Random(seed); val total = 10L * r.nextLong(4, 13)
    while (true) {
        val a = r.nextLong(total / 5, total * 4 / 5); val b = r.nextLong(total / 5, total * 4 / 5)
        // Worth doing only if something changed and more than a few answers are possible.
        if (a != b && minOf(a, b) - maxOf(0, a + b - total) >= 5) return Paired("people", total, "passed", false, "first test", a, "second test", b, Condition.entries.toSet())
    }
}
