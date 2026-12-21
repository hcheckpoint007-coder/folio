package studio.folio.tablet

import android.text.InputType
import android.text.format.DateUtils
import android.view.Gravity
import android.widget.RadioButton
import folio.answer.Purse
import folio.answer.Reach
import folio.answer.Spent

/** How far Folio may go for an answer, what it may cost, and what it did cost. Nothing here contacts a service. */
internal fun MainActivity.aiLimits(changed: () -> Unit = {}) {
    val box = column(); fun say(t: String, size: Int = Scale.SMALL, shade: Int = colors.soft, top: Int = 0) = box.mount(label(t, size, shade).apply { gravity = Gravity.START; setPadding(0, dp(top), 0, dp(Space.XS)) }, FILL)
    say("How far Folio may go", Scale.CONTROL, colors.ink)
    val all = ArrayList<RadioButton>()
    for (r in Reach.entries) box.mount(RadioButton(this).apply { all += this; text = android.text.SpannableStringBuilder(r.title).apply { val at = length; append("\n${r.says}"); setSpan(android.text.style.ForegroundColorSpan(colors.soft), at, length, 0); setSpan(android.text.style.RelativeSizeSpan(.88f), at, length, 0) }
        textSize = Scale.BODY.toFloat(); setTextColor(colors.ink); minHeight = dp(64); isChecked = r == reach; setOnClickListener { reach = r; all.forEach { it.isChecked = it === this }; changed() } }, FILL)
    val (one, month) = runCatching { purse.limits() }.getOrDefault(0L to 0L); val spent = runCatching { purse.spent() }.getOrNull()
    say("What it may cost", Scale.CONTROL, colors.ink, Space.L)
    say(if (spent == null) "The record of requests cannot be read, so nothing that costs money is sent. Clear it to begin again." else "${Purse.dollars(spent)} of ${Purse.dollars(month)} is used or set aside this month. Plans you already pay for are not counted here.")
    fun money(hint: String, v: Long) = field(hint, java.math.BigDecimal(v).movePointLeft(9).stripTrailingZeros().toPlainString()).apply { inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL; contentDescription = hint }
    say("Most for one request, in dollars", Scale.CAPTION, top = Space.S); val a = money("Most for one request, in dollars", one); box.mount(a, FILL)
    say("Most for a month, in dollars", Scale.CAPTION, top = Space.S); val b = money("Most for a month, in dollars", month); box.mount(b, FILL)
    val loose = runCatching { AiProvider.entries.map { it.label }.filter(purse::allows) }.getOrDefault(emptyList())
    for (r in loose) box.mount(button("Stop allowing unknown cost for $r") { runCatching { purse.allow(r, false) }; notice("$r is asked again only when its cost is known."); changed() }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; setPadding(0, 0, dp(12), 0) })
    say("Kept on this tablet", Scale.CONTROL, colors.ink, Space.L)
    say("Answers are kept so that opening one again costs nothing. Neither they nor this record are synced, exported or backed up.")
    fun left(t: String, go: () -> Unit) = box.mount(button(t, false, go).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; setPadding(0, 0, dp(12), 0) })
    left("Record of requests") { record() }
    left("Clear saved answers") { dialog("Clear saved answers?", label("${shelfOfAnswers.count} answers are kept on this tablet. What you kept in your notes stays there. This cannot be undone.", Scale.CONTROL, colors.ink), "Clear") { work({ shelfOfAnswers.clear() }) { notice("Cleared.") } } }
    left("Clear the record") { dialog("Clear the record of requests?", label("What this month has cost stays as one line, so that your limit still holds.", Scale.CONTROL, colors.ink), "Clear") { work({ purse.clear() }) { notice("Cleared."); changed() } } }
    dialog("Limits and record", box, "Save", aside = true) {
        fun read(f: android.widget.EditText) = f.text.toString().trim().replace(',', '.').toBigDecimalOrNull()?.takeIf { it.signum() >= 0 && it < java.math.BigDecimal(10_000) }?.movePointRight(9)?.toLong()
        val x = read(a); val y = read(b); if (x == null || y == null) notice("Enter an amount in dollars, like 0.25. Your limits stay as they were.") else try { purse.setLimits(x, y); notice("Saved."); changed() } catch (e: folio.answer.OverLimit) { notice(e.message!!) }
    }
}

private fun MainActivity.record() {
    val box = column(); val list = runCatching { purse.entries() }.getOrDefault(emptyList()).asReversed().take(100)
    if (list.isEmpty()) box.mount(label("Nothing has been sent yet.", Scale.CONTROL, colors.soft), FILL)
    for ((i, e) in list.withIndex()) { if (i > 0) box.mount(android.view.View(this).apply { setBackgroundColor(colors.rule) }, FILL, 1)
        val cost = when { e.again -> "Opened again, nothing sent"; e.plan -> "Your plan"; e.state == Spent.State.UNKNOWN -> "Not known, up to ${Purse.dollars(e.reserved)}"; e.state == Spent.State.FREED -> "Not sent"; e.state == Spent.State.FAILED -> "Refused, nothing charged"; e.state == Spent.State.RESERVED -> "On its way, up to ${Purse.dollars(e.reserved)}"; e.actual != null -> Purse.dollars(e.actual!!); e.reserved == 0L -> "Free"; else -> "Up to ${Purse.dollars(e.reserved)}" }
        val size = listOfNotNull(e.input?.let { "$it in" }, e.output?.let { "$it out" }).joinToString(", ").let { if (it.isEmpty()) "" else " · $it tokens" } + (e.ms?.let { " · ${(it + 500) / 1000} s" } ?: "")
        box.mount(label("", Scale.SMALL).apply { text = android.text.SpannableStringBuilder("${e.route}${if (e.model.isEmpty()) "" else " · ${e.model}"}\n").apply { val at = length; append("${DateUtils.formatDateTime(this@record, e.at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL)} · $cost$size"); setSpan(android.text.style.ForegroundColorSpan(colors.soft), at, length, 0) }; gravity = Gravity.START; setPadding(0, dp(8), 0, dp(8)) }, FILL) }
    dialog("Record of requests", box)
}
