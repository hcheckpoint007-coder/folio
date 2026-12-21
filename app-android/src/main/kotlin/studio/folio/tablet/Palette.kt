package studio.folio.tablet

import android.graphics.*
import android.view.*
import android.widget.*
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import folio.motion.Role
import folio.motion.Springs
import folio.PageEdit
import folio.Tool
import folio.Kind
import kotlin.math.*

private val slots=intArrayOf(0,3,2,-1,-1,-1,1,-1)
/** What can lie in the first place of the agreed shelf. */
private val PENS=listOf(0,1)
private const val TEXT=7
private val hues=folio.design.Inks.presets.toIntArray()
private val names=folio.design.Inks.names+"Spectrum"
/** The six inks one tap away, and the five widths. */
private val quick=folio.design.Inks.quick
private val widths=folio.design.Inks.widths
/** What an ink is called, the six by the shelf first. */
private fun inkName(rgb:Int):String? { val c=rgb or Color.BLACK;return quick.firstOrNull { it.second==c }?.first ?: penColors.firstOrNull { it.first==c }?.second ?: names.getOrNull(hues.indexOf(c)) }
private fun MainActivity.chosen()=prefs.getInt("favorite",0)

// The agreed shelf (Porcelain XL), in dp: 560 by 128, four tools 110 apart from 64, a line at 452, the ink at 480 and a grip at 532; alone the pen
// is a circle of 112. Every instrument is seen whole inside a lens of 112. Where a window is too narrow a tool goes before anything is made smaller;
// only where even two tools do not fit is the drawing scaled, by [Form.ratio]. The larger shelf with every tool on it stays for those who want it.
internal const val COMFORTABLE="comfortableControls"
internal const val SHELF=128
internal const val SHELF_LONG=560
internal const val MINI=112
internal const val SWATCH=24
private const val LENS=112f
private const val DRAWN=560f
private const val FIRST=64f
/** The line before the ink stands 3 past halfway to the next place: at 452 with four tools. */
private const val RULE=3f
/** From the line to the ink, and from the end to the grip. */
private const val WELL=28f
private const val GRIP=28f
/** From one tool to the next, as drawn. */
private const val PITCH=110f
/** How long the shelf is with [tools] tools, in dp. */
internal fun shelfLength(tools:Int)=DRAWN-(4-tools)*PITCH
/** The most tools a shelf [room] dp long can hold without making anything smaller; never fewer than two. */
internal fun toolsFor(room:Float)=(4 downTo 2).firstOrNull { shelfLength(it)<=room+.5f } ?: 2
private const val FOURTH="shelf.fourth"
internal val MainActivity.comfortable get()=prefs.getBoolean(COMFORTABLE,false)
internal fun MainActivity.useComfortable(on:Boolean) {
    dismissInspector()
    prefs.edit { putBoolean(COMFORTABLE,on) }
    penShelf();header?.requestLayout()
}
private fun MainActivity.activeNib()=when(settings.mode) {
    Mode.ERASE,Mode.CUT -> 3
    Mode.LASSO -> 4
    Mode.RULER -> 5
    else -> slots.indexOf(chosen()).coerceAtLeast(0)
}
/** The tool in the third place. It starts as the pencil and can be another one; what someone has put there stays. A lasso or ruler from the menu stands there while it is used. */
internal var MainActivity.fourth:Int
    get()=prefs.getInt(FOURTH,6)
    set(v) { prefs.edit { putInt(FOURTH,v) };penShelf() }
private fun MainActivity.shelfTools():List<Int> {
    val now=activeNib()
    if(now in PENS && prefs.getInt("shelf.pen",0)!=now) prefs.edit { putInt("shelf.pen",now) }
    // Where something else has been put in the third place, the pencil stands in the first while it is used.
    val pen=if(now in PENS || now==6 && fourth!=6) now else prefs.getInt("shelf.pen",0).takeIf { it in PENS } ?: 0
    return listOf(pen,2,if(now==4 || now==5) now else fourth,3)
}
internal fun MainActivity.toggleAuto() {
    autoHide=!autoHide
    prefs.edit { putBoolean("autoHide",autoHide) }
    notice(if(autoHide) "Palette will minimize after writing" else "Palette stays open")
}
internal fun MainActivity.minimize(value:Boolean) {
    dismissInspector()
    collapsed=value
    prefs.edit { putBoolean("collapsed",value) }
    penShelf()
    if(comfortable) header?.requestLayout()
}
internal fun MainActivity.penShelf() {
    if(textMode || panel.width==0 || panel.height==0) return
    if(!markupOn) { shelf?.visibility=View.INVISIBLE;return }
    val tray=(shelf as? Palette) ?: Palette(this).also {
        shelf=it
        panel.addView(it,FrameLayout.LayoutParams(1,1))
    }
    tray.visibility=if(selectionBar==null) View.VISIBLE else View.INVISIBLE
    tray.arrange()
    updateState()
}
/** One of the eight instruments, by the place it has on the shelf. */
private fun MainActivity.take(i:Int) {
    val slot=slots.getOrElse(i) { -1 }
    when {
        slot>=0 -> { prefs.edit { putInt("favorite",slot) };settings.preset=favorite(slot);chooseMode(Mode.WRITE) }
        i==3 -> chooseMode(if(prefs.getBoolean("partial",false)) Mode.CUT else Mode.ERASE)
        i==TEXT -> toggleText()
        i==4 -> chooseMode(Mode.LASSO)
        else -> chooseMode(if(settings.mode==Mode.RULER) Mode.WRITE else Mode.RULER)
    }
}
/** The shelf opened out: every instrument as it looks and writes, and how the shelf itself behaves. */
private fun MainActivity.paletteOptions() {
    val box=column();lateinit var sheet:android.app.AlertDialog;val edge=dp(Space.S)
    fun part(name:String)=box.mount(label(name,Scale.CAPTION,colors.soft).apply { setPadding(edge,dp(Space.M),edge,dp(4));ViewCompat.setAccessibilityHeading(this,true) },FILL)
    for(four in listOf(0,1,6,2,3,4,5,TEXT).chunked(4)) box.mount(row().apply { for(i in four) addView(Instrument(this@paletteOptions,i) { sheet.dismiss();take(i) },LinearLayout.LayoutParams(0,dp(74),1f)) },FILL)
    // How the pen in use writes, as a real line, and the inks used last.
    val inks=(recentInks()+hues.toList()).distinct().take(3);box.mount(row().apply { gravity=Gravity.CENTER_VERTICAL;setPadding(edge,dp(6),0,0)
        addView(Written(this@paletteOptions) { sheet.dismiss();customize(chosen()) },LinearLayout.LayoutParams(0,dp(48),1f))
        for(c in inks) addView(Pigment(this@paletteOptions,c) { useInk(c);sheet.dismiss() },LinearLayout.LayoutParams(dp(48),dp(48))) },FILL)
    val places=listOf("bottom","left","right","top")
    part("Where the shelf lies");box.mount(well(listOf("Bottom","Left","Right","Top"),"Where the shelf lies",{ places.indexOf(side()).coerceAtLeast(0) }) { n -> sheet.dismiss();setDock(places[n]) }.first,FILL)
    part("Its third key");val fourths=listOf(6,TEXT,4,5);box.mount(well(listOf("Pencil","Text","Lasso","Ruler"),"Its third key",{ fourths.indexOf(fourth).coerceAtLeast(0) }) { n -> fourth=fourths[n] }.first,FILL)
    fun flip(name:String,on:Boolean,act:() -> Unit)=switch(name,on).apply { textSize=Scale.CONTROL.toFloat();setPadding(edge,0,0,0);setOnCheckedChangeListener { _,_->act() } }
    box.mount(View(this),1,dp(Space.S));box.mount(flip("Small after writing",autoHide) { toggleAuto() },FILL);box.mount(flip("All tools on the shelf",comfortable) { sheet.dismiss();useComfortable(!comfortable) },FILL)
    for((name,go) in listOf<Pair<String,() -> Unit>>("Insert" to { insertOptions() },"More writing tools" to { toolMenu() })) box.mount(button(name) { sheet.dismiss();go() }.apply { gravity=Gravity.START or Gravity.CENTER_VERTICAL;typeface=Typeface.DEFAULT;textSize=Scale.CONTROL.toFloat();setPadding(edge,0,edge,0) },FILL)
    sheet=dialog("Instruments",box,menu=true,near=shelf?.findViewWithTag<View>("grip") ?: shelf)
}
/** One stroke of the pen in use, in its own ink and width. It leads to the widths. */
@Suppress("ViewConstructor")
private class Written(private val app:MainActivity,go:() -> Unit):View(app) {
    private val p=Paint(Paint.ANTI_ALIAS_FLAG).apply { style=Paint.Style.STROKE;strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND };private val path=Path()
    init { contentDescription="Width ${"%.1f".format(app.settings.preset.width)} points. Change width and ink";isFocusable=true;buttonRole();gives(.98f);setOnClickListener { Origin.note(this);go() } }
    override fun onDraw(c:Canvas) { val d=resources.displayMetrics.density;val w=width-18*d;val m=height/2f;path.rewind();path.moveTo(3*d,m+4*d);path.cubicTo(w*.28f,m-15*d,w*.4f,m+17*d,w*.62f,m);path.cubicTo(w*.74f,m-9*d,w*.86f,m+6*d,w,m-3*d);p.color=app.settings.preset.color;p.strokeWidth=(app.settings.preset.width*d).coerceIn(1f,20*d);c.drawPath(path,p) }
}
@Suppress("ViewConstructor")
private class Pigment(private val app:MainActivity,private val ink:Int,go:() -> Unit):View(app) {
    private val p=Paint(Paint.ANTI_ALIAS_FLAG);private val on=(app.settings.preset.color or Color.BLACK)==(ink or Color.BLACK)
    init { contentDescription=(inkName(ink) ?: "Recent")+" ink";isSelected=on;isFocusable=true;buttonRole();gives(.9f);setOnClickListener { go() } }
    override fun onDraw(c:Canvas) { val d=resources.displayMetrics.density;p.style=Paint.Style.FILL;p.color=ink or Color.BLACK;c.drawCircle(width/2f,height/2f,11*d,p);if(on || isFocused) { p.style=Paint.Style.STROKE;p.strokeWidth=1.8f*d;p.color=if(isFocused) app.colors.focus else app.colors.ink;c.drawCircle(width/2f,height/2f,14*d,p) } }
}
@Suppress("ViewConstructor")
private class Instrument(private val app:MainActivity,private val i:Int,go:() -> Unit):View(app) {
    private val name=when(i) { 0->"Fine pen";1->"Monoline";2->"Marker";3->"Eraser";4->"Lasso";5->"Ruler";6->"Pencil";else->"Text" }
    private val p=Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign=Paint.Align.CENTER }
    init { contentDescription=name;isSelected=app.activeNib()==i;isFocusable=true;buttonRole();gives(.94f);setOnClickListener { Origin.note(this);go() } }
    override fun onDraw(c:Canvas) {
        val d=resources.displayMetrics.density;val slot=slots.getOrElse(i) { -1 }
        if(isSelected || isFocused) { p.style=Paint.Style.FILL;p.color=app.colors.selected;c.drawRoundRect(3*d,3*d,width-3*d,height-3*d,16*d,16*d,p) }
        val s=c.save();c.translate(width/2f,height*.40f);c.scale(d,d);val kind=Porcelain.of(i);if(kind==null) Porcelain.symbol(c,Porcelain.sign(i),26f,app.colors.ink) else { Porcelain.fitted(c,kind,if(slot>=0) app.favorite(slot).color else 0,i==1,.5f) };c.restoreToCount(s)
        p.color=if(isSelected) app.colors.accent else app.colors.soft;p.textSize=android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,11.5f,resources.displayMetrics);val room=width-6*d;p.measureText(name).let { if(it>room) p.textSize*=room/it };c.drawText(name,width/2f,height-11*d,p)
    }
}

@Suppress("ViewConstructor")
internal class Tip(private val owner:MainActivity, val order:Int,val side:String,/** One of the ceramic instruments of the agreed shelf. */ val plain:Boolean=false) : View(owner) {
    /** How it is turned, in degrees: upright, and at a side with its point to the paper. It follows how far the shelf is open, so the pen rights itself as the shelf closes around it. */
    var lean=turn(side)
        set(v) { if(field!=v) { field=v;invalidate() } }
    /** The pen in use swings from how it lay to how it is to lie, also from one side to the other, past upright. */
    private val swing=Springs(1,Role.TOOLBAR).apply { jump(turn(side).toDouble()) }
    fun swing(seconds:Double):Boolean { swing.aim(turn(side).toDouble());swing.step(seconds);lean=swing.at[0].toFloat();return !swing.settled(.3) }
    fun lie() { swing.jump(turn(side).toDouble());lean=turn(side) }
    /** Releasing a slide: the spring takes over from what is seen, so nothing jumps. */
    fun handoff(seen:Float) { lift.jump(seen.toDouble());raise() }
    /** How near the lens was when this was drawn last. */
    var drawnNear=-1f
    /** From one key to the next, in dp. It limits how large the instrument can be. */
    var reach=PITCH
    /** How far the middle of its place lies from the middle of its key, in pixels. */
    var aim=0f
    private var kind=0
    private var pigment=0
    private var art:NibArt?=null
    private val p=Paint(Paint.ANTI_ALIAS_FLAG)
    private val pose=NibPose()
    private val goal=NibPose()
    /** Where the pen lies while it goes from one form of the toolbar to another, each part with its own speed. Null when it lies still. */
    private var lying:Springs?=null
    // 0 at rest, 1 when selected. Pen hover and touch raise a resting tool slightly.
    private val lift=Moving(this,Role.PEN,.004) { invalidate() }
    /** The minimized control follows the active tool, so its slot can change after creation. */
    var shown=order
        private set
    /** Largest art scale in pixels per art unit. Compact docks set it, Comfortable leaves it open. */
    var cap=Float.MAX_VALUE
    init { isFocusable=true;buttonRole() }
    fun bind()=with(owner) {
        val i=if(side=="mini") activeNib() else order
        shown=i
        val slot=slots[i]
        val preset=if(slot>=0) favorite(slot) else settings.preset
        val index=if(slot<0) i else when(preset.tool) {
            Tool.FOUNTAIN->0
            Tool.PEN->1
            Tool.HIGHLIGHTER->2
            Tool.PENCIL->6
        }
        val name=listOf("Fine pen","Monoline","Highlighter","Eraser","Lasso","Ruler","Pencil","Write text")[index]
        kind=index;pigment=preset.color
        tag=when { side=="mini" -> "expand";slot>=0->"favorite$slot"; i==3->"eraser";i==4->Mode.LASSO;i==TEXT->"text";else->Mode.RULER }
        isSelected=side!="mini" && i==activeNib() && settings.mode!=Mode.PAN && settings.mode!=Mode.EXCERPT
        val ink=inkName(preset.color) ?: "Custom ink"
        contentDescription=when {
            side=="mini" -> "Expand palette · $name"
            slot<0 -> name
            else -> getString(R.string.pen_favorite,slot+1,name,ink,preset.width)
        }
        tooltipText=contentDescription
        val tint=if(index==6 && !isSelected) 0xff363335.toInt() else preset.color
        if(!plain) if(art?.index!=index || art?.color!=tint || art?.dark!=settings.night) art=NibArt(index,tint,settings.night)
        raise()
        invalidate()
    }
    override fun drawableStateChanged() {
        super.drawableStateChanged()
        raise()
        invalidate()
    }
    private fun raise() {
        val next=when {
            side=="mini" -> 0f
            isSelected -> 1f
            !plain && (isPressed || isHovered) -> .26f
            else -> 0f
        }
        if(next.toDouble()==lift.goal) return
        if(isLaidOut) lift.to(next.toDouble()) else lift.jump(next.toDouble())
    }
    private fun rest(into:NibPose)=art?.place(width.toFloat(),height.toFloat(),side,lift.value.toFloat(),into,cap)
    private fun current():NibPose {
        val s=lying
        if(s==null) rest(pose) else pose.read(s.at)
        return pose
    }
    /** Stays as it is now, half-finished move included, also while it is taken out of its old form. */
    fun freeze() { if(!plain && lying==null && width>0) lying=Springs(NibPose.PARTS,Role.TOOLBAR).also { s -> current().write(s.at);s.at.copyInto(s.goal) } }
    /** Goes on from what [previous] shows now, with the speed it has. [dx] and [dy] make up for a view of another size. */
    fun travelFrom(previous:Tip,dx:Float,dy:Float) {
        if(plain) { if(shown==owner.activeNib()) { previous.swing.at.copyInto(swing.at);previous.swing.speed.copyInto(swing.speed);lean=previous.lean };return }
        val old=previous.lying ?: return
        lying=Springs(NibPose.PARTS,Role.TOOLBAR).also { s -> old.at.copyInto(s.at);old.speed.copyInto(s.speed);s.at[0]+=dx.toDouble();s.at[1]+=dy.toDouble() }
    }
    /** True while the pen still turns into its new place. */
    fun advance(seconds:Double):Boolean {
        val s=lying ?: return false
        rest(goal) ?: return false
        goal.aim(s)
        s.step(seconds)
        if(s.settled(.05)) lying=null
        invalidate()
        return lying!=null
    }
    fun arrive() { if(lying!=null) { lying=null;invalidate() } }
    override fun onDraw(canvas:Canvas) {
        if(plain && isFocused) { p.style=Paint.Style.STROKE;p.color=owner.colors.focus;p.strokeWidth=2*resources.displayMetrics.density;canvas.drawCircle(width/2f,height/2f,min(width,height)/2f-p.strokeWidth,p) }
        if(!plain && (isPressed || isFocused)) {
            p.style=Paint.Style.FILL
            p.color=if(isFocused) owner.colors.selected else 0x14808080
            canvas.drawRoundRect(1f,1f,width-1f,height-1f,14f,14f,p)
            if(isFocused) {
                p.style=Paint.Style.STROKE;p.color=owner.colors.accent;p.strokeWidth=4f
                canvas.drawRoundRect(2f,2f,width-2f,height-2f,14f,14f,p)
            }
        }
        if(!plain) { art?.draw(canvas,current());return }
        // Press and hover are the glass's business. Here only the instrument itself is drawn, and it never bends, and nothing is drawn around it: no
        // selection circle. Resting it is 80 tall, 7 below the middle of the shelf; selected 108, 4 above it, so its middle rises 11 and its tip 25.
        // While a finger slides, the lift comes straight from where the finger is; otherwise from this instrument's own spring.
        val d=resources.displayMetrics.density;val kind=Porcelain.of(this.kind);canvas.save();val upright=side=="left" || side=="right";canvas.translate(width/2f+(if(upright) 0f else aim),height/2f+(if(upright) aim else 0f))
        if(kind==null) { canvas.scale(d,d);Porcelain.symbol(canvas,Porcelain.sign(this.kind),27f,owner.colors.ink);canvas.restore();return }
        if(side=="mini") { canvas.rotate(lean);canvas.scale(d,d);Porcelain.fitted(canvas,kind,pigment,this.kind==1,1f);canvas.restore();return }
        val a=(parent as? Palette)?.sliding(this) ?: lift.value.toFloat().coerceIn(0f,1f);drawnNear=a
        val k=min(1f,reach/PITCH)
        canvas.rotate(lean);canvas.scale(d,d);canvas.translate(0f,k*(7f+(-4f-7f)*a));Porcelain.painted(canvas,kind,pigment,this.kind==1,k*(80f+28f*a));canvas.restore()
    }
    companion object { fun turn(side:String)=when(side) { "left"->90f;"right"->-90f;else->0f } }
}

@Suppress("ViewConstructor")
private class Swatch(private val owner:MainActivity,val index:Int,private val edge:Boolean,private val small:Boolean=false) : View(owner) {
    private val p=Paint(Paint.ANTI_ALIAS_FLAG)
    init { isFocusable=true; buttonRole();contentDescription=names[index]+" ink";tooltipText=contentDescription }
    private var fill: Shader?=null
    private var spectrum: Shader?=null
    private var radius=0f
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
        if(w<2 || h<2) return
        // Compact swatches are 20dp discs centered in a 48dp target.
        val r=if(small) min(owner.dp(SWATCH)/2f,min(w,h)*.3f) else min(w,h)*(if(edge) .294f else .373f)
        radius=r
        if(index==5) {
            spectrum=SweepGradient(0f,0f,intArrayOf(Color.RED,Color.MAGENTA,Color.BLUE,Color.CYAN,Color.GREEN,Color.YELLOW,Color.RED),null).apply {
                setLocalMatrix(Matrix().apply { setRotate(-22f) })
            }
            fill=RadialGradient(0f,0f,r,Color.WHITE,Color.TRANSPARENT,Shader.TileMode.CLAMP)
        } else {
            val rgb=if(index==0) 0xff161616.toInt() else hues[index]
            fill=LinearGradient(0f,-r,0f,r,intArrayOf(androidx.core.graphics.ColorUtils.blendARGB(rgb,Color.WHITE,.18f),rgb,
                androidx.core.graphics.ColorUtils.blendARGB(rgb,Color.BLACK,.07f)),floatArrayOf(0f,.24f,1f),Shader.TileMode.CLAMP)
        }
    }
    override fun onDraw(canvas:Canvas) {
        val r=radius
        val paired=edge && !small
        val x=if(paired) width*(if(index%2==0) .562f else .388f) else width/2f
        val offset=if(paired) when(index/2) {0->height*.19f;1->height*.03f;else ->-height*.18f} else 0f
        canvas.translate(x,height/2f+offset)
        // The translucent rim from the previous frame must not tint the fill.
        p.alpha=255
        p.style=Paint.Style.FILL
        if(index==5) {
            p.shader=spectrum
            canvas.drawCircle(0f,0f,r,p)
        }
        p.shader=fill
        canvas.drawCircle(0f,0f,r,p)
        p.shader=null;p.style=Paint.Style.STROKE
        p.strokeWidth=max(1f,r*.06f)
        p.color=0x35ffffff
        canvas.drawCircle(0f,0f,r-2f,p)
        if(isFocused || isPressed || isSelected || isHovered) {
            val dp=resources.displayMetrics.density
            if(isFocused) {
                // Keep the focus ring inside the swatch near a row boundary.
                p.color=owner.colors.accent;p.strokeWidth=2.7f*dp
                canvas.drawCircle(0f,0f,if(paired) r-p.strokeWidth/2 else r+2.7f*dp,p)
                if(paired) {
                    p.color=Color.WHITE;p.strokeWidth=dp
                    canvas.drawCircle(0f,0f,r-3.3f*dp,p)
                }
            } else {
                // A fine white inlay marks the current ink without darkening the row.
                p.color=if(isSelected) Color.WHITE else 0x90ffffff.toInt()
                p.strokeWidth=1.1f*dp
                canvas.drawCircle(0f,0f,r-2.5f*dp,p)
                // A small disc also gets an outer ring, so the choice reads by shape and not only by tint.
                if(small && isSelected) {
                    p.color=owner.colors.ink;p.strokeWidth=1.6f*dp
                    canvas.drawCircle(0f,0f,r+3.2f*dp,p)
                }
            }
        }
        p.style=Paint.Style.FILL
    }
}

/** The current ink. A narrow dock folds its swatches into a popover opened here. */
@Suppress("ViewConstructor")
private class InkChip(private val owner:MainActivity) : View(owner) {
    private val p=Paint(Paint.ANTI_ALIAS_FLAG)
    /** Where its middle lies from the middle of the key, in pixels along the shelf. */
    var shift=0f
    var across=true
    private var well:Shader?=null;private var wellOf=0;private var wellR=0f
    init { isFocusable=true;buttonRole();tag="colors" }
    fun bind() {
        val rgb=owner.settings.preset.color or Color.BLACK
        val name=inkName(rgb) ?: "Custom"
        contentDescription="Ink color · $name"
        tooltipText=contentDescription
        invalidate()
    }
    override fun onDraw(canvas:Canvas) {
        val dp=resources.displayMetrics.density
        val night=owner.settings.night;val r=18.6f*dp
        canvas.translate(width/2f+if(across) shift else 0f,height/2f+if(across) 0f else shift)
        p.style=Paint.Style.FILL
        if(isPressed) { p.color=0x14808080;canvas.drawCircle(0f,0f,r+7*dp,p) }
        // A flush well, 42 across, with one fine keyline, and the pigment in it flat: no jewel, no reflection, no double ring. Where the ink is near
        // white or black, its edge is drawn in the colour that keeps it apart from the glass.
        val ink=owner.settings.preset.color or Color.BLACK;val secondary=if(night) 0xFF94A4BD.toInt() else 0xFF58667C.toInt()
        p.style=Paint.Style.STROKE;p.strokeWidth=.75f*dp;p.color=(secondary and 0xFFFFFF) or (0x47 shl 24);canvas.drawCircle(0f,0f,21f*dp-.375f*dp,p)
        p.style=Paint.Style.FILL;p.color=ink;canvas.drawCircle(0f,0f,r,p)
        val lum=androidx.core.graphics.ColorUtils.calculateLuminance(ink)
        if(night && lum<.08 || !night && lum>.82) { p.style=Paint.Style.STROKE;p.strokeWidth=dp;p.color=secondary;canvas.drawCircle(0f,0f,r-.5f*dp,p);p.style=Paint.Style.FILL }
        if(isFocused) { p.style=Paint.Style.STROKE;p.color=owner.colors.focus;p.strokeWidth=2*dp;canvas.drawCircle(0f,0f,r+6*dp,p) }
    }
}

/** Docks in page coordinates without moving, remeasuring or replacing the InkPage. */
/**
 * One control in a transition. Shared controls move between two panel positions.
 * A control that exists on one side only keeps its place along that dock and fades.
 */
/**
 * One form of the toolbar: the shelf, the rail or the single pen. Where each control stands follows from how far the tray is open around the
 * pen in use, and from nothing else. So a form can close, stop and open again without remembering what came before.
 */
private class Form(val side:String,val small:Boolean,val wide:Boolean,val w:Float,val h:Float) {
    /** [key] says which control it is, also after the view has lost its name. [seen] is how visible it is, with a pace of its own. */
    class Part(val view:View,val x:Float,val y:Float,val key:Any) { val seen=Springs(1,Role.FADE).apply { jump(1.0) } }
    val parts=ArrayList<Part>()
    val across get()=side=="bottom" || side=="top"
    val mini get()=side=="mini"
    val thick get()=min(w,h)
    val long get()=max(w,h)
    /** The middle of the pen in use, from the corner of this form. The tray gathers around it. */
    var penX=w/2f
    var penY=h/2f
    var redo:View?=null
    var colors:View?=null
    var grip:View?=null
    /** The tools of the agreed shelf, in their order. Empty for the other forms. */
    var keys=emptyList<Int>()
    /** How much longer the shelf is than it was drawn. With fewer tools the drawing is shorter by their places. */
    var ratio=1f
    /** The line before the ink and the middle of the grip, in dp from the beginning. */
    val rule get()=(FIRST+(keys.size-.5f)*PITCH+RULE)*ratio
    val well get()=rule+WELL*ratio
}

@Suppress("ViewConstructor")
internal class Palette(owner:MainActivity):Glass(owner) {
    private var layoutKey=""
    private var side="bottom"
    var dragging=false
        private set
    private var moving=false
    internal val inMotion get() = !settled
    private val pulled=PointF()
    private var early=false
    // The pen in use is what stays itself. Its middle is [place], and the tray around it is as wide and high as [shape] says: width, height, and
    // how far along each of them the pen stands. All of it moves by springs that keep their speed when the goal changes.
    /** Where it lies goes with the spring of everything that travels; only how long it is has its own. */
    private val place=Springs(2,Role.FLOATING)
    private val shape=Springs(4,Role.TOOLBAR)
    private var form:Form?=null
    private var leaving=emptyList<Form>()
    private val dest=Rect()
    /** Held by a finger: the tray is gathered around the pen until it is let go. */
    private var gathered=false
    /** A finger has moved it away from where it belongs. */
    private var adrift=false
    private val mover=Motion.Mover(::step)
    /** False while controls are travelling between docks. */
    val settled get()=!moving && !dragging
    /** The middle of the pen in use, on the panel. */
    internal val pen get()=place.at[0] to place.at[1]
    /** The tray itself, between whole pixels. */
    internal val drawn get()=RectF(left+tray.left,top+tray.top,left+tray.right,top+tray.bottom)
    private val line=Paint(Paint.ANTI_ALIAS_FLAG)
    /** The lens over the tool in use. Where it is counts in tools, also between two of them, so it can be slid from one to the next. */
    private val lens=Pane(this,folio.design.Glass.Surface.TOOL).apply { shade=false }
    private val at=Springs(1,Role.PEN)
    private val there=Springs(1,Role.FADE)
    private val gliding=Motion.Mover { s -> at.step(s);there.step(s);val more=!at.settled(.002) || !there.settled(.004);if(!more) { at.finish();there.finish() };nudge();invalidate();more }
    private val touch=Moving(this,Role.PRESS,.004) { pane.press=it.toFloat().coerceIn(0f,1f);lens.lift=pane.press;invalidate() }
    private var slid=false
    private var held=-1
    private var offset=0f
    private var direct=false
    /** Where the lens is now, in tools from the first. For the tests. */
    internal val lensAt get()=at.at[0]
    private var compact=false
    // Comfortable is the 8.1 geometry. Otherwise the dock is one row or column of
    // 48dp targets, and [folded] puts the six swatches behind one current-ink chip.
    private var roomy=false
    private var priorRoomy=false
    private var priorRoom=0
    private var priorPanel=0
    private val vertical get()=side=="left" || side=="right"
    private var preview:View?=null
    private val hit get()=host.dp(48)
    private val safeTop get()=host.header?.tall ?: host.dp(4)
    private fun bounds():Rect {
        roomy=host.comfortable
        // What lies over the page takes none of the tray's place. The tray stands in what is left.
        val w=host.freeWidth()
        val h=host.panel.height
        val full=if(host.split==null) min(host.desk.height,h+host.dp(32)) else h
        val pad=host.dp(8)
        val preferred=host.prefs.getString(host.dockKey(),"bottom") ?: "bottom"
        side=when {
            host.collapsed || host.focusMode -> "mini"
            preferred in listOf("left","right") && h-safeTop<(if(roomy) hit*4 else host.dp(215)) -> "bottom"
            else -> preferred
        }
        if(side=="mini") {
            val size=(if(roomy) max(hit,(min(w*.0645f,full*.103f)).roundToInt()) else host.dp(MINI)).coerceAtMost(min(w,h))
            // Until someone puts it elsewhere, the pen stays where the middle of the shelf was.
            if(!roomy && !host.prefs.contains("bubble.x")) {
                val low=h-host.dp(98)-size/2;val x=when(preferred) { "left"->pad;"right"->w-size-pad;else->(w-size)/2 }
                val y=when(preferred) { "left","right"->safeTop+(h-safeTop-pad-size)/2;"top"->safeTop;else->low }
                return Rect(x.coerceIn(0,w-size),0,0,0).apply { right=left+size;top=y.coerceIn(min(safeTop,h-size),h-size);bottom=top+size }
            }
            val x=(host.prefs.getFloat("bubble.x",.0347f)*(w-size)).roundToInt().coerceIn(0,w-size)
            val y=(if(host.prefs.contains("bubble.y")) host.prefs.getFloat("bubble.y",1f)*(h-size) else full*.889f-size/2f).roundToInt().coerceIn(min(safeTop,h-size),h-size)
            return Rect(x,y,x+size,y+size)
        }
        if(!roomy) {
            // 560 by 128, its middle 98 above the edge. At a side the same shelf stands upright. With less room a tool goes, down to two; only then does it get shorter.
            val thick=host.dp(SHELF);val most=host.dp(SHELF_LONG)
            val room=if(vertical) h-safeTop-pad else w-host.dp(18)
            val long=min(host.dp(shelfLength(toolsFor(room/resources.displayMetrics.density)).toInt()),room).coerceAtLeast(min(most,thick*2))
            compact=long<most
            if(vertical) { val y=safeTop+max(0,(h-safeTop-pad-long)/2);val x=if(side=="right") w-thick-pad else pad;return Rect(x,y,x+thick,y+long) }
            val x=(w-long)/2;val y=if(side=="top") safeTop else max(safeTop,h-host.dp(98)-thick/2)
            return Rect(x,y,x+long,y+thick)
        }
        if(vertical) {
            val rw=max(hit*2,(w*.0776f).roundToInt()).coerceAtMost(host.dp(128))
            val top=max(safeTop,(full*.111f).roundToInt()).coerceAtMost(h-1)
            val room=min(h-top-pad,(full*.85f).roundToInt()).coerceAtLeast(1)
            // Tall windows keep the same rail, centered. Stretching it would push its two columns together.
            val rh=min(room,(rw*7.1f).roundToInt())
            val y=top+(room-rh)/2
            val inset=max(pad,(w*.0076f).roundToInt())
            val x=if(side=="right") w-rw-inset else inset
            compact=rh<hit*13
            return Rect(x,y,x+rw,y+rh)
        }
        val rw=min(w-2*pad,max(hit*16,(w*.773f).roundToInt())).coerceAtLeast(1)
        val rh=min(max(hit*2,(min(full*.175f,w*.16f)).roundToInt()),(h-safeTop-pad).coerceAtLeast(hit))
        val x=(w-rw)/2
        val y=if(side=="top") safeTop else min(h-pad,(full*.947f).roundToInt())-rh
        compact=rw<hit*20 || rh<hit*2
        return Rect(x,y,x+rw,y+rh)
    }
    /** The tools there is room for. The one in use is always among them. */
    private fun shelfKeys():List<Int> {
        val all=host.shelfTools();val long=max(dest.width(),dest.height())/resources.displayMetrics.density
        val room=toolsFor(long);if(room==4) return all
        val most=(listOf(host.activeNib())+listOf(all[0],3,2,all[2])).filter { it in all }.distinct().take(room);return all.filter { it in most }
    }
    /** How much longer than drawn a shelf of [long] dp with [tools] tools is. */
    private fun stretch(long:Float,tools:Int)=long/(DRAWN-(4-tools)*PITCH)
    private val first get()=FIRST*(form?.ratio ?: 1f)
    private val pitch get()=PITCH*(form?.ratio ?: 1f)
    /** How near the lens is to that instrument, from 0 to 1. */
    /** While a finger slides along the shelf, how far this instrument is lifted: smooth between the two nearest, from where the finger is. Null otherwise. */
    internal fun sliding(v:Tip):Float? { val f=form ?: return null;if(!slid || !direct) return null;val n=f.keys.indexOf(v.order);if(n<0) return null
        val t=(1-abs(n-at.at[0]).toFloat()).coerceIn(0f,1f);return t*t*(3-2*t) }
    internal fun near(v:Tip):Float { val f=form ?: return 0f;val n=f.keys.indexOf(v.order);return if(n<0 || there.at[0]<.01) 0f else (1-abs(n-at.at[0]).toFloat()).coerceIn(0f,1f)*there.at[0].toFloat().coerceIn(0f,1f) }
    /** Only an instrument the lens has come nearer to or left is drawn anew. */
    private fun nudge() { form?.parts?.forEach { part -> (part.view as? Tip)?.let { if(it.plain && near(it)!=it.drawnNear) it.invalidate() } } }
    private fun aimLens(now:Boolean) {
        val f=form ?: return;val n=f.keys.indexOf(host.activeNib());val on=n>=0 && host.settings.mode!=Mode.PAN && host.settings.mode!=Mode.EXCERPT
        // It appears where it belongs and does not come flying from where it was last needed.
        if(n>=0) { if(now || there.at[0]<.01 || Motion.still) { at.jump(n.toDouble());nudge() } else at.aim(n.toDouble()) }
        there.aim(if(on) 1.0 else 0.0);if(now || Motion.still) { there.finish();invalidate() } else Motion.run(gliding)
    }
    fun arrange() {
        val previous=side
        dest.set(bounds())
        val keys=if(roomy || side=="mini") emptyList() else shelfKeys()
        val key="$side/$dest/$compact/$roomy/$keys"
        val animated=isLaidOut && !Motion.still
        if(key==layoutKey) {
            bind()
            // Let go over its own dock, the tray opens where it was.
            if(adrift && !dragging) open(animated)
            return
        }
        val room=host.freeWidth();// On its way it goes on to where it belongs now, also when the window has changed meanwhile.
        val animate=animated && layoutKey.isNotBlank() && (previous!=side || adrift || moving && !roomy || side=="mini" && previous!="mini" || room!=priorRoom && host.panel.width==priorPanel);priorRoom=room;priorPanel=host.panel.width
        layoutKey=key
        // What is on screen goes on from here. Its pen is the one thing both forms share.
        val old=form
        val before=HashMap<Any,View>()
        if(animate && old!=null) { hold(old);for(part in old.parts) { (part.view as? Tip)?.freeze();before[identity(part.view)]=part.view } }
        removeAllViews()
        val tw=dest.width()
        val th=dest.height()
        fun add(child:View,x:Float,y:Float,bw:Float,bh:Float) {
            val pw=bw.roundToInt().coerceAtLeast(1)
            val ph=bh.roundToInt().coerceAtLeast(1)
            addView(child,LayoutParams(pw,ph).apply {
                leftMargin=(x-pw/2f).roundToInt().coerceIn(0,(tw-pw).coerceAtLeast(0))
                topMargin=(y-ph/2f).roundToInt().coerceIn(0,(th-ph).coerceAtLeast(0))
            })
        }
        fun cmd(name:String,round:Boolean=false,action:()->Unit)=GlassButton(host,name,round,action).apply { tag=name }
        val undo=cmd("Undo"){host.undo()}
        val redo=cmd("Redo"){host.undo(true)}
        val plus=cmd("Insert",true){host.insertOptions()}
        val more=cmd("Writing tools",true){host.paletteOptions()}
        if(vertical && roomy) { plus.diskScale=.61f;more.diskScale=.61f }
        val grip=View(host).apply {
            tag="grip";contentDescription="Move or minimize palette"
            isFocusable=true;buttonRole()
            // A tap makes it small. Held, it says what else it can do, and so does the menu of a screen reader.
            setOnClickListener { if(roomy) host.paletteOptions() else host.minimize(true) }
            setOnLongClickListener { Origin.note(this);host.paletteOptions();true }
            ViewCompat.addAccessibilityAction(this,"Palette options") { _,_->host.paletteOptions();true }
            for(edge in listOf("bottom","left","right","top")) ViewCompat.addAccessibilityAction(this,"Dock ${if(edge=="bottom"||edge=="top") "at the $edge" else edge}") { _,_->host.setDock(edge);true }
            background=android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused),host.round(0,12,host.colors.accent))
            }
        }
        val art=Float.MAX_VALUE
        fun tip(i:Int)=Tip(host,i,side,!roomy).apply {
            val slot=slots[i]
            cap=art
            bind()
            setOnClickListener {
                when {
                    side=="mini" -> if(host.focusMode) host.toggleFocus() else host.minimize(false)
                    slot>=0 && isSelected -> if(roomy) host.inspectNib(this,slot) else showWidths(this,slot)
                    i==3 && isSelected -> host.inspectNib(this,-1)
                    else -> host.take(i)
                }
            }
            if(slot>=0 && side!="mini") { editFavorite { host.customize(slot) };if(!roomy) ViewCompat.addAccessibilityAction(this,"Pen settings") { _,_->host.inspectNib(this,slot);true } }
        }
        fun swatch(i:Int)=makeSwatch(i,vertical && roomy,!roomy)
        val chip=InkChip(host).apply { setOnClickListener { showColors(this) } }
        when {
            side=="mini" -> {
                val nib=tip(host.activeNib())
                add(nib,tw/2f,th/2f,tw.toFloat(),th.toFloat())
                drag(nib)
                for((label,x,y) in listOf(Triple("Move to upper left",.035f,.08f),Triple("Move to lower left",.035f,.935f),
                    Triple("Move to upper right",.965f,.08f),Triple("Move to lower right",.965f,.935f))) {
                    ViewCompat.addAccessibilityAction(nib,label){_,_->position(x,y);true}
                }
            }
            !roomy -> {
                val d=resources.displayMetrics.density
                // Each key has a zone of its own that touches the next. Where the sign lies is another matter.
                val long=(if(vertical) th else tw)/d;val ratio=stretch(long,keys.size);val one=FIRST*ratio;val step=PITCH*ratio
                fun zone(v:View,from:Float,to:Float)=if(vertical) add(v,tw/2f,(from+to)/2*d,tw.toFloat(),(to-from)*d) else add(v,(from+to)/2*d,th/2f,(to-from)*d,th.toFloat())
                val rule=one+(keys.size-.5f)*step+RULE*ratio;val well=rule+WELL*ratio;val dots=long-GRIP*ratio;val between=(well+dots)/2
                // The first key begins 8 in, the grip's ends 6 before the end; each instrument is drawn on the middle of its place, not of its key.
                keys.forEachIndexed { n,i -> val from=if(n==0) 8*ratio else one+(n-.5f)*step;val to=if(n==keys.size-1) rule else one+(n+.5f)*step;zone(tip(i).apply { reach=step;aim=(one+n*step-(from+to)/2)*d },from,to) }
                chip.across=!vertical;chip.shift=(well-(rule+between)/2)*d
                zone(chip,rule,between);zone(grip,between,long-6*ratio)
                drag(grip)
            }
            vertical -> {
                val x=tw/2f
                val step=max(hit.toFloat(),th*.057f)
                // Keep all hit boxes full size while aligning the symbols with the swatches.
                undo.centerX=.44f;undo.centerY=.59f
                redo.centerX=.44f;redo.centerY=.35f
                plus.centerX=.56f;plus.centerY=.35f
                more.centerX=.39f;more.centerY=.35f
                val extra=max(0f,(th-13*step)/2f)
                val start=extra*.23f
                add(undo,x,start+step*.5f,step,step)
                add(redo,x,start+step*1.5f,step,step)
                val pitch=(th-step*6-2*extra*.52f)/7
                val top=start+2*step+extra*.235f
                for(i in 0..6) add(tip(i),x,top+pitch*(i+.5f),tw.toFloat(),pitch)
                val base=top+7*pitch+extra*.01f
                for(i in 0..5) add(swatch(i),x+if(i%2==0)-step*.5f else step*.5f,base+(i/2+.5f)*step,step,step)
                add(plus,x-step*.5f,min(th-step*.5f,base+step*3.5f),step,step)
                add(more,x+step*.5f,min(th-step*.5f,base+step*3.5f),step,step)
            }
            else -> {
                val u=tw/1226f
                val cy=th*.49f
                val cell=max(hit.toFloat(),60*u)
                add(undo,81*u,cy,cell,cell)
                add(redo,151*u,cy,cell,cell)
                val centers=intArrayOf(260,342,423,507,593,677,759)
                for(i in 0..6) add(tip(i),centers[i]*u,th*.5f,max(hit.toFloat(),81*u),th.toFloat())
                val sx=max(hit.toFloat(),61*u)
                for(i in 0..5) add(swatch(i),938*u+(i%3-1)*sx,cy+2*u+(if(i<3)-.5f else .5f)*cell,sx,cell)
                add(plus,1085*u,cy,cell,cell)
                add(more,1151*u,cy,cell,cell)
                add(grip,tw/2f,hit*.5f,hit*1.3f,hit.toFloat())
                drag(grip)
            }
        }
        if(side=="mini") setOnTouchListener(null) else drag(this)
        bind()
        place(dest)
        val next=Form(side,compact,roomy,tw.toFloat(),th.toFloat())
        for(child in children()) { val p=child.layoutParams as LayoutParams;next.parts+=Form.Part(child,p.leftMargin+p.width/2f,p.topMargin+p.height/2f,identity(child)) }
        next.keys=keys;if(keys.isNotEmpty()) next.ratio=stretch(next.long/resources.displayMetrics.density,keys.size)
        next.redo=findViewWithTag("Redo");next.colors=findViewWithTag("colors");next.grip=findViewWithTag("grip")
        next.parts.firstOrNull { it.view is Tip && it.view.shown==host.activeNib() }?.let { if(next.mini || next.across) next.penX=it.x;if(next.mini || !next.across) next.penY=it.y }
        form=next
        if(slid) slid=false
        aimLens(old==null || old.keys.isEmpty())
        if(!animate || old==null) { leaving=emptyList();gathered=false;adrift=false;settle();if(old==null && next.keys.isNotEmpty() && next.across && host.reveals && !Motion.still && !host.textMode) { host.reveals=false;rise(next) };return }
        // A pen that is in both goes on lying where it lies. Every other control of the old form stays with it and is closed over.
        for(part in next.parts) { val now=part.view as? Tip ?: continue;val was=before[identity(now)] as? Tip ?: continue
            if(now.shown!=host.activeNib() && next.across!=old.across || old.mini && !next.mini && now.shown!=host.activeNib()) continue
            val p=now.layoutParams;now.travelFrom(was,(p.width-was.width)/2f,(p.height-was.height)/2f) }
        // The same form twice would show a control twice. The new one stands exactly where the old one stood, and is as visible as that was.
        val same=HashMap<Any,Form.Part>();for(f in leaving+old) if(!f.mini && !next.mini && f.across==next.across) for(part in f.parts) same[part.key]=part
        for(part in next.parts) { val was=same[part.key];if(was==null) part.seen.jump(0.0) else { was.seen.at.copyInto(part.seen.at);was.seen.speed.copyInto(part.seen.speed) } }
        leaving=(leaving+old).filter { f -> f!==next && !f.mini && !(f.across==next.across && !next.mini) }
        for(f in leaving) for(part in f.parts) { val ghost=part.view
            if(ghost is Tip && ghost.shown==host.activeNib()) continue
            if(ghost.parent==null) addView(ghost,0,LayoutParams(ghost.width,ghost.height))
            names.remove(ghost);ghost.tag=null
            ghost.setOnTouchListener(null);ghost.setOnClickListener(null)
            ghost.isClickable=false;ghost.isLongClickable=false;ghost.isFocusable=false
            ghost.importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO }
        open(true)
    }
    private fun makeSwatch(i:Int,edge:Boolean,small:Boolean)=Swatch(host,i,edge,small).apply {
        tag="color$i"
        setOnClickListener {
            fun applyColor(rgb:Int)=host.useInk(rgb)
            // A choice from the popover closes it, so the next pen-down writes.
            if(parent !== this@Palette) host.dismissInspector()
            if(i==5) host.mixColor(host.settings.preset.color,::applyColor) else applyColor(hues[i])
        }
    }

    /**
     * The six swatches of a narrow dock, beside their chip. Same window rules as the
     * inspector: sized to its content, not touch-modal, and any down outside it
     * closes it while still reaching the page (see MainActivity.dispatchTouchEvent).
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun showColors(anchor:View) {
        if(!roomy) { if(host.quickInks?.let { it.open && it.slot<0 }==true) host.quickInks?.leave() else { host.quickInks?.leave(); host.dismissInspector();host.quickInks=InkStrip(host,this,anchor,side).also { it.come() } };return }
        val same=host.inspector?.contentView?.tag==COLORS
        if(host.dismissInspector() && same || !anchor.isAttachedToWindow) return
        val across=!vertical
        val strip=(if(across) host.row() else host.column()).apply {
            tag=COLORS
            val gap=host.dp(4)
            setPadding(gap,gap,gap,gap)
            for(i in 0..5) addView(makeSwatch(i,false,true),LinearLayout.LayoutParams(hit,hit))
        }
        val selected=host.settings.preset.color or Color.BLACK
        for(i in 0 until strip.childCount) (strip.getChildAt(i) as Swatch).let { it.isSelected=if(it.index==5) selected !in hues else selected==hues[it.index] }
        strip.measure(MeasureSpec.UNSPECIFIED,MeasureSpec.UNSPECIFIED)
        val pw=strip.measuredWidth;val ph=strip.measuredHeight
        val at=IntArray(2);anchor.getLocationInWindow(at)
        val page=IntArray(2);host.panel.getLocationInWindow(page)
        val gap=host.dp(8)
        val (x,y)=when(side) {
            "left" -> at[0]+anchor.width+gap to at[1]+anchor.height/2-ph/2
            "right" -> at[0]-gap-pw to at[1]+anchor.height/2-ph/2
            "top" -> at[0]+anchor.width/2-pw/2 to at[1]+anchor.height+gap
            else -> at[0]+anchor.width/2-pw/2 to at[1]-gap-ph
        }
        val cx=x.coerceIn(page[0]+gap,max(page[0]+gap,page[0]+host.panel.width-gap-pw))
        val cy=y.coerceIn(page[1]+gap,max(page[1]+gap,page[1]+host.panel.height-gap-ph))
        val popup=Popover(host,strip,pw,ph,Rect(at[0],at[1],at[0]+anchor.width,at[1]+anchor.height)).apply {
            setBackgroundDrawable(host.round(host.colors.surface,(min(pw,ph)/2f/resources.displayMetrics.density).roundToInt(),host.colors.rule))
            elevation=host.dp(8).toFloat()
            isOutsideTouchable=true
            setTouchModal(false)
            setTouchInterceptor { _,e -> e.actionMasked==MotionEvent.ACTION_OUTSIDE }
            setOnDismissListener {
                if(host.inspector===this) { host.inspector=null;host.inspectorAnchor=null }
            }
        }
        host.inspectorAnchor=anchor
        host.inspector=popup
        val start=if(host.panel.layoutDirection==LAYOUT_DIRECTION_RTL) host.window.decorView.width-cx-pw else cx
        popup.showAtLocation(host.panel,Gravity.TOP or Gravity.START,start,cy)
    }

    /** The five widths of the pen in use. Touched once more, the pen shows all its settings. */
    private fun showWidths(anchor:View,slot:Int) {
        val now=host.quickInks
        // All its settings are open already: the same touch that opened them closes them.
        if(host.inspector?.let { it.isShowing && it.contentView?.tag==anchor.tag }==true) { host.dismissInspector();return }
        if(now?.open==true && now.slot==slot) { now.leave();host.inspectNib(anchor,slot);return }
        now?.leave();host.dismissInspector();host.quickInks=InkStrip(host,this,anchor,side,slot).also { it.come() }
    }
    private fun children()=(0 until childCount).map(::getChildAt)
    private val names=HashMap<View,Any>()
    private fun identity(child:View):Any=if(child is Tip) "tip${child.shown}" else child.tag ?: names.getOrPut(child) { Any() }
    private fun ease(t:Float):Float { val x=t.coerceIn(0f,1f);return x*x*(3f-2f*x) }

    /** Towards [dest], from wherever it is and as fast as it is. */
    private fun open(animated:Boolean) {
        val f=form ?: return
        gathered=false;adrift=false
        if(!animated) { settle();return }
        place.role=Role.FLOATING
        place.aim((dest.left+f.penX).toDouble(),(dest.top+f.penY).toDouble())
        val fx=if(f.across) along(f.penX,f.w,f.thick) else shape.at[2]
        val fy=if(!f.across && !f.mini) along(f.penY,f.h,f.thick) else shape.at[3]
        // Closed, it does not matter how far along the pen stands, so it may as well stand right already.
        val t=min(shape.at[0],shape.at[1])
        if(shape.at[0]-t<2.0) { shape.at[2]=fx.toDouble();shape.speed[2]=0.0 }
        if(shape.at[1]-t<2.0) { shape.at[3]=fy.toDouble();shape.speed[3]=0.0 }
        shape.aim(shape.goal[0],shape.goal[1],fx.toDouble(),fy.toDouble())
        go()
    }
    private fun along(pen:Float,long:Float,thick:Float)=if(long-thick<1f) .5f else ((pen-thick/2f)/(long-thick)).coerceIn(0f,1f)
    private fun go() { if(!moving) { moving=true;clipChildren=false };Motion.run(mover) }
    private fun stop() { Motion.stop(mover);moving=false }

    /** The first time Folio opens, the shelf comes up from below the page and opens on the way. It can be used from the first moment, and the pen never waits for it. */
    private fun rise(f:Form) {
        place.at[0]=(dest.left+f.penX).toDouble();place.at[1]=(host.panel.height.takeIf { it>0 } ?: dest.bottom)+host.dp(40).toDouble();place.speed.fill(0.0)
        shape.at[0]=host.dp(MINI).toDouble();shape.at[1]=f.h.toDouble();shape.speed.fill(0.0);for(part in f.parts) if((part.view as? Tip)?.shown!=host.activeNib()) part.seen.jump(0.0)
        shape.goal[0]=f.w.toDouble();shape.goal[1]=f.h.toDouble();open(true);host.header?.ways?.begin()
    }
    /** Takes hold of the pen of [f] as it is now, so that the tray can gather around it. Nothing moves by that. */
    private fun hold(f:Form) {
        val pen=f.parts.firstOrNull { it.view is Tip && it.view.shown==host.activeNib() } ?: return
        val nx=if(f.mini || f.across) pen.x else f.penX
        val ny=if(f.mini || !f.across) pen.y else f.penY
        if(nx==f.penX && ny==f.penY) return
        val k=spread(f)
        val px=place.at[0]+(nx-f.penX)*k;val py=place.at[1]+(ny-f.penY)*k
        val l=left();val u=top();val t=min(shape.at[0],shape.at[1])
        place.at[0]=px;place.at[1]=py
        if(shape.at[0]-t>=2.0) shape.at[2]=(px-t/2-l)/(shape.at[0]-t)
        if(shape.at[1]-t>=2.0) shape.at[3]=(py-t/2-u)/(shape.at[1]-t)
        f.penX=nx;f.penY=ny
    }
    private fun left():Double { val t=min(shape.at[0],shape.at[1]);return place.at[0]-shape.at[2]*(shape.at[0]-t)-t/2 }
    private fun top():Double { val t=min(shape.at[0],shape.at[1]);return place.at[1]-shape.at[3]*(shape.at[1]-t)-t/2 }
    /** How far the tray is open in the direction of [f], from 0 around the pen alone to 1. */
    private fun opened(f:Form):Float { if(f.mini) return 1f;val now=if(f.across) shape.at[0] else shape.at[1];return ((now-f.thick)/max(1f,f.long-f.thick)).toFloat().coerceIn(0f,1f) }
    /** Controls come a little closer to the pen while the tray closes, so that they are gathered and not cut off. */
    private fun spread(f:Form)=CLOSE+(1f-CLOSE)*opened(f)

    private fun step(seconds:Double):Boolean {
        val f=form ?: return false
        val seed=host.dp(MINI).toDouble().coerceAtMost(if(f.mini) f.w.toDouble() else 1e9)
        // It opens along its new edge only once it has closed along the old one. In between it is as small as the pen alone, never a large round shape.
        val w:Double;val h:Double
        if(gathered) { w=seed;h=seed }
        else if(f.mini) { w=f.w.toDouble();h=f.h.toDouble() }
        else if(f.across) { val open=shape.at[1]<=f.h*NARROW;h=if(open) f.h.toDouble() else f.h*PULL;w=if(open) f.w.toDouble() else f.h.toDouble() }
        else { val open=shape.at[0]<=f.w*NARROW;w=if(open) f.w.toDouble() else f.w*PULL;h=if(open) f.h.toDouble() else f.w.toDouble() }
        shape.goal[0]=w;shape.goal[1]=h
        place.step(seconds);shape.step(seconds)
        var turning=false
        for(part in f.parts) (part.view as? Tip)?.let { if(if(it.plain) it.shown==host.activeNib() && it.swing(seconds) else it.advance(seconds)) turning=true }
        if(reveal(f,seconds)) turning=true
        for(old in leaving) reveal(old,seconds)
        frame()
        if(dragging || gathered || turning || !place.settled(.15) || !shape.settled(.15)) return true
        if(!f.mini && (if(f.across) shape.goal[0] else shape.goal[1])<f.long-.5f) return true
        settle()
        return false
    }
    /** At rest in its form, in whole pixels. */
    private fun settle() {
        stop()
        val f=form ?: return
        for(old in leaving) for(part in old.parts) if(f.parts.none { it.view===part.view }) removeView(part.view)
        leaving=emptyList()
        place.jump((dest.left+f.penX).toDouble(),(dest.top+f.penY).toDouble())
        shape.jump(f.w.toDouble(),f.h.toDouble(),along(f.penX,f.w,f.thick).toDouble(),along(f.penY,f.h,f.thick).toDouble())
        for(part in f.parts) { val v=part.view;v.translationX=0f;v.translationY=0f;part.seen.jump(1.0);v.alpha=rest(v);(v as? Tip)?.let { it.arrive();if(it.plain) { it.lie() } } }
        clipChildren=true
        setLeftTopRightBottom(dest.left,dest.top,dest.right,dest.bottom)
        body(0f,0f,dest.width().toFloat(),dest.height().toFloat())
        requestLayout();invalidate()
    }

    // Moves render nodes directly. The window, page and ink surface stay out of it.
    private fun frame() {
        val f=form ?: return
        val l=left().toFloat();val u=top().toFloat();val r=l+shape.at[0].toFloat();val b=u+shape.at[1].toFloat()
        val il=floor(l).toInt();val iu=floor(u).toInt()
        setLeftTopRightBottom(il,iu,max(il+1,ceil(r).toInt()),max(iu+1,ceil(b).toInt()))
        body(l-il,u-iu,r-il,b-iu)
        stand(f,l,u,r,b,il,iu)
        for(old in leaving) stand(old,l,u,r,b,il,iu)
        invalidate()
    }
    /** Puts the controls of one form where they belong in the tray as it is now. */
    private fun stand(f:Form,l:Float,u:Float,r:Float,b:Float,il:Int,iu:Int) {
        val k=spread(f)
        for(part in f.parts) {
            val v=part.view;if(v.parent!==this) continue
            val x=place.at[0].toFloat()+(part.x-f.penX)*k;val y=place.at[1].toFloat()+(part.y-f.penY)*k
            v.translationX=x-part.width(v)/2f-il-v.left;v.translationY=y-part.height(v)/2f-iu-v.top
            v.alpha=rest(v)*part.seen.at[0].toFloat().coerceIn(0f,1f)
        }
    }
    /**
     * A control shows itself once the tray is open where it stands, and goes before the rim reaches it. The rim can pass it within one frame,
     * so its visibility follows at a pace of its own. True while one of them is still on its way.
     */
    private fun reveal(f:Form,seconds:Double):Boolean {
        val l=left();val u=top();val r=l+shape.at[0];val b=u+shape.at[1];val k=spread(f);val full=opened(f)>.999f;val soft=host.dp(16).toFloat();val rim=host.dp(5).toFloat()
        // What belongs to the old form is gone before the tray opens along its new edge, so that no control is there twice.
        val gone=if(f===form || form?.mini==true) 1f else ease((((if(f.across) shape.at[0] else shape.at[1])/f.thick-NARROW)/1.1).toFloat())
        var more=false
        for(part in f.parts) {
            val v=part.view;val pen=f===form && v is Tip && v.shown==host.activeNib()
            val x=place.at[0]+(part.x-f.penX)*k;val y=place.at[1]+(part.y-f.penY)*k
            val room=(if(f.across) min(x-l,r-x) else min(y-u,b-y)).toFloat()
            if(pen) { part.seen.jump(1.0);continue }
            // The agreed shelf: the others follow how far it is open and nothing else, so they come back the way they went and the old row is gone before the new one shows.
            if(f.keys.isNotEmpty()) { part.seen.jump(((opened(f)-.47)/.53).coerceIn(0.0,1.0));continue }
            part.seen.aim((gone*(if(full && f===form) 1f else ease((room-rim)/soft))).toDouble());part.seen.step(seconds)
            if(!part.seen.settled(.02)) more=true
        }
        return more
    }
    private fun Form.Part.width(v:View)=(v.layoutParams?.width ?: v.width).toFloat()
    private fun Form.Part.height(v:View)=(v.layoutParams?.height ?: v.height).toFloat()
    private fun rest(child:View)=if(child.isEnabled) 1f else .55f
    /** The instruments stand in the shelf: what reaches below its rim is cut off there, along its round ends too. */
    private val rim=Path()
    private val rimOf=RectF()
    private var rimIn=0f
    override fun drawChild(c:Canvas,child:View,time:Long):Boolean {
        if((child as? Tip)?.plain!=true) return super.drawChild(c,child,time)
        val i=(if((child as Tip).shown==host.activeNib()) .9f else 1f)*resources.displayMetrics.density
        if(rimOf!=tray || rimIn!=i) { rimOf.set(tray);rimIn=i;rim.rewind();val r=min(tray.width(),tray.height())/2-i;rim.addRoundRect(tray.left+i,tray.top+i,tray.right-i,tray.bottom-i,r,r,Path.Direction.CW) }
        val s=c.save();c.clipPath(rim);val more=super.drawChild(c,child,time);c.restoreToCount(s);return more
    }

    override fun onLayout(changed:Boolean,l:Int,t:Int,r:Int,b:Int) {
        super.onLayout(changed,l,t,r,b)
        if(moving) frame()
    }

    // Never let a tap reach a control before it can be seen.
    // A pull away from the dock, or any long one, moves the palette wherever it begins.
    override fun onInterceptTouchEvent(e:MotionEvent):Boolean {
        if(e.actionMasked==MotionEvent.ACTION_DOWN) { early=false;pulled.set(e.rawX,e.rawY);slid=false;held=keyAt(e);if(held>=0) touch.to(1.0) }
        if(e.actionMasked==MotionEvent.ACTION_UP || e.actionMasked==MotionEvent.ACTION_CANCEL) touch.to(0.0)
        if(e.actionMasked==MotionEvent.ACTION_MOVE && side!="mini" && !dragging) {
            val dx=e.rawX-pulled.x;val dy=e.rawY-pulled.y
            val away=when(side) { "left"->dx;"right"->-dx;"top"->dy;else->-dy }
            val along=if(side=="left"||side=="right") abs(dy) else abs(dx)
            val slop=ViewConfiguration.get(context).scaledTouchSlop
            if(held>=0 && !moving && along>slop && along>abs(if(vertical) dx else dy)) { slide(e);return true }
            if(held>=0 && along>=abs(if(vertical) dx else dy)) return false
            if(away>2*slop && away>along || hypot(dx,dy)>5*slop) return true
        }
        if(e.actionMasked!=MotionEvent.ACTION_DOWN || !moving) return super.onInterceptTouchEvent(e)
        val under=form?.parts.orEmpty().map { it.view }.filter { v->val x=v.left+v.translationX;val y=v.top+v.translationY;e.x>=x && e.x<x+v.width && e.y>=y && e.y<y+v.height }
        early=under.isNotEmpty() && under.none { it.alpha>=.4f*rest(it) }
        return early
    }

    /** Which tool of the agreed shelf is under the finger, or -1. */
    private fun keyAt(e:MotionEvent):Int { val f=form ?: return -1;if(f.keys.isEmpty() || moving) return -1;val n=(((if(f.across) e.x else e.y)/resources.displayMetrics.density-first)/pitch).roundToInt();return if(n in f.keys.indices) n else -1 }
    private fun along(e:MotionEvent):Float { val p=IntArray(2);getLocationOnScreen(p);return ((if(vertical) e.rawY-p[1] else e.rawX-p[0])/resources.displayMetrics.density-first)/pitch }
    /** The finger takes the lens. What it passes is only looked at; what it lets go on is chosen. Taken at the tool in use the lens keeps its distance to the finger, elsewhere it comes to it first. */
    private fun slide(e:MotionEvent) {
        val f=form ?: return;val last=f.keys.lastIndex.toFloat();val now=along(e)
        if(!slid) { slid=true;direct=held==f.keys.indexOf(host.activeNib());offset=if(direct) at.at[0].toFloat()-((if(vertical) pulled.y else pulled.x)-(if(vertical) e.rawY else e.rawX))/resources.displayMetrics.density/pitch-now else 0f;there.aim(1.0);host.dismissInspector() }
        // A finger that leaves the shelf altogether wants the shelf, not a tool. The lens goes home and the shelf comes along, without letting go first.
        val from=IntArray(2);getLocationOnScreen(from);val off=if(vertical) max(from[0]-e.rawX,e.rawX-from[0]-width) else max(from[1]-e.rawY,e.rawY-from[1]-height)
        if(off>host.dp(36)) { slid=false;held=-1;touch.to(0.0);aimLens(false);return }
        val free=now+offset;val to=if(free<0) free*.18f else if(free>last) last+(free-last)*.18f else free
        if(!direct && abs(at.at[0]-to)<.06) { direct=true }
        if(direct) { val was=at.at[0];speed?.computeCurrentVelocity(1000);val v=((if(vertical) speed?.yVelocity else speed?.xVelocity) ?: 0f)/resources.displayMetrics.density/pitch;at.jump(to.toDouble());at.push(v.toDouble());if(was!=at.at[0]) { nudge();invalidate() } } else { at.aim(to.toDouble());Motion.run(gliding) }
    }
    private fun letGo(e:MotionEvent) {
        val f=form ?: return
        // Every instrument's spring starts from the lift it shows now.
        for(part in f.parts) (part.view as? Tip)?.let { t -> sliding(t)?.let(t::handoff) }
        slid=false;touch.to(0.0);val v=at.speed[0]
        if(e.actionMasked==MotionEvent.ACTION_CANCEL) { aimLens(false);return }
        // A quick flick reaches a little further, never past the next tool.
        val n=(at.at[0]+(v*.009).coerceIn(-.6,.6)).roundToInt().coerceIn(f.keys.indices);val was=f.keys.indexOf(host.activeNib())
        if(n==was) aimLens(false) else (f.parts.firstOrNull { (it.view as? Tip)?.order==f.keys[n] }?.view as? Tip)?.let { it.performClick();it.announceForAccessibility(it.contentDescription) }
    }
    private fun place(r:Rect) {
        val p=layoutParams as LayoutParams
        if(p.leftMargin==r.left && p.topMargin==r.top && p.width==r.width() && p.height==r.height()) return
        p.leftMargin=r.left;p.topMargin=r.top
        p.width=r.width();p.height=r.height()
        requestLayout()
    }
    fun bind() {
        val color=host.settings.preset.color or Color.BLACK
        for(i in 0 until childCount) when(val v=getChildAt(i)) {
            is Tip->v.bind()
            is InkChip->v.bind()
            is Swatch->v.isSelected=if(v.index==5) color !in hues else color==hues[v.index]
        }
        if(!slid) aimLens(false)
    }
    fun history(canUndo:Boolean,canRedo:Boolean) {
        fun status(tag:String,enabled:Boolean) {
            val v=findViewWithTag<View>(tag) ?: return
            if(v.isEnabled!=enabled){v.isEnabled=enabled;v.alpha=rest(v)}
        }
        status("Undo",canUndo)
        status("Redo",canRedo)
        if(moving) frame()
    }
    private fun position(x:Float,y:Float) {
        host.prefs.edit {putFloat("bubble.x",x);putFloat("bubble.y",y)}
        arrange()
    }
    private val last=PointF()
    private var speed:VelocityTracker?=null
    /** The speed of the finger itself. The view moves under it, so its own coordinates would tell nothing. */
    private fun measure(e:MotionEvent) {
        val copy=MotionEvent.obtain(e);copy.offsetLocation(e.rawX-e.x,e.rawY-e.y)
        if(e.actionMasked==MotionEvent.ACTION_DOWN || speed==null) { speed?.recycle();speed=VelocityTracker.obtain() }
        speed?.addMovement(copy);copy.recycle()
    }
    /** The edge it would come to: the one the finger is at, or else the one it is thrown to. */
    private fun landing(x:Float,y:Float,vx:Float,vy:Float):String {
        fun near(x:Float,y:Float)=listOf("left" to x,"right" to 1-x,"top" to y,"bottom" to 1-y).minBy { it.second }
        val here=near(x,y)
        return if(here.second<.16f) here.first else near(x+vx*THROW,y+vy*THROW).first
    }
    private fun drag(grab:View) {
        var edge=""
        var waited=false
        val threshold=ViewConfiguration.get(context).scaledTouchSlop
        val hold=Runnable { if(!dragging && !slid) { waited=true;if(grab===this) host.paletteOptions() else grab.performLongClick() } }
        grab.setOnTouchListener { view,e ->
            measure(e)
            if(slid) { if(e.actionMasked==MotionEvent.ACTION_UP || e.actionMasked==MotionEvent.ACTION_CANCEL) { letGo(e);speed?.recycle();speed=null } else slide(e);return@setOnTouchListener true }
            if(e.actionMasked!=MotionEvent.ACTION_MOVE || hypot(e.rawX-pulled.x,e.rawY-pulled.y)>threshold) grab.removeCallbacks(hold)
            when(e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { pulled.set(e.rawX,e.rawY);last.set(e.rawX,e.rawY);dragging=false;waited=false;if(!roomy) grab.postDelayed(hold,ViewConfiguration.getLongPressTimeout().toLong()) }
                MotionEvent.ACTION_MOVE -> {
                    if(!dragging && hypot(e.rawX-pulled.x,e.rawY-pulled.y)>threshold) {
                        // Taken hold of on its way or at rest, it is under the finger from where it is now. It never finishes a move first.
                        dragging=true;adrift=true;last.set(e.rawX,e.rawY);host.quickInks?.leave()
                        form?.let(::hold)
                        if(side!="mini" && !Motion.still) { gathered=true;place.role=Role.PRESS }
                        if(!Motion.still) go() else clipChildren=false
                    }
                    if(dragging) {
                        val w=host.panel.width;val h=host.panel.height;val pos=IntArray(2)
                        host.panel.getLocationOnScreen(pos)
                        val half=min(shape.at[0],shape.at[1])/2
                        place.at[0]=(place.at[0]+e.rawX-last.x).coerceIn(min(half+host.dp(5),w/2.0),max(w-half-host.dp(5),w/2.0));place.at[1]=(place.at[1]+e.rawY-last.y).coerceIn(min(safeTop+half+host.dp(8),h/2.0),max(h-half-host.dp(8),h/2.0))
                        last.set(e.rawX,e.rawY)
                        // The tray gathers under the finger. The single pen stays where it was taken.
                        if(gathered) place.aim((e.rawX-pos[0]).toDouble(),(e.rawY-pos[1]).toDouble()) else { place.goal[0]=place.at[0];place.goal[1]=place.at[1] }
                        frame()
                        if(side!="mini") {
                            speed?.computeCurrentVelocity(1000,host.dp(1600).toFloat())
                            edge=landing((e.rawX-pos[0])/w,(e.rawY-pos[1])/h,(speed?.xVelocity ?: 0f)/w,(speed?.yVelocity ?: 0f)/h)
                            val mark=preview ?: View(host).also { it.background=host.round(host.colors.accent,4);it.alpha=.55f;host.panel.addView(it);preview=it }
                            val hor=edge=="top"||edge=="bottom"
                            mark.layoutParams=LayoutParams(if(hor) w/2 else host.dp(4),if(hor) host.dp(4) else h/2,
                                when(edge){"top"->Gravity.TOP or Gravity.CENTER_HORIZONTAL;"right"->Gravity.END or Gravity.CENTER_VERTICAL
                                    "left"->Gravity.START or Gravity.CENTER_VERTICAL;else->Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL}).apply {
                                if(edge=="top") topMargin=safeTop
                            }
                        }
                    }
                }
                MotionEvent.ACTION_CANCEL,MotionEvent.ACTION_UP -> {
                    preview?.let(host.panel::removeView);preview=null
                    val moved=dragging;dragging=false
                    val most=host.dp(1600).toFloat();speed?.computeCurrentVelocity(1000,most)
                    val vx=speed?.xVelocity ?: 0f;val vy=speed?.yVelocity ?: 0f;speed?.recycle();speed=null
                    if(e.actionMasked==MotionEvent.ACTION_CANCEL) { arrange();if(adrift) open(!Motion.still) }
                    else if(!moved) { if(waited) waited=false else if(view!==this) view.performClick() else if(roomy && !early && !compact && (side=="left" || side=="right")) host.paletteOptions() }
                    else if(side=="mini") {
                        // It glides on a little and stays where it comes to rest.
                        val size=shape.at[0];val w=host.panel.width;val h=host.panel.height;fun rest(v:Double,least:Double,most:Double)=v.coerceIn(min(least,max(0.0,most)),max(0.0,most))
                        val x=rest(place.at[0]-size/2+vx*GLIDE,host.dp(5).toDouble(),w-size-host.dp(5));val y=rest(place.at[1]-size/2+vy*GLIDE,safeTop+host.dp(8).toDouble(),h-size-host.dp(8))
                        place.push(vx.toDouble(),vy.toDouble())
                        position((x/max(1.0,w-size)).toFloat().coerceIn(0f,1f),(y/max(1.0,h-size)).toFloat().coerceIn(0f,1f))
                        if(adrift) open(!Motion.still)
                    } else {
                        // It goes where the mark was. Nobody is promised one edge and given another.
                        place.push(vx.toDouble(),vy.toDouble())
                        host.setDock(edge);if(adrift) open(!Motion.still)
                    }
                }
            }
            true
        }
    }
    override fun onDetachedFromWindow() {
        stop()
        preview?.let(host.panel::removeView);preview=null
        super.onDetachedFromWindow()
    }
    override fun onDraw(canvas:Canvas) {
        pane.finish=form?.let { !it.mini && it.keys.isNotEmpty() } ?: false
        super.onDraw(canvas)
        // No selection circle and no second refraction: only the housing bends the page.
        form?.let { rules(canvas,it,if(moving) ease((opened(it)-.82f)/.18f) else 1f) }
        for(old in leaving) rules(canvas,old,ease((opened(old)-.82f)/.18f))
    }
    /** The lens lies in the glass of the shelf and bends what that already shows. It shrinks into the pen as the shelf closes around it. */
    private fun lens(c:Canvas) {
        val f=form ?: return;if(f.keys.isEmpty()) return;val d=resources.displayMetrics.density;val open=if(moving) ease(opened(f)) else 1f
        val size=LENS*min(1f,f.ratio)*d*open*there.at[0].toFloat().coerceIn(0f,1f);if(size<6*d) return
        val k=spread(f);val along=(first+at.at[0].toFloat()*pitch)*d
        val x=if(moving) place.at[0].toFloat()+((if(f.across) along else f.w/2)-f.penX)*k-left else if(f.across) along else width/2f
        val y=if(moving) place.at[1].toFloat()+((if(f.across) f.h/2 else along)-f.penY)*k-top else if(f.across) height/2f else along
        lens.vx=if(f.across) (at.speed[0]*pitch).toFloat() else 0f
        lens.draw(c,x-size/2,y-size/2,x+size/2,y+size/2,host.settings.night,host.tier(),page(),host.ground(),pane)
    }
    private fun rules(c:Canvas,f:Form,strength:Float) {
        if(f.mini || strength<=0f) return
        val dock=f.side;val small=f.small;val wide=f.wide
        val w=tray.width();val h=tray.height()
        c.save();c.translate(tray.left,tray.top)
        separators(c,f,dock,small,wide,w,h,strength)
        c.restore()
    }
    private fun separators(c:Canvas,f:Form,dock:String,small:Boolean,wide:Boolean,w:Float,h:Float,strength:Float) {
        line.color=host.colors.faint
        line.alpha=(120*strength).roundToInt()
        if(!wide) {
            // Quiet separators after the history buttons and the tools, and a short pill on the grip.
            val across=dock!="left" && dock!="right"
            val half=host.dp(1)/2f+.35f
            fun mark(v:View?,after:Boolean,length:Float) {
                v ?: return
                if(across) {
                    val x=(if(after) v.right else v.left)+v.translationX-tray.left
                    c.drawRoundRect(x-half,h/2-length/2,x+half,h/2+length/2,half,half,line)
                } else {
                    val y=(if(after) v.bottom else v.top)+v.translationY-tray.top
                    c.drawRoundRect(w/2-length/2,y-half,w/2+length/2,y+half,half,half,line)
                }
            }
            if(small && f.keys.isEmpty()) return
            if(f.keys.isNotEmpty()) {
                // One quiet line before the ink, and six small dots to take the shelf by, each with a light under it.
                val d=resources.displayMetrics.density;val night=host.settings.night;val g=1.65f*d
                fun begins(v:View)=if(across) v.left+v.translationX-tray.left else v.top+v.translationY-tray.top
                // No divider: its place keeps its touch partition only.
                f.grip?.let { v -> val m=begins(v)+(if(across) v.width else v.height)+(6-GRIP)*f.ratio*d
                    // The grip drawn once, quietly, in the secondary foreground: no embossed light under each dot.
                    line.color=if(night) 0xFF94A4BD.toInt() else 0xFF58667C.toInt();line.alpha=(line.alpha*strength).roundToInt();val r=1.35f*g
                    for(a in -1..1 step 2) for(b in -1..1) { val x=a*3.2f*g;val y=b*6.4f*g;if(across) c.drawCircle(m+x,h/2+y,r,line) else c.drawCircle(w/2+y,m+x,r,line) } }
                return
            }
            val rule=(if(across) h else w)*.42f
            mark(f.redo,true,rule)
            if(!across) mark(f.colors,false,rule)
            f.grip?.let { g ->
                val x=(g.left+g.right)/2f+g.translationX-tray.left
                c.drawRoundRect(x-half*1.6f,h*.3f,x+half*1.6f,h*.7f,half*1.6f,half*1.6f,line)
            }
            return
        }
        if(dock!="left" && dock!="right") {
            if(!small) c.drawRect(w*.671f,h*.15f,w*.671f+1.7f,h*.86f,line)
            c.drawRoundRect(w*.473f,h*.065f,w*.527f,h*.115f,8f,8f,line)
        } else if(!small) {
            c.drawRect(w*.18f,h*.147f,w*.82f,h*.147f+1.5f,line)
            c.drawRect(w*.18f,h*.707f,w*.82f,h*.707f+1.5f,line)
        }
    }
    private companion object {
/** How much nearer the pen the other controls stand when the tray is closed. */
        const val CLOSE=.72f
        /** The tray opens along its new edge when it is this many times as long as it is thick along the old one. */
        const val NARROW=1.3
        /** Closing, it heads for less than its thickness, so that the last bit does not crawl. It is told better before it gets there. */
        const val PULL=.55
        /** How long a thrown tray glides on, in seconds, when it is told where it will come to rest. */
        const val GLIDE=.022f
        /** A throw of the whole shelf reaches further, to the edge it was meant for. */
        const val THROW=.11f
        // Undo, redo, seven tools, grip, six swatches, insert and more.
        const val SHELF_CELLS=18
        // Undo, redo, seven tools, ink chip, insert and more.
        const val RAIL_CELLS=12
        // Not a palette tag, so a configuration change never reopens it as a pen inspector.
        const val COLORS="colors-popover"
    }
}
internal fun MainActivity.insertOptions() {
    choices("Insert",buildList {
        add("Write text" to { toggleText() })
        if(copiedInk!=null) add("Paste ink" to {pasteSelection()})
        if(doc.kind!=Kind.PDF && doc.kind!=Kind.CANVAS) add("Blank page" to {changePage(doc,page,PageEdit.INSERT,page+1)})
        add("Import PDF" to {pick(false)})
    })
}

/** The pen that is chosen writes with this ink from its next stroke on. */
internal fun MainActivity.useInk(rgb:Int) {
    val pen=settings.preset.copy(color=(settings.preset.color and Color.BLACK) or (rgb and 0xffffff))
    prefs.edit { putInt("color${chosen()}",pen.color) }
    settings.preset=pen;rememberInk(rgb);chooseMode(Mode.WRITE)
}

internal fun MainActivity.useWidth(slot:Int,width:Float) {
    prefs.edit { putFloat("width$slot",width) }
    if(chosen()==slot) settings.preset=favorite(slot)
    chooseMode(Mode.WRITE)
}

/**
 * Six quick inks, 284 by 54, or with a [slot] the five widths of that pen, 260 by 54. The middle comes to stand 78 from the middle of the shelf. It is a part of the
 * page's own window: a pen that lands beside it closes it and writes with the same touch. The keys are 48 wide and lie side by side; the inks stand a little closer.
 */
@Suppress("ViewConstructor")
internal class InkStrip(private val app:MainActivity,private val shelf:Palette,val anchor:View,private val side:String,val slot:Int=-1):Glass(app,folio.design.Glass.Surface.PALETTE) {
    private val across=side!="left" && side!="right"
    private val count=if(slot<0) quick.size else widths.size
    private val long=if(slot<0) 288 else 260
    var open=false
        private set
    private val b=Moving(this,Role.PANEL,.003) { stand(it.toFloat()) }
    private var x0=0f
    private var y0=0f
    init {
        contentDescription=if(slot<0) "Quick inks" else "Quick widths"
        val edge=app.dp((long-48*count)/2)
        for(n in 0 until count) addView(Drop(app,slot,n,if(slot<0) (2.5f-n)*4f else 0f,across),LayoutParams(app.dp(if(across) 48 else 54),app.dp(if(across) 54 else 48)).apply { if(across) leftMargin=edge+n*app.dp(48) else topMargin=edge+n*app.dp(48) })
    }
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) { super.onSizeChanged(w,h,oldw,oldh);val i=if(slot<0) app.dp(2).toFloat() else 0f;if(across) body(i,0f,w-i,h.toFloat()) else body(0f,i,w.toFloat(),h-i) }
    fun come() {
        val w=app.dp(if(across) long else 54);val h=app.dp(if(across) 54 else long);val a=IntArray(2);val p=IntArray(2);val s=IntArray(2);anchor.getLocationInWindow(a);app.panel.getLocationInWindow(p);shelf.getLocationInWindow(s);val gap=app.dp(8);val well=(anchor as? InkChip)?.shift ?: 0f
        val cx=if(across) a[0]-p[0]+anchor.width/2f+well else s[0]-p[0]+shelf.width/2f;val cy=if(across) s[1]-p[1]+shelf.height/2f else a[1]-p[1]+anchor.height/2f+well
        x0=if(across) (cx-w/2).coerceIn(gap.toFloat(),max(gap,app.freeWidth()-gap-w).toFloat()) else cx-w/2
        y0=if(across) cy-h/2 else (cy-h/2).coerceIn(gap.toFloat(),max(gap,app.panel.height-gap-h).toFloat())
        open=true;app.quickInks=this;app.header?.follow();app.panel.addView(this,LayoutParams(w,h));stand(0f);b.to(1.0);((0 until childCount).map(::getChildAt).firstOrNull { it.isSelected } ?: getChildAt(0)).requestFocus()
    }
    private fun stand(v:Float) {
        val way=(SHELF/2+38)*resources.displayMetrics.density*v*(if(side=="top" || side=="left") 1 else -1)
        translationX=x0+if(across) 0f else way;translationY=y0+if(across) way else 0f;alpha=v.coerceIn(0f,1f)
    }
    /** Goes back into the shelf, from wherever it is. It takes no touch any more from this moment. */
    fun leave() { if(!open) return;open=false;if(app.quickInks===this) app.quickInks=null;app.header?.follow();b.to(0.0) { (parent as? ViewGroup)?.removeView(this) } }
    // While it still comes out of the shelf it lies over the keys. A quick second touch there is meant for them.
    override fun dispatchTouchEvent(e:MotionEvent)=if(open && (e.actionMasked!=MotionEvent.ACTION_DOWN || b.value>.75)) super.dispatchTouchEvent(e) else false
}
@Suppress("ViewConstructor")
private class Drop(private val app:MainActivity,private val slot:Int,private val n:Int,private val shift:Float,private val across:Boolean):View(app) {
    private val p=Paint(Paint.ANTI_ALIAS_FLAG)
    /** A marker is several times as broad as a pen: its five widths are four times as broad, the last as broad as a marker can be. */
    private val broad=if(slot>=0 && app.favorite(slot).tool==Tool.HIGHLIGHTER) 4f else 1f
    private val width1=if(slot<0) 0f else (widths[n]*broad).coerceAtMost(if(broad>1f) 32f else 10f)
    init {
        tag=if(slot<0) "color$n" else "width$n";isFocusable=true;buttonRole()
        contentDescription=if(slot<0) "${quick[n].first} ink" else "${if(width1%1f==0f) width1.toInt().toString() else width1.toString()} points wide";tooltipText=contentDescription
        isSelected=if(slot<0) (app.settings.preset.color or Color.BLACK)==quick[n].second else abs(app.favorite(slot).width-width1)<.05f
        setOnClickListener { if(slot<0) app.useInk(quick[n].second) else app.useWidth(slot,width1);app.quickInks?.leave() }
    }
    override fun onDraw(c:Canvas) {
        val d=resources.displayMetrics.density;c.translate(width/2f+(if(across) shift*d else 0f),height/2f+(if(across) 0f else shift*d));p.style=Paint.Style.FILL
        p.color=if(slot<0) quick[n].second else app.colors.ink;c.drawCircle(0f,0f,(if(slot<0) 11.5f else widths[n]/2+1)*d*(if(isPressed) .9f else 1f),p)
        if(isSelected) { p.style=Paint.Style.STROKE;p.strokeWidth=1.5f*d;p.color=if(app.settings.night) 0xFFBFD3F1.toInt() else 0xFF345F9F.toInt();c.drawCircle(0f,0f,16*d,p) }
        if(isFocused) { p.style=Paint.Style.STROKE;p.strokeWidth=2*d;p.color=app.colors.focus;c.drawCircle(0f,0f,19.5f*d,p) }
    }
    override fun drawableStateChanged() { super.drawableStateChanged();invalidate() }
}
