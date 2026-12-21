package studio.folio.tablet

import android.view.View

/*
 * How Folio looks, in one place: a research journal and a precise instrument. Warm paper, one teal, type that does the
 * work of boxes, hairlines in place of shadows, and one raised layer for what floats over the page. The Mac app uses the
 * same names and values in Design.swift.
 */

/** Distances come from this ladder only, so that things line up from screen to screen. */
internal object Space { const val XS = 4; const val S = 8; const val M = 12; const val L = 16; const val XL = 24; const val XXL = 32; const val PAGE = 48 }

/** The smaller the thing, the smaller its corner. */
internal object Corner { const val CHIP = 6; const val CONTROL = 10; const val SHEET = 26; const val FLOAT = 22 }

/** Sizes of type, each with one job. Anything asked for in between is brought to the nearest. */
internal object Scale {
    const val NOTE = 12; const val CAPTION = 13; const val SMALL = 14; const val CONTROL = 15; const val BODY = 16; const val ROW = 18; const val TITLE = 22; const val PAGE = 28; const val DISPLAY = 36
    private val steps = intArrayOf(NOTE, CAPTION, SMALL, CONTROL, BODY, ROW, TITLE, PAGE, DISPLAY)
    fun near(size: Int) = steps.minBy { s -> kotlin.math.abs(s - size) * 2 + if (s < size) 1 else 0 }
    /** Larger type sits a little tighter; small type is left as drawn. */
    fun tracking(size: Int) = when { size >= DISPLAY -> -.022f; size >= TITLE -> -.014f; size >= ROW -> -.008f; else -> 0f }
}
