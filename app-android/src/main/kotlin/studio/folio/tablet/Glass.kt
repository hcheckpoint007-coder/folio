package studio.folio.tablet

import android.content.Intent
import androidx.core.content.edit
import android.graphics.*
import android.view.*
import android.widget.*
import androidx.core.graphics.ColorUtils.blendARGB
import androidx.core.graphics.PathParser
import androidx.core.content.FileProvider
import folio.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.*
import folio.design.Symbols

/** The agreed glass as a view with controls on it: the page is bent at its rim, the controls on top are not. Its shadow is the system's own. */
@Suppress("ViewConstructor")
internal open class Glass(val host: MainActivity, surface: folio.design.Glass.Surface = folio.design.Glass.Surface.SHELF) : FrameLayout(host) {
    /** The surface itself. It can lie between whole pixels while it moves; the view around it cannot. */
    protected val tray=RectF()
    protected val pane=Pane(this,surface).apply { shade=false }
    private val edge=android.graphics.Rect()
    /** How it was drawn last, for tests and for the laboratory. */
    var tier=Tier.TINTED
        private set
    init {
        setWillNotDraw(false)
        elevation=host.dp(7).toFloat()
        outlineProvider=object : ViewOutlineProvider() { override fun getOutline(v:View,o:Outline) { tray.round(edge);o.setRoundRect(edge,min(tray.width(),tray.height())/2f);o.alpha=1f } }
        clipToOutline=true
        val tone=if(host.settings.night) 0xff000000.toInt() else 0xff203751.toInt()
        setOutlineAmbientShadowColor(tone);setOutlineSpotShadowColor(tone)
    }
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) { super.onSizeChanged(w,h,oldw,oldh);if(w*h>0) { body(0f,0f,w.toFloat(),h.toFloat());invalidate() } }
    protected fun body(l:Float,t:Float,r:Float,b:Float) { tray.set(l,t,r,b);invalidateOutline() }
    override fun onDraw(canvas:Canvas) { tier=pane.draw(canvas,tray.left,tray.top,tray.right,tray.bottom,host.settings.night,host.tier(),page(),host.ground()) }
    /** In a window of its own, as in Settings or the library, there is no page behind it, and it must not show one. */
    protected fun page():View?=if(rootView===host.window.decorView) host.seenThrough() else null
    // Empty material blocks pen input but has no independent button action.
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event:MotionEvent)=if(isClickable) super.onTouchEvent(event) else true
}
/** What may be seen through the instruments: the page that is being worked on, and never a window, a sign-in or another app. */
internal fun MainActivity.seenThrough():View?=if(pageReady && !textMode && rooms.at==Room.WRITE && rooms.seen(Room.WRITE)>.98f) sheet else null


internal val glyphs=mapOf(
    "Undo" to Symbols.paths.getValue("Undo"),
    "Redo" to Symbols.paths.getValue("Redo"),
    "Library and search" to Symbols.paths.getValue("Library"),
    "Back" to "M16 3L6 12L16 21",
    "Attach PDF" to "M21 13L13 21C5 28 -4 19 3 12L14 1C19 -3 25 3 21 7L10 18C8 20 4 17 7 14L17 4",
    "Markup" to "M4 23L11.5 1Q12 0 12.5 1L20 23M8 13H16M6 18L8 14V23Q12 25 16 23V14L18 18",
    "Share" to Symbols.paths.getValue("Share"),
    "Ask Folio" to Symbols.paths.getValue("Intelligence"),
    "Quick note" to Symbols.paths.getValue("New note"),
    "Insert" to Symbols.paths.getValue("Insert")
)
@Suppress("ViewConstructor")
internal class GlassButton(private val owner:MainActivity, private val name:String, private val round:Boolean=false,
                           action:()->Unit):View(owner) {
    var diskScale=.8f
    var centerX=.5f
    var centerY=.5f
    private val symbol=glyphs[name]?.let { PathParser.createPathFromPathData(it) }
    private val p=Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND }
    init {
        contentDescription=name
        tooltipText=name
        isFocusable=true
        setOnClickListener { Origin.note(this);action() }
        if(!round) gives(.88f)
        if(round) {
            outlineProvider=object:ViewOutlineProvider() {
                override fun getOutline(view:View,outline:Outline) {
                    val r=(min(view.width,view.height)*diskScale/2f).toInt()
                    val x=(view.width*centerX).roundToInt()
                    val y=(view.height*centerY).roundToInt()
                    outline.setOval(x-r,y-r,x+r,y+r)
                }
            }
            elevation=1.6f*resources.displayMetrics.density
        }
    }
    override fun getAccessibilityClassName()=Button::class.java.name
    override fun onDraw(c:Canvas) {
        val size=min(width,height).toFloat()
        c.translate(width*centerX,height*centerY)
        p.style=Paint.Style.FILL
        if(round) {
            p.color=if(owner.settings.night) 0xff434449.toInt() else 0xfff9f9f9.toInt()
            c.drawCircle(0f,0f,size*diskScale/2f,p)
            p.style=Paint.Style.STROKE;p.color=0x16000000;p.strokeWidth=1f
            c.drawCircle(0f,0f,size*diskScale/2f,p)
            p.style=Paint.Style.FILL
        }
        if(isFocused || isPressed || isHovered) {
            p.color=if(isFocused) owner.colors.accent else 0x30808080
            c.drawCircle(0f,0f,size*(if(centerY==.5f) .49f else .34f),p)
        }
        p.color=when {
            isFocused -> owner.colors.surface
            else -> owner.colors.ink
        }
        val scale=min(owner.dp(27).toFloat(),size*(if(round) .54f*diskScale else if((name=="Undo" || name=="Redo") && parent is Palette) .54f else .44f))/24
        c.scale(scale,scale)
        if(symbol!=null) {
            c.translate(-12f,-12f)
            p.style=Paint.Style.STROKE
            p.strokeWidth=Symbols.WEIGHT
            c.drawPath(symbol,p)
        } else for(i in -1..1) c.drawCircle(i*9f,0f,2.25f,p)
    }
}

internal fun MainActivity.sharePage() {
    val source=doc
    val chosen=page
    val ink=source.strokes.filter { it.page==chosen }
    val options=mutableListOf<Pair<String,()->Unit>>()
    if(ink.isNotEmpty()) options.add("Share page ink as PNG" to {
        work({
            val dir=File(cacheDir,"selected").apply { mkdirs() }
            dir.listFiles()?.filter { System.currentTimeMillis()-it.lastModified()>3600000 }?.forEach { it.delete() }
            val file=File.createTempFile("ink-", ".png",dir)
            val bitmap=ink.raster()
            try { file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) } }
            finally { bitmap.recycle() }
            FileProvider.getUriForFile(this,"$packageName.selection",file)
        }) { uri ->
            if(source===doc) startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type="image/png"
                putExtra(Intent.EXTRA_STREAM,uri)
                clipData=android.content.ClipData.newRawUri("Page ink",uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            },"Share ink"))
        }
    })
    if(source.text.isNotBlank()) options.add("Share document text" to {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type="text/plain";putExtra(Intent.EXTRA_TEXT,source.text)
        },"Share text"))
    })
    // What another app is given leaves Folio, so a private note is asked about first. Save a copy asks for itself.
    choices("Share",options.map { (name,go)->name to { leaving(source,go) } }+("Save a copy" to { exports() }))
}
/** What lies behind the header: the paper of a note, or the desk around a paper. */
internal fun MainActivity.ground()=if(doc.kind==Kind.PDF) colors.desk else settings.paperColor(doc.kind)
/** Whether signs on that ground have to be light. */
internal fun MainActivity.groundDark()=if(doc.kind==Kind.PDF) settings.night else settings.darkPaper(doc.kind)

internal fun MainActivity.glassHeader() {
    bar=Header(this).apply { layoutDirection=reading };stageFrame.addView(bar,FrameLayout.LayoutParams(FILL,FILL))
    titleView=bar.name;status=bar.note;undoButton=bar.steps.undo;redoButton=bar.steps.redo;overflowAnchor=bar.more
    titleView?.text=doc.title.ifBlank { "Untitled" };bar.say()
}

/** Off, the page is only read: nothing a pen does marks it, and the shelf is put away. */
internal fun MainActivity.setMarkup(on:Boolean) {
    markupOn=on
    prefs.edit { putBoolean("markup",markupOn) }
    sheet.readOnly=!markupOn || !paperReady
    sheet.lockNote=lockNote()
    // Markup on with the pan tool selected would still not write. Turning it on means writing.
    if(markupOn && settings.mode==Mode.PAN) settings.mode=Mode.WRITE
    dismissInspector()
    clearSelection()
    penShelf()
    if(comfortable) header?.requestLayout()
}

internal fun MainActivity.refreshDate() {
    val view=status ?: return
    val pages=if(!textMode && doc.kind!=folio.Kind.CANVAS && doc.pages>1) "${page+1} of ${doc.pages}  \u00b7  " else ""
    if(textMode || noteTime<=0L) { if(pages.isNotEmpty()) view.text=pages.removeSuffix("  \u00b7  ");return }
    view.text=pages+SimpleDateFormat(if(resources.configuration.fontScale>1.2f) "d MMM" else "d MMMM yyyy, h:mm a",Locale.getDefault()).format(Date(noteTime))
    header?.say()
}
