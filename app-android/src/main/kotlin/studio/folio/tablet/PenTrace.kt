package studio.folio.tablet

import android.os.SystemClock
import android.view.MotionEvent

/**
 * A short record of what happened to pen contacts, for finding where one was lost. Debug and
 * Trial builds only, never the release that holds real notebooks, and only while switched on. It holds counts and transitions: never a coordinate, a
 * pressure, note text, a title or an identifier of a note.
 */
internal object PenTrace {
    /** Where a contact can stop. A healthy stroke passes every stage once. */
    enum class Stage { WINDOW, CANVAS, ACCEPTED, WET, COMMITTED, DRY }

    /** False in the release build: there the record cannot be started at all. */
    val available = BuildConfig.DEBUG || BuildConfig.TRIAL
    @Volatile var on = false
        private set
    /** Transitions with relative times are kept only in debug builds. The pen check counts only. */
    @Volatile private var detailed = false
    private const val SIZE = 256
    private val ring = arrayOfNulls<String>(SIZE)
    private var next = 0
    private var total = 0
    private val counts = IntArray(Stage.entries.size)
    private val reasons = LinkedHashMap<String, Int>()
    private var started = 0L

    /** Counts are always allowed (the pen check). Transitions with times only in debug and trial builds. */
    @Synchronized fun start(detail: Boolean = available) {
        if (detail && !available) return
        detailed = detail
        ring.fill(null); next = 0; total = 0
        counts.fill(0); reasons.clear()
        started = SystemClock.uptimeMillis()
        on = true
    }
    fun stop() { on = false }

    fun count(stage: Stage, n: Int = 1) {
        if (!on || n <= 0) return
        synchronized(this) { counts[stage.ordinal] += n }
    }
    /** How many contacts reached `stage`. Named apart from count(), which adds: one argument must not mean both. */
    fun reached(stage: Stage): Int = synchronized(this) { counts[stage.ordinal] }

    /** A contact that did not become ink, and why. */
    fun lost(reason: String) {
        if (!on) return
        synchronized(this) { reasons[reason] = (reasons[reason] ?: 0) + 1 }
        note("lost $reason")
    }
    fun lost(): Map<String, Int> = synchronized(this) { LinkedHashMap(reasons) }

    /** One line for a transition. Callers pass states and counts only. */
    fun note(text: String) {
        if (!on || !detailed) return
        synchronized(this) {
            ring[next] = "+${SystemClock.uptimeMillis() - started} $text"
            next = (next + 1) % SIZE
            total++
        }
    }

    /** Pointer transitions only. Moves are never recorded. */
    fun pointer(where: String, e: MotionEvent, state: String) {
        if (!on || !detailed) return
        val action = e.actionMasked
        if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_HOVER_MOVE) return
        val ids = StringBuilder()
        for (i in 0 until e.pointerCount) {
            if (i > 0) ids.append(',')
            ids.append(e.getPointerId(i)).append(when (e.getToolType(i)) {
                MotionEvent.TOOL_TYPE_STYLUS -> "s"; MotionEvent.TOOL_TYPE_ERASER -> "e"
                MotionEvent.TOOL_TYPE_FINGER -> "f"; MotionEvent.TOOL_TYPE_MOUSE -> "m"; else -> "?"
            })
        }
        val cancelled = if (e.flags and MotionEvent.FLAG_CANCELED != 0) " cancelled" else ""
        note("$where ${MotionEvent.actionToString(action)} changed=${e.getPointerId(e.actionIndex)} all=$ids$cancelled $state")
    }

    @Synchronized fun report(): String = buildString {
        append("Folio pen diagnostics ").append(BuildConfig.VERSION_NAME).append('\n')
        append("No coordinates, pressure, note text, titles or note identifiers are recorded.\n")
        append("Pen contacts: ")
        Stage.entries.joinTo(this, " > ") { "${it.name.lowercase()} ${counts[it.ordinal]}" }
        append('\n')
        if (reasons.isEmpty()) append("Not turned into ink: none\n")
        else reasons.entries.joinTo(this, ", ", "Not turned into ink: ", "\n") { "${it.key} ${it.value}" }
        if (!detailed) return@buildString
        append("Last ").append(minOf(total, SIZE)).append(" of ").append(total).append(" transitions:\n")
        for (i in 0 until SIZE) ring[(next + i) % SIZE]?.let { append(it).append('\n') }
    }
}
