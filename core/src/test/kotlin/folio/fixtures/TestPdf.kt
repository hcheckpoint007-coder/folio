package folio.fixtures

/**
 * A small PDF 1.4 writer for test papers. Output depends only on its input, so every run makes the same
 * bytes and the same content hash. Text is ASCII in the standard Helvetica and Times fonts, which are
 * named and not embedded. Supports page rotation, printed page labels and an image-only page, which is
 * what a scanned page looks like to a reader: pixels and no text layer.
 */
internal object TestPdf {
    const val WIDTH = 576
    const val HEIGHT = 768

    /** One line of text. `top` is the baseline's distance from the top of the page, in points. */
    data class Line(val top: Int, val text: String, val size: Int = 13, val left: Int = 60, val serif: Boolean = true)

    /** An 8-bit grey picture drawn over the whole page. */
    class Raster(val width: Int, val height: Int, val grey: ByteArray) {
        init { require(grey.size == width * height) }
    }

    class Page(val lines: List<Line> = emptyList(), val rotate: Int = 0, val raster: Raster? = null) {
        init { require(rotate % 90 == 0) }
    }

    /** A printed page label range, as in the PDF /PageLabels number tree: from page index, style, first number. */
    data class Labels(val from: Int, val style: String, val start: Int = 1)

    fun bytes(pages: List<Page>, labels: List<Labels> = emptyList()): ByteArray {
        require(pages.isNotEmpty())
        val objects = mutableListOf<String>()
        fun add(body: String): Int { objects.add(body); return objects.size }
        val catalog = add("") // filled in below, once the page tree number is known
        val tree = add("")
        val serif = add("<< /Type /Font /Subtype /Type1 /BaseFont /Times-Roman >>")
        val sans = add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
        val kids = pages.map { page ->
            val content = buildString {
                page.raster?.let { r ->
                    append("q $WIDTH 0 0 $HEIGHT 0 0 cm\n")
                    append("BI /W ${r.width} /H ${r.height} /BPC 8 /CS /G /F /AHx ID\n")
                    r.grey.forEachIndexed { i, b ->
                        append("%02x".format(b.toInt() and 0xff))
                        if (i % 64 == 63) append('\n')
                    }
                    append(">\nEI Q\n")
                }
                for (line in page.lines) {
                    append("BT /${if (line.serif) "F1" else "F2"} ${line.size} Tf ${line.left} ${HEIGHT - line.top} Td (")
                    append(escape(line.text)).append(") Tj ET\n")
                }
            }
            val stream = add("<< /Length ${content.length} >>\nstream\n${content}endstream")
            add("<< /Type /Page /Parent $tree 0 R /MediaBox [0 0 $WIDTH $HEIGHT] /Rotate ${page.rotate} " +
                "/Resources << /Font << /F1 $serif 0 R /F2 $sans 0 R >> >> /Contents $stream 0 R >>")
        }
        objects[tree - 1] = "<< /Type /Pages /Kids [${kids.joinToString(" ") { "$it 0 R" }}] /Count ${kids.size} >>"
        val pageLabels = if (labels.isEmpty()) "" else
            " /PageLabels << /Nums [${labels.joinToString(" ") { "${it.from} << /S /${it.style} /St ${it.start} >>" }}] >>"
        objects[catalog - 1] = "<< /Type /Catalog /Pages $tree 0 R$pageLabels >>"
        val pdf = StringBuilder("%PDF-1.4\n")
        val offsets = objects.mapIndexed { i, body ->
            pdf.length.also { pdf.append("${i + 1} 0 obj\n$body\nendobj\n") }
        }
        val xref = pdf.length
        pdf.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { pdf.append(it.toString().padStart(10, '0')).append(" 00000 n \n") }
        pdf.append("trailer\n<< /Root $catalog 0 R /Size ${objects.size + 1} >>\nstartxref\n$xref\n%%EOF\n")
        return pdf.toString().toByteArray(Charsets.US_ASCII)
    }

    private fun escape(text: String): String {
        require(text.all { it.code in 32..126 }) { "Test PDFs hold ASCII text only: $text" }
        return text.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")
    }

    /**
     * Where a line sits on the page, as Folio stores it: fractions of the displayed page, origin top left.
     * Width is estimated at half the font size per character, which is close for these fonts and short lines.
     */
    fun rect(line: Line, rotate: Int = 0): folio.Rect {
        require(rotate == 0) { "Rectangles are only computed for upright pages" }
        val left = line.left.toFloat() / WIDTH
        val right = (line.left + line.size * 0.5f * line.text.length).coerceAtMost(WIDTH - 24f) / WIDTH
        return folio.Rect(left, (line.top - line.size).toFloat() / HEIGHT, right, (line.top + line.size / 4f) / HEIGHT)
    }
}
