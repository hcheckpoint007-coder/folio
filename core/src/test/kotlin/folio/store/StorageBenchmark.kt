package folio

import java.lang.management.ManagementFactory
import java.util.Locale
import kotlin.math.ceil
import kotlin.system.measureNanoTime
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Assume.assumeTrue

/** Run with FOLIO_STORE_BENCH=1 ./gradlew :core:test --tests folio.StorageBenchmark --rerun-tasks. */
class StorageBenchmark {
    @Test fun durableWritesWarmQueriesAndLargePages() {
        assumeTrue("Opt in to 10,000 durable commits", System.getenv("FOLIO_STORE_BENCH") == "1")
        profiles { profile ->
            val memory = ManagementFactory.getMemoryMXBean()
            var maxHeap = 0L
            fun timed(task: () -> Unit): Long {
                val ns = measureNanoTime(task)
                maxHeap = maxOf(maxHeap, memory.heapMemoryUsage.used)
                return ns
            }
            fun measure(label: String, warmups: Int, runs: Int, task: (Int) -> Unit) {
                repeat(warmups, task)
                val times = List(runs) { timed { task(it) } }.sorted()
                fun p(n: Int) = times[ceil(n * runs / 100.0).toInt() - 1] / 1e6
                println(String.format(Locale.ROOT, "%s warmup=%d n=%d p50=%.3f ms p95=%.3f ms max=%.3f ms",
                    label, warmups, runs, p(50), p(95), p(100)))
            }
            println("JVM ${System.getProperty("java.version")} ${System.getProperty("os.arch")}, " +
                "max heap=${memory.heapMemoryUsage.max / 1048576} MiB, worker monotonic elapsed, nearest-rank")
            val page = Doc(id = "ink", strokes = List(10_000) { i ->
                Stroke(id = "s-$i", order = i.toLong(), samples = List(8) { n ->
                    Sample((i % 100) * 7.5f + n, (i / 100) * 10f + n, n * 8L, (n + 1) / 8f, 0.4f, 0.9f)
                })
            })
            val draft = Doc(id = "draft", kind = Kind.DRAFT, text = "One two three four five ".repeat(10_000))
            Store(profile).use { s ->
                val time = timed {
                    measure("Durable create note", 0, 10_000) { i ->
                        s.save(Doc(id = "n-$i", title = "Field note $i", project = "Research",
                            tags = listOf("set${i % 100}"),
                            text = "Counterexample number $i in group${i % 100}. Observe the same feeder during a quiet interval."))
                    }
                }
                println("10,000 writes and index total=${time / 1e6} ms")
                measure("10,000 strokes x 8 samples, full initial write", 0, 1) { s.save(page) }
                measure("Add one stroke on 10k-stroke page", 3, 20) { i ->
                    val current = s.get(page.id)!!
                    val edited = current.copy(strokes = current.strokes + Stroke(
                        id = "new-${current.strokes.size}", samples = listOf(Sample(1f, i.toFloat()))))
                    s.save(edited, current)
                }
                s.save(draft)
                measure("50,000-word draft + one character", 3, 20) { i ->
                    val current = s.get(draft.id)!!
                    s.save(current.copy(text = current.text + ('A' + i)), current)
                }
            }
            lateinit var opened: Store
            measure("Reopen and materialize whole library", 0, 1) {
                opened = Store(profile)
                assertEquals(10_002, opened.list().size)
            }
            opened.use { s ->
                assertEquals(10_023, s.get(page.id)!!.strokes.size)
                assertEquals(draft.text.length + 23, s.get(draft.id)!!.text.length)
                measure("FTS prefix on all 10k notes, top 100", 8, 50) {
                    assertEquals(100, s.search("counterex").size)
                }
                measure("FTS + tag, 100 matches", 8, 50) { i ->
                    assertEquals(100, s.search("quiet tag:set${i % 100}").size)
                }
                measure("Browse pinned/recent, top 100", 8, 50) {
                    assertEquals(100, s.search("").size)
                }
                measure("Sync inventory, 10k notes", 3, 20) {
                    assertEquals(10_048, s.inventory().size)
                }
                val annotated = Doc(id = "annotated", pageText = listOf(draft.text))
                s.save(annotated)
                measure("Pen-up on a document with 50k indexed words", 3, 20) {
                    val current = s.get(annotated.id)!!
                    val stroke = Stroke(id = "mark-${current.strokes.size}", samples = listOf(Sample(1f, 2f)))
                    s.save(current.copy(strokes = current.strokes + stroke), current)
                }
                assertEquals(23, s.search("three").single { it.doc.id == annotated.id }.doc.strokes.size)
            }
            println("Largest sampled JVM heap after operations=${maxHeap / 1048576} MiB, " +
                "profile bytes after close=${profile.walkTopDown().filter { it.isFile }.sumOf { it.length() }}")
        }
    }
}
