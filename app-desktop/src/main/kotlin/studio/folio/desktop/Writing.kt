package studio.folio.desktop

import folio.Doc
import folio.Excerpt
import folio.Source
import kotlinx.serialization.json.*
import org.commonmark.node.*
import org.commonmark.parser.Parser
import java.awt.Color
import java.awt.Font
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import javax.swing.ImageIcon
import javax.swing.text.DefaultStyledDocument
import javax.swing.text.SimpleAttributeSet
import javax.swing.text.StyleConstants as S

internal val reference = Regex("""\[([^\]\n]*)\]\((folio://(excerpt|doc|stroke)/([a-zA-Z0-9._-]+))\)""")
internal val heading = Regex("""(?m)^(#{1,6})[ \t]+(.+)$""")

internal fun Doc.resolves(e: Excerpt) =
    pdfHash != null && e.sourceId == id && e.hash == pdfHash && e.page in 0 until pages && e.rects.isNotEmpty()
internal fun Doc.attached(page: Int) = excerpts.filter { it.page == page && resolves(it) }

internal fun List<Doc>.target(uri: String): Doc? {
    val id = uri.substringAfterLast('/')
    return when (uri.substringBeforeLast('/')) {
        "folio://excerpt" -> singleOrNull { d -> !d.deleted && d.excerpts.any { it.id==id && d.resolves(it) } }
        "folio://doc" -> singleOrNull { !it.deleted && it.id==id }
        "folio://stroke" -> singleOrNull { d -> !d.deleted && d.strokes.any { it.id==id } }
        else -> null
    }
}

internal fun Doc.bibliography() = listOf(source.author,title,source.date,source.doi.ifBlank { source.url })
    .filter(String::isNotBlank).joinToString(". ")
internal fun Doc.missing() = listOf("Author" to source.author, "Year" to source.date, "Cite key" to source.citeKey)
    .filter { it.second.isBlank() }.joinToString { it.first }
internal fun Doc.citation(e: Excerpt, quote: Boolean = true): String {
    val key = source.citeKey.ifBlank { title }.replace(']',')')
    val body = if (quote && e.quote.isNotBlank()) e.quote.lines().joinToString("\n") { "> $it" } + "\n\n" else ""
    return body+"[$key, p. ${e.label.replace(']',')')}](folio://excerpt/${e.id})"
}

internal fun Doc.bibtex(): String {
    fun field(s: String) = s.replace("\\","\\textbackslash{}").replace("{","\\{").replace("}","\\}")
    val fields = mapOf("title" to title, "author" to source.author, "year" to source.date, "doi" to source.doi, "url" to source.url)
    val key = source.citeKey.ifBlank { id }.replace(Regex("[^a-zA-Z0-9_.:-]"),"_")
    return "@misc{$key,\n"+fields.filterValues { it.isNotBlank() }.entries.joinToString(",\n") {
        "  ${it.key} = {${field(it.value)}}"
    }+"\n}\n"
}
internal fun Doc.csl(): JsonObject = buildJsonObject {
    put("id",source.citeKey.ifBlank { id })
    put("type","document")
    put("title",title)
    if (source.author.isNotBlank()) putJsonArray("author") { addJsonObject { put("literal",source.author) } }
    if (source.date.isNotBlank()) putJsonObject("issued") {
        val year = source.date.toIntOrNull()
        if (year != null) putJsonArray("date-parts") { addJsonArray { add(year) } } else put("raw",source.date)
    }
    if (source.doi.isNotBlank()) put("DOI",source.doi)
    if (source.url.isNotBlank()) put("URL",source.url)
}

/** Imports one record into the editable metadata form for review. */
internal fun metadata(input: String): Pair<String,Source> {
    if (input.trimStart().startsWith('@')) {
        val key = Regex("""@\w+\s*\{\s*([^,]+),""").find(input)?.groupValues?.get(1)?.trim() ?: error("Missing cite key")
        fun field(name: String) = Regex("""(?i)\b$name\s*=\s*(?:\{([^}]*)}|"([^"]*)"|([0-9]+))""")
            .find(input)?.groupValues?.drop(1)?.joinToString("")?.trim().orEmpty()
        return field("title") to Source(field("author"),field("year"),field("doi"),field("url"),key)
    }
    val data = Json.parseToJsonElement(input)
    val item = (if (data is JsonArray) data.first() else data).jsonObject
    fun value(key: String) = item[key]?.jsonPrimitive?.contentOrNull.orEmpty()
    val authors = item["author"]?.jsonArray?.joinToString(" and ") { a ->
        val person = a.jsonObject
        person["literal"]?.jsonPrimitive?.content ?: listOfNotNull(person["given"],person["family"])
            .joinToString(" ") { it.jsonPrimitive.content }
    }.orEmpty()
    val date = item["issued"]?.jsonObject?.let { issued ->
        issued["raw"]?.jsonPrimitive?.content ?: issued["date-parts"]?.jsonArray?.firstOrNull()?.jsonArray
            ?.joinToString("-") { it.jsonPrimitive.content }
    }.orEmpty()
    return value("title") to Source(authors,date,value("DOI"),value("URL"),value("id"))
}

private fun figure(d: Doc, id: String) = d.strokes.firstOrNull { it.id == id }?.let { anchor ->
    val page = paths(d.strokes.filter { it.page == anchor.page })
    val area = page.map { it.shape.bounds2D }.reduce { a,b -> a.createUnion(b) }
    if (area.isEmpty) return@let null
    val pad = 16f
    val w = area.width.toFloat()+pad*2
    val h = area.height.toFloat()+pad*2
    val rect = folio.Rect((area.x.toFloat()-pad)/PAGE_WIDTH, (area.y.toFloat()-pad)/1024,
        (area.maxX.toFloat()+pad)/PAGE_WIDTH, (area.maxY.toFloat()+pad)/1024)
    Page(1024f,"",null,page).raster(emptyList(),rect,minOf(1024.0/w,640.0/h))
}

/** Pure CommonMark tree walk. No HTML engine, file lookups or remote image requests. */
internal fun preview(text: String, docs: List<Doc>, size: Int, widthLimit: Int=560): DefaultStyledDocument {
    val out = DefaultStyledDocument()
    val parser = Parser.builder().build()
    val rich = RichText(text,out,size,widthLimit)
    val base = SimpleAttributeSet().apply {
        S.setFontFamily(this,"Serif")
        S.setFontSize(this,size)
        S.setForeground(this,Design.ink)
        S.setLineSpacing(this,.28f)
        S.setSpaceBelow(this,14f)
    }
    fun append(s: String, attrs: SimpleAttributeSet) { out.insertString(out.length,s,attrs) }
    fun walk(n: Node, style: SimpleAttributeSet, depth: Int = 0) {
        if (depth > 120) { append("…",style); return }
        val attrs = SimpleAttributeSet(style)
        when (n) {
            is Heading -> {
                attrs.addAttribute("heading",n.level)
                S.setBold(attrs,true)
                S.setFontSize(attrs,size+maxOf(2,17-4*n.level))
            }
            is Emphasis -> S.setItalic(attrs,true)
            is StrongEmphasis -> S.setBold(attrs,true)
            is BlockQuote -> { S.setForeground(attrs,Design.accent); S.setItalic(attrs,true); append("│  ",attrs) }
            is Link -> {
                S.setForeground(attrs,if (!n.destination.startsWith("folio:") || docs.target(n.destination)!=null) Design.accent else Design.ochre)
                S.setUnderline(attrs,true)
                attrs.addAttribute("folio",n.destination)
                if (n.destination.startsWith("folio://stroke/")) {
                    val d = docs.target(n.destination)
                    if (d != null) figure(d,n.destination.substringAfterLast('/'))?.let { pic ->
                        val icon = SimpleAttributeSet(attrs)
                        S.setIcon(icon,ImageIcon(pic.getScaledInstance(maxOf(1,pic.width/2),-1,java.awt.Image.SCALE_SMOOTH)))
                        append("\n",attrs); append(" ",icon); append("\n",attrs)
                    }
                }
            }
            is ListItem -> {
                val list = n.parent
                val marker = if (list is OrderedList) {
                    val position = generateSequence(n.previous) { it.previous }.count()
                    "${(list.markerStartNumber ?: 1)+position}.  "
                } else "•   "
                val initial = n.firstChild?.firstChild as? Text
                if (initial == null || !rich.isTask(initial.literal)) append(marker,attrs)
            }
            is Text -> rich.append(n.literal,attrs)
            is SoftLineBreak -> append(" ",attrs)
            is HardLineBreak -> append("\n",attrs)
            is HtmlBlock -> append(n.literal,attrs)
            is HtmlInline -> append(n.literal,attrs)
            is ThematicBreak -> append("─────────────\n",attrs)
            is Code, is IndentedCodeBlock, is FencedCodeBlock -> {
                S.setFontFamily(attrs,"Monospaced"); S.setFontSize(attrs,size-2)
                S.setBackground(attrs,Design.desk)
                append(when (n) {
                    is Code -> n.literal
                    is IndentedCodeBlock -> n.literal
                    else -> (n as FencedCodeBlock).literal
                },attrs)
            }
        }
        var child = n.firstChild
        while (child != null) { walk(child,attrs,depth+1); child = child.next }
        if (n is Heading || n is Paragraph) append("\n",attrs)
    }
    walk(parser.parse(rich.markdown),base)
    rich.finish(base)
    return out
}

internal fun referenced(text: String, docs: List<Doc>) =
    reference.findAll(text).mapNotNull { docs.target(it.groupValues[2]) }.distinctBy { it.id }.toList()

/** One folder-less ZIP. Archive entry names are opaque ordinals, never user input. */
internal fun draftBundle(d: Doc, docs: List<Doc>, blob: (String) -> File, out: OutputStream) {
    val targets = referenced(d.text,docs)
    val sources = targets.filter { it.pdfHash != null }
    ZipOutputStream(out).use { zip ->
        fun entry(name: String, content: String) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(content.toByteArray())
            zip.closeEntry()
        }
        val figures = hashMapOf<String,String>()
        val anchors = linkedMapOf<String,JsonObject>()
        val body = reference.replace(d.text) { m ->
            val (label,uri,kind,id) = m.destructured
            val target = docs.target(uri) ?: return@replace m.value
            val number = targets.indexOf(target)+1
            when (kind) {
                "excerpt" -> {
                    val e = target.excerpts.first { it.id == id }
                    if (!target.resolves(e)) return@replace m.value
                    anchors[e.id]=buildJsonObject {
                        put("id",e.id)
                        put("sourceId",e.sourceId)
                        put("asset","assets/$number.pdf")
                        put("sha256",e.hash)
                        put("pageIndex",e.page)
                        put("pageLabel",e.label)
                        putJsonArray("rectangles") {
                            e.rects.forEach { r ->
                                addJsonArray { add(r.left); add(r.top); add(r.right); add(r.bottom) }
                            }
                        }
                    }
                    "[$label](assets/$number.pdf#page=${e.page+1})"
                }
                "stroke" -> {
                    val name = figures.getOrPut(uri) {
                        val image = figure(target,id) ?: return@replace m.value
                        val name = "assets/figure-${figures.size+1}.png"
                        zip.putNextEntry(ZipEntry(name))
                        ImageIO.write(image,"png",zip)
                        zip.closeEntry()
                        name
                    }
                    "![$label]($name)"
                }
                else -> if (target.pdfHash != null) "[$label](assets/$number.pdf)" else "[$label](assets/$number.md)"
            }
        }
        targets.forEachIndexed { i,t ->
            val hash = t.pdfHash
            if (hash != null) {
                zip.putNextEntry(ZipEntry("assets/${i+1}.pdf"))
                blob(hash).inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            } else entry("assets/${i+1}.md",t.text)
        }
        entry("draft.md",body+if (sources.isEmpty()) "" else "\n\n## References\n\n"+sources.joinToString("\n\n") { it.bibliography() })
        entry("anchors.json",buildJsonObject {
            put("version",1)
            put("coordinates","Normalized displayed crop, top left, [left,top,right,bottom], zero-based physical page")
            put("citations",JsonArray(anchors.values.toList()))
        }.toString())
        entry("references.bib",sources.joinToString("\n") { it.bibtex() })
        entry("references.json",JsonArray(sources.map { it.csl() }).toString())
    }
}
