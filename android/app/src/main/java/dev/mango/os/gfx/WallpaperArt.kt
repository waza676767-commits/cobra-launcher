package dev.mango.os.gfx

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import dev.mango.os.core.argb
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/**
 * Mango's built-in wallpapers, painted in code: soft colour fields with "liquid glass" petals or
 * waves on top (inner glow + bright rim + soft shadow). Rendered once per screen size and cached.
 */
object WallpaperArt {
    class Blob(val x: Float, val y: Float, val r: Float, val color: Int, val alpha: Float)

    class Spec(
        val id: String,
        val name: String,
        val top: Int,
        val bottom: Int,
        val blobs: List<Blob>,
        val shape: String,           // petals | waves | none
        val palette: IntArray,
        val originX: Float = 0.5f,
        val originY: Float = 1.12f,
        val angleFrom: Float = -58f,
        val angleTo: Float = 58f,
        val count: Int = 7,
        val length: Float = 0.82f,   // of screen height
        val width: Float = 0.30f,    // of screen width
        val light: Boolean = false,
        /** A picture shipped with the app (drawable id) instead of a painted one. */
        val photo: Int = 0
    )

    private fun c(hex: Long) = hex.toInt()

    /** Set at startup: the photo wallpapers are app resources. */
    var resources: android.content.res.Resources? = null

    val all = listOf(
        // SONA's own pictures, monochrome
        Spec("eclipse", "Eclipse", 0, 0, emptyList(), "photo", intArrayOf(), photo = dev.mango.os.R.drawable.wall_eclipse),
        Spec("silk", "Silk", 0, 0, emptyList(), "photo", intArrayOf(), photo = dev.mango.os.R.drawable.wall_silk),
        Spec("prism", "Prism", 0, 0, emptyList(), "photo", intArrayOf(), photo = dev.mango.os.R.drawable.wall_prism),
        Spec("mist", "Mist", 0, 0, emptyList(), "photo", intArrayOf(), photo = dev.mango.os.R.drawable.wall_mist),
        // placeholders: find("horizon") picks Horizon Dark or Horizon Light for the current appearance, and so on
        Spec("horizon", "Horizon", 0, 0, emptyList(), "none", intArrayOf()),
        Spec("dot", "Dot", 0, 0, emptyList(), "none", intArrayOf()),
        Spec("liquid", "Liquid", 0, 0, emptyList(), "none", intArrayOf()),
        Spec(
            "horizon-dark", "Horizon", c(0xFF050507), c(0xFF0B0A10),
            listOf(
                Blob(0.1f, 0.12f, 0.7f, c(0xFF3A2BD8), 0.42f),
                Blob(0.95f, 0.3f, 0.5f, c(0xFFB0201A), 0.22f)
            ),
            "horizon", intArrayOf(c(0xFFFF3B1F), c(0xFFFF8A3A), c(0xFF050506)),
            originX = 0.5f, originY = 1.33f, length = 0.62f
        ),
        Spec(
            "horizon-light", "Horizon", c(0xFFFBF8F6), c(0xFFF3EEEC),
            listOf(Blob(0.1f, 0.12f, 0.7f, c(0xFFC9B8FF), 0.6f)),
            "horizon", intArrayOf(c(0xFFFF9C7A), c(0xFFFFB88A), c(0xFFF6F1EE)),
            originX = 0.5f, originY = 1.33f, length = 0.62f, light = true
        ),
        Spec(
            "dot-dark", "Dot", c(0xFF0B0B0C), c(0xFF060607),
            listOf(Blob(0.5f, 0.3f, 0.9f, c(0xFF2A2A2E), 0.5f)),
            "dots", intArrayOf(c(0xFFFFFFFF), c(0xFFFF3B30))
        ),
        Spec(
            "dot-light", "Dot", c(0xFFF2F2F3), c(0xFFE7E7E9),
            listOf(Blob(0.5f, 0.3f, 0.9f, c(0xFFFFFFFF), 0.8f)),
            "dots", intArrayOf(c(0xFF000000), c(0xFFE0302A)),
            light = true
        ),
        Spec(
            "obsidian", "Obsidian", c(0xFF09090C), c(0xFF111115),
            listOf(
                Blob(0.92f, 0.08f, 0.8f, c(0xFF4C5160), 0.5f),
                Blob(0.05f, 0.52f, 0.6f, c(0xFF2A2D36), 0.45f),
                Blob(0.55f, 1.02f, 0.9f, c(0xFF363945), 0.4f)
            ),
            "orbs", intArrayOf(c(0xFF2C2E35), c(0xFF23252B), c(0xFF33353D))
        ),
        Spec(
            "pearl", "Pearl", c(0xFFF3F3F6), c(0xFFDDDEE4),
            listOf(
                Blob(0.9f, 0.08f, 0.8f, c(0xFFFFFFFF), 0.9f),
                Blob(0.05f, 0.55f, 0.6f, c(0xFFC8CAD3), 0.45f),
                Blob(0.55f, 1.02f, 0.9f, c(0xFFE6E7EE), 0.6f)
            ),
            "orbs", intArrayOf(c(0xFFFDFDFE), c(0xFFF1F2F5), c(0xFFF7F7FA)),
            light = true
        ),
        Spec(
            "lagoon", "Lagoon", c(0xFF031033), c(0xFF0A2B66),
            listOf(
                Blob(0.15f, 0.12f, 0.75f, c(0xFF1E5BFF), 0.75f),
                Blob(0.9f, 0.4f, 0.65f, c(0xFF00C2FF), 0.55f),
                Blob(0.5f, 0.98f, 0.9f, c(0xFF00E0B0), 0.45f)
            ),
            "petals", intArrayOf(c(0xFF2A6BFF), c(0xFF00B3FF), c(0xFF24E0D0), c(0xFF5A8CFF), c(0xFF3FD0FF))
        ),
        Spec(
            "mango", "Citrus", c(0xFF240B02), c(0xFF4A1802),
            listOf(
                Blob(0.15f, 0.15f, 0.7f, c(0xFFFF8A00), 0.65f),
                Blob(0.9f, 0.45f, 0.6f, c(0xFFFFC400), 0.5f),
                Blob(0.45f, 0.98f, 0.85f, c(0xFFFF4E50), 0.45f)
            ),
            "petals", intArrayOf(c(0xFFFF9A1F), c(0xFFFFC233), c(0xFFFF6A3D), c(0xFFFFB347), c(0xFF8BC34A)),
            originX = 0.5f, originY = 1.12f, count = 7
        ),
        Spec(
            "bloom", "Bloom", c(0xFF1A0630), c(0xFF3A0B4A),
            listOf(
                Blob(0.85f, 0.15f, 0.7f, c(0xFFFF4FA0), 0.6f),
                Blob(0.1f, 0.55f, 0.7f, c(0xFF8A4DFF), 0.6f),
                Blob(0.6f, 0.95f, 0.8f, c(0xFFFF8A4C), 0.5f)
            ),
            "petals", intArrayOf(c(0xFFFF5FA8), c(0xFFB06BFF), c(0xFFFF9A6B), c(0xFFFF7AD0), c(0xFF8F7BFF)),
            originX = 0.12f, originY = 1.1f, angleFrom = -18f, angleTo = 72f, count = 6, length = 0.86f
        ),
        Spec(
            "ember", "Ember", c(0xFF1C0503), c(0xFF3D0E05),
            listOf(
                Blob(0.8f, 0.2f, 0.7f, c(0xFFFF5A1F), 0.7f),
                Blob(0.15f, 0.45f, 0.6f, c(0xFFFF2D55), 0.55f),
                Blob(0.5f, 0.9f, 0.8f, c(0xFFFFB020), 0.5f)
            ),
            "waves", intArrayOf(c(0xFFFF6A2B), c(0xFFFF3B5C), c(0xFFFFA62B), c(0xFFFF5476), c(0xFFFFC34D))
        ),
        Spec(
            "meadow", "Meadow", c(0xFF021A14), c(0xFF06352A),
            listOf(
                Blob(0.2f, 0.2f, 0.7f, c(0xFF00B37A), 0.55f),
                Blob(0.9f, 0.6f, 0.6f, c(0xFF3BE3C2), 0.5f),
                Blob(0.4f, 0.95f, 0.8f, c(0xFF8BE36B), 0.35f)
            ),
            "petals", intArrayOf(c(0xFF19D48F), c(0xFF46E6C6), c(0xFF8FE870), c(0xFF22B8A0), c(0xFF5FF0B0)),
            originX = 0.88f, originY = 1.1f, angleFrom = -72f, angleTo = 16f, count = 6, length = 0.86f
        ),
        Spec(
            "tide", "Tide", c(0xFF8FD0FF), c(0xFF1A5BE0),
            listOf(
                Blob(0.2f, 0.1f, 0.7f, c(0xFFE4F4FF), 0.7f),
                Blob(0.9f, 0.5f, 0.6f, c(0xFF4FA8FF), 0.5f)
            ),
            "waves", intArrayOf(c(0xFF6BC1FF), c(0xFF3D8DFF), c(0xFF2465F0), c(0xFF8AD6FF), c(0xFF1F4FD0))
        ),
        Spec(
            "daybreak", "Daybreak", c(0xFFFDE7D9), c(0xFFD6E2FF),
            listOf(
                Blob(0.15f, 0.2f, 0.7f, c(0xFFFFB59E), 0.7f),
                Blob(0.9f, 0.45f, 0.6f, c(0xFFB9A3FF), 0.6f),
                Blob(0.5f, 0.95f, 0.8f, c(0xFF9ED8FF), 0.6f)
            ),
            "petals", intArrayOf(c(0xFFFFB199), c(0xFFC4A8FF), c(0xFF9ED2FF), c(0xFFFFCFA8), c(0xFFB5C7FF)),
            light = true
        ),
        Spec(
            "graphite", "Graphite", c(0xFF050506), c(0xFF141417),
            listOf(
                Blob(0.8f, 0.2f, 0.7f, c(0xFF3A3A44), 0.6f),
                Blob(0.2f, 0.85f, 0.7f, c(0xFF2A2A30), 0.6f)
            ),
            "waves", intArrayOf(c(0xFF4A4A54), c(0xFF6B6B78), c(0xFF2E2E36), c(0xFF5A5A66), c(0xFF3C3C46))
        ),
        Spec(
            "midnight", "Midnight", c(0xFF000000), c(0xFF000000),
            listOf(
                Blob(0.5f, 1.05f, 0.9f, c(0xFF0A2A6B), 0.55f),
                Blob(0.1f, 0.7f, 0.5f, c(0xFF1B0F4A), 0.4f)
            ),
            "none", intArrayOf()
        )
    )

    /** The wallpaper actually painted for [id]: "liquid" follows Dark / Light mode. */
    fun resolve(id: String): String {
        val dark = dev.mango.os.core.Theme.dark
        return when (id) {
            "liquid" -> if (dark) "obsidian" else "pearl"
            "horizon" -> if (dark) "horizon-dark" else "horizon-light"
            "dot" -> if (dark) "dot-dark" else "dot-light"
            else -> id
        }
    }

    /** Ids that follow Dark / Light mode (the picker shows these instead of their two halves). */
    val adaptive = setOf("horizon", "dot", "liquid")
    private val halves = setOf("horizon-dark", "horizon-light", "dot-dark", "dot-light", "obsidian", "pearl")
    /** What the wallpaper picker lists. */
    val pickable get() = all.filter { it.id !in halves }

    fun find(id: String): Spec = resolve(id).let { r -> all.firstOrNull { it.id == r && it.id !in adaptive } } ?: all.first { it.id == "eclipse" }

    fun render(spec: Spec, w: Int, h: Int): Bitmap {
        if (spec.photo != 0) photo(spec.photo, w, h)?.let { return it }
        val s = w / 1080f
        // 1. soft colour field, painted small and scaled up (cheap, and naturally smooth)
        val sw = max(24, w / 6)
        val sh = max(48, h / 6)
        val small = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
        val sc = Canvas(small)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, sh.toFloat(), spec.top, spec.bottom, Shader.TileMode.CLAMP)
        sc.drawRect(0f, 0f, sw.toFloat(), sh.toFloat(), p)
        for (b in spec.blobs) {
            val cx = b.x * sw
            val cy = b.y * sh
            val r = b.r * sw * 1.4f
            p.shader = RadialGradient(
                cx, cy, r,
                intArrayOf(argb(b.alpha, b.color), argb(b.alpha * 0.45f, b.color), argb(0f, b.color)),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
            )
            sc.drawCircle(cx, cy, r, p)
        }
        val soft = Blur.blur(small, 3)

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawBitmap(soft, null, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))

        val rnd = Random(spec.id.hashCode())
        when (spec.shape) {
            "petals" -> petals(c, spec, w, h, s, rnd)
            "waves" -> waves(c, spec, w, h, s, rnd)
            "orbs" -> orbs(c, spec, w, h, s)
            "horizon" -> horizon(c, spec, w, h)
            "dots" -> dots(c, spec, w, h, s)
        }
        grain(c, w, h, spec.light, rnd)
        return out
    }

    private fun petals(c: Canvas, spec: Spec, w: Int, h: Int, s: Float, rnd: Random) {
        val ox = spec.originX * w
        val oy = spec.originY * h
        val n = spec.count
        val angles = (0 until n).map { i -> spec.angleFrom + (spec.angleTo - spec.angleFrom) * i / (n - 1).coerceAtLeast(1) }
        val mid = (spec.angleFrom + spec.angleTo) / 2f
        val order = angles.indices.sortedByDescending { abs(angles[it] - mid) }
        for ((k, i) in order.withIndex()) {
            val ang = angles[i] + rnd.nextFloat() * 6f - 3f
            val len = h * spec.length * (0.82f + 0.2f * rnd.nextFloat()) * (1f - 0.18f * abs(angles[i] - mid) / 90f)
            val wid = w * spec.width * (0.85f + 0.3f * rnd.nextFloat())
            val path = Path()
            path.moveTo(0f, 0f)
            path.cubicTo(-wid * 0.95f, -len * 0.22f, -wid * 0.7f, -len * 0.8f, 0f, -len)
            path.cubicTo(wid * 0.7f, -len * 0.8f, wid * 0.95f, -len * 0.22f, 0f, 0f)
            path.close()
            val m = Matrix()
            m.postRotate(ang)
            m.postTranslate(ox, oy)
            path.transform(m)
            val rad = Math.toRadians(ang.toDouble())
            val tipX = ox + (sin(rad) * len).toFloat()
            val tipY = oy - (cos(rad) * len).toFloat()
            val color = spec.palette[(k + i) % spec.palette.size]
            glassShape(c, path, ox, oy, tipX, tipY, color, s, spec.light)
        }
    }

    private fun waves(c: Canvas, spec: Spec, w: Int, h: Int, s: Float, rnd: Random) {
        val n = 5
        for (i in 0 until n) {
            val baseY = h * (0.38f + i * 0.13f)
            val amp = h * (0.05f + rnd.nextFloat() * 0.05f)
            val path = Path()
            path.moveTo(-60f * s, baseY)
            val segs = 2
            val segW = (w + 120f * s) / segs
            var x = -60f * s
            var dir = if (i % 2 == 0) 1f else -1f
            for (k in 0 until segs) {
                path.cubicTo(x + segW * 0.35f, baseY - amp * dir, x + segW * 0.65f, baseY + amp * dir, x + segW, baseY + amp * 0.2f * dir)
                x += segW
                dir = -dir
            }
            path.lineTo(w + 60f * s, h + 80f * s)
            path.lineTo(-60f * s, h + 80f * s)
            path.close()
            val color = spec.palette[i % spec.palette.size]
            glassShape(c, path, w / 2f, h.toFloat(), w / 2f, baseY - amp, color, s, spec.light)
        }
    }

    /**
     * Three large glass pebbles in one colour family, lit softly from the top-left: depth comes
     * from their shadows and the light inside their edges, not from colour.
     */
    private fun orbs(c: Canvas, spec: Spec, w: Int, h: Int, s: Float) {
        val light = spec.light
        val list = listOf(
            floatArrayOf(0.84f, 0.2f, 0.4f),
            floatArrayOf(0.1f, 0.5f, 0.27f),
            floatArrayOf(0.72f, 0.82f, 0.46f)
        )
        for ((i, o) in list.withIndex()) {
            val cx = o[0] * w
            val cy = o[1] * h
            val r = o[2] * w
            val path = Path().apply { addCircle(cx, cy, r, Path.Direction.CW) }
            val color = spec.palette[i % spec.palette.size]
            // soft ambient shadow, offset down
            val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = if (light) 0x2E3A4255 else 0x99000000.toInt()
                maskFilter = BlurMaskFilter(70f * s, BlurMaskFilter.Blur.NORMAL)
            }
            c.save(); c.translate(0f, 34f * s); c.drawPath(path, shadow); c.restore()
            // body: barely lighter at the top, where the light comes from
            val body = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(cx, cy - r, cx, cy + r,
                    argb(if (light) 0.78f else 0.92f, lighten(color, if (light) 0f else 0.06f)),
                    argb(if (light) 0.55f else 0.92f, color), Shader.TileMode.CLAMP)
            }
            c.drawPath(path, body)
            // light gathered inside the edge
            val inner = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = if (light) 0xB3FFFFFF.toInt() else 0x2EFFFFFF
                maskFilter = BlurMaskFilter(46f * s, BlurMaskFilter.Blur.INNER)
            }
            c.drawPath(path, inner)
            // a soft specular highlight, top-left
            val spec2 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = if (light) 0xCCFFFFFF.toInt() else 0x24FFFFFF
                maskFilter = BlurMaskFilter(26f * s, BlurMaskFilter.Blur.NORMAL)
            }
            c.save()
            c.rotate(-35f, cx - r * 0.42f, cy - r * 0.5f)
            c.drawOval(cx - r * 0.42f - r * 0.3f, cy - r * 0.5f - r * 0.09f, cx - r * 0.42f + r * 0.3f, cy - r * 0.5f + r * 0.09f, spec2)
            c.restore()
            // hairline rim, bright where it faces the light
            val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f * s
                shader = LinearGradient(cx - r * 0.7f, cy - r * 0.7f, cx + r * 0.7f, cy + r * 0.7f,
                    if (light) 0xFFFFFFFF.toInt() else 0x8CFFFFFF.toInt(), if (light) 0x33FFFFFF else 0x0AFFFFFF, Shader.TileMode.CLAMP)
            }
            c.drawPath(path, rim)
        }
    }

    /** Fill + soft shadow + inner glow + rim highlight: the "liquid glass" treatment. */
    private fun glassShape(c: Canvas, path: Path, bx: Float, by: Float, tx: Float, ty: Float, color: Int, s: Float, light: Boolean) {
        val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = if (light) 0x40345080 else 0x73000000
            maskFilter = BlurMaskFilter(42f * s, BlurMaskFilter.Blur.NORMAL)
        }
        c.save()
        c.translate(0f, 18f * s)
        c.drawPath(path, shadow)
        c.restore()

        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(bx, by, tx, ty, argb(0.96f, color), argb(if (light) 0.6f else 0.72f, lighten(color, 0.1f)), Shader.TileMode.CLAMP)
        }
        c.drawPath(path, fill)

        val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = if (light) 0x73FFFFFF else 0x3DFFFFFF
            maskFilter = BlurMaskFilter(22f * s, BlurMaskFilter.Blur.INNER)
        }
        c.drawPath(path, glow)

        val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.6f * s
            shader = LinearGradient(tx, ty, bx, by, 0xD9FFFFFF.toInt(), 0x0DFFFFFF, Shader.TileMode.CLAMP)
        }
        c.drawPath(path, rim)
    }

    private fun lighten(c: Int, t: Float): Int {
        val r = Color.red(c) + ((255 - Color.red(c)) * t).toInt()
        val g = Color.green(c) + ((255 - Color.green(c)) * t).toInt()
        val b = Color.blue(c) + ((255 - Color.blue(c)) * t).toInt()
        return Color.rgb(r, g, b)
    }

    /**
     * A planet's edge at the bottom of the screen with its atmosphere glowing above it:
     * a wide coloured halo, a brighter band and a thin white rim, then the dark body with a faint
     * inner light. palette = [halo, band, body].
     */
    private fun horizon(c: Canvas, spec: Spec, w: Int, h: Int) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val cx = w * spec.originX
        val cy = h * spec.originY
        val r = h * spec.length
        fun halo(width: Float, col: Int, alpha: Float) {
            val span = 2.6f
            val outer = r + width * span
            val n = 12
            val cols = IntArray(n + 2)
            val pos = FloatArray(n + 2)
            cols[0] = argb(0f, col)
            for (i in 0..n) {
                val x = i * span / n
                pos[i + 1] = (r + x * width) / outer
                cols[i + 1] = argb(alpha * kotlin.math.exp(-x * x), col)
            }
            p.shader = RadialGradient(cx, cy, outer, cols, pos, Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy, outer, p)
        }
        halo(h * 0.16f, spec.palette[0], if (spec.light) 0.5f else 0.55f)
        halo(h * 0.05f, spec.palette[1], 0.75f)
        halo(h * 0.012f, Color.WHITE, if (spec.light) 0.8f else 0.55f)
        // the body, lit faintly along its edge
        val body = spec.palette[2]
        val iw = h * 0.03f
        val n = 8
        val cols = IntArray(n + 2)
        val pos = FloatArray(n + 2)
        cols[0] = body
        pos[0] = 0f
        for (i in 0..n) {
            val x = (n - i) * 2.2f / n
            pos[i + 1] = ((r - x * iw) / r).coerceIn(0f, 1f)
            cols[i + 1] = dev.mango.os.core.blendColors(body, spec.palette[1], 0.5f * kotlin.math.exp(-x * x))
        }
        p.shader = RadialGradient(cx, cy, r, cols, pos, Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r, p)
        p.shader = null
    }

    /** A fine grid of dots that fades out from the top, with one signal-red dot. */
    private fun dots(c: Canvas, spec: Spec, w: Int, h: Int, s: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val pitch = 27f * s
        val r = 2.6f * s
        val ink = spec.palette[0]
        val cols = (w / pitch).toInt() + 1
        val rows = (h / pitch).toInt() + 1
        val ox = (w - (cols - 1) * pitch) / 2f
        for (j in 0 until rows) for (i in 0 until cols) {
            val x = ox + i * pitch
            val y = j * pitch + pitch / 2f
            val dx = (x / w - 0.5f) * 1.2f
            val dy = y / h - 0.22f
            val f = (1f - kotlin.math.sqrt(dx * dx + dy * dy) / 0.95f).coerceIn(0f, 1f)
            val a = (if (spec.light) 0.16f else 0.13f) * (0.18f + 0.82f * f * f)
            if (a < 0.01f) continue
            p.color = argb(a, ink)
            c.drawCircle(x, y, r, p)
        }
        // the one red dot, top right, Nothing style
        p.color = spec.palette[1]
        c.drawCircle(ox + (cols - 3) * pitch, 5 * pitch + pitch / 2f, r * 2.2f, p)
    }

    /** A shipped picture, scaled to cover the screen and centred. */
    private fun photo(id: Int, w: Int, h: Int): Bitmap? {
        val res = resources ?: return null
        val o = android.graphics.BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val src = android.graphics.BitmapFactory.decodeResource(res, id, o) ?: return null
        val k = max(w / src.width.toFloat(), h / src.height.toFloat())
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val m = Matrix()
        m.setScale(k, k)
        m.postTranslate((w - src.width * k) / 2f, (h - src.height * k) / 2f)
        c.drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        src.recycle()
        return out
    }

    /** A whisper of film grain so smooth gradients don't band on the AMOLED panel. */
    private fun grain(c: Canvas, w: Int, h: Int, light: Boolean, rnd: Random) {
        val n = 128
        val px = IntArray(n * n)
        for (i in px.indices) {
            val white = rnd.nextBoolean()
            val a = rnd.nextInt(if (light) 8 else 10)
            px[i] = Color.argb(a, if (white) 255 else 0, if (white) 255 else 0, if (white) 255 else 0)
        }
        val tile = Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
        val p = Paint()
        p.shader = BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
    }
}
