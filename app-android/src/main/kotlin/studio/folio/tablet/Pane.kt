package studio.folio.tablet

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.view.View
import folio.design.Glass
import folio.design.Tint
import folio.design.Token
import kotlin.math.ceil
import kotlin.math.min

/** Which way a pane is drawn. It is chosen by what the device can do and by what someone asked for, never by how it would look best in a picture. */
internal enum class Tier { /** The page is bent at the rim, as agreed. */ FULL, /** Shape, light and movement are the same, over a plain tint. */ TINTED, /** A solid surface, for high contrast and where nothing behind may be seen. */ SOLID }

/**
 * One piece of the agreed glass over a page. The page behind is taken from the drawing the system already has of it, bent at the rim by the graphics
 * chip and tinted; words and signs are drawn on top by whoever owns the pane and are never bent. The wet ink lives in a layer of its own and is not in
 * that drawing: it shows through as soon as it has dried. Nothing here runs while nothing moves.
 */
internal class Pane(private val owner: View, private val surface: Glass.Surface) {
    private val density = owner.resources.displayMetrics.density; private val pad = ceil(24 * density).toInt()
    private val node = RenderNode("pane"); private val shader = if (Build.VERSION.SDK_INT >= 33) RuntimeShader(KERNEL) else null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG); private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }; private val cast = Paint(Paint.ANTI_ALIAS_FLAG); private val box = RectF(); private val outer = Path()
    private var rimOf = ""; private var rimLight: Shader? = null; private val fit = Matrix(); private val at = IntArray(2); private val from = IntArray(2)
    /** Corner of a panel in design units. Circles and pills have none of their own. */
    var corner: Float? = null
    /** Sideways speed in design units a second: the light wanders a little with it. */
    var vx = 0f
    var press = 0f
    /** The expanded pen shelf only: quiets the page under the instruments, leaving the refracting lip clear. Never on the collapsed circle or other glass. */
    var finish = false
    /** How far it is lifted from the page, from 0 to 1. The shadow says so. */
    var lift = 0f
    /** Off where the system draws the shadow of the view it is on. */
    var shade = true

    /**
     * Draws the pane at [l], [t], [r], [b] of [c]. [page] is what may be seen through it, [over] a pane it moves inside. [ground] stands in for the page
     * where nothing is seen through. Returns the way it was drawn.
     */
    @SuppressLint("NewApi")
    fun draw(c: Canvas, l: Float, t: Float, r: Float, b: Float, dark: Boolean, tier: Tier, page: View?, ground: Int, over: Pane? = null): Tier {
        val w = r - l; val h = b - t; if (w <= 0 || h <= 0) return tier; box.set(l, t, r, b); val round = corner?.times(density)?.coerceAtMost(min(w, h) / 2) ?: (h / 2)
        if (shade) shadow(c, round, dark)
        val full = tier == Tier.FULL && shader != null && c.isHardwareAccelerated && page != null && page.isAttachedToWindow && page.width > 0
        val look = Glass.Look(surface, dark, density.toDouble(), corner?.times(density)?.toDouble(), vx.toDouble(), press.toDouble())
        if (full) {
            val iw = ceil(w).toInt(); val ih = ceil(h).toInt(); node.setPosition(0, 0, iw + 2 * pad, ih + 2 * pad)
            shader!!.setFloatUniform("finish", if (finish) (if (dark) .52f else .38f) else 0f); if (dark) shader.setFloatUniform("neutral", 25f / 255, 29f / 255, 36f / 255) else shader.setFloatUniform("neutral", 243f / 255, 241f / 255, 235f / 255)
            shader!!.setFloatUniform("size", w, h); shader.setFloatUniform("pad", pad.toFloat()); shader.setFloatUniform("density", density); shader.setFloatUniform("corner", corner?.times(density)?.coerceAtMost(min(w, h) / 2) ?: -1f)
            shader.setFloatUniform("power", look.power.toFloat()); shader.setFloatUniform("depth", Glass.DEPTH.toFloat()); shader.setFloatUniform("tint", look.tint.toFloat()); shader.setFloatUniform("light", Glass.LIGHT.toFloat()); shader.setFloatUniform("vx", vx); shader.setFloatUniform("bound", look.bound?.toFloat() ?: -1f); shader.setFloatUniform("sense", if (dark) -1f else 1f); Glass.target(dark).let { shader.setFloatUniform("goal", it[0] / 255f, it[1] / 255f, it[2] / 255f) }
            val rec = node.beginRecording(); rec.drawColor(ground); rec.translate(pad - l, pad - t)
            if (over != null) { over.again(rec) } else { owner.getLocationInWindow(at); page!!.getLocationInWindow(from); rec.translate((from[0] - at[0]).toFloat(), (from[1] - at[1]).toFloat()); page.draw(rec) }
            seenL = l; seenT = t; node.endRecording(); node.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "behind")); again(c)
        } else {
            val goal = Glass.target(dark); val glass = Color.rgb(goal[0], goal[1], goal[2])
            paint.color = if (tier == Tier.SOLID) (if (surface.child) Token.SELECTION else Token.RAISED).of(dark) else Tint.mix(ground, glass, look.tint).let { (it and 0xffffff) or ((if (surface.child) 0xff else 0xf0) shl 24) }
            c.drawRoundRect(box, round, round, paint)
        }
        if (tier == Tier.SOLID) { rim.shader = null; rim.color = Token.BOUNDARY.of(dark); rim.strokeWidth = density } else light(w, h, dark)
        val i = .55f * density; box.inset(i, i); c.drawRoundRect(box, round - i, round - i, rim); return if (full) Tier.FULL else if (tier == Tier.SOLID) tier else Tier.TINTED
    }
    private var seenL = 0f; private var seenT = 0f
    /** The finished pane once more, for one that moves inside it. Only that pane may see it; nothing sees itself. */
    @SuppressLint("NewApi")
    private fun again(c: Canvas) { if (c.isHardwareAccelerated) { val s = c.save(); c.translate(seenL - pad, seenT - pad); c.drawRenderNode(node); c.restoreToCount(s) } }

    /** Bright at the upper left, quiet in the middle, bright once more at the far end. */
    private fun light(w: Float, h: Float, dark: Boolean) {
        val key = "$w/$h"; if (key != rimOf) { rimOf = key; rimLight = LinearGradient(0f, 0f, .65f * w, h, intArrayOf(0xEAFFFFFF.toInt(), 0x45FFFFFF, 0x24536983, 0xC8FFFFFF.toInt()), floatArrayOf(0f, .32f, .63f, 1f), Shader.TileMode.CLAMP) }
        fit.setTranslate(box.left, box.top); rimLight?.setLocalMatrix(fit); rim.shader = rimLight; rim.color = Color.BLACK; rim.alpha = if (dark) 120 else 255; rim.strokeWidth = .85f * density
    }
    /** Only around the pane. Under it the shadow would dull what is seen through. */
    private fun shadow(c: Canvas, round: Float, dark: Boolean) {
        val child = surface.child; val blur = (if (child) 7f else 14f + 4f * lift) * density; val down = (if (child) 2f else 5f + 2f * lift) * density; val tone = if (dark) 0x55000000 else 0x29203751
        cast.color = Color.TRANSPARENT; cast.setShadowLayer(blur / 2, 0f, down, tone); outer.rewind(); outer.addRoundRect(box, round, round, Path.Direction.CW); val s = c.save(); c.clipOutPath(outer); cast.color = tone or (0xff shl 24); c.drawRoundRect(box, round, round, cast); c.restoreToCount(s)
    }

    companion object {
        /** The same steps as folio.design.Glass, which is the judge: a test draws both over the same picture and compares them. */
        private val KERNEL = """
            uniform shader behind; uniform float2 size; uniform float pad; uniform float density; uniform float corner; uniform float power; uniform float depth; uniform float tint; uniform float light; uniform float vx; uniform float3 goal; uniform float bound; uniform float sense; uniform float finish; uniform float3 neutral;
            half4 main(float2 p) {
                float2 q = p - pad; float2 uv = q - size * 0.5; float d; float2 n; float band; float middle = 1.0;
                if (corner < 0.0) { float r = size.y * 0.5; float m = max(0.0, (size.x - size.y) * 0.5); float2 a = float2(uv.x - clamp(uv.x, -m, m), uv.y); float len = length(a); d = r - len; n = len > 0.0 ? a / len : float2(0.0); band = r * depth; }
                else { float2 e = abs(uv) - (size * 0.5 - corner); float2 z = max(e, 0.0); float len = length(z); d = corner - len - min(max(e.x, e.y), 0.0); float2 s = sign(uv); n = len > 0.0 ? s * z / len : (e.x >= e.y ? float2(s.x, 0.0) : float2(0.0, s.y)); band = corner * depth; middle = 0.0; }
                if (d < -0.5) return half4(0.0);
                float t = clamp(1.0 - d / band, 0.0, 1.0); float edge = t * t * (3.0 - 2.0 * t); float theta = asin(min(0.998, 0.997 * t)); float bent = theta - asin(sin(theta) / 1.49);
                float2 move = n * (power * band * 0.78 * tan(bent) * edge) + uv * (0.023 * power * middle);
                float lx = clamp(-0.46 + vx * 0.00013, -0.9, 0.65); float facing = dot(n, float2(lx, -sqrt(1.0 - lx * lx))); float c = (d - 0.92 * density) / (0.85 * density);
                float front = max(0.0, facing); float back = max(0.0, -facing); float glint = light * (exp(-c * c) * (0.22 + 0.76 * front * front + 0.44 * back * back * back * back) + 0.07 * edge); float dim = 1.0 - 0.09 * edge * back;
                float3 seen = float3(behind.eval(p - move * (1.0 + 0.026 * edge)).r, behind.eval(p - move).g, behind.eval(p - move * (1.0 - 0.026 * edge)).b);
                // The finish: after the displaced sample and before the tint, the inside is drawn toward a solid neutral, not at all in the first 7 units
                // of the lip and fully 26 units in.
                float ft = clamp((d / density - 7.0) / 19.0, 0.0, 1.0); seen = mix(seen, neutral, ft * ft * (3.0 - 2.0 * ft) * finish);
                float3 v = mix(seen, goal, tint);
                if (bound >= 0.0) {
                    float3 w = float3(0.2126, 0.7152, 0.0722); float3 e = goal - v; float miss = bound - dot(w, v * v);
                    if (miss * sense > 0.0) { float b = 2.0 * dot(w, v * e); v += e * clamp(2.0 * miss / (b + sense * sqrt(max(0.0, b * b + 4.0 * dot(w, e * e) * miss))), 0.0, 1.0); }
                }
                v *= dim; v = mix(v, float3(1.0), clamp(glint, 0.0, 0.94)); float alpha = clamp(d + 0.5, 0.0, 1.0); return half4(half3(v * alpha), half(alpha));
            }
        """.trimIndent()
    }
}

/** How panes are drawn here and now. High contrast and "remove animations" style requests outrank everything; a device without the needed chip gets the tint. */
internal fun MainActivity.tier(): Tier {
    val access = getSystemService(android.view.accessibility.AccessibilityManager::class.java)
    val contrast = Build.VERSION.SDK_INT >= 36 && access?.isHighContrastTextEnabled == true || android.provider.Settings.Secure.getInt(contentResolver, "high_text_contrast_enabled", 0) == 1
    val plain = prefs.getString("glass", null)
    return when { contrast || plain == "solid" -> Tier.SOLID; plain == "tinted" || Build.VERSION.SDK_INT < 33 -> Tier.TINTED; else -> Tier.FULL }
}
