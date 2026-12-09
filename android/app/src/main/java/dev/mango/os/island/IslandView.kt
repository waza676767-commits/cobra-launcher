package dev.mango.os.island

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import dev.mango.os.core.Spring
import dev.mango.os.core.Ui
import dev.mango.os.core.dp
import dev.mango.os.gfx.Glyph
import dev.mango.os.gfx.Glyphs
import dev.mango.os.gfx.Squircle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The Dynamic Island: a black pill around the camera that morphs (with a bouncy spring) into
 * compact, split, alert and expanded shapes. Draws in a full-width, untouchable window; touches
 * come from a small window that sits exactly over the island ([touch]).
 */
@SuppressLint("ViewConstructor")
class IslandView(ctx: Context, private val host: Host) : View(ctx) {
    interface Host {
        fun islandBoundsChanged(island: RectF, bubble: RectF?, neededHeight: Int)
        fun open(live: Live?, alert: Alert?)
        fun runAction(a: Act)
        fun media(action: String)
        fun editStart()
        fun editMoved(dxPx: Float, dyPx: Float)
        fun editDone()
        /** Island Hub buttons and gestures: torch, ringer, camera, shot, lock, shade. */
        fun hub(action: String)
    }

    enum class Mode { HIDDEN, IDLE, COMPACT, EXPANDED, ALERT, MESSAGE, EDIT, HUB }

    // geometry (screen px)
    var cx = 0f
    var top = 0f
    var baseW = 0f
    var baseH = 0f
    var screenW = 0f
    var editing = false
    /** Show the resting pill even if "Show When Idle" is off (while resizing it in Settings). */
    var peek = false

    private var mode = Mode.HIDDEN
    private var primary: Live? = null
    private var secondary: Live? = null
    private var alert: Alert? = null
    private var expandedId: String? = null
    private var hiddenByApp = false
    // content is laid out at its own resting size and revealed by the moving shape, never squeezed
    private var targetW = 0f
    private var targetH = 0f
    private var prevW = 0f
    private var prevH = 0f
    private val inRect = RectF()
    private val outRect = RectF()
    /** The bubble that's merging back into the island (drawn until it's gone). */
    private var lastSecondary: Live? = null

    // what was shown before (faded out while the new content fades in)
    private var prevMode = Mode.HIDDEN
    private var prevLive: Live? = null
    private var prevAlert: Alert? = null

    private val wS = Spring(430f, 0.72f, 0.5f)
    private val hS = Spring(430f, 0.74f, 0.5f)
    private val bubbleS = Spring(500f, 0.7f, 0.002f)
    private val contentS = Spring(380f, 1f, 0.002f)
    private val pressS = Spring(900f, 0.6f, 0.0005f)
    private var w = 0f
    private var h = 0f
    private var bubble = 0f
    private var content = 1f
    private var press = 0f

    private val black = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val bp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val r = RectF()
    private val shape = RectF()
    private val clip = Path()
    private val sq = Path()
    private val buttons = ArrayList<Pair<RectF, () -> Unit>>()

    init {
        wS.onUpdate = { w = it; invalidate() }
        hS.onUpdate = { h = it; invalidate() }
        bubbleS.onUpdate = { bubble = it; invalidate() }
        contentS.onUpdate = { content = it; invalidate() }
        pressS.onUpdate = { press = it; invalidate() }
        val settle = { if (!wS.running && !hS.running && !bubbleS.running) reportBounds() }
        wS.onEnd = settle
        hS.onEnd = settle
        bubbleS.onEnd = settle
    }

    val debugMode get() = "$mode w=${w.toInt()} h=${h.toInt()} primary=${primary?.id} second=${secondary?.id} alert=${alert?.kind}"

    val isExpanded get() = mode == Mode.EXPANDED || mode == Mode.MESSAGE || mode == Mode.HUB

    /** Island Hub (long-press the resting island): time, battery and quick actions. */
    private var hubOpen = false
    private val hubTimeout = Runnable { if (hubOpen) collapse() }

    fun openHub() {
        hubOpen = true
        removeCallbacks(hubTimeout)
        postDelayed(hubTimeout, 8000)
        refresh()
    }

    /** The notification shade came down: fold away an island you opened, but never a ringing call or alarm or a new message. */
    fun collapseForShade() {
        if (mode == Mode.HUB) { collapse(); return }
        val l = primary ?: return
        if (mode == Mode.EXPANDED && !(l.kind == Kind.CALL && l.incoming) && l.kind != Kind.ALARM) collapse()
    }

    /** Whether the island should take touches right now (an idle pill lets them through). */
    val touchable get() = mode != Mode.HIDDEN && (mode != Mode.IDLE || dev.mango.os.core.Prefs.islandHub)

    fun setHiddenByApp(hidden: Boolean) {
        if (hidden == hiddenByApp) return
        hiddenByApp = hidden
        refresh()
    }

    val expandedLive: String? get() = expandedId

    fun expand(id: String) {
        expandedId = id
        refresh()
    }

    fun collapse() {
        if (mode == Mode.MESSAGE) IslandHub.dismissAlert()
        expandedId = null
        hubOpen = false
        removeCallbacks(hubTimeout)
        refresh()
    }

    // ------------------------------------------------------------------ state

    // each side grows by a little more than its height, as on iPhone; any wider covers One UI's notification icons
    private val side get() = baseH * 1.12f
    private val compactW get() = baseW + 2 * side
    private val expandedW get() = min(screenW - 20.dp, 430.dp)

    private fun expandedH(l: Live?): Float = when (l?.kind) {
        Kind.MEDIA -> 186.dp
        Kind.NAV -> 116.dp
        Kind.CALL -> 88.dp
        Kind.TIMER -> 96.dp
        Kind.ALARM -> if (l.actions.isNotEmpty()) 138.dp else 92.dp
        else -> if (!l?.actions.isNullOrEmpty()) 132.dp else 92.dp
    }

    /** Re-evaluates what to show (call after the hub or settings change). */
    fun refresh() {
        val shown = IslandHub.shown()
        val newAlert = IslandHub.alert
        if (expandedId != null && shown.none { it.id == expandedId }) expandedId = null
        val newPrimary = shown.firstOrNull()
        val newSecondary = shown.getOrNull(1)
        val newMode = when {
            editing -> Mode.EDIT
            hiddenByApp && newPrimary?.let { it.kind == Kind.CALL && it.incoming } != true && newAlert == null -> Mode.HIDDEN
            newAlert != null -> if (newAlert.kind == AlertKind.MESSAGE) Mode.MESSAGE else Mode.ALERT
            expandedId != null -> Mode.EXPANDED
            hubOpen -> Mode.HUB
            newPrimary != null -> Mode.COMPACT
            dev.mango.os.core.Prefs.islandIdle || peek -> Mode.IDLE
            else -> Mode.HIDDEN
        }
        val focus = if (newMode == Mode.EXPANDED) shown.firstOrNull { it.id == expandedId } else newPrimary
        val identityChanged = newMode != mode || focus?.id != primary?.id || newAlert !== alert
        if (identityChanged) {
            prevMode = mode; prevLive = primary; prevAlert = alert
            prevW = targetW.takeIf { it > 0f } ?: w; prevH = targetH.takeIf { it > 0f } ?: h
            contentS.snapTo(0f)
            contentS.animateTo(1f)
            if (mode != Mode.HIDDEN && newMode != Mode.HIDDEN) Ui.tick(this)
        }
        mode = newMode
        primary = focus
        if (secondary != null) lastSecondary = secondary
        secondary = if (newMode == Mode.COMPACT) newSecondary else null
        alert = newAlert
        val (tw, th) = when (newMode) {
            Mode.HIDDEN -> baseW * 0.6f to baseH * 0.6f
            Mode.IDLE, Mode.EDIT -> baseW to baseH
            Mode.COMPACT -> compactW to baseH
            Mode.ALERT -> alertW(newAlert!!) to baseH
            Mode.MESSAGE -> expandedW to (if (newAlert?.actions.isNullOrEmpty()) 92.dp else 132.dp)
            Mode.EXPANDED -> expandedW to expandedH(focus)
            Mode.HUB -> expandedW to 204.dp
        }
        targetW = tw; targetH = th
        // grow the window first so nothing gets clipped while the shape springs out
        host.islandBoundsChanged(rectFor(max(tw, w), max(th, h)), bubbleRect(), neededHeight(max(th, h)))
        // opening blooms out with a little overshoot; closing tucks back in more calmly
        val growing = th > h + 1f || tw > w + 1f
        wS.dampingRatio = if (growing) 0.68f else 0.8f
        hS.dampingRatio = if (growing) 0.72f else 0.84f
        wS.stiffness = if (growing) 400f else 520f
        hS.stiffness = if (growing) 400f else 520f
        if (w == 0f) { wS.snapTo(tw); hS.snapTo(th) } else { wS.setValue(w); hS.setValue(h); wS.animateTo(tw); hS.animateTo(th) }
        bubbleS.animateTo(if (secondary != null) 1f else 0f)
        visibility = if (newMode == Mode.HIDDEN && w <= baseW * 0.61f) INVISIBLE else VISIBLE
        if (newMode == Mode.HIDDEN) hideLater() else removeCallbacks(hideRun)
        invalidate()
    }

    private val hideRun = Runnable { if (mode == Mode.HIDDEN) visibility = INVISIBLE }
    private fun hideLater() { removeCallbacks(hideRun); postDelayed(hideRun, 260) }

    private fun neededHeight(hh: Float) = (top + hh + 16.dp).toInt()

    /** Centre for a shape this wide: stays on screen even if you moved the island to one side. */
    private fun centreFor(ww: Float): Float {
        val m = 6.dp
        return if (ww + 2 * m >= screenW) screenW / 2f else cx.coerceIn(ww / 2f + m, screenW - ww / 2f - m)
    }

    private fun rectFor(ww: Float, hh: Float): RectF { val x = centreFor(ww); return RectF(x - ww / 2f, top, x + ww / 2f, top + hh) }

    private fun bubbleRect(): RectF? {
        if (secondary == null) return null
        val l = bubbleLeft(compactW)
        return RectF(l, top, l + baseH, top + baseH)
    }

    /** The second activity's bubble sits right of the island, or left when there's no room. */
    private fun bubbleLeft(islandW: Float): Float {
        val ic = centreFor(islandW)
        val right = ic + islandW / 2f + 6.dp
        return if (right + baseH <= screenW - 4.dp) right else ic - islandW / 2f - 6.dp - baseH
    }

    /** Once the shape has settled: shrink the windows to it. */
    private fun reportBounds() {
        host.islandBoundsChanged(rectFor(w, h), bubbleRect(), neededHeight(h))
        if (mode == Mode.HIDDEN) visibility = INVISIBLE
    }

    // ------------------------------------------------------------------ drawing

    private val seekBar = RectF()
    private var seekDur = 0L

    override fun onDraw(c: Canvas) {
        buttons.clear()
        seekDur = 0L
        if (w <= 0f) return
        val sc = 1f + 0.035f * press
        c.save()
        c.scale(sc, sc, centreFor(w), top + h / 2f)
        val radius = min(h / 2f, 46.dp)
        val sx = centreFor(w)
        shape.set(sx - w / 2f, top, sx + w / 2f, top + h)
        c.drawRoundRect(shape, radius, radius, black)
        if (mode == Mode.EDIT) {
            p.style = Paint.Style.STROKE; p.strokeWidth = 2.dp; p.color = 0xFF0A84FF.toInt()
            c.drawRoundRect(shape, radius, radius, p)
            p.style = Paint.Style.FILL
        }
        // content, clipped to the shape
        clip.reset()
        clip.addRoundRect(shape, radius, radius, Path.Direction.CW)
        c.save()
        c.clipPath(clip)
        val outA = (1f - content * 2.2f).coerceIn(0f, 1f)
        val inA = ((content - 0.3f) / 0.7f).coerceIn(0f, 1f)
        // the old content swells away while the new one grows into place
        if (outA > 0f) {
            c.save()
            val so = 1f + 0.07f * (1f - outA)
            sized(outRect, prevW, prevH)
            c.scale(so, so, shape.centerX(), shape.centerY())
            drawContent(c, outRect, prevMode, prevLive, prevAlert, outA, interactive = false)
            c.restore()
        }
        if (inA > 0f) {
            c.save()
            val si = 0.9f + 0.1f * inA
            sized(inRect, targetW, targetH)
            if (si < 0.999f) c.scale(si, si, shape.centerX(), shape.centerY())
            drawContent(c, inRect, mode, primary, alert, inA, interactive = true)
            c.restore()
        }
        c.restore()
        if (inA > 0f) drawOutline(c, radius, inA)
        // a second activity buds off the island like a drop of ink, then sits beside it
        val second = secondary ?: lastSecondary
        if (bubble > 0.01f && second != null && h < baseH * 1.3f) {
            val by = top + h / 2f
            val ic = centreFor(w)
            val rightSide = bubbleLeft(w) > ic
            val cap = if (rightSide) ic + w / 2f - h / 2f else ic - w / 2f + h / 2f
            val bxEnd = bubbleLeft(w) + baseH / 2f
            val t = bubble.coerceAtLeast(0f)
            val bx = cap + (bxEnd - cap) * t
            val rb = baseH / 2f * (0.55f + 0.45f * t.coerceAtMost(1f))
            goo(c, cap, by, h / 2f, bx, by, rb)
            c.drawCircle(bx, by, rb, black)
            val d = rb * 2f
            val ba = ((t - 0.35f) / 0.65f).coerceIn(0f, 1f)
            val art = second.art
            if (second.kind == Kind.MEDIA) {
                // round artwork fills the bubble; without art, just the note
                if (art != null) { r.set(bx - rb * 0.78f, by - rb * 0.78f, bx + rb * 0.78f, by + rb * 0.78f); rounded(c, art, r, r.width() / 2f, (255 * ba).toInt()) }
                else { r.set(bx - d * 0.24f, by - d * 0.24f, bx + d * 0.24f, by + d * 0.24f); glyph(c, Glyph.NOTE, r, Color.WHITE, ba) }
            } else {
                r.set(bx - d * 0.3f, by - d * 0.3f, bx + d * 0.3f, by + d * 0.3f)
                drawLeading(c, r, second, ba)
            }
        }
        c.restore()
        scheduleTicks()
    }

    private val gooPath = Path()

    /** A box of the given resting size, hanging from the island's top like the shape itself. */
    private fun sized(out: RectF, ww: Float, hh: Float) {
        if (ww <= 0f || hh <= 0f) { out.set(shape); return }
        val x = centreFor(ww)
        out.set(x - ww / 2f, top, x + ww / 2f, top + hh)
    }

    /**
     * The neck between the island's end and a bubble leaving it (metaball): thick while they
     * touch, thinning to nothing as the bubble pulls away.
     */
    private fun goo(c: Canvas, x1: Float, y1: Float, r1: Float, x2: Float, y2: Float, r2: Float) {
        val d = hypot(x2 - x1, y2 - y1)
        val reach = r1 + r2 + baseH * 0.12f
        if (d >= reach || d <= abs(r1 - r2) + 0.5f || r1 <= 0f || r2 <= 0f) return
        val v = if (d < r1 + r2) 0.5f else 0.5f * ((reach - d) / (reach - r1 - r2)).coerceIn(0f, 1f)
        val u1: Float
        val u2: Float
        if (d < r1 + r2) {
            u1 = acos(((r1 * r1 + d * d - r2 * r2) / (2 * r1 * d)).coerceIn(-1f, 1f))
            u2 = acos(((r2 * r2 + d * d - r1 * r1) / (2 * r2 * d)).coerceIn(-1f, 1f))
        } else { u1 = 0f; u2 = 0f }
        val between = atan2(y2 - y1, x2 - x1)
        val spread = acos(((r1 - r2) / d).coerceIn(-1f, 1f))
        val a1 = between + u1 + (spread - u1) * v
        val a2 = between - u1 - (spread - u1) * v
        val a3 = between + PI.toFloat() - u2 - (PI.toFloat() - u2 - spread) * v
        val a4 = between - PI.toFloat() + u2 + (PI.toFloat() - u2 - spread) * v
        val p1x = x1 + r1 * cos(a1); val p1y = y1 + r1 * sin(a1)
        val p2x = x1 + r1 * cos(a2); val p2y = y1 + r1 * sin(a2)
        val p3x = x2 + r2 * cos(a3); val p3y = y2 + r2 * sin(a3)
        val p4x = x2 + r2 * cos(a4); val p4y = y2 + r2 * sin(a4)
        val total = r1 + r2
        val hs = min(v * 2.4f, hypot(p3x - p1x, p3y - p1y) / total) * min(1f, d * 2f / total)
        val h1 = r1 * hs
        val h2 = r2 * hs
        val half = (PI / 2).toFloat()
        gooPath.reset()
        gooPath.moveTo(p1x, p1y)
        gooPath.cubicTo(p1x + h1 * cos(a1 - half), p1y + h1 * sin(a1 - half), p3x + h2 * cos(a3 + half), p3y + h2 * sin(a3 + half), p3x, p3y)
        gooPath.lineTo(p4x, p4y)
        gooPath.cubicTo(p4x + h2 * cos(a4 - half), p4y + h2 * sin(a4 - half), p2x + h1 * cos(a2 + half), p2y + h1 * sin(a2 + half), p2x, p2y)
        gooPath.close()
        c.drawPath(gooPath, black)
    }

    private fun drawContent(c: Canvas, rect: RectF, m: Mode, l: Live?, a: Alert?, alpha: Float, interactive: Boolean) {
        when (m) {
            Mode.COMPACT -> if (l != null) drawCompact(c, rect, l, alpha)
            Mode.EXPANDED -> if (l != null) drawExpanded(c, rect, l, alpha, interactive)
            Mode.ALERT -> if (a != null) drawAlert(c, rect, a, alpha)
            Mode.MESSAGE -> if (a != null) drawMessage(c, rect, a, alpha, interactive)
            Mode.HUB -> drawHub(c, rect, alpha, interactive)
            Mode.EDIT -> {
                text(c, "Drag · tap to finish", rect.centerX(), rect.centerY() + 4.dp, baseH * 0.3f, 600, Color.WHITE, alpha, Paint.Align.CENTER)
            }
            else -> {}
        }
    }

    // ---- compact: something on the left, something on the right, the camera in the middle

    private fun drawCompact(c: Canvas, rect: RectF, l: Live, alpha: Float) {
        val inset = baseH * 0.2f
        val s = baseH - inset * 2
        r.set(rect.left + inset * 1.3f, rect.top + inset, rect.left + inset * 1.3f + s, rect.top + inset + s)
        drawLeading(c, r, l, alpha)
        val right = rect.right - inset * 1.4f
        val cy = rect.centerY()
        val ts = baseH * 0.42f
        val room = right - (rect.centerX() + camGap)
        when (l.kind) {
            Kind.MEDIA -> drawWave(c, right - s * 1.1f, cy, s * 1.1f, s * 0.8f, l.accent, alpha, l.playing)
            Kind.CALL -> text(c, if (l.incoming) "Call" else if (l.showChrono) l.chrono() else "●", right, cy + ts * 0.36f, ts, 600, l.accent, alpha, Paint.Align.RIGHT, maxW = room)
            Kind.TIMER, Kind.RECORDING, Kind.ONGOING -> text(c, if (l.showChrono) l.chrono() else l.text.ifEmpty { l.title }, right, cy + ts * 0.36f, ts, 600, l.accent, alpha, Paint.Align.RIGHT, maxW = room)
            Kind.ALARM -> text(c, "Alarm", right, cy + ts * 0.36f, ts, 600, l.accent, alpha, Paint.Align.RIGHT, maxW = room)
            Kind.NAV -> text(c, l.title, right, cy + ts * 0.36f, ts, 600, l.accent, alpha, Paint.Align.RIGHT, maxW = room)
            Kind.PROGRESS -> drawRing(c, right - s / 2f, cy, s * 0.42f, l, alpha)
            Kind.FLASHLIGHT -> text(c, "On", right, cy + ts * 0.36f, ts, 600, 0xFFFFD60A.toInt(), alpha, Paint.Align.RIGHT, maxW = room)
        }
    }

    /** Left-hand thing for an activity: artwork, app icon or a coloured symbol. */
    private fun drawLeading(c: Canvas, box: RectF, l: Live, alpha: Float) {
        val a = (alpha * 255).toInt()
        when (l.kind) {
            Kind.MEDIA -> {
                val art = l.art
                if (art != null) rounded(c, art, box, box.width() * 0.24f, a) else artTile(c, box, box.width() * 0.24f, alpha)
            }
            Kind.CALL -> glyph(c, Glyph.HANDSET, box, 0xFF30D158.toInt(), alpha)
            Kind.TIMER -> glyph(c, Glyph.TIMER, box, 0xFFFF9F0A.toInt(), alpha)
            Kind.ALARM -> glyph(c, Glyph.ALARM, box, 0xFFFF9F0A.toInt(), alpha)
            Kind.RECORDING -> {
                val pulse = 0.75f + 0.25f * sin(System.currentTimeMillis() / 300.0).toFloat()
                p.color = 0xFFFF453A.toInt(); p.alpha = (a * pulse).toInt()
                c.drawCircle(box.centerX(), box.centerY(), box.width() * 0.3f, p)
            }
            Kind.NAV -> l.art?.let { rounded(c, it, box, box.width() * 0.2f, a) } ?: glyph(c, Glyph.ARROW_UP, box, 0xFF30D158.toInt(), alpha)
            Kind.FLASHLIGHT -> glyph(c, Glyph.FLASHLIGHT, box, 0xFFFFD60A.toInt(), alpha)
            Kind.PROGRESS, Kind.ONGOING -> l.art?.let { appIcon(c, it, box, a) } ?: glyph(c, Glyph.DOWNLOAD, box, l.accent, alpha)
        }
    }

    // ---- expanded (long press, incoming call, ringing alarm)

    private fun drawExpanded(c: Canvas, rect: RectF, l: Live, alpha: Float, interactive: Boolean) {
        val pad = 18.dp
        val a = (alpha * 255).toInt()
        when (l.kind) {
            Kind.MEDIA -> {
                val s = 58.dp
                // a soft glow in the artwork's colour behind everything
                p.shader = android.graphics.RadialGradient(
                    rect.left + pad + s / 2f, rect.top + pad + s / 2f, rect.width() * 0.75f,
                    intArrayOf(dev.mango.os.core.argb(0.34f * alpha, l.accent), dev.mango.os.core.argb(0.1f * alpha, l.accent), 0),
                    floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
                )
                c.drawRect(rect, p)
                p.shader = null
                r.set(rect.left + pad, rect.top + pad, rect.left + pad + s, rect.top + pad + s)
                l.art?.let { rounded(c, it, r, 12.dp, a) } ?: artTile(c, r, 12.dp, alpha)
                val tx = r.right + 14.dp
                val artTop = r.top
                val artBottom = r.bottom
                val maxW = rect.right - pad - 44.dp - tx
                text(c, l.title, tx, artTop + 24.dp, 16.dp, 600, Color.WHITE, alpha, maxW = maxW)
                text(c, l.text, tx, artTop + 46.dp, 15.dp, 400, 0x99FFFFFF.toInt(), alpha, maxW = maxW)
                drawWave(c, rect.right - pad - 30.dp, artTop + 22.dp, 30.dp, 22.dp, l.accent, alpha, l.playing)
                // progress
                val py = artBottom + 26.dp
                val pos = l.musicPosition()
                val bl = rect.left + pad + 44.dp
                val br = rect.right - pad - 50.dp
                text(c, fmt(pos), rect.left + pad, py + 4.dp, 12.dp, 500, 0x99FFFFFF.toInt(), alpha)
                text(c, if (l.duration > 0) "-" + fmt(l.duration - pos) else "", rect.right - pad, py + 4.dp, 12.dp, 500, 0x99FFFFFF.toInt(), alpha, Paint.Align.RIGHT)
                p.color = 0x40FFFFFF; p.alpha = (0x40 * alpha).toInt()
                r.set(bl, py - 2.5f.dp, br, py + 2.5f.dp); c.drawRoundRect(r, 3.dp, 3.dp, p)
                if (l.duration > 0) {
                    p.color = Color.WHITE; p.alpha = a
                    val px = bl + (br - bl) * (pos.toFloat() / l.duration).coerceIn(0f, 1f)
                    r.set(bl, py - 2.5f.dp, px, py + 2.5f.dp)
                    c.drawRoundRect(r, 3.dp, 3.dp, p)
                    c.drawCircle(px, py, 5.dp, p)
                    // tap anywhere on the bar to jump there
                    if (interactive) { seekBar.set(bl - 14.dp, py - 16.dp, br + 14.dp, py + 16.dp); seekDur = l.duration }
                }
                // controls
                val cy = rect.bottom - pad - 18.dp
                val mid = rect.centerX()
                button(c, Glyph.PREV, mid - 74.dp, cy, 30.dp, Color.WHITE, alpha, interactive) { host.media("prev") }
                button(c, if (l.playing) Glyph.PAUSE else Glyph.PLAY, mid, cy, 36.dp, Color.WHITE, alpha, interactive) { host.media(if (l.playing) "pause" else "play") }
                button(c, Glyph.NEXT, mid + 74.dp, cy, 30.dp, Color.WHITE, alpha, interactive) { host.media("next") }
            }
            Kind.CALL -> {
                val s = 50.dp
                val cy = rect.centerY()
                r.set(rect.left + pad, cy - s / 2f, rect.left + pad + s, cy + s / 2f)
                avatar(c, r, l, alpha)
                val tx = r.right + 12.dp
                val btnArea = if (l.incoming) 2 * 56.dp else 56.dp
                val maxW = rect.right - pad - btnArea - tx
                text(c, if (l.incoming) "Incoming call" else if (l.showChrono) l.chrono() else l.text, tx, cy - 5.dp, 13.dp, 500, 0x99FFFFFF.toInt(), alpha, maxW = maxW)
                text(c, l.title, tx, cy + 17.dp, 19.dp, 600, Color.WHITE, alpha, maxW = maxW)
                val decline = l.actions.firstOrNull { it.role == Role.DECLINE } ?: l.actions.firstOrNull { it.role != Role.ACCEPT }
                val accept = l.actions.firstOrNull { it.role == Role.ACCEPT }
                var bx = rect.right - pad - 25.dp
                if (l.incoming && accept != null) {
                    circleButton(c, bx, cy, 25.dp, 0xFF30D158.toInt(), Glyph.HANDSET, alpha, interactive) { host.runAction(accept) }
                    bx -= 60.dp
                }
                if (decline != null) circleButton(c, bx, cy, 25.dp, 0xFFFF453A.toInt(), Glyph.HANDSET_DOWN, alpha, interactive) { host.runAction(decline) }
            }
            Kind.TIMER -> if (l.actions.isNotEmpty()) {
                // iOS: round Pause / ✕ on the left, the countdown big on the right
                val cy = rect.centerY()
                val rad = 25.dp
                var bx = rect.left + pad + rad
                for (act in l.actions.take(2)) {
                    val t = act.title.lowercase()
                    val g = when {
                        act.role == Role.DECLINE || "cancel" in t || "stop" in t || "delete" in t || "dismiss" in t || "anul" in t || "opre" in t -> Glyph.CLOSE
                        "resume" in t || "start" in t || "play" in t || "relu" in t || "porn" in t -> Glyph.PLAY
                        else -> Glyph.PAUSE
                    }
                    val bg = if (g == Glyph.CLOSE) 0xFF3A3A3C.toInt() else 0xFF4D3000.toInt()
                    val fg = if (g == Glyph.CLOSE) Color.WHITE else 0xFFFF9F0A.toInt()
                    p.color = bg; p.alpha = (255 * alpha).toInt()
                    c.drawCircle(bx, cy, rad, p)
                    r.set(bx - rad * 0.5f, cy - rad * 0.5f, bx + rad * 0.5f, cy + rad * 0.5f)
                    glyph(c, g, r, fg, alpha)
                    if (interactive) buttons.add(RectF(bx - rad, cy - rad, bx + rad, cy + rad) to { host.runAction(act) })
                    bx += rad * 2 + 12.dp
                }
                text(c, l.title, rect.right - pad, cy - 14.dp, 14.dp, 600, 0xFFFF9F0A.toInt(), alpha, Paint.Align.RIGHT)
                text(c, if (l.showChrono) l.chrono() else l.text, rect.right - pad, cy + 24.dp, if (l.showChrono) 40.dp else 22.dp, 300, 0xFFFF9F0A.toInt(), alpha, Paint.Align.RIGHT, maxW = rect.width() / 2f)
            } else drawGeneric(c, rect, l, alpha, interactive)
            else -> drawGeneric(c, rect, l, alpha, interactive)
        }
    }

    private fun drawGeneric(c: Canvas, rect: RectF, l: Live, alpha: Float, interactive: Boolean) {
        val pad = 18.dp
        val a = (alpha * 255).toInt()
        run {
            run {
                val s = 46.dp
                val cy = rect.top + pad + s / 2f
                r.set(rect.left + pad, cy - s / 2f, rect.left + pad + s, cy + s / 2f)
                if (l.kind == Kind.PROGRESS || l.kind == Kind.ONGOING) l.art?.let { appIcon(c, it, r, a) } ?: drawLeading(c, r, l, alpha)
                else drawLeading(c, r, l, alpha)
                val tx = r.right + 14.dp
                val big = when (l.kind) {
                    Kind.TIMER, Kind.RECORDING, Kind.ONGOING, Kind.ALARM -> if (l.showChrono) l.chrono() else ""
                    Kind.PROGRESS -> if (l.progressMax > 0) "${(100f * l.progress / l.progressMax).toInt()}%" else ""
                    else -> ""
                }
                val maxW = rect.right - pad - tx - (if (big.isNotEmpty()) 110.dp else 0f)
                if (l.kind == Kind.NAV) {
                    text(c, l.title, tx, cy + 2.dp, 26.dp, 700, Color.WHITE, alpha, maxW = rect.right - pad - tx)
                    text(c, l.text, tx, cy + 26.dp, 15.dp, 400, 0x99FFFFFF.toInt(), alpha, maxW = rect.right - pad - tx)
                } else {
                    text(c, l.title, tx, cy - 2.dp, 17.dp, 600, Color.WHITE, alpha, maxW = maxW)
                    text(c, l.text, tx, cy + 19.dp, 14.dp, 400, 0x99FFFFFF.toInt(), alpha, maxW = maxW)
                    if (big.isNotEmpty()) text(c, big, rect.right - pad, cy + 12.dp, 32.dp, 300, l.accent, alpha, Paint.Align.RIGHT)
                }
                if (l.kind == Kind.PROGRESS && l.progressMax > 0) {
                    val py = r.bottom + 14.dp
                    p.color = 0x40FFFFFF; p.alpha = (0x40 * alpha).toInt()
                    r.set(rect.left + pad, py, rect.right - pad, py + 5.dp); c.drawRoundRect(r, 3.dp, 3.dp, p)
                    p.color = l.accent; p.alpha = a
                    r.set(rect.left + pad, py, rect.left + pad + (rect.width() - 2 * pad) * (l.progress.toFloat() / l.progressMax).coerceIn(0f, 1f), py + 5.dp)
                    c.drawRoundRect(r, 3.dp, 3.dp, p)
                }
                actionRow(c, rect, l.actions, l.accent, alpha, interactive)
            }
        }
    }

    // ---- alerts: Silent / Charging / Focus … and messages

    /** Half the camera hole plus a margin: text never runs under the camera. */
    private val camGap get() = baseH * 0.42f

    /** The words on the right of an alert. */
    private fun alertLabel(a: Alert): String = when (a.kind) {
        AlertKind.SILENT -> "Silent"
        AlertKind.VIBRATE -> "Vibrate"
        AlertKind.RING -> "Ring"
        AlertKind.FOCUS_ON -> "Do Not Disturb"
        AlertKind.FOCUS_OFF -> "Focus Off"
        AlertKind.LOW_POWER_ON -> "Power Saving"
        AlertKind.LOW_POWER_OFF -> "Power Saving Off"
        AlertKind.AIRPLANE_ON -> "Airplane Mode"
        AlertKind.AIRPLANE_OFF -> "Airplane Off"
        AlertKind.CHARGING -> "Charging"
        AlertKind.LOW_BATTERY -> "${a.level}%"
        AlertKind.HEADPHONES -> a.title.ifEmpty { "Connected" }
        AlertKind.DEMO -> a.title
        else -> ""
    }

    /** Alerts grow just enough to fit their words on one side of the camera (like iOS). */
    private fun alertW(a: Alert): Float {
        if (a.kind == AlertKind.UNLOCK) return baseW
        tp.textSize = baseH * 0.4f
        tp.typeface = Ui.font(600)
        val textW = tp.measureText(alertLabel(a))
        val half = camGap + baseH * 0.32f + textW + 6.dp
        return max(compactW * 1.04f, 2 * half).coerceAtMost(screenW - 16.dp)
    }

    private fun drawAlert(c: Canvas, rect: RectF, a: Alert, alpha: Float) {
        val inset = baseH * 0.2f
        val s = baseH - inset * 2
        r.set(rect.left + inset * 1.4f, rect.top + inset, rect.left + inset * 1.4f + s, rect.top + inset + s)
        val right = rect.right - inset * 1.6f
        val cy = rect.centerY()
        val ts = baseH * 0.4f
        val room = right - (rect.centerX() + camGap)
        fun label(col: Int) = text(c, alertLabel(a), right, cy + ts * 0.36f, ts, 600, col, alpha, Paint.Align.RIGHT, maxW = room)
        when (a.kind) {
            AlertKind.SILENT -> { glyph(c, Glyph.BELL_SLASH, r, 0xFFFF453A.toInt(), alpha); label(0xFFFF453A.toInt()) }
            AlertKind.VIBRATE -> { glyph(c, Glyph.VIBRATE, r, Color.WHITE, alpha); label(Color.WHITE) }
            AlertKind.RING -> { glyph(c, Glyph.BELL, r, Color.WHITE, alpha); label(Color.WHITE) }
            AlertKind.FOCUS_ON, AlertKind.FOCUS_OFF -> {
                glyph(c, Glyph.MOON, r, 0xFF5E5CE6.toInt(), alpha)
                label(if (a.kind == AlertKind.FOCUS_ON) 0xFF8E8CFF.toInt() else 0x99FFFFFF.toInt())
            }
            AlertKind.LOW_POWER_ON, AlertKind.LOW_POWER_OFF -> {
                battery(c, r, a.level, 0xFFFFD60A.toInt(), alpha)
                label(0xFFFFD60A.toInt())
            }
            AlertKind.AIRPLANE_ON, AlertKind.AIRPLANE_OFF -> {
                glyph(c, Glyph.AIRPLANE, r, 0xFFFF9F0A.toInt(), alpha)
                label(0xFFFF9F0A.toInt())
            }
            AlertKind.CHARGING -> {
                text(c, "Charging", r.left, cy + ts * 0.36f, ts, 600, Color.WHITE, alpha)
                val bw = baseH * 0.95f
                r.set(right - bw, cy - baseH * 0.22f, right - 4.dp, cy + baseH * 0.22f)
                battery(c, r, a.level, 0xFF30D158.toInt(), alpha, horizontal = true)
                text(c, "${a.level}%", r.left - 6.dp, cy + ts * 0.36f, ts, 600, 0xFF30D158.toInt(), alpha, Paint.Align.RIGHT)
            }
            AlertKind.LOW_BATTERY -> { battery(c, r, a.level, 0xFFFF453A.toInt(), alpha); label(0xFFFF453A.toInt()) }
            AlertKind.HEADPHONES -> { glyph(c, Glyph.HEADPHONES, r, Color.WHITE, alpha); label(Color.WHITE) }
            AlertKind.UNLOCK -> {
                // padlock opening, like Face ID
                val t = (content * 1.6f).coerceIn(0f, 1f)
                glyph(c, if (t > 0.55f) Glyph.LOCK_OPEN else Glyph.LOCK, r, Color.WHITE, alpha)
            }
            AlertKind.DEMO -> { glyph(c, Glyph.LOGO, r, Color.WHITE, alpha); label(Color.WHITE) }
            AlertKind.MESSAGE -> {}
        }
    }

    private val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private var layoutText: String? = null
    private var layoutW = 0
    private var layout: android.text.StaticLayout? = null

    /** Kept between frames: only rebuilt when the message or width changes. */
    private fun messageLayout(text: String, w: Int): android.text.StaticLayout {
        layout?.let { if (text == layoutText && w == layoutW && it.paint.textSize == 14.5f.dp) return it }
        bodyPaint.textSize = 14.5f.dp
        bodyPaint.typeface = Ui.font(400)
        bodyPaint.color = Color.WHITE
        val l = android.text.StaticLayout.Builder.obtain(text, 0, text.length, bodyPaint, w)
            .setMaxLines(2)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setLineSpacing(1.dp, 1f)
            .setIncludePad(false)
            .build()
        layout = l; layoutText = text; layoutW = w
        return l
    }

    private fun drawMessage(c: Canvas, rect: RectF, a: Alert, alpha: Float, interactive: Boolean) {
        val pad = 16.dp
        val s = 44.dp
        val top0 = rect.top + pad
        r.set(rect.left + pad, top0, rect.left + pad + s, top0 + s)
        a.icon?.let { appIcon(c, it, r, (alpha * 255).toInt()) } ?: glyph(c, Glyph.BUBBLE, r, 0xFF30D158.toInt(), alpha)
        val tx = r.right + 12.dp
        val maxW = rect.right - pad - tx - 36.dp
        text(c, a.title, tx, top0 + 17.dp, 16.dp, 600, Color.WHITE, alpha, maxW = maxW)
        text(c, "now", rect.right - pad, top0 + 15.dp, 12.dp, 500, 0x80FFFFFF.toInt(), alpha, Paint.Align.RIGHT)
        // up to two lines of the message, wrapped at words
        val lineW = (rect.right - pad - tx).toInt().coerceAtLeast(1)
        val layout = messageLayout(a.text, lineW)
        bodyPaint.alpha = (0xCC * alpha).toInt()
        c.save()
        c.translate(tx, top0 + 24.dp)
        layout.draw(c)
        c.restore()
        actionRow(c, rect, a.actions, 0xFF0A84FF.toInt(), alpha, interactive)
    }

    private fun actionRow(c: Canvas, rect: RectF, acts: List<Act>, accent: Int, alpha: Float, interactive: Boolean) {
        if (acts.isEmpty()) return
        val pad = 16.dp
        val gap = 10.dp
        val n = min(acts.size, 3)
        val bw = (rect.width() - 2 * pad - gap * (n - 1)) / n
        val bh = 38.dp
        val y = rect.bottom - pad - bh
        for (i in 0 until n) {
            val act = acts[i]
            val x = rect.left + pad + i * (bw + gap)
            val col = when (act.role) { Role.ACCEPT -> 0xFF30D158.toInt(); Role.DECLINE -> 0xFFFF453A.toInt(); else -> 0x33FFFFFF }
            p.color = col
            p.alpha = ((if (act.role == Role.NEUTRAL) 0x33 else 0xFF) * alpha).toInt()
            val br = RectF(x, y, x + bw, y + bh)
            c.drawRoundRect(br, bh / 2f, bh / 2f, p)
            text(c, act.title, br.centerX(), br.centerY() + 5.dp, 14.dp, 600, Color.WHITE, alpha, Paint.Align.CENTER, maxW = bw - 12.dp)
            if (interactive) buttons.add(br to { host.runAction(act) })
        }
    }

    // ---- Island Hub

    private fun drawHub(c: Canvas, rect: RectF, alpha: Float, interactive: Boolean) {
        val pad = 20.dp
        val cal = java.util.Calendar.getInstance()
        val is24 = android.text.format.DateFormat.is24HourFormat(context)
        val time = android.text.format.DateFormat.format(if (is24) "HH:mm" else "h:mm", cal).toString()
        val white = dev.mango.os.core.argb(alpha, Color.WHITE)
        val pitch = 5.2f.dp
        dev.mango.os.gfx.DotMatrix.draw(c, time, rect.left + pad, rect.top + pad + 2.dp, pitch, white, 0.82f)
        val date = android.text.format.DateFormat.format("EEE d MMM", cal).toString().uppercase(java.util.Locale.getDefault())
        text(c, date, rect.left + pad, rect.top + pad + 7 * pitch + 24.dp, 13.dp, 600, 0x99FFFFFF.toInt(), alpha)
        // battery as a ring of dots
        val bm = context.getSystemService(android.os.BatteryManager::class.java)
        val level = try { bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) } catch (e: Exception) { 0 }
        val charging = try { bm.isCharging } catch (e: Exception) { false }
        val ringCol = if (charging) 0xFF30D158.toInt() else if (level <= 20) 0xFFFF453A.toInt() else Color.WHITE
        val rcx = rect.right - pad - 30.dp
        val rcy = rect.top + pad + 30.dp
        dev.mango.os.gfx.DotMatrix.ring(c, rcx, rcy, 27.dp, 30, level / 100f, 2.1f.dp, dev.mango.os.core.argb(alpha, ringCol), dev.mango.os.core.argb(0.22f * alpha, Color.WHITE))
        text(c, "$level", rcx, rcy + 6.dp, 17.dp, 700, Color.WHITE, alpha, Paint.Align.CENTER)
        // quick actions
        val am = context.getSystemService(android.media.AudioManager::class.java)
        val vibrate = am?.ringerMode != android.media.AudioManager.RINGER_MODE_NORMAL
        val torch = IslandHub.live("torch") != null
        val acts = listOf(
            Triple("torch", Glyph.FLASHLIGHT, if (torch) "On" else "Torch"),
            Triple("ringer", if (vibrate) Glyph.VIBRATE else Glyph.BELL, if (vibrate) "Vibrate" else "Ring"),
            Triple("camera", Glyph.CAMERA, "Camera"),
            Triple("shot", Glyph.SCREENSHOT, "Capture"),
            Triple("lock", Glyph.LOCK, "Lock")
        )
        val rad = 23.dp
        val cy = rect.bottom - pad - 14.dp - rad
        val step = (rect.width() - 2 * pad) / acts.size
        for ((i, act) in acts.withIndex()) {
            val bx = rect.left + pad + step * (i + 0.5f)
            val on = (act.first == "torch" && torch) || (act.first == "ringer" && vibrate)
            p.color = if (on) (if (act.first == "torch") 0xFFFFD60A.toInt() else 0xFF5E5CE6.toInt()) else 0xFF2C2C2E.toInt()
            p.alpha = (255 * alpha).toInt()
            c.drawCircle(bx, cy, rad, p)
            r.set(bx - rad * 0.48f, cy - rad * 0.48f, bx + rad * 0.48f, cy + rad * 0.48f)
            glyph(c, act.second, r, if (on && act.first == "torch") Color.BLACK else Color.WHITE, alpha)
            text(c, act.third, bx, cy + rad + 15.dp, 11.dp, 600, 0x99FFFFFF.toInt(), alpha, Paint.Align.CENTER)
            if (interactive) buttons.add(RectF(bx - rad - 4.dp, cy - rad - 4.dp, bx + rad + 4.dp, cy + rad + 4.dp) to {
                host.hub(act.first)
                removeCallbacks(hubTimeout); postDelayed(hubTimeout, 8000)
                postDelayed({ invalidate() }, 300)
            })
        }
    }

    // ---- progress around the edge, Nothing Glyph style: a dotted line that lights up clockwise

    private val outline = Path()
    private val outlineMeasure = android.graphics.PathMeasure()
    private val dots = android.graphics.DashPathEffect(floatArrayOf(0.01f, 4.2f.dp), 0f)
    private val lit = Path()

    private fun drawOutline(c: Canvas, radius: Float, alpha: Float) {
        if (!dev.mango.os.core.Prefs.islandRing) return
        val (frac, col) = when {
            mode == Mode.ALERT && alert?.kind == AlertKind.CHARGING -> (alert!!.level / 100f) to 0xFF30D158.toInt()
            mode == Mode.COMPACT -> {
                val l = primary ?: return
                when {
                    l.kind == Kind.PROGRESS && l.progressMax > 0 -> (l.progress.toFloat() / l.progressMax) to l.accent
                    l.kind == Kind.MEDIA && l.duration > 0 -> (l.musicPosition().toFloat() / l.duration) to l.accent
                    else -> return
                }
            }
            else -> return
        }
        // a stadium path starting at the top centre, clockwise, just inside the edge
        val inset = 1.6f.dp
        val l = shape.left + inset
        val t = shape.top + inset
        val rr = shape.right - inset
        val b = shape.bottom - inset
        val rad = (radius - inset).coerceAtLeast(0f)
        outline.reset()
        outline.moveTo(shape.centerX(), t)
        outline.lineTo(rr - rad, t)
        outline.arcTo(rr - 2 * rad, t, rr, t + 2 * rad, -90f, 90f, false)
        outline.lineTo(rr, b - rad)
        outline.arcTo(rr - 2 * rad, b - 2 * rad, rr, b, 0f, 90f, false)
        outline.lineTo(l + rad, b)
        outline.arcTo(l, b - 2 * rad, l + 2 * rad, b, 90f, 90f, false)
        outline.lineTo(l, t + rad)
        outline.arcTo(l, t, l + 2 * rad, t + 2 * rad, 180f, 90f, false)
        outline.close()
        outlineMeasure.setPath(outline, false)
        val len = outlineMeasure.length
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        p.strokeWidth = 2.2f.dp
        p.pathEffect = dots
        p.color = 0x33FFFFFF; p.alpha = (0x33 * alpha).toInt()
        c.drawPath(outline, p)
        lit.reset()
        outlineMeasure.getSegment(0f, len * frac.coerceIn(0f, 1f), lit, true)
        p.color = col; p.alpha = (255 * alpha).toInt()
        c.drawPath(lit, p)
        p.pathEffect = null
        p.style = Paint.Style.FILL
    }

    // ------------------------------------------------------------------ drawing helpers

    private fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, weight: Int, color: Int, alpha: Float, align: Paint.Align = Paint.Align.LEFT, maxW: Float = 0f) {
        if (s.isEmpty()) return
        tp.textSize = size
        tp.typeface = Ui.font(weight)
        tp.color = color
        tp.alpha = (Color.alpha(color) * alpha).toInt()
        tp.textAlign = align
        tp.fontFeatureSettings = "tnum"
        val t: CharSequence = if (maxW > 0f) TextUtils.ellipsize(s, tp, maxW, TextUtils.TruncateAt.END) else s
        c.drawText(t, 0, t.length, x, y, tp)
    }

    /** No cover art: a dark tile with a grey note, as Apple Music shows it. */
    private fun artTile(c: Canvas, box: RectF, radius: Float, alpha: Float) {
        p.color = 0xFF2C2C2E.toInt(); p.alpha = (255 * alpha).toInt()
        c.drawRoundRect(box, radius, radius, p)
        val k = box.width() * 0.26f
        val inner = RectF(box.left + k, box.top + k, box.right - k, box.bottom - k)
        glyph(c, Glyph.NOTE, inner, 0xFF8E8E93.toInt(), alpha)
    }

    private fun glyph(c: Canvas, g: Glyph, box: RectF, color: Int, alpha: Float) {
        val col = Color.argb((Color.alpha(color) * alpha).toInt(), Color.red(color), Color.green(color), Color.blue(color))
        Glyphs.draw(c, g, box.centerX(), box.centerY(), box.width() * 0.92f, col, 2.2f)
    }

    private val shaderM = Matrix()
    private fun rounded(c: Canvas, b: Bitmap, box: RectF, radius: Float, a: Int) {
        val sh = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val s = max(box.width() / b.width, box.height() / b.height)
        shaderM.setScale(s, s)
        shaderM.postTranslate(box.left + (box.width() - b.width * s) / 2f, box.top + (box.height() - b.height * s) / 2f)
        sh.setLocalMatrix(shaderM)
        bp.shader = sh
        bp.alpha = a
        c.drawRoundRect(box, radius, radius, bp)
        bp.shader = null
    }

    private fun appIcon(c: Canvas, b: Bitmap, box: RectF, a: Int) {
        Squircle.into(sq, box.left, box.top, box.width())
        val sh = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        shaderM.setScale(box.width() / b.width, box.height() / b.height)
        shaderM.postTranslate(box.left, box.top)
        sh.setLocalMatrix(shaderM)
        bp.shader = sh
        bp.alpha = a
        c.drawPath(sq, bp)
        bp.shader = null
    }

    private fun avatar(c: Canvas, box: RectF, l: Live, alpha: Float) {
        val art = l.art
        if (art != null) {
            rounded(c, art, box, box.width() / 2f, (alpha * 255).toInt())
        } else {
            p.color = 0xFF636366.toInt(); p.alpha = (255 * alpha).toInt()
            c.drawCircle(box.centerX(), box.centerY(), box.width() / 2f, p)
            text(c, l.title.take(1).uppercase(), box.centerX(), box.centerY() + 8.dp, 22.dp, 600, Color.WHITE, alpha, Paint.Align.CENTER)
        }
    }

    private fun button(c: Canvas, g: Glyph, x: Float, y: Float, size: Float, color: Int, alpha: Float, interactive: Boolean, run: () -> Unit) {
        r.set(x - size / 2f, y - size / 2f, x + size / 2f, y + size / 2f)
        glyph(c, g, r, color, alpha)
        if (interactive) buttons.add(RectF(x - size, y - size, x + size, y + size) to run)
    }

    private fun circleButton(c: Canvas, x: Float, y: Float, radius: Float, color: Int, g: Glyph, alpha: Float, interactive: Boolean, run: () -> Unit) {
        p.color = color; p.alpha = (255 * alpha).toInt()
        c.drawCircle(x, y, radius, p)
        r.set(x - radius * 0.55f, y - radius * 0.55f, x + radius * 0.55f, y + radius * 0.55f)
        glyph(c, g, r, Color.WHITE, alpha)
        if (interactive) buttons.add(RectF(x - radius, y - radius, x + radius, y + radius) to run)
    }

    private fun battery(c: Canvas, box: RectF, level: Int, color: Int, alpha: Float, horizontal: Boolean = false) {
        val b = if (horizontal) RectF(box) else RectF(box.left, box.top + box.height() * 0.28f, box.right - box.width() * 0.08f, box.bottom - box.height() * 0.28f)
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.5f.dp
        p.color = 0x80FFFFFF.toInt(); p.alpha = (0x80 * alpha).toInt()
        c.drawRoundRect(b, b.height() * 0.3f, b.height() * 0.3f, p)
        p.style = Paint.Style.FILL
        val inner = RectF(b.left + 2.5f.dp, b.top + 2.5f.dp, b.left + 2.5f.dp + (b.width() - 5.dp) * (level.coerceIn(0, 100) / 100f), b.bottom - 2.5f.dp)
        p.color = color; p.alpha = (255 * alpha).toInt()
        c.drawRoundRect(inner, inner.height() * 0.25f, inner.height() * 0.25f, p)
        val nub = RectF(b.right + 1.dp, b.centerY() - b.height() * 0.18f, b.right + 3.dp, b.centerY() + b.height() * 0.18f)
        p.color = 0x80FFFFFF.toInt(); p.alpha = (0x80 * alpha).toInt()
        c.drawRoundRect(nub, 1.dp, 1.dp, p)
    }

    private fun drawRing(c: Canvas, x: Float, y: Float, radius: Float, l: Live, alpha: Float) {
        p.style = Paint.Style.STROKE; p.strokeWidth = 3.dp; p.strokeCap = Paint.Cap.ROUND
        p.color = 0x40FFFFFF; p.alpha = (0x40 * alpha).toInt()
        c.drawCircle(x, y, radius, p)
        p.color = l.accent; p.alpha = (255 * alpha).toInt()
        r.set(x - radius, y - radius, x + radius, y + radius)
        val sweep = if (l.progressMax > 0) 360f * l.progress / l.progressMax else ((System.currentTimeMillis() / 4) % 360).toFloat()
        val start = if (l.progressMax > 0) -90f else sweep
        c.drawArc(r, start, if (l.progressMax > 0) sweep else 90f, false, p)
        p.style = Paint.Style.FILL
    }

    /** The music waveform: bars that dance while playing, in the artwork's colour. */
    private fun drawWave(c: Canvas, left: Float, cy: Float, width: Float, height: Float, color: Int, alpha: Float, playing: Boolean) {
        val n = 6
        val gap = width / (n * 2 - 1)
        val t = System.currentTimeMillis() / 1000.0
        p.color = color
        p.alpha = (255 * alpha).toInt()
        for (i in 0 until n) {
            val amp = if (playing) (0.25f + 0.75f * abs(sin(t * (5.1 + i * 1.7) + i * 1.3) * sin(t * (2.3 + i * 0.9)))).toFloat() else 0.18f
            val bh = max(gap, height * amp)
            val x = left + i * gap * 2
            r.set(x, cy - bh / 2f, x + gap, cy + bh / 2f)
            c.drawRoundRect(r, gap / 2f, gap / 2f, p)
        }
    }

    private fun fmt(ms: Long): String {
        val t = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(t / 60, t % 60)
    }

    // ------------------------------------------------------------------ ticking (only while needed)

    private val fastTick = Runnable { invalidate() }
    private val secondTick = Runnable { invalidate() }

    private fun scheduleTicks() {
        removeCallbacks(fastTick)
        removeCallbacks(secondTick)
        if (visibility != VISIBLE || mode == Mode.HIDDEN) return
        val ls = listOfNotNull(primary, secondary)
        val anim = ls.any { (it.kind == Kind.MEDIA && it.playing) || it.kind == Kind.RECORDING || (it.kind == Kind.PROGRESS && it.progressMax <= 0) }
        val clock = ls.any { it.showChrono || it.kind == Kind.TIMER } || (mode == Mode.EXPANDED && primary?.kind == Kind.MEDIA) ||
            mode == Mode.HUB || (mode == Mode.COMPACT && primary?.kind == Kind.MEDIA && dev.mango.os.core.Prefs.islandRing)
        if (anim && mode != Mode.IDLE) postDelayed(fastTick, 40) else if (clock) postDelayed(secondTick, 1000 - System.currentTimeMillis() % 1000 + 5)
    }

    // ------------------------------------------------------------------ touch (from the touch window)

    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var longDone = false
    private val long = Runnable {
        // only counts as a long press where it does something, so a slow tap on a button still works
        when (mode) {
            Mode.COMPACT -> primary?.let { longDone = true; Ui.thud(this); expand(it.id) }
            Mode.MESSAGE -> { longDone = true; IslandHub.holdAlert(); Ui.thud(this) }
            Mode.IDLE -> if (dev.mango.os.core.Prefs.islandHub) { longDone = true; Ui.thud(this); openHub() }
            else -> {}
        }
    }

    /** [x]/[y] in screen pixels. */
    fun touch(ev: MotionEvent, x: Float, y: Float): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_OUTSIDE -> {
                if (isExpanded) collapse()
                return false
            }
            MotionEvent.ACTION_DOWN -> {
                downX = x; downY = y; moved = false; longDone = false
                if (hubOpen) { removeCallbacks(hubTimeout); postDelayed(hubTimeout, 8000) }
                pressS.animateTo(1f)
                if (editing) host.editStart() else postDelayed(long, 420)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = x - downX
                val dy = y - downY
                if (!moved && hypot(dx, dy) > 8.dp) { moved = true; removeCallbacks(long); pressS.animateTo(0f) }
                if (editing && moved) host.editMoved(dx, dy)
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(long)
                pressS.animateTo(0f)
                val dx = x - downX
                if (editing) {
                    if (moved) host.editMoved(dx, y - downY) else host.editDone()
                    return true
                }
                if (longDone) { if (mode == Mode.MESSAGE) IslandHub.releaseAlert(5000); return true }
                if (moved) {
                    // swipe sideways: with two activities, switch to the other; with one, tuck it away (iOS "minimise")
                    if (abs(dx) > 30.dp && mode == Mode.COMPACT) {
                        if (secondary != null) { Ui.tick(this); IslandHub.cycle() } else primary?.let { IslandHub.snooze(it.id) }
                    }
                    // the resting island sits where the status bar is: pulling down on it still opens notifications
                    if (y - downY > 16.dp && mode == Mode.IDLE) host.hub("shade")
                    if (abs(dx) > 30.dp && (mode == Mode.ALERT || mode == Mode.MESSAGE)) IslandHub.dismissAlert()
                    if (y - downY < -24.dp && isExpanded) collapse()
                    // pull down on a compact activity: open it up (like a long press)
                    if (y - downY > 24.dp && abs(dx) < 30.dp && mode == Mode.COMPACT) primary?.let { Ui.thud(this); expand(it.id) }
                    return true
                }
                tap(x, y)
            }
            MotionEvent.ACTION_CANCEL -> { removeCallbacks(long); pressS.animateTo(0f) }
        }
        return true
    }

    private fun tap(x: Float, y: Float) {
        // bubble (second activity)
        secondary?.let { s ->
            val b = bubbleRect()
            if (b != null && b.contains(x, y)) { host.open(s, null); return }
        }
        for ((rect, run) in buttons) if (rect.contains(x, y)) { Ui.tick(this); run(); return }
        if (mode == Mode.EXPANDED && seekDur > 0 && seekBar.contains(x, y)) {
            val f = ((x - seekBar.left - 14.dp) / (seekBar.width() - 28.dp)).coerceIn(0f, 1f)
            Ui.tick(this)
            host.media("seek:" + (f * seekDur).toLong())
            return
        }
        when (mode) {
            Mode.COMPACT, Mode.EXPANDED -> { host.open(primary, null); collapse() }
            Mode.MESSAGE -> { host.open(null, alert); IslandHub.dismissAlert() }
            Mode.ALERT -> IslandHub.dismissAlert()
            Mode.IDLE -> { pressS.animateTo(1f); postDelayed({ pressS.animateTo(0f) }, 120) }
            Mode.HUB -> {}
            else -> {}
        }
    }
}
