package dev.mango.os.boot

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import dev.mango.os.BuildConfig
import dev.mango.os.core.Prefs
import dev.mango.os.core.Theme
import dev.mango.os.core.Ui
import dev.mango.os.core.dp
import dev.mango.os.core.dpi
import dev.mango.os.data.AppRepository
import dev.mango.os.data.HomeLayout
import dev.mango.os.data.NotificationHub
import dev.mango.os.gfx.Backdrop
import dev.mango.os.gfx.DotMatrix
import dev.mango.os.gfx.Glyph
import dev.mango.os.gfx.Glyphs
import dev.mango.os.gfx.IconFactory
import dev.mango.os.gfx.WallpaperArt
import dev.mango.os.home.HomeActivity
import dev.mango.os.home.HomeSwitch
import dev.mango.os.island.IslandService
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import dev.mango.os.core.fitOrientation
import dev.mango.os.core.isTablet

/**
 * The first thing you see: one big BOOT button. Pressing it switches the phone over to SONA and
 * prints every step as it happens (device check, app icons, wallpaper, services, the Home role),
 * then drops you onto the new Home Screen. Opened from the "Go Back" icon it runs the reverse:
 * back to One UI Home, with SONA's lock screen and Dynamic Island switched off until the next boot.
 *
 * Nothing on screen is for show: each line is printed after the thing it names has been done.
 * It doesn't root the phone and doesn't claim to; it only changes what an app is allowed to change.
 */
class BootActivity : Activity() {
    private enum class State { IDLE, RUNNING, WAITING, FAILED, DONE }

    /** tag: 0 plain, 1 OK, 2 WAIT, 3 FAIL, 4 skipped, 5 heading */
    private class Line(val t: Float, val tag: Int, val text: String, val born: Long)

    private lateinit var view: BootView
    private var back = false
    private var state = State.IDLE
    @Volatile private var alive = true
    /** Animates only while in front (not behind Android's dialog or in the background). */
    private var live = true
    private var waiting: (() -> Unit)? = null
    private var pausedWhileWaiting = false
    private var resumedNow = false
    private var pickName = "One UI Home"
    private var snap: android.content.BroadcastReceiver? = null
    private val main = Handler(Looper.getMainLooper())
    private val device by lazy { deviceName() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fitOrientation()
        back = intent?.component?.className == GO_BACK
        val force = BuildConfig.DEBUG && intent?.getBooleanExtra("force", false) == true
        val resume = !back && intent?.getBooleanExtra(EXTRA_RESUME, false) == true && Prefs.sp.getBoolean(PENDING, false)
        // the SONA icon while SONA already is the Home Screen: nothing to boot, just go home
        if (!back && !force && !resume && HomeSwitch.isDefault(this)) {
            startActivity(Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
            return
        }
        Theme.update(this)
        window.setDecorFitsSystemWindows(false)
        view = BootView(this)
        setContentView(view)
        if (back && !force && !HomeSwitch.isDefault(this)) {
            // opened while another app is the Home Screen: nothing to undo
            t0 = SystemClock.uptimeMillis()
            state = State.FAILED
            view.label = "OK"
            log.clear()
            log.add(Line(0f, 4, "SONA isn't the Home Screen, nothing to undo", t0))
            view.layoutTo(1f)
            syncGoBack(this)
        }
        if (resume) resumeRole()
        snap = dev.mango.os.core.DebugSnap.attach(this, "boot")
    }

    override fun onDestroy() {
        alive = false
        if (back) backWaiting = false
        main.removeCallbacks(poller)
        dev.mango.os.core.DebugSnap.detach(this, snap)
        super.onDestroy()
    }

    override fun onPause() {
        super.onPause()
        live = false
        resumedNow = false
        if (state == State.WAITING) pausedWhileWaiting = true
    }

    override fun onResume() {
        super.onResume()
        live = true
        resumedNow = true
        if (::view.isInitialized) view.invalidate()
        if (state == State.WAITING && pausedWhileWaiting) resolveWait()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == HomeSwitch.REQ_ROLE && state == State.WAITING) resolveWait()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    /**
     * While waiting on Android, check now and then whether the Home app changed: Android may put
     * the new Home Screen up by itself (then SONA's home brings this screen back to finish), and
     * after Go Back the One UI picker may never return here.
     */
    private val poller = object : Runnable {
        override fun run() {
            if (!alive || state != State.WAITING) return
            val d = HomeSwitch.isDefault(this@BootActivity)
            if (back && !d) { resolveWait(); return }
            if (!back && d && resumedNow) { resolveWait(); return }
            main.postDelayed(this, 800)
        }
    }

    private fun resolveWait() {
        val w = waiting ?: return
        waiting = null
        pausedWhileWaiting = false
        w()
    }

    // ------------------------------------------------------------------ log

    private fun now() = (SystemClock.uptimeMillis() - t0) / 1000f

    /** Adds a line (from any thread), then waits a moment so it can be read. */
    private fun say(tag: Int, text: String, pause: Long = 55) {
        val l = Line(now(), tag, text, SystemClock.uptimeMillis())
        main.post { if (alive) { log.add(l); view.invalidate() } }
        if (pause > 0 && Looper.myLooper() != Looper.getMainLooper()) Thread.sleep(pause)
    }

    private fun progress(p: Float) = main.post { if (alive) view.target = p }

    /** Runs [f] on the main thread and waits for it (Prefs listeners touch views). */
    private fun onMain(f: () -> Unit) {
        val latch = CountDownLatch(1)
        main.post { try { if (alive) f() } finally { latch.countDown() } }
        latch.await(2, TimeUnit.SECONDS)
    }

    // ------------------------------------------------------------------ sequences

    private fun begin() {
        when (state) {
            State.RUNNING, State.WAITING, State.DONE -> return
            State.FAILED -> if (view.label == "OK") { finish(); return }
            State.IDLE -> {}
        }
        val retry = state == State.FAILED
        state = State.RUNNING
        if (!retry) {
            t0 = SystemClock.uptimeMillis()
            log.clear()
            view.target = 0f
        }
        view.label = ""
        view.layoutTo(1f)
        if (back) runBack(retry) else runBoot(retry)
    }

    private fun runBoot(retry: Boolean) {
        if (retry) { askRole(); return }
        // what lives on the main thread, read before the worker starts
        val apps = AppRepository.visibleApps().let { if (BuildConfig.DEBUG && intent?.getBooleanExtra("quick", false) == true) it.take(3) else it }
        val size = if (IconFactory.size > 0) IconFactory.size else 56.dpi
        val style = if (IconFactory.size > 0) IconFactory.style else IconFactory.styleFor(Prefs.iconStyle)
        val tint = if (IconFactory.size > 0) IconFactory.tint else Prefs.tintColor
        val disp = displayLine()
        thread(name = "sona-boot") {
            say(5, "SONA boot ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})", 160)
            say(0, "device   $device · ${Build.MANUFACTURER} ${Build.MODEL}")
            say(0, "android  ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · patch ${Build.VERSION.SECURITY_PATCH}")
            say(0, "kernel   ${System.getProperty("os.version") ?: "unknown"}")
            say(0, "soc      ${soc()} · ${Runtime.getRuntime().availableProcessors()} cores")
            say(0, "memory   ${memory()}")
            say(0, "display  $disp")
            progress(0.06f)
            say(1, "Loaded ${Prefs.sp.all.size} settings")

            say(0, "icons    ${apps.size} apps · ${styleLabel(style)} · ${size}px", 90)
            var ok = 0
            var bad = 0
            val gap = (1500L / max(1, apps.size)).coerceIn(6L, 45L)
            for ((i, e) in apps.withIndex()) {
                if (!alive) return@thread
                val bmp = try { IconFactory.render(e, size, style, tint) } catch (t: Throwable) { null }
                if (bmp != null) {
                    ok++
                    main.post { IconFactory.offer(e.key, bmp, size, style, tint) }
                } else bad++
                say(if (bmp != null) 1 else 3, "icon  ${e.component.flattenToShortString()}", gap)
                progress(0.06f + 0.56f * (i + 1) / max(1, apps.size))
            }
            say(1, "Rendered $ok icons" + if (bad > 0) " ($bad failed)" else "")

            onMain { Backdrop.ensure(this) }
            val until = SystemClock.uptimeMillis() + 4000
            while (Backdrop.full == null && alive && SystemClock.uptimeMillis() < until) Thread.sleep(40)
            val b = Backdrop.full
            if (b != null) say(1, "Wallpaper ${wallName()} ${b.width}x${b.height}, blur ready")
            else say(4, "Wallpaper still loading, it appears when ready")
            progress(0.7f)

            val layout = HomeLayout.load(this)
            if (layout != null) {
                val items = layout.pages.sumOf { it.size } + layout.dock.size
                say(1, "Home layout: ${layout.pages.size} pages, $items items")
            } else say(1, "Home layout: new, built on first open")

            val notif = NotificationHub.hasAccess(this)
            say(if (notif) 1 else 4, if (notif) "Notification access granted" else "Notification access off (setup asks next)")
            val restored = ArrayList<String>()
            onMain { restore(restored) }
            for (r in restored) say(1, r)
            when {
                !IslandService.running -> say(4, "Dynamic Island service off (setup asks next)")
                Prefs.islandEnabled -> say(1, "Started SONA Dynamic Island")
                else -> say(4, "Dynamic Island hidden in Control")
            }
            say(if (Prefs.lockEnabled) 1 else 4, if (Prefs.lockEnabled) "SONA lock screen armed" else "SONA lock screen off (Control › Lock Screen)")
            progress(0.86f)

            if (HomeSwitch.isDefault(this)) {
                say(1, "SONA is already the Home Screen")
                main.post { if (alive) bootDone() }
            } else {
                main.post { if (alive) askRole() }
            }
        }
    }

    private fun askRole() {
        say(2, "Asking Android to make SONA the Home Screen")
        Prefs.sp.edit().putBoolean(PENDING, true).apply()
        waitForRole()
        HomeSwitch.makeDefault(this)
    }

    /** Back in front after Android switched the Home app (it shows SONA's home screen first). */
    private fun resumeRole() {
        if (log.isEmpty() || t0 == 0L) {
            t0 = SystemClock.uptimeMillis()
            log.clear()
            log.add(Line(0f, 5, "SONA boot ${BuildConfig.VERSION_NAME} (resumed)", t0))
        }
        view.target = 0.86f
        view.snapTo(1f)
        view.label = ""
        waitForRole()
        pausedWhileWaiting = true
    }

    private fun waitForRole() {
        state = State.WAITING
        pausedWhileWaiting = false
        waiting = {
            Prefs.sp.edit().remove(PENDING).apply()
            if (HomeSwitch.isDefault(this)) {
                say(1, "Home Screen: SONA (android.app.role.HOME)")
                bootDone()
            } else {
                say(3, "Home Screen not changed. Tap RETRY and choose SONA")
                state = State.FAILED
                view.label = "RETRY"
            }
        }
        main.removeCallbacks(poller)
        main.postDelayed(poller, 800)
    }

    private fun bootDone() {
        Prefs.sp.edit().putBoolean(BOOTED, true).apply()
        setGoBack(this, true)
        Backdrop.syncSystem(this)
        say(1, "Added the Go Back app")
        view.target = 1f
        say(5, "Reached target SONA")
        state = State.DONE
        view.label = "DONE"
        main.postDelayed({ if (alive) leave() }, 900)
    }

    private fun runBack(retry: Boolean) {
        if (retry) { askPicker(); return }
        thread(name = "sona-back") {
            say(5, "SONA go back ${BuildConfig.VERSION_NAME}", 160)
            say(0, "home     current: SONA ($packageName)")
            val others = otherHomes()
            if (others.isEmpty()) {
                say(3, "No other Home app on this phone")
                main.post { if (alive) { state = State.FAILED; view.label = "OK" } }
                return@thread
            }
            for ((label, pkg) in others) say(0, "found    $label ($pkg)")
            progress(0.35f)
            pickName = others.firstOrNull { it.second == ONE_UI_HOME }?.first ?: others.first().first
            main.post { if (alive) askPicker() }
        }
    }

    private fun askPicker() {
        // switch off what only makes sense with SONA, remembering it for the next boot
        val sp = Prefs.sp
        if (!sp.contains(SAVED_LOCK)) sp.edit().putBoolean(SAVED_LOCK, Prefs.lockEnabled).putBoolean(SAVED_ISLAND, Prefs.islandEnabled).apply()
        if (Prefs.lockEnabled) { Prefs.lockEnabled = false; say(1, "Stopped SONA lock screen") }
        else say(4, "SONA lock screen already off")
        if (Prefs.islandEnabled) { Prefs.islandEnabled = false; say(1, "Hid SONA Dynamic Island") }
        else say(4, "Dynamic Island already hidden")
        view.target = 0.6f
        say(2, "Android asks you to choose: tap \"$pickName\"")
        state = State.WAITING
        backWaiting = true
        pausedWhileWaiting = false
        waiting = {
            backWaiting = false
            if (!HomeSwitch.isDefault(this)) backDone()
            else {
                val got = ArrayList<String>()
                restore(got)
                for (r in got) say(1, r)
                say(3, "Still on SONA. Tap RETRY and choose $pickName")
                state = State.FAILED
                view.label = "RETRY"
            }
        }
        HomeSwitch.openPicker(this)
        main.removeCallbacks(poller)
        main.postDelayed(poller, 800)
    }

    private fun backDone() {
        say(1, "Home Screen: ${currentHome()}")
        if (Prefs.wallpaperSync) say(4, "Phone wallpaper left as is (change it in One UI)")
        Prefs.sp.edit().putBoolean(BOOTED, false).apply()
        say(1, "Removed the Go Back app (open SONA to boot again)")
        view.target = 1f
        say(5, "Reached target One UI")
        state = State.DONE
        view.label = "DONE"
        main.postDelayed({ if (alive) leave() }, 900)
    }

    /** Lock screen and island come back on if Go Back switched them off. */
    private fun restore(out: MutableList<String>) = restoreSaved(out)

    /** The exit: the ring opens up and fades, then the new Home Screen takes over. */
    private fun leave() {
        view.exitThen {
            val app = applicationContext
            if (back) {
                // from the background Android wouldn't allow it; One UI is already in front then
                if (resumedNow) startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } else {
                HomeActivity.unlockEntrance = true
                // SONA's home is usually already underneath (Android opened it): just step aside
                if (!HomeActivity.alive) startActivity(Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            @Suppress("DEPRECATION")
            overridePendingTransition(android.R.anim.fade_in, 0)
            finish()
            // the Go Back icon disappears once this screen (opened from it) is gone
            if (back) main.postDelayed({ setGoBack(app, false) }, 400)
        }
    }

    // ------------------------------------------------------------------ facts

    private fun deviceName(): String =
        (try { Settings.Global.getString(contentResolver, Settings.Global.DEVICE_NAME) } catch (e: Exception) { null })
            ?.takeIf { it.isNotBlank() } ?: Build.MODEL

    private fun soc(): String {
        val m = "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}".trim()
        return if (m.isEmpty() || m.contains("unknown", true)) Build.HARDWARE else m
    }

    private fun memory(): String {
        val am = getSystemService(ActivityManager::class.java) ?: return "unknown"
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return String.format(Locale.US, "%.1f GB total, %.1f GB free", mi.totalMem / 1e9, mi.availMem / 1e9)
    }

    private fun displayLine(): String {
        val b = windowManager.maximumWindowMetrics.bounds
        val hz = display?.supportedModes?.maxOfOrNull { it.refreshRate } ?: display?.refreshRate ?: 60f
        return "${min(b.width(), b.height())}x${max(b.width(), b.height())}, up to ${Math.round(hz)} Hz"
    }

    private fun styleLabel(s: String) = when (s.removeSuffix("-light")) {
        "sona" -> "SONA Glass"
        "colorful" -> "Original"
        else -> s.removeSuffix("-light").replaceFirstChar { it.uppercase() }
    }

    private fun wallName() = if (Prefs.wallpaper.startsWith("custom")) "(your photo)" else WallpaperArt.find(Prefs.wallpaper).name

    private fun homes(): List<ResolveInfo> {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return if (Build.VERSION.SDK_INT >= 33) packageManager.queryIntentActivities(i, PackageManager.ResolveInfoFlags.of(0))
        else @Suppress("DEPRECATION") packageManager.queryIntentActivities(i, 0)
    }

    /** Other Home apps, (label, package); One UI Home first. Settings' fallback screen isn't one. */
    private fun otherHomes(): List<Pair<String, String>> =
        homes().map { it.activityInfo }
            .filter { it.packageName != packageName && it.packageName != "com.android.settings" }
            .map { (it.loadLabel(packageManager)?.toString() ?: it.packageName) to it.packageName }
            .distinctBy { it.second }
            .sortedBy { if (it.second == ONE_UI_HOME) 0 else 1 }

    private fun currentHome(): String {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val r = if (Build.VERSION.SDK_INT >= 33) packageManager.resolveActivity(i, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
        else @Suppress("DEPRECATION") packageManager.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY)
        val a = r?.activityInfo ?: return "One UI Home"
        if (a.packageName == "android") return "none yet (Android asks next time you press Home)"
        return "${a.loadLabel(packageManager)} (${a.packageName})"
    }

    // ------------------------------------------------------------------ the screen

    private inner class BootView(ctx: Context) : View(ctx) {
        val lines: ArrayList<Line> get() = log
        var label = if (back) "BACK" else "BOOT"
            set(v) { field = v; invalidate() }
        var target = 0f
        private var shown = 0f
        private var phase = 0f
        private var press = 0f
        private var exit = 0f
        private val born = SystemClock.uptimeMillis()
        private var lastFrame = born

        private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val mono = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE; textSize = 10.5f.dp }
        private val monoB = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD); textSize = 10.5f.dp }
        private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.font(500); textSize = 14.dp }
        private val rect = RectF()
        private var grid: Bitmap? = null
        private var gridKey = 0
        private val gridPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        private var discR = -1f
        private var discShader: Shader? = null
        private var rimShader: Shader? = null
        private var fadeShader: Shader? = null
        private var fadeTop = -1f
        private var caption: StaticLayout? = null
        private var bx = 0f
        private var by = 0f
        private var br = 0f

        init {
            isClickable = true
            contentDescription = if (back) "Go back to One UI" else "Boot SONA"
        }

        fun snapTo(p: Float) {
            phase = p
            shown = target
            invalidate()
        }

        fun layoutTo(p: Float) {
            ValueAnimator.ofFloat(phase, p).apply {
                duration = Ui.ms(620)
                interpolator = Ui.springySoft
                addUpdateListener { phase = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        fun exitThen(done: () -> Unit) {
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = Ui.ms(520)
                interpolator = Ui.easeOut
                addUpdateListener { exit = it.animatedValue as Float; invalidate() }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) = done()
                })
                start()
            }
        }

        private fun pressTo(p: Float) {
            ValueAnimator.ofFloat(press, p).apply {
                duration = Ui.ms(if (p > press) 90 else 380)
                interpolator = if (p > press) Ui.easeOut else Ui.springy
                addUpdateListener { press = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        /** Tablets held sideways: button on the left, log on the right. */
        private var wide = false

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            wide = w > h * 1.1f && w > 700.dp
            val what = if (isTablet) "tablet" else "phone"
            val text = if (back) "Back to One UI Home. SONA stays installed: open it from the app drawer to boot again."
            else "Switches this $what to SONA: Home Screen, lock screen and Dynamic Island. The Go Back app undoes it."
            small.color = 0xFF8E8E93.toInt()
            caption = StaticLayout.Builder.obtain(text, 0, text.length, small, min(w - 72.dp, 440.dp).toInt().coerceAtLeast(1))
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setLineSpacing(3.dp, 1f).build()
            fadeTop = -1f
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            val canTap = state == State.IDLE || state == State.FAILED
            val inside = hypot(e.x - bx, e.y - by) < br * 1.2f
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> if (canTap && inside) pressTo(1f) else return false
                MotionEvent.ACTION_UP -> {
                    pressTo(0f)
                    if (canTap && inside) {
                        performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                        performClick()
                    }
                }
                MotionEvent.ACTION_CANCEL -> pressTo(0f)
            }
            return true
        }

        override fun performClick(): Boolean {
            super.performClick()
            begin()
            return true
        }

        private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val ins = rootWindowInsets?.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val top = (ins?.top ?: 0).toFloat()
            val bot = (ins?.bottom ?: 0).toFloat()
            val now = SystemClock.uptimeMillis()
            val t = (now - born) / 1000f
            val dt = ((now - lastFrame) / 1000f).coerceIn(0f, 0.05f)
            lastFrame = now
            shown += (target - shown) * min(1f, dt * 9f)
            val fade = 1f - exit
            val accent = Theme.accent

            c.drawColor(Color.BLACK)

            // a faint dot grid, a little brighter around the button
            val ph = phase
            val cy = if (wide) lerp(h * 0.56f, (top + h - bot) / 2f, ph) else lerp(h * 0.56f, top + 120.dp, ph)
            val cx = if (wide) lerp(w / 2f, w * 0.26f, ph) else w / 2f
            val r = lerp(100.dp, if (wide) 92.dp else 62.dp, ph) * (1f - 0.05f * press) * (1f + 0.35f * exit)
            bx = cx; by = cy; br = r
            val gk = Math.round(cy / 4f) * 4096 + Math.round(cx / 4f)
            if (grid == null || gridKey != gk || grid?.width != width || grid?.height != height) {
                gridKey = gk
                if (grid?.width != width || grid?.height != height) grid = Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8)
                val g = grid!!
                g.eraseColor(0)
                val gc = Canvas(g)
                val pitch = 18.dp
                var gy = pitch / 2f
                while (gy < h) {
                    var gx = (w % pitch) / 2f + pitch / 2f
                    while (gx < w) {
                        val d = hypot(gx - cx, gy - cy) / (h * 0.6f)
                        dot.color = Color.argb(((0.1f - d * 0.07f).coerceAtLeast(0.025f) * 255).toInt(), 255, 255, 255)
                        gc.drawCircle(gx, gy, 1.dp, dot)
                        gx += pitch
                    }
                    gy += pitch
                }
            }
            gridPaint.color = Color.WHITE
            gridPaint.alpha = (255 * fade).toInt()
            c.drawBitmap(grid!!, 0f, 0f, gridPaint)

            // logo, wordmark and the phone's name (idle only)
            val headA = ((1f - ph) * fade).coerceIn(0f, 1f)
            if (headA > 0.01f) {
                val ly = lerp(top + h * 0.12f, top + 30.dp, ph)
                Glyphs.draw(c, Glyph.LOGO, cx, ly + 28.dp, 64.dp, Color.argb((headA * 255).toInt(), 255, 255, 255), 2f)
                val wp = 5.dp
                DotMatrix.draw(c, if (back) "GO BACK" else "SONA", cx, ly + 70.dp, wp, Color.argb((headA * 255).toInt(), 255, 255, 255), align = Paint.Align.CENTER)
                small.color = Color.argb((headA * 160).toInt(), 255, 255, 255)
                small.textAlign = Paint.Align.CENTER
                c.drawText("$device · Android ${Build.VERSION.RELEASE}", cx, ly + 70.dp + 7 * wp + 26.dp, small)
                small.textAlign = Paint.Align.LEFT
            }

            // the button: a dark glass disc inside a ring of dots
            val count = 72
            val dotR = r * 0.032f
            val lit = when (state) {
                State.DONE -> 1f
                State.IDLE -> 0f
                else -> shown
            }
            val head = (t * 0.55f % 1f) * count
            for (i in 0 until count) {
                val a = -PI / 2 + 2 * PI * i / count
                val x = cx + (r * cos(a)).toFloat()
                val y = cy + (r * sin(a)).toFloat()
                val col = when {
                    state == State.IDLE || (state == State.FAILED && label != "OK") -> {
                        // a comet circling the ring while it waits for a tap
                        val behind = ((head - i) % count + count) % count
                        val k = (1f - behind / 16f).coerceIn(0f, 1f)
                        val base = if (state == State.FAILED) Theme.red else accent
                        if (k > 0f) mix(0x33FFFFFF, base, k) else 0x33FFFFFF
                    }
                    i < lit * count -> if (state == State.DONE) Color.WHITE else if (i >= lit * count - 2) accent else 0xF2FFFFFF.toInt()
                    else -> 0x2EFFFFFF
                }
                dot.color = withAlpha(col, fade)
                c.drawCircle(x, y, dotR * (if (col == accent) 1.25f else 1f), dot)
            }
            val dr = r * 0.8f
            if (dr != discR) {
                discR = dr
                discShader = RadialGradient(cx - dr * 0.35f, cy - dr * 0.45f, dr * 1.5f, intArrayOf(0xFF2A2A2D.toInt(), 0xFF111113.toInt(), 0xFF050506.toInt()), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
                rimShader = LinearGradient(cx - dr, cy - dr, cx + dr, cy + dr, 0x55FFFFFF, 0x0DFFFFFF, Shader.TileMode.CLAMP)
            }
            fill.shader = discShader
            fill.alpha = (255 * fade).toInt()
            c.drawCircle(cx, cy, dr, fill)
            fill.shader = null
            line.shader = rimShader
            line.strokeWidth = 1.2f.dp
            line.alpha = (255 * fade).toInt()
            c.drawCircle(cx, cy, dr - 0.6f.dp, line)
            line.shader = null
            val word = label.ifEmpty { "${Math.round(shown * 100)}%" }
            val wpitch = DotMatrix.fit(word, dr * 1.25f, dr * 0.42f)
            DotMatrix.draw(c, word, cx, cy - 3.5f * wpitch, wpitch, withAlpha(Color.WHITE, fade), align = Paint.Align.CENTER)

            // what the button does (idle only)
            val capA = ((1f - ph * 1.6f) * fade).coerceIn(0f, 1f)
            caption?.let { cap ->
                if (capA > 0.01f) {
                    small.color = Color.argb((capA * 150).toInt(), 255, 255, 255)
                    c.save()
                    c.translate((w - cap.width) / 2f, cy + 100.dp + 34.dp)
                    cap.draw(c)
                    c.restore()
                }
            }

            // the log
            if (ph > 0.01f) drawLog(c, w, h, top, bot, ph * fade, now)

            if (isAttachedToWindow && live) postInvalidateOnAnimation()
        }

        private fun drawLog(c: Canvas, w: Float, h: Float, top: Float, bot: Float, a: Float, now: Long) {
            // upright: under the button (at most 720dp wide); sideways: the right half
            val pl = if (wide) w * 0.5f else max(16.dp, (w - 720.dp) / 2f)
            val pr = if (wide) w - 24.dp else w - pl
            val pt = (if (wide) top + 24.dp else top + 120.dp + 62.dp + 30.dp) + (1f - a) * 40.dp
            val pb = h - bot - (if (wide) 24.dp else 16.dp)
            if (pb - pt < 80.dp) return
            rect.set(pl, pt, pr, pb)
            fill.shader = null
            fill.color = withAlpha(0xFF0C0C0E.toInt(), a)
            c.drawRoundRect(rect, 24.dp, 24.dp, fill)
            line.color = withAlpha(0x1FFFFFFF, a)
            line.strokeWidth = 1.dp
            c.drawRoundRect(rect, 24.dp, 24.dp, line)

            // header: file name, time
            val hx = pl + 16.dp
            val hy = pt + 26.dp
            mono.color = withAlpha(0xFF8E8E93.toInt(), a)
            mono.textAlign = Paint.Align.LEFT
            c.drawText(if (back) "goback.log" else "boot.log", hx, hy, mono)
            mono.textAlign = Paint.Align.RIGHT
            val secs = if (t0 == 0L) 0f else (min(now, lines.lastOrNull()?.born ?: now) - t0) / 1000f
            c.drawText(String.format(Locale.US, "%d lines · %.2f s", lines.size, secs), pr - 16.dp, hy, mono)
            mono.textAlign = Paint.Align.LEFT
            line.color = withAlpha(0x14FFFFFF, a)
            c.drawLine(pl, pt + 40.dp, pr, pt + 40.dp, line)

            val at = pt + 50.dp
            val ab = pb - 14.dp
            val lh = 16.dp
            val fit = ((ab - at) / lh).toInt().coerceAtLeast(1)
            val n = lines.size
            val first = max(0, n - fit)
            val newest = lines.lastOrNull()
            // new lines push the old ones up smoothly
            val slide = if (n > fit && newest != null) (1f - (now - newest.born) / 110f).coerceIn(0f, 1f) * lh else 0f
            c.save()
            c.clipRect(pl, at - 2.dp, pr, ab + 4.dp)
            val tx = hx
            val tagW = mono.measureText("[ WAIT ] ")
            val stampW = mono.measureText("[  0.000] ")
            for (i in max(0, first - 1) until n) {
                val l = lines[i]
                val y = at + (i - first + 1) * lh - 4.dp + slide
                val la = a * ((now - l.born) / 140f).coerceIn(0f, 1f)
                mono.color = withAlpha(0xFF48484A.toInt(), la)
                c.drawText(String.format(Locale.US, "[%7.3f]", l.t), tx, y, mono)
                var x = tx + stampW
                val (tag, tagCol) = when (l.tag) {
                    1 -> "[  OK  ]" to 0xFF30D158.toInt()
                    2 -> "[ WAIT ]" to 0xFFFFD60A.toInt()
                    3 -> "[ FAIL ]" to 0xFFFF453A.toInt()
                    4 -> "[  --  ]" to 0xFF8E8E93.toInt()
                    else -> "" to 0
                }
                if (tag.isNotEmpty()) {
                    monoB.color = withAlpha(tagCol, la)
                    c.drawText(tag, x, y, monoB)
                    x += tagW
                }
                val p = if (l.tag == 5) monoB else mono
                p.color = withAlpha(when (l.tag) {
                    5 -> Theme.accent
                    0 -> 0xFFAEAEB2.toInt()
                    4 -> 0xFF8E8E93.toInt()
                    else -> 0xFFF2F2F7.toInt()
                }, la)
                val room = pr - 14.dp - x
                val cut = p.breakText(l.text, true, room, null)
                val s = if (cut < l.text.length) l.text.substring(0, max(0, cut - 1)) + "…" else l.text
                c.drawText(s, x, y, p)
            }
            c.restore()

            // older lines fade out under the header
            if (fadeTop != at) {
                fadeTop = at
                fadeShader = LinearGradient(0f, at - 2.dp, 0f, at + 26.dp, 0xFF0C0C0E.toInt(), 0x000C0C0E, Shader.TileMode.CLAMP)
            }
            if (n > fit) {
                fill.shader = fadeShader
                fill.alpha = (255 * a).toInt()
                c.drawRect(pl + 1.dp, at - 2.dp, pr - 1.dp, at + 26.dp, fill)
                fill.shader = null
            }
        }

        private fun withAlpha(col: Int, a: Float) = Color.argb((Color.alpha(col) * a.coerceIn(0f, 1f)).toInt(), Color.red(col), Color.green(col), Color.blue(col))

        private fun mix(x: Int, y: Int, k: Float): Int {
            fun ch(s: Int) = ((x shr s and 0xFF) + ((y shr s and 0xFF) - (x shr s and 0xFF)) * k).toInt().coerceIn(0, 255)
            return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }
    }

    companion object {
        const val GO_BACK = "dev.mango.os.GoBack"
        private const val EXTRA_RESUME = "resume"
        private const val PENDING = "boot.pending"
        /** The log outlives one screen: Android can replace this screen while the Home app changes. */
        private val log = ArrayList<Line>()
        private var t0 = 0L
        @Volatile private var backWaiting = false

        /**
         * SONA's home screen came up. If that's because Android just made SONA the Home app in
         * the middle of a boot, bring the boot screen back to finish it. If a Go Back was left
         * half done (SONA is still Home), turn the lock screen and island back on.
         */
        fun onHomeResumed(a: Activity) {
            val sp = Prefs.sp
            if (!HomeSwitch.isDefault(a)) return
            if (sp.getBoolean(PENDING, false)) {
                a.startActivity(Intent(a, BootActivity::class.java).putExtra(EXTRA_RESUME, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            }
            if (!backWaiting && sp.contains(SAVED_LOCK)) restoreSaved(ArrayList())
        }

        private fun restoreSaved(out: MutableList<String>) {
            val sp = Prefs.sp
            if (sp.contains(SAVED_LOCK)) {
                if (sp.getBoolean(SAVED_LOCK, false) && !Prefs.lockEnabled) { Prefs.lockEnabled = true; out.add("Restored SONA lock screen") }
                sp.edit().remove(SAVED_LOCK).apply()
            }
            if (sp.contains(SAVED_ISLAND)) {
                if (sp.getBoolean(SAVED_ISLAND, true) && !Prefs.islandEnabled) { Prefs.islandEnabled = true; out.add("Restored Dynamic Island") }
                sp.edit().remove(SAVED_ISLAND).apply()
            }
        }
        private const val ONE_UI_HOME = "com.sec.android.app.launcher"
        private const val BOOTED = "booted"
        private const val SAVED_LOCK = "boot.savedLock"
        private const val SAVED_ISLAND = "boot.savedIsland"

        /** The Go Back icon exists only while SONA is the Home Screen. */
        fun setGoBack(ctx: Context, on: Boolean) {
            val pm = ctx.packageManager
            val cn = ComponentName(ctx.packageName, GO_BACK)
            val want = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            try {
                if (pm.getComponentEnabledSetting(cn) != want) pm.setComponentEnabledSetting(cn, want, PackageManager.DONT_KILL_APP)
            } catch (e: Exception) {
            }
        }

        fun syncGoBack(ctx: Context) = setGoBack(ctx, HomeSwitch.isDefault(ctx))
    }
}
