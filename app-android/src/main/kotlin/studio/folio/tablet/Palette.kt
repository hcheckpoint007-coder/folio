package studio.folio.tablet

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.*
import android.view.*
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.*
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import folio.PageEdit
import folio.Tool
import folio.Kind
import kotlin.math.*

private val slots=intArrayOf(0,3,2,-1,-1,-1,1)
private val hues=intArrayOf(0xff202622.toInt(),0xff006aff.toInt(),0xff26c85b.toInt(),0xffffd319.toInt(),0xffff343e.toInt())
private val names=listOf("Black","Blue","Green","Yellow","Red","Spectrum")
private fun MainActivity.chosen()=prefs.getInt("favorite",0)

// Compact controls are the default for new and existing installs. Comfortable
// restores the 8.1 sizing exactly. All sizes are dp.
internal const val COMFORTABLE="comfortableControls"
internal const val SHELF=68
internal const val RAIL=68
internal const val MINI=52
internal const val SWATCH=20
private const val ENDS=10
// Art scale in dp per nib-art unit. At rest the visible nibs are 30 to 37dp on the
// shelf (depth 99 to 121 units) and 28 to 37dp on the rail (81 to 110 units).
private const val SHELF_ART=.305f
private const val RAIL_ART=.34f
internal val MainActivity.comfortable get()=prefs.getBoolean(COMFORTABLE,false)
internal fun MainActivity.useComfortable(on:Boolean) {
    dismissInspector()
    prefs.edit { putBoolean(COMFORTABLE,on) }
    penShelf()
}
private fun MainActivity.activeNib()=when(settings.mode) {
    Mode.ERASE,Mode.CUT -> 3
    Mode.LASSO -> 4
    Mode.RULER -> 5
    else -> slots.indexOf(chosen()).coerceAtLeast(0)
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
private fun MainActivity.paletteOptions() {
    choices("Palette", listOf(
        "Dock palette" to { positionMenu() },
        "Minimize" to { minimize(true) },
        (if(autoHide) "Auto-minimize · On" else "Auto-minimize · Off") to { toggleAuto() },
        (if(comfortable) "Tool size · Comfortable" else "Tool size · Compact") to { useComfortable(!comfortable) },
        "Customize" to { customize(chosen()) },
        "Writing tools" to { toolMenu() }
    ))
}

@Suppress("ViewConstructor")
private class Tip(private val owner:MainActivity, val order:Int,val side:String) : View(owner) {
    private var art:NibArt?=null
    private val p=Paint(Paint.ANTI_ALIAS_FLAG)
    private val pose=NibPose()
    private val origin=NibPose()
    private val goal=NibPose()
    private var blend=1f
    private var travelling=false
    private var goalWidth=0f
    private var goalHeight=0f
    // 0 at rest, 1 when selected. Pen hover and touch raise a resting tool slightly.
    private var lift=0f
    private var aim=0f
    private var spring:ValueAnimator?=null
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
        val name=listOf("Fine pen","Monoline","Highlighter","Eraser","Lasso","Ruler","Pencil")[index]
        tag=when { side=="mini" -> "expand";slot>=0->"favorite$slot"; i==3->"eraser";i==4->Mode.LASSO;else->Mode.RULER }
        isSelected=side!="mini" && i==activeNib() && settings.mode!=Mode.PAN && settings.mode!=Mode.EXCERPT
        val ink=penColors.firstOrNull { it.first==(preset.color or Color.BLACK) }?.second ?: "Custom ink"
        contentDescription=when {
            side=="mini" -> "Expand palette · $name"
            slot<0 -> name
            else -> getString(R.string.pen_favorite,slot+1,name,ink,preset.width)
        }
        tooltipText=contentDescription
        val tint=if(index==6 && !isSelected) 0xff363335.toInt() else preset.color
        if(art?.index!=index || art?.color!=tint || art?.dark!=settings.night) art=NibArt(index,tint,settings.night)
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
            isPressed || isHovered -> .26f
            else -> 0f
        }
        if(next==aim) return
        aim=next
        spring?.cancel()
        spring=null
        if(!isLaidOut || !ValueAnimator.areAnimatorsEnabled()) { lift=next;return }
        spring=ValueAnimator.ofFloat(lift,next).apply {
            duration=if(next>lift) 240 else 180
            interpolator=if(next==1f) OvershootInterpolator(1.15f) else DecelerateInterpolator(1.6f)
            addUpdateListener { lift=it.animatedValue as Float;invalidate() }
            start()
        }
    }
    private fun current():NibPose {
        val drawn=art ?: return pose
        if(blend<1f) {
            drawn.place(goalWidth,goalHeight,side,lift,goal,cap)
            pose.blend(origin,goal,blend)
        } else drawn.place(width.toFloat(),height.toFloat(),side,lift,pose,cap)
        return pose
    }
    /** Continue from whatever [previous] shows now, including a half-finished move. */
    fun travelFrom(previous:Tip,width:Int,height:Int) {
        origin.set(previous.current())
        goalWidth=width.toFloat();goalHeight=height.toFloat()
        blend=0f
        travelling=true
    }
    /** Only a tool that was already on screen travels. A new one is drawn in place while it fades in. */
    fun advance(t:Float) {
        if(!travelling) return
        blend=t
        travelling=t<1f
        invalidate()
    }
    override fun onDetachedFromWindow() {
        spring?.cancel();spring=null
        lift=aim
        super.onDetachedFromWindow()
    }
    override fun onDraw(canvas:Canvas) {
        if(isPressed || isFocused) {
            p.style=Paint.Style.FILL
            p.color=if(isFocused) owner.colors.selected else 0x14808080
            canvas.drawRoundRect(1f,1f,width-1f,height-1f,14f,14f,p)
            if(isFocused) {
                p.style=Paint.Style.STROKE;p.color=owner.colors.accent;p.strokeWidth=4f
                canvas.drawRoundRect(2f,2f,width-2f,height-2f,14f,14f,p)
            }
        }
        art?.draw(canvas,current())
    }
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
    init { isFocusable=true;buttonRole();tag="colors" }
    fun bind() {
        val rgb=owner.settings.preset.color or Color.BLACK
        val name=penColors.firstOrNull { it.first==rgb }?.second ?: names.getOrNull(hues.indexOf(rgb)) ?: "Custom"
        contentDescription="Ink color · $name"
        tooltipText=contentDescription
        invalidate()
    }
    override fun onDraw(canvas:Canvas) {
        val dp=resources.displayMetrics.density
        val r=owner.dp(SWATCH)/2f
        canvas.translate(width/2f,height/2f)
        if(isPressed || isFocused) {
            p.style=Paint.Style.FILL;p.color=if(isFocused) owner.colors.selected else 0x14808080
            canvas.drawCircle(0f,0f,min(width,height)/2f-dp,p)
        }
        p.style=Paint.Style.FILL
        p.color=owner.settings.preset.color or Color.BLACK
        canvas.drawCircle(0f,0f,r,p)
        // A ring with a gap says "more colors" without another glyph.
        p.style=Paint.Style.STROKE;p.strokeWidth=1.6f*dp;p.color=owner.colors.soft
        canvas.drawArc(-r-4*dp,-r-4*dp,r+4*dp,r+4*dp,-60f,300f,false,p)
        if(isFocused) { p.color=owner.colors.accent;p.strokeWidth=2.7f*dp;canvas.drawCircle(0f,0f,r+6.5f*dp,p) }
    }
}

/** Docks in page coordinates without moving, remeasuring or replacing the InkPage. */
/**
 * One control in a transition. Shared controls move between two panel positions.
 * A control that exists on one side only keeps its place along that dock and fades.
 */
private class Track(val child:View,val from:Rect,val to:Rect,val start:Float,val finish:Float,val dock:Rect?=null) {
    var shown=start
}

@Suppress("ViewConstructor")
internal class Palette(owner:MainActivity):Glass(owner,true) {
    private var layoutKey=""
    private var side="bottom"
    var dragging=false
        private set
    private var motion:ValueAnimator?=null
    internal val inMotion get() = !settled
    private val original=Rect()
    private val pulled=PointF()
    private var early=false
    // A transition draws real intermediate bounds without a window layout pass per frame.
    // Margins always hold the destination, so an unrelated layout cannot strand a control.
    private val begin=Rect()
    private val end=Rect()
    private var tracks=emptyList<Track>()
    private var progress=1f
    private var priorSide=""
    private var priorCompact=false
    private var held:Rect?=null
    /** False while controls are travelling between docks. */
    val settled get()=motion==null && held==null
    private val line=Paint(Paint.ANTI_ALIAS_FLAG)
    private var compact=false
    // Comfortable is the 8.1 geometry. Otherwise the dock is one row or column of
    // 48dp targets, and [folded] puts the six swatches behind one current-ink chip.
    private var roomy=false
    private var folded=false
    private var priorRoomy=false
    private val vertical get()=side=="left" || side=="right"
    private var preview:View?=null
    private val hit get()=host.dp(48)
    private val safeTop get()=max(host.bar.height-host.dp(6),host.dp(if(host.focusMode) 4 else 62))
    private fun bounds():Rect {
        roomy=host.comfortable
        folded=false
        val w=host.panel.width
        val h=host.panel.height
        val full=if(host.split==null) min(host.desk.height,h+host.dp(32)) else h
        val pad=host.dp(8)
        val preferred=host.prefs.getString(host.dockKey(),"bottom") ?: "bottom"
        side=when {
            host.collapsed || host.focusMode -> "mini"
            preferred in listOf("left","right") && h-safeTop<hit*4 -> "bottom"
            else -> preferred
        }
        if(side=="mini") {
            val size=(if(roomy) max(hit,(min(w*.0645f,full*.103f)).roundToInt()) else host.dp(MINI)).coerceAtMost(min(w,h))
            val x=(host.prefs.getFloat("bubble.x",.0347f)*(w-size)).roundToInt().coerceIn(0,w-size)
            val y=(if(host.prefs.contains("bubble.y")) host.prefs.getFloat("bubble.y",1f)*(h-size) else full*.889f-size/2f).roundToInt().coerceIn(min(safeTop,h-size),h-size)
            return Rect(x,y,x+size,y+size)
        }
        val ends=host.dp(ENDS)
        if(vertical && !roomy) {
            // Two swatch columns need 96dp. One column of targets fits 68dp, so colors fold.
            folded=true
            val rw=min(host.dp(RAIL),(w-2*pad).coerceAtLeast(1))
            val top=max(safeTop,(full*.111f).roundToInt()).coerceAtMost(h-1)
            val room=min(h-top-pad,(full*.85f).roundToInt()).coerceAtLeast(1)
            val need=RAIL_CELLS*hit+2*ends
            val rh=min(room,need)
            val y=top+(room-rh)/2
            val inset=max(pad,(w*.0076f).roundToInt())
            val x=if(side=="right") w-rw-inset else inset
            compact=rh<need
            return Rect(x,y,x+rw,y+rh)
        }
        if(!roomy) {
            val room=(w-2*pad).coerceAtLeast(1)
            folded=SHELF_CELLS*hit+2*ends>room
            val need=(if(folded) SHELF_CELLS-5 else SHELF_CELLS)*hit+2*ends
            val rw=min(room,need)
            val rh=min(host.dp(SHELF),(h-safeTop-pad).coerceAtLeast(hit))
            val x=(w-rw)/2
            val y=if(side=="top") safeTop else min(h-pad,(full*.947f).roundToInt())-rh
            compact=rw<need
            return Rect(x,y,x+rw,y+rh)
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
    fun arrange() {
        val previous=side
        val wasCompact=compact
        val wasRoomy=roomy
        val dest=bounds()
        val key="$side/$dest/$compact/$roomy/$folded/"+(if(compact)host.chosen() else "")
        val animated=isLaidOut && ValueAnimator.areAnimatorsEnabled()
        if(key==layoutKey) {
            bind()
            // A drag released over its own dock glides home.
            if(held!=null && !dragging) {
                if(animated) travel(Rect(left,top,right,bottom),dest,children().map { child ->
                    Track(child,onPanel(child),goal(child,dest),1f,1f)
                }) else { held=null;requestLayout() }
            }
            return
        }
        val animate=animated && layoutKey.isNotBlank() && (previous!=side || held!=null || side=="mini" && !dropped)
        layoutKey=key
        val start=Rect(left,top,right,bottom)
        // Keep what is on screen right now. An interrupted move continues from here.
        class Shown(val view:View,val area:Rect,val visible:Float)
        val prior=LinkedHashMap<Any,Shown>()
        if(animate) for(child in children()) {
            val visible=tracks.firstOrNull { it.child===child }?.shown ?: 1f
            prior[identity(child)]=Shown(child,onPanel(child),visible)
        }
        stop()
        held=null
        priorSide=if(animate) previous else ""
        priorCompact=wasCompact
        priorRoomy=wasRoomy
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
            setOnClickListener { host.paletteOptions() }
            background=android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused),host.round(0,12,host.colors.accent))
            }
        }
        val art=if(roomy || side=="mini") Float.MAX_VALUE
            else resources.displayMetrics.density*(if(vertical) RAIL_ART else SHELF_ART)
        fun tip(i:Int)=Tip(host,i,side).apply {
            val slot=slots[i]
            cap=art
            bind()
            setOnClickListener {
                when {
                    side=="mini" -> if(host.focusMode) host.toggleFocus() else host.minimize(false)
                    slot>=0 && isSelected -> host.inspectNib(this,slot)
                    slot>=0 -> {
                        host.prefs.edit { putInt("favorite",slot) }
                        host.settings.preset=host.favorite(slot)
                        host.chooseMode(Mode.WRITE)
                    }
                    i==3 && isSelected -> host.inspectNib(this,-1)
                    i==3 -> host.chooseMode(if(host.prefs.getBoolean("partial",false)) Mode.CUT else Mode.ERASE)
                    i==4 -> host.chooseMode(Mode.LASSO)
                    else -> host.chooseMode(if(isSelected) Mode.WRITE else Mode.RULER)
                }
            }
            if(slot>=0 && side!="mini") editFavorite { host.customize(slot) }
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
            compact -> {
                val length=if(vertical)th else tw
                // Stable compact slots keep the current writing nib available during erasing.
                val nib=slots.indexOf(host.chosen()).coerceAtLeast(0)
                val controls=mutableListOf<View>(undo,tip(nib))
                if(length>=hit*4) controls.add(tip(3))
                if(length>=hit*8) {
                    for(i in listOf(0,1,2,6,4,5)) {
                        if(i!=nib && controls.size+3<=length/hit) controls.add(tip(i))
                    }
                }
                if(length>=hit*5) controls.add(grip)
                controls.add(more)
                val cell=length.toFloat()/controls.size
                controls.forEachIndexed { n,v ->
                    val m=(n+.5f)*cell
                    val size=min(cell,hit.toFloat())
                    if(vertical) add(v,tw/2f,m,if(v is Tip)tw.toFloat() else size,size)
                    else add(v,m,th/2f,size,if(v is Tip)th.toFloat() else size)
                }
                drag(grip)
            }
            !roomy -> {
                // One line of full targets. Tools keep the whole thickness so each nib meets the edge.
                val line=listOf(undo,redo)+(0..6).map(::tip)+(if(vertical) emptyList() else listOf(grip))+
                    (if(folded) listOf(chip) else (0..5).map(::swatch))+listOf(plus,more)
                val start=((if(vertical) th else tw)-line.size*hit)/2f
                line.forEachIndexed { n,v ->
                    val m=start+(n+.5f)*hit
                    if(vertical) add(v,tw/2f,m,if(v is Tip) tw.toFloat() else hit.toFloat(),hit.toFloat())
                    else add(v,m,th/2f,hit.toFloat(),if(v is Tip) th.toFloat() else hit.toFloat())
                }
                if(!vertical) drag(grip)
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
        if(animate) {
            val moves=ArrayList<Track>()
            for(child in children()) {
                val to=goal(child,dest)
                val old=prior.remove(identity(child))
                moves.add(if(old==null) Track(child,Rect(to),to,0f,1f,dest) else {
                    if(child is Tip && old.view is Tip) child.travelFrom(old.view,to.width(),to.height())
                    Track(child,old.area,to,old.visible,1f)
                })
            }
            // Leaving controls fade underneath. They keep no name, focus or action.
            for(old in prior.values) if(old.visible>.02f) {
                val ghost=old.view
                names.remove(ghost)
                ghost.tag=null
                ghost.setOnTouchListener(null)
                ghost.setOnClickListener(null)
                ghost.isClickable=false
                ghost.isLongClickable=false
                ghost.isFocusable=false
                ghost.importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO
                addView(ghost,0)
                moves.add(Track(ghost,old.area,old.area,old.visible,0f,start))
            }
            travel(start,dest,moves)
        }
    }

    private fun makeSwatch(i:Int,edge:Boolean,small:Boolean)=Swatch(host,i,edge,small).apply {
        tag="color$i"
        setOnClickListener {
            fun applyColor(rgb:Int) {
                val pen=host.settings.preset.copy(color=(host.settings.preset.color and Color.BLACK) or (rgb and 0xffffff))
                host.prefs.edit { putInt("color${host.chosen()}",pen.color) }
                host.settings.preset=pen;host.rememberInk(rgb);host.chooseMode(Mode.WRITE)
            }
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
        val popup=PopupWindow(strip,pw,ph,true).apply {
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

    private fun children()=(0 until childCount).map(::getChildAt)
    private val names=HashMap<View,Any>()
    private fun identity(child:View):Any=if(child is Tip) "tip${child.shown}" else child.tag ?: names.getOrPut(child) { Any() }
    private fun onPanel(child:View)=Rect(left+child.left,top+child.top,left+child.right,top+child.bottom)
    private fun goal(child:View,dest:Rect):Rect {
        val p=child.layoutParams as LayoutParams
        val x=dest.left+p.leftMargin
        val y=dest.top+p.topMargin
        return Rect(x,y,x+p.width,y+p.height)
    }

    private fun stop() {
        val running=motion
        motion=null
        running?.cancel()
        names.clear()
    }

    private fun travel(from:Rect,to:Rect,moves:List<Track>) {
        stop()
        held=null
        begin.set(from);end.set(to)
        tracks=moves
        progress=0f
        clipChildren=false
        motion=ValueAnimator.ofFloat(0f,1f).apply {
            duration=TRAVEL
            interpolator=PathInterpolator(.32f,.72f,0f,1f)
            addUpdateListener { progress=it.animatedFraction;frame() }
            addListener(object:AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation:Animator) {
                    if(motion!==animation) return
                    progress=1f
                    frame()
                    motion=null
                    for(track in tracks) if(track.finish==0f) removeView(track.child)
                    tracks=emptyList()
                    clipChildren=true
                    requestLayout()
                }
            })
            start()
        }
    }

    // Moves render nodes directly. The window, page and ink surface stay out of it.
    private fun frame() {
        val t=progress
        fun mix(a:Int,b:Int)=(a+(b-a)*t).roundToInt()
        val l=mix(begin.left,end.left)
        val u=mix(begin.top,end.top)
        val r=max(l+1,mix(begin.right,end.right))
        val b=max(u+1,mix(begin.bottom,end.bottom))
        setLeftTopRightBottom(l,u,r,b)
        for(track in tracks) {
            val v=track.child
            val dock=track.dock
            if(dock==null) {
                val x=mix(track.from.left,track.to.left)-l
                val y=mix(track.from.top,track.to.top)-u
                v.setLeftTopRightBottom(x,y,max(x+1,mix(track.from.right,track.to.right)-l),
                    max(y+1,mix(track.from.bottom,track.to.bottom)-u))
            } else {
                // Hold the place along the dock, follow its changing thickness, and let the rim reveal it.
                var x=track.to.left-dock.left
                var y=track.to.top-dock.top
                val w=track.to.width()
                val h=track.to.height()
                if(dock.width()>=dock.height()) y=((y+h/2f)*(b-u)/dock.height()-h/2f).roundToInt()
                else x=((x+w/2f)*(r-l)/dock.width()-w/2f).roundToInt()
                v.setLeftTopRightBottom(x,y,x+w,y+h)
            }
            track.shown=when {
                track.finish==0f -> track.start*(1f-ease(t/.55f))
                track.start<1f -> track.start+(1f-track.start)*ease((t-.3f)/.65f)
                else -> 1f
            }
            v.alpha=track.shown*rest(v)
            (v as? Tip)?.advance(t)
        }
        invalidate()
    }
    private fun ease(t:Float):Float { val x=t.coerceIn(0f,1f);return x*x*(3f-2f*x) }
    private fun rest(child:View)=if(child.isEnabled) 1f else .55f

    override fun onLayout(changed:Boolean,l:Int,t:Int,r:Int,b:Int) {
        super.onLayout(changed,l,t,r,b)
        if(motion!=null) frame()
        else held?.let { setLeftTopRightBottom(it.left,it.top,it.right,it.bottom) }
    }

    // Never let a tap reach a control before it can be seen.
    // A pull away from the dock, or any long one, moves the palette wherever it begins.
    override fun onInterceptTouchEvent(e:MotionEvent):Boolean {
        if(e.actionMasked==MotionEvent.ACTION_DOWN) { early=false;pulled.set(e.rawX,e.rawY);original.set(left,top,right,bottom) }
        if(e.actionMasked==MotionEvent.ACTION_MOVE && side!="mini" && !dragging) {
            val dx=e.rawX-pulled.x;val dy=e.rawY-pulled.y
            val away=when(side) { "left"->dx;"right"->-dx;"top"->dy;else->-dy }
            val along=if(side=="left"||side=="right") abs(dy) else abs(dx)
            val slop=ViewConfiguration.get(context).scaledTouchSlop
            if(away>2*slop && away>along || hypot(dx,dy)>5*slop) return true
        }
        if(e.actionMasked!=MotionEvent.ACTION_DOWN || motion==null) return super.onInterceptTouchEvent(e)
        val under=tracks.filter { val v=it.child;e.x>=v.left && e.x<v.right && e.y>=v.top && e.y<v.bottom }
        early=under.isNotEmpty() && under.none { it.shown>=.4f && it.finish>0f }
        return early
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
    }
    fun history(canUndo:Boolean,canRedo:Boolean) {
        fun status(tag:String,enabled:Boolean) {
            val v=findViewWithTag<View>(tag) ?: return
            if(v.isEnabled!=enabled){v.isEnabled=enabled;v.alpha=rest(v)}
        }
        status("Undo",canUndo)
        status("Redo",canRedo)
        if(motion!=null) frame()
    }
    private fun position(x:Float,y:Float) {
        host.prefs.edit {putFloat("bubble.x",x);putFloat("bubble.y",y)}
        arrange()
    }
    private var dropped=false
    private fun drag(grab:View) {
        var edge=""
        val threshold=ViewConfiguration.get(context).scaledTouchSlop
        grab.setOnTouchListener { view,e ->
            when(e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pulled.set(e.rawX,e.rawY);dragging=false
                    original.set(left,top,right,bottom)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx=e.rawX-pulled.x;val dy=e.rawY-pulled.y
                    if(!dragging && hypot(dx,dy)>threshold) {
                        dragging=true
                        // Grabbing a moving palette finishes the move under the finger.
                        motion?.let { it.end();original.set(left,top,right,bottom) }
                    }
                    if(dragging) {
                        val w=host.panel.width;val h=host.panel.height
                        val l=(original.left+dx).roundToInt().coerceIn(0,max(0,w-width))
                        val t=(original.top+dy).roundToInt().coerceIn(min(safeTop,h-height),h-height)
                        held=Rect(l,t,l+width,t+height).also { setLeftTopRightBottom(it.left,it.top,it.right,it.bottom) }
                        if(side!="mini") {
                            val pos=IntArray(2)
                            host.panel.getLocationOnScreen(pos)
                            val cx=(e.rawX-pos[0])/w;val cy=(e.rawY-pos[1])/h
                            edge=listOf("left" to cx,"right" to 1-cx,"top" to cy,"bottom" to 1-cy).minBy { it.second }.first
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
                    if(e.actionMasked==MotionEvent.ACTION_CANCEL) arrange()
                    else if(!moved) { if(view!==this) view.performClick() else if(!early && !compact && (side=="left" || side=="right")) host.paletteOptions() }
                    else if(side=="mini") {
                        dropped=true
                        position(left.toFloat()/max(1,host.panel.width-width),top.toFloat()/max(1,host.panel.height-height))
                        dropped=false
                        held=null
                    } else host.setDock(edge)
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
        super.onDraw(canvas)
        if(motion==null || progress>=1f) rules(canvas,side,compact,roomy,1f)
        else {
            rules(canvas,priorSide,priorCompact,priorRoomy,1f-ease(progress/.4f))
            rules(canvas,side,compact,roomy,ease((progress-.5f)/.5f))
        }
    }
    private fun rules(c:Canvas,dock:String,small:Boolean,wide:Boolean,strength:Float) {
        if(dock=="mini" || dock.isEmpty() || strength<=0f) return
        val w=width.toFloat();val h=height.toFloat()
        line.color=if(host.settings.night)0x85ffffff.toInt() else 0x2a000000
        line.alpha=(line.alpha*strength).roundToInt()
        if(!wide) {
            // Quiet separators after the history buttons and the tools, and a short pill on the grip.
            val across=dock!="left" && dock!="right"
            val half=host.dp(1)/2f+.35f
            fun mark(v:View?,after:Boolean,length:Float) {
                v ?: return
                if(across) {
                    val x=if(after) v.right.toFloat() else v.left.toFloat()
                    c.drawRoundRect(x-half,h/2-length/2,x+half,h/2+length/2,half,half,line)
                } else {
                    val y=if(after) v.bottom.toFloat() else v.top.toFloat()
                    c.drawRoundRect(w/2-length/2,y-half,w/2+length/2,y+half,half,half,line)
                }
            }
            if(small) return
            val rule=(if(across) h else w)*.42f
            mark(findViewWithTag("Redo"),true,rule)
            if(!across) mark(findViewWithTag("colors"),false,rule)
            findViewWithTag<View>("grip")?.let { g ->
                val x=(g.left+g.right)/2f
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
        // Most of the distance is covered in the first third, so the page is clear for the next stroke.
        const val TRAVEL=340L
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
