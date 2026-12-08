package dev.mango.os.core

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import dev.mango.os.BuildConfig
import java.io.File

/**
 * Debug builds only: `adb shell am broadcast -a dev.mango.SNAP` writes what the current Mango
 * screen draws to files/snap-<name>.png. Lets the UI be checked on emulators that can't screenshot.
 */
object DebugSnap {
    private var downTime = 0L
    /** snapshot receiver → its touch receiver, so both get unregistered together. */
    val receivers = HashMap<BroadcastReceiver, BroadcastReceiver>()

    fun detach(a: Activity, r: BroadcastReceiver?) {
        r ?: return
        try { a.unregisterReceiver(r) } catch (e: Exception) {}
        receivers.remove(r)?.let { t ->
            try { a.unregisterReceiver(t) } catch (e: Exception) {}
            receivers.remove(t)?.let { try { a.unregisterReceiver(it) } catch (e: Exception) {} }
        }
    }

    /** Compiles the Liquid Glass shaders and sets every uniform on a GPU canvas: throws if any is wrong. */
    private fun glassTest(v: android.view.View): String = try {
        val node = android.graphics.RenderNode("glass-test")
        node.setPosition(0, 0, 400, 200)
        val rc = node.beginRecording()
        dev.mango.os.gfx.GlassPainter().drawRoundRect(rc, v, 0f, 0f, 400f, 200f, 60f)
        dev.mango.os.gfx.GlassPainter(heavy = true).drawRoundRect(rc, v, 10f, 10f, 300f, 120f, 0f)
        dev.mango.os.gfx.GlassPainter().drawPath(rc, v, android.graphics.Path().apply { addCircle(100f, 100f, 80f, android.graphics.Path.Direction.CW) }, 20f, 20f, 160f, 160f)
        dev.mango.os.gfx.GlassPainter(dev.mango.os.gfx.GlassPainter.Kind.LENS).apply { touchAt(50f, 50f); touchAmount = 1f }
            .drawRoundRect(rc, v, 0f, 0f, 200f, 120f, 60f)
        node.endRecording()
        "ok hw=${rc.isHardwareAccelerated} shader=${dev.mango.os.gfx.GlassPainter.shaderState()}"
    } catch (t: Throwable) { t.stackTraceToString() }

    /**
     * Emulators can't read back GPU frames, so: draw the screen in software with every glass
     * surface left out (listed in snap-<name>-glass.json instead) and dump the backdrops the glass
     * samples. A desktop script then renders the glass with the same optics and composites it.
     */
    private fun softwareSnap(a: Activity, v: android.view.View, name: String) {
        val f = a.filesDir
        try {
            val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            val list = ArrayList<String>()
            dev.mango.os.gfx.GlassPainter.recorder = list
            // the window's own background would hide the wallpaper the script slides in
            val bg = v.background
            v.background = null
            try { v.draw(Canvas(b)) } finally { dev.mango.os.gfx.GlassPainter.recorder = null; v.background = bg }
            File(f, "snap-$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            File(f, "snap-$name-glass.json").writeText(
                "{\"dark\":${Theme.dark},\"density\":${a.resources.displayMetrics.density}," +
                    "\"screen\":[${dev.mango.os.gfx.Backdrop.screenW},${dev.mango.os.gfx.Backdrop.screenH}]," +
                    "\"glass\":[" + list.joinToString(",") + "]}"
            )
            fun dump(n: String, bm: Bitmap?) { bm ?: return; File(f, "bd-$n.png").outputStream().use { bm.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            dump("full", dev.mango.os.gfx.Backdrop.full)
            dump("soft", dev.mango.os.gfx.Backdrop.soft)
            dump("frost", dev.mango.os.gfx.Backdrop.frost)
            dump("blurred", dev.mango.os.gfx.Backdrop.blurred)
            File(f, "snap-$name.txt").writeText("ok")
        } catch (t: Throwable) {
            File(f, "snap-$name.txt").writeText(t.stackTraceToString())
        }
    }

    fun attach(a: Activity, name: String): BroadcastReceiver? {
        if (!BuildConfig.DEBUG) return null
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val v = a.window.decorView
                if (v.width == 0) return
                File(a.filesDir, "glass-test.txt").writeText(glassTest(v))
                if (i.getStringExtra("sw") != null) { softwareSnap(a, v, name); return }
                // PixelCopy reads the window as the GPU drew it, so shaders show up as on screen
                val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
                try {
                    android.view.PixelCopy.request(a.window, b, { res ->
                        if (res == android.view.PixelCopy.SUCCESS) {
                            File(a.filesDir, "snap-$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        } else File(a.filesDir, "snap-$name.txt").writeText("PixelCopy failed: $res")
                    }, android.os.Handler(android.os.Looper.getMainLooper()))
                } catch (e: Exception) {
                    File(a.filesDir, "snap-$name.txt").writeText(e.stackTraceToString())
                }
            }
        }
        a.registerReceiver(r, IntentFilter("dev.mango.SNAP"), Context.RECEIVER_EXPORTED)
        val t = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (!a.hasWindowFocus() && i.getStringExtra("force") == null) return
                val x = i.getStringExtra("x")?.toFloatOrNull() ?: return
                val y = i.getStringExtra("y")?.toFloatOrNull() ?: return
                val now = android.os.SystemClock.uptimeMillis()
                val action = when (i.getStringExtra("a")) {
                    "down" -> { downTime = now; android.view.MotionEvent.ACTION_DOWN }
                    "up" -> android.view.MotionEvent.ACTION_UP
                    else -> android.view.MotionEvent.ACTION_MOVE
                }
                val ev = android.view.MotionEvent.obtain(downTime, now, action, x, y, 0)
                ev.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                a.window.decorView.dispatchTouchEvent(ev)
                ev.recycle()
            }
        }
        a.registerReceiver(t, IntentFilter("dev.mango.TOUCH"), Context.RECEIVER_EXPORTED)
        receivers[r] = t
        if (name == "lock") {
            val n = object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    val k = "debug:" + System.nanoTime()
                    dev.mango.os.data.NotificationHub.debugAdd(
                        dev.mango.os.data.NotifEntry(
                            k, i.getStringExtra("pkg") ?: "com.example.chat", i.getStringExtra("t") ?: "Title", i.getStringExtra("x") ?: "",
                            System.currentTimeMillis() - (i.getStringExtra("ago")?.toLongOrNull() ?: 0L) * 60000L,
                            null, true, true, k, false, null, null, false, 0
                        )
                    )
                }
            }
            a.registerReceiver(n, IntentFilter("dev.mango.NOTIFY"), Context.RECEIVER_EXPORTED)
            receivers[t] = n
        }
        return r
    }
}
