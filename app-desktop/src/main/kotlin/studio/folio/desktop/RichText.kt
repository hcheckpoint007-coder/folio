package studio.folio.desktop

import javax.swing.text.DefaultStyledDocument
import javax.swing.text.IconView
import javax.swing.text.StyledEditorKit
import javax.swing.text.View
import javax.swing.text.ViewFactory
import javax.swing.text.SimpleAttributeSet
import javax.swing.text.TabSet
import javax.swing.text.TabStop
import javax.swing.text.StyleConstants as S

/** Use the formula's measured baseline instead of aligning the bottom of a fraction to text. */
internal fun readingPane() = ReadingSurface().apply {
    editorKit = object : StyledEditorKit() {
        override fun getViewFactory(): ViewFactory {
            val ordinary=super.getViewFactory()
            return ViewFactory { element ->
                val formula=S.getIcon(element.attributes) as? FormulaIcon
                if (formula==null) ordinary.create(element)
                else object : IconView(element) {
                    override fun getAlignment(axis: Int) =
                        if(axis==View.Y_AXIS) formula.baseline else super.getAlignment(axis)
                }
            }
        }
    }
}

private val noteDefinition = Regex("""^ {0,3}\[\^([\w.-]{1,60})]:\s+(.+)$""")
private val taskPrefix = Regex("""^( {0,3}(?:[-+*]|\d+[.)])\s+)\[([ xX])]\s+""")
private val captionLine = Regex("""(?i)^(?:fig(?:ure)?\.?|table|plate)\s+\d+[A-Za-z]?[.:\s].*""")
private val delimiter = Regex(""":?-{3,}:?""")
private val cellBoundary = Regex("""(?<!\\)\|""")
private val inlineSyntax = Regex("""(?<!\\)(?:\$\$([^\n$]{1,1024})\$\$|\$([^\s$\n](?:[^\n$]{0,1022}[^\s$\n])?)\$|\[\^([\w.-]{1,60})])""")
private val fenceStart = Regex("""^ {0,3}(\x60{3,}|~{3,})""")

private fun columns(line: String): List<String> {
    val content = line.trim().removePrefix("|").removeSuffix("|")
    return content.split(cellBoundary).map { it.trim().replace("\\|","|") }
}

private sealed interface Special {
    class Equation(val raw: String,val value: String,val display: Boolean): Special
    class Table(val rows: List<List<String>>,val layout: List<String>): Special
    class Task(val offset: Int,val checked: Boolean): Special
    class Footnote(val id: String): Special
    class Caption(val text: String): Special
}

/** Replace extensions with opaque tokens for the CommonMark pass. The source Document is untouched. */
internal class RichText(private val original: String, private val out: DefaultStyledDocument, private val size: Int, private val widthLimit: Int) {
    private var marker = "\ue411"
    private val specials = mutableListOf<Special>()
    private val definitions = linkedMapOf<String,String>()
    private val calls = linkedSetOf<String>()
    private val paragraphStyles = mutableListOf<Pair<Int,SimpleAttributeSet>>()
    private val token: Regex
    val markdown: String

    init {
        while (marker in original) marker+=marker
        token=Regex(marker+"""(\d+)\ue412""")
        markdown=prepare()
    }

    private fun placeholder(value: Special): String {
        specials.add(value)
        return marker+specials.lastIndex+"\ue412"
    }

    private fun inline(text: String): String {
        if ('$' !in text && "[^" !in text) return text
        val plain = StringBuilder()
        var offset=0
        fun part(value: String) {
            plain.append(inlineSyntax.replace(value) { match ->
                val (display,formula,note)=match.destructured
                if (note.isNotEmpty()) placeholder(Special.Footnote(note))
                else placeholder(Special.Equation(match.value,display.ifEmpty { formula },display.isNotEmpty()))
            })
        }
        // Backtick spans have precedence over formula and footnote recognition.
        while (offset<text.length) {
            val start=text.indexOf(96.toChar(),offset)
            if (start<0) { part(text.substring(offset)); break }
            part(text.substring(offset,start))
            var end=start+1
            while (end<text.length && text[end].code==96) end++
            val close=text.indexOf(text.substring(start,end),end)
            if (close<0) { plain.append(text.substring(start)); break }
            offset=close+(end-start)
            plain.append(text.substring(start,offset))
        }
        return plain.toString()
    }

    private fun prepare(): String {
        val lines=original.split('\n')
        val starts=IntArray(lines.size)
        for (i in 1 until lines.size) starts[i]=starts[i-1]+lines[i-1].length+1
        var i=0
        var fence: String?=null
        val result=mutableListOf<String>()
        while (i<lines.size) {
            val current=i
            val line=lines[i++]
            val trimmed=line.trim()
            if (fence!=null) {
                if (trimmed.startsWith(fence) && trimmed.all { it==trimmed.first() }) fence=null
                result.add(line)
                continue
            }
            fence=fenceStart.find(line)?.groupValues?.get(1)
            if (fence!=null || line.startsWith("    ") || line.startsWith('\t')) {
                result.add(line); continue
            }
            val note=noteDefinition.matchEntire(line)
            if (note!=null) {
                val id=note.groupValues[1]
                val text=StringBuilder(note.groupValues[2])
                while(i<lines.size && lines[i].startsWith("    ")) text.append(" ").append(lines[i++].trim())
                definitions[id]=inline(text.toString())
                result.add("")
                continue
            }
            if (trimmed=="$$" && i<lines.size) {
                val close=(i until minOf(lines.size,i+80)).find { lines[it].trim()=="$$" }
                if (close!=null) {
                    val raw=lines.subList(current,close+1).joinToString("\n")
                    val value=lines.subList(i,close).joinToString(" ")
                    result.add("")
                    result.add(placeholder(Special.Equation(raw,value,true)))
                    result.add("")
                    i=close+1
                    continue
                }
            }
            if ('|' in line && i<lines.size && '|' in lines[i]) {
                val layout=columns(lines[i])
                val headings=columns(line)
                if (layout.size in 2..12 && headings.size==layout.size && layout.all(delimiter::matches)) {
                    val rows=mutableListOf(headings.map(::inline))
                    i++
                    while (i<lines.size && '|' in lines[i]) {
                        val cells=columns(lines[i])
                        if(cells.size != layout.size) break
                        rows.add(cells.map(::inline)); i++
                    }
                    result.add("")
                    result.add(placeholder(Special.Table(rows,layout)))
                    result.add("")
                    continue
                }
            }
            val task=taskPrefix.find(line)
            if (task!=null) {
                val value=task.groupValues[2]
                val index=starts[current]+task.groups[2]!!.range.first
                val ref=placeholder(Special.Task(index,value!=" "))
                result.add(task.groupValues[1]+ref+" "+inline(line.substring(task.value.length)))
                continue
            }
            if (captionLine.matches(trimmed) || line.startsWith(": ")) {
                result.add("")
                result.add(placeholder(Special.Caption(inline(trimmed.removePrefix(": ")))))
                result.add("")
                continue
            }
            result.add(inline(line))
        }
        return result.joinToString("\n")
    }

    private fun emit(text: String, attrs: SimpleAttributeSet) { out.insertString(out.length,text,attrs) }
    private fun paragraph(block: (SimpleAttributeSet)->Unit) {
        val style=SimpleAttributeSet()
        block(style)
        paragraphStyles.add(out.length to style)
    }
    fun isTask(text: String): Boolean {
        val match=token.find(text) ?: return false
        return match.range.first==0 && specials.getOrNull(match.groupValues[1].toInt()) is Special.Task
    }
    fun append(text: String, attrs: SimpleAttributeSet) {
        var start=0
        for (m in token.findAll(text)) {
            emit(text.substring(start,m.range.first),attrs)
            val attr=SimpleAttributeSet(attrs)
            val index=m.groupValues[1].toIntOrNull() ?: -1
            when (val special=specials.getOrNull(index)) {
                null -> emit(m.value,attr)
                is Special.Equation -> {
                    val icon=mathIcon(special.value,size,special.display,widthLimit-12)
                    if (icon==null) emit(special.raw,attr)
                    else {
                        if (special.display) paragraph { S.setAlignment(it,S.ALIGN_CENTER) }
                        attr.addAttribute("formula",special.value)
                        S.setIcon(attr,icon)
                        emit("\ufffc",attr)
                    }
                }
                is Special.Task -> {
                    attr.addAttribute("task",special.offset)
                    S.setForeground(attr,Design.accent)
                    S.setFontFamily(attr,"Dialog")
                    emit(if (special.checked) "☑" else "☐",attr)
                }
                is Special.Footnote -> {
                    val id=special.id
                    if (id !in definitions) emit("[^$id]",attr)
                    else {
                        if(calls.add(id)) out.putProperty("note-back:$id",out.length)
                        attr.addAttribute("jump","note:$id")
                        S.setForeground(attr,Design.accent); S.setSuperscript(attr,true)
                        emit((calls.indexOf(id)+1).toString(),attr)
                    }
                }
                is Special.Caption -> {
                    S.setItalic(attr,true); S.setFontSize(attr,maxOf(12,size-2))
                    S.setForeground(attr,Design.sub)
                    paragraph { S.setAlignment(it,S.ALIGN_CENTER) }
                    append(special.text,attr)
                }
                is Special.Table -> table(special,attr)
            }
            start=m.range.last+1
        }
        emit(text.substring(start),attrs)
    }

    private fun table(table: Special.Table, base: SimpleAttributeSet) {
        val width=minOf(widthLimit.toFloat(),size*31f)
        val count=table.layout.size
        val widths=List(count) { i -> table.rows.maxOf { it[i].length }.coerceIn(4,32)+2f }
        val total=widths.sum()
        // Large text and narrow split panes need a reading order without tab
        // stop overflow. Repeat each header with its value in a wrapping row.
        if (table.rows.size>1 && total*(size-2)*.55f>width) {
            val title=SimpleAttributeSet(base).apply {
                S.setBold(this,true)
                S.setForeground(this,Design.accent)
            }
            table.rows.drop(1).forEachIndexed { index,row ->
                if (index>0) emit("\n\n",base)
                row.forEachIndexed { column,value ->
                    if (column>0) emit("\n",base)
                    append(table.rows.first()[column],title)
                    emit("   ",base)
                    append(value,base)
                }
            }
            return
        }
        val stops=TabSet(Array(count) { i ->
            val spec=table.layout[i]
            val left=widths.take(i).sum()*width/total
            val span=widths[i]*width/total
            val align=when {
                spec.startsWith(':') && spec.endsWith(':') -> TabStop.ALIGN_CENTER
                spec.endsWith(':') -> TabStop.ALIGN_RIGHT
                else -> TabStop.ALIGN_LEFT
            }
            val offset=when(align) { TabStop.ALIGN_CENTER -> span/2; TabStop.ALIGN_RIGHT -> span-4; else -> 4f }
            TabStop(left+offset,align,TabStop.LEAD_NONE)
        })
        table.rows.forEachIndexed { index,row ->
            if (index>0) emit("\n",base)
            val style=SimpleAttributeSet(base)
            S.setFontSize(style,maxOf(12,size-2))
            if(index==0) { S.setBold(style,true); S.setForeground(style,Design.accent) }
            if(index%2==0) S.setBackground(style,Design.desk)
            paragraph { S.setTabSet(it,stops); S.setSpaceBelow(it,6f); S.setLineSpacing(it,.15f) }
            row.forEach { cell -> emit("\t",style); append(cell,style) }
        }
    }

    fun finish(base: SimpleAttributeSet) {
        if (definitions.isNotEmpty()) {
            val section=SimpleAttributeSet(base)
            S.setBold(section,true); S.setForeground(section,Design.accent)
            emit("\nNotes\n",section)
            val order=(calls+definitions.keys).toList()
            for ((i,id) in order.withIndex()) {
                val body=SimpleAttributeSet(base)
                S.setFontSize(body,maxOf(12,size-2))
                val marker=SimpleAttributeSet(body)
                S.setForeground(marker,Design.accent)
                if(id in calls) marker.addAttribute("jump","note-back:$id")
                out.putProperty("note:$id",out.length)
                emit("${i+1}.  ",marker)
                append(definitions.getValue(id),body)
                emit("\n",body)
            }
        }
        out.setParagraphAttributes(0,out.length,base,false)
        for ((offset,style) in paragraphStyles) out.setParagraphAttributes(offset,1,style,false)
    }
}
