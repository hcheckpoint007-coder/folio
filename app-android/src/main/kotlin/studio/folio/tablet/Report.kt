package studio.folio.tablet

import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.RadioButton
import android.widget.RadioGroup
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * Tells the people behind Folio that something an AI wrote is harmful or wrong, without leaving Folio. A report holds the words that
 * stand in its window, a reason, the name of the model and Folio's version. It never holds the question, a note, a title or who reports.
 * It counts as received only when the other side says so and names it. A build without an address for reports does not offer this.
 */
internal object Reports {
    enum class Reason(val title: String) {
        HARM("Harmful or dangerous"), HATE("Hateful or harassing"), SEXUAL("Sexual"), PERSON("About a real person"), FALSE("Wrong or made up"), OTHER("Something else")
    }
    sealed interface Outcome { data class Received(val number: String) : Outcome; data object Refused : Outcome; data object Unreached : Outcome }

    const val MOST = 8_000
    private val json = "application/json; charset=utf-8".toMediaType()
    private val number = Regex("[A-Za-z0-9-]{4,40}")

    /** Where reports go. Only an https address counts. */
    @Volatile var address: String? = usable(BuildConfig.REPORT_URL)
    /** A build for a store offers generated answers only together with a way to report them. */
    val mayGenerate get() = !store || address != null
    @Volatile var store = BuildConfig.STORE

    fun usable(url: String) = url.toHttpUrlOrNull()?.takeIf { it.isHttps }?.toString()

    /** [id] lets the other side drop a repeat when its first answer was lost. It is new for every window and says nothing about anyone. */
    fun body(words: String, reason: Reason, model: String, id: String) = JSONObject().put("kind", "ai-answer").put("id", id).put("reason", reason.name.lowercase())
        .put("text", words.trim().take(MOST)).put("model", model.take(120)).put("folio", BuildConfig.VERSION_NAME).toString()

    /** Anything but a clear confirmation with a number is not a receipt. */
    fun read(code: Int, reply: String): Outcome {
        if (code !in 200..299) return Outcome.Refused
        val o = runCatching { JSONObject(reply) }.getOrNull() ?: return Outcome.Refused
        val named = o.optString("number"); return if (o.optBoolean("received") && number.matches(named)) Outcome.Received(named) else Outcome.Refused
    }

    /** Sends once and never by itself again. Off the main thread. */
    @Volatile var send: (String, String) -> Outcome = { to, what ->
        try {
            AiHttp.http.newCall(Request.Builder().url(to).post(what.toRequestBody(json)).build()).execute().use { r ->
                read(r.code, r.body?.source()?.let { s -> s.request(4096); s.buffer.snapshot(minOf(s.buffer.size, 4096L).toInt()).utf8() }.orEmpty())
            }
        } catch (_: java.io.IOException) { Outcome.Unreached }
    }
}

/** Shows what would be sent, word for word, to be shortened first. Null where this build has no address. */
internal fun MainActivity.reportAnswer(words: String, model: String): AlertDialog? {
    val to = Reports.address ?: return null
    if (words.isBlank()) return null
    val box = column()
    val reasons = RadioGroup(this)
    for (r in Reports.Reason.entries) reasons.addView(RadioButton(this).apply { id = View.generateViewId(); text = r.title; tag = r; textSize = 16f; minHeight = dp(48); setTextColor(colors.ink) })
    box.mount(label("What is wrong with it?", 14, colors.soft), FILL); box.mount(reasons, FILL)
    box.mount(label("This text is sent. Remove whatever nobody else should read.", 14, colors.soft).apply { setPadding(0, dp(16), 0, 0) }, FILL)
    val text = field("The part to report", words.trim().take(Reports.MOST), true).apply { filters = arrayOf(android.text.InputFilter.LengthFilter(Reports.MOST)) }; box.mount(text, FILL)
    if (words.trim().length > Reports.MOST) box.mount(label("Only the first ${"%,d".format(Reports.MOST)} characters fit.", 13, colors.soft), FILL)
    box.mount(label("With it go the reason, the name of the model ($model), Folio’s version and a random number for this report. Your question, your notes and who you are do not.", 13, colors.soft).apply { setPadding(0, dp(12), 0, dp(12)) }, FILL)
    val state = label("", 14, colors.ink).apply { visibility = View.GONE; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    var busy = false; val id = java.util.UUID.randomUUID().toString(); val main = Handler(Looper.getMainLooper())
    fun say(s: String) { state.text = s; state.visibility = View.VISIBLE }
    // What was asked for has been done: the request goes.
    reasons.setOnCheckedChangeListener { _, _ -> if (!busy) state.visibility = View.GONE }
    lateinit var go: android.widget.TextView
    go = primary("Send report") {
        val reason = reasons.findViewById<View>(reasons.checkedRadioButtonId)?.tag as? Reports.Reason
        if (busy) return@primary
        if (reason == null) return@primary say("Choose a reason first.")
        if (text.text.isBlank()) return@primary say("Leave the words this is about.")
        busy = true; go.isEnabled = false; text.isEnabled = false; say("Sending…"); val what = Reports.body(text.text.toString(), reason, model, id); val send = Reports.send
        Thread({
            val came = send(to, what)
            main.post {
                if (isDestroyed) return@post
                busy = false
                // The window may have been closed meanwhile. The report went all the same, and its number is needed to have it deleted.
                if (!state.isAttachedToWindow) return@post notice(if (came is Reports.Outcome.Received) "Your report was received. Its number is ${came.number}." else "Your report was not confirmed.")
                when (came) {
                    is Reports.Outcome.Received -> { say("Received. Its number is ${came.number}. Name it if you want the report deleted."); go.visibility = View.GONE; reasons.visibility = View.GONE }
                    Reports.Outcome.Refused -> { go.isEnabled = true; text.isEnabled = true; say("Folio got no confirmation that it was taken. Your text is still here.") }
                    Reports.Outcome.Unreached -> { go.isEnabled = true; text.isEnabled = true; say("It could not be sent, or no answer came back. Check the connection and try again.") }
                }
            }
        }, "report").start()
    }
    box.mount(state.apply { setPadding(0, 0, 0, dp(12)) }, FILL); box.mount(go, FILL); box.mount(View(this), 1, dp(8))
    return dialog("Report this answer", box)
}
