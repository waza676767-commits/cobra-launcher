package dev.mango.os.gfx

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import dev.mango.os.data.AppEntry
import dev.mango.os.data.AppRepository
import java.util.concurrent.Executors

/**
 * Turns app icons into SONA icons: squircle mask plus one of the looks
 * (SONA glass, Original, Mono, Dark, Clear glass, Tinted). Rendered off the main thread, cached in memory.
 */
object IconFactory {
    var size = 0
        private set
    var style = "colorful"
        private set
    var tint = 0xFF64D2FF.toInt()
        private set
    private var generation = 0

    private val cache = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val waiting = HashMap<String, MutableList<(Bitmap) -> Unit>>()
    private val exec = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: Context

    fun init(ctx: Context) { app = ctx.applicationContext }

    /** Returns true when something changed (callers then refresh their icons). */
    fun configure(sizePx: Int, style: String, tint: Int): Boolean {
        if (sizePx == size && style == this.style && tint == this.tint) return false
        size = sizePx
        this.style = style
        this.tint = tint
        generation++
        cache.evictAll()
        waiting.clear()
        return true
    }

    /** Drop every cached icon (custom icons changed); views reload theirs on refresh. */
    fun flush() {
        generation++
        cache.evictAll()
        waiting.clear()
    }

    val isClear get() = style.startsWith("clear")

    /** Clear icons get dark glyphs in Light mode (white ones on frosted white glass would be hard to read). */
    fun styleFor(style: String) = if ((style == "clear" || style == "mono") && !dev.mango.os.core.Theme.dark) "$style-light" else style

    fun peek(key: String): Bitmap? = cache.get(key)

    /** Cached bitmap now, or null and [cb] later (on the main thread). */
    fun get(key: String, cb: (Bitmap) -> Unit): Bitmap? {
        if (size <= 0) return null
        cache.get(key)?.let { return it }
        val list = waiting[key]
        if (list != null) { list.add(cb); return null }
        waiting[key] = mutableListOf(cb)
        val gen = generation
        val s = size
        val st = style
        val t = tint
        val entry = AppRepository[key]
        exec.execute {
            val bmp = try {
                if (entry != null) render(entry, s, st, t) else null
            } catch (e: Throwable) {
                null
            }
            main.post {
                if (gen != generation) return@post
                val cbs = waiting.remove(key) ?: return@post
                if (bmp != null) {
                    cache.put(key, bmp)
                    cbs.forEach { it(bmp) }
                }
            }
        }
        return null
    }

    /** Keeps an icon rendered elsewhere (the boot screen) when it matches the current look. */
    fun offer(key: String, bmp: Bitmap, s: Int, style: String, tint: Int) {
        if (s == size && style == this.style && tint == this.tint && cache.get(key) == null) cache.put(key, bmp)
    }

    fun preload(keys: Collection<String>) {
        for (k in keys) if (cache.get(k) == null) get(k) {}
    }

    // ------------------------------------------------------------------ rendering

    fun render(entry: AppEntry, s: Int, style: String, tint: Int): Bitmap {
        // custom icon made in Mathy: a full square picture, styled like every other icon
        dev.mango.os.data.Overrides.icon(entry.key)?.let { custom ->
            return renderDrawable(android.graphics.drawable.BitmapDrawable(app.resources, custom), s, style, tint)
        }
        // Prefer the app's own adaptive icon from its resources: after recent One UI updates the
        // launcher API can hand back a flattened copy already cut to Samsung's shape.
        val raw = rawIcon(entry)
        val launcher = try { entry.info.getIcon(640) } catch (e: Exception) { null }
        val d: Drawable = (raw as? AdaptiveIconDrawable) ?: (launcher as? AdaptiveIconDrawable) ?: raw ?: launcher
            ?: app.packageManager.defaultActivityIcon
        // icons render on two threads (and on the boot screen): drawables from the same resource share
        // state, and a vector drawn by two threads at once can be cached half-drawn. A private copy each.
        return renderDrawable(d.mutate(), s, style, tint)
    }

    private fun rawIcon(entry: AppEntry): Drawable? = try {
        val ai = entry.info.activityInfo
        val id = ai.iconResource
        if (id == 0) null
        else app.packageManager.getResourcesForApplication(ai.applicationInfo).getDrawableForDensity(id, 640, null)
    } catch (e: Throwable) {
        null
    }

    fun renderDrawable(d: Drawable, s: Int, style: String, tint: Int): Bitmap {
        val content = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(content)
        val adaptive = d as? AdaptiveIconDrawable
        val o = s / 4
        when (style) {
            "dark" -> {
                darkBackground(c, s)
                if (adaptive != null) layer(c, adaptive.foreground, s, o) else legacy(c, d, s, onDark = true)
            }
            "sona" -> sonaGlass(c, d, s, o)
            "mono", "mono-light" -> {
                // monochrome, Nothing style: one ink colour on a plain graphite (or paper) tile
                val light = style == "mono-light"
                c.drawColor(if (light) 0xFFF3F3F4.toInt() else 0xFF1B1B1D.toInt())
                glyph(c, d, s, o, if (light) 0xFF141416.toInt() else 0xFFF2F2F2.toInt(), keepShade = false)
            }
            "tinted" -> {
                darkBackground(c, s)
                glyph(c, d, s, o, tint, keepShade = true)
            }
            "clear", "clear-light" -> {
                // monochrome glyph: white with a soft shadow on dark glass, graphite on light glass
                val light = style == "clear-light"
                val g = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
                glyph(Canvas(g), d, s, o, if (light) 0xFF3A3A40.toInt() else 0xF2FFFFFF.toInt(), keepShade = false)
                val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply { maskFilter = android.graphics.BlurMaskFilter(s * 0.035f, android.graphics.BlurMaskFilter.Blur.NORMAL) }
                val off = IntArray(2)
                val shadow = g.extractAlpha(sp, off)
                sp.maskFilter = null
                sp.color = if (light) 0x1A000000 else 0x4D000000
                c.drawBitmap(shadow, off[0].toFloat(), off[1] + s * 0.015f, sp)
                c.drawBitmap(g, 0f, 0f, null)
                shadow.recycle(); g.recycle()
            }
            else -> {
                if (adaptive != null) {
                    layer(c, adaptive.background, s, o)
                    layer(c, adaptive.foreground, s, o)
                } else legacy(c, d, s, onDark = false)
            }
        }
        // squircle mask with anti-aliased edges
        val out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val oc = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        p.shader = BitmapShader(content, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val path = Squircle.path(s.toFloat())
        oc.drawPath(path, p)
        if (style == "sona") glassRim(oc, s)
        else if (!style.startsWith("clear")) gloss(oc, path, s)
        content.recycle()
        return out
    }

    /**
     * SONA glass: a slab of black glass lit from above, with the app's symbol as frosted white
     * glass on it: bright along its top-left edges, a warm glint of refracted light on the
     * bottom-right ones, a soft glow around it and a faint second layer behind for depth.
     */
    private fun sonaGlass(c: Canvas, d: Drawable, s: Int, o: Int) {
        val sf = s.toFloat()
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        p.shader = android.graphics.LinearGradient(0f, 0f, 0f, sf, intArrayOf(0xFF2B2B2E.toInt(), 0xFF121214.toInt(), 0xFF050506.toInt()), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, sf, sf, p)
        p.shader = android.graphics.RadialGradient(sf / 2f, -sf * 0.15f, sf * 0.85f, intArrayOf(0x1FFFFFFF, 0x00FFFFFF), null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, sf, sf, p)
        p.shader = null
        // the symbol, as an alpha mask
        val g = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val gc = Canvas(g)
        gc.save()
        gc.scale(0.9f, 0.9f, sf / 2f, sf / 2f)
        glyph(gc, d, s, o, Color.WHITE, keepShade = false)
        gc.restore()
        val a = g.extractAlpha()
        g.recycle()
        // soft glow and a faint layer behind
        p.maskFilter = android.graphics.BlurMaskFilter(sf * 0.06f, android.graphics.BlurMaskFilter.Blur.NORMAL)
        p.color = 0x2EFFFFFF
        c.drawBitmap(a, 0f, 0f, p)
        p.maskFilter = android.graphics.BlurMaskFilter(sf * 0.012f, android.graphics.BlurMaskFilter.Blur.NORMAL)
        p.color = 0x59808086
        c.drawBitmap(a, -sf * 0.045f, sf * 0.012f, p)
        p.maskFilter = null
        // frosted body: bright at the top left, cooler grey at the bottom right
        p.color = Color.WHITE
        p.shader = android.graphics.LinearGradient(sf * 0.25f, sf * 0.2f, sf * 0.75f, sf * 0.85f,
            intArrayOf(0xFFFFFFFF.toInt(), 0xFFE6E6E8.toInt(), 0xFFA9A9AE.toInt()), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        c.drawBitmap(a, 0f, 0f, p)
        p.shader = null
        // edge light: the mask minus itself nudged down-right leaves a sliver on the top-left edges
        fun sliver(dx: Float, dy: Float, color: Int, blur: Float, alpha: Int) {
            val e = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
            val ec = Canvas(e)
            val ep = Paint(Paint.ANTI_ALIAS_FLAG)
            ep.color = color
            ec.drawBitmap(a, 0f, 0f, ep)
            ep.xfermode = android.graphics.PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
            ec.drawBitmap(a, dx, dy, ep)
            val q = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            if (blur > 0f) q.maskFilter = android.graphics.BlurMaskFilter(blur, android.graphics.BlurMaskFilter.Blur.NORMAL)
            q.alpha = alpha
            if (blur > 0f) { q.color = color; c.drawBitmap(e.extractAlpha(), 0f, 0f, q) } else c.drawBitmap(e, 0f, 0f, q)
            e.recycle()
        }
        sliver(sf * 0.014f, sf * 0.014f, Color.WHITE, 0f, 235)
        sliver(-sf * 0.018f, -sf * 0.014f, 0xFFC9925A.toInt(), sf * 0.01f, 95)
        a.recycle()
    }

    /** The tile's glass edge: a bright bevel at the top fading down the sides, a dark line inside it. */
    private fun glassRim(c: Canvas, s: Int) {
        val sf = s.toFloat()
        val rim = Paint(Paint.ANTI_ALIAS_FLAG)
        rim.style = Paint.Style.STROKE
        rim.strokeWidth = sf * 0.024f
        rim.shader = android.graphics.LinearGradient(0f, 0f, 0f, sf,
            intArrayOf(0x8CFFFFFF.toInt(), 0x24FFFFFF, 0x14FFFFFF, 0x38FFFFFF), floatArrayOf(0f, 0.3f, 0.7f, 1f), Shader.TileMode.CLAMP)
        val i1 = rim.strokeWidth / 2f
        val p1 = Path()
        Squircle.into(p1, i1, i1, sf - i1 * 2)
        c.drawPath(p1, rim)
        rim.shader = null
        rim.strokeWidth = sf * 0.008f
        rim.color = 0x73000000
        val i2 = sf * 0.028f
        val p2 = Path()
        Squircle.into(p2, i2, i2, sf - i2 * 2)
        c.drawPath(p2, rim)
    }

    private fun layer(c: Canvas, l: Drawable?, s: Int, o: Int) {
        l ?: return
        l.setBounds(-o, -o, s + o, s + o)
        l.draw(c)
    }

    private fun darkBackground(c: Canvas, s: Int) {
        c.drawColor(0xFF1C1C1E.toInt())
    }

    /**
     * Old-style (non adaptive) icon:
     *  - already square → full bleed;
     *  - already cut into a tile (its own rounded shape filling the canvas) → zoomed so the tile
     *    fills our shape, instead of a small tile sitting on another tile;
     *  - a loose logo → on a plate.
     */
    private fun legacy(c: Canvas, d: Drawable, s: Int, onDark: Boolean) {
        if (isFullBleed(d)) {
            d.setBounds(0, 0, s, s)
            d.draw(c)
            return
        }
        val tile = tileBounds(d)
        if (tile != null) {
            val (minX, minY, size, n) = tile
            val m = s * 0.06f
            val k = (s + 2 * m) / size
            val l = -m - minX * k
            val t = -m - minY * k
            d.setBounds(l.toInt(), t.toInt(), (l + n * k).toInt(), (t + n * k).toInt())
            d.draw(c)
            return
        }
        if (!onDark) c.drawColor(Color.WHITE)
        val inset = (s * 0.16f).toInt()
        d.setBounds(inset, inset, s - inset, s - inset)
        d.draw(c)
    }

    /** If [d] is a solid tile (rounded square / circle) filling most of its canvas: its box. */
    private fun tileBounds(d: Drawable): List<Float>? {
        val n = 96
        val b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, n, n)
        d.draw(Canvas(b))
        val px = IntArray(n * n)
        b.getPixels(px, 0, n, 0, 0, n, n)
        b.recycle()
        var minX = n; var minY = n; var maxX = -1; var maxY = -1
        for (y in 0 until n) for (x in 0 until n) if (Color.alpha(px[y * n + x]) > 40) {
            if (x < minX) minX = x; if (x > maxX) maxX = x
            if (y < minY) minY = y; if (y > maxY) maxY = y
        }
        if (maxX < 0) return null
        val w = maxX - minX + 1
        val h = maxY - minY + 1
        if (w < n * 0.6f || h < n * 0.6f || kotlin.math.abs(w - h) > n * 0.08f) return null
        var solid = 0
        for (y in minY..maxY) for (x in minX..maxX) if (Color.alpha(px[y * n + x]) > 200) solid++
        // a rounded tile fills ≥ ~78% of its box (a circle 78.5%); loose logos much less
        if (solid < w * h * 0.76f) return null
        return listOf(minX.toFloat(), minY.toFloat(), maxOf(w, h).toFloat(), n.toFloat())
    }

    private fun isFullBleed(d: Drawable): Boolean {
        val n = 48
        val b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, n, n)
        d.draw(Canvas(b))
        val k = 3
        val opaque = listOf(b.getPixel(k, n / 2), b.getPixel(n - 1 - k, n / 2), b.getPixel(n / 2, k), b.getPixel(n / 2, n - 1 - k),
            b.getPixel(k + 2, k + 2), b.getPixel(n - 3 - k, n - 3 - k)).all { Color.alpha(it) > 230 }
        b.recycle()
        return opaque
    }

    /**
     * One-colour glyph: the app's monochrome layer when it has one (Android 13+ themed icons),
     * otherwise its foreground silhouette or a brightness-mapped version of the icon.
     */
    private fun glyph(c: Canvas, d: Drawable, s: Int, o: Int, color: Int, keepShade: Boolean) {
        val adaptive = d as? AdaptiveIconDrawable
        val mono = if (android.os.Build.VERSION.SDK_INT >= 33) adaptive?.monochrome else null
        if (mono != null) {
            mono.mutate()
            mono.colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
            val shrink = (s * 0.04f).toInt()
            mono.setBounds(-o + shrink, -o + shrink, s + o - shrink, s + o - shrink)
            mono.draw(c)
            mono.colorFilter = null
            return
        }
        val tmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val tc = Canvas(tmp)
        var silhouette = false
        if (adaptive?.foreground != null) {
            layer(tc, adaptive.foreground, s, o)
            silhouette = coverage(tmp) < 0.55f
        } else {
            val inset = (s * 0.18f).toInt()
            d.setBounds(inset, inset, s - inset, s - inset)
            d.draw(tc)
        }
        val p = Paint(Paint.FILTER_BITMAP_FLAG)
        val r = Color.red(color) / 255f
        val g = Color.green(color) / 255f
        val b = Color.blue(color) / 255f
        p.colorFilter = if (silhouette && !keepShade) {
            PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
        } else {
            // brightness → tint colour (keeps the logo readable)
            val lift = if (keepShade) 0.45f else 0.3f
            val k = 1f - lift
            ColorMatrixColorFilter(
                ColorMatrix(
                    floatArrayOf(
                        r * k * 0.299f, r * k * 0.587f, r * k * 0.114f, 0f, r * lift * 255f,
                        g * k * 0.299f, g * k * 0.587f, g * k * 0.114f, 0f, g * lift * 255f,
                        b * k * 0.299f, b * k * 0.587f, b * k * 0.114f, 0f, b * lift * 255f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }
        if (!silhouette && adaptive != null) {
            // the foreground covers the whole icon; shrink it a bit so it reads as a glyph
            val inset = (s * 0.1f).toInt()
            c.drawBitmap(tmp, null, Rect(inset, inset, s - inset, s - inset), p)
        } else {
            c.drawBitmap(tmp, 0f, 0f, p)
        }
        tmp.recycle()
    }

    private fun coverage(b: Bitmap): Float {
        val n = 24
        var opaque = 0
        val w = b.width
        val step = w / n
        if (step <= 0) return 0f
        val from = w / 6
        val to = w - w / 6
        var total = 0
        var y = from
        while (y < to) {
            var x = from
            while (x < to) {
                if (Color.alpha(b.getPixel(x, y)) > 200) opaque++
                total++
                x += step
            }
            y += step
        }
        return if (total == 0) 0f else opaque / total.toFloat()
    }

    /** A hairline edge so dark icons don't melt into a dark wallpaper. Flat, no sheen. */
    private fun gloss(c: Canvas, path: Path, s: Int) {
        val rim = Paint(Paint.ANTI_ALIAS_FLAG)
        rim.style = Paint.Style.STROKE
        rim.strokeWidth = s * 0.012f
        rim.color = 0x1AFFFFFF
        val inset = rim.strokeWidth / 2f
        val p2 = Path()
        Squircle.into(p2, inset, inset, s - inset * 2)
        c.drawPath(p2, rim)
    }
}
