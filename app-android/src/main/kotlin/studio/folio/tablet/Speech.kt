package studio.folio.tablet

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.View
import folio.*
import java.util.Locale

/** Reads text aloud with the voice installed on the tablet. Two speakers differ in pitch. */
internal class Speaker(private val activity: MainActivity) {
    private var voice: TextToSpeech? = null
    private var ready = false
    private var waiting: (() -> Unit)? = null
    var speaking = false
        private set

    fun say(turns: List<Pair<Boolean, String>>, done: () -> Unit = {}) {
        stop(); speaking = true
        val start = {
            val v = checkNotNull(voice)
            // The engine refuses very long texts, so each sentence group is its own piece.
            val pieces = turns.flatMap { (first, text) -> text.replace(Regex("[*#_`>]"), "").chunkedAtSpaces(900).map { first to it } }.filter { it.second.isNotBlank() }
            v.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { if (id == "folio-${pieces.size - 1}") activity.runOnUiThread { speaking = false; done() } }
                @Deprecated("Deprecated in Java") override fun onError(id: String?) { activity.runOnUiThread { speaking = false; done() } }
            })
            pieces.forEachIndexed { i, (first, text) ->
                val telugu = text.any { it in '\u0c00'..'\u0c7f' }
                v.language = if (telugu) Locale.forLanguageTag("te-IN") else Locale.getDefault().takeIf { v.isLanguageAvailable(it) >= 0 } ?: Locale.US
                v.setPitch(if (first) 1f else 1.28f); v.setSpeechRate(if (first) 1f else 1.06f)
                v.speak(text, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, "folio-$i")
            }
            if (pieces.isEmpty()) { speaking = false; done() }
        }
        if (ready) return start()
        waiting = start
        if (voice == null) voice = TextToSpeech(activity.applicationContext) { status -> activity.runOnUiThread {
            ready = status == TextToSpeech.SUCCESS && voice != null
            if (!ready) { speaking = false; waiting = null; activity.notice("No voice is installed. Add one in the tablet’s Text-to-speech settings."); done() }
            else waiting?.also { waiting = null }?.invoke()
        } }
    }
    fun stop() { waiting = null; speaking = false; runCatching { voice?.stop() } }
    fun close() { stop(); runCatching { voice?.shutdown() }; voice = null; ready = false }
}
internal fun String.chunkedAtSpaces(size: Int): List<String> {
    val out = ArrayList<String>(); var at = 0
    while (at < length) { var end = minOf(length, at + size); if (end < length) end = lastIndexOf(' ', end).takeIf { it > at } ?: end; out += substring(at, end).trim(); at = end }
    return out
}

/** Speech becomes a draft. Only a recognizer that works on the tablet itself is used, so the sound never leaves it. */
@SuppressLint("SetTextI18n")
internal fun MainActivity.voiceNote() {
    if (Build.VERSION.SDK_INT < 31 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {
        dialog("Voice note", label("This tablet has no speech recognition that works offline, and Folio does not send your voice to a service. On a Samsung tablet, install an offline language under Settings ▸ General management ▸ Keyboard or Google voice typing, then try again."))
        return
    }
    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
        dialog("Use the microphone?", label("Folio listens only while the voice note is open and you have pressed Start. The tablet turns the sound into text by itself; no recording is kept."), "Continue") { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 71) }
        return
    }
    val source = doc; val box = column(); var on = false; var written = ""
    val state = label("Press Start and speak.", 14, colors.soft).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    val text = field("What you say appears here", "", true)
    val start = primary("Start") {}
    for (v in listOf(state, text, start)) box.mount(v, FILL)
    val ear = SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
    val ask = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM).putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
    fun listen() = runCatching { ear.startListening(ask) }.onFailure { on = false; start.text = "Start"; state.text = "The microphone could not be used." }
    ear.setRecognitionListener(object : RecognitionListener {
        private fun words(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
        override fun onPartialResults(b: Bundle?) { words(b).takeIf { it.isNotEmpty() }?.let { text.setText(listOf(written, it).filter(String::isNotBlank).joinToString(" ")); text.setSelection(text.text.length) } }
        override fun onResults(b: Bundle?) {
            words(b).takeIf { it.isNotEmpty() }?.let { written = listOf(written, it.replaceFirstChar(Char::uppercase) + ".").filter(String::isNotBlank).joinToString(" "); text.setText(written); text.setSelection(written.length) }
            if (on) listen()
        }
        override fun onError(error: Int) {
            // Silence ends one stretch of listening, not the note.
            if (on && error in listOf(SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) { listen(); return }
            on = false; start.text = "Start"
            state.text = if (Build.VERSION.SDK_INT >= 31 && error in listOf(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE, SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED)) "The offline speech language is not installed on this tablet." else "Listening stopped. Press Start to go on."
        }
        override fun onReadyForSpeech(p: Bundle?) { state.text = "Listening… The sound stays on this tablet." }
        override fun onBeginningOfSpeech() {} ; override fun onRmsChanged(v: Float) {} ; override fun onBufferReceived(b: ByteArray?) {} ; override fun onEndOfSpeech() {} ; override fun onEvent(t: Int, p: Bundle?) {}
    })
    start.setOnClickListener {
        on = !on; start.text = if (on) "Stop" else "Start"
        if (on) { written = text.text.toString().trim(); listen() } else { ear.stopListening(); state.text = "Stopped. You can correct the text before saving." }
    }
    fun keep(then: (Doc) -> Unit) {
        val said = text.text.toString().trim(); if (said.isEmpty()) return notice("There is nothing to save yet.")
        val note = Doc(title = "Voice note · " + java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date()), kind = Kind.DRAFT, project = source.project, localOnly = source.localOnly, text = said)
        work({ store.save(note); store.get(note.id)!! }) { then(it) }
    }
    val after = row(); box.mount(after, FILL)
    val popup = dialog("Voice note", box)
    after.mount(button("Save") { keep { popup.dismiss(); notice("Saved as a new draft"); open(it) } }, 0, WRAP, 1f)
    after.mount(button("Save and make meeting notes") { keep { d -> popup.dismiss(); open(d) { runAi(AiJob("Meeting notes", "Turn this transcript into meeting notes in Markdown: a two-sentence summary, decisions, action items with who and when if it was said, and open questions. Do not invent anything. The transcript may contain recognition mistakes; mark doubtful words with [?].", d.text.take(34_000), listOf(d))) } } }, 0, WRAP, 1f)
    popup.setOnDismissListener { on = false; runCatching { ear.cancel(); ear.destroy() } }
}
