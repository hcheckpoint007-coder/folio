package studio.folio.tablet

import android.view.Gravity
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged
import folio.help.Help

/**
 * Searchable help, on the tablet and offline: for each feature what it does, when to use it, what changes when tapped, whether it needs an AI and whether
 * it can cost money, and a way to see it work in Learn Folio.
 */
internal fun MainActivity.helpSearch(start: String = "") {
    val box = column(); val results = column()
    val find = field("Search help, for example “quiz” or “cost”", start).apply { contentDescription = "Search help" }
    box.mount(find, FILL); box.mount(results, FILL)
    fun show(q: String) {
        results.removeAllViews()
        val found = Help.search(q)
        if (found.isEmpty()) results.mount(label("Nothing in help matches “$q”. Try another word, or open Learn Folio.", Scale.SMALL, colors.soft), FILL)
        for (t in found) {
            val card = column().apply { background = round(colors.inset, 16); setPadding(dp(Space.M), dp(Space.S), dp(Space.M), dp(Space.S)) }
            card.mount(label(t.name, Scale.CONTROL).apply { ViewCompat.setAccessibilityHeading(this, true) }, FILL)
            card.mount(label("What it does: ${t.does}", 14), FILL)
            card.mount(label("When to use it: ${t.when_}", 14), FILL)
            card.mount(label("What changes: ${t.changes}", 14), FILL)
            card.mount(label(listOf(if (t.offline) "Works offline, nothing sent" else "Uses an AI you connect, only when you press Send",
                if (t.mayCost) "Can cost money only with an account that bills, and never while Never spend additional money is on" else "Never costs money").joinToString(" · "), 12, colors.soft), FILL)
            t.lesson?.let { n -> card.mount(button("Show me in Learn Folio") { PracticeActivity.open(this, n) }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }, FILL) }
            results.mount(card, FILL); results.mount(android.view.View(this), FILL, dp(Space.S))
        }
    }
    find.doAfterTextChanged { show(it.toString()) }
    show(start)
    box.mount(button("All eight lessons") { PracticeActivity.open(this) }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }, FILL)
    dialog("Help", ScrollView(this).apply { addView(box) })
}
