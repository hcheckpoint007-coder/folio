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

/** A translucent, bounded layer. No screen copies or blur passes over live ink. */
@Suppress("ViewConstructor")
internal open class Glass(val host: MainActivity, private val deep: Boolean = false) : FrameLayout(host) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style=Paint.Style.STROKE }
    private val dark = host.settings.night
    init {
        setWillNotDraw(false)
        elevation=host.dp(if(deep) 13 else 8).toFloat()
        outlineProvider=object : ViewOutlineProvider() {
            override fun getOutline(v:View,o:Outline) {
                o.setRoundRect(0,0,width,height,min(width,height)/2f)
                o.alpha=if(dark) .78f else 1f
            }
        }
        clipToOutline=true
        setOutlineAmbientShadowColor(if(dark) 0x80212634.toInt() else 0xe029292d.toInt())
        setOutlineSpotShadowColor(if(dark) 0xb333323c.toInt() else if(deep) 0x98343235.toInt() else 0xb8343235.toInt())
    }
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
        super.onSizeChanged(w,h,oldw,oldh)
        if(w*h==0) return
        // The minimized circle uses a slightly cooler, lower material. Blend by
        // proportion so a moving palette never pops between the two.
        val bubble=if(deep) 1f-((max(w,h).toFloat()/min(w,h)-1f)/.9f).coerceIn(0f,1f) else 0f
        elevation=resources.displayMetrics.density*(if(deep) 13f-5f*bubble else if(dark) 8f else 5f)
        val opaque = !isHardwareAccelerated || host.doc.kind==Kind.PDF
        val tint=if(dark) intArrayOf(0xfc464649.toInt(),0xf7292a2d.toInt(),0xf939393d.toInt())
            else intArrayOf(0xfaffffff.toInt(),blendARGB(0xf6fbfbfb.toInt(),0xf6f6f6f6.toInt(),bubble),
                blendARGB(0xf7f6f6f6.toInt(),0xf7ececec.toInt(),bubble),blendARGB(0xf9ffffff.toInt(),0xf9f3f3f3.toInt(),bubble))
        if(opaque) for(i in tint.indices) tint[i]=tint[i] or Color.BLACK
        fill.shader=LinearGradient(0f,0f,0f,h.toFloat(),tint,if(dark) null else floatArrayOf(0f,.12f,.95f,1f),Shader.TileMode.CLAMP)
        val density=resources.displayMetrics.density
        edge.strokeWidth=max(1f,if(!deep && !dark) density*1.45f else density)
        if(dark) edge.color=0x505e6067
        else if(!deep) edge.color=0xeaffffff.toInt()
        else {
            edge.shader=LinearGradient(0f,0f,0f,h.toFloat(),intArrayOf(0x21505050,0x10aaaaaa,
                0x15505050,0xe8ffffff.toInt()),floatArrayOf(0f,.13f,.72f,1f),Shader.TileMode.CLAMP)
        }
        val tall=deep && h>w*1.4f
        // Beside a screen edge the cast shadow has nowhere to go and turns muddy.
        if(!dark && deep) setOutlineSpotShadowColor(if(tall) 0x78343235 else 0x98343235.toInt())
        caps=if(deep) Caps(w.toFloat(),h.toFloat(),density,dark,tall) else null
        invalidateOutline()
    }
    /** Light caught by the rounded ends. Two gradients over the rim, with no blur or extra layer. */
    private class Caps(w:Float,h:Float,density:Float,dark:Boolean,tall:Boolean) {
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply { style=Paint.Style.STROKE }
        private val r=min(w,h)/2f
        private val inset=density*(if(tall) 2f else 1.6f)
        private val bright=density*(if(tall) 2.5f else 1.7f)
        private val shade=if(dark) 0 else 0x09000000
        private val thin=density*.8f
        private val box=RectF(inset,inset,w-inset,h-inset)
        private val strong=if(dark) 0x58ffffff else 0xf6ffffff.toInt()
        private val faint=strong and 0xffffff
        private val first=SweepGradient(if(tall) w/2 else r,if(tall) r else h/2,
            intArrayOf(faint,faint,strong,faint,faint),floatArrayOf(0f,.52f,.63f,.78f,1f))
        private val last=SweepGradient(if(tall) w/2 else w-r,if(tall) h-r else h/2,
            intArrayOf(faint,strong,faint,faint,strong,faint,faint),floatArrayOf(.01f,.12f,.22f,.28f,.38f,.49f,1f))
        fun draw(c:Canvas) {
            if(shade!=0) {
                // A faint inner line gives the bright rim something to stand out from on white paper.
                paint.shader=null;paint.color=shade;paint.strokeWidth=thin
                val t=inset+bright*.5f
                c.drawRoundRect(t,t,box.right+inset-t,box.bottom+inset-t,r-t,r-t,paint)
            }
            paint.color=Color.BLACK;paint.strokeWidth=bright
            paint.shader=first
            c.drawRoundRect(box,r-inset,r-inset,paint)
            paint.shader=last
            c.drawRoundRect(box,r-inset,r-inset,paint)
        }
    }
    private var caps:Caps?=null
    override fun onDraw(canvas:Canvas) {
        val r = min(width,height)/2f
        canvas.drawRoundRect(0f,0f,width.toFloat(),height.toFloat(),r,r,fill)
        val t=edge.strokeWidth/2
        canvas.drawRoundRect(t,t,width-t,height-t,r,r,edge)
        caps?.draw(canvas)
    }
    // Empty material blocks pen input but has no independent button action.
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event:MotionEvent) = true
}

internal val glyphs=mapOf(
    "Undo" to "M8 4L2 10L8 16 M2 10H16C24 10 24 22 16 22H11",
    "Redo" to "M16 4L22 10L16 16 M22 10H8C0 10 0 22 8 22H13",
    "Library and search" to "M2 3H22Q24 3 24 5V19Q24 21 22 21H2Q0 21 0 19V5Q0 3 2 3M8 3V21M3 7H5M3 10H5M3 13H5",
    "Back" to "M16 3L6 12L16 21",
    "Attach PDF" to "M21 13L13 21C5 28 -4 19 3 12L14 1C19 -3 25 3 21 7L10 18C8 20 4 17 7 14L17 4",
    "Markup" to "M4 23L11.5 1Q12 0 12.5 1L20 23M8 13H16M6 18L8 14V23Q12 25 16 23V14L18 18",
    "Share" to "M8 7H4Q3 7 3 9V21Q3 23 5 23H19Q21 23 21 21V9Q21 7 20 7H16 M12 15V0M7 5L12 0L17 5",
    "Quick note" to "M15 3H3Q1 3 1 5V21Q1 23 3 23H20Q22 23 22 21V10 M9 15L21 3M23 1L24 0",
    "Insert" to "M3 12H21M12 3V21"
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
        setOnClickListener { action() }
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
        if(name=="Markup" && isSelected) {
            p.color=0xffffd332.toInt()
            c.drawCircle(0f,0f,size*.375f,p)
        }
        p.color=when {
            name=="Markup" && isSelected -> Color.BLACK
            isFocused -> owner.colors.surface
            owner.settings.night -> Color.WHITE
            else -> Color.BLACK
        }
        val scale=min(owner.dp(27).toFloat(),size*(if(round) .54f*diskScale else if((name=="Undo" || name=="Redo") && parent is Palette) .54f else .44f))/24
        c.scale(scale,scale)
        if(symbol!=null) {
            c.translate(-12f,-12f)
            p.style=Paint.Style.STROKE
            p.strokeWidth=if(round) 2f else if(name=="Markup" || name=="Back") 1.7f else 1.48f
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
    options.add("Save a copy" to { exports() })
    choices("Share",options)
}

// A small downward falloff independent of the platform light position.
// Draw only behind the four fixed header groups. The writing surface and
// animated palette never need a bitmap, blur pass or offscreen layer.
private class HeaderShadows(private val row: LinearLayout) : android.graphics.drawable.Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = row.resources.displayMetrics.density
    override fun draw(canvas: Canvas) {
        for (i in 0 until row.childCount) {
            val group = row.getChildAt(i)
            if (group !is Glass || group.visibility != View.VISIBLE) continue
            val y = density * 4f
            for (step in 5 downTo 1) {
                val inset = step * density * 1.5f
                val radius = group.height * .5f + inset
                paint.color = ((7 - step) shl 24) or 0x17151a
                canvas.drawRoundRect(group.left-inset,group.top+y-inset,
                    group.right+inset,group.bottom+y+inset,radius,radius,paint)
            }
        }
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
    @Deprecated("Drawable opacity is ignored on Android 10 and later")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

internal fun MainActivity.glassHeader() {
    val w = if(split==null) resources.configuration.screenWidthDp else 310
    val h = resources.configuration.screenHeightDp
    val unit = max(48, (w*62f/1586).roundToInt().coerceAtMost(66))
    val wide = w>=790 && split==null
    val gap=dp(if(wide) (w*.0155f).roundToInt() else 5)
    val margin=dp(if(wide) (w*.019f).roundToInt() else 4)
    val height=dp(unit)
    val pad=dp(if(wide) (h*.019f).roundToInt() else 4)
    if (!settings.night) bar.background = HeaderShadows(bar)
    bar.setPadding(margin,pad,margin,dp(12))
    bar.clipChildren=false
    bar.clipToPadding=false
    bar.isBaselineAligned=false
    val navigationExtra=if(wide) dp(11) else 0
    val historyExtra=if(wide) dp(3) else 0
    fun group(vararg views:View):Glass {
        val multi=views.first().tag=="markup"
        val extra=when {
            !wide || views.size==1 -> 0
            multi -> dp(21)
            views.size==2 -> navigationExtra
            else -> historyExtra
        }
        return Glass(this).apply {
            for((i,v) in views.withIndex()) addView(v,FrameLayout.LayoutParams(height,height).apply { leftMargin=(if(multi) extra*(i+1)/4 else extra/2)+i*height })
            layoutParams=LinearLayout.LayoutParams(height*views.size+extra,height)
        }
    }
    bar.addView(group(GlassButton(this,"Library and search"){ library() },GlassButton(this,"Back"){ leaveSurface() }))
    val headerText=if(settings.night) colors.soft else 0xff737373.toInt()
    titleView=label(doc.notebook.ifBlank { doc.project },if(wide) 18 else 15,headerText).apply {
        trimLine()
        typeface=Typeface.DEFAULT
        letterSpacing=.01f
        minHeight=dp(48)
        gravity=Gravity.CENTER_VERTICAL
        setPadding(if(wide) gap-dp(4) else gap,0,0,0)
        contentDescription=getString(R.string.open_details,doc.title)
        clickable { metadata() }
        setOnLongClickListener { pagePicker();true }
    }
    val showUndo = w>=510 && split==null
    val showShare = w>=450 && split==null
    val compose=w>=355
    val right = (if(showUndo) 3*height+gap+historyExtra else 0)+
        (if(showShare)3 else 2)*height+(if(wide)dp(21) else 0)+(if(compose) gap+height else 0)
    val left = 2*height+navigationExtra
    val centerSpace = dp(w)-2*(margin+right+gap)
    val dateWidth=when { wide && centerSpace>dp(180) -> min(centerSpace,dp(330)); w>=645 -> dp(112); else -> 0 }
    if(dateWidth>dp(120)) bar.mount(requireNotNull(titleView),max(0,(dp(w)-dateWidth)/2-margin-left))
    else bar.mount(requireNotNull(titleView),0,WRAP,1f)
    status=label("",if(wide)18 else 14,headerText).apply {
        trimLine()
        typeface=Typeface.DEFAULT
        letterSpacing=-.01f
        if(wide) setPadding(0,dp(2),0,0)
        minHeight=dp(48)
        gravity=Gravity.CENTER
        clickable { statusAction() }
    }
    if(dateWidth>0) {
        bar.mount(requireNotNull(status),dateWidth,height)
        bar.mount(View(this),0,1,1f)
    }
    undoButton=GlassButton(this,"Undo"){undo()}
    redoButton=GlassButton(this,"Redo"){undo(true)}
    if(showUndo) {
        bar.addView(group(undoButton!!,redoButton!!,GlassButton(this,"Attach PDF"){pick(false)}))
        bar.mount(View(this),gap,1)
    }
    val markup=GlassButton(this,"Markup") {
        markupOn=!markupOn
        prefs.edit { putBoolean("markup",markupOn) }
        sheet.readOnly=!markupOn || !paperReady
        sheet.lockNote=lockNote()
        // Markup on with the pan tool selected would still not write. Turning it on means writing.
        if(markupOn && settings.mode==Mode.PAN) settings.mode=Mode.WRITE
        dismissInspector()
        clearSelection()
        bar.findViewWithTag<View>("markup").isSelected=markupOn
        penShelf()
    }.apply {tag="markup";isSelected=markupOn}
    markupButton=markup
    val more=GlassButton(this,"More actions"){more()}
    overflowAnchor=more
    bar.addView(if(showShare) group(markup,GlassButton(this,"Share"){sharePage()},more) else group(markup,more))
    if(compose) {
        bar.mount(View(this),gap,1)
        creationAnchor=GlassButton(this,"Quick note"){quickCreate()}.apply { setOnLongClickListener { creationPalette(it);true } }
        bar.addView(group(creationAnchor!!))
    }
    panel.addView(bar,FrameLayout.LayoutParams(FILL,WRAP))
}

internal fun MainActivity.refreshDate() {
    val value=noteTime
    if(value<=0L || textMode) return
    val view=status ?: return
    val format=when {
        (view.layoutParams?.width ?: 0) in 1..dp(125) -> "HH:mm"
        resources.configuration.fontScale>1.2f || view.width in 1..dp(240) -> "d MMM yyyy"
        else -> "d MMMM yyyy 'at' h:mm a"
    }
    view.text=SimpleDateFormat(format,Locale.getDefault()).format(Date(value))
}
