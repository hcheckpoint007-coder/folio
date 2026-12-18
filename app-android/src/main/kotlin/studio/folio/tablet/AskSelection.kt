package studio.folio.tablet

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.core.widget.doAfterTextChanged
import folio.*
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.*

/** Only draw paths named by the selection. Never crop a screenshot of the editor. */
internal fun inkPayload(ink:List<Stroke>, pdf:File?=null):Bitmap {
    require(ink.isNotEmpty() && ink.all { it.page==ink.first().page })
    if(pdf==null) return ink.raster()
    val box=ink.extent()
    val image=ink.raster(box)
    pdf.openPaper().use { paper ->
        paper.openPage(ink.first().page).use { page ->
            val ratio=min(3f,2048f/max(box.width(),box.height()))
            val matrix=Matrix().apply {
                setScale(ratio*PAGE_WIDTH/page.width,ratio*PAGE_WIDTH/page.width)
                postTranslate(-box.left*ratio,-box.top*ratio)
            }
            page.render(image,null,matrix,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            val canvas=Canvas(image)
            canvas.scale(ratio,ratio)
            canvas.translate(-box.left,-box.top)
            val paint=Paint(Paint.ANTI_ALIAS_FLAG)
            val path=Path()
            ink.sortedWith(compareBy(Stroke::order,Stroke::id)).forEach { trace(canvas,it,paint,path) }
        }
    }
    return image
}

/** The answer needs more room than one page or group allows. */
internal class AnswerTooLong:Exception()
/** The answer would fit, but existing ink leaves no clear space for it. */
internal class NoRoom:Exception()

/** A local, reversible group of ordinary vector lines, searchable through their transcripts. */
internal fun Doc.marginAnswer(ink:List<Stroke>,answer:String,height:Float):Doc {
    val anchor=ink.extent()
    val at=ink.first().page
    val width=245f
    val gap=10f
    val edge=6f
    val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize=11f }
    val infinite=kind==Kind.CANVAS
    // Three columns span the page.
    val most=if(infinite) 600 else 3*((height-2*edge-8f)/15f).toInt()
    val lines=mutableListOf("AI · Generated")
    for(line in answer.trim().lines()) {
        var i=0
        if(line.isEmpty()) lines.add("")
        while(i<line.length) {
            val end=i+paint.breakText(line,i,line.length,true,width,null).coerceAtLeast(1)
            val split=if(end<line.length) line.lastIndexOf(' ',end).takeIf { it>i } ?: end else end
            lines.add(line.substring(i,split))
            i=if(line.getOrNull(split)==' ') split+1 else split
            if(lines.size>most) throw AnswerTooLong()
        }
    }
    val around=strokes.asSequence().filter { it.page==at }.map { it.bounds() }.toList()
    // Stay in one column beside the selection when possible, then spread out.
    fun place(columns:Int):Triple<Float,Float,Int>? {
        val rows=ceil(lines.size/columns.toFloat()).toInt()
        // A few lines split across the page would be hard to read in order.
        if(columns>1 && rows<8) return null
        val wide=columns*width+(columns-1)*gap
        val tall=rows*15f+8f
        if(!infinite && (tall>height-2*edge || wide>PAGE_WIDTH-2*edge)) return null
        if(infinite && rows>80 && columns<8) return null
        val left=anchor.left.coerceIn(edge,max(edge,PAGE_WIDTH-wide-edge))
        val locations=sequence {
            yield(anchor.right+gap to anchor.top)
            yield(anchor.left-wide-gap to anchor.top)
            yield(left to anchor.bottom+gap)
            yield(left to anchor.top-tall-gap)
            if(infinite) yield((around.maxOf {it.right}+16f) to anchor.top)
            else for(y in 0..height.toInt() step 24) for(x in 0..(PAGE_WIDTH-wide-2*edge).toInt() step 42) yield(x+edge to y+edge)
        }
        return locations.firstOrNull { (l,t) ->
            val space=RectF(l,t,l+wide,t+tall)
            (infinite || l>=0 && t>=0 && space.right<=PAGE_WIDTH && space.bottom<=height) &&
                around.none { RectF.intersects(space,it) }
        }?.let { Triple(it.first,it.second,rows) }
    }
    val (left,top,rows)=(1..(if(infinite) 8 else 3)).firstNotNullOfOrNull(::place) ?: throw NoRoom()
    val group=uid()
    var order=strokes.maxOfOrNull {it.order} ?: 0L
    val added=lines.mapIndexedNotNull { index,line ->
        if(line.isBlank()) return@mapIndexedNotNull null
        val x=left+(index/rows)*(width+gap)
        val baseline=top+12f+15f*(index%rows)
        val path=Path()
        paint.getTextPath(line,0,line.length,x,baseline,path)
        val cursor=PathMeasure(path,true)
        val outlines=mutableListOf<List<Point>>()
        val p=FloatArray(2)
        do {
            val n=ceil(cursor.length*1.45f).toInt().coerceIn(3,1000)
            if(cursor.length>0) outlines.add((0 until n).map {
                cursor.getPosTan(cursor.length*it/n,p,null)
                Point(p[0],p[1])
            })
        } while(cursor.nextContour())
        require(outlines.isNotEmpty())
        Stroke(page=at,tool=Tool.PEN,width=1f,color=0xff205898.toInt(),order=++order,group=group,
            samples=listOf(Sample(x,baseline),Sample(x+paint.measureText(line),baseline,90)),
            transcript=line,outlines=outlines)
    }
    require(added.size+strokes.size<=200000)
    return copy(strokes=strokes+added)
}

internal fun MainActivity.askSelection(ink:List<Stroke> = emptyList(),text:String="",end:Int?=null) {
    flush()
    val source=doc
    val at=page
    if(source.localOnly || source.deleted) { notice("This note stays on this tablet.");return }
    if(ink.isEmpty() && text.isBlank()) { notice("Select handwriting with the lasso or highlight some text first.");return }
    var options=directAI.choices()
    var choice=options.firstOrNull()
    var unchecked:AiProvider?=null
    var looking=true
    var preview:Bitmap?=null
    var token=0
    var active=false
    var version:String?=null
    var problem:String?=null
    var completed=false
    var prepared:Doc?=null
    val box=column()
    val state=label("",14,colors.soft)
    state.accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE
    // Exactly what will be sent. Enlarging it never changes the selection.
    var enlarged=false
    val crop=ImageView(this).apply {
        scaleType=ImageView.ScaleType.FIT_CENTER
        background=round(colors.paper,12,colors.rule);clipToOutline=true
        setPadding(dp(8),dp(8),dp(8),dp(8))
    }
    fun resize() {
        crop.contentDescription="Only the selected strokes. "+if(enlarged) "Shrink preview" else "Enlarge preview"
        crop.layoutParams=crop.layoutParams.apply { this.height=dp(if(enlarged) 340 else 126) }
    }
    val picture=CheckBox(this).apply {
        setTextColor(colors.ink)
        this.text=getString(R.string.ai_pdf_back)
    }
    if(ink.isNotEmpty()) {
        box.mount(crop,FILL,dp(126))
        resize()
        crop.clickable { enlarged=!enlarged;resize() }
        crop.background=round(colors.paper,12,colors.rule)
        if(source.pdfHash!=null) box.mount(picture,FILL)
    }
    // Before a provider is ready there is one next step and nothing to send.
    val setup=column()
    val setupText=label("",15,colors.soft)
    val begin=primary("Set up AI"){}
    setupText.setPadding(0,dp(12),0,dp(12))
    setup.mount(setupText,FILL);setup.mount(begin,FILL)
    setup.visibility=View.GONE
    box.mount(setup,FILL)
    val asking=column()
    box.mount(asking,FILL)
    val destination=button(""){}.apply { gravity=Gravity.CENTER_VERTICAL or Gravity.START;setPadding(0,dp(4),0,dp(4)) }
    asking.mount(destination,FILL)
    val prompts=listOf("Explain","Check my work","Give a hint","Transcribe","Convert to LaTeX","Custom question")
    val prompt=field("Custom question","Explain",true)
    val tasks=button("Choose a question") {
        choices("Ask AI",prompts.map { name -> name to {prompt.setText(if(name==prompts.last()) "" else name);prompt.requestFocus()} })
    }
    val question=row()
    question.mount(label("Question",14,colors.soft).apply { identifyField(prompt) },0,WRAP,1f)
    question.mount(tasks)
    asking.mount(question,FILL);asking.mount(prompt,FILL)
    val reviewed=field(if(ink.isEmpty()) "Selected text" else "Add text only if the picture is hard to read",text,true)
    asking.mount(label(if(ink.isEmpty()) "Selected text" else "Reviewed text · optional",14,colors.soft).apply { identifyField(reviewed) })
    asking.mount(reviewed,FILL)
    val disclosure=label("",13,colors.soft)
    asking.mount(disclosure,FILL)
    val answer=label("",16).apply { setTextIsSelectable(true);visibility=View.GONE }
    box.mount(state,FILL)
    val send=primary("Send"){}
    val stop=button("Stop") {}
    box.mount(send,FILL);box.mount(stop,FILL)
    box.mount(answer,FILL)
    val actions=row()
    box.mount(actions,FILL)
    val popup=dialog("Ask AI",box)
    selectionDialog=popup
    val height=pageHeight
    val sourceSheet=sheet
    if(resources.configuration.screenWidthDp>=940) popup.window?.apply {
        val region=sheet.selectionBounds()
        val away=region!=null && region.centerX()>panel.width/2
        // A wide selection reaches under the panel. Use the taller gap above or below it.
        val reach=dp(528)
        val under=region!=null && if(away) region.left<reach else region.right>panel.width-reach
        val level=if(!under) Gravity.CENTER_VERTICAL
            else if(panel.height-region!!.bottom>region.top) Gravity.BOTTOM else Gravity.TOP
        setGravity(level or if(away) Gravity.START else Gravity.END)
        attributes=attributes.apply { x=dp(16);y=if(under) dp(16) else 0 }
        setDimAmount(.09f)
    }
    fun current()=selectionDialog===popup && popup.isShowing && !isDestroyed && doc===source && sheet===sourceSheet && page==at
    fun validHead()=store.headId(source.id)==version && version!=null && store.get(source.id)==source &&
        !store.isProtected(source.project) && !source.localOnly && !source.deleted
    val copy=button("Copy") {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Generated answer",answer.text))
    }
    val insert=button(if(ink.isEmpty()) "Insert after text" else "Insert beside selection") {}
    actions.mount(copy);actions.mount(insert,0,WRAP,1f)
    actions.visibility=View.GONE
    fun visual()=ink.isNotEmpty() && choice?.vision!=false
    // What still prevents sending, in the order the owner can act on it.
    fun missing():String? = when {
        version==null -> getString(R.string.ai_check_source)
        visual() && preview==null -> "Preparing the selection…"
        !visual() && reviewed.text.isBlank() -> if(ink.isEmpty()) "Enter the text to ask about." else
            "This model reads text only. Enter the reviewed text or choose a model that reads images."
        prompt.text.isBlank() -> "Enter a question."
        else -> null
    }
    fun update() {
        val model=choice
        val reading=visual()
        crop.visibility=if(ink.isNotEmpty() && (model==null || reading)) View.VISIBLE else View.GONE
        picture.visibility=crop.visibility
        asking.visibility=if(model!=null) View.VISIBLE else View.GONE
        setup.visibility=if(model==null && !looking) View.VISIBLE else View.GONE
        val waiting=unchecked
        begin.text=if(waiting==null) "Set up AI" else "Check access"
        setupText.text=if(waiting==null) "Connect ChatGPT, Gemini or Claude to ask about this selection. Nothing is sent during setup. Later, only what you select is sent, and only when you tap Send."
            else "${waiting.label} is connected. Check access to load its models. No note content is sent."
        if(model!=null) {
            destination.text="To ${model.label}"
            destination.contentDescription="Send to ${model.label}. Change provider or model"
            val parts=listOfNotNull("this picture".takeIf { reading },
                "the text".takeIf { reviewed.text.isNotBlank() || !reading },"your question").let {
                if(it.size==1) it[0] else it.dropLast(1).joinToString(", ")+" and "+it.last()
            }
            disclosure.text="Send shares $parts with ${model.provider.company}. API charges or plan limits can apply."
        }
        for(v in listOf(tasks,prompt,destination,reviewed,picture,begin)) v.isEnabled=!active
        val need=if(model==null) null else missing()
        send.visibility=if(model!=null && !active && need==null) View.VISIBLE else View.GONE
        stop.visibility=if(active) View.VISIBLE else View.GONE
        answer.visibility=if(answer.text.isEmpty()) View.GONE else View.VISIBLE
        actions.visibility=if(completed && !active) View.VISIBLE else View.GONE
        insert.visibility=if(prepared!=null) View.VISIBLE else View.GONE
        if(active) return
        state.text=problem ?: when {
            looking -> "Checking AI connections…"
            else -> need
        }.orEmpty()
        state.visibility=if(state.text.isEmpty()) View.GONE else View.VISIBLE
    }
    fun begun(message:String) {
        active=true;problem=null
        state.text=message;state.visibility=View.VISIBLE
        update()
    }
    fun ended(message:String?) { active=false;problem=message;update() }
    for(input in listOf(prompt,reviewed)) input.doAfterTextChanged { if(!active) update() }
    fun reload(provider:AiProvider?) {
        looking=false;unchecked=provider
        options=directAI.choices()
        val chosen=choice
        choice=options.firstOrNull { it.provider==chosen?.provider && it.model==chosen.model } ?: options.firstOrNull()
        update()
    }
    begin.setOnClickListener {
        if(!current() || active) return@setOnClickListener
        problem=null
        val waiting=unchecked
        if(waiting==null) directAI.show { if(current()) directAI.prepare { if(current()) reload(it) } }
        else {
            begun("Contacting ${waiting.label}…")
            directAI.check(waiting) { error -> if(current()) { active=false;problem=error;directAI.prepare { if(current()) reload(it) } } }
        }
    }
    stop.setOnClickListener {
        token++;directAI.cancel()
        send.text=getString(R.string.ai_try_again)
        ended(getString(R.string.ai_stopped_notice))
    }
    fun refreshImage() {
        if(ink.isEmpty()) return
        val serial=++token
        val include=picture.isChecked
        preview=null;crop.setImageDrawable(null);problem=null;update()
        work({inkPayload(ink,if(include) source.pdfHash?.let(store::blob) else null)}, {
            if(current() && serial==token) { problem=getString(R.string.ai_crop_issue);update() }
        }) {
            if(current() && serial==token) { preview=it;crop.setImageBitmap(it);update() }
            else it.recycle()
        }
    }
    picture.setOnCheckedChangeListener { _,_->refreshImage() }
    destination.setOnClickListener {
        choices("Send to",options.map { model ->
            model.label to {choice=model;problem=null;update()}
        }+("AI connections" to { directAI.show { if(current()) directAI.prepare { if(current()) reload(it) } } }))
    }
    update();refreshImage()
    directAI.prepare { if(current()) reload(it) }
    saved {
        work({ if(store.get(source.id)==source && !store.isProtected(source.project)) store.headId(source.id) else null }) {
            if(current()) { version=it;if(it==null) problem=getString(R.string.ai_private_issue);update() }
        }
    }
    // Insert appears only when the answer is known to fit.
    fun arrange(result:String):Doc = if(ink.isNotEmpty()) source.marginAnswer(ink,result,height) else {
        val position=requireNotNull(end)
        val safe=result.replace("[","［").replace("]","］").replace("<","＜").replace(">","＞")
        val quote=safe.lines().joinToString("\n") { "> $it" }
        source.copy(text=source.text.replaceRange(position,position,"\n\n> AI · Generated\n$quote\n\n"))
    }
    send.setOnClickListener {
        val model=choice ?: return@setOnClickListener
        val asked=prompt.text.toString()
        val content=reviewed.text.toString().takeIf { it.isNotBlank() }
        val image=preview.takeIf { model.vision }
        if(!current() || active || missing()!=null) return@setOnClickListener
        val serial=++token
        completed=false;prepared=null;answer.text=""
        begun(getString(R.string.ai_check_source))
        work({
            check(validHead())
            image?.let { ByteArrayOutputStream().use { out ->
                check(it.compress(Bitmap.CompressFormat.PNG,100,out));out.toByteArray()
            } }
        },{ if(current() && serial==token) ended(getString(R.string.ai_send_block)) }) { bytes ->
            if(current() && serial==token) {
                state.text=getString(R.string.ai_waiting_for,model.provider.label)
                directAI.ask(model,asked,content,bytes,::validHead,{ chunk ->
                    if(current() && serial==token) {
                        if(answer.text.isEmpty()) { state.text=getString(R.string.ai_generated_by,model.label);answer.visibility=View.VISIBLE }
                        answer.append(chunk)
                    } else if(serial==token) directAI.cancel()
                }) { error ->
                    if(current() && serial==token) {
                        completed=error==null && answer.text.isNotBlank()
                        send.text=if(completed) "Ask again" else getString(R.string.ai_try_again)
                        ended(error ?: getString(R.string.ai_generated_by,model.label))
                        val result=answer.text.toString()
                        if(completed) work({ runCatching { arrange(result) } }) { fit ->
                            if(current() && serial==token) {
                                prepared=fit.getOrNull()
                                problem=when(fit.exceptionOrNull()) {
                                    null -> getString(R.string.ai_review_by,model.label)
                                    is AnswerTooLong -> getString(R.string.ai_too_long)
                                    is NoRoom -> getString(R.string.ai_no_room)
                                    else -> getString(R.string.ai_insert_block)
                                }
                                update()
                            }
                        }
                    }
                }
            }
        }
    }
    insert.setOnClickListener {
        val result=prepared
        if(!current() || !completed || active || result==null) return@setOnClickListener
        insert.isEnabled=false
        work({ check(validHead()) },{ if(current()) { insert.isEnabled=true;problem=getString(R.string.ai_insert_block);update() } }) {
            if(current()) {
                popup.dismiss();clearSelection();edit(result)
                notice("Inserted generated answer. Use Undo to remove it.")
            }
        }
    }
    // The panel owns the selection while it is open, so its action strip steps aside.
    val strip=selectionBar
    strip?.visibility=View.GONE
    popup.setOnDismissListener {
        token++
        if(selectionDialog===popup) {
            selectionDialog=null
            directAI.cancel()
        }
        crop.setImageDrawable(null)
        preview=null
        if(strip!=null && strip===selectionBar) strip.visibility=View.VISIBLE
    }
}
