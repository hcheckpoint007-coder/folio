package studio.folio.tablet

import android.animation.ValueAnimator
import android.view.Choreographer
import android.view.View
import folio.motion.Role
import folio.motion.Springs

/**
 * One clock for everything that moves in Folio. Whoever moves is called once for each frame that is drawn with the time since the last one, and
 * says whether there is more to come. With nothing moving there is no clock, so an idle page asks for no frames.
 */
internal object Motion : Choreographer.FrameCallback {
    fun interface Mover { /** True while there is more to come. */ fun step(seconds: Double): Boolean }
    private val live = ArrayList<Mover>(); private var last = 0L; private var asked = false
    /** Slower for looking closely, in the component laboratory only. */
    var speed = 1.0
    /** The laboratory and the tests turn the clock by hand, so that every frame can be looked at. */
    var byHand = false
    /** Someone asked the system for less motion. Then everything is simply where it belongs. */
    val still get() = !ValueAnimator.areAnimatorsEnabled()
    val moving get() = live.isNotEmpty()

    /** Begins with the very next frame. To be asked again while moving changes nothing. */
    fun run(m: Mover) { if (m !in live) live += m; if (!asked && !byHand) { asked = true; if (live.size == 1) last = 0L; Choreographer.getInstance().postFrameCallback(this) } }
    fun stop(m: Mover) { live -= m; ages.remove(m) }
    /** How many frames each has been moving. Nothing here takes seconds, so one that does will never end by itself, and would keep the screen awake. */
    private val ages = java.util.IdentityHashMap<Mover, Int>()
    /** What went on for too long. Kept for the tests; a debug build also says it in the log. */
    var endless: String? = null
    override fun doFrame(now: Long) { asked = false; if (live.isEmpty()) { last = 0L; return }
        // After a stall things go on from where they were seen last. They do not turn up at their goal.
        val dt = if (last == 0L) 1.0 / 120 else ((now - last) / 1e9).coerceIn(0.0, LONGEST); last = now; advance(dt * speed); if (live.isNotEmpty() && !byHand) { asked = true; Choreographer.getInstance().postFrameCallback(this) } else last = 0L }
    fun advance(seconds: Double) {
        for (m in live.toTypedArray()) if (m in live) {
            if (!m.step(seconds)) { live -= m; ages.remove(m); continue }
            if (!BuildConfig.DEBUG || speed != 1.0) continue
            val age = (ages[m] ?: 0) + 1; ages[m] = age; if (age == ENDLESS) { endless = "${m.javaClass.name}: $m"; android.util.Log.w("FolioMotion", "Still moving after $age frames: $endless") }
        }
    }
    private const val ENDLESS = 600
    private const val LONGEST = 0.034

    /** Comes in from where it belongs, and from where it is now if it was already on its way. */
    fun arrive(v: View, dx: Float = 0f, dy: Float = 0f) {
        val old = v.getTag(R.id.arriving) as? Arriving; if (still) { old?.let(::stop); v.alpha = 1f; v.translationX = 0f; v.translationY = 0f; return }
        if (old != null && old in live) return; Arriving(v, dx, dy).let { v.setTag(R.id.arriving, it); it.step(0.0); run(it) }
    }
    /** Place and visibility are two things. One may swing a little, the other may not. */
    private class Arriving(val v: View, dx: Float, dy: Float) : Mover { val at = Springs(2, Role.PANEL).apply { jump(dx.toDouble(), dy.toDouble()); aim(0.0, 0.0) }; val seen = Springs(1, Role.FADE).apply { jump(0.0); aim(1.0) }
        override fun step(seconds: Double): Boolean { at.step(seconds); seen.step(seconds); val more = !at.settled(.2) || !seen.settled(.004); if (!more) { at.finish(); seen.finish() }; v.translationX = at.at[0].toFloat(); v.translationY = at.at[1].toFloat(); v.alpha = seen.at[0].toFloat().coerceIn(0f, 1f); return more } }
}

/** A number that belongs to a view and moves by a spring, such as how far a key is pressed in. It ends with the view. */
internal class Moving(private val view: View, role: Role, private val near: Double, first: Double = 0.0, private val show: (Double) -> Unit) : Motion.Mover, View.OnAttachStateChangeListener {
    private val spring = Springs(1, role).apply { jump(first) }; private var after: (() -> Unit)? = null
    val value get() = spring.at[0]; val goal get() = spring.goal[0]; val speed get() = spring.speed[0]
    init { view.addOnAttachStateChangeListener(this) }
    fun to(v: Double, role: Role = spring.role, push: Double? = null, then: (() -> Unit)? = null) { spring.role = role; after = then; spring.aim(v); if (push != null) spring.push(push)
        if (Motion.still || !view.isAttachedToWindow) { spring.finish(); show(v); done() } else if (spring.settled(near)) done() else Motion.run(this) }
    fun jump(v: Double) { Motion.stop(this); after = null; spring.jump(v); show(v) }
    override fun step(seconds: Double): Boolean { spring.step(seconds); if (spring.settled(near)) { spring.finish(); show(value); done(); return after != null }; show(value); return true }
    private fun done() { val f = after; after = null; f?.invoke() }
    override fun onViewAttachedToWindow(v: View) {}
    override fun onViewDetachedFromWindow(v: View) { Motion.stop(this); spring.finish(); after = null }
}

/** A key gives way while it is touched and comes back from wherever it is. Only what is drawn changes: the target keeps its size and place. */
internal fun <V : View> V.gives(depth: Float = .94f): V { val m = Moving(this, Role.PRESS, .002, 1.0) { val k = it.toFloat(); scaleX = k; scaleY = k }
    setOnTouchListener { v, e -> when (e.actionMasked) { android.view.MotionEvent.ACTION_DOWN -> if (v.isEnabled) m.to(depth.toDouble()); android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> m.to(1.0) }; false }; return this }
