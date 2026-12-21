package folio.design

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

private const val OPAQUE = 0xff shl 24

/**
 * Ivory, graphite and sapphire: the colours of Folio's own surfaces, each with one job. The only place where they are written down; the tablet reads
 * them from here, and a test holds the Mac's table against this one. Ink, paper someone chose and pictures in a document are never taken from here.
 */
enum class Token(light: Int, dark: Int) {
    /** Around the paper, between panes, behind windows. */
    WORKSPACE(0xECEBE7, 0x101216),
    /** The page to read and write on. */
    PAPER(0xF9F8F4, 0x171B22),
    /** Inspectors and menus, and what stands in for glass. */
    RAISED(0xFFFEFB, 0x252B35),
    /** Search wells, groups and quiet blocks inside another surface. */
    INSET(0xF1F0EC, 0x202630),
    TEXT(0x20232B, 0xEDEFF3),
    SECONDARY(0x555E6D, 0xAAB4C4),
    /** The one action or selection that matters. */
    ACTION(0x244FA3, 0xA6C5FF),
    ON_ACTION(0xFFFFFF, 0x101D35),
    SELECTION(0xE3EBFA, 0x263955),
    /** Decoration only: nothing depends on seeing it. */
    RULE(0xDBDCD9, 0x353D48),
    /** Edges one has to see, such as that of an empty control. */
    BOUNDARY(0x787E86, 0x8A98AC),
    FOCUS(0x1747A2, 0xB5D2FF),
    SUCCESS(0x176554, 0x83D9BD),
    /** Not settled, out of date, or with a cost to look at. */
    WARNING(0x885311, 0xF1C178),
    /** It destroys, it failed, or two versions stand against each other. */
    DANGER(0xA43140, 0xFF9EAA),
    /** What is only supposed, and the second line of a graph. */
    PLUM(0x704784, 0xD2B1EC);

    private val day = light or OPAQUE; private val night = dark or OPAQUE
    fun of(dark: Boolean): Int = if (dark) night else day
}

/** Sums with colours, as a screen does them: in sRGB, channel by channel. */
object Tint {
    fun mix(base: Int, over: Int, share: Double): Int { fun c(s: Int): Int { val a = base ushr s and 255; val b = over ushr s and 255; return (a + (b - a) * share).roundToInt().coerceIn(0, 255) }
        return (0xff shl 24) or (c(16) shl 16) or (c(8) shl 8) or c(0) }
    /** A surface under the pointer, and under a finger. The words on it keep their full strength. */
    fun hover(base: Int, dark: Boolean): Int = mix(base, Token.ACTION.of(dark), if (dark) .08 else .05)
    /** As far as the quieter words on it can still be read, and no further: a pressed row that is selected as well would lose them otherwise. */
    fun press(base: Int, dark: Boolean): Int { var share = if (dark) .14 else .10; val words = Token.SECONDARY.of(dark)
        while (share > .0 && contrast(words, base) >= 4.5 && contrast(words, mix(base, Token.ACTION.of(dark), share)) < 4.5) share -= .01
        return mix(base, Token.ACTION.of(dark), share) }
    fun luminance(c: Int): Double { fun l(s: Int): Double { val v = (c ushr s and 255) / 255.0; return if (v <= .04045) v / 12.92 else ((v + .055) / 1.055).pow(2.4) }; return .2126 * l(16) + .7152 * l(8) + .0722 * l(0) }
    fun contrast(a: Int, b: Int): Double { val x = luminance(a); val y = luminance(b); return (max(x, y) + .05) / (min(x, y) + .05) }
    /** Graphite or white, whichever reads better on [ground]. */
    fun onto(ground: Int): Int = Token.TEXT.of(false).let { g -> if (contrast(g, ground) >= contrast(WHITE, ground)) g else WHITE }
    private val WHITE = 0xffffffff.toInt()
}

/** The five inks Folio began with stay in the full choice; the six beside the shelf came later. They are pigment, not interface: they look the same by day and by night. */
object Inks {
    val quick: List<Pair<String, Int>> = listOf("Sapphire" to 0x2456A4, "Midnight" to 0x202B3E, "Garnet" to 0xB64950, "Pine" to 0x24765B, "Violet" to 0x8051A4, "Ochre" to 0xD59B28).map { (n, c) -> n to (c or (0xff shl 24)) }
    val widths: List<Float> = listOf(1f, 2.6f, 4f, 6f, 9f)
    val presets: List<Int> = listOf(0x244EAF, 0x202B3E, 0xBE5347, 0x50866E, 0x8A5DB7).map { it or (0xff shl 24) }; val names: List<String> = listOf("Sapphire", "Midnight", "Clay", "Pine", "Violet")
}

/** Cloth for the covers of new notebooks. Covers that are there keep theirs. */
object Cloth { val tones: List<Pair<String, Int>> = listOf("Midnight" to 0x233757, "Pine" to 0x28554F, "Oxblood" to 0x703A47, "Clay" to 0x935942, "Parchment" to 0xE6D9BD).map { (n, c) -> n to (c or (0xff shl 24)) } }
