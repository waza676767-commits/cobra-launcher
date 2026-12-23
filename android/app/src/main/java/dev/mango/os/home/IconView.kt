package dev.mango.os.home

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import dev.mango.os.core.Prefs
import dev.mango.os.core.Spring
import dev.mango.os.core.Theme
import dev.mango.os.core.Ui
import dev.mango.os.core.dp
import dev.mango.os.data.AppItem
import dev.mango.os.data.AppRepository
import dev.mango.os.data.FolderItem
import dev.mango.os.data.Item
import dev.mango.os.gfx.Backdrop
import dev.mango.os.gfx.GlassPainter
import dev.mango.os.gfx.LiquidPress
import dev.mango.os.gfx.Glyph
import dev.mango.os.gfx.Glyphs
import dev.mango.os.gfx.IconFactory
import dev.mango.os.gfx.Squircle
import kotlin.math.abs
import kotlin.math.hypot

/** Views that draw glass need a redraw when they move over the wallpaper (page scroll). */
interface HasGlass

/** Views that show the jiggle / minus badge in edit mode. */
interface Editable {
    var editMode: Boolean
    val item: Item?
    fun refreshContent() {}
}

/** Tap / long-press detection shared by icons and widgets. */
class ItemTouch(private val v: View, private val home: HomeActivity, private val onPress: (Boolean) -> Unit) {
    private var downX = 0f
    private var downY = 0f
    var rawX = 0f; private set
    var rawY = 0f; private set
    var longPressed = false; private set
    private var active = false
    private val slop = ViewConfiguration.get(v.context).scaledTouchSlop
    private val pressDelay = Runnable { if (active) onPress(true) }
    private val long = Runnable {
        if (active) {
            longPressed = true
            home.onItemLongPress(v, rawX, rawY)
        }
    }

    fun handle(ev: MotionEvent, onTap: (Float, Float) -> Unit): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                active = true
                longPressed = false
                downX = ev.x; downY = ev.y
                rawX = ev.rawX; rawY = ev.rawY
                onPress(true)
                v.postDelayed(long, if (home.editMode) 160L else 420L)
            }
            MotionEvent.ACTION_MOVE -> {
                if (active && !longPressed && (abs(ev.x - downX) > slop || abs(ev.y - downY) > slop)) {
                    cancel()
                }
            }
            MotionEvent.ACTION_UP -> {
                val tap = active && !longPressed
                cancel()
                if (tap) {
                    onPress(true)
                    v.postDelayed({ onPress(false) }, 90)
                    onTap(ev.x, ev.y)
                }
            }
            MotionEvent.ACTION_CANCEL -> cancel()
        }
        return true
    }

    private fun cancel() {
        v.removeCallbacks(long)
        v.removeCallbacks(pressDelay)
        onPress(false)
        active = false
    }
}

/** An app (or folder) icon with its label, badge and edit-mode minus button. */
open class IconView(val home: HomeActivity) : View(home), HasGlass, Editable {
    override var item: Item? = null
    var key: String? = null
        private set
    var label: CharSequence = ""
    var icon: Bitmap? = null
    var inDock = false
    /** Inside an open folder or search results (labels use the theme text colour). */
    var onPanel = false
    var showLabel = true
    var badge = 0
    var canRemove = true

    init {
        // so TalkBack offers "double-tap to open" and "double-tap and hold" (see performClick)
        isClickable = true
        isLongClickable = true
    }
    override var editMode = false
        set(v) { field = v; invalidate() }
    /** 0..1 while a dragged icon hovers to make a folder. */
    var folderHover = 0f
        set(v) { field = v; invalidate() }
    private val hoverSpring = Spring(520f, 0.8f, 0.002f).apply { onUpdate = { folderHover = it } }

    protected val glass = GlassPainter()
    protected val path = Path()
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Ui.font(400)
    }
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val badgeText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Ui.font(600)
        color = Color.WHITE
    }
    private val dst = RectF()
    private var shown: CharSequence = ""
    private var shownFor: CharSequence? = null
    private var shownWidth = 0

    // pressed icons sink a little, light up under the finger and wobble back when released
    private val liquid = LiquidPress(this, swell = -0.08f, lens = false)
    private var touchX = 0f
    private var touchY = 0f
    private val touch = ItemTouch(this, home) { down -> if (down) liquid.down(touchX, touchY) else liquid.up() }

    fun bindApp(app: AppItem) {
        item = app
        if (key != app.key) icon = null
        key = app.key
        refreshContent()
    }

    override fun refreshContent() {
        val k = key ?: return
        label = AppRepository[k]?.label ?: ""
        loadIcon()
        updateBadge()
        invalidate()
    }

    /** What TalkBack reads: the name, and the badge count if there is one. */
    protected open fun describe() {
        contentDescription = if (badge > 0) "$label, $badge new" else label
    }

    // TalkBack: double-tap opens the app (or folder), double-tap-and-hold shows its menu.
    // Fingers never come through here: touches are handled in onTouchEvent.
    override fun performClick(): Boolean {
        super.performClick()
        if (!editMode || item is FolderItem) home.onItemClick(this)
        return true
    }

    override fun performLongClick(): Boolean {
        if (home.editMode) return false
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        home.onItemLongPress(this, loc[0] + width / 2f, loc[1] + height / 2f)
        return true
    }

    fun loadIcon() {
        val k = key ?: return
        val got = IconFactory.get(k) { b -> if (key == k) { icon = b; invalidate() } }
        if (got != null) icon = got
    }

    fun updateBadge() {
        val k = key ?: return
        val pkg = AppRepository[k]?.pkg
        badge = if (pkg == null || Prefs.badges == "off") 0 else home.badgeFor(pkg)
        describe()
    }

    fun setFolderHover(on: Boolean) = hoverSpring.animateTo(if (on) 1f else 0f)

    val iconSize: Int get() = home.geo.iconSize
    var iconTopOverride = -1f

    fun iconLeft(): Float = (width - iconSize) / 2f
    fun iconTop(): Float = when {
        iconTopOverride >= 0f -> iconTopOverride
        inDock -> (height - iconSize) / 2f
        else -> home.geo.iconTop
    }

    override fun onDraw(c: Canvas) {
        val s = iconSize.toFloat()
        val l = iconLeft()
        val t = iconTop()
        if (folderHover > 0.01f) {
            val grow = s * 0.16f * folderHover
            Squircle.into(path, l - grow, t - grow, s + grow * 2)
            glass.alpha = folderHover
            glass.drawPath(c, this, path, l - grow, t - grow, s + grow * 2, s + grow * 2)
            glass.alpha = 1f
        }
        val sc = liquid.scale
        val pressV = liquid.amount.coerceIn(0f, 1f)
        c.save()
        c.scale(sc, sc, l + s / 2f, t + s / 2f)
        liquid.applyTo(glass)
        drawIcon(c, l, t, s)
        // glass icons light up where they're touched; picture icons darken like on iOS
        if (pressV > 0.01f && !(IconFactory.isClear && icon != null)) {
            shade.color = Color.argb((64 * pressV).toInt(), 0, 0, 0)
            Squircle.into(path, l, t, s)
            c.drawPath(path, shade)
        }
        c.restore()
        if (showLabel && !inDock) drawLabel(c, t + s)
        if (badge > 0 && !editMode) drawBadge(c, l, t, s)
        if (editMode && canRemove) drawMinus(c, l, t, s)
    }

    open fun drawIcon(c: Canvas, l: Float, t: Float, s: Float) {
        if (IconFactory.isClear || icon == null) {
            Squircle.into(path, l, t, s)
            glass.drawPath(c, this, path, l, t, s, s)
        }
        icon?.let {
            dst.set(l, t, l + s, t + s)
            c.drawBitmap(it, null, dst, bmpPaint)
        }
    }

    private fun drawLabel(c: Canvas, iconBottom: Float) {
        val g = home.geo
        labelPaint.textSize = g.labelSize
        if (onPanel || Backdrop.lightBehindLabels) {
            // on a panel, or Light mode over a light wallpaper: dark text reads, white wouldn't
            labelPaint.color = if (onPanel) Theme.text else 0xFF1C1C1E.toInt()
            labelPaint.clearShadowLayer()
        } else {
            labelPaint.color = Color.WHITE
            labelPaint.setShadowLayer(4.dp, 0f, 0.8f.dp, 0x99000000.toInt())
        }
        if (shownFor !== label || shownWidth != width) {
            shown = TextUtils.ellipsize(label, labelPaint, width - 4.dp, TextUtils.TruncateAt.END)
            shownFor = label
            shownWidth = width
        }
        c.drawText(shown, 0, shown.length, width / 2f, iconBottom + g.labelGap + g.labelSize * 0.95f, labelPaint)
    }

    private fun drawBadge(c: Canvas, l: Float, t: Float, s: Float) {
        badgePaint.color = 0xFFFF3B30.toInt()
        if (Prefs.badges == "dot") {
            val r = s * 0.1f
            c.drawCircle(l + s - r * 0.7f, t + r * 0.7f, r, badgePaint)
            return
        }
        val txt = if (badge > 99) "99+" else badge.toString()
        badgeText.textSize = s * 0.21f
        val r = s * 0.16f
        val tw = badgeText.measureText(txt)
        val w = maxOf(r * 2, tw + r)
        val cx = l + s - r * 0.35f
        val cy = t + r * 0.35f
        dst.set(cx - w / 2f, cy - r, cx + w / 2f, cy + r)
        c.drawRoundRect(dst, r, r, badgePaint)
        c.drawText(txt, cx, cy + badgeText.textSize * 0.36f, badgeText)
    }

    private fun drawMinus(c: Canvas, l: Float, t: Float, s: Float) {
        val r = s * 0.15f
        val cx = l + r * 0.25f
        val cy = t + r * 0.25f
        badgePaint.color = if (Theme.dark) 0xF23A3A3C.toInt() else 0xF2E5E5EA.toInt()
        c.drawCircle(cx, cy, r, badgePaint)
        Glyphs.draw(c, Glyph.MINUS, cx, cy, r * 1.5f, Theme.text, 3f)
    }

    fun minusHit(x: Float, y: Float): Boolean {
        val s = iconSize.toFloat()
        val r = s * 0.15f
        return hypot(x - (iconLeft() + r * 0.25f), y - (iconTop() + r * 0.25f)) < r * 1.9f
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        touchX = ev.x; touchY = ev.y
        if (ev.actionMasked == MotionEvent.ACTION_MOVE && liquid.pressed) liquid.move(ev.x, ev.y)
        return handleTouch(ev)
    }

    private fun handleTouch(ev: MotionEvent): Boolean = touch.handle(ev) { x, y ->
        if (editMode) {
            if (canRemove && minusHit(x, y)) home.onRemoveTapped(this)
            else if (item is FolderItem) home.onItemClick(this)
        } else {
            home.onItemClick(this)
        }
    }

    /** Just the icon square, for the drag shadow. */
    fun snapshotIcon(): Bitmap {
        val s = iconSize
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.translate(-iconLeft(), -iconTop())
        drawIcon(c, iconLeft(), iconTop(), s.toFloat())
        return b
    }
}

/** Folder: a glass squircle with up to nine mini icons. */
class FolderIconView(home: HomeActivity) : IconView(home) {
    private val mini = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val plate = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private val miniPath = Path()

    fun bindFolder(f: FolderItem) {
        item = f
        refreshContent()
    }

    override fun refreshContent() {
        val f = item as? FolderItem ?: return
        label = f.name
        badge = if (Prefs.badges == "off") 0 else f.apps.sumOf { a -> AppRepository[a.key]?.pkg?.let { home.badgeFor(it) } ?: 0 }
        describe()
        invalidate()
    }

    override fun describe() {
        val f = item as? FolderItem ?: return
        contentDescription = "Folder, ${f.name}, ${f.apps.size} apps" + (if (badge > 0) ", $badge new" else "")
    }

    override fun drawIcon(c: Canvas, l: Float, t: Float, s: Float) {
        Squircle.into(path, l, t, s)
        glass.drawPath(c, this, path, l, t, s, s)
        val f = item as? FolderItem ?: return
        val pad = s * 0.13f
        val gap = s * 0.055f
        val m = (s - pad * 2 - gap * 2) / 3f
        for (i in 0 until minOf(9, f.apps.size)) {
            val k = f.apps[i].key
            val b = IconFactory.get(k) { invalidate() } ?: continue
            val x = l + pad + (i % 3) * (m + gap)
            val y = t + pad + (i / 3) * (m + gap)
            if (IconFactory.isClear) {
                Squircle.into(miniPath, x, y, m)
                plate.color = if (Theme.dark) 0x33FFFFFF else 0x2E000000
                c.drawPath(miniPath, plate)
            }
            r.set(x, y, x + m, y + m)
            c.drawBitmap(b, null, r, mini)
        }
    }
}
