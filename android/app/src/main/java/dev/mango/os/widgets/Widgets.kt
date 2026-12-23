package dev.mango.os.widgets

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.appwidget.AppWidgetHostView
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.text.TextPaint
import android.text.TextUtils
import android.text.format.DateFormat
import android.util.SizeF
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import dev.mango.os.core.Spring
import dev.mango.os.core.Theme
import dev.mango.os.core.Ui
import dev.mango.os.core.dp
import dev.mango.os.data.Item
import dev.mango.os.data.WeatherRepo
import dev.mango.os.data.WidgetItem
import dev.mango.os.gfx.DotMatrix
import dev.mango.os.gfx.GlassPainter
import dev.mango.os.gfx.LiquidPress
import dev.mango.os.gfx.Glyph
import dev.mango.os.gfx.Glyphs
import dev.mango.os.home.Editable
import dev.mango.os.home.HasGlass
import dev.mango.os.home.HomeActivity
import dev.mango.os.home.ItemTouch
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/** Live device state the widgets read (filled by the home screen while it's visible). */
object DeviceState {
    var battery = -1
    var charging = false
}

/**
 * Base for Mango's own widgets: glass card, press feedback, edit-mode minus.
 * All text sizes are in "design units" ([u]) so widgets scale with icon size and GUI scale.
 */
@SuppressLint("ViewConstructor")
abstract class GlassWidget(val home: HomeActivity, final override val item: WidgetItem?, private val pSx: Int = 2, private val pSy: Int = 2) :
    View(home), HasGlass, Editable {
    protected val glass = GlassPainter(heavy = true)
    protected val tp = TextPaint(Paint.ANTI_ALIAS_FLAG)
    protected val p = Paint(Paint.ANTI_ALIAS_FLAG)
    protected val r = RectF()
    /** False for the picker's previews: they take no touches and TalkBack reads the picker's tile instead. */
    var interactive = true
        set(v) {
            field = v
            isClickable = v
            importantForAccessibility = if (v) IMPORTANT_FOR_ACCESSIBILITY_AUTO else IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    override var editMode = false
        set(v) { field = v; invalidate() }
    private val liquid = LiquidPress(this, swell = -0.035f, lens = false)
    private var touchX = 0f
    private var touchY = 0f
    private val touch = ItemTouch(this, home) { d -> if (d) liquid.down(touchX, touchY) else liquid.up() }

    val sx get() = item?.sx ?: pSx
    val sy get() = item?.sy ?: pSy
    /** One design unit: a small (2×2) widget is 160 units wide. */
    protected val u get() = min(width / (sx * 80f), height / (sy * 80f))
    protected val fg get() = Theme.text
    protected val fg2 get() = Theme.text2
    open val radius get() = home.geo.widgetRadius.coerceAtLeast(16.dp)

    override fun refreshContent() = invalidate()

    override fun onDraw(c: Canvas) {
        val sc = liquid.scale
        c.save()
        c.scale(sc, sc, width / 2f, height / 2f)
        liquid.applyTo(glass)
        drawBackground(c)
        drawContent(c, width.toFloat(), height.toFloat())
        c.restore()
        if (editMode && item != null) {
            val rr = 12.dp
            p.color = if (Theme.dark) 0xF23A3A3C.toInt() else 0xF2E5E5EA.toInt()
            c.drawCircle(rr * 0.6f, rr * 0.6f, rr, p)
            Glyphs.draw(c, Glyph.MINUS, rr * 0.6f, rr * 0.6f, rr * 1.5f, Theme.text, 3f)
        }
    }

    open fun drawBackground(c: Canvas) {
        glass.drawRoundRect(c, this, 0f, 0f, width.toFloat(), height.toFloat(), radius)
    }

    abstract fun drawContent(c: Canvas, w: Float, h: Float)

    open fun onTap() {}

    protected fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, weight: Int, color: Int, align: Paint.Align = Paint.Align.LEFT, maxW: Float = 0f) {
        tp.textSize = size
        tp.typeface = Ui.font(weight)
        tp.color = color
        tp.textAlign = align
        val t: CharSequence = if (maxW > 0f) TextUtils.ellipsize(s, tp, maxW, TextUtils.TruncateAt.END) else s
        c.drawText(t, 0, t.length, x, y, tp)
    }

    protected fun open(intent: Intent) {
        try { home.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) {}
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!interactive) return false
        touchX = ev.x; touchY = ev.y
        if (ev.actionMasked == MotionEvent.ACTION_MOVE && liquid.pressed) liquid.move(ev.x, ev.y)
        return touch.handle(ev) { x, y ->
            if (editMode) {
                if (item != null && hypot(x - 7.dp, y - 7.dp) < 26.dp) home.onRemoveTapped(this)
            } else onTapAt(x, y)
        }
    }

    open fun onTapAt(x: Float, y: Float) = onTap()

    // TalkBack: double-tap does what a tap in the middle does (touches go through onTouchEvent)
    override fun performClick(): Boolean {
        super.performClick()
        if (interactive && !editMode) onTapAt(width / 2f, height / 2f)
        return true
    }

    /** Numbers in the dot-matrix face, top-left at (x, y). */
    protected fun dots(c: Canvas, s: String, x: Float, y: Float, pitch: Float, color: Int, align: Paint.Align = Paint.Align.LEFT, ghost: Int = 0) =
        DotMatrix.draw(c, s, x, y, pitch, color, 0.82f, ghost, align)
}

// ------------------------------------------------------------------------------ Clock

@SuppressLint("ViewConstructor")
class ClockWidget(home: HomeActivity, item: WidgetItem?, sx: Int = 2, sy: Int = 2) : GlassWidget(home, item, sx, sy) {
    override fun drawContent(c: Canvas, w: Float, h: Float) {
        val cal = Calendar.getInstance()
        if (sx >= 4) digital(c, w, h, cal) else analog(c, w / 2f, h / 2f, min(w, h) / 2f - 10 * u, cal)
    }

    private fun analog(c: Canvas, cx: Float, cy: Float, rad: Float, cal: Calendar) {
        p.style = Paint.Style.FILL
        p.color = if (Theme.dark) 0x40000000 else 0x80FFFFFF.toInt()
        c.drawCircle(cx, cy, rad, p)
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        for (i in 0 until 60) {
            val big = i % 5 == 0
            val a = Math.toRadians(i * 6.0)
            val r1 = rad - (if (big) 9f else 5f) * u
            val r2 = rad - 3f * u
            p.color = if (big) fg else fg2
            p.strokeWidth = (if (big) 2.2f else 1f) * u
            c.drawLine(cx + (sin(a) * r1).toFloat(), cy - (cos(a) * r1).toFloat(), cx + (sin(a) * r2).toFloat(), cy - (cos(a) * r2).toFloat(), p)
        }
        p.style = Paint.Style.FILL
        for (n in 1..12) {
            val a = Math.toRadians(n * 30.0)
            val rr = rad - 21f * u
            text(c, n.toString(), cx + (sin(a) * rr).toFloat(), cy - (cos(a) * rr).toFloat() + 5.5f * u, 15f * u, 600, fg, Paint.Align.CENTER)
        }
        val hr = cal.get(Calendar.HOUR) + cal.get(Calendar.MINUTE) / 60f
        val mn = cal.get(Calendar.MINUTE)
        hand(c, cx, cy, hr * 30f, rad * 0.5f, 5f * u, fg)
        hand(c, cx, cy, mn * 6f, rad * 0.8f, 3.5f * u, fg)
        p.color = Theme.orange
        c.drawCircle(cx, cy, 4.5f * u, p)
        p.color = if (Theme.dark) Color.BLACK else Color.WHITE
        c.drawCircle(cx, cy, 1.6f * u, p)
    }

    private fun hand(c: Canvas, cx: Float, cy: Float, deg: Float, len: Float, wdt: Float, color: Int) {
        val a = Math.toRadians(deg.toDouble())
        p.style = Paint.Style.STROKE
        p.strokeWidth = wdt
        p.strokeCap = Paint.Cap.ROUND
        p.color = color
        c.drawLine(cx - (sin(a) * len * 0.12f).toFloat(), cy + (cos(a) * len * 0.12f).toFloat(), cx + (sin(a) * len).toFloat(), cy - (cos(a) * len).toFloat(), p)
        p.style = Paint.Style.FILL
    }

    private fun digital(c: Canvas, w: Float, h: Float, cal: Calendar) {
        val is24 = DateFormat.is24HourFormat(context)
        val time = DateFormat.format(if (is24) "H:mm" else "h:mm", cal).toString()
        val pad = 18 * u
        text(c, time, pad, h * 0.56f, 64 * u, 300, fg)
        val date = DateFormat.format("EEEE, d MMMM", cal).toString().replaceFirstChar { it.titlecase(Locale.getDefault()) }
        text(c, date, pad + 2 * u, h - pad, 15 * u, 600, fg2, maxW = w * 0.55f)
        val am = context.getSystemService(AlarmManager::class.java)?.nextAlarmClock
        val rx = w - pad
        Glyphs.draw(c, Glyph.ALARM, rx - 12 * u, pad + 12 * u, 22 * u, Theme.orange, 2.2f)
        val alarm = if (am != null) DateFormat.format(if (is24) "EEE H:mm" else "EEE h:mm a", am.triggerTime).toString() else "No alarm"
        text(c, alarm, rx, h - pad, 15 * u, 600, fg, Paint.Align.RIGHT)
    }

    override fun onTap() = open(Intent(AlarmClock.ACTION_SHOW_ALARMS))
}

// ------------------------------------------------------------------------------ Calendar

@SuppressLint("ViewConstructor")
class CalendarWidget(home: HomeActivity, item: WidgetItem?, sx: Int = 2, sy: Int = 2) : GlassWidget(home, item, sx, sy) {
    override fun drawContent(c: Canvas, w: Float, h: Float) {
        val cal = Calendar.getInstance()
        val pad = 16 * u
        when {
            sy >= 4 -> month(c, pad, pad, w - pad * 2, h - pad * 2, cal, big = true)
            sx >= 4 -> {
                day(c, pad, w / 2f - pad, h, cal)
                month(c, w / 2f, pad + 2 * u, w / 2f - pad, h - pad * 2, cal, big = false)
            }
            else -> day(c, pad, w - pad * 2, h, cal)
        }
    }

    private fun day(c: Canvas, x: Float, maxW: Float, h: Float, cal: Calendar) {
        val weekday = DateFormat.format("EEEE", cal).toString().uppercase(Locale.getDefault())
        text(c, weekday, x, 30 * u, 13 * u, 700, Theme.accent, maxW = maxW)
        val d = cal.get(Calendar.DAY_OF_MONTH).toString()
        val pitch = DotMatrix.fit(d, maxW * 0.9f, 62 * u).coerceAtMost(8.5f * u)
        dots(c, d, x, 44 * u, pitch, fg)
        val month = DateFormat.format("MMMM", cal).toString().replaceFirstChar { it.titlecase(Locale.getDefault()) }
        text(c, month, x, h - 18 * u, 14 * u, 600, fg2, maxW = maxW)
    }

    private fun month(c: Canvas, x: Float, y: Float, w: Float, h: Float, now: Calendar, big: Boolean) {
        val cal = now.clone() as Calendar
        cal.set(Calendar.DAY_OF_MONTH, 1)
        val first = cal.firstDayOfWeek
        val offset = (cal.get(Calendar.DAY_OF_WEEK) - first + 7) % 7
        val days = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
        val today = now.get(Calendar.DAY_OF_MONTH)
        val title = DateFormat.format("MMMM", now).toString().uppercase(Locale.getDefault())
        val ts = (if (big) 15 else 11) * u
        text(c, title, x, y + ts, ts, 700, Theme.accent)
        val rows = (offset + days + 6) / 7
        val top = y + ts + 8 * u
        val cw = w / 7f
        val ch = (h - (top - y)) / (rows + 1)
        val ds = min(cw, ch) * 0.52f
        val names = java.text.DateFormatSymbols.getInstance().shortWeekdays
        for (i in 0 until 7) {
            val dow = (first - 1 + i) % 7 + 1
            text(c, names[dow].take(1).uppercase(), x + cw * (i + 0.5f), top + ch * 0.62f, ds * 0.9f, 600, fg2, Paint.Align.CENTER)
        }
        for (d in 1..days) {
            val idx = offset + d - 1
            val cx = x + cw * (idx % 7 + 0.5f)
            val cy = top + ch * (idx / 7 + 1) + ch * 0.5f
            if (d == today) {
                p.color = Theme.accent
                c.drawCircle(cx, cy, min(cw, ch) * 0.44f, p)
            }
            text(c, d.toString(), cx, cy + ds * 0.36f, ds, if (d == today) 700 else 500, if (d == today) Theme.onAccent else fg, Paint.Align.CENTER)
        }
    }

    override fun onTap() {
        val i = Intent(Intent.ACTION_VIEW).setData(CalendarContract.CONTENT_URI.buildUpon().appendPath("time").build())
        open(i)
    }
}

// ------------------------------------------------------------------------------ Battery

@SuppressLint("ViewConstructor")
class BatteryWidget(home: HomeActivity, item: WidgetItem?, sx: Int = 2, sy: Int = 2) : GlassWidget(home, item, sx, sy) {
    override fun drawContent(c: Canvas, w: Float, h: Float) {
        val level = if (DeviceState.battery >= 0) DeviceState.battery else readNow()
        val col = when {
            DeviceState.charging -> Theme.green
            level <= 20 -> Theme.red
            else -> fg
        }
        val off = if (Theme.dark) 0x2EFFFFFF else 0x24000000
        val wide = sx >= 4
        val rad = if (wide) h * 0.36f else min(w, h) * 0.36f
        val cx = if (wide) h * 0.5f + 4 * u else w / 2f
        val cy = h / 2f
        // a ring of dots, lit clockwise like an LED gauge
        DotMatrix.ring(c, cx, cy, rad, 36, level / 100f, 3.3f * u, col, off)
        val txt = level.toString()
        val pitch = DotMatrix.fit(txt, rad * 1.05f, rad * 0.62f)
        dots(c, txt, cx, cy - DotMatrix.height(pitch) / 2f - 4 * u, pitch, fg, Paint.Align.CENTER)
        val sub = if (DeviceState.charging) "CHARGING" else "%"
        text(c, sub, cx, cy + DotMatrix.height(pitch) / 2f + 12 * u, 10 * u, 700, if (DeviceState.charging) Theme.green else fg2, Paint.Align.CENTER)
        if (wide) {
            val x = h + 14 * u
            text(c, "Phone", x, h * 0.42f, 17 * u, 700, fg)
            val est = if (DeviceState.charging) "Charging · $level%" else if (level <= 20) "Low battery · $level%" else "$level% remaining"
            text(c, est, x, h * 0.42f + 22 * u, 14 * u, 500, fg2, maxW = w - x - 14 * u)
            DotMatrix.bar(c, x, h * 0.42f + 46 * u, w - x - 18 * u, 7 * u, level / 100f, col, off)
        }
    }

    private fun readNow(): Int = try {
        context.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    } catch (e: Exception) { 0 }

    override fun onTap() = open(Intent(Intent.ACTION_POWER_USAGE_SUMMARY))
}

// ------------------------------------------------------------------------------ Dot clock

/** Nothing-style clock: hours and minutes as a dot-matrix display, minutes in the accent colour. */
@SuppressLint("ViewConstructor")
class DotClockWidget(home: HomeActivity, item: WidgetItem?, sx: Int = 2, sy: Int = 2) : GlassWidget(home, item, sx, sy) {
    override fun drawContent(c: Canvas, w: Float, h: Float) {
        val cal = Calendar.getInstance()
        val is24 = DateFormat.is24HourFormat(context)
        val hh = DateFormat.format(if (is24) "HH" else "hh", cal).toString()
        val mm = DateFormat.format("mm", cal).toString()
        val ghost = if (Theme.dark) 0x12FFFFFF else 0x0F000000
        val pad = 18 * u
        if (sx >= 4) {
            val t = "$hh:$mm"
            val pitch = DotMatrix.fit(t, w - pad * 2, h * 0.52f)
            dots(c, hh, pad, pad + 4 * u, pitch, fg, ghost = ghost)
            val hw = DotMatrix.width("$hh:", pitch) + pitch
            dots(c, ":", pad + DotMatrix.width(hh, pitch) + pitch, pad + 4 * u, pitch, Theme.accent)
            dots(c, mm, pad + hw, pad + 4 * u, pitch, Theme.accent, ghost = ghost)
            val date = DateFormat.format("EEEE, d MMMM", cal).toString().replaceFirstChar { it.titlecase(Locale.getDefault()) }
            text(c, date, pad, h - pad, 15 * u, 600, fg2, maxW = w * 0.6f)
            val am = context.getSystemService(AlarmManager::class.java)?.nextAlarmClock
            if (am != null) {
                val alarm = DateFormat.format(if (is24) "EEE H:mm" else "EEE h:mm a", am.triggerTime).toString()
                text(c, alarm, w - pad, h - pad, 15 * u, 600, fg, Paint.Align.RIGHT)
                Glyphs.draw(c, Glyph.ALARM, w - pad - tp.measureText(alarm) - 12 * u, h - pad - 5 * u, 16 * u, fg2, 2f)
            }
            return
        }
        // 2×2: hours over minutes, centred
        val gap = 2f
        val pitch = DotMatrix.fit(hh, w - pad * 2, (h - pad * 2) * 7f / (14f + gap))
        val bw = DotMatrix.width(hh, pitch)
        val total = DotMatrix.height(pitch) * 2 + gap * pitch
        val x = (w - bw) / 2f
        val y = (h - total) / 2f
        dots(c, hh, x, y, pitch, fg, ghost = ghost)
        dots(c, mm, x, y + DotMatrix.height(pitch) + gap * pitch, pitch, Theme.accent, ghost = ghost)
    }

    override fun onTap() = open(Intent(AlarmClock.ACTION_SHOW_ALARMS))
}

// ------------------------------------------------------------------------------ Music

/** Now playing (any app, through the notification listener), with play / skip buttons. */
@SuppressLint("ViewConstructor")
class MusicWidget(home: HomeActivity, item: WidgetItem?, sx: Int = 2, sy: Int = 2) : GlassWidget(home, item, sx, sy) {
    private val art = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val clip = android.graphics.Path()
    private val onMedia: () -> Unit = { invalidate() }
    private val ticker = object : Runnable {
        override fun run() { invalidate(); if (isAttachedToWindow && playing()) postDelayed(this, 1000) }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); dev.mango.os.data.NotificationHub.listenMedia(onMedia); post(ticker) }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); dev.mango.os.data.NotificationHub.unlistenMedia(onMedia); removeCallbacks(ticker) }

    private fun mc() = dev.mango.os.data.NotificationHub.media
    private fun playing() = mc()?.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING

    // controls: centres of prev / play / next
    private val ctl = FloatArray(6)

    override fun drawContent(c: Canvas, w: Float, h: Float) {
        val mc = mc()
        val md = mc?.metadata
        val pad = 16 * u
        val title = md?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        val artist = md?.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST)
            ?: md?.getString(android.media.MediaMetadata.METADATA_KEY_ALBUM).orEmpty()
        val bmp = md?.getBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md?.getBitmap(android.media.MediaMetadata.METADATA_KEY_ART)
        val wide = sx >= 4
        val aS = if (wide) h - pad * 2 else 56 * u
        r.set(pad, pad, pad + aS, pad + aS)
        val rr = 12 * u
        if (bmp != null) {
            clip.reset(); clip.addRoundRect(r, rr, rr, android.graphics.Path.Direction.CW)
            c.save(); c.clipPath(clip)
            val k = maxOf(aS / bmp.width, aS / bmp.height)
            val dw = bmp.width * k; val dh = bmp.height * k
            c.drawBitmap(bmp, null, RectF(r.centerX() - dw / 2, r.centerY() - dh / 2, r.centerX() + dw / 2, r.centerY() + dh / 2), art)
            c.restore()
        } else {
            p.color = if (Theme.dark) 0x33FFFFFF else 0x14000000
            c.drawRoundRect(r, rr, rr, p)
            Glyphs.draw(c, Glyph.NOTE, r.centerX(), r.centerY(), aS * 0.42f, Theme.accent, 2.2f)
        }
        val tx = if (wide) r.right + 16 * u else pad
        val tw = w - tx - pad
        val ty = if (wide) pad + 20 * u else r.bottom + 22 * u
        if (md == null) {
            text(c, "Not Playing", tx, ty, 15 * u, 700, fg, maxW = tw)
            text(c, "Tap to open music", tx, ty + 19 * u, 13 * u, 500, fg2, maxW = tw)
            ctl.fill(-1f)
            return
        }
        text(c, title.ifEmpty { "Unknown" }, tx, ty, 15 * u, 700, fg, maxW = tw)
        text(c, artist, tx, ty + 19 * u, 13 * u, 500, fg2, maxW = tw)
        if (wide) {
            // dotted progress
            val st = mc.playbackState
            val dur = md.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION)
            if (st != null && dur > 0) {
                val pos = st.position + if (st.state == android.media.session.PlaybackState.STATE_PLAYING)
                    ((android.os.SystemClock.elapsedRealtime() - st.lastPositionUpdateTime) * st.playbackSpeed).toLong() else 0L
                DotMatrix.bar(c, tx, ty + 38 * u, tw, 6 * u, pos.toFloat() / dur, fg, if (Theme.dark) 0x2EFFFFFF else 0x24000000)
            }
        }
        val cy = if (wide) h - pad - 16 * u else pad + aS / 2f
        val glyphs = listOf(Glyph.PREV, if (playing()) Glyph.PAUSE else Glyph.PLAY, Glyph.NEXT)
        if (wide) {
            val step = tw / 3f
            for (i in 0..2) { ctl[i * 2] = tx + step * (i + 0.5f); ctl[i * 2 + 1] = cy }
        } else {
            // small: just play/pause beside the art, skip under it
            ctl[0] = -1f; ctl[1] = -1f
            ctl[2] = w - pad - 20 * u; ctl[3] = cy
            ctl[4] = -1f; ctl[5] = -1f
        }
        for (i in 0..2) {
            if (ctl[i * 2] < 0f) continue
            if (i == 1) {
                p.color = fg
                c.drawCircle(ctl[2], ctl[3], 20 * u, p)
                Glyphs.draw(c, glyphs[1], ctl[2], ctl[3], 18 * u, if (Theme.dark) Color.BLACK else Color.WHITE, 2.2f)
            } else Glyphs.draw(c, glyphs[i], ctl[i * 2], ctl[i * 2 + 1], 20 * u, fg, 2.2f)
        }
    }

    override fun onTapAt(x: Float, y: Float) {
        val mc = mc()
        if (mc?.metadata == null) {
            if (!dev.mango.os.data.NotificationHub.connected) { dev.mango.os.data.NotificationHub.requestAccess(context); return }
            open(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MUSIC))
            return
        }
        for (i in 0..2) {
            if (ctl[i * 2] < 0f) continue
            if (hypot(x - ctl[i * 2], y - ctl[i * 2 + 1]) < 28 * u) {
                val t = mc.transportControls
                when (i) { 0 -> t.skipToPrevious(); 1 -> if (playing()) t.pause() else t.play(); 2 -> t.skipToNext() }
                Ui.tick(this)
                postDelayed({ invalidate() }, 250)
                return
            }
        }
        try { mc.sessionActivity?.send() } catch (e: Exception) {
            context.packageManager.getLaunchIntentForPackage(mc.packageName)?.let { open(it) }
        }
    }
}

// ------------------------------------------------------------------------------ Weather

@SuppressLint("ViewConstructor")
class WeatherWidget(home: HomeActivity, item: WidgetItem?, sx: Int = 2, sy: Int = 2) : GlassWidget(home, item, sx, sy) {


    override fun drawContent(c: Canvas, w: Float, h: Float) {
        val wx = WeatherRepo.current
        val pad = 16 * u
        // ink follows the glass: white on smoky Dark glass, near-black on milky Light glass
        val white = Theme.text
        val soft = if (Theme.dark) 0xD9FFFFFF.toInt() else 0xD91C1C1E.toInt()
        if (wx == null) {
            Glyphs.draw(c, Glyph.CLOUD_SUN, pad + 14 * u, pad + 16 * u, 30 * u, white, 2f)
            val msg = when {
                WeatherRepo.loading -> "Loading…"
                !WeatherRepo.hasPlace || WeatherRepo.noPlace -> "Tap to choose a city"
                WeatherRepo.offline -> "No connection · tap to retry"
                else -> "Tap to load"
            }
            text(c, "Weather", pad, h - pad - 22 * u, 17 * u, 700, white)
            text(c, msg, pad, h - pad, 13 * u, 500, soft, maxW = w - pad * 2)
            return
        }
        val top = pad + 16 * u
        text(c, wx.place, pad, top, 16 * u, 700, white, maxW = w * (if (sx >= 4) 0.45f else 1f) - pad * 1.5f)
        val t = WeatherRepo.unit(wx.temp)
        dots(c, t, pad, top + 12 * u, DotMatrix.fit(t, (if (sx >= 4) w * 0.4f else w - pad * 2), 40 * u).coerceAtMost(6.2f * u), white)
        if (sx >= 4) {
            val rx = w - pad
            Glyphs.draw(c, Glyphs.weatherGlyph(wx.code, wx.day), rx - 13 * u, top - 4 * u, 24 * u, white, 2f)
            text(c, WeatherRepo.describe(wx.code), rx, top + 28 * u, 14 * u, 600, white, Paint.Align.RIGHT)
            text(c, "H:${WeatherRepo.unit(wx.hi)}  L:${WeatherRepo.unit(wx.lo)}", rx, top + 48 * u, 14 * u, 600, soft, Paint.Align.RIGHT)
            val hours = wx.hours.filter { it.time >= System.currentTimeMillis() - 3600_000L }.take(6)
            if (hours.isNotEmpty()) {
                val cw = (w - pad * 2) / hours.size
                val y0 = h - pad
                val is24 = DateFormat.is24HourFormat(context)
                for ((i, hr) in hours.withIndex()) {
                    val cx = pad + cw * (i + 0.5f)
                    val label = if (i == 0) "Now" else DateFormat.format(if (is24) "HH" else "ha", hr.time).toString()
                    text(c, label, cx, y0 - 46 * u, 12 * u, 600, soft, Paint.Align.CENTER)
                    Glyphs.draw(c, Glyphs.weatherGlyph(hr.code, hr.day), cx, y0 - 26 * u, 18 * u, white, 2f)
                    text(c, WeatherRepo.unit(hr.temp), cx, y0, 14 * u, 600, white, Paint.Align.CENTER)
                }
            }
        } else {
            Glyphs.draw(c, Glyphs.weatherGlyph(wx.code, wx.day), pad + 10 * u, h - pad - 40 * u, 18 * u, white, 2f)
            text(c, WeatherRepo.describe(wx.code), pad, h - pad - 18 * u, 13 * u, 600, white, maxW = w - pad * 2)
            text(c, "H:${WeatherRepo.unit(wx.hi)} L:${WeatherRepo.unit(wx.lo)}", pad, h - pad, 13 * u, 600, soft, maxW = w - pad * 2)
        }
    }

    override fun onTap() {
        if (WeatherRepo.current == null && (!WeatherRepo.hasPlace || WeatherRepo.noPlace)) home.openSettings("weather")
        else WeatherRepo.refreshIfStale(home, force = System.currentTimeMillis() - (WeatherRepo.current?.fetched ?: 0) > 5 * 60_000L)
    }
}

/** Builds Mango's own widget views (also used for picker previews). */
object WidgetFactory {
    val kinds = listOf(
        Triple("dotclock", "Dot Clock", listOf(2 to 2, 4 to 2)),
        Triple("weather", "Weather", listOf(2 to 2, 4 to 2)),
        Triple("music", "Music", listOf(2 to 2, 4 to 2)),
        Triple("clock", "Clock", listOf(2 to 2, 4 to 2)),
        Triple("calendar", "Calendar", listOf(2 to 2, 4 to 2, 4 to 4)),
        Triple("battery", "Batteries", listOf(2 to 2, 4 to 2))
    )

    fun create(home: HomeActivity, kind: String, item: WidgetItem?, sx: Int, sy: Int): GlassWidget = when (kind) {
        "clock" -> ClockWidget(home, item, sx, sy)
        "dotclock" -> DotClockWidget(home, item, sx, sy)
        "music" -> MusicWidget(home, item, sx, sy)
        "calendar" -> CalendarWidget(home, item, sx, sy)
        "battery" -> BatteryWidget(home, item, sx, sy)
        else -> WeatherWidget(home, item, sx, sy)
    }.apply {
        contentDescription = (kinds.firstOrNull { it.first == kind }?.second ?: "Weather") + " widget"
        isClickable = true
    }
}

/**
 * Hosts a regular Android widget (from any app) on the grid with rounded corners.
 * Long-press is detected here so the widget's own buttons keep working on tap.
 */
@SuppressLint("ViewConstructor")
class HostedWidgetFrame(private val home: HomeActivity, override val item: WidgetItem, private val host: AppWidgetHostView?) :
    FrameLayout(home), Editable {
    override var editMode = false
        set(v) { field = v; invalidate() }
    private var longPressed = false
    private var downX = 0f
    private var downY = 0f
    private var rawX = 0f
    private var rawY = 0f
    private val slop = ViewConfiguration.get(home).scaledTouchSlop
    private val long = Runnable { longPressed = true; home.onItemLongPress(this, rawX, rawY) }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val glass = GlassPainter(heavy = true)

    init {
        setWillNotDraw(false)
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, home.geo.widgetRadius.coerceAtLeast(16.dp))
            }
        }
        if (host != null) addView(host, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val d = resources.displayMetrics.density
        try {
            host?.updateAppWidgetSize(android.os.Bundle(), listOf(SizeF(w / d, h / d)))
        } catch (e: Exception) {
        }
        invalidateOutline()
    }

    override fun onDraw(c: Canvas) {
        if (host == null) {
            glass.drawRoundRect(c, this, 0f, 0f, width.toFloat(), height.toFloat(), 0f)
            tp.color = Theme.text2
            tp.textSize = 13.dp
            tp.textAlign = Paint.Align.CENTER
            c.drawText("Widget unavailable", width / 2f, height / 2f, tp)
        }
    }

    override fun dispatchDraw(c: Canvas) {
        super.dispatchDraw(c)
        if (editMode) {
            val rr = 12.dp
            p.color = if (Theme.dark) 0xF23A3A3C.toInt() else 0xF2E5E5EA.toInt()
            c.drawCircle(rr + 4.dp, rr + 4.dp, rr, p)
            Glyphs.draw(c, Glyph.MINUS, rr + 4.dp, rr + 4.dp, rr * 1.5f, Theme.text, 3f)
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                longPressed = false
                downX = ev.x; downY = ev.y; rawX = ev.rawX; rawY = ev.rawY
                postDelayed(long, if (home.editMode) 160L else 450L)
                if (home.editMode) return true
            }
            MotionEvent.ACTION_MOVE -> if (abs(ev.x - downX) > slop || abs(ev.y - downY) > slop) removeCallbacks(long)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> removeCallbacks(long)
        }
        return longPressed
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                longPressed = false
                downX = ev.x; downY = ev.y; rawX = ev.rawX; rawY = ev.rawY
                removeCallbacks(long)
                postDelayed(long, if (home.editMode) 160L else 450L)
            }
            MotionEvent.ACTION_MOVE -> if (abs(ev.x - downX) > slop || abs(ev.y - downY) > slop) removeCallbacks(long)
            MotionEvent.ACTION_UP -> {
                removeCallbacks(long)
                if (editMode && !longPressed && hypot(ev.x - 16.dp, ev.y - 16.dp) < 28.dp) home.onRemoveTapped(this)
            }
            MotionEvent.ACTION_CANCEL -> removeCallbacks(long)
        }
        return true
    }
}

fun Item.isMangoWidget(): Boolean = this is WidgetItem && this.kind != "android"

fun Context.tryStart(i: Intent) = try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (e: Exception) { false }
