package studio.folio.desktop

import folio.Doc
import folio.Excerpt
import folio.Kind
import folio.SHEET
import folio.depth
import folio.inkOn
import folio.sheets
import folio.Rect
import folio.Source
import folio.Stroke
import folio.Tool
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory
import org.apache.pdfbox.rendering.PDFRenderer
import java.awt.*
import java.awt.geom.Area
import java.awt.geom.AffineTransform
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.geom.PathIterator
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import java.io.File
import java.io.OutputStream
import kotlin.math.*

/** Physical PDF index is zero-based. Surface units start at the displayed crop's upper left. */
internal const val PAGE_WIDTH = 768f
internal val fullPage = Rect(0f,0f,1f,1f)
internal fun Rect.area(w: Float, h: Float) = Rectangle2D.Float(left*w,top*h,(right-left)*w,(bottom-top)*h)

internal fun pageSize(page: PDPage): Pair<Float,Float> {
    val crop = page.cropBox
    require(crop.width.isFinite() && crop.height.isFinite() && crop.width > 0 && crop.height > 0)
    require(crop.height/crop.width in .04f..25f) { "Unusually narrow page. Cannot render it safely." }
    return if (page.rotation % 180 == 0) crop.width to crop.height else crop.height to crop.width
}

internal fun pdfDoc(file: File, hash: String, filename: String): Doc = Loader.loadPDF(file).use { pdf ->
    val n = pdf.numberOfPages
    require(n in 1..5000) { "Choose a paper with 1–5,000 pages." }
    val text = if (pdf.currentAccessPermission.canExtractContent()) indexPages(pdf) else emptyList()
    val info = pdf.documentInformation
    Doc(title = info.title?.trim()?.takeIf { it.isNotEmpty() } ?: filename,
        kind = Kind.PDF, pdfHash = hash, pages = n, pageText = text,
        source = Source(author = info.author.orEmpty()))
}

internal fun passage(file: File, index: Int, rect: Rect): String = anchor(file,index,rect).quote

internal data class InkShape(val stroke: Stroke, val shape: Shape) {
    fun paint(g: Graphics2D, dark: Boolean) {
        val original = Color(stroke.color,true)
        g.color = if (dark && stroke.tool != Tool.HIGHLIGHTER) {
            val hsb = Color.RGBtoHSB(original.red,original.green,original.blue,null)
            Color((Color.HSBtoRGB(hsb[0],hsb[1]*.67f,max(.88f,hsb[2])) and 0xffffff) or (original.alpha shl 24),true)
        } else original
        g.fill(shape)
    }
    fun svg(): String {
        val iter = shape.getPathIterator(null)
        val c = FloatArray(6)
        val path = buildString {
            while (!iter.isDone) {
                val op = iter.currentSegment(c)
                append("MLQCZ"[op])
                repeat(when (op) {
                    PathIterator.SEG_CLOSE -> 0
                    PathIterator.SEG_QUADTO -> 4
                    PathIterator.SEG_CUBICTO -> 6
                    else -> 2
                }) { append(c[it]).append(' ') }
                iter.next()
            }
        }
        val color = (stroke.color and 0xffffff).toString(16).padStart(6,'0')
        return """<path fill="#$color" opacity="${(stroke.color ushr 24)/255.0}" d="$path"/>"""
    }
}

/** Android exports polygon loops with non-zero winding. Never apply pressure twice. */
internal fun paths(strokes: List<Stroke>) = strokes.sortedWith(compareBy<Stroke> { it.order }.thenBy { it.id }).map { stroke ->
    val path = Path2D.Float(Path2D.WIND_NON_ZERO)
    fun add(x: Float, y: Float, first: Boolean) {
        val a = x*stroke.scale+stroke.dx
        val b = y*stroke.scale+stroke.dy
        if (first) path.moveTo(a,b) else path.lineTo(a,b)
    }
    val shape = if (stroke.outlines.any { it.size >= 3 }) {
        stroke.outlines.filter { it.size >= 3 }.forEach { loop ->
            loop.forEachIndexed { i,p -> add(p.x,p.y,i == 0) }
            path.closePath()
        }
        path
    } else {
        stroke.samples.forEachIndexed { i,p -> add(p.x,p.y,i == 0) }
        val w = stroke.width*stroke.scale
        if (stroke.samples.size == 1) {
            val p = path.currentPoint
            Ellipse2D.Double(p.x-w/2,p.y-w/2,w.toDouble(),w.toDouble())
        } else BasicStroke(w,BasicStroke.CAP_ROUND,BasicStroke.JOIN_ROUND).createStrokedShape(path)
    }
    InkShape(stroke,shape)
}

internal class Page(
    val height: Float, val label: String, val image: BufferedImage?, val marks: List<InkShape>,
    val world: folio.Frame? = null
) {
    /** Bounded transparent overlay for dense pages only. Keep paths for selections and exports. */
    fun prepareDisplay(dark: Boolean): BufferedImage? {
        if (marks.size < 1_000) return null
        val scale = min(2f,3072f/height)
        val overlay = BufferedImage(max(1,(PAGE_WIDTH*scale).toInt()),max(1,(height*scale).toInt()),BufferedImage.TYPE_INT_ARGB_PRE)
        val raw = overlay.createGraphics()
        val g = quality(raw)
        raw.dispose()
        g.scale(overlay.width/PAGE_WIDTH.toDouble(),overlay.height/height.toDouble())
        for (mark in marks) mark.paint(g,dark && image == null)
        g.dispose()
        return overlay
    }

    fun selected(rect: Rect): List<InkShape> {
        val area = rect.area(PAGE_WIDTH,height)
        return marks.filter { it.shape.intersects(area) }
    }

    fun render(g: Graphics2D, excerpts: List<Excerpt>, dark: Boolean = false,
               focus: String? = null, overlay: BufferedImage? = null) {
        val night = dark && image == null
        g.color = if (night) Design.paper else Color(0xfffefa)
        g.fill(Rectangle2D.Float(0f,0f,PAGE_WIDTH,height))
        if (image != null) g.drawImage(image,0,0,PAGE_WIDTH.toInt(),height.roundToInt(),null)
        for (e in excerpts) for (r in e.rects) {
            val area = r.area(PAGE_WIDTH,height)
            g.color = when {
                e.id == focus -> Color(33,171,149,98)
                e.style.equals("Underline",true) -> Color(184,76,39,200)
                else -> Color(250,202,45,88)
            }
            if (e.style.equals("Underline",true) && e.id != focus)
                g.fill(Rectangle2D.Float(area.x,area.y+area.height-2,area.width,2f))
            else g.fill(area)
            if (e.id == focus) {
                g.color = Color(0x17675c); g.stroke = BasicStroke(2f); g.draw(area)
            }
        }
        if (overlay != null) {
            g.drawImage(overlay,0,0,PAGE_WIDTH.toInt(),height.roundToInt(),null)
            return
        }
        val clip = g.clipBounds
        for (mark in marks) if (clip == null || mark.shape.bounds2D.intersects(clip)) mark.paint(g,night)
    }

    fun raster(excerpts: List<Excerpt>, rect: Rect = fullPage, scale: Double = 2.0): BufferedImage {
        val area = rect.area(PAGE_WIDTH,height)
        val factor = min(scale,3072.0/max(area.width,area.height))
        val result = BufferedImage(max(1, (area.width*factor).toInt()), max(1, (area.height*factor).toInt()),BufferedImage.TYPE_INT_RGB)
        val raw = result.createGraphics()
        val g = quality(raw)
        raw.dispose()
        g.scale(factor,factor)
        g.translate(-area.x.toDouble(),-area.y.toDouble())
        render(g,excerpts)
        g.dispose()
        return result
    }

    fun svg(rect: Rect): String {
        val area = rect.area(PAGE_WIDTH,height)
        return """<svg xmlns="http://www.w3.org/2000/svg" viewBox="${area.x} ${area.y} ${area.width} ${area.height}">""" +
            selected(rect).joinToString("") {
                val clipped = Area(it.shape).apply { intersect(Area(area)) }
                it.copy(shape=clipped).svg()
            } + "</svg>"
    }
}

internal fun loadPage(doc: Doc, index: Int, file: File?, frame: folio.Frame? = null): Page {
    val marks = paths(doc.strokes.filter { it.page == index })
    if (doc.kind == Kind.CANVAS && (marks.isNotEmpty() || frame != null)) {
        val world = frame ?: run {
            val bounds = marks.map { it.shape.bounds2D }.reduce { a,b -> a.createUnion(b) }
            val padding = max(12.0,max(bounds.width,bounds.height)*.055)
            folio.Frame("All ink",(bounds.x-padding).toFloat(),(bounds.y-padding).toFloat(),
                (bounds.width+2*padding).toFloat(),(bounds.height+2*padding).toFloat())
        }
        require(world.width>0 && world.height>0 && world.width.isFinite() && world.height.isFinite())
        val scale = PAGE_WIDTH/world.width.toDouble()
        val transform = AffineTransform.getScaleInstance(scale,scale)
        transform.translate(-world.x.toDouble(),-world.y.toDouble())
        val visible = marks.filter { it.shape.bounds2D.intersects(
            world.x.toDouble(),world.y.toDouble(),world.width.toDouble(),world.height.toDouble())
        }.map { it.copy(shape=transform.createTransformedShape(it.shape)) }
        val size = (world.height*scale).toFloat()
        require(size in 1f..100_000f)
        return Page(size,world.name,null,visible,world)
    }
    if (file == null) return Page(doc.depth(index),(index+1).toString(),null,marks)
    return PdfSurfaces().use { it.read(file,index,marks) }
}

/**
 * A single open content-addressed blob. PDFBox document access stays serialized
 * across background requests, including in split view. Store only the last
 * three unannotated rasters (up to 72 MiB). Keep edits out of the cache.
 */
internal class PdfSurfaces : AutoCloseable {
    private var current: File?=null
    private var document: PDDocument?=null
    private var renderer: PDFRenderer?=null
    private var labels: Array<out String?>?=null
    private val pages=LinkedHashMap<Int,Page>(4,.75f,true)

    @Synchronized fun read(file: File,index: Int,marks: List<InkShape>): Page {
        if (current!=file) {
            close()
            val pdf=Loader.loadPDF(file)
            document=pdf
            try {
                renderer=PDFRenderer(pdf).apply { isSubsamplingAllowed=true }
                labels=pdf.documentCatalog.pageLabels?.labelsByPageIndices
                current=file
            } catch (error: Throwable) {
                close()
                throw error
            }
        }
        val base=pages.getOrPut(index) {
            val (w,h)=pageSize(checkNotNull(document).getPage(index))
            val label=labels?.getOrNull(index) ?: (index+1).toString()
            val scale=min(2048f/w,3072f/h)
            if (pages.size>=3) pages.remove(pages.keys.first())
            val raster=checkNotNull(renderer).renderImage(index,scale)
            Page(PAGE_WIDTH*h/w,label,raster,emptyList())
        }
        return Page(base.height,base.label,base.image,marks)
    }

    @Synchronized override fun close() {
        current=null
        pages.clear()
        labels=null
        renderer=null
        val old=document
        document=null
        old?.close()
    }
}

internal fun flattened(doc: Doc, file: File?, output: OutputStream) {
    require(doc.excerpts.all(doc::resolves)) { "Unresolved source anchor" }
    PDDocument().use { pdf ->
        PdfSurfaces().use { surfaces ->
            // A long handwritten page is divided between lines of writing, as on the tablet.
            for ((i, page) in (0 until doc.pages).asSequence().flatMap { i ->
                if (file==null && doc.kind==Kind.NOTE) doc.sheets(i).asSequence().map { s -> i to Page(SHEET,"",null,paths(doc.inkOn(i,s).map { it.copy(dy=it.dy-s.start) })) }
                else sequenceOf(i to if (file==null) loadPage(doc,i,null) else surfaces.read(file,i,paths(doc.strokes.filter { it.page==i }))) }) {
                val ratio = page.height/PAGE_WIDTH
                val target = PDPage(PDRectangle(576f,576f*ratio))
                pdf.addPage(target)
                PDPageContentStream(pdf,target).use { stream ->
                    val raster = page.raster(doc.attached(i))
                    stream.drawImage(LosslessFactory.createFromImage(pdf,raster),0f,0f,576f,576f*ratio)
                }
            }
        }
        pdf.save(output)
    }
}
