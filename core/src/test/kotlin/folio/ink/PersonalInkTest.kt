package folio.ink

import folio.*
import kotlin.test.*

class PersonalInkTest {
    private val word=Stroke(samples=listOf(0,9,4,4,6,0,4,1,2,9,6,6,9,9,12,8,14,4,13,9,18,6)
        .chunked(2).map { Sample(it.first().toFloat(),it.last().toFloat()) },transcript="hi")
    private val trial=Stroke(samples=word.samples.mapIndexed { i,p ->
        Sample(p.x*2-6, p.y*2.1f+2+i%2*0.3f, (i*i).toLong())
    },scale=0.65f,dx=-840f,dy=131f)
    @Test fun followsShapeAcrossSizeSpeedAndPlace() {
        val doc = Doc(strokes=listOf(word,trial))
        assertEquals(listOf("hi"),PersonalInk.suggest(doc,listOf(trial)))
        assertEquals(listOf("కల"),PersonalInk.suggest(doc.copy(strokes=listOf(word.copy(transcript="కల"))),listOf(trial)))
        assertEquals("",trial.transcript)
    }
    @Test fun cannotLearnFromDeletedGroupedUnrelatedOrSelectedInk() {
        val doc = Doc(strokes=listOf(word))
        assertTrue(PersonalInk.suggest(doc.copy(deleted=true),listOf(trial)).isEmpty())
        assertTrue(PersonalInk.suggest(doc.copy(strokes=listOf(word.copy(group="g"))),listOf(trial)).isEmpty())
        assertTrue(PersonalInk.suggest(doc,listOf(word)).isEmpty())
        assertTrue(PersonalInk.suggest(doc,listOf(trial.copy(samples=trial.samples.reversed()))).isEmpty())
        assertTrue(PersonalInk.suggest(doc,listOf(trial.copy(tool=Tool.HIGHLIGHTER))).isEmpty())
    }

    // Each pair is two independently hand-plotted synthetic pen paths. Only
    // the first is reviewed. All changes in sampling and style use the second.
    private data class Pairing(val word: String, val review: String, val repeat: String)
    private val words = listOf(
        Pairing("he",
            "0,9 4,3 5,0 3,1 2,5 2,10 4,6 6,5 7,8 8,10 12,7 12,5 10,5 9,7 10,10 13,10 15,8",
            "0,10 3,6 5,1 4,0 2,2 2,10 5,5 7,5 8,9 10,9 14,6 13,5 11,6 10,8 12,10 15,9"),
        Pairing("no",
            "0,9 3,5 2,10 5,5 7,5 8,9 9,10 12,6 14,5 12,5 10,8 11,10 14,10 15,7 14,5 17,7 19,6",
            "0,10 2,6 3,5 2,10 6,5 8,6 8,9 10,10 14,5 12,5 11,7 11,10 14,10 16,8 15,5 17,7 20,6"),
        Pairing("see",
            "0,9 5,4 6,7 5,9 3,10 2,9 7,10 11,7 11,5 9,5 8,8 9,10 12,10 17,6 16,5 14,6 14,9 16,10 20,8",
            "0,10 4,6 5,4 6,8 4,10 2,9 6,10 9,8 11,6 10,5 8,6 8,9 11,10 15,7 16,5 14,5 13,7 14,10 18,9"),
        Pairing("run",
            "0,9 4,5 4,10 5,6 7,4 9,6 11,5 10,9 11,10 14,9 16,5 15,10 18,9 20,5 19,10 23,5 25,6 25,9 27,10 30,8",
            "0,10 4,5 3,10 5,5 7,5 9,6 11,5 10,8 11,10 13,10 17,5 16,10 20,8 22,5 21,10 24,6 26,5 27,9 29,10 31,9"),
        Pairing("yes",
            "0,9 3,5 2,9 4,10 7,8 9,5 7,14 5,16 3,15 5,12 12,7 13,5 11,5 10,8 12,10 15,9 19,4 20,8 18,10 16,9 21,10 24,8",
            "0,10 3,5 3,9 5,10 8,6 9,5 7,15 5,17 4,16 5,13 13,6 12,5 10,6 11,9 13,10 16,8 19,5 20,8 19,10 17,9 22,10"),
        Pairing("low",
            "0,10 5,1 4,0 2,2 1,8 3,10 7,5 5,5 4,8 5,10 8,10 9,7 7,5 10,6 12,5 12,10 15,6 16,10 19,7 19,5 22,7",
            "0,9 4,3 5,0 3,0 2,4 2,9 4,10 8,5 6,5 5,8 7,10 9,9 9,6 8,5 11,7 13,5 14,10 17,6 18,10 21,6 20,5 24,7"),
        Pairing("egg",
            "0,9 5,6 4,5 2,6 2,9 5,10 10,5 8,5 6,8 7,10 10,9 12,5 10,15 8,16 7,14 17,5 15,5 13,9 15,10 18,7 19,5 17,15 15,16 14,14 22,8",
            "0,10 4,7 5,5 3,5 1,8 3,10 6,9 10,5 7,6 7,9 9,10 12,5 11,14 9,17 7,15 8,13 17,5 14,6 14,10 17,9 19,5 18,15 16,17 14,15 21,9"),
        Pairing("am",
            "0,9 5,5 3,5 1,8 2,10 5,9 7,5 6,10 9,8 11,5 10,10 13,5 15,5 15,10 18,5 20,6 20,9 22,10 24,8",
            "0,10 4,5 2,6 1,9 4,10 7,5 6,9 8,10 11,5 10,10 14,5 16,6 16,10 19,5 21,5 22,10 25,9"),
        Pairing("big",
            "0,9 5,1 4,0 2,2 2,10 6,5 8,7 6,10 3,9 9,8 12,5 11,9 13,10 18,5 16,5 14,8 15,10 18,9 20,5 18,15 16,17 14,15 23,8",
            "0,10 5,2 5,0 3,1 1,6 2,10 6,5 8,8 6,10 4,9 10,8 12,5 11,10 14,9 18,5 15,6 14,9 16,10 20,5 19,13 17,16 15,16 15,14 22,9"),
        Pairing("we",
            "0,9 3,5 4,10 6,8 8,5 9,10 12,7 12,5 14,7 16,7 19,5 17,5 15,8 17,10 20,10 22,8",
            "0,10 3,5 3,9 5,10 8,5 9,9 10,10 13,5 13,6 15,7 18,6 19,5 17,5 16,8 18,10 21,9")
    )

    private val unknown = listOf(
        // Unseen words up, on, ee, me. Then closed shapes and scribbles.
        "0,10 3,5 2,9 4,10 7,5 6,10 11,5 9,16 11,7 14,5 16,7 14,10 11,9 18,8",
        "0,9 5,5 2,6 1,9 3,10 6,9 6,6 5,5 8,7 11,5 10,10 14,5 16,6 16,9 19,10",
        "0,9 5,6 4,5 2,6 2,9 5,10 11,6 10,5 8,6 8,9 10,10 14,8",
        "0,10 3,5 2,10 5,5 7,5 7,10 10,5 12,6 12,9 14,10 18,6 17,5 15,7 16,10 21,9",
        "0,0 4,0 10,0 10,5 10,10 4,10 0,10 0,5 0,0",
        "0,5 2,1 5,0 9,1 10,5 9,9 5,10 1,9 0,5",
        "0,9 2,1 4,9 6,1 8,9 10,1 12,9 14,1 16,9",
        "0,2 6,0 5,9 2,5 9,3 10,7 3,2 1,8 8,4 1,2"
    )

    private fun trace(label: String, path: String, variant: Int = 0): Stroke {
        val points = path.split(" ").map { pair ->
            Sample(pair.substringBefore(',').toFloat(), pair.substringAfter(',').toFloat())
        }
        if (variant == 0) return Stroke(transcript = label, samples = points)
        val rand = kotlin.random.Random(variant * 149 + points.size)
        val samples = mutableListOf<Sample>()
        val width = points.maxOf { it.x }
        val height = points.maxOf { it.y } - points.minOf { it.y }
        val tilt = listOf(0f, .25f, -.22f, .09f, -.16f, .18f)[variant % 6]
        val skew = listOf(0f, -.15f, .23f, .38f, -.12f, .06f)[variant % 6]
        // A second set simulates writing across a tablet held at a slight
        // angle. Use off-grid rotations in both directions, roughly 4–10°.
        val angle = if (variant < 6) 0f else listOf(.072f,-.085f,.116f,-.135f,.157f,-.171f)[variant-6]
        val c = kotlin.math.cos(angle)
        val s = kotlin.math.sin(angle)
        points.zipWithNext().forEachIndexed { index, (a,b) ->
            val steps = rand.nextInt(2,9)
            for (j in (if (index == 0) 0 else 1)..steps) {
                val t = j.toFloat()/steps
                val x = a.x + (b.x-a.x)*t
                val y = a.y + (b.y-a.y)*t
                val u = x / width
                val dx = skew*y + .028f*width*kotlin.math.sin(6.28f*u) + .18f*(rand.nextFloat()-.5f)
                val dy = tilt*height*u + .19f*(rand.nextFloat()-.5f)
                val px = (x+dx)*(1.2f+variant%6*.1f)
                val py = (y+dy)*1.4f
                samples += Sample(53f + c*px - s*py, 30f + s*px + c*py,
                    samples.size.toLong()*5 + rand.nextInt(4))
            }
        }
        return Stroke(transcript = label, samples = samples)
    }

    @Test fun heldOutConnectedWords() {
        val doc = Doc(strokes = words.map { trace(it.word, it.review) })
        var correct = 0
        var wrong = 0
        var falsePositives = 0
        var top3 = 0
        for (variant in 0..11) {
            val results = words.map { item ->
                val matches = PersonalInk.suggest(doc, listOf(trace("", item.repeat, variant)))
                if (item.word in matches) top3++
                if (matches.firstOrNull() == item.word) correct++ else if (matches.isNotEmpty()) wrong++
                matches.firstOrNull() ?: "-"
            }
            val negatives = unknown.map { PersonalInk.suggest(doc, listOf(trace("", it, variant))) }
            falsePositives += negatives.count { it.isNotEmpty() }
            println("variant=$variant results=$results negative=$negatives")
            if (variant == 5) println("first set first=$correct top3=$top3 wrong=$wrong falsePositive=$falsePositives")
        }
        println("held-out positive=${words.size*12} first=$correct top3=$top3 wrong=$wrong negative=${unknown.size*12} falsePositive=$falsePositives")
        assertTrue(correct >= 110)
        assertEquals(0, wrong)
        assertEquals(0, falsePositives)
    }

    @Test fun rejectsMalformedInputAndRespectsReviewLimits() {
        val reviews = List(256) { trace("other", unknown.last()) }
        val doc = Doc(strokes = listOf(word) + reviews)
        assertTrue(PersonalInk.suggest(doc, listOf(trial)).isEmpty())
        assertTrue(PersonalInk.suggest(doc, listOf(trial, word)).isEmpty())
        assertTrue(PersonalInk.suggest(doc, List(33) { trial }).isEmpty())
        val active = doc.copy(strokes = reviews + word)
        assertEquals(listOf("hi"), PersonalInk.suggest(active, listOf(trial)))
        listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY).forEach { invalid ->
            val malformed = trial.copy(samples = trial.samples + Sample(invalid, 0f))
            assertTrue(PersonalInk.suggest(active, listOf(malformed)).isEmpty())
        }
        val tooLong = trial.copy(samples = List(4097) { trial.samples[it % trial.samples.size] })
        assertTrue(PersonalInk.suggest(active, listOf(tooLong)).isEmpty())
    }
}
