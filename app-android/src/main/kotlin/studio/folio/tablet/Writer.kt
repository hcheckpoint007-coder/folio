package studio.folio.tablet

import androidx.core.content.edit
import android.graphics.Typeface
import android.text.*
import android.text.method.LinkMovementMethod
import android.text.style.*
import android.view.Gravity
import android.view.View
import android.widget.*
import folio.*

private val links = Regex("""\[([^\]\n]+)]\((folio://(?:doc|excerpt|stroke)/[\w.-]+)\)""")

internal fun MainActivity.markdown(source: String): SpannableStringBuilder {
    if (source.length <= STYLED_MOST) {
        // The same look as while writing. Links are followed here, so their words replace the whole link first.
        val result = SpannableStringBuilder(source)
        for (m in links.findAll(source).toList().asReversed()) {
            val url = m.groupValues[2]; val caption = m.groupValues[1]; val start = m.range.first
            result.replace(start, m.range.last + 1, caption)
            result.setSpan(object : ClickableSpan() { override fun onClick(widget: View) = follow(url) }, start, start + caption.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        styleMarkdown(result, 0, result.length, null)
        return result
    }
    val result = SpannableStringBuilder(source)
    fun style(span: Any, from: Int, to: Int) {
        if (to > from) result.setSpan(span, from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    for (match in Regex("""(?m)^([#]{1,5} |> |[-] \[.\] ).+$""").findAll(source)) {
        val start = match.range.first
        val end = match.range.last + 1
        when (match.value.first()) {
            '#' -> {
                style(StyleSpan(Typeface.BOLD), start, end)
                style(RelativeSizeSpan(if (match.value.startsWith("##")) 1.24f else 1.6f), start, end)
                style(ForegroundColorSpan(colors.ink), start, end)
            }
            '>' -> style(QuoteSpan(colors.accent, dp(3), dp(12)), start, end)
        }
    }
    for (m in Regex("""\*\*([^*\n]+)\*\*""").findAll(source)) style(StyleSpan(Typeface.BOLD), m.range.first, m.range.last + 1)
    for (m in Regex("""`[^`\n]+`""").findAll(source)) style(TypefaceSpan("monospace"), m.range.first, m.range.last + 1)
    for (m in links.findAll(source).toList().asReversed()) {
        val url = m.groupValues[2]
        val caption = m.groupValues[1]
        val start = m.range.first
        result.replace(start, m.range.last + 1, caption)
        style(object : ClickableSpan() {
            override fun onClick(widget: View) = follow(url)
        }, start, start + caption.length)
    }
    return result
}

internal fun MainActivity.textSurface() {
    if (onBoard) { panel.addView(SpaceBoard(this), android.widget.FrameLayout.LayoutParams(FILL, FILL)); return }
    val content: TextView
    if (preview) {
        content = TextView(this).apply {
            text = markdown(doc.text)
            setTextIsSelectable(true)
            setLinkTextColor(colors.accent)
            movementMethod = LinkMovementMethod.getInstance()
        }
    } else {
        val input = DraftEditor(this)
        input.hint = "Start writing…"
        input.accessibilityPaneTitle = "Markdown editor"
        input.setHintTextColor(colors.soft)
        input.setText(doc.text)
        input.setSelection(prefs.getInt("cursor.${doc.id}", 0).coerceIn(0, doc.text.length))
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable) {
                if (editor !== input) return
                typed(s)
                count?.let { c ->
                    c.removeCallbacks(counter)
                    c.postDelayed(counter, 220)
                }
            }
            private val counter = Runnable { updateWordCount() }
        })
        editor = input
        input.begin()
        content = input
    }
    content.apply {
        setTextColor(colors.ink)
        textSize = 18f
        typeface = Typeface.DEFAULT
        setLineSpacing(0f, 1.28f)
        gravity = Gravity.TOP or Gravity.START
        val margin = dp(if (resources.configuration.fontScale >= 1.5f || resources.configuration.screenWidthDp < 600) 16 else 32)
        setPadding(margin, if (focusMode) dp(52) else dp(24) + (header?.tall ?: 0), margin, dp(if (focusMode) 64 else 120))
        breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
        hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
        setBackgroundColor(colors.paper)
        isVerticalScrollBarEnabled = true
    }
    val holder = FrameLayout(this)
    holder.addView(content, FrameLayout.LayoutParams(FILL, FILL))
    panel.addView(holder, FrameLayout.LayoutParams(FILL, FILL, Gravity.CENTER)); column = holder
    panel.addOnLayoutChangeListener { _, l, _, r, _, _, _, _, _ ->
        // Keep about 72 mixed-case characters per line as text scales.
        val measure = content.paint.measureText("The quick brown fox jumps over the lazy dog.")
        val target = minOf((measure * 72 / 44).toInt() + content.paddingLeft + content.paddingRight, r - l)
        if (holder.layoutParams.width != target) {
            holder.layoutParams = FrameLayout.LayoutParams(target, FILL, Gravity.CENTER)
            if (leaf.open) holder.post { leafMoved(leaf.progress) }
        }
    }
}

internal fun wordCount(value: String): Int {
    var total = 0
    var space = true
    for (letter in value) {
        if (letter.isWhitespace()) space = true
        else if (space) { total++; space = false }
    }
    return total
}

internal fun MainActivity.updateWordCount() {
    val value = doc.text
    work({ wordCount(value) }) { words ->
        if (doc.text === value) count?.text = resources.getQuantityString(R.plurals.word_count, words, words)
    }
}

internal fun MainActivity.askText(direct:Boolean=false) {
    val input = editor ?: run { notice("Select text in the source editor."); return }
    val first = minOf(input.selectionStart, input.selectionEnd)
    val last = maxOf(input.selectionStart, input.selectionEnd)
    if (first < 0 || first == last) { notice("Select the paragraph you want to ask about."); return }
    rememberCursor()
    val before = doc
    val selection = before.text.substring(first, last)
    if(direct) { askSelection(text=selection,end=last);return }
    val paragraph = before.text.substring(before.text.lastIndexOf('\n', first - 1) + 1, last)
    val quoted = paragraph.lineSequence().any { it.trimStart().startsWith(">") }
    services.ask(before, selection, apply = if (quoted) null else { replacement ->
        if (before === doc) {
            prefs.edit { putInt("cursor.${before.id}", first + replacement.length) }
            edit(before.copy(text = before.text.replaceRange(first, last, replacement)))
        } else notice("The source changed. Select the passage again.")
    })
}

internal fun MainActivity.outline() {
    val entries = Regex("""(?m)^#{1,6}\s+[^\n]+""").findAll(doc.text).map { match ->
        match.value to { locateText(match.range.first, match.range.last + 1) }
    }.toList()
    if (entries.isEmpty()) notice("Use # headings to build an outline.") else choices("Outline", entries)
}

internal fun MainActivity.locateText(start: Int, end: Int) {
    if (preview || !textMode) { preview = false; textMode = true; render() }
    editor?.apply { requestFocus(); setSelection(start, end) }
}

internal fun MainActivity.find() {
    val box = column()
    val search = field("Find")
    val replacement = field("Replace with")
    box.mount(search, FILL)
    if (textMode) box.mount(replacement, FILL)
    lateinit var popup: android.app.AlertDialog
    if (textMode) box.mount(button("Replace all") {
        val value = search.text.toString()
        if (value.isNotEmpty() && doc.text.contains(value)) {
            popup.dismiss()
            edit(doc.copy(text = doc.text.replace(value, replacement.text.toString())))
        }
    }, FILL)
    popup = dialog("Find in document", box, "Find") {
        val query = search.text.toString()
        if (query.isBlank()) return@dialog
        val hit = doc.pageText.indexOfFirst { it.contains(query, true) }
        val stroke = doc.strokes.firstOrNull { it.transcript.contains(query, true) }
        val offset = doc.text.indexOf(query, maxOf(0, editor?.selectionEnd ?: 0), true)
            .takeIf { it >= 0 } ?: doc.text.indexOf(query, ignoreCase = true)
        when {
            hit >= 0 && !textMode -> gotoPage(hit) { flashMatch(query) }
            offset >= 0 -> locateText(offset, offset + query.length)
            stroke != null -> follow("folio://stroke/${stroke.id}")
            else -> notice("No match")
        }
    }
}

/** Formatting commands and the citation picker. Inserts at the saved caret. */
internal fun MainActivity.insert() = citePicker()

internal fun MainActivity.follow(url: String) {
    val id = url.substringAfterLast('/')
    saved {
        work({ store.list() }) { docs ->
            val item = docs.firstOrNull { d ->
                when {
                    url.startsWith("folio://doc/") -> d.id == id
                    url.startsWith("folio://excerpt/") -> d.excerpts.any { it.id == id }
                    url.startsWith("folio://stroke/") -> d.strokes.any { it.id == id }
                    else -> false
                }
            }
            if (item == null) {
                notice("Link unresolved. Check the source and Trash.")
                return@work
            }
            val excerpt = item.excerpts.firstOrNull { it.id == id }
            val stroke = item.strokes.firstOrNull { it.id == id }
            if (excerpt != null) openCited(item, excerpt)
            else if (stroke != null) {
                open(item, stroke.page) {
                    if (textMode) toggleText()
                    val dest = sheet
                    dest.post {
                        if (sheet === dest && doc.id == item.id && page == stroke.page && !textMode &&
                            doc.strokes.any { it.id == id && it.page == page }) {
                            dest.focus(listOf(stroke).extent())
                            dest.selected = setOf(id)
                        }
                    }
                }
            } else open(item)
        }
    }
}
