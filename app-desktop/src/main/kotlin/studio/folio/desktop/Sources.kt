package studio.folio.desktop

import folio.Doc
import folio.Kind
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import org.apache.pdfbox.util.Matrix
import java.awt.Color
import java.awt.Dimension
import java.awt.geom.PathIterator
import java.awt.image.BufferedImage
import java.io.File
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import javax.swing.*

internal fun recognize(image: BufferedImage): String {
    val bundle = System.getProperty("jpackage.app-path")?.let { File(it).parentFile.parentFile }
    val executable = if (bundle != null) File(bundle, "app/FolioVision") else {
        val classes = File(Desk::class.java.protectionDomain.codeSource.location.toURI())
        val root = generateSequence(classes) { it.parentFile }.first { it.name == "app-desktop" && it.isDirectory }
        File(root.parentFile,"build/native/FolioVision")
    }
    check(executable.canExecute())
    val child = ProcessBuilder(executable.absolutePath).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    try {
        child.outputStream.use { check(ImageIO.write(image,"png",it)) }
        val response = java.util.concurrent.CompletableFuture.supplyAsync {
            child.inputStream.bufferedReader().use { it.readText() }
        }
        check(child.waitFor(150,TimeUnit.SECONDS) && child.exitValue() == 0)
        return response.get(3,TimeUnit.SECONDS)
    } finally { if (child.isAlive) child.destroyForcibly() }
}

internal fun Desk.recognizePage() {
    flush()
    val d = doc ?: return alert("Open a page first.")
    if (d.pdfHash == null && d.strokes.isEmpty()) return alert("Open a paper or a handwritten page.")
    val page = editor?.page ?: 0
    if (!confirm("Recognize page ${page+1}", "Use Apple Vision on this Mac? Review the derived text before indexing. The original page stays intact.")) return
    submit("Read page locally",work = {
        val sheet = loadPage(d,page,d.pdfHash?.let(store::blob))
        recognize(sheet.image ?: sheet.raster(emptyList()))
    }) { derived ->
        val text = JTextArea(derived,18,48).apply { lineWrap = true; wrapStyleWord = true; font = Design.serif(16) }
        val panel = JPanel(java.awt.BorderLayout()).apply {
            add(JLabel("Derived text · correct errors before replacing the page search text."),java.awt.BorderLayout.NORTH)
            add(JScrollPane(text))
            preferredSize = Dimension(540,360)
        }
        if (JOptionPane.showConfirmDialog(frame,panel,"Review page ${page+1}",JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION)
            return@submit
        flush()
        val latest = docs[d.id]
        if (latest == null || latest.deleted || latest.pageText != d.pageText || latest.pdfHash != d.pdfHash ||
            latest.strokes != d.strokes || latest.pages != d.pages) {
            alert("The page changed during recognition. Review the current page and try again.")
            return@submit
        }
        val pages = List(d.pages) { if (it == page) text.text else d.pageText.getOrNull(it).orEmpty() }
        change(latest.copy(pageText=pages,tags=(latest.tags+"ocr-page-${page + 1}").distinct()))
        rebuild()
    }
}

/** Append vector overlays, preserving the embedded text, labels, crop and page rotation. */
internal fun annotated(doc: Doc, original: File, output: OutputStream) {
    Loader.loadPDF(original).use { pdf ->
        require(pdf.numberOfPages == doc.pages)
        for ((index, page) in pdf.pages.withIndex()) {
            val ink = doc.strokes.filter { it.page == index }
            val notes = doc.excerpts.filter { it.page == index && it.hash == doc.pdfHash && it.sourceId == doc.id }
            if (ink.isEmpty() && notes.isEmpty()) continue
            val box = page.cropBox
            val (w,h) = pageSize(page)
            val transform = when (page.rotation.mod(360)) {
                90 -> Matrix(0f,1f,1f,0f,box.lowerLeftX,box.lowerLeftY)
                180 -> Matrix(-1f,0f,0f,1f,box.upperRightX,box.lowerLeftY)
                270 -> Matrix(0f,-1f,-1f,0f,box.upperRightX,box.upperRightY)
                else -> Matrix(1f,0f,0f,-1f,box.lowerLeftX,box.upperRightY)
            }
            PDPageContentStream(pdf,page,PDPageContentStream.AppendMode.APPEND,true,true).use { out ->
                out.saveGraphicsState()
                out.transform(transform)
                val opacity = mutableMapOf<Int,PDExtendedGraphicsState>()
                fun paint(color: Color) {
                    out.setGraphicsStateParameters(opacity.getOrPut(color.alpha) {
                        PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = color.alpha/255f }
                    })
                    out.setNonStrokingColor(Color(color.red,color.green,color.blue))
                }
                for (note in notes) {
                    val line = note.style.equals("Underline",true)
                    paint(if (line) Color(184,76,39,200) else Color(250,202,45,88))
                    for (r in note.rects) {
                        val rect = r.area(w,h)
                        if (line) out.addRect(rect.x,rect.y+rect.height-1.5f,rect.width,1.5f)
                        else out.addRect(rect.x,rect.y,rect.width,rect.height)
                        out.fill()
                    }
                }
                out.transform(Matrix.getScaleInstance(w/PAGE_WIDTH,w/PAGE_WIDTH))
                for (mark in paths(ink)) {
                    paint(Color(mark.stroke.color,true))
                    val iter = mark.shape.getPathIterator(null,.06)
                    val coords = FloatArray(6)
                    while (!iter.isDone) {
                        when (iter.currentSegment(coords)) {
                            PathIterator.SEG_MOVETO -> out.moveTo(coords[0],coords[1])
                            PathIterator.SEG_LINETO -> out.lineTo(coords[0],coords[1])
                            PathIterator.SEG_CLOSE -> out.closePath()
                        }
                        iter.next()
                    }
                    out.fill()
                }
                out.restoreGraphicsState()
            }
        }
        pdf.save(output)
    }
}

internal fun Desk.annotatedPdf() {
    flush()
    val d = doc ?: return
    val hash = d.pdfHash
    if (d.kind != Kind.PDF || hash == null) return alert("Select a PDF in the library.")
    if (d.excerpts.any { it.hash != hash || it.sourceId != d.id || it.page !in 0 until d.pages })
        return alert("An excerpt is unresolved. Check its original edition before export.")
    export("${d.title} · annotated.pdf") { annotated(d, store.blob(hash),it) }
}
