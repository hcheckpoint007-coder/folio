package folio.motion

import kotlin.math.abs
import kotlin.math.exp

/**
 * What moves in Folio and how it feels, in one place for both devices. A role says what something is, never how long it takes: how long follows from how
 * far it has to go and how fast it already is. [pull] and [drag] are the k and b of the agreed reference movement.
 */
enum class Role(val pull: Double, val drag: Double) {
    /** Something gives way under a finger. */ PRESS(350.0, 29.0),
    /** The lens that goes from tool to tool, and the pen that rises under it. */ PEN(350.0, 29.0),
    /** The pen shelf changes between its three forms. */ TOOLBAR(330.0, 24.0),
    /** A menu, an inspector, the library or a source comes and goes. */ PANEL(350.0, 29.0),
    /** The page or a whole workspace takes another place. */ WORKSPACE(205.0, 29.0),
    /** A control that floats by itself is let go. */ FLOATING(350.0, 29.0),
    /** How visible something is. What is drawn stays between nothing and all of it. */ FADE(350.0, 29.0)
}

/**
 * Several values that move as one, like the four edges of a panel. The movement is the agreed reference, worked out in steps of a sixtieth of a second
 * whatever the screen does: a step pulls, then slows, then moves. What is seen between two steps lies between them, so 60, 90 and 120 frames a second
 * show the same movement at the same moment. A new goal changes neither the place nor the speed: that is all it takes to be turned round halfway
 * without a jerk.
 */
class Springs(count: Int, role: Role) {
    /** What is seen now. Whoever writes to these says where it goes on from. */
    val at = DoubleArray(count); val speed = DoubleArray(count); val goal = DoubleArray(count)
    // The reference step before and the one after the moment that is seen, and how far it is between them.
    private val x0 = DoubleArray(count); private val v0 = DoubleArray(count); private val x1 = DoubleArray(count); private val v1 = DoubleArray(count); private val aimed = DoubleArray(count)
    private val shown = DoubleArray(count); private val pace = DoubleArray(count); private var part = 0.0; private var ready = false
    var role: Role = role; set(v) { if (field != v) ready = false; field = v }

    /** There at once and at rest. For the first time something is shown, and where motion is turned off. */
    fun jump(vararg to: Double) { for (i in at.indices) { at[i] = to[i]; goal[i] = to[i]; speed[i] = 0.0 }; ready = false }
    fun aim(vararg to: Double) { for (i in at.indices) goal[i] = to[i] }
    /** The speed of a finger that lets go, in units per second. */
    fun push(vararg v: Double) { for (i in at.indices) speed[i] = v[i]; ready = false }

    /** Moves on by [dt] seconds. */
    fun step(dt: Double) {
        if (dt <= 0.0) return
        // Anything that was changed from outside is taken up from what is seen, with the speed it has.
        for (i in at.indices) if (ready && (aimed[i] != goal[i] || shown[i] != at[i] || pace[i] != speed[i])) { ready = false; break }
        if (!ready) { at.copyInto(x0); speed.copyInto(v0); part = 0.0; next(); ready = true }
        part += dt / STEP
        while (part >= 1.0) { x1.copyInto(x0); v1.copyInto(v0); next(); part -= 1.0 }
        for (i in at.indices) { at[i] = x0[i] + (x1[i] - x0[i]) * part; speed[i] = v0[i] + (v1[i] - v0[i]) * part; shown[i] = at[i]; pace[i] = speed[i] }
    }
    private fun next() { val slow = exp(-role.drag * STEP); for (i in at.indices) { aimed[i] = goal[i]; val v = (v0[i] + (goal[i] - x0[i]) * role.pull * STEP) * slow; v1[i] = v; x1[i] = x0[i] + v * STEP } }

    /** Nobody could see the rest of it: nearer than [near], and so slow that it stays there. The two belong together as in the reference. */
    fun settled(near: Double): Boolean { for (i in at.indices) if (abs(at[i] - goal[i]) > near || abs(speed[i]) > near * SLOW) return false; return true }
    fun finish() { for (i in at.indices) { at[i] = goal[i]; speed[i] = 0.0 }; ready = false }

    companion object {
        /** The step of the reference, in seconds. */
        const val STEP = 1.0 / 60
        /** The reference stops a movement of one unit within .015 of its goal at less than .08 a second. */
        const val NEAR = .015
        private const val SLOW = .08 / .015
    }
}
