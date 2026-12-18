package studio.folio.desktop

import folio.Doc
import folio.Stroke
import folio.Tool
import folio.ink.HandwritingLines
import folio.ink.PersonalInk
import java.awt.Color
import java.awt.image.BufferedImage
import javax.swing.*
import kotlin.math.*

/** Rasterize only selected pen paths. A PDF background, adjacent text and
 * highlights must never enter the ink recognizer. */
internal fun handwritingImage(strokes: List<Stroke>): BufferedImage {
    val shapes = paths(strokes.filter { it.tool != Tool.HIGHLIGHTER })
    require(shapes.isNotEmpty())
    val bounds = shapes.map { it.shape.bounds2D }.reduce { a,b -> a.createUnion(b) }
    val scale = minOf(2048.0 / max(1.0,bounds.width),1024.0 / max(1.0,bounds.height),8.0)
    val image = BufferedImage(ceil(bounds.width*scale).toInt()+64,ceil(bounds.height*scale).toInt()+64,BufferedImage.TYPE_INT_RGB)
    val raw = image.createGraphics()
    val g = quality(raw)
    raw.dispose()
    try {
        g.color=Color.WHITE
        g.fillRect(0,0,image.width,image.height)
        g.color=Color.BLACK
        g.translate(32,32)
        g.scale(scale,scale)
        g.translate(-bounds.x,-bounds.y)
        shapes.forEach { g.fill(it.shape) }
    } finally { g.dispose() }
    // Supersample fine nib contours, then reduce a line to a consistent x-height.
    // Very tall character crops can be misidentified as several text regions.
    if (image.height <= 272) return image
    val normalized=BufferedImage((image.width*272.0/image.height).roundToInt().coerceAtLeast(1),
        272,BufferedImage.TYPE_INT_RGB)
    val target=normalized.createGraphics()
    try {
        target.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        target.drawImage(image,0,0,normalized.width,normalized.height,null)
    } finally { target.dispose() }
    return normalized
}

// Keep lines in page order even when the writer returned to add a line above.
// Fall back to the full crop if any line would otherwise disappear.
internal fun readHandwriting(strokes: List<Stroke>): String {
    val lines = HandwritingLines.split(strokes)
    if (lines.size > 1) {
        val words = lines.map { recognize(handwritingImage(it)).trim() }
        if (words.none { it.isBlank() }) return words.joinToString("\n")
    }
    return recognize(handwritingImage(strokes)).trim()
}

internal fun Doc.transcribed(selection: List<Stroke>, text: String): Doc {
    require(selection.isNotEmpty() && !deleted)
    val byId = selection.associateBy { it.id }
    require(strokes.count { it.id in byId && it == byId[it.id] } == selection.size)
    return copy(strokes=strokes.map {
        when (it.id) {
            selection.first().id -> it.copy(transcript=text)
            in byId -> if (it.transcript.isEmpty()) it else it.copy(transcript="")
            else -> it
        }
    })
}

internal fun Desk.inkTranscript(source: Doc, picked: List<Stroke>, automatic: Boolean) {
    val strokes = picked.filter { it.tool != Tool.HIGHLIGHTER }
    if (strokes.isEmpty()) return alert("Select handwriting first.")
    val existing = strokes.map { it.transcript }.filter { it.isNotBlank() }.distinct().joinToString(" ")
    fun review(vision: String, learned: List<String>) {
        if (docs[source.id]?.strokes !== source.strokes) return alert("The ink changed. Select it again.")
        val value = JTextArea(existing.ifBlank { learned.firstOrNull() ?: vision },6,36).apply {
            font = Design.serif(18)
            lineWrap = true
            wrapStyleWord = true
            accessibleContext.accessibleName="Reviewed transcription"
        }
        val panel = JPanel().apply {
            layout = BoxLayout(this,BoxLayout.Y_AXIS)
            add(JLabel(if (automatic && vision.isBlank()) "No Vision result. Check the handwriting and enter any missing text."
                else "Review the text before indexing. Original strokes stay editable."))
            add(JScrollPane(value))
            fun alternative(title: String, text: String) {
                if (text.isNotBlank()) add(JButton(title+" · "+text.take(44)).apply {
                    accessibleContext.accessibleName="Use $title suggestion, $text"
                    addActionListener { value.text=text; value.requestFocusInWindow() }
                })
            }
            if (automatic) alternative("Apple Vision",vision)
            learned.forEach { alternative("Similar word",it) }
            alternative("Original",existing)
        }
        if (!confirm("Review ink transcript",panel)) return
        flush()
        val latest = docs[source.id]
        if (latest == null || latest.deleted || latest.strokes !== source.strokes)
            return alert("The handwriting changed. Select the ink again.")
        change(latest.transcribed(strokes,value.text))
        rebuild()
    }
    if (!automatic) return review("", emptyList())
    submit("Recognize selected ink",work={
        val alternatives = PersonalInk.suggest(source,strokes)
        val result = try { readHandwriting(strokes) } catch (_: Exception) { "" }
        result to alternatives
    }) { (text,words) -> review(text,words) }
}
