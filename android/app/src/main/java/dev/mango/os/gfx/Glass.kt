package dev.mango.os.gfx

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.view.View
import dev.mango.os.core.Theme
import dev.mango.os.core.dp
import kotlin.math.min

/**
 * Draws one Liquid Glass surface, the way iOS 26 builds it:
 *  - the wallpaper behind the shape, lightly blurred and a little more saturated,
 *  - bent by a lens along the edge (content near the rim is pulled in and magnified),
 *    with a faint colour split where the bend is strongest,
 *  - a soft light inside the edge, and a thin specular rim that is brightest where the
 *    edge faces the light (top-left) with a weaker bounce on the opposite corner.
 * The lens and the rim are a GPU shader (Android 13+); older phones get flat frosted glass.
 * Each glass view owns one painter.
 */
class GlassPainter(
    /** Stronger blur for surfaces that carry text (widgets, notifications). */
    private val heavy: Boolean = false
) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val tint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var shaderSource: Bitmap? = null
    private var shader: BitmapShader? = null
    private val m = Matrix()
    private val loc = IntArray(2)
    private val rect = RectF()
    private var lens: RuntimeShader? = null
    private var light: RuntimeShader? = null
    private var live = false

    /** Extra colour on top of the default tint (e.g. a pressed state). */
    var overlay = 0
    /** 0..1, fades the whole surface. */
    var alpha = 1f
    var rimStrength = 1f
    /** Tint override; 0 = theme default. */
    var tintColor = 0
    /** 0..1: how strongly the edge bends what's behind it. */
    var refraction = 1f

    private fun prepare(c: Canvas, v: View, l: Float, t: Float, w: Float, h: Float, radius: Float, dx: Float, dy: Float) {
        val blur = if (heavy) Backdrop.blurred else Backdrop.frost ?: Backdrop.blurred
        live = false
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
            m.setScale(Backdrop.screenW / blur.width.toFloat(), Backdrop.screenH / blur.height.toFloat())
            m.postTranslate(-loc[0] - dx, -loc[1] - dy)
            bs.setLocalMatrix(m)
            // still pictures (folder backdrops, snapshots) are drawn in software, which can't run shaders
            val s = if (Build.VERSION.SDK_INT >= 33 && c.isHardwareAccelerated) lensShader() else null
            if (s != null && w > 2f && h > 2f) {
                val bezel = min(22.dp, min(w, h) * 0.3f)
                s.setInputShader("bg", bs)
                s.setFloatUniform("center", l + w / 2f, t + h / 2f)
                s.setFloatUniform("hsize", w / 2f, h / 2f)
                s.setFloatUniform("radius", radius.coerceIn(0f, min(w, h) / 2f))
                s.setFloatUniform("bezel", bezel)
                s.setFloatUniform("refract", bezel * 0.62f * refraction)
                s.setFloatUniform("glow", if (Theme.dark) 0.09f else 0.13f)
                fill.shader = s
                live = true
            } else fill.shader = bs
        }
        fill.alpha = (255 * alpha).toInt()
        tint.color = if (tintColor != 0) tintColor else if (Theme.reduceTransparency) 0 else Theme.glassTint
        tint.alpha = (tint.alpha * alpha).toInt()

        rim.strokeWidth = 1.dp.coerceAtLeast(1.5f)
        val r = if (live) rimShader() else null
        if (r != null) {
            r.setFloatUniform("center", l + w / 2f, t + h / 2f)
            r.setFloatUniform("hsize", w / 2f, h / 2f)
            r.setFloatUniform("radius", radius.coerceIn(0f, min(w, h) / 2f))
            r.setFloatUniform("base", if (Theme.dark) 0.16f else 0.34f)
            r.setFloatUniform("peak", if (Theme.dark) 0.78f else 0.95f)
            rim.shader = r
            rim.color = -1
        } else {
            rim.shader = null
            rim.color = if (Theme.dark) 0x38FFFFFF else 0x80FFFFFF.toInt()
        }
        rim.alpha = (255 * alpha * rimStrength).toInt().coerceIn(0, 255)
    }

    private fun lensShader(): RuntimeShader? {
        if (lens == null && !broken) lens = try { RuntimeShader(LENS) } catch (t: Throwable) { broken = true; error = t.message; null }
        return lens
    }

    private fun rimShader(): RuntimeShader? {
        if (light == null && !broken) light = try { RuntimeShader(RIM) } catch (t: Throwable) { broken = true; error = t.message; null }
        return light
    }

    /** [dx]/[dy]: where the canvas origin is relative to the view's top-left (scrolling, translate). */
    fun drawRoundRect(c: Canvas, v: View, l: Float, t: Float, r: Float, b: Float, radius: Float, dx: Float = 0f, dy: Float = 0f) {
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
     * corner radius the lens assumes (icons are squircles, about 0.24 of their size).
     */
    fun drawPath(c: Canvas, v: View, path: Path, l: Float, t: Float, w: Float, h: Float, dx: Float = 0f, dy: Float = 0f, radius: Float = min(w, h) * 0.24f) {
        prepare(c, v, l, t, w, h, radius, dx, dy)
        c.drawPath(path, fill)
        if (tint.alpha > 0) c.drawPath(path, tint)
        if (overlay != 0) { tint.color = overlay; c.drawPath(path, tint) }
        if (rim.alpha > 0) c.drawPath(path, rim)
    }

    companion object {
        private var broken = false
        private var error: String? = null
        /** For the debug self-test. */
        fun shaderState() = if (broken) "broken: $error" else "fine"

        /** Signed distance to a rounded box, and its outward normal (smoothed in the middle). */
        private const val SDF = """
            uniform float2 center;
            uniform float2 hsize;
            uniform float radius;

            float sdBox(float2 lp) {
                float2 q = abs(lp) - hsize + radius;
                return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius;
            }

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
        """

        private const val LENS = SDF + """
            uniform shader bg;
            uniform float bezel;
            uniform float refract;
            uniform float glow;

            half4 main(float2 p) {
                float2 lp = p - center;
                float d = sdBox(lp);
                float2 n = normalOf(lp);
                // 0 in the flat middle, 1 at the very edge
                float t = clamp(1.0 + d / bezel, 0.0, 1.0);
                // circular bevel: flat for most of the band, bending hard right at the rim
                float bend = 1.0 - sqrt(max(1.0 - t * t, 0.0));
                float2 off = -n * bend * refract;
                half3 col;
                if (t > 0.0) {
                    col = half3(
                        bg.eval(p + off * 1.12).r,
                        bg.eval(p + off).g,
                        bg.eval(p + off * 0.88).b);
                } else {
                    col = bg.eval(p).rgb;
                }
                half luma = dot(col, half3(0.2126, 0.7152, 0.0722));
                col = mix(half3(luma), col, 1.12);
                // light caught inside the edge: strongest facing the top-left, a bounce opposite
                float facing = dot(n, normalize(float2(-0.45, -1.0)));
                float band = t * t * t;
                col += half3(band * glow * (0.35 + 0.9 * max(facing, 0.0) + 0.45 * max(-facing, 0.0)));
                return half4(clamp(col, 0.0, 1.0), 1.0);
            }
        """

        private const val RIM = SDF + """
            uniform float base;
            uniform float peak;

            half4 main(float2 p) {
                float2 n = normalOf(p - center);
                float f = dot(n, normalize(float2(-0.45, -1.0)));
                float a = base + (peak - base) * (pow(max(f, 0.0), 2.2) + 0.6 * pow(max(-f, 0.0), 2.6));
                return half4(a, a, a, a);
            }
        """
    }
}
