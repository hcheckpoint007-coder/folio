package studio.folio.desktop

import folio.Doc
import folio.Rect
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition
import java.awt.Dimension
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import java.io.File
import java.text.Normalizer
import javax.swing.ImageIcon
import javax.swing.JPanel
import kotlin.math.*

internal data class Destination(val name: String, val index: Int)
internal data class Miniature(val label: String, val index: Int, val image: BufferedImage)

/** Use local GoTo page destinations only. Do not launch URIs, files, scripts or remote actions. */
internal fun pdfNavigation(file: File, physical: Int): Pair<List<Destination>,List<Miniature>> =
    Loader.loadPDF(file).use { pdf ->
        val chapters = mutableListOf<Destination>()
        val seen = hashSetOf<Any>()
        fun collect(parent: PDOutlineNode, depth: Int) {
            if (depth > 10 || chapters.size >= 200) return
            for (child in parent.children()) {
                if (!seen.add(child.cosObject) || seen.size > 500) break
                val page = runCatching { child.findDestinationPage(pdf) }.getOrNull()
                if (page != null) {
                    val index = pdf.pages.indexOf(page)
                    if (index >= 0) chapters.add(Destination("  ".repeat(depth)+child.title.orEmpty(),index))
                }
                collect(child,depth+1)
            }
        }
        pdf.documentCatalog.documentOutline?.let { collect(it,0) }
        val labels = pdf.documentCatalog.pageLabels?.labelsByPageIndices
        val renderer = PDFRenderer(pdf).apply { isSubsamplingAllowed=true }
        val first = maxOf(0,minOf(physical-1,pdf.numberOfPages-3))
        val pages = (first until minOf(first+3,pdf.numberOfPages)).map { i ->
            val (w,h) = pageSize(pdf.getPage(i))
            val raster = renderer.renderImage(i,min(72f/w,92f/h))
            Miniature(labels?.getOrNull(i) ?: (i+1).toString(),i,raster)
        }
        chapters to pages
    }

internal fun Desk.pagePicker(doc: Doc, physical: Int): JPanel {
    val content = column()
    val hash = doc.pdfHash ?: return content
    content.add(label("Preparing thumbnails…").pad(10,8))
    submit("Read outline",work = { pdfNavigation(store.blob(hash),physical) }) { (outline,pages) ->
        content.removeAll()
        for (chapter in outline) content.add(action(chapter.name,Mark.BOOK) { open(doc.id,page=chapter.index) }.fillRow(33))
        for (p in pages) {
            val button = action("Page ${p.label}",active=p.index==physical) { open(doc.id,page=p.index) }
            button.icon=ImageIcon(p.image)
            button.iconTextGap=15
            content.add(button.fillRow(p.image.height+16))
        }
        content.maximumSize=Dimension(Int.MAX_VALUE,content.preferredSize.height)
        content.revalidate()
        content.repaint()
    }
    return content
}

private fun glyphRange(t: TextPosition): Rectangle2D {
    val angle = Math.toRadians((t.rotation-t.dir).toDouble())
    val dx = cos(angle)*t.widthDirAdj
    val dy = sin(angle)*t.widthDirAdj
    val hx = sin(angle)*t.heightDir*1.25
    val hy = -cos(angle)*t.heightDir*1.25
    val bounds = Rectangle2D.Double(t.x.toDouble(),t.y.toDouble(),0.0,0.0)
    bounds.add(t.x+dx,t.y+dy)
    bounds.add(t.x+hx,t.y+hy)
    bounds.add(t.x+dx+hx,t.y+dy+hy)
    return bounds
}

private val lineHyphen = Regex("""(?<=\p{L})[-‐]\s*\n\s*(?=\p{L})""")
private val whitespace = Regex("""\s+""")
internal fun folded(value: String) = Normalizer.normalize(value,Normalizer.Form.NFKC)
    .replace("\u00ad","").replace(lineHyphen,"").replace(whitespace," ").trim().lowercase()

internal data class AnchoredText(val quote: String, val rects: List<Rect>, val context: String="")
private data class Word(val value: String,val positions: List<TextPosition>) {
    val left = positions.minOf { it.xDirAdj }
    val right = positions.maxOf { it.xDirAdj+it.widthDirAdj }
    val y = positions.first().yDirAdj
    val height = positions.maxOf { it.heightDir }.coerceAtLeast(1f)
}
private class Line(val first: Word) {
    val words=mutableListOf(first)
    val left get()=first.left
    val right get()=words.last().right
    val y get()=first.y
}

/** Split rows at gutters, then read columns top to bottom. Full-width headings
 * delimit bands. Direction-adjusted coordinates are only for reading order;
 * annotations use the displayed, rotated glyph coordinates. */
private fun ordered(words: List<Word>): List<Line> {
    if (words.isEmpty()) return emptyList()
    val lines=ArrayList<Line>()
    val sorted=words.sortedWith(compareBy<Word> { it.y }.thenBy { it.left })
    var i=0
    while(i<sorted.size) {
        val row=sorted[i]
        var j=i+1
        while (j<sorted.size && sorted[j].y-row.y < max(1.5f,row.height*.38f)) j++
        var line: Line?=null
        for (word in sorted.subList(i,j).sortedBy { it.left }) {
            if (line==null || word.left-line.right > max(16f,word.height*2.6f)) {
                line=Line(word); lines.add(line)
            } else line.words.add(word)
        }
        i=j
    }
    if(lines.size<4) return lines
    val left=lines.minOf { it.left }
    val width=lines.maxOf { it.right }-left
    if (width<90f) return lines
    // A real gutter needs repeated text on both sides. Ignore isolated margin labels.
    data class Gutter(val x: Float,val score: Int)
    val gutter=(10..30).map { k ->
        val x=left+width*k/40
        val a=lines.count { it.right < x-4 }
        val b=lines.count { it.left > x+4 }
        val crossing=lines.size-a-b
        Gutter(x,min(a,b)*3-crossing*2)
    }.maxBy { it.score }
    if(gutter.score < 4) return lines
    val output=ArrayList<Line>()
    val band=ArrayList<Line>()
    fun flush() {
        val a=band.filter { it.right < gutter.x }
        val b=band.filter { it.left > gutter.x }
        if (a.size>=2 && b.size>=2 && a.last().y>=b.first().y && b.last().y>=a.first().y) {
            output.addAll(a); output.addAll(b)
        } else output.addAll(band)
        band.clear()
    }
    for (line in lines) {
        if (line.left<=gutter.x && line.right>=gutter.x) { flush(); output.add(line) }
        else band.add(line)
    }
    flush()
    return output
}

private class LayoutStripper(private val consume: (Int,List<Line>)->Unit): PDFTextStripper() {
    private val words=ArrayList<Word>()
    init { sortByPosition=true }
    override fun writeString(value: String,positions: List<TextPosition>) {
        if(value.isNotBlank() && positions.isNotEmpty()) words.add(Word(value,positions.toList()))
    }
    override fun endPage(page: org.apache.pdfbox.pdmodel.PDPage) {
        consume(currentPageNo-1,ordered(words))
        words.clear()
        super.endPage(page)
    }
}

private fun List<Line>.sourceText() = joinToString("\n") { line -> line.words.joinToString(" ") { it.value } }

/** Index a normalized derivative only. The authoritative quote retains line-wrap hyphenation. */
internal fun indexPages(pdf: org.apache.pdfbox.pdmodel.PDDocument): List<String> {
    val pages=MutableList(pdf.numberOfPages) { "" }
    LayoutStripper { index,lines ->
        pages[index]=Normalizer.normalize(lines.sourceText(),Normalizer.Form.NFKC)
            .replace("\u00ad","").replace(lineHyphen,"")
    }.writeText(pdf,java.io.Writer.nullWriter())
    return pages
}

private fun glyphRect(glyphs: List<TextPosition>,w: Float,h: Float): Rect {
    val area = glyphRange(glyphs.first())
    for (i in 1 until glyphs.size) area.add(glyphRange(glyphs[i]))
    return Rect(((area.minX-1.5)/w).toFloat().coerceIn(0f,1f),
        ((area.minY-1.5)/h).toFloat().coerceIn(0f,1f),
        ((area.maxX+1.5)/w).toFloat().coerceIn(0f,1f),
        ((area.maxY+1.5)/h).toFloat().coerceIn(0f,1f))
}

private fun <T> readFlow(file: File,page: Int,block: (List<Line>,Float,Float)->T): T = Loader.loadPDF(file).use { pdf ->
    val (w,h)=pageSize(pdf.getPage(page))
    var result=emptyList<Line>()
    if (pdf.currentAccessPermission.canExtractContent()) {
        val stripper=LayoutStripper { _,lines -> result=lines }
        stripper.startPage=page+1
        stripper.endPage=page+1
        stripper.writeText(pdf,java.io.Writer.nullWriter())
    }
    block(result,w,h)
}

internal fun anchor(file: File,page: Int,rect: Rect): AnchoredText = anchor(file,page,listOf(rect))

/** One rectangle per selected line keeps a passage that starts and ends mid-line exact. */
internal fun anchor(file: File,page: Int,rects: List<Rect>): AnchoredText = readFlow(file,page) { lines,w,h ->
    val areas=rects.map { it.area(w,h) }
    val regions=mutableListOf<Rect>()
    val passage=mutableListOf<String>()
    var first=-1
    var last=-1
    lines.forEachIndexed { index,line ->
        val glyphs=mutableListOf<TextPosition>()
        val selected=mutableListOf<String>()
        for (word in line.words) {
            val hits=word.positions.filter { p ->
                val box=glyphRange(p)
                areas.any { it.contains(box.centerX,box.centerY) }
            }
            if (hits.isEmpty()) continue
            selected.add(if (hits.size==word.positions.size) word.value else hits.joinToString("") { it.unicode })
            glyphs.addAll(hits)
        }
        if (glyphs.isNotEmpty()) {
            if(first<0) first=index
            last=index
            passage.add(selected.joinToString(" "))
            regions.add(glyphRect(glyphs,w,h))
        }
    }
    val quote=passage.joinToString("\n")
    val context=if(first<0) "" else {
        val before=lines.subList(max(0,first-2),first).sourceText().takeLast(96)
        val after=lines.subList(last+1,min(lines.size,last+3)).sourceText().take(96)
        listOf(before,quote,after).filter { it.isNotEmpty() }.joinToString("\n")
    }
    AnchoredText(quote,regions.ifEmpty { rects },context)
}

/** Match across a soft line break without treating ordinary hyphenated terms as line wraps. */
internal fun locate(file: File, page: Int, query: String): List<Rect> = readFlow(file,page) { lines,w,h ->
    val needle=folded(query)
    if (needle.isEmpty()) return@readFlow emptyList()
    val ranges=mutableListOf<Pair<IntRange,Word>>()
    val content=StringBuilder()
    for (line in lines) for ((i,word) in line.words.withIndex()) {
        if (i==0 && content.length>=2 && content.last() in "-‐" &&
            content[content.length-2].isLetter() && word.value.first().isLetter()) content.setLength(content.length-1)
        else if (content.isNotEmpty()) content.append(' ')
        val start=content.length
        content.append(folded(word.value))
        ranges.add((start until content.length) to word)
    }
    val start=content.indexOf(needle)
    if(start<0) emptyList() else ranges.filter { it.first.last>=start && it.first.first<start+needle.length }
        .map { glyphRect(it.second.positions,w,h) }
}

internal fun Desk.showMatch(d: Doc, page: Int, q: String) {
    val hash = d.pdfHash ?: return
    submit("Locate passage",work = { locate(store.blob(hash),page,q) }) { rects ->
        val tab = tabs[d.id]
        if (rects.isNotEmpty() && tab != null && tab.page == page && tab.d.pdfHash==hash) {
            tab.visiblePage?.showMatch(rects)
        }
    }
}
