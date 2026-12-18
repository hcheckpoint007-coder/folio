package studio.folio.desktop

import java.awt.*
import java.awt.font.FontRenderContext
import java.awt.font.TextLayout
import javax.accessibility.AccessibleIcon
import javax.swing.Icon
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Small passive mathematics layout. Coordinates are relative to the text baseline.
 * There is deliberately no macro expansion, command execution, I/O or network access.
 * Unknown or unbalanced input stays verbatim in the reader.
 */
private class MathBox(val width: Float, val up: Float, val down: Float, val paint: (Graphics2D,Float,Float) -> Unit)

private val symbols = mapOf(
    "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "epsilon" to "ε",
    "varepsilon" to "ϵ", "zeta" to "ζ", "eta" to "η", "theta" to "θ", "iota" to "ι",
    "kappa" to "κ", "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ",
    "pi" to "π", "rho" to "ρ", "sigma" to "σ", "tau" to "τ", "upsilon" to "υ",
    "phi" to "φ", "varphi" to "ϕ", "chi" to "χ", "psi" to "ψ", "omega" to "ω",
    "Delta" to "Δ", "Gamma" to "Γ", "Sigma" to "Σ", "Omega" to "Ω", "Phi" to "Φ",
    "Pi" to "Π", "Lambda" to "Λ", "Theta" to "Θ", "Psi" to "Ψ",
    "pm" to " ± ", "mp" to " ∓ ", "times" to " × ", "cdot" to " · ", "div" to " ÷ ",
    "le" to " ≤ ", "leq" to " ≤ ", "ge" to " ≥ ", "geq" to " ≥ ", "ne" to " ≠ ",
    "neq" to " ≠ ", "approx" to " ≈ ", "equiv" to " ≡ ", "sim" to " ∼ ",
    "sum" to "∑", "prod" to "∏", "int" to "∫", "iint" to "∬", "oint" to "∮",
    "infty" to "∞", "partial" to "∂", "nabla" to "∇", "forall" to "∀", "exists" to "∃",
    "in" to " ∈ ", "notin" to " ∉ ", "subset" to " ⊂ ", "subseteq" to " ⊆ ", "cup" to " ∪ ",
    "cap" to " ∩ ", "emptyset" to "∅", "land" to " ∧ ", "lor" to " ∨ ", "neg" to "¬",
    "to" to " → ", "rightarrow" to " → ", "Rightarrow" to " ⇒ ", "leftrightarrow" to " ↔ ",
    "implies" to " ⇒ ", "iff" to " ⇔ ", "ldots" to "…", "dots" to "…", "cdots" to "⋯",
    "quad" to " ", "qquad" to "  ", "," to " ", ":" to " ", ";" to " ", " " to " ",
    "{" to "{", "}" to "}", "%" to "%", "#" to "#", "_" to "_", "|" to "‖"
)
private val functions = setOf("lim","ln","log","exp","sin","cos","tan","arcsin","arccos","arctan",
    "min","max","det","gcd","sup","inf","Pr","mod")

private class Formula(private val source: String) {
    var offset = 0
    private val context = FontRenderContext(null,true,true)
    private fun literal(value: String, size: Float, italic: Boolean = false): MathBox {
        val font = Design.serif(16,if (italic) Font.ITALIC else Font.PLAIN).deriveFont(size)
        val line = TextLayout(value.ifEmpty { " " },font,context)
        return MathBox(line.advance,line.ascent,line.descent) { g,x,y -> line.draw(g,x,y) }
    }
    private fun peek() = source.getOrNull(offset)
    private fun skip() { while (peek()?.isWhitespace()==true) offset++ }
    private fun textGroup(): String {
        skip()
        require(peek()=='{')
        val end = source.indexOf('}',offset+1)
        require(end>offset)
        val text = source.substring(offset+1,end)
        require('{' !in text)
        offset=end+1
        return text
    }
    private fun small(size: Float) = max(8f,size*.72f)

    private fun atom(size: Float, level: Int): MathBox {
        require(level < 24)
        skip()
        val ch = source[offset++]
        if (ch=='{') return row(size,level+1,true)
        if (ch!='\\') {
            require(ch !in "}_^")
            return when(ch) {
                '=' , '+', '<', '>' -> literal(" $ch ",size)
                '-' -> literal(" − ",size)
                else -> literal(ch.toString(),size,ch.isLetter())
            }
        }
        val begin = offset
        if (peek()?.isLetter()==true) while (peek()?.isLetter()==true) offset++ else offset++
        val cmd = source.substring(begin,offset)
        if (cmd in functions) return literal("$cmd ",size)
        symbols[cmd]?.let { return literal(it,if(cmd in setOf("sum","int","prod","oint")) size*1.32f else size) }
        return when(cmd) {
            "text","mathrm","operatorname" -> literal(textGroup(),size)
            "left","right" -> atom(size,level+1)
            "frac","tfrac","dfrac" -> {
                val a=atom(max(8f,size*.87f),level+1)
                val b=atom(max(8f,size*.87f),level+1)
                val width=max(a.width,b.width)+size*.45f
                val axis=size*.26f
                val pad=size*.15f
                MathBox(width,a.up+a.down+axis+pad,b.up+b.down-axis+pad) { g,x,y ->
                    a.paint(g,x+(width-a.width)/2,y-axis-pad-a.down)
                    b.paint(g,x+(width-b.width)/2,y-axis+pad+b.up)
                    g.draw(java.awt.geom.Line2D.Float(x+1,y-axis,x+width-1,y-axis))
                }
            }
            "sqrt" -> {
                val a=atom(size,level+1)
                val width=size*.78f
                MathBox(a.width+width+3,a.up+3,a.down+1) { g,x,y ->
                    val path=java.awt.geom.Path2D.Float()
                    path.moveTo(x,y-size*.22f)
                    path.lineTo(x+width*.25f,y-size*.29f)
                    path.lineTo(x+width*.52f,y+a.down*.7f)
                    path.lineTo(x+width,y-a.up-1)
                    path.lineTo(x+width+a.width+3,y-a.up-1)
                    g.draw(path)
                    a.paint(g,x+width+1,y)
                }
            }
            "hat","bar","overline","vec" -> {
                val a=atom(size,level+1)
                MathBox(a.width,a.up+5,a.down) { g,x,y ->
                    a.paint(g,x,y)
                    val top = (y-a.up).toInt()
                    val l = x.toInt()
                    val r = (x+a.width).toInt()
                    if (cmd=="hat") {
                        g.drawLine(l,top,(l+r)/2,top-4)
                        g.drawLine((l+r)/2,top-4,r,top)
                    } else {
                        g.drawLine(l,top-2,r,top-2)
                        if (cmd=="vec") g.drawLine(r-4,top-5,r,top-2)
                    }
                }
            }
            else -> error("Unsupported symbol")
        }
    }
    fun row(size: Float, level: Int=0, grouped: Boolean=false): MathBox {
        val spans = mutableListOf<MathBox>()
        skip()
        while (offset < source.length && peek()!='}') {
            val base=atom(size,level+1)
            skip()
            var sub: MathBox? = null
            var sup: MathBox? = null
            while (peek()=='_' || peek()=='^') {
                val up=source[offset++]=='^'
                val part=atom(small(size),level+1)
                if (up) { require(sup==null); sup=part }
                else { require(sub==null); sub=part }
                skip()
            }
            if (sup==null && sub==null) spans.add(base)
            else {
                val lift=max(size*.48f,base.up*.64f)
                val drop=max(size*.32f,base.down+(sub?.up ?: 0f)*.5f)
                val width=base.width+max(sub?.width ?: 0f,sup?.width ?: 0f)+1f
                spans.add(MathBox(width,max(base.up,lift+(sup?.up ?: 0f)),max(base.down,drop+(sub?.down ?: 0f))) { g,x,y ->
                    base.paint(g,x,y)
                    sup?.paint?.invoke(g,x+base.width+1,y-lift)
                    sub?.paint?.invoke(g,x+base.width+1,y+drop)
                })
            }
        }
        if (grouped) {
            require(peek()=='}')
            offset++
        } else require(offset==source.length)
        require(spans.isNotEmpty())
        val width=spans.sumOf { it.width.toDouble() }.toFloat()
        return MathBox(width,spans.maxOf { it.up },spans.maxOf { it.down }) { g,x,y ->
            var left=x
            for (span in spans) { span.paint(g,left,y); left+=span.width }
        }
    }
}

internal interface FormulaIcon : Icon {
    val baseline: Float
}

internal fun mathIcon(value: String, size: Int, display: Boolean, available: Int=548): FormulaIcon? {
    if (value.isBlank() || value.length > 1024) return null
    val box = runCatching { Formula(value).row(size*(if(display) 1.22f else 1f)) }.getOrNull() ?: return null
    val scale=min(1.0,available.toDouble()/box.width)
    if (scale<.56 || box.up+box.down>500) return null
    return object : FormulaIcon, AccessibleIcon {
        override val baseline get()=(box.up*scale+2).toFloat()/iconHeight
        private var description = value
        override fun getAccessibleIconDescription()=description
        override fun setAccessibleIconDescription(s: String) { description=s }
        override fun getAccessibleIconWidth()=iconWidth
        override fun getAccessibleIconHeight()=iconHeight
        override fun getIconWidth()=ceil(box.width*scale).toInt()+6
        override fun getIconHeight()=ceil((box.up+box.down)*scale).toInt()+4
        override fun paintIcon(c: Component,g: Graphics,x: Int,y: Int) {
            val a=quality(g)
            a.translate(x+3,y+2)
            a.scale(scale,scale)
            a.color=c.foreground
            a.stroke=BasicStroke(max(1f,size/16f))
            box.paint(a,0f,box.up)
            a.dispose()
        }
    }
}
