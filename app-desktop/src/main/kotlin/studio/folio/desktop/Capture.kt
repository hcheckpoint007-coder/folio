package studio.folio.desktop

import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** Only paints this process's actual application components, never the host desktop. */
internal fun Desk.runCapture(output: File) {
    val names = listOf("notebook","read","split","narrow","dark","dark-narrow","write","notes-split")
    fun step(i: Int) {
        if (i >= names.size) {
            if (!idle()) once(120) { step(i) } else close()
            return
        }
        val name = names[i]
        val narrow = name.contains("narrow")
        frame.setSize(if (narrow) 740 else 1340,if (narrow) 790 else 850)
        Design.dark=name.contains("dark")
        when (name) {
            "notebook","dark" -> open("sample-notes",page=0)
            "split" -> follow("folio://excerpt/sample-counter",true)
            "write" -> open("sample-draft",offset=0)
            "notes-split" -> {
                open("sample-notes")
                splitId="sample-notes"
                editor?.switchTo(Mode.WRITE)
            }
            else -> {
                open("sample-draft")
                editor?.switchTo(Mode.READ)
            }
        }
        fun paint() {
            if (!idle()) { once(90,::paint); return }
            frame.validate()
            val pane = frame.contentPane
            val image = BufferedImage(pane.width,pane.height,BufferedImage.TYPE_INT_RGB)
            val g = image.createGraphics()
            pane.printAll(g)
            g.dispose()
            submit("Save application render",work = {
                output.mkdirs()
                ImageIO.write(image,"png",File(output,"mac-$name.png"))
            }) { if (!it) error("PNG encoder missing"); step(i+1) }
        }
        once(450,::paint)
    }
    once(400) { step(0) }
}

/** Timed UI run on a fresh sample profile. Only the app's own content pane is captured. */
internal fun Desk.recordSample(output: File) {
    frame.setSize(1340,850)
    val frames = java.util.concurrent.Executors.newSingleThreadExecutor()
    val available = java.util.concurrent.Semaphore(5)
    val failed = java.util.concurrent.atomic.AtomicBoolean(false)
    val line = "The missing two minutes change the rate."
    var index = 0
    fun tick() {
        if (failed.get()) error("Could not write the recording.")
        if (!available.tryAcquire()) { once(30,::tick); return }
        when (index) {
            10 -> {
                splitId="sample-notes"
                val tab = editor!!
                tab.switchTo(Mode.WRITE)
                tab.moveTo(tab.source.document.length)
                tab.source.replaceSelection("\n\n")
            }
            in 15..34 -> {
                val start = (index-15)*2
                if (start < line.length) editor!!.source.replaceSelection(line.substring(start,minOf(line.length,start+2)))
            }
            44 -> editor!!.switchTo(Mode.READ)
            54 -> { open("sample-draft"); editor!!.switchTo(Mode.READ) }
            68 -> follow("folio://excerpt/sample-counter",true)
            90 -> {
                Design.dark=true
                open("sample-notes",page=0)
            }
            104 -> {
                frames.shutdown()
                submit("Finish recording",work = { frames.awaitTermination(30,java.util.concurrent.TimeUnit.SECONDS) }) {
                    if (it && !failed.get()) close() else error("Recording did not finish.")
                }
                return
            }
        }
        frame.validate()
        val pane=frame.contentPane
        val shot=BufferedImage(pane.width,pane.height,BufferedImage.TYPE_INT_RGB)
        val graphics=shot.createGraphics()
        pane.printAll(graphics)
        graphics.dispose()
        val name = "frame-${index.toString().padStart(3,'0')}.png"
        frames.execute {
            try {
                output.mkdirs()
                check(ImageIO.write(shot,"png",File(output,name)))
            } catch (_: Exception) {
                failed.set(true)
            } finally { available.release() }
        }
        index++
        once(116,::tick)
    }
    once(700,::tick)
}
