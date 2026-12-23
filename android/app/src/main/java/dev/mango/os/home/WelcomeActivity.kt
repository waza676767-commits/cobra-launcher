package dev.mango.os.home

import android.app.Activity
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.mango.os.core.Prefs
import dev.mango.os.core.Theme
import dev.mango.os.core.Ui
import dev.mango.os.core.dp
import dev.mango.os.core.dpi
import dev.mango.os.data.NotificationHub
import dev.mango.os.gfx.Backdrop
import dev.mango.os.gfx.Glyph
import dev.mango.os.gfx.Glyphs
import dev.mango.os.island.IslandService
import dev.mango.os.settings.Group
import dev.mango.os.settings.Kit
import dev.mango.os.core.fitOrientation

/**
 * First-run setup, like an iPhone's: three optional switches (Home Screen, Notifications,
 * Dynamic Island), each ticked off as it's done, plus plain steps for Android's
 * "Restricted setting" block that APK apps hit. Nothing here asks to turn off protection.
 */
class WelcomeActivity : Activity() {
    private lateinit var list: LinearLayout
    private lateinit var root: FrameLayout
    private var triedNotif = false
    private var triedIsland = false
    private val onWall: () -> Unit = { root.invalidate() }
    private val onIsland: () -> Unit = { if (!isFinishing) build() }
    private var snap: android.content.BroadcastReceiver? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fitOrientation()
        Theme.update(this)
        window.setDecorFitsSystemWindows(false)
        val dst = RectF()
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        root = object : FrameLayout(this) {
            init { setWillNotDraw(false) }
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                // tablets: a readable centred column instead of edge-to-edge rows
                (getChildAt(0)?.layoutParams as? LayoutParams)?.let {
                    it.width = if (MeasureSpec.getSize(widthMeasureSpec) > 720.dpi) 640.dpi else LayoutParams.MATCH_PARENT
                    it.gravity = android.view.Gravity.CENTER_HORIZONTAL
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
            override fun onDraw(c: Canvas) {
                val b = Backdrop.blurred
                if (b != null) {
                    Backdrop.cover(b, width, height, dst)
                    c.drawBitmap(b, null, dst, paint)
                    c.drawColor(0x8C000000.toInt())
                } else c.drawColor(Color.BLACK)
            }
        }
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; clipToPadding = false; overScrollMode = View.OVER_SCROLL_NEVER }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        root.setOnApplyWindowInsetsListener { _, ins ->
            val i = ins.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            scroll.setPadding(0, i.top + 28.dpi, 0, i.bottom + 24.dpi)
            ins
        }
        setContentView(root)
        window.insetsController?.setSystemBarsAppearance(0,
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
        Backdrop.ensure(this)
        Backdrop.listen(onWall)
        IslandService.listen(onIsland)
        list.alpha = 0f
        list.translationY = 24.dp
        list.animate().alpha(1f).translationY(0f).setDuration(Ui.ms(380)).setInterpolator(Ui.easeOut).start()
        snap = dev.mango.os.core.DebugSnap.attach(this, "welcome")
    }

    override fun onDestroy() {
        dev.mango.os.core.DebugSnap.detach(this, snap)
        Backdrop.unlisten(onWall)
        IslandService.unlisten(onIsland)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        build()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = finishSetup()

    private fun finishSetup() {
        Prefs.onboarded = true
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, android.R.anim.fade_out)
    }

    private fun build() {
        list.removeAllViews()
        val kit = Kit(this)
        val home = HomeSwitch.isDefault(this)
        val notif = NotificationHub.hasAccess(this)
        val island = IslandService.running
        val all = home && notif && island

        list.addView(object : View(this) {
            override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), 84.dpi)
            override fun onDraw(c: Canvas) = Glyphs.draw(c, Glyph.LOGO, width / 2f, height / 2f, 72.dp, Color.WHITE, 2f)
        })
        list.addView(kit.text(if (all) "You're All Set" else "Welcome to SONA", 32.dp, Color.WHITE, 700).apply {
            gravity = Gravity.CENTER; setPadding(24.dpi, 14.dpi, 24.dpi, 10.dpi)
        })
        list.addView(kit.text(
            if (all) "Everything is turned on. Enjoy SONA."
            else "Three quick steps so everything works. Each one is optional, and you can change it later in SONA Control.",
            15.dp, 0xD9FFFFFF.toInt()
        ).apply { gravity = Gravity.CENTER; setPadding(36.dpi, 0, 36.dpi, 22.dpi); setLineSpacing(0f, 1.2f) })

        val g = Group(kit, kit.groupBox())
        g.add(kit.row("Home Screen", Glyph.HOME, 0xFF5856D6.toInt(), subtitle = "Use SONA instead of One UI Home. You can switch back anytime.",
            accessory = action(home, "Set") { HomeSwitch.makeDefault(this) }), 60.dpi)
        g.add(kit.row("Notifications", Glyph.BELL, 0xFFFF453A.toInt(), subtitle = "Lock screen, icon badges, music, and calls and messages in the Dynamic Island.",
            accessory = action(notif, "Allow") { triedNotif = true; NotificationHub.requestAccess(this) }), 60.dpi)
        g.add(kit.row("Dynamic Island", Glyph.ISLAND, 0xFF48484A.toInt(), subtitle = "Calls, music, timers and alerts around the camera. SONA can't read your screen.",
            accessory = action(island, "Turn On") { triedIsland = true; IslandService.openSettings(this) }), 60.dpi)
        list.addView(g.box, margins())

        if (!notif || !island) {
            val blocked = (triedNotif && !notif) || (triedIsland && !island)
            list.addView(kit.text((if (blocked) "Blocked by Android?" else "If Android blocks a switch").uppercase(), 13.dp, 0xB3FFFFFF.toInt(), 600).apply {
                setPadding(36.dpi, 26.dpi, 36.dpi, 8.dpi)
            })
            val help = Group(kit, kit.groupBox())
            help.add(kit.text(
                "Android protects Notification Access and Accessibility for apps installed from an APK file. " +
                    "If you see “Restricted setting” or “App access denied”:\n\n" +
                    "1.  Tap Close.\n" +
                    "2.  Tap Open App Info below.\n" +
                    "3.  Tap ⋮ (top-right) › Allow restricted settings, and confirm.\n" +
                    "4.  Come back here and tap Allow or Turn On again.\n\n" +
                    "You only do this once. Nothing needs to be turned off.",
                15.dp, Theme.text
            ).apply { setPadding(16.dpi, 14.dpi, 16.dpi, 14.dpi); setLineSpacing(0f, 1.2f) })
            help.add(kit.row("Open App Info", titleColor = Theme.accent) {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            })
            list.addView(help.box, margins())
        }

        val done = TextView(this).apply {
            text = if (all) "Done" else "Continue"
            setTextColor(Color.WHITE)
            textSize = 17f
            typeface = Ui.font(600)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { cornerRadius = 27.dp; setColor(Theme.accent) }
            setOnClickListener { finishSetup() }
        }
        list.addView(done, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 54.dpi).apply {
            leftMargin = 24.dpi; rightMargin = 24.dpi; topMargin = 30.dpi
        })
        if (!all) list.addView(kit.text("You can finish this later in SONA Control.", 13.dp, 0x99FFFFFF.toInt()).apply {
            gravity = Gravity.CENTER; setPadding(24.dpi, 12.dpi, 24.dpi, 0)
        })
    }

    private fun margins() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        leftMargin = 16.dpi; rightMargin = 16.dpi
    }

    /** A blue pill button, or a green tick once that step is done. */
    private fun action(done: Boolean, label: String, run: () -> Unit): View =
        if (done) object : View(this) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Theme.green }
            override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(28.dpi, 28.dpi)
            override fun onDraw(c: Canvas) {
                c.drawCircle(width / 2f, height / 2f, width / 2f, p)
                Glyphs.draw(c, Glyph.CHECK, width / 2f, height / 2f, 18.dp, Color.WHITE, 3f)
            }
        } else TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Ui.font(600)
            setPadding(16.dpi, 7.dpi, 16.dpi, 7.dpi)
            background = GradientDrawable().apply { cornerRadius = 18.dp; setColor(Theme.accent) }
            setOnClickListener { run() }
        }

    companion object {
        /** Shown on first launch, and from Settings › Finish Setting Up. */
        fun open(a: Activity) {
            a.startActivity(Intent(a, WelcomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
            @Suppress("DEPRECATION") a.overridePendingTransition(android.R.anim.fade_in, 0)
        }
    }
}
