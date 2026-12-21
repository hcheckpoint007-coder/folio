package folio.policy

import java.util.concurrent.atomic.AtomicLong

/**
 * Counters that move whenever permission or privacy changes: an operation remembers the numbers it was made under, and the gate refuses it if either
 * has moved since. Turning AI off, changing Never spend additional money, signing in or out, or making a note private all move a counter.
 */
object Generations {
    private val authorizationCounter = AtomicLong(1)
    private val privacyCounter = AtomicLong(1)
    val authorization get() = authorizationCounter.get()
    val privacy get() = privacyCounter.get()
    /** Permission was given, withdrawn or changed. */
    fun authorizationChanged(): Long = authorizationCounter.incrementAndGet()
    /** A note became private or stopped being private. */
    fun privacyChanged(): Long = privacyCounter.incrementAndGet()
}
