package studio.folio.tablet

import android.content.Context
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.MlKit
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.vision.digitalink.recognition.*
import folio.ink.HandwritingLines
import folio.Stroke
import folio.Tool
import java.util.concurrent.*

/** All calls happen on a separate worker, never on the database or input thread. */
internal object Cursive {
    private var ready = false
    val worker = ThreadPoolExecutor(1,1,30,TimeUnit.SECONDS,ArrayBlockingQueue(2)).apply {
        allowCoreThreadTimeOut(true)
    }
    @Synchronized private fun init(context: Context) {
        if (!ready) {
            MlKit.initialize(context.applicationContext)
            ready = true
        }
    }
    enum class Action { READ, INSTALL, REMOVE }
    fun model(tag: String): DigitalInkRecognitionModel {
        val id = requireNotNull(DigitalInkRecognitionModelIdentifier.fromLanguageTag(tag))
        return DigitalInkRecognitionModel.builder(id).build()
    }

    fun ink(input: List<Stroke>, originX: Float = 0f, originY: Float = 0f): Ink {
        require(input.size in 1..500 && input.sumOf { it.samples.size.toLong() } <= 100_000)
        val out = Ink.builder()
        var tick = 0L
        for (s in input.sortedBy { it.order }) {
            if (s.tool == Tool.HIGHLIGHTER || s.samples.isEmpty()) continue
            val path = Ink.Stroke.builder()
            val base = tick
            for (p in s.samples) {
                tick = maxOf(tick+1, base+p.ms.coerceIn(0,3_600_000))
                path.addPoint(Ink.Point.create(p.x*s.scale+s.dx-originX,p.y*s.scale+s.dy-originY,tick))
            }
            out.addStroke(path.build())
            tick += 60
        }
        require(tick > 0)
        return out.build()
    }

    internal fun readLine(client: DigitalInkRecognizer, line: List<Stroke>): List<String> {
        val raw = Tasks.await(client.recognize(ink(line)),30,TimeUnit.SECONDS).candidates
            .map { it.text.trim() }.filter { it.isNotEmpty() }.distinct()
        // Preserve the unassisted top reading. Ask for another reading with an
        // explicit line box so case and small marks have a usable size reference.
        var left = Float.POSITIVE_INFINITY
        var top = Float.POSITIVE_INFINITY
        var right = Float.NEGATIVE_INFINITY
        var bottom = Float.NEGATIVE_INFINITY
        for (s in line) for (p in s.samples) {
            val x = p.x*s.scale+s.dx
            val y = p.y*s.scale+s.dy
            left = minOf(left,x); right = maxOf(right,x)
            top = minOf(top,y); bottom = maxOf(bottom,y)
        }
        val pad = (bottom-top)*.15f
        if (pad <= .001f || right <= left) return raw.take(5)
        val boxed = try {
            // A lasso can start anywhere. Never assume the preceding notebook
            // text belongs to this line, or feed unselected content to the SDK.
            val context = RecognitionContext.builder().setPreContext("").setWritingArea(
                WritingArea(right-left + 2*pad,bottom-top + 2*pad)).build()
            val offset = ink(line,left-pad,top-pad)
            Tasks.await(client.recognize(offset,context),10,TimeUnit.SECONDS).candidates
                .map { it.text.trim() }.filter { it.isNotEmpty() }
        } catch (_: ExecutionException) { emptyList() }
          catch (_: TimeoutException) { emptyList() }
          catch (_: IllegalArgumentException) { emptyList() }
        return (raw.take(1) + boxed.take(1) + raw.take(3) + boxed + raw).distinct().take(5)
    }

    /** Never downloads. Background search asks this before reading anything. */
    fun installed(context: Context, tag: String): Boolean {
        init(context)
        return Tasks.await(RemoteModelManager.getInstance().isModelDownloaded(model(tag)), 30, TimeUnit.SECONDS)
    }

    /** Only ever called from a button the person pressed. */
    fun install(context: Context, tag: String) {
        init(context)
        Tasks.await(RemoteModelManager.getInstance().download(model(tag), DownloadConditions.Builder().build()), 150, TimeUnit.SECONDS)
    }

    fun client(context: Context, tag: String): DigitalInkRecognizer {
        init(context)
        return DigitalInkRecognition.getClient(DigitalInkRecognizerOptions.builder(model(tag)).build())
    }

    // A null result means the language is absent. READ never starts a download.
    fun run(context: Context, tag: String, strokes: List<Stroke>, action: Action): List<String>? {
        init(context)
        val model = model(tag)
        val manager = RemoteModelManager.getInstance()
        if (action == Action.REMOVE) {
            Tasks.await(manager.deleteDownloadedModel(model),30,TimeUnit.SECONDS)
            return emptyList()
        }
        if (!Tasks.await(manager.isModelDownloaded(model),90,TimeUnit.SECONDS)) {
            if (action != Action.INSTALL) return null
            Tasks.await(manager.download(model,DownloadConditions.Builder().build()),150,TimeUnit.SECONDS)
        }
        require(strokes.size in 1..500 && strokes.sumOf { it.samples.size.toLong() } <= 100_000)
        val lines = HandwritingLines.split(strokes)
        DigitalInkRecognition.getClient(DigitalInkRecognizerOptions.builder(model).build()).use { client ->
            return HandwritingLines.alternatives(lines.map { readLine(client,it) })
        }
    }
}

internal fun MainActivity.cursiveOptions(box: LinearLayout, strokes: List<Stroke>, field: EditText) {
    box.mount(label("Cursive recognition",17).apply {
        isAccessibilityHeading = true
        setPadding(0,dp(16),0,dp(4))
    }, FILL)
    box.mount(label("ML Kit reads ink on this tablet. Each language needs one download. Google receives SDK usage metrics. Your ink stays here.",14,colors.soft), FILL)
    val status = label("",14,colors.soft)
    status.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    box.mount(status,FILL)
    val choices = column()
    var busy = false
    val languages = column()
    fun perform(tag: String, language: String, action: Cursive.Action) {
        if (busy) return
        busy = true
        languages.visibility = View.GONE
        choices.removeAllViews()
        status.text = when(action) {
            Cursive.Action.INSTALL -> "Downloading $language…"
            Cursive.Action.READ -> "Checking $language handwriting…"
            Cursive.Action.REMOVE -> "Removing $language…"
        }
        val context = applicationContext
        try {
            Cursive.worker.execute {
                val result = runCatching { Cursive.run(context,tag,strokes,action) }
                runOnUiThread {
                    busy = false
                    languages.visibility = View.VISIBLE
                    if (isDestroyed || !box.isAttachedToWindow) return@runOnUiThread
                    val values = result.getOrNull()
                    status.text = when {
                        result.isFailure -> "Could not finish. Check your connection for downloads, or select a shorter line. Your ink is safe."
                        action == Cursive.Action.REMOVE -> "$language removed from this tablet."
                        values == null -> "$language is not installed. Download it once to recognize handwriting offline."
                        values.isEmpty() -> "No reading found. Try a shorter handwritten line."
                        else -> "$language · Choose a suggestion, then check the text before saving."
                    }
                    if (result.isFailure || action == Cursive.Action.REMOVE) return@runOnUiThread
                    if (values == null) {
                        choices.mount(button("Download $language and read") {
                            perform(tag,language,Cursive.Action.INSTALL)
                        },FILL)
                    } else {
                        for (value in values) choices.mount(button(value) {
                            field.setText(value)
                            field.setSelection(field.length())
                            field.requestFocus()
                        },FILL)
                        choices.mount(button("Remove $language model…") {
                            dialog("Remove $language?",label("You will need to download it again to use it."),"Remove") {
                                perform(tag,language,Cursive.Action.REMOVE)
                            }
                        },FILL)
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            busy = false
            languages.visibility = View.VISIBLE
            status.setText(R.string.language_busy)
        }
    }
    languages.mount(button("Read English") { perform("en-US","English",Cursive.Action.READ) },FILL)
    languages.mount(button("Read తెలుగు") { perform("te","Telugu",Cursive.Action.READ) },FILL)
    box.mount(languages,FILL)
    box.mount(choices,FILL)
}
