package folio.run

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.Executor

/**
 * Long work, done in parts (pages, sections), that a person can pause, stop, redirect and come back to. Every part's output carries the generation it
 * was made for and the version of the source it was made from, so output from before a change of instruction is refused, and a source changed during
 * review is named rather than merged. The whole run is written after every transition, so after the app is killed it comes back paused, never running.
 */
@Serializable data class Part(val id: String, val label: String, val source: String)
@Serializable data class Output(val part: String, val text: String, val generation: Int, val source: String, val edited: Boolean = false)
@Serializable enum class State { RUNNING, PAUSING, PAUSED, STOPPED, REVIEW, KEEPING, KEPT }
@Serializable data class Snapshot(
    val id: String, val command: String, val doc: String, val instruction: String, val parts: List<Part>, val skipped: Set<String> = emptySet(),
    val generation: Int = 1, val outputs: List<Output> = emptyList(), val state: State = State.RUNNING, val receipt: String? = null, val note: String = "",
) {
    val todo get() = parts.filter { it.id !in skipped }
    val done get() = todo.count { p -> outputs.any { it.part == p.id } }
    fun output(part: String) = outputs.firstOrNull { it.part == part }
}

/** What a change of instruction would do, shown before it is applied. */
data class Preview(val instruction: String, val skipped: Set<String>, val excluded: List<Part>, val dropped: List<Part>, val kept: List<Part>)

class Job(start: Snapshot, private val save: (Snapshot) -> Unit, private val work: (Part, String) -> String, private val exec: Executor, private val seen: (Snapshot) -> Unit = {}) {
    @Volatile var now: Snapshot = start; private set
    private var busy = false

    /** False where the run could not be written down. It then pauses and says so: what is not on the device would be lost, or done twice, if Folio stopped. */
    private fun set(s: Snapshot): Boolean {
        val failed = runCatching { save(s) }.exceptionOrNull()
        now = if (failed != null && s.state in setOf(State.RUNNING, State.PAUSING)) s.copy(state = State.PAUSED, note = "Paused: this run could not be saved on this device (${failed.message ?: "unknown error"}). Free some space, then resume.") else s
        seen(now); return failed == null
    }

    /** Starts the next part, if the run is going and nothing is in flight. One part at a time. */
    @Synchronized fun go() {
        val s = now; if (s.state != State.RUNNING || busy) return
        val part = s.todo.firstOrNull { s.output(it.id) == null }
        if (part == null) { set(s.copy(state = State.REVIEW, note = "")); return }
        busy = true; val gen = s.generation; val instruction = s.instruction
        exec.execute {
            val text = runCatching { work(part, instruction) }
            synchronized(this) {
                busy = false; val t = now
                // Stopped, redirected or skipped since it began: this output belongs to no current run and is never accepted.
                val fresh = t.state != State.STOPPED && t.generation == gen && part.id !in t.skipped
                if (fresh) text.onSuccess { out -> set(t.copy(outputs = t.outputs.filter { it.part != part.id } + Output(part.id, out, gen, part.source))) }
                    .onFailure { e -> set(t.copy(state = State.PAUSED, note = "Could not finish ${part.label}: ${e.message ?: "unknown error"}. Nothing from it was kept.")) }
                val u = now
                when (u.state) { State.PAUSING -> set(u.copy(state = State.PAUSED, note = "")); State.RUNNING -> go(); else -> {} }
            }
        }
    }

    /** Paused only at a safe boundary: while a part is in flight the run says Pausing, and settles when that part is done. */
    @Synchronized fun pause() { val s = now; if (s.state == State.RUNNING) set(s.copy(state = if (busy) State.PAUSING else State.PAUSED)) }

    /** Stopped is final and immediate; anything still in flight is thrown away when it arrives. Starting again is a new run. */
    @Synchronized fun stop() { val s = now; if (s.state !in setOf(State.STOPPED, State.KEEPING, State.KEPT)) set(s.copy(state = State.STOPPED, note = "")) }

    /**
     * Resumes on the person's word only. [current] is each part's source as it is now: parts whose source changed are named and made again, other
     * outputs stay. Returns the parts that changed.
     */
    @Synchronized fun resume(current: Map<String, String>): List<Part> {
        val s = now; if (s.state != State.PAUSED && s.state != State.REVIEW) return emptyList()
        val changed = s.parts.filter { p -> current[p.id] != null && current[p.id] != p.source }
        val parts = s.parts.map { p -> current[p.id]?.let { p.copy(source = it) } ?: p }
        // The person's own wording stays and is now measured against the page as it is, so it can be kept. A page that is gone is skipped, not retried.
        val outputs = s.outputs.filter { o -> changed.none { it.id == o.part } || o.edited }.map { o -> if (o.edited) o.copy(source = current[o.part] ?: o.source) else o }
        val gone = if (current.isEmpty()) emptySet() else s.parts.filter { it.id !in current && s.output(it.id) == null }.map { it.id }.toSet()
        set(s.copy(parts = parts, outputs = outputs, skipped = s.skipped + gone, state = State.RUNNING, note = ""))
        go(); return changed
    }

    /** What [instruction] skipping [skipped] would change: excluded parts, outputs that would be made again, and the person's edits that stay. */
    fun preview(instruction: String, skipped: Set<String>): Preview {
        val s = now; val same = instruction.trim() == s.instruction.trim()
        val excluded = s.parts.filter { it.id in skipped && it.id !in s.skipped }
        val made = s.outputs.filter { it.part !in skipped }
        val dropped = made.filter { !it.edited && !same }.mapNotNull { o -> s.parts.firstOrNull { it.id == o.part } } + excluded.filter { s.output(it.id) != null }
        val kept = made.filter { it.edited || same }.mapNotNull { o -> s.parts.firstOrNull { it.id == o.part } }
        return Preview(instruction, skipped, excluded, dropped.distinct(), kept)
    }
    /** Applies a previewed change as a new generation. Late output from the old one is refused; edits of parts still included are kept. */
    @Synchronized fun change(p: Preview) {
        val s = now; if (s.state in setOf(State.STOPPED, State.KEEPING, State.KEPT)) return
        val dropped = p.dropped.map { it.id }.toSet()
        val outputs = s.outputs.filter { it.part !in p.skipped && it.part !in dropped }.map { it.copy(generation = s.generation + 1) }
        val state = when (s.state) { State.PAUSED, State.PAUSING -> State.PAUSED; else -> State.RUNNING }
        set(s.copy(instruction = p.instruction, skipped = p.skipped, generation = s.generation + 1, outputs = outputs, state = state, note = ""))
        go()
    }

    /** A person's own wording for one part: it is theirs, kept through changes of instruction and never made again over them. */
    @Synchronized fun edit(part: String, text: String) { val s = now; val o = s.output(part) ?: return
        set(s.copy(outputs = s.outputs.map { if (it.part == part) o.copy(text = text, edited = true) else it })) }

    /** Parts whose output was made from a source that has since changed. */
    fun stale(current: Map<String, String>) = now.outputs.mapNotNull { o -> current[o.part]?.takeIf { it != o.source }?.let { now.parts.first { p -> p.id == o.part } } }

    /**
     * Keeps the reviewed result once. The receipt is written before the commit; a second tap, or a crash between commit and acknowledgement, comes back
     * to that one receipt instead of writing twice. Refused while any source is stale.
     */
    @Synchronized fun keep(current: Map<String, String>, receipt: () -> String, commit: (String, Snapshot) -> Unit): Boolean {
        val s = now; if (s.state != State.REVIEW || stale(current).isNotEmpty()) return false
        val r = s.receipt ?: receipt()
        // The receipt is what stops a second copy, so nothing is kept before it is safely written.
        if (!set(s.copy(state = State.KEEPING, receipt = r))) { now = s.copy(note = "Could not keep it: this device could not save the run. Nothing was lost; free some space and try again."); seen(now); return false }
        // Not written: back to review with the reason and the same receipt, so trying again can never make a second one.
        runCatching { commit(r, now) }.onFailure { e -> set(now.copy(state = State.REVIEW, note = "Could not keep it: ${e.message ?: "unknown error"}. Nothing was lost; try again.")); return false }
        set(now.copy(state = State.KEPT)); return true
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        fun write(file: File, s: Snapshot) { file.parentFile?.mkdirs(); val tmp = File(file.path + ".new"); tmp.writeText(json.encodeToString(Snapshot.serializer(), s)); if (!tmp.renameTo(file)) { file.delete(); check(tmp.renameTo(file)) } }
        fun read(file: File) = runCatching { json.decodeFromString(Snapshot.serializer(), file.readText()) }.getOrNull()
        /** After the app was killed: a run that was going comes back paused, never resent; a keep that was under way resolves to its one receipt. */
        fun recover(s: Snapshot, committed: (String) -> Boolean): Snapshot = when (s.state) {
            State.RUNNING, State.PAUSING -> s.copy(state = State.PAUSED, note = "Interrupted. Check the sources, then resume.")
            State.KEEPING -> if (s.receipt != null && committed(s.receipt)) s.copy(state = State.KEPT) else s.copy(state = State.REVIEW)
            else -> s
        }
    }
}

/** Instructions understood without a model: skip or include pages, chapters and sections by number or by their words. Anything else is asked about. */
object Instruction {
    private val SKIP = Regex("(?i)\\b(skip|leave out|without|exclude|drop)\\s+(?:the\\s+)?(chapter|page|section|part)?\\s*([\\w ]+?)(?=,|\\.|;| and | but |$)")
    private val ONLY = Regex("(?i)\\bonly\\s+(?:the\\s+)?(chapter|page|section|part)s?\\s*(\\d+)\\s*(?:-|–|to)\\s*(\\d+)")
    sealed interface Read
    data class Scope(val skipped: Set<String>, val said: List<String>) : Read
    data class Ask(val question: String) : Read
    fun read(text: String, parts: List<Part>, chapters: Map<Int, List<String>> = emptyMap()): Read {
        val skipped = LinkedHashSet<String>(); val said = ArrayList<String>()
        ONLY.find(text)?.let { m -> val (a, b) = m.groupValues.slice(2..3).map { it.toIntOrNull() ?: Int.MAX_VALUE }
            val keep = if (m.groupValues[1].lowercase() == "chapter") chapters.filterKeys { it in a..b }.values.flatten().toSet() else parts.filterIndexed { i, _ -> i + 1 in a..b }.map { it.id }.toSet()
            if (keep.isEmpty()) return Ask("There is no ${m.groupValues[1].lowercase()} from $a to $b here. There ${if (parts.size == 1) "is 1 part" else "are ${parts.size} parts"}.")
            parts.filter { it.id !in keep }.forEach { skipped += it.id }; said += "only ${m.groupValues[1]}s $a–$b" }
        for (m in SKIP.findAll(text)) {
            val kind = m.groupValues[2].lowercase(); val what = m.groupValues[3].trim(); val n = what.toIntOrNull()
            val hit = when {
                kind == "chapter" && n != null -> chapters[n].orEmpty()
                kind == "page" && n != null -> listOfNotNull(parts.getOrNull(n - 1)?.id)
                what.length >= 3 -> parts.filter { it.label.contains(what, ignoreCase = true) }.map { it.id }
                else -> emptyList()
            }
            if (hit.isEmpty()) return Ask("Which ${kind.ifBlank { "part" }} is “$what”? Say it by number, like “skip page 2”.")
            skipped += hit; said += "skip ${if (kind.isBlank()) "" else "$kind "}$what"
        }
        return if (said.isEmpty()) Ask("I can skip or keep pages, chapters and sections, like “skip chapter 2” or “only pages 3 to 5”.") else Scope(skipped, said)
    }
}
