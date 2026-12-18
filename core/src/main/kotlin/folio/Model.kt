package folio

import java.util.UUID
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

fun uid(): String = UUID.randomUUID().toString()
@Serializable data class Point(val x: Float, val y: Float)
@Serializable data class Sample(
    val x: Float, val y: Float, val ms: Long = 0, val pressure: Float? = null,
    val tilt: Float? = null, val orientation: Float? = null
)
@Serializable enum class Tool { PEN, FOUNTAIN, PENCIL, HIGHLIGHTER }
@Serializable data class Stroke(
    val id: String = uid(), val page: Int = 0, val tool: Tool = Tool.PEN,
    val color: Int = 0xff202622.toInt(), val width: Float = 2f,
    val samples: List<Sample> = emptyList(), val outlines: List<List<Point>> = emptyList(),
    val brushVersion: Int = 1, val order: Long = 0, val group: String? = null,
    val transcript: String = "", val link: String? = null,
    val dx: Float = 0f, val dy: Float = 0f, val scale: Float = 1f
)
// Rect coordinates normalized to the displayed, rotated crop box, origin top left.
@Serializable data class Rect(val left: Float, val top: Float, val right: Float, val bottom: Float)
@Serializable data class Excerpt(
    val id: String = uid(), val sourceId: String, val hash: String, val page: Int, val label: String,
    val rects: List<Rect>, val quote: String = "", val context: String = "", val comment: String = "",
    val role: String = "Support", val claim: String = "", val style: String = "Highlight"
)
@Serializable data class Source(
    val author: String = "", val date: String = "", val doi: String = "", val url: String = "",
    val citeKey: String = ""
)
@Serializable enum class Kind { NOTE, DRAFT, PDF, CANVAS }
@Serializable data class Frame(val name: String, val x: Float, val y: Float, val width: Float, val height: Float)
// pageIds names each sheet of a notebook independently of its position. It is written only once a
// notebook's pages have been inserted, moved, duplicated or deleted by a release that knows about it,
// so every earlier revision keeps its exact bytes and its hash. Empty means "as in the history":
// Store.pageIds derives the same names on every device from the shared ancestor.
@OptIn(ExperimentalSerializationApi::class)
@Serializable data class Doc(
    val id: String = uid(), val title: String = "Untitled", val kind: Kind = Kind.NOTE,
    val text: String = "", val project: String = "Inbox", val notebook: String = "",
    val tags: List<String> = emptyList(), val pinned: Boolean = false, val deleted: Boolean = false,
    val localOnly: Boolean = false, val pdfHash: String? = null, val source: Source = Source(),
    val pages: Int = 1, val pageText: List<String> = emptyList(), val bookmarks: List<Int> = emptyList(),
    val strokes: List<Stroke> = emptyList(), val excerpts: List<Excerpt> = emptyList(),
    val frames: List<Frame> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val pageIds: List<String> = emptyList()
)
@Serializable data class Revision(
    val id: String, val doc: Doc, val parents: List<String>, val device: String, val timestamp: Long
)
/** A search result held in memory only. `ink` names the handwriting by stroke IDs, never by position. */
data class Hit(
    val doc: Doc, val snippet: String, val page: Int? = null, val offset: Int? = null,
    val ink: folio.ink.InkTarget? = null
)
/** What a paired device still has to receive from this one. Times are milliseconds since 1970, 0 for never. */
data class PeerState(val pending: Int, val confirmed: Long, val received: Long)
