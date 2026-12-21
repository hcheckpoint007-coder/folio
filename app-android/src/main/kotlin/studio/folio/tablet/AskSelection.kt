package studio.folio.tablet

import androidx.core.content.edit
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.core.widget.doAfterTextChanged
import folio.*
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.*

/** Only draw paths named by the selection. Never crop a screenshot of the editor. */
internal fun inkPayload(ink:List<Stroke>, pdf:File?=null):Bitmap {
    require(ink.isNotEmpty() && ink.all { it.page==ink.first().page })
    if(pdf==null) return ink.raster()
    val box=ink.extent()
    val image=ink.raster(box)
    pdf.openPaper().use { paper ->
        paper.openPage(ink.first().page).use { page ->
            val ratio=min(3f,2048f/max(box.width(),box.height()))
            val matrix=Matrix().apply {
                setScale(ratio*PAGE_WIDTH/page.width,ratio*PAGE_WIDTH/page.width)
                postTranslate(-box.left*ratio,-box.top*ratio)
            }
            page.render(image,null,matrix,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            val canvas=Canvas(image)
            canvas.scale(ratio,ratio)
            canvas.translate(-box.left,-box.top)
            val paint=Paint(Paint.ANTI_ALIAS_FLAG)
            val path=Path()
            ink.sortedWith(compareBy(Stroke::order,Stroke::id)).forEach { trace(canvas,it,paint,path) }
        }
    }
    return image
}

/** The answer needs more room than one page or group allows. */
internal class AnswerTooLong:Exception()
/** The answer would fit, but existing ink leaves no clear space for it. */
internal class NoRoom:Exception()

/** A local, reversible group of ordinary vector lines, searchable through their transcripts. */
internal fun Doc.marginAnswer(ink:List<Stroke>,answer:String,height:Float,title:String?="AI · Generated"):Doc {
    val anchor=ink.extent()
    val at=ink.first().page
    val width=245f
    val gap=10f
    val edge=6f
    val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize=11f }
    val infinite=kind==Kind.CANVAS
    // Three columns span the page.
    val most=if(infinite) 600 else 3*((height-2*edge-8f)/15f).toInt()
    val lines=listOfNotNull(title).toMutableList()
    for(line in answer.trim().lines()) {
        var i=0
        if(line.isEmpty()) lines.add("")
        while(i<line.length) {
            val end=i+paint.breakText(line,i,line.length,true,width,null).coerceAtLeast(1)
            val split=if(end<line.length) line.lastIndexOf(' ',end).takeIf { it>i } ?: end else end
            lines.add(line.substring(i,split))
            i=if(line.getOrNull(split)==' ') split+1 else split
            if(lines.size>most) throw AnswerTooLong()
        }
    }
    val around=strokes.asSequence().filter { it.page==at }.map { it.bounds() }.toList()
    // Stay in one column beside the selection when possible, then spread out.
    fun place(columns:Int):Triple<Float,Float,Int>? {
        val rows=ceil(lines.size/columns.toFloat()).toInt()
        // A few lines split across the page would be hard to read in order.
        if(columns>1 && rows<8) return null
        val wide=columns*width+(columns-1)*gap
        val tall=rows*15f+8f
        if(!infinite && (tall>height-2*edge || wide>PAGE_WIDTH-2*edge)) return null
        if(infinite && rows>80 && columns<8) return null
        val left=anchor.left.coerceIn(edge,max(edge,PAGE_WIDTH-wide-edge))
        val locations=sequence {
            yield(anchor.right+gap to anchor.top)
            yield(anchor.left-wide-gap to anchor.top)
            yield(left to anchor.bottom+gap)
            yield(left to anchor.top-tall-gap)
            if(infinite) yield((around.maxOf {it.right}+16f) to anchor.top)
            else for(y in 0..height.toInt() step 24) for(x in 0..(PAGE_WIDTH-wide-2*edge).toInt() step 42) yield(x+edge to y+edge)
        }
        return locations.firstOrNull { (l,t) ->
            val space=RectF(l,t,l+wide,t+tall)
            (infinite || l>=0 && t>=0 && space.right<=PAGE_WIDTH && space.bottom<=height) &&
                around.none { RectF.intersects(space,it) }
        }?.let { Triple(it.first,it.second,rows) }
    }
    val (left,top,rows)=(1..(if(infinite) 8 else 3)).firstNotNullOfOrNull(::place) ?: throw NoRoom()
    val group=uid()
    var order=strokes.maxOfOrNull {it.order} ?: 0L
    val added=lines.mapIndexedNotNull { index,line ->
        if(line.isBlank()) return@mapIndexedNotNull null
        val x=left+(index/rows)*(width+gap)
        val baseline=top+12f+15f*(index%rows)
        setInType(line,x,baseline,11f,at,++order,0xff205898.toInt(),group)
    }
    require(added.size+strokes.size<=200000)
    return copy(strokes=strokes+added)
}

/** Ready questions. The whole instruction is shown before it is sent, and can be changed. */
internal val AI_ACTIONS=listOf(
    "Explain" to "Explain",
    "Summarize" to "Summarize this in a few clear points. Use only what is here, and say so if something is unclear.",
    "Key points" to "List the most important points and terms, each with one short sentence.",
    "Flashcards" to "Make study flashcards from this. Write each as \"Q:\" and \"A:\" on separate lines. Use only what is here.",
    "Quiz me" to "Write five questions that test whether I understood this, from easy to hard. Put the answers at the end.",
    "To-do list" to "Find every task, deadline and open question in this and list them as to-dos. Do not invent any.",
    "Improve writing" to "Rewrite this so it is clear and correct. Keep the meaning, then list what you changed.",
    "Find problems" to "Read this critically. List claims without support, mistakes and gaps, most important first.",
    "Translate to English" to "Translate this into natural English.",
    "Translate to Telugu" to "Translate this into natural Telugu.",
    "Check my work" to "Check my work",
    "Give a hint" to "Give a hint",
    "Transcribe" to "Transcribe",
    "Convert to LaTeX" to "Convert to LaTeX",
    "Custom question" to "")

/** With nothing selected: choose how much of the note or paper to ask about. Nothing is sent by choosing. */
internal fun MainActivity.askAbout() {
    flush()
    val source=doc
    if(source.localOnly || source.deleted) { notice("This note stays on this tablet.");return }
    val here=source.strokes.filter { it.page==page }
    val typed=source.pageText.getOrNull(page).orEmpty()
    fun written(at:Int?) = source.strokes.filter { (at==null || it.page==at) && it.transcript.isNotBlank() }
        .sortedWith(compareBy(Stroke::page,Stroke::order)).map { it.transcript }.distinct().joinToString("\n")
    val all=(listOf(source.text)+source.pageText.mapIndexed { i,t -> if(t.isBlank()) "" else "Page ${i+1}\n$t" }+written(null))
        .filter { it.isNotBlank() }.joinToString("\n\n")
    val whole=if(source.kind==Kind.PDF) "paper" else if(source.kind==Kind.DRAFT) "draft" else "note"
    val ways=mutableListOf<Pair<String,()->Unit>>()
    if(here.isNotEmpty()) ways.add("The handwriting on this page" to { askSelection(here) })
    if(typed.isNotBlank()) ways.add("The text of page ${page+1}" to { askSelection(text=typed) })
    if(all.isNotBlank()) ways.add("The whole $whole" to {
        if(all.length>AI_TEXT) notice("This $whole is long. Only its first part fits in one question.")
        askSelection(text=all.take(AI_TEXT))
    })
    if(!textMode) ways.add("Something I circle" to { chooseMode(Mode.LASSO);notice("Circle the handwriting, then tap Ask AI.") })
    if(ways.isEmpty()) { notice("Write something first, then ask about it.");return }
    if(ways.size==1 && all.isBlank()) ways.single().second() else choices("Ask Folio about",ways)
}
/** Room for the selected text in one question. The rest is kept for a conversation about it. */
private const val AI_TEXT=32_000
private const val AI_TALK=14_000

/** What the person said a selection is, where Folio could not tell. It ends with the selection. */
internal fun MainActivity.kindSaid(ids: Set<String>): folio.answer.Selected? = selectionKindHeld[this]?.takeIf { it.first == ids }?.second
/** Kept with the strokes it was said of: another selection is judged afresh. */
internal fun MainActivity.sayKind(ids: Set<String>, kind: folio.answer.Selected?) { if (kind == null) selectionKindHeld.remove(this) else selectionKindHeld[this] = ids to kind }
private val selectionKindHeld = java.util.WeakHashMap<MainActivity, Pair<Set<String>, folio.answer.Selected>>()

/** Asks about the selection beside the page. Nothing is sent by opening this, and the selection never grows by itself. */
internal fun MainActivity.askSelection(ink:List<Stroke> = emptyList(),text:String="",end:Int?=null,ask:String="Explain",depth:folio.answer.Depth=folio.answer.Depth.QUICK) {
    flush()
    val source=doc
    if(source.deleted) { notice("This note is in the Trash. Restore it first.");return }
    if(ink.isEmpty() && text.isBlank()) { notice("Select handwriting with the lasso or highlight some text first.");return }
    val at=ink.firstOrNull()?.page ?: page
    clearSelection()
    saved { showEvidence { lens.begin(Subject(doc,at,ink,text,end),ask,depth = depth) } }
}
