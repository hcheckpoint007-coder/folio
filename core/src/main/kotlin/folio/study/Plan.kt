package folio.study

/**
 * Prepare me for tomorrow's exam, without a model: the chapters the person confirms, the minutes they have and, if they say, how sure they feel about
 * each. Time goes where they feel least sure, with a short break after every block of study and a recall round at the end; the total never passes the
 * minutes given. With no ratings the time is shared evenly. No mastery is invented and nothing is written to a calendar.
 */
data class Block(val what: String, val minutes: Int, val kind: Kind) { enum class Kind { STUDY, BREAK, RECALL } }

object ExamPlan {
    /** [sure] is 1 (not at all) to 5 (very) per chapter, or absent. */
    fun make(chapters: List<String>, minutes: Int, sure: Map<String, Int> = emptyMap(), block: Int = 25, rest: Int = 5): List<Block> {
        require(chapters.isNotEmpty()) { "Name at least one chapter." }
        require(minutes >= 15) { "Fifteen minutes is the least a plan can use." }
        val recall = maxOf(5, minutes / 10)
        // Study and the breaks after each block share what is left after recall.
        var left = minutes - recall
        val weight = chapters.associateWith { 6 - (sure[it] ?: 3).coerceIn(1, 5) }
        val total = weight.values.sum().toDouble()
        val wanted = chapters.associateWith { c -> (left * weight.getValue(c) / total) }
        val out = ArrayList<Block>()
        for ((i, c) in chapters.withIndex()) {
            var share = wanted.getValue(c).toInt()
            while (share > 0 && left > 0) {
                val study = minOf(block, share, left); if (study <= 0) break
                out += Block(c, study, Block.Kind.STUDY); share -= study; left -= study
                val more = share > 0 || i < chapters.lastIndex
                if (more && left > rest + 5) { out += Block("Break", rest, Block.Kind.BREAK); left -= rest; share -= rest }
            }
        }
        if (out.lastOrNull()?.kind == Block.Kind.BREAK) { left += out.last().minutes; out.removeAt(out.lastIndex) }
        out += Block("Recall: answer from memory, then check", recall + left.coerceAtLeast(0), Block.Kind.RECALL)
        return out
    }
    fun total(plan: List<Block>) = plan.sumOf { it.minutes }
    /**
     * Time got shorter: the chapters not yet studied and those missed in recall, missed ones first and given the most time, fitted into the minutes
     * now left. Chapters that no longer fit are named, never silently dropped. Returns the plan and what did not fit.
     */
    fun reschedule(chapters: List<String>, done: Set<String>, missed: Set<String>, minutesLeft: Int): Pair<List<Block>, List<String>> {
        val todo = chapters.filter { it in missed } + chapters.filter { it !in done && it !in missed }
        if (todo.isEmpty() || minutesLeft < 15) return emptyList<Block>() to todo
        // Each chapter needs at least ten minutes of study; keep as many as fit, missed ones first.
        val fits = maxOf(1, (minutesLeft - maxOf(5, minutesLeft / 10)) / 15)
        val keep = todo.take(fits); val dropped = todo.drop(fits)
        return make(keep, minutesLeft, keep.associateWith { if (it in missed) 1 else 3 }) to dropped
    }
    /** After a recall round: the chapters with mistakes get the next blocks. Nothing is marked mastered. */
    fun rebalance(chapters: List<String>, minutes: Int, missed: Set<String>) = make(chapters, minutes, chapters.associateWith { if (it in missed) 1 else 4 })
}
