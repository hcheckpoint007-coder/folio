package studio.folio.desktop

import folio.*
import java.awt.GraphicsEnvironment
import java.awt.image.BufferedImage
import java.io.File
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities
import kotlin.math.ceil
import kotlin.system.measureNanoTime
import kotlin.test.*
import org.apache.pdfbox.pdmodel.*
import org.apache.pdfbox.pdmodel.font.*
import org.junit.Assume.assumeTrue

/** FOLIO_DESKTOP_BENCH=1 ./gradlew :app-desktop:test --tests studio.folio.desktop.DesktopBenchmark --rerun-tasks */
class DesktopBenchmark {
    @Test fun measuredOperations() {
        assumeTrue("Opt in to generated stress fixtures",System.getenv("FOLIO_DESKTOP_BENCH")=="1")
        val dir = Files.createTempDirectory("folio-benchmark-").toFile()
        val memory = ManagementFactory.getMemoryMXBean()
        var largest = 0L
        fun measure(label: String, warm: Int, runs: Int, block: (Int)->Unit) {
            repeat(warm,block)
            val values = List(runs) { n ->
                val value = measureNanoTime { block(n) }
                largest = maxOf(largest,memory.heapMemoryUsage.used)
                value
            }.sorted()
            fun p(percent: Int) = values[ceil(runs*percent/100.0).toInt()-1]/1e6
            println(String.format(Locale.ROOT,"%s warmup=%d n=%d p50=%.3f ms p95=%.3f ms max=%.3f ms",label,warm,runs,p(50),p(95),p(100)))
        }
        try {
            println("JVM ${System.getProperty("java.version")} ${System.getProperty("os.arch")}, max heap ${memory.heapMemoryUsage.max/1048576} MiB. Monotonic elapsed, nearest rank.")
            val source = File(dir,"paper.pdf")
            PDDocument().use { pdf ->
                val font = PDType1Font(Standard14Fonts.FontName.HELVETICA)
                repeat(300) { index ->
                    val page = PDPage()
                    pdf.addPage(page)
                    PDPageContentStream(pdf,page).use { stream ->
                        stream.beginText()
                        stream.setFont(font,11f)
                        stream.setLeading(18f)
                        stream.newLineAtOffset(50f,730f)
                        repeat(32) { n ->
                            stream.showText("Observation ${index+1}   $n.  The same six visits occurred in the first two minutes.")
                            stream.newLine()
                        }
                        stream.endText()
                    }
                }
                pdf.save(source)
            }
            println("Generated searchable 300-page PDF ${source.length()} bytes, 32 lines per page.")
            lateinit var paper: Doc
            measure("Extract and index in memory",1,5) {
                paper = pdfDoc(source,"0".repeat(64),"paper")
                assertEquals(300,paper.pages)
                assertTrue(paper.pageText.last().contains("Observation 300"))
            }
            measure("Open and rasterize one displayed PDF page 2,048 px wide",3,20) {
                val page = loadPage(paper,it*13,source)
                assertNotNull(page.image)
            }
            PdfSurfaces().use { surfaces ->
                measure("Open document, turn to uncached PDF page 2,048 px wide",3,20) {
                    assertNotNull(surfaces.read(source,it*13,emptyList()).image)
                }
                measure("Alternate three cached PDF pages",3,40) {
                    assertNotNull(surfaces.read(source,it%3,emptyList()).image)
                }
            }
            val strokes = List(10_000) { n ->
                Stroke(id="s$n",order=n.toLong(),samples=List(8) { j -> Sample(7.5f*(n%100)+j,10f*(n/100)+j) })
            }
            val ink = Doc(strokes=strokes)
            val page = loadPage(ink,0,null)
            measure("Build 10,000 fallback paths, 8 samples each",3,20) { assertEquals(10000,loadPage(ink,0,null).marks.size) }
            val image = BufferedImage(768,1024,BufferedImage.TYPE_INT_RGB)
            measure("Paint 10,000 paths to 768 x 1024 CPU surface",3,20) {
                val g = image.createGraphics()
                val quality = quality(g)
                g.dispose()
                page.render(quality, emptyList())
                quality.dispose()
            }
            val overlay = assertNotNull(page.prepareDisplay(false))
            measure("Paint dense page from 2x transparent cache",3,20) {
                val g = image.createGraphics()
                val quality = quality(g)
                g.dispose()
                page.render(quality,emptyList(),overlay=overlay)
                quality.dispose()
            }
            if (!GraphicsEnvironment.isHeadless()) {
                val store = Store(File(dir,"profile"))
                val d = Doc(kind=Kind.DRAFT,text="One two three four five six seven eight nine ten.\n\n".repeat(5000))
                store.save(d)
                val closed = CountDownLatch(1)
                SwingUtilities.invokeAndWait {
                    val desk = Desk(store,listOf(d),Settings()) {}
                    try {
                        measure("50,000-word editor initialize plus layout on EDT",0,1) {
                            desk.open(d.id)
                            val text = desk.editor!!.source
                            text.setSize(670,900)
                            text.modelToView2D(0)
                        }
                        val field = desk.editor!!.source
                        measure("50,000-word editor insert and layout one character on EDT",5,40) {
                            field.caretPosition=field.document.length/2
                            field.replaceSelection("f")
                            field.modelToView2D(field.caretPosition)
                        }
                    } finally { desk.close { closed.countDown() } }
                }
                assertTrue(closed.await(30,TimeUnit.SECONDS))
            }
            println("Largest sampled heap after operations ${largest/1048576} MiB")
        } finally { dir.deleteRecursively() }
    }
}
