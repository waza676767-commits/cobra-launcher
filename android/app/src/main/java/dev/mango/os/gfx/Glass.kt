package dev.mango.os.gfx

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.view.View
import androidx.annotation.RequiresApi
import dev.mango.os.core.Theme
import dev.mango.os.core.dp
import kotlin.math.min

/**
 * Liquid Glass, modelled on iOS 26 instead of frosted blur:
 *  - a slab of glass with a rounded bevel (convex squircle profile). Light through the bevel is
 *    refracted (index 1.5), so whatever is behind the edge is pulled inward and magnified, in a
 *    thin band right at the rim, exactly where a real lens bends hardest;
 *  - red, green and blue bend by slightly different amounts, so sharp edges behind the rim get a
 *    faint rainbow fringe;
 *  - only a light blur (it bends what's behind it, it doesn't hide it), a mostly colourless tint;
 *  - a dark hairline outside a bright specular hairline, brightest where the edge faces the light
 *    (top-left) with a weaker bounce on the opposite corner, plus soft light inside the bevel;
 *  - a glow that follows your finger while you press.
 * [Kind.LENS] is the clear magnifying bubble iOS uses for selections and dragged controls.
 * The optics are a GPU shader (Android 13+); older phones and still pictures get plain glass.
 */
class GlassPainter(private val kind: Kind = Kind.REGULAR) {
    enum class Kind { REGULAR, THICK, LENS }

    /** Old call sites: heavy = the text-carrying kind. */
    constructor(heavy: Boolean) : this(if (heavy) Kind.THICK else Kind.REGULAR)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val tint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var shaderSource: Bitmap? = null
    private var shader: BitmapShader? = null
    private val m = Matrix()
    private val loc = IntArray(2)
    private val rect = RectF()
    private var glass: RuntimeShader? = null
    private var live = false

    /** Extra colour on top (e.g. a pressed state). */
    var overlay = 0
    /** 0..1, fades the whole surface. */
    var alpha = 1f
    var rimStrength = 1f
    /** Tint override; 0 = theme default. */
    var tintColor = 0
    /** 0..1: how strongly the bevel bends what's behind it. */
    var refraction = 1f
    /** 0..1: turns the surface into a magnifying lens (pressed controls). */
    var magnify = 0f

    // finger light, in view coordinates
    private var touchX = 0f
    private var touchY = 0f
    /** 0..1: how lit the glass is under the finger (animate it with the press spring). */
    var touchAmount = 0f

    fun touchAt(x: Float, y: Float) { touchX = x; touchY = y }

    private fun backdrop(): Bitmap? = if (!Theme.liquid) when (kind) {
        // frosted: a proper blur, like iOS materials and HarmonyOS cards
        Kind.LENS, Kind.REGULAR -> Backdrop.frost ?: Backdrop.blurred
        Kind.THICK -> Backdrop.blurred ?: Backdrop.frost
    } else when (kind) {
        Kind.LENS -> Backdrop.full ?: Backdrop.soft
        Kind.REGULAR -> Backdrop.soft ?: Backdrop.frost
        Kind.THICK -> Backdrop.frost ?: Backdrop.blurred
    } ?: Backdrop.blurred

    private fun prepare(c: Canvas, v: View, l: Float, t: Float, w: Float, h: Float, radius: Float, dx: Float, dy: Float) {
        val blur = backdrop()
        live = false
        fill.colorFilter = null
        val tc = if (tintColor != 0) tintColor else if (Theme.reduceTransparency) 0 else tintFor(kind, true)
        if (blur == null || Theme.reduceTransparency) {
            fill.shader = null
            fill.color = Theme.solidPanel
        } else {
            if (shaderSource !== blur) {
                shaderSource = blur
                shader = BitmapShader(blur, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            }
            val bs = shader!!
            v.getLocationInWindow(loc)
            val rv = v.rootView
            if (rv.width > 0) Backdrop.cover(blur, rv.width, rv.height, m) else Backdrop.cover(blur, Backdrop.screenW, Backdrop.screenH, m)
            m.postTranslate(-loc[0] - dx, -loc[1] - dy)
            bs.setLocalMatrix(m)
            // still pictures (folder backdrops, snapshots) are drawn in software, which can't run shaders
            if (Theme.liquid && Build.VERSION.SDK_INT >= 33 && c.isHardwareAccelerated && w > 2f && h > 2f && applyLive(bs, l, t, w, h, radius, dx, dy, tc)) {
                live = true
            } else {
                fill.shader = bs
                fill.colorFilter = if (kind == Kind.LENS || !Theme.liquid) null else if (Theme.dark) desatDark else desatLight
            }
        }
        fill.alpha = (255 * alpha).toInt()
        // the shader tints and lights the glass itself; the plain fallback needs a tint layer and a rim
        tint.color = if (live) 0 else if (tintColor != 0) tintColor else if (Theme.reduceTransparency) 0 else tintFor(kind, false)
        tint.alpha = (tint.alpha * alpha).toInt()
        rim.shader = null
        rim.strokeWidth = 0.75f.dp.coerceAtLeast(1.5f)
        rim.color = if (!Theme.liquid) (if (Theme.dark) 0x1CFFFFFF else 0x8CFFFFFF.toInt()) else if (Theme.dark) 0x29FFFFFF else 0x99FFFFFF.toInt()
        rim.alpha = if (live) 0 else (rim.alpha * alpha * rimStrength).toInt().coerceIn(0, 255)
    }

    @RequiresApi(33)
    private fun applyLive(bs: BitmapShader, l: Float, t: Float, w: Float, h: Float, radius: Float, dx: Float, dy: Float, tc: Int): Boolean {
        val s = shader() ?: return false
        val r = radius.coerceIn(0f, min(w, h) / 2f)
        val lens = kind == Kind.LENS
        val bezel = min(if (lens) 34.dp else 28.dp, min(w, h) * 0.42f)
        s.setInputShader("bg", bs)
        s.setFloatUniform("center", l + w / 2f, t + h / 2f)
        s.setFloatUniform("hsize", w / 2f, h / 2f)
        s.setFloatUniform("radius", r)
        s.setFloatUniform("bezel", bezel)
        s.setFloatUniform("height", bezel * (if (lens) 1.8f else 2.2f) * refraction)
        s.setFloatUniform("zoom", if (lens) 1.18f else 1f + 0.14f * magnify)
        s.setFloatUniform("disperse", if (lens) 0.3f else 0.2f + 0.1f * magnify)
        s.setFloatUniform("sat", when (kind) { Kind.LENS -> 1f; Kind.THICK -> if (Theme.dark) 0.8f else 0.9f; else -> if (Theme.dark) 1.05f else 1.1f })
        s.setFloatUniform("tint", Color.red(tc) / 255f, Color.green(tc) / 255f, Color.blue(tc) / 255f, Color.alpha(tc) / 255f)
        s.setFloatUniform("glow", if (Theme.dark) 0.12f else 0.16f)
        s.setFloatUniform("depth", if (Theme.dark) 0.22f else 0.08f)
        s.setFloatUniform("rimW", 0.85f.dp.coerceAtLeast(1.5f))
        s.setFloatUniform("rimBase", (if (Theme.dark) 0.1f else 0.45f) * rimStrength)
        s.setFloatUniform("rimPeak", (if (Theme.dark) 0.85f else 1f) * rimStrength)
        s.setFloatUniform("edgeDark", if (lens) 0.45f else if (Theme.dark) 0.35f else 0.12f)
        s.setFloatUniform("touch", touchX - dx, touchY - dy, touchAmount)
        s.setFloatUniform("touchR", min(w, h) * 0.75f + 24.dp)
        fill.shader = s
        return true
    }

    @RequiresApi(33)
    private fun shader(): RuntimeShader? {
        if (glass == null && !broken) glass = try { RuntimeShader(LIQUID) } catch (t: Throwable) { broken = true; error = t.message; null }
        return glass
    }

    /** [dx]/[dy]: where the canvas origin is relative to the view's top-left (scrolling, translate). */
    fun drawRoundRect(c: Canvas, v: View, l: Float, t: Float, r: Float, b: Float, radius: Float, dx: Float = 0f, dy: Float = 0f) {
        if (record(c, v, null, l, t, r - l, b - t, radius, dx, dy)) return
        prepare(c, v, l, t, r - l, b - t, radius, dx, dy)
        rect.set(l, t, r, b)
        c.drawRoundRect(rect, radius, radius, fill)
        if (tint.alpha > 0) c.drawRoundRect(rect, radius, radius, tint)
        if (overlay != 0) { tint.color = overlay; c.drawRoundRect(rect, radius, radius, tint) }
        if (rim.alpha > 0) {
            val inset = rim.strokeWidth / 2f
            rect.inset(inset, inset)
            c.drawRoundRect(rect, radius - inset, radius - inset, rim)
        }
    }

    /**
     * [path] in canvas coordinates; its bounds start at (l, t) with size w×h. [radius] is the
     * corner radius the optics assume (icons are squircles, about 0.24 of their size).
     */
    fun drawPath(c: Canvas, v: View, path: Path, l: Float, t: Float, w: Float, h: Float, dx: Float = 0f, dy: Float = 0f, radius: Float = min(w, h) * 0.24f) {
        if (record(c, v, path, l, t, w, h, radius, dx, dy)) return
        prepare(c, v, l, t, w, h, radius, dx, dy)
        c.drawPath(path, fill)
        if (tint.alpha > 0) c.drawPath(path, tint)
        if (overlay != 0) { tint.color = overlay; c.drawPath(path, tint) }
        if (rim.alpha > 0) c.drawPath(path, rim)
    }

    /** Debug snapshots: note where this surface is on screen instead of drawing it. */
    private fun record(c: Canvas, v: View, path: Path?, l: Float, t: Float, w: Float, h: Float, radius: Float, dx: Float, dy: Float): Boolean {
        val rec = recorder ?: return false
        // only the refracting material needs the desktop compositor; frosted glass draws fine in software
        if (!Theme.liquid) return false
        // punch the shape out of whatever is under it, so the script can slide its glass in there
        if (path != null) c.drawPath(path, clear) else { rect.set(l, t, l + w, t + h); c.drawRoundRect(rect, radius, radius, clear) }
        // a software canvas carries every parent's offset and scale: map straight to screen pixels
        @Suppress("DEPRECATION") val mx = c.matrix
        val pt = floatArrayOf(l, t, l + w, t + h, touchX - dx, touchY - dy)
        mx.mapPoints(pt)
        val tc = if (tintColor != 0) tintColor else tintFor(kind, true)
        rec.add(
            "{\"kind\":\"$kind\",\"l\":${pt[0]},\"t\":${pt[1]},\"w\":${pt[2] - pt[0]},\"h\":${pt[3] - pt[1]},\"r\":${mx.mapRadius(radius)},\"alpha\":$alpha," +
                "\"tint\":$tc,\"overlay\":$overlay,\"rim\":$rimStrength,\"refraction\":$refraction," +
                "\"touch\":[${pt[4]},${pt[5]},$touchAmount],\"magnify\":$magnify}"
        )
        return true
    }

    companion object {
        /** Debug snapshots (software): glass surfaces are listed here, in screen pixels, instead of drawn. */
        var recorder: MutableList<String>? = null
        private val clear = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR) }
        private var broken = false
        private var error: String? = null
        /** For the debug self-test. */
        fun shaderState() = if (broken) "broken: $error" else "fine"

        private fun desat(k: Float) = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(k) })
        private val desatDark = desat(0.55f)
        private val desatLight = desat(0.6f)

        /** Mostly colourless: smoky in Dark mode, milky in Light mode; the lens is nearly clear. */
        fun tintFor(kind: Kind, live: Boolean): Int = if (!Theme.liquid) when (kind) {
            // frosted: enough body that text on it always reads, still clearly glass
            Kind.LENS -> if (Theme.dark) 0x29FFFFFF else 0x40FFFFFF
            Kind.THICK -> if (Theme.dark) 0x99161618.toInt() else 0xB3FAFAFC.toInt()
            Kind.REGULAR -> if (Theme.dark) 0x5C1C1C1F else 0x8CFFFFFF.toInt()
        } else when (kind) {
            Kind.LENS -> if (Theme.dark) 0x0FFFFFFF else 0x14FFFFFF
            Kind.THICK -> if (Theme.dark) 0x6B141418 else 0xA6F4F4F7.toInt()
            // the shader keeps it see-through; the plain fallback needs more body to read as glass
            Kind.REGULAR -> if (!live) Theme.glassTint else if (Theme.dark) 0x1F000000 else 0x59F7F7FA
        }

        private const val LIQUID = """
            uniform shader bg;
            uniform float2 center;
            uniform float2 hsize;
            uniform float radius;
            uniform float bezel;
            uniform float height;
            uniform float zoom;
            uniform float disperse;
            uniform float sat;
            uniform float4 tint;
            uniform float glow;
            uniform float depth;
            uniform float rimW;
            uniform float rimBase;
            uniform float rimPeak;
            uniform float edgeDark;
            uniform float3 touch;
            uniform float touchR;

            float sdBox(float2 lp) {
                float2 q = abs(lp) - hsize + radius;
                return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius;
            }

            // outward normal of the rounded box, smoothed where the straight edges meet
            float2 normalOf(float2 lp) {
                float2 sg = float2(lp.x < 0.0 ? -1.0 : 1.0, lp.y < 0.0 ? -1.0 : 1.0);
                float2 q = abs(lp) - hsize + radius;
                float2 g;
                if (q.x > 0.0 && q.y > 0.0) {
                    g = normalize(q);
                } else {
                    float w = clamp(0.5 + (q.x - q.y) / 12.0, 0.0, 1.0);
                    g = normalize(mix(float2(0.0, 1.0), float2(1.0, 0.0), w));
                }
                return g * sg;
            }

            // sideways shift of a straight-down ray through a convex squircle bevel of glass (n = 1.5)
            float shiftAt(float x) {
                float u = 1.0 - x;
                float u4 = u * u * u * u;
                float k = max(1.0 - u4, 0.0001);
                float h = height * pow(k, 0.25);
                float slope = (height / bezel) * u * u * u * pow(k, -0.75);
                float th = atan(slope);
                float ph = asin(sin(th) / 1.5);
                return h * tan(th - ph);
            }

            half4 main(float2 p) {
                float2 lp = p - center;
                float d = sdBox(lp);
                float inside = -d;
                float2 n = normalOf(lp);
                float x = clamp(inside / bezel, 0.0, 1.0);
                float sh = x < 1.0 ? shiftAt(x) : 0.0;
                float2 base = center + lp / zoom;
                float2 off = -n * sh;
                half3 col;
                if (sh > 0.05) {
                    col = half3(
                        bg.eval(base + off * (1.0 + disperse)).r,
                        bg.eval(base + off).g,
                        bg.eval(base + off * (1.0 - disperse)).b);
                } else {
                    col = bg.eval(base).rgb;
                }
                half luma = dot(col, half3(0.2126, 0.7152, 0.0722));
                col = mix(half3(luma), col, sat);
                col = mix(col, half3(tint.rgb), tint.a);

                float2 L = float2(-0.7071, -0.7071);
                float facing = dot(n, L);
                float band = (1.0 - x) * (1.0 - x) * (1.0 - x);
                // thickness: the lower bevel sits a little in shadow, light gathers in the upper one
                col *= 1.0 - depth * band * max(n.y, 0.0);
                col += half3(band * glow * (0.3 + 0.9 * max(facing, 0.0) + 0.35 * max(-facing, 0.0)));
                // finger light
                float2 tv = p - touch.xy;
                col += half3(touch.z * 0.14 * exp(-dot(tv, tv) / (touchR * touchR)));
                // rim: a dark hairline at the very edge, then a bright specular one just inside it
                col *= 1.0 - edgeDark * clamp(1.0 - inside / 1.2, 0.0, 1.0);
                float spec = rimBase + (rimPeak - rimBase) * (pow(max(facing, 0.0), 3.0) + 0.6 * pow(max(-facing, 0.0), 3.0));
                spec += touch.z * 0.35 * exp(-dot(tv, tv) / (touchR * touchR * 1.5));
                float line = clamp(1.0 - abs(inside - (1.0 + rimW * 0.5)) / (rimW * 0.5 + 0.6), 0.0, 1.0);
                col = mix(col, half3(1.0), clamp(spec, 0.0, 1.0) * line);
                return half4(clamp(col, 0.0, 1.0), 1.0);
            }
        """
    }
}
