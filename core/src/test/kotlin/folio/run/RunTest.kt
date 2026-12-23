package folio.run

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class RunTest {
    private val parts = (1..8).map { Part("p$it", if (it in 3..4) "Chapter 2 · page $it" else "Page $it", "v1") }
    private val chapters = mapOf(1 to listOf("p1", "p2"), 2 to listOf("p3", "p4"), 3 to listOf("p5", "p6", "p7", "p8"))
    /** A worker that holds page 3 until let go, and counts every page it is asked for. */
    private inner class Rig(start: Snapshot = Snapshot("r", "slides", "doc", "slides", parts), val file: File? = null) {
        val held = CountDownLatch(1); val reached = CountDownLatch(1); val asked = ConcurrentHashMap<String, AtomicInteger>()
        val pool = Executors.newSingleThreadExecutor()
        val job = Job(start, { s -> file?.let { Job.write(it, s) } }, { p, i -> asked.getOrPut(p.id) { AtomicInteger() }.incrementAndGet()
            if (p.id == "p3") { reached.countDown(); held.await(5, TimeUnit.SECONDS) }; "${p.label} · $i" }, pool)
        fun settle() { pool.submit {}.get(5, TimeUnit.SECONDS); repeat(20) { pool.submit {}.get(5, TimeUnit.SECONDS) } }
    }

    @Test fun pauseWhileOnPageThreeSettlesThenSaysPaused() {
        val r = Rig(); r.job.go(); assertTrue(r.reached.await(5, TimeUnit.SECONDS))
        r.job.pause()
        assertEquals(State.PAUSING, r.job.now.state, "not paused before a safe boundary"); assertEquals(2, r.job.now.done)
        r.held.countDown(); r.settle()
        assertEquals(State.PAUSED, r.job.now.state); assertEquals(3, r.job.now.done); assertTrue(!r.asked.containsKey("p4"), "nothing new scheduled")
        r.job.resume(parts.associate { it.id to it.source }); r.settle()
        assertEquals(State.REVIEW, r.job.now.state); assertTrue(r.asked.values.all { it.get() == 1 }, "no page done twice")
    }

    @Test fun aRunThatCannotBeSavedPausesAndSaysSo() {
        val full = java.util.concurrent.atomic.AtomicBoolean(); val pool = Executors.newSingleThreadExecutor()
        val job = Job(Snapshot("r", "slides", "doc", "slides", parts), { if (full.get()) throw java.io.IOException("No space left") }, { p, _ -> if (p.id == "p2") full.set(true); p.label }, pool)
        job.go(); repeat(20) { pool.submit {}.get(5, TimeUnit.SECONDS) }
        assertEquals(State.PAUSED, job.now.state); assertTrue("No space left" in job.now.note, job.now.note); assertEquals(2, job.now.done, "what was made is still shown")
        full.set(false); job.resume(parts.associate { it.id to it.source }); repeat(20) { pool.submit {}.get(5, TimeUnit.SECONDS) }; assertEquals(State.REVIEW, job.now.state)
        var kept = 0; full.set(true); assertFalse(job.keep(parts.associate { it.id to it.source }, { "receipt" }) { _, _ -> kept++ }); assertEquals(0, kept, "nothing is kept before its receipt is written"); assertEquals(State.REVIEW, job.now.state)
        full.set(false); assertTrue(job.keep(parts.associate { it.id to it.source }, { "receipt" }) { _, _ -> kept++ }); assertEquals(1, kept)
    }
    @Test fun pageNumbersPastTheEndAreAnsweredNotACrash() {
        assertEquals(setOf("p1", "p2"), assertIs<Instruction.Scope>(Instruction.read("only pages 3 to 99999999999", parts, chapters)).skipped)
        assertEquals((1..4).map { "p$it" }.toSet(), assertIs<Instruction.Scope>(Instruction.read("only chapters 3 to 2000000000", parts, chapters)).skipped)
        assertIs<Instruction.Ask>(Instruction.read("only pages 90 to 99", parts, chapters)); assertIs<Instruction.Ask>(Instruction.read("only pages 5 to 3", parts, chapters))
    }

    @Test fun stopIsImmediateFinalAndNothingLateIsAccepted() {
        val r = Rig(); r.job.go(); assertTrue(r.reached.await(5, TimeUnit.SECONDS))
        r.job.stop(); assertEquals(State.STOPPED, r.job.now.state)
        r.held.countDown(); r.settle()
        assertEquals(State.STOPPED, r.job.now.state); assertEquals(2, r.job.now.done, "page 3 arrived after Stop and was dropped")
        assertTrue(r.job.resume(emptyMap()).isEmpty()); r.job.pause(); assertEquals(State.STOPPED, r.job.now.state)
    }

    @Test fun skipChapterTwoKeepsMyEditAndRefusesTheOldPageThree() {
        val r = Rig(); r.job.go(); assertTrue(r.reached.await(5, TimeUnit.SECONDS))
        r.job.edit("p1", "my diagram")
        val said = assertIs<Instruction.Scope>(Instruction.read("skip chapter 2, keep my diagram", parts, chapters))
        val p = r.job.preview(r.job.now.instruction, said.skipped)
        assertEquals(listOf("p3", "p4"), p.excluded.map { it.id }); assertEquals(listOf("p1", "p2"), p.kept.map { it.id })
        r.job.change(p); r.held.countDown(); r.settle()
        val s = r.job.now
        assertEquals(State.REVIEW, s.state); assertTrue(s.output("p3") == null && s.output("p4") == null)
        assertEquals("my diagram", s.output("p1")!!.text); assertEquals(6, s.outputs.size); assertTrue(!r.asked.containsKey("p4"))
    }

    @Test fun afterTheAppIsKilledItComesBackPausedAndAsksFirst() {
        val f = File.createTempFile("run", ".json"); val r = Rig(file = f); r.job.go(); assertTrue(r.reached.await(5, TimeUnit.SECONDS))
        // The process dies here: only the file is left.
        val back = Job.recover(Job.read(f)!!) { false }
        assertEquals(State.PAUSED, back.state); assertEquals(2, back.done)
        val again = Rig(back); again.held.countDown(); again.job.go(); again.settle()
        assertTrue(again.asked.isEmpty(), "no automatic redispatch"); assertEquals(State.PAUSED, again.job.now.state)
        val changed = again.job.resume(parts.associate { it.id to if (it.id == "p2") "v2" else "v1" }); again.settle()
        assertEquals(listOf("p2"), changed.map { it.id }); assertEquals(State.REVIEW, again.job.now.state)
        assertEquals(8, again.job.now.outputs.size); assertEquals(1, again.asked.getValue("p2").get()); assertTrue(!again.asked.containsKey("p1"))
        r.held.countDown(); f.delete()
    }

    @Test fun aChangedSourceBlocksKeepAndKeepHappensOnce() {
        val r = Rig(); r.held.countDown(); r.job.go(); r.settle(); assertEquals(State.REVIEW, r.job.now.state)
        val now = parts.associate { it.id to it.source }; val commits = AtomicInteger()
        assertEquals(listOf("p5"), r.job.stale(now + ("p5" to "v2")).map { it.id })
        assertFalse(r.job.keep(now + ("p5" to "v2"), { "k1" }) { _, _ -> commits.incrementAndGet() })
        assertTrue(r.job.keep(now, { "k1" }) { _, _ -> commits.incrementAndGet() })
        assertFalse(r.job.keep(now, { "k2" }) { _, _ -> commits.incrementAndGet() }, "a second tap writes nothing")
        assertEquals(1, commits.get()); assertEquals(State.KEPT, r.job.now.state)
        // A crash after the commit but before the acknowledgement resolves to the one receipt.
        val mid = r.job.now.copy(state = State.KEEPING)
        assertEquals(State.KEPT, Job.recover(mid) { it == "k1" }.state); assertEquals(State.REVIEW, Job.recover(mid) { false }.state)
    }

    @Test fun instructionsAreReadOrAskedAbout() {
        assertEquals(setOf("p2"), assertIs<Instruction.Scope>(Instruction.read("skip page 2", parts, chapters)).skipped)
        assertEquals(setOf("p1", "p2", "p6", "p7", "p8"), assertIs<Instruction.Scope>(Instruction.read("only pages 3 to 5", parts, chapters)).skipped)
        assertIs<Instruction.Ask>(Instruction.read("make it nicer", parts, chapters))
        assertIs<Instruction.Ask>(Instruction.read("skip chapter 9", parts, chapters))
    }

    @Test fun myWordsOnAChangedPageCanStillBeKept() {
        val r = Rig(); r.held.countDown(); r.job.go(); r.settle(); r.job.edit("p5", "my words")
        val now = parts.associate { it.id to if (it.id == "p5") "v2" else "v1" }
        assertEquals(listOf("p5"), r.job.stale(now).map { it.id }); r.job.resume(now); r.settle()
        assertEquals("my words", r.job.now.output("p5")!!.text); assertTrue(r.job.keep(now, { "k" }) { _, _ -> }, "not blocked for ever")
    }
    @Test fun aKeepThatCouldNotBeWrittenComesBackToReview() {
        val r = Rig(); r.held.countDown(); r.job.go(); r.settle(); val now = parts.associate { it.id to it.source }
        assertFalse(r.job.keep(now, { "k1" }) { _, _ -> error("disk full") }); assertEquals(State.REVIEW, r.job.now.state); assertTrue("disk full" in r.job.now.note)
        val used = ArrayList<String>(); assertTrue(r.job.keep(now, { "k2" }) { id, _ -> used += id }); assertEquals(listOf("k1"), used, "the same receipt")
    }
    @Test fun aPageThatIsGoneIsSkippedNotRetriedForEver() {
        val r = Rig(); r.job.go(); assertTrue(r.reached.await(5, TimeUnit.SECONDS)); r.job.pause(); r.held.countDown(); r.settle()
        r.job.resume(parts.filter { it.id != "p6" }.associate { it.id to it.source }); r.settle()
        assertEquals(State.REVIEW, r.job.now.state); assertTrue("p6" in r.job.now.skipped)
    }
}
