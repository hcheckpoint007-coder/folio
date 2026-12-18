package studio.folio.tablet

import android.graphics.Path
import android.graphics.PathMeasure
import androidx.core.graphics.PathParser
import folio.*
import kotlin.math.*
import kotlin.random.Random

/** Original, editable single-line lettering. Nothing in this fixture is rasterized. */
internal fun attentionPage(): Doc {
    val letters = mapOf(
        'A' to "M0 19 Q6 3 9 0 Q10 1 12 19 M2 12 L13 11",
        'a' to "M8 10 C5 4 -3 18 2 18 Q5 18 8 9 Q5 21 11 16",
        'b' to "M0 16 C9 -3 0 -6 1 16 C6 1 14 12 4 17 Q2 19 1 15",
        'c' to "M8 11 C8 4 0 11 1 16 Q2 21 10 15",
        'd' to "M8 10 C4 4 -3 20 3 17 Q8 14 10 -1 Q5 22 11 16",
        'e' to "M0 15 C14 11 5 4 2 12 C-1 20 5 19 10 15",
        'f' to "M1 23 Q3 -3 9 1 M0 10 L8 9",
        'g' to "M8 10 C6 4 -2 16 2 17 Q6 19 9 8 C7 39 -7 25 11 17",
        'h' to "M0 17 C4 5 6 -3 3 1 L1 18 Q9 0 8 15 Q8 19 11 16",
        'i' to "M2 9 Q-1 21 5 16 M3 4 L3.4 3.5",
        'j' to "M5 9 C6 26 -2 29 0 22 M6 4 L6 3.5",
        'k' to "M1 18 L3 0 M9 8 L2 14 M5 12 Q8 19 11 17",
        'l' to "M0 14 C10 1 3 -6 1 7 Q-2 22 6 16",
        'm' to "M1 9 L0 18 Q7 1 6 17 Q13 1 13 15 Q13 19 16 16",
        'n' to "M1 9 L0 18 Q9 1 8 15 Q8 19 11 16",
        'o' to "M5 9 C-1 8 -2 20 5 17 C11 14 8 5 4 9 Q5 13 11 11",
        'p' to "M1 9 L0 25 M1 15 C7 1 15 14 3 17",
        'q' to "M8 10 C3 5 -2 18 2 18 Q6 18 8 10 L7 25",
        'r' to "M1 8 L1 18 Q4 6 9 9",
        's' to "M8 10 C7 5 -2 11 4 13 C13 17 1 20 0 16",
        't' to "M4 3 Q-2 24 8 15 M0 10 L9 9",
        'u' to "M1 9 Q-1 27 9 9 Q6 21 12 16",
        'v' to "M0 9 Q2 21 4 17 L10 8",
        'w' to "M1 9 Q1 25 7 10 Q9 25 15 8",
        'x' to "M0 9 L9 18 M9 8 L0 18",
        'y' to "M1 9 Q0 26 9 8 Q7 33 0 23 L11 16",
        'z' to "M1 10 L9 9 L0 18 L10 17",
        '?' to "M0 5 C1 -3 16 0 8 7 Q4 10 4 12 M4 17 L4.3 17.6",
        '.' to "M1 17 L1.4 17.5", '+' to "M5 6 L5 16 M0 11 L10 11"
    )
    val rng = Random(27)
    val blue = 0xff225caa.toInt()
    val black = 0xff182c44.toInt()
    val red = 0xffb34b37.toInt()
    val marks = mutableListOf<Stroke>()
    fun stroke(data:String, color:Int, width:Float, x:Float=0f, y:Float=0f, scale:Float=1f, slant:Float=0f) {
        val path:Path = PathParser.createPathFromPathData(data)
        val measure=PathMeasure(path,false)
        val a=FloatArray(2)
        do {
            val steps=max(2,ceil(measure.length*scale/1.6f).toInt())
            val samples=(0..steps).map { n ->
                measure.getPosTan(measure.length*n/steps,a,null)
                Sample(x+(a[0]+slant*(18-a[1]))*scale, y+a[1]*scale, n*5L,
                    (.67f+.17f*sin(n*.22f)+rng.nextFloat()*.07f))
            }
            marks.add(Stroke(page=6,tool=if(width>10) Tool.HIGHLIGHTER else Tool.FOUNTAIN,
                color=color,width=width,samples=samples,order=marks.size.toLong()).withOutline())
        } while(measure.nextContour())
    }
    fun write(text:String,x:Int,y:Int,size:Float,color:Int=black,weight:Float=2.1f) {
        var left=x.toFloat()
        for (c in text) {
            val advance=when(c) { 'm','w' -> 17; 'i','l','.' -> 6; 'r','s','t','f' -> 9; 'A' -> 15; ' ' -> 8; else -> 11 }
            if(c!=' ') stroke(letters.getValue(c),color,weight,left,y+rng.nextFloat()*1.7f+1.2f*sin(left/29),
                size*(.95f+rng.nextFloat()*.1f),.1f+rng.nextFloat()*.14f)
            left+=size*(advance+rng.nextFloat()*.9f)
        }
    }
    write("Attention and memory",72,55,2.35f,black,3.65f)
    stroke("M74 113 Q210 109 334 113 Q388 115 440 110",blue,2.5f)
    write("i remember more when i look away",76,147,1.42f)
    write("and try to recall the idea first.",76,189,1.42f)
    stroke("M111 257 Q108 314 110 409 L388 407 M103 269 L111 256 L117 268 M377 401 L389 407 L378 414",black,2f)
    stroke("M119 271 C153 330 189 373 371 389",red,2.5f)
    stroke("M120 269 Q144 319 191 331 L191 279 Q226 313 272 315 L272 270 Q319 295 370 296",blue,3f)
    write("time",277,422,1.15f)
    write("recall",135,243,1.08f)
    write("spaced",424,269,1.38f,blue)
    write("one sitting",422,351,1.25f,red)
    stroke("M411 287 Q397 293 378 294 M411 369 L382 386",blue,1.65f)
    stroke("M76 501 Q291 497 537 499",0x76ffcf42,29f)
    write("retrieval changes the memory.",76,481,1.45f)
    write("what if i wait a day?",129,568,1.48f,blue)
    stroke("M136 551 C-27 580 163 649 411 608 C548 569 362 519 127 557",blue,2.4f)
    return Doc(title="Attention and memory", project="Cognitive science", pages=18, bookmarks=listOf(2,6), strokes=marks)
}

/** Test-only page in the landscape editor. One contour per editable pen stroke. */
internal fun kitPage(): Doc {
    val unit = 768f / 1586f
    val navy = 0xff080e46.toInt()
    val teal = 0xff00aa94.toInt()
    val strokes = mutableListOf<Stroke>()
    fun ink(data: String, weight: Float = 1.9f, color: Int = navy, tool: Tool = Tool.PEN,
            dash: Boolean = false, transform: (Float, Float) -> Point = { x, y -> Point(x, y) }) {
        val path = PathMeasure(PathParser.createPathFromPathData(data), false)
        val pos = FloatArray(2)
        val tangent = FloatArray(2)
        do {
            var from = 0f
            while (from < path.length) {
                val to = if (dash) min(from + 8.3f, path.length) else path.length
                val count = max(2, ceil((to - from) / 1.4f).toInt())
                val samples = (0..count).map { i ->
                    path.getPosTan(from + (to - from) * i / count, pos, tangent)
                    val p = transform(pos[0], pos[1])
                    val pressure = .68f + .2f * tangent[1] + .06f * sin(i * .34f)
                    Sample(p.x * unit, p.y * unit, i * 5L, pressure)
                }
                val stroke = Stroke(page = 6, tool = tool, color = color, width = weight * unit * (if(tool==Tool.FOUNTAIN) .685f else 1f),
                    samples = samples, order = strokes.size.toLong())
                strokes += if (tool == Tool.FOUNTAIN) stroke.withOutline() else stroke
                from = to + 10.4f
            }
        } while (path.nextContour())
    }

    // Pen motions for a loosely linked italic hand. Fit each word to its own
    // writing line, preserving descenders, pen lifts and slight baseline drift.
    val hand = mapOf(
        'A' to "M-1 1 Q3 -12 9 -24 Q10 -13 14 0 M0 -9 L14 -10",
        'C' to "M14 -17 C14 -29 -3 -18 1 -4 Q4 4 15 -5",
        'R' to "M1 1 L3 -21 M-1 -19 C18 -30 19 -12 3 -11 Q5 -10 14 0",
        'S' to "M12 -18 C14 -25 -7 -22 6 -13 C19 -5 9 4 0 -2",
        'T' to "M0 -19 Q10 -21 17 -20 M8 -20 L7 0",
        'W' to "M-1 -21 L4 0 Q7 -5 11 -16 Q12 -7 15 0 Q20 -12 21 -21",
        'a' to "M9 -9 C6 -16 -4 -5 2 -1 Q6 1 9 -10 Q8 4 13 -3",
        'c' to "M9 -8 C10 -15 -2 -10 1 -2 Q3 2 11 -4",
        'd' to "M9 -9 C3 -15 -4 -3 3 -1 Q9 0 10 -22 Q7 5 13 -3",
        'e' to "M0 -4 C15 -9 5 -15 1 -8 C-2 -1 4 2 11 -4",
        'g' to "M9 -9 C4 -15 -4 -4 3 -1 Q8 0 9 -11 C11 24 -5 24 1 13 Q4 6 14 3",
        'h' to "M0 0 Q5 -30 1 -20 L1 0 Q8 -20 9 -4 Q9 1 13 -3",
        'i' to "M1 -10 Q0 3 6 -3 M1 -16 L1.3 -16.5",
        'l' to "M0 -4 C9 -21 0 -27 1 -13 Q0 3 7 -3",
        'm' to "M0 -10 L0 -1 Q6 -20 7 -2 Q14 -20 15 -4 Q15 1 19 -3",
        'n' to "M0 -10 L0 -1 Q8 -20 9 -4 Q9 2 13 -3",
        'o' to "M6 -10 C-2 -12 -1 2 6 -1 C12 -4 9 -14 5 -10 Q4 -7 12 -8",
        'p' to "M1 -11 L1 9 M1 -4 C9 -19 16 -5 8 -2 Q5 0 3 -2",
        'r' to "M0 -10 L1 -1 Q3 -13 10 -10",
        's' to "M8 -9 C7 -15 -4 -9 4 -6 C13 -2 5 1 0 -1",
        't' to "M4 -18 Q-1 5 10 -4 M-1 -10 L10 -11",
        'u' to "M0 -10 Q0 9 9 -11 Q7 4 13 -3",
        'v' to "M-1 -10 Q4 10 10 -11",
        'w' to "M0 -10 Q3 7 8 -9 Q11 8 16 -11",
        'y' to "M0 -11 Q2 7 9 -10 C11 24 -4 26 1 13 Q3 6 14 1",
        '?' to "M0 -17 C1 -26 18 -22 10 -15 Q5 -11 6 -7 M6 -1 L6 0",
        '.' to "M1 -1 L1.5 0"
    )
    fun word(label: String, start: Int, end: Int, baseline: Int, size: Float = 1f, weight: Float = 1.98f) {
        fun advance(c: Char) = when (c) {
            'A','C','R','S','T' -> 16
            'W' -> 23
            'i','l' -> 7
            'm','w' -> 19
            's','r','t' -> 10
            '.' -> 3
            else -> 12
        }
        val fit = (end - start).toFloat() / label.sumOf { advance(it) }
        var left = start.toFloat()
        for (c in label) {
            val slope = .56f + .08f * sin(left / 17f)
            val height = size * (1f + .06f * sin(left / 8f))
            val y = baseline + .85f * sin(left / 19f)
            ink(hand.getValue(c), weight, tool = Tool.FOUNTAIN) { x, dy ->
                Point(left + x * fit - dy * slope * height, y + dy * height)
            }
            left += advance(c) * fit
        }
    }

    // Heading, date and two sweeps of green ink.
    ink("M165 218 Q181 195 207 170 Q191 224 202 211 M180 198 L205 194", 2.6f, tool = Tool.FOUNTAIN)
    word("ttention", 211, 353, 207, 1.46f, 2.5f)
    ink("M402 192 C388 217 355 206 377 194 C403 179 379 168 380 181 Q379 189 398 207", 2.5f, tool = Tool.FOUNTAIN)
    word("memory", 410, 554, 206, 1.52f, 2.5f)
    ink("M176 237 Q372 203 503 224 M231 243 Q350 215 503 224", 1.9f, teal)
    ink("M1298 196 L1306 181 M1313 183 L1325 180 Q1316 189 1313 197 " +
        "M1347 180 L1335 197 C1366 193 1364 171 1339 181", 1.85f, tool = Tool.FOUNTAIN)
    word("ec", 1355, 1386, 197, .88f, 1.85f)

    ink("M436 289 Q524 293 661 286", 19f, 0x6effd438, Tool.HIGHLIGHTER)
    word("Attention", 173, 311, 297)
    word("selects", 329, 420, 296)
    word("what", 432, 501, 295)
    word("we", 513, 550, 295)
    word("encode.", 561, 665, 294)
    word("Spacing", 176, 288, 335)
    word("helps", 306, 375, 335)
    word("us", 389, 421, 335)
    word("retrieve", 434, 541, 335)
    word("it", 555, 577, 334)
    word("later.", 593, 664, 334)

    // The two recall curves are editable independently, including each dash.
    ink("M247 384 Q248 463 247 556 L683 557 M242 391 L248 383 L253 391 M674 551 L683 557 L674 562", 2.1f)
    ink("M257 401 C265 449 286 480 320 504 C353 528 393 540 440 544 C501 550 572 548 660 549", 2.55f, 0xff0074fa.toInt())
    ink("M257 401 C275 426 295 442 320 455 C353 473 402 485 460 492 Q536 503 660 507", 2.45f, teal, dash = true)
    word("Recall", 165, 230, 469, .98f, 1.93f)
    word("Time", 413, 472, 588, .83f, 1.93f)
    word("Spaced", 449, 518, 448, .91f, 1.93f)
    ink("M441 446 Q422 451 413 475 M412 466 L413 475 L420 470", 1.7f)
    word("Crammed", 397, 482, 522, .88f, 1.93f)
    ink("M390 508 Q373 509 365 524 M368 516 L365 524 L373 523", 1.6f)

    ink("M678 471 Q707 430 774 454 M765 445 L774 454 L758 460", 2.8f, teal)
    ink("M782 480 C778 415 1098 375 1129 454 C1157 521 791 539 782 480", 1.8f, teal)
    word("When", 809, 881, 478, 1.18f)
    word("should", 892, 970, 475, 1.14f)
    ink("M994 453 L1007 451 M1001 452 L993 471 M987 472 L1000 470", 1.8f)
    word("review?", 1015, 1098, 472, 1.13f)
    return Doc(title = "Attention & memory", project = "Notes", pages = 18, strokes = strokes)
}
