package dev.mango.os.settings

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import dev.mango.os.BuildConfig
import dev.mango.os.core.MangoDialog
import dev.mango.os.core.Prefs
import dev.mango.os.core.Theme
import dev.mango.os.core.Ui
import dev.mango.os.core.dp
import dev.mango.os.core.dpi
import dev.mango.os.data.AppRepository
import dev.mango.os.data.NotificationHub
import dev.mango.os.island.IslandService
import dev.mango.os.data.WeatherRepo
import dev.mango.os.gfx.Backdrop
import dev.mango.os.gfx.Glyph
import dev.mango.os.gfx.IconFactory
import dev.mango.os.gfx.WallpaperArt
import dev.mango.os.home.HomeActivity
import dev.mango.os.home.HomeSwitch
import dev.mango.os.lock.LockController
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import dev.mango.os.core.fitOrientation
import dev.mango.os.core.isTablet

/** Mango Settings: grouped iOS-style lists over a frosted copy of the wallpaper. */
class SettingsActivity : Activity() {
    private var snapReceiver: android.content.BroadcastReceiver? = null
    private lateinit var root: FrameLayout
    private lateinit var sheet: Sheet
    private val stack = ArrayList<ScreenView>()
    private var insets = android.graphics.Insets.NONE
    private var closing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fitOrientation()
        Theme.update(this)
        window.setDecorFitsSystemWindows(false)
        // the home screen stays visible above the sheet, like an iOS modal sheet
        root = object : FrameLayout(this) {
            init { setWillNotDraw(false) }
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                // tablets: a centred sheet, not a 1280dp-wide list
                val full = MeasureSpec.getSize(widthMeasureSpec)
                val lp = sheet.layoutParams as LayoutParams
                lp.width = if (isTablet && full > 760.dpi) min(full - 48.dpi, 700.dpi) else LayoutParams.MATCH_PARENT
                lp.gravity = android.view.Gravity.CENTER_HORIZONTAL
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
            override fun onDraw(c: Canvas) {
                val k = (1f - sheet.translationY / height.coerceAtLeast(1)).coerceIn(0f, 1f)
                c.drawColor(Color.argb((110 * k).toInt(), 0, 0, 0))
            }
        }
        sheet = Sheet()
        root.addView(sheet, FrameLayout.LayoutParams(-1, -1))
        root.setOnClickListener { close() }
        root.setOnApplyWindowInsetsListener { _, ins ->
            insets = ins.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            (sheet.layoutParams as FrameLayout.LayoutParams).topMargin = insets.top + 10.dpi
            sheet.requestLayout()
            stack.forEach { it.applyInsets() }
            ins
        }
        setContentView(root)
        window.insetsController?.setSystemBarsAppearance(0,
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
        Backdrop.ensure(this)
        Backdrop.listen(onWall)
        push("main", animate = false)
        intent.getStringExtra(EXTRA_SECTION)?.let { push(it, animate = false) }
        snapReceiver = dev.mango.os.core.DebugSnap.attach(this, "settings")
        // slide the sheet up
        sheet.translationY = resources.displayMetrics.heightPixels.toFloat()
        sheet.post { sheet.slide(0f, 0f) }
    }

    override fun onDestroy() {
        dev.mango.os.core.DebugSnap.detach(this, snapReceiver)
        Backdrop.unlisten(onWall)
        super.onDestroy()
    }

    private val onWall: () -> Unit = { sheet.invalidate() }

    override fun onResume() {
        super.onResume()
        dev.mango.os.core.FrameBoost.attach(this)
        stack.lastOrNull()?.rebuild()
    }

    override fun onPause() {
        super.onPause()
        dev.mango.os.core.FrameBoost.detach(this)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (stack.size > 1) pop() else close()
    }

    /** Slide the sheet down, then leave. */
    private fun close() {
        if (closing) return
        closing = true
        sheet.slide(sheet.height.toFloat(), 0f) {
            finish()
            if (Build.VERSION.SDK_INT >= 34) overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
            else @Suppress("DEPRECATION") overridePendingTransition(0, 0)
        }
    }

    /**
     * The rounded glass sheet: frosted wallpaper, grabber on top, drag the top bar down to close.
     */
    @SuppressLint("ViewConstructor")
    private inner class Sheet : FrameLayout(this@SettingsActivity) {
        private val p = Paint(Paint.FILTER_BITMAP_FLAG)
        private val grab = Paint(Paint.ANTI_ALIAS_FLAG)
        private val dst = android.graphics.RectF()
        private val spring = dev.mango.os.core.Spring(560f, 0.94f, 0.5f)
        private var downY = 0f
        private var dragging = false
        private var tracker: android.view.VelocityTracker? = null
        private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
        private var after: (() -> Unit)? = null

        init {
            setWillNotDraw(false)
            isClickable = true
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height + 60.dpi, 28.dp)
                }
            }
            spring.onUpdate = { v -> translationY = v; root.invalidate() }
            spring.onEnd = { after?.invoke(); after = null }
        }

        fun slide(to: Float, velocity: Float, then: (() -> Unit)? = null) {
            after = then
            spring.setValue(translationY)
            spring.animateTo(to, velocity)
        }

        override fun onDraw(c: Canvas) {
            val b = Backdrop.blurred
            val loc = IntArray(2)
            getLocationInWindow(loc)
            // frosted wallpaper lined up with the screen, then a tint
            if (b != null && !Theme.reduceTransparency) {
                Backdrop.cover(b, rootView.width, rootView.height, dst)
                dst.offset(-loc[0].toFloat(), -loc[1].toFloat())
                c.drawBitmap(b, null, dst, p)
            } else c.drawColor(if (Theme.dark) Color.BLACK else 0xFFF2F2F7.toInt())
            c.drawColor(if (Theme.dark) 0xC7000000.toInt() else 0xD1F2F2F7.toInt())
            grab.color = if (Theme.dark) 0x66FFFFFF else 0x40000000
            val gw = 36.dp
            c.drawRoundRect(width / 2f - gw / 2f, 6.dp, width / 2f + gw / 2f, 11.dp, 3.dp, 3.dp, grab)
        }

        override fun onInterceptTouchEvent(ev: android.view.MotionEvent): Boolean {
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { downY = ev.rawY; dragging = false }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val inBar = ev.y < 56.dp
                    val atTop = stack.lastOrNull()?.scroll?.canScrollVertically(-1) == false
                    if (!dragging && ev.rawY - downY > slop * 1.5f && (inBar || atTop)) {
                        dragging = true
                        downY = ev.rawY
                        return true
                    }
                }
            }
            return dragging
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(ev: android.view.MotionEvent): Boolean {
            if (tracker == null) tracker = android.view.VelocityTracker.obtain()
            tracker?.addMovement(ev)
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_MOVE -> if (dragging) {
                    dev.mango.os.core.FrameBoost.ping()
                    translationY = (ev.rawY - downY).coerceAtLeast(0f)
                    root.invalidate()
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    tracker?.computeCurrentVelocity(1000)
                    val vy = tracker?.yVelocity ?: 0f
                    tracker?.recycle(); tracker = null
                    if (dragging) {
                        if (translationY > height * 0.25f || vy > 1200.dp) close() else slide(0f, vy)
                    }
                    dragging = false
                }
            }
            return true
        }
    }

    // ------------------------------------------------------------------ navigation

    private fun push(id: String, animate: Boolean = true) {
        val prev = stack.lastOrNull()
        val s = ScreenView(id, stack.isNotEmpty())
        stack.add(s)
        sheet.addView(s, FrameLayout.LayoutParams(-1, -1))
        s.rebuild()
        dev.mango.os.core.FrameBoost.ping()
        if (animate && !Theme.reduceMotion) {
            s.translationX = sheet.width.toFloat()
            s.animate().translationX(0f).setDuration(Ui.ms(290)).setInterpolator(Ui.easeOut).withLayer().start()
            prev?.animate()?.translationX(-sheet.width * 0.3f)?.alpha(0.4f)?.setDuration(Ui.ms(290))?.setInterpolator(Ui.easeOut)?.withLayer()?.withEndAction { prev.visibility = View.INVISIBLE }?.start()
        } else prev?.visibility = View.INVISIBLE
    }

    private fun pop() {
        if (stack.size <= 1) return
        val top = stack.removeAt(stack.size - 1)
        val prev = stack.last()
        prev.visibility = View.VISIBLE
        prev.rebuild()
        dev.mango.os.core.FrameBoost.ping()
        if (Theme.reduceMotion) {
            sheet.removeView(top); prev.translationX = 0f; prev.alpha = 1f
            return
        }
        prev.animate().translationX(0f).alpha(1f).setDuration(Ui.ms(270)).setInterpolator(Ui.easeOut).withLayer().start()
        top.animate().translationX(sheet.width.toFloat()).setDuration(Ui.ms(270)).setInterpolator(Ui.easeOut).withLayer().withEndAction { sheet.removeView(top) }.start()
    }

    private fun refresh() = stack.lastOrNull()?.rebuild()

    @SuppressLint("ViewConstructor")
    private inner class ScreenView(val id: String, val canGoBack: Boolean) : FrameLayout(this@SettingsActivity) {
        val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false; clipToPadding = false }
        private val bar = FrameLayout(context)
        private val small = TextView(context)
        private var title = ""

        init {
            addView(scroll, LayoutParams(-1, -1))
            if (canGoBack) {
                val back = BackButton(context)
                back.setOnClickListener { pop() }
                bar.addView(back, LayoutParams(40.dpi, 40.dpi, Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = 14.dpi })
            } else {
                // "Done" like the iOS sheet
                val done = TextView(context).apply {
                    text = "Done"
                    setTextColor(Theme.accent)
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, 17.dp)
                    typeface = Ui.font(600)
                    setPadding(16.dpi, 10.dpi, 20.dpi, 10.dpi)
                    setOnClickListener { close() }
                }
                bar.addView(done, LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL))
            }
            small.setTextColor(Theme.text)
            small.setTextSize(TypedValue.COMPLEX_UNIT_PX, 17.dp)
            small.typeface = Ui.font(600)
            small.alpha = 0f
            bar.addView(small, LayoutParams(-2, -2, Gravity.CENTER))
            addView(bar, LayoutParams(-1, 56.dpi))
            scroll.setOnScrollChangeListener { _, _, y, _, _ -> small.alpha = ((y - 30.dp) / 30.dp).coerceIn(0f, 1f) }
            applyInsets()
        }

        fun applyInsets() {
            (bar.layoutParams as LayoutParams).topMargin = 8.dpi
            bar.requestLayout()
            scroll.setPadding(0, 60.dpi, 0, insets.bottom + 60.dpi)
        }

        fun rebuild() {
            val y = scroll.scrollY
            scroll.removeAllViews()
            val page = build(id)
            title = page.title
            small.text = title
            scroll.addView(page.body)
            scroll.post { scroll.scrollTo(0, y) }
        }
    }

    // ------------------------------------------------------------------ screens

    private fun build(id: String): Page = when (id) {
        "appearance" -> appearance()
        "wallpaper" -> wallpaper()
        "icons" -> icons()
        "home" -> homeScreen()
        "widgets", "weather" -> widgets()
        "city" -> city()
        "lock" -> lock()
        "notifications" -> notifications()
        "motion" -> motion()
        "island" -> island()
        "hidden" -> hidden()
        "about" -> about()
        else -> main()
    }

    private val purple = 0xFF5E5CE6.toInt()
    private val blue = 0xFF0A84FF.toInt()
    private val teal = 0xFF30B0C7.toInt()
    private val pink = 0xFFFF375F.toInt()
    private val indigo = 0xFF5856D6.toInt()
    private val green = 0xFF30D158.toInt()
    private val orange = 0xFFFF9F0A.toInt()
    private val red = 0xFFFF453A.toInt()
    private val gray = 0xFF8E8E93.toInt()

    private fun main(): Page {
        val p = Page(this, "Control")
        val isDefault = HomeSwitch.isDefault(this)
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val firstOther = p.body.childCount + 2
        p.view(SearchField { q -> showSearch(p.body, results, firstOther, q) }, 16.dpi)
        p.view(results, 0)
        p.group {
            add(MangoCard(this@SettingsActivity).apply { setOnClickListener { push("about") } })
        }
        val todo = listOf(!isDefault, !NotificationHub.hasAccess(this), !IslandService.running).count { it }
        if (todo > 0) {
            p.group {
                add(kit.row("Finish Setting Up", Glyph.HOME, green, subtitle = if (todo == 1 && !isDefault) "Make SONA your Home Screen" else if (todo == 1) "1 step left" else "$todo steps left", chevron = true,
                    accessory = Badge(this@SettingsActivity, "$todo")) { dev.mango.os.home.WelcomeActivity.open(this@SettingsActivity) }, 60.dpi)
            }
        }
        p.group(footer = "Opens Android's “Default home app” list: pick One UI Home to go back, or SONA to come back. The Go Back app does it in one tap and also turns SONA's lock screen and Dynamic Island off until you boot again. There is also a “Switch Home” Quick Settings tile.") {
            nav("Switch Home Screen", Glyph.SWAP, indigo, if (isDefault) "SONA" else "One UI Home") { HomeSwitch.openPicker(this@SettingsActivity) }
            if (!isDefault) nav("Try SONA Now", Glyph.SPARKLES, purple, null, "Opens SONA without changing your default") {
                startActivity(Intent(this@SettingsActivity, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        p.group {
            nav("Appearance", Glyph.APPEARANCE, blue, mapOf("dark" to "Dark", "light" to "Light", "auto" to "Automatic")[Prefs.appearance]) { push("appearance") }
            nav("Wallpaper", Glyph.FLOWER, teal, wallpaperName()) { push("wallpaper") }
            nav("App Icons", Glyph.GRID, pink, styleName(Prefs.iconStyle)) { push("icons") }
            nav("Home Screen", if (isTablet) Glyph.GRID else Glyph.PHONE, indigo, gridLabel()) { push("home") }
            nav("Widgets", Glyph.WIDGETS, blue) { push("widgets") }
            nav("Lock Screen", Glyph.LOCK, purple, if (Prefs.lockEnabled) "On" else "Off") { push("lock") }
            nav("Dynamic Island", Glyph.ISLAND, 0xFF48484A.toInt(), if (!IslandService.running) "Off" else if (Prefs.islandEnabled) "On" else "Off") { push("island") }
            nav("Notifications", Glyph.BELL, red, if (NotificationHub.hasAccess(this@SettingsActivity)) null else "Needs access") { push("notifications") }
        }
        p.group {
            nav("Motion & Battery", Glyph.BATTERY, green) { push("motion") }
            nav("Hidden Apps", Glyph.EYE_SLASH, gray, Prefs.hidden.size.takeIf { it > 0 }?.toString()) { push("hidden") }
            nav("About SONA", Glyph.INFO, gray) { push("about") }
        }
        return p
    }

    /** Every settings page and the words that should find it. */
    private val index = listOf(
        Triple("Appearance", "dark light mode theme automatic night", "appearance"),
        Triple("Wallpaper", "background photo picture phone wallpaper flicker", "wallpaper"),
        Triple("App Icons", "icon style colourful colorful dark clear glass tinted size names labels", "icons"),
        Triple("Custom Icons & Names", "rename custom icon name mathy change", "icons"),
        Triple("Home Screen", "grid rows columns dock layout gestures swipe search reset", "home"),
        Triple("GUI Scale", "size bigger smaller zoom scale text", "home"),
        Triple("Widgets", "weather clock calendar battery batteries add widget", "widgets"),
        Triple("Weather Location", "city location units celsius fahrenheit", "widgets"),
        Triple("Lock Screen", "lock clock notifications fingerprint unlock flashlight camera previews", "lock"),
        Triple("Notifications", "badges dots numbers access", "notifications"),
        Triple("Dynamic Island", "island pill camera live activities calls music timer silent focus charging notch move resize size", "island"),
        Triple("Motion & Battery", "animation speed reduce motion transparency power saving smooth 120 motion blur", "motion"),
        Triple("Hidden Apps", "hide hidden show", "hidden"),
        Triple("About SONA", "version restart", "about")
    )

    private fun showSearch(body: LinearLayout, results: LinearLayout, firstOther: Int, q: String) {
        val query = q.trim().lowercase()
        for (i in firstOther until body.childCount) body.getChildAt(i).visibility = if (query.isEmpty()) View.VISIBLE else View.GONE
        results.removeAllViews()
        if (query.isEmpty()) return
        val kit = Kit(this)
        val hits = index.filter { (t, words, _) -> t.lowercase().contains(query) || words.split(' ').any { it.startsWith(query) } }
        val box = kit.groupBox()
        val g = Group(kit, box)
        if (hits.isEmpty()) g.row("No results for “$q”", titleColor = Theme.text2)
        for ((t, _, page) in hits) g.nav(t, null, 0) { push(page) }
        results.addView(box, LinearLayout.LayoutParams(-1, -2).apply { leftMargin = 16.dpi; rightMargin = 16.dpi; topMargin = 12.dpi })
    }

    /** Rounded "Search" field under the big title, like iOS Settings. */
    @SuppressLint("ViewConstructor")
    private inner class SearchField(onQuery: (String) -> Unit) : LinearLayout(this@SettingsActivity) {
        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 22.dp; setColor(Theme.fill) }
            setPadding(14.dpi, 0, 14.dpi, 0)
            addView(object : View(context) {
                override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(22.dpi, 22.dpi)
                override fun onDraw(c: Canvas) = dev.mango.os.gfx.Glyphs.draw(c, Glyph.SEARCH, width / 2f, height / 2f, 18.dp, Theme.text2, 2.4f)
            })
            val field = EditText(context).apply {
                hint = "Search"
                setHintTextColor(Theme.text2)
                setTextColor(Theme.text)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, 17.dp)
                background = null
                isSingleLine = true
                imeOptions = EditorInfo.IME_ACTION_SEARCH
                setPadding(10.dpi, 0, 0, 0)
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun afterTextChanged(e: Editable?) = onQuery(e?.toString().orEmpty())
                })
            }
            addView(field, LayoutParams(0, 44.dpi, 1f))
        }
    }

    private fun wallpaperName() = when {
        Prefs.wallpaper.startsWith("custom") -> "Photo"
        Prefs.wallpaper == "liquid" -> "Liquid"
        else -> WallpaperArt.find(Prefs.wallpaper).name
    }
    private fun styleName(s: String) = mapOf("sona" to "SONA Glass", "colorful" to "Original", "mono" to "Mono", "dark" to "Dark", "clear" to "Clear", "tinted" to "Tinted")[s] ?: s

    private fun appearance(): Page {
        val p = Page(this, "Appearance")
        val opts = listOf("light", "dark", "auto")
        p.group(footer = "Automatic follows One UI's dark mode. Dark uses less battery on the A56's AMOLED screen.") {
            segmented(listOf("Light", "Dark", "Automatic"), opts.indexOf(Prefs.appearance).coerceAtLeast(0)) { i ->
                Prefs.appearance = opts[i]
                Theme.update(this@SettingsActivity)
                recreate()
            }
        }
        val mats = listOf("frosted", "liquid", "solid")
        p.group("Material", footer = "Frosted is clean, calm glass that blurs your wallpaper (recommended). Liquid bends light at the edges like iOS 26. Solid has no transparency and is lightest on battery.") {
            segmented(listOf("Frosted", "Liquid", "Solid"), mats.indexOf(Prefs.material).coerceAtLeast(0)) { i ->
                Prefs.material = mats[i]
                Theme.update(this@SettingsActivity)
                recreate()
            }
        }
        p.group("Accent Colour", footer = "Used for switches, selections, the clock's seconds and highlights across SONA.") {
            view(AccentPicker())
        }
        p.group(footer = "Turn this on for solid panels everywhere (a little lighter on battery).") {
            toggle("Reduce Transparency", Prefs.reduceTransparency) { Prefs.reduceTransparency = it; Theme.update(this@SettingsActivity); root.invalidate() }
        }
        return p
    }

    private fun wallpaper(): Page {
        val p = Page(this, "Wallpaper")
        val grid = WallpaperGrid()
        p.view(grid, 12.dpi)
        p.group {
            nav("Choose from Photos", Glyph.PHOTO, blue) { pickPhoto() }
            toggle("Use as Phone Wallpaper", Prefs.wallpaperSync, Glyph.FLOWER, teal,
                "Recommended. Stops the flash when you close an app, and matches One UI's lock screen and AOD") {
                Prefs.wallpaperSync = it
                if (it) Backdrop.syncSystem(this@SettingsActivity) else Backdrop.checkSystem(this@SettingsActivity)
            }
        }
        return p
    }

    private fun icons(): Page {
        val p = Page(this, "App Icons")
        val styles = listOf(
            "sona" to "Frosted white symbols on black glass tiles",
            "colorful" to "Every app in its own colours. Easiest to find",
            "mono" to "Monochrome symbols on graphite tiles, Nothing style",
            "dark" to "Dark tiles, easier on the eyes at night",
            "clear" to "Glass tiles with clean, monochrome symbols",
            "tinted" to "One colour of your choice"
        )
        p.group {
            for ((id, desc) in styles) {
                add(IconStyleRow(id, styleName(id), desc, Prefs.iconStyle == id) { Prefs.iconStyle = id; refresh() })
            }
        }
        if (Prefs.iconStyle == "tinted") {
            p.group("Tint") { view(TintPicker()) }
        }
        p.group {
            slider("Icon Size", 0.8f, 1.2f, Prefs.iconScale, 0.05f, { "${(it * 100).roundToInt()}%" }) { Prefs.iconScale = it }
            toggle("Show App Names", Prefs.labels) { Prefs.labels = it }
        }
        val mathy = dev.mango.os.data.Overrides.mathyInstalled(this)
        val custom = dev.mango.os.data.Overrides.looks.size
        p.group("Custom Icons & Names", footer = "Rename any app and give it your own icon (emoji, letters, a photo or another app's icon) in Mathy. SONA shows it on the Home Screen, in folders, the App Library and Search. Tip: long-press an app › Change Icon & Name.") {
            if (mathy) nav("Open Mathy", Glyph.PENCIL, 0xFF3A5BF0.toInt(), if (custom > 0) "$custom changed" else null) {
                packageManager.getLaunchIntentForPackage(dev.mango.os.data.Overrides.MATHY)?.let { startActivity(it) }
            } else nav("Get Mathy", Glyph.PENCIL, 0xFF3A5BF0.toInt(), "Not installed") {
                try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(HomeActivity.MATHY_URL))) } catch (e: Exception) {}
            }
        }
        return p
    }

    /** Columns × rows as the home screen shows them upright (tablets: one more column). */
    private fun gridLabel(): String {
        if (!isTablet) return "${Prefs.columns}×${Prefs.rows}"
        val c = Prefs.columns.coerceIn(3, 6) + 1
        return "$c×${max(Prefs.rows.coerceIn(4, 8), c)}"
    }

    private fun homeScreen(): Page {
        val p = Page(this, "Home Screen")
        // tablets add a column and turn the grid with the screen (see Geometry)
        val extra = if (isTablet) 1 else 0
        val foot = if (isTablet) "On a tablet the grid turns with the screen: ${gridLabel()} upright, the other way round sideways, so a page keeps the same apps. Apps that don't fit move to the next page."
            else "6 rows fits the Galaxy A56's tall 20:9 screen like an iPhone. Apps that don't fit move to the next page."
        p.group("Layout", footer = foot) {
            segmented(listOf("${4 + extra} columns", "${5 + extra} columns"), if (Prefs.columns >= 5) 1 else 0, "Columns") { Prefs.columns = if (it == 1) 5 else 4 }
            segmented(listOf("5 rows", "6 rows", "7 rows"), (Prefs.rows - 5).coerceIn(0, 2), "Rows") { Prefs.rows = it + 5 }
        }
        p.group("Size", footer = "GUI Scale makes everything in SONA bigger or smaller: icons, text, widgets, dock and menus.") {
            slider("GUI Scale", 0.8f, 1.2f, Prefs.uiScale, 0.05f, { "${(it * 100).roundToInt()}%" }) { Prefs.uiScale = it; Theme.update(this@SettingsActivity); recreate() }
            slider("Icon Size", 0.8f, 1.2f, Prefs.iconScale, 0.05f, { "${(it * 100).roundToInt()}%" }) { Prefs.iconScale = it }
            toggle("Show App Names", Prefs.labels) { Prefs.labels = it }
        }
        p.group("Dock") {
            toggle("Show Dock", Prefs.dock) { Prefs.dock = it; refresh() }
            if (Prefs.dock) segmented(listOf("4 apps", "5 apps"), if (Prefs.dockCount >= 5) 1 else 0, "Dock size") { Prefs.dockCount = if (it == 1) 5 else 4 }
        }
        p.group("Gestures") {
            toggle("Search Button", Prefs.searchPill, subtitle = "The “Search” pill above the dock (shows page dots while swiping)") { Prefs.searchPill = it }
            toggle("Swipe Down to Search", Prefs.swipeDown == "search", subtitle = "Pull down anywhere on the Home Screen to find an app") { Prefs.swipeDown = if (it) "search" else "none" }
        }
        p.group {
            button("Edit Home Screen") { openHome("edit") }
            button("Add a Widget") { openHome("widgets") }
            button("Reset Home Screen Layout", Theme.red) {
                MangoDialog.show(this@SettingsActivity, "Reset Home Screen?", "Your pages, folders and widgets go back to the default layout.", listOf(
                    MangoDialog.Action("Cancel"),
                    MangoDialog.Action("Reset", MangoDialog.Style.DESTRUCTIVE) { Prefs.layoutReset = System.currentTimeMillis() }
                ))
            }
        }
        return p
    }

    private fun openHome(action: String) {
        startActivity(Intent(this, HomeActivity::class.java).putExtra(HomeActivity.EXTRA_ACTION, action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    private fun widgets(): Page {
        val p = Page(this, "Widgets")
        p.group(footer = "SONA has Dot Clock, Weather, Music, Clock, Calendar and Batteries widgets in several sizes, and can show widgets from your other apps too. Long-press the Home Screen and tap + to add one.") {
            button("Add a Widget") { openHome("widgets") }
        }
        p.group("Weather", footer = "Weather from Open-Meteo. Updates at most every 30 minutes, and only while a weather widget is on screen. Automatic uses your time zone's city, so SONA needs no location permission.") {
            toggle("Automatic City", Prefs.weatherUseLocation, Glyph.LOCATION, blue, if (Prefs.weatherUseLocation && Prefs.weatherAutoCity.isNotEmpty()) Prefs.weatherAutoCity else null) { on ->
                Prefs.weatherUseLocation = on
                Prefs.weatherTime = 0L
                WeatherRepo.refreshIfStale(this@SettingsActivity, force = true)
            }
            // picking a city switches Automatic off, so while it's on this row just offers the choice
            nav("City", Glyph.CLOUD_SUN, teal, if (Prefs.weatherUseLocation) "Choose" else Prefs.weatherCity.ifEmpty { "Not set" }) { push("city") }
            segmented(listOf("°C", "°F"), if (Prefs.weatherUnit == "f") 1 else 0, "Units") { Prefs.weatherUnit = if (it == 1) "f" else "c" }
            button("Refresh Now") {
                WeatherRepo.refreshIfStale(this@SettingsActivity, force = true)
                Toast.makeText(this@SettingsActivity, "Updating weather…", Toast.LENGTH_SHORT).show()
            }
        }
        return p
    }

    private fun city(): Page {
        val p = Page(this, "City")
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val field = EditText(this).apply {
            hint = "Search for a city"
            setHintTextColor(Theme.text2)
            setTextColor(Theme.text)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 17.dp)
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            background = null
            setPadding(16.dpi, 14.dpi, 16.dpi, 14.dpi)
        }
        var pending: Runnable? = null
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                pending?.let { field.removeCallbacks(it) }
                val q = s?.toString()?.trim().orEmpty()
                if (q.length < 2) return
                val r = Runnable {
                    WeatherRepo.searchCity(q) { list ->
                        results.removeAllViews()
                        val kit = Kit(this@SettingsActivity)
                        val box = kit.groupBox()
                        val g = Group(kit, box)
                        if (list.isEmpty()) g.row("No results") else for (c in list) g.row(c.name, subtitle = c.detail) {
                            Prefs.weatherCity = c.name
                            Prefs.weatherLat = c.lat.toFloat()
                            Prefs.weatherLon = c.lon.toFloat()
                            Prefs.weatherUseLocation = false
                            Prefs.weatherTime = 0L
                            WeatherRepo.refreshIfStale(this@SettingsActivity, force = true)
                            hideKeyboard(field)
                            pop()
                        }
                        results.addView(box)
                    }
                }
                pending = r
                field.postDelayed(r, 350)
            }
        })
        p.group { view(field) }
        p.view(results)
        field.post { field.requestFocus(); getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showSoftInput(field, 0) }
        return p
    }

    private fun hideKeyboard(v: View) {
        getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.hideSoftInputFromWindow(v.windowToken, 0)
    }

    private fun lock(): Page {
        val p = Page(this, "Lock Screen")
        val secure = getSystemService(android.app.KeyguardManager::class.java)?.isDeviceSecure == true
        p.group(footer = "SONA's lock screen sits on top of One UI's lock, so your PIN and fingerprint keep protecting the phone. It only appears while SONA is your Home Screen.") {
            toggle("SONA Lock Screen", Prefs.lockEnabled, Glyph.LOCK, purple) { on ->
                Prefs.lockEnabled = on
                if (on && !LockController.canShow(this@SettingsActivity)) {
                    MangoDialog.show(this@SettingsActivity, "One more step",
                        "The lock screen appears when you wake the phone, once SONA is your Home Screen.",
                        listOf(
                            MangoDialog.Action("Later"),
                            MangoDialog.Action("Make SONA Home", MangoDialog.Style.BOLD) { HomeSwitch.makeDefault(this@SettingsActivity) }
                        ))
                }
                refresh()
            }
            if (Prefs.lockEnabled) button("Preview Lock Screen") { LockController.show(this@SettingsActivity, preview = true) }
        }
        if (Prefs.lockEnabled) {
            p.group("Unlocking", footer = if (secure)
                "Your phone has a PIN, pattern or password, so after you swipe up Android shows One UI's keypad: no app can skip that, it's what keeps the phone safe.\n\nFastest way in: touch the fingerprint sensor while SONA's lock screen is showing. With “Open on Fingerprint” on, SONA opens the phone straight away, no swipe and no One UI screen."
            else
                "Your phone has no PIN, so swiping up on SONA's lock screen opens the phone directly.") {
                toggle("Open on Fingerprint", Prefs.lockFastUnlock, Glyph.LOCK_OPEN, green, "Skip the swipe once the phone recognises your fingerprint or face") { Prefs.lockFastUnlock = it }
                nav("One UI Lock Settings", Glyph.GEAR, gray, subtitle = "Screen lock type, fingerprints, face recognition") {
                    try { startActivity(Intent(android.app.admin.DevicePolicyManager.ACTION_SET_NEW_PASSWORD)) } catch (e: Exception) {
                        startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                    }
                }
            }
            p.group("Clock") {
                val styles = listOf("dots", "glass", "bold", "thin")
                segmented(listOf("Dots", "Glass", "Bold", "Thin"), styles.indexOf(Prefs.lockClock).coerceAtLeast(0)) { Prefs.lockClock = styles[it] }
            }
            p.group("Show") {
                toggle("Widgets", Prefs.lockWidgets, subtitle = "Battery, weather, alarm and date under the clock") { Prefs.lockWidgets = it }
                toggle("Notifications", Prefs.lockNotifs) { Prefs.lockNotifs = it }
                toggle("Flashlight & Camera", Prefs.lockShortcuts) { Prefs.lockShortcuts = it }
            }
            p.group("Notification Previews") {
                val o = listOf("always", "unlocked", "never")
                segmented(listOf("Always", "When Unlocked", "Never"), o.indexOf(Prefs.lockPreviews).coerceAtLeast(0)) { Prefs.lockPreviews = o[it] }
            }
            p.group("Permissions", footer = "If a switch in Android settings is greyed out: open App info › ⋮ (top-right) › “Allow restricted settings”, then try again. Android does this for apps installed from an APK file.") {
                permissionRows(this)
            }
        }
        return p
    }

    private fun permissionRows(g: Group) {
        val notif = NotificationHub.hasAccess(this)
        g.nav("Notification Access", Glyph.BELL, red, if (notif) "Allowed" else "Allow") { NotificationHub.requestAccess(this) }
        g.nav("Home Screen", Glyph.HOME, indigo, if (HomeSwitch.isDefault(this)) "SONA" else "Set up") { HomeSwitch.makeDefault(this) }
        g.nav("App Info", Glyph.INFO, gray) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }

    private fun notifications(): Page {
        val p = Page(this, "Notifications")
        val o = listOf("count", "dot", "off")
        p.group("App Icon Badges") {
            segmented(listOf("Number", "Dot", "Off"), o.indexOf(Prefs.badges).coerceAtLeast(0)) { Prefs.badges = o[it] }
        }
        p.group(footer = "SONA reads notifications only to show them on its lock screen and as icon badges. Nothing leaves your phone.") {
            permissionRows(this)
        }
        return p
    }

    private fun motion(): Page {
        val p = Page(this, "Motion & Battery")
        p.group(footer = "SONA draws nothing while you're not touching it: no live wallpaper, no timers. Widgets refresh once a minute while visible, weather every 30 minutes.") {
            toggle("Reduce Motion", Prefs.reduceMotion, Glyph.SPARKLES, blue, "Fades instead of zooms, no icon jiggle, no bounce") { Prefs.reduceMotion = it; Theme.update(this@SettingsActivity) }
            toggle("Reduce Transparency", Prefs.reduceTransparency, Glyph.APPEARANCE, gray, "Solid panels instead of glass") { Prefs.reduceTransparency = it; Theme.update(this@SettingsActivity); root.invalidate() }
            toggle("Follow Power Saving", Prefs.autoLowPower, Glyph.BATTERY, green, "When One UI's Power saving is on, SONA switches to reduced motion and transparency") { Prefs.autoLowPower = it }
        }
        p.group("Motion Blur", footer = "Camera-like blur on fast movement: swiping between pages and coming back home. Only drawn while things move.") {
            slider("Strength", 0f, 1f, if (Prefs.motionBlur) Prefs.blurStrength else 0f, 0.05f, { if (it < 0.02f) "Off" else "${(it * 100).roundToInt()}%" }) {
                Prefs.blurStrength = it
                Prefs.motionBlur = it >= 0.02f
            }
        }
        val speeds = listOf(0.8f, 1f, 1.3f)
        p.group("Animation Speed") {
            val idx = speeds.indexOfFirst { kotlin.math.abs(it - Prefs.animSpeed) < 0.05f }.let { if (it < 0) 1 else it }
            segmented(listOf("Relaxed", "Normal", "Fast"), idx) { Prefs.animSpeed = speeds[it]; Theme.update(this@SettingsActivity) }
        }
        p.group("Tips", footer = "Pure-black wallpapers (Midnight, Graphite) with Dark appearance save the most power: black pixels are switched off on AMOLED.") {
            nav("Use Midnight Wallpaper", Glyph.MOON, indigo) { Prefs.wallpaper = "midnight"; Prefs.appearance = "dark"; Theme.update(this@SettingsActivity); recreate() }
        }
        return p
    }

    private fun island(): Page {
        val p = Page(this, "Dynamic Island")
        val on = IslandService.running
        if (!on) {
            p.group(footer = "Android only lets an accessibility service draw around the camera, above the status bar. SONA's reads nothing on your screen: it only learns which app is open, so that app's own activity isn't shown twice.\n\nIf the switch is greyed out: App info › ⋮ (top-right) › “Allow restricted settings”, then try again.") {
                nav("Turn On Dynamic Island", Glyph.ISLAND, 0xFF48484A.toInt(), "Off", "Accessibility › Installed apps › SONA Dynamic Island") { IslandService.openSettings(this@SettingsActivity) }
                nav("App Info", Glyph.INFO, gray) {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                }
            }
        } else {
            p.group(footer = "Tap the island to open the app. Touch and hold, or pull it down, to expand it. Swipe it sideways to tuck an activity away. With two going at once, the second one becomes a bubble next to it.") {
                toggle("Dynamic Island", Prefs.islandEnabled, Glyph.ISLAND, 0xFF48484A.toInt()) { Prefs.islandEnabled = it; refresh() }
                if (Prefs.islandEnabled) {
                    button("Try It") { IslandService.instance?.demo() }
                    button("Move on Screen…") {
                        IslandService.instance?.startEdit()
                        MangoDialog.show(this@SettingsActivity, "Move the Island", "Drag the island where you want it, then tap it to finish.", listOf(MangoDialog.Action("OK", MangoDialog.Style.BOLD)))
                    }
                }
            }
        }
        if (!NotificationHub.hasAccess(this)) {
            p.group(footer = "Calls, music, timers and messages come from notifications.") {
                nav("Notification Access", Glyph.BELL, red, "Allow") { NotificationHub.requestAccess(this@SettingsActivity) }
            }
        }
        if (on && Prefs.islandEnabled) {
            val peek = { IslandService.instance?.peek() }
            p.group("Size", footer = "Fits around the A56's front camera by default.") {
                slider("Width", 80f, 200f, if (Prefs.islandW > 0f) Prefs.islandW else 122f, 1f, { "${it.roundToInt()}" }, { Prefs.islandW = it; peek() }) { Prefs.islandW = it }
                slider("Height", 24f, 56f, if (Prefs.islandH > 0f) Prefs.islandH else 35f, 1f, { "${it.roundToInt()}" }, { Prefs.islandH = it; peek() }) { Prefs.islandH = it }
            }
            p.group("Position") {
                slider("Left – Right", -150f, 150f, Prefs.islandDx, 1f, { if (kotlin.math.abs(it) < 0.5f) "Centre" else "${it.roundToInt()}" }, { Prefs.islandDx = it; peek() }) { Prefs.islandDx = it }
                slider("Up – Down", -20f, 120f, Prefs.islandDy, 1f, { if (kotlin.math.abs(it) < 0.5f) "Camera" else "${it.roundToInt()}" }, { Prefs.islandDy = it; peek() }) { Prefs.islandDy = it }
                button("Reset Size & Position") {
                    Prefs.islandW = 0f; Prefs.islandH = 0f; Prefs.islandDx = 0f; Prefs.islandDy = 0f
                    peek(); refresh()
                }
            }
            p.group("Behaviour") {
                toggle("Show When Idle", Prefs.islandIdle, subtitle = "Keep the black pill around the camera when nothing is going on") { Prefs.islandIdle = it }
                toggle("Island Hub", Prefs.islandHub, subtitle = "Long-press the resting island for the time, battery, torch, ringer, camera, screenshot and lock. Pull down on it for notifications") { Prefs.islandHub = it }
                toggle("Progress Ring", Prefs.islandRing, subtitle = "A dotted line around the island fills up with song, download and charging progress") { Prefs.islandRing = it }
                if (!isTablet) toggle("Hide in Landscape", Prefs.islandHideFullscreen, subtitle = "Full-screen videos and games. Incoming calls still show") { Prefs.islandHideFullscreen = it }
            }
            p.group("Show in the Island", footer = "Silent, Vibrate, Ring, Do Not Disturb, Modes and Routines and Airplane mode appear as quick alerts, like flipping the iPhone's switch.\n\nTip: so new messages don't pop up twice, set One UI's Settings › Notifications › Notification pop-up style to “Brief”, or turn pop-ups off.") {
                toggle("Calls", Prefs.islandCalls, Glyph.HANDSET, green, "Incoming calls with Answer / Decline, call timer") { Prefs.islandCalls = it }
                toggle("Music & Videos", Prefs.islandMusic, Glyph.NOTE, pink, "Artwork, live waveform, controls and progress") { Prefs.islandMusic = it }
                toggle("Messages", Prefs.islandMessages, Glyph.BUBBLE, green, "New notifications drop out of the island") { Prefs.islandMessages = it }
                toggle("Timers & Alarms", Prefs.islandTimers, Glyph.TIMER, orange, "Countdowns, stopwatch, ringing alarms") { Prefs.islandTimers = it }
                toggle("Navigation", Prefs.islandNav, Glyph.ARROW_UP, blue, "Next turn from Maps and Waze") { Prefs.islandNav = it }
                toggle("Downloads & Uploads", Prefs.islandProgress, Glyph.DOWNLOAD, blue, "Progress ring for downloads, Quick Share, installs") { Prefs.islandProgress = it }
                toggle("Screen & Voice Recording", Prefs.islandRecording, Glyph.RECORD, red) { Prefs.islandRecording = it }
                toggle("Modes", Prefs.islandModes, Glyph.MOON, indigo, "Silent · Vibrate · Do Not Disturb · Airplane") { Prefs.islandModes = it }
                toggle("Charging & Battery", Prefs.islandBattery, Glyph.BATTERY, green, "Charging, low battery, Power saving") { Prefs.islandBattery = it }
                toggle("Headphones", Prefs.islandHeadphones, Glyph.HEADPHONES, gray, "Bluetooth and wired headphones connecting") { Prefs.islandHeadphones = it }
                toggle("Flashlight", Prefs.islandFlashlight, Glyph.FLASHLIGHT, orange, "Tap the island to turn it off") { Prefs.islandFlashlight = it }
                toggle("Unlock", Prefs.islandUnlock, Glyph.LOCK_OPEN, gray, "Padlock opens when you unlock the phone") { Prefs.islandUnlock = it }
            }
        }
        return p
    }

    private fun hidden(): Page {
        val p = Page(this, "Hidden Apps")
        val hidden = Prefs.hidden.mapNotNull { AppRepository[it] }.sortedBy { it.label.lowercase() }
        if (hidden.isEmpty()) {
            p.group(footer = "Long-press an app on the Home Screen and choose “Hide from Home Screen”. Hidden apps still show up in Search.") { row("No hidden apps") }
        } else {
            p.group(footer = "Tap Show to put an app back on the last page.") {
                for (e in hidden) {
                    val show = kit.text("Show", 17.dp, Theme.accent).apply { setPadding(12.dpi, 6.dpi, 4.dpi, 6.dpi) }
                    val row = kit.row(e.label, accessory = show) { Prefs.hidden = Prefs.hidden - e.key; refresh() }
                    add(row)
                }
            }
        }
        return p
    }

    private fun about(): Page {
        val p = Page(this, "About")
        p.group {
            add(MangoCard(this@SettingsActivity))
            row("Version", value = BuildConfig.VERSION_NAME)
            row("Made for", value = "Galaxy A56 · tablets")
            row("This device", value = "${Build.MODEL} · Android ${Build.VERSION.RELEASE}")
        }
        p.group(footer = "SONA is a home screen and lock screen app. It doesn't change One UI itself, so you can switch back to One UI Home at any time and everything is exactly as it was.") {
            nav("Switch Home Screen", Glyph.SWAP, indigo) { HomeSwitch.openPicker(this@SettingsActivity) }
            button("Restart SONA") {
                Prefs.sp.edit().commit()
                android.os.Process.killProcess(android.os.Process.myPid())
            }
        }
        return p
    }

    // ------------------------------------------------------------------ pickers

    private fun pickPhoto() {
        val i = if (Build.VERSION.SDK_INT >= 33) Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*")
        else Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_PHOTO)
        } catch (e: Exception) {
            Toast.makeText(this, "No photo picker found", Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PHOTO && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            Toast.makeText(this, "Setting wallpaper…", Toast.LENGTH_SHORT).show()
            Backdrop.importPhoto(this, uri) { ok ->
                if (!ok) Toast.makeText(this, "Couldn't open that photo", Toast.LENGTH_SHORT).show()
                refresh()
            }
        }
        if (requestCode == HomeSwitch.REQ_ROLE) refresh()
    }

    // ------------------------------------------------------------------ custom rows

    /** "SONA" header card, like the account card at the top of iOS Settings. */
    @SuppressLint("ViewConstructor")
    private class MangoCard(a: Activity) : LinearLayout(a) {
        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16.dpi, 14.dpi, 16.dpi, 14.dpi)
            val icon = object : View(a) {
                val bmp by lazy { IconFactory.renderDrawable(a.packageManager.getApplicationIcon(a.packageName), 60.dpi, "colorful", 0) }
                override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(60.dpi, 60.dpi)
                override fun onDraw(c: Canvas) = c.drawBitmap(bmp, 0f, 0f, null)
            }
            addView(icon)
            val texts = LinearLayout(a).apply { orientation = VERTICAL; setPadding(14.dpi, 0, 0, 0) }
            texts.addView(Kit(a).text("SONA", 22.dp, Theme.text, 600))
            texts.addView(Kit(a).text("Home Screen, Lock Screen & Widgets", 14.dp, Theme.text2).apply { setPadding(0, 4.dpi, 0, 0) })
            addView(texts, LayoutParams(0, -2, 1f))
        }
    }

    @SuppressLint("ViewConstructor")
    private class Badge(a: Activity, private val s: String) : View(a) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(24.dpi, 24.dpi)
        override fun onDraw(c: Canvas) {
            p.color = 0xFFFF3B30.toInt()
            c.drawCircle(width / 2f, height / 2f, width / 2f, p)
            p.color = Color.WHITE
            p.textSize = 14.dp
            p.typeface = Ui.font(600)
            p.textAlign = Paint.Align.CENTER
            c.drawText(s, width / 2f, height / 2f + 5.dp, p)
        }
    }

    /** Built-in wallpapers as a 3-column grid of live thumbnails. */
    @SuppressLint("ViewConstructor")
    private inner class WallpaperGrid : ViewGroup(this@SettingsActivity) {
        private val all = WallpaperArt.pickable
        private val thumbs = HashMap<String, Bitmap>()
        private val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val tp = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        private val r = RectF()
        private val cols = 3

        init {
            setWillNotDraw(false)
            val (sw, sh) = Backdrop.screenSize(this@SettingsActivity)
            val tw = sw / 5
            val th = sh / 5
            for (s in WallpaperArt.all) if (s.id !in WallpaperArt.adaptive) Backdrop.thumbnail(s.id, tw, th) { b -> thumbs[s.id] = b; invalidate() }
        }

        // room at the sides for the selection ring, which sits just outside its tile
        private val pad get() = 5.dp

        private fun cell(): Pair<Float, Float> {
            val (sw, sh) = Backdrop.screenSize(this@SettingsActivity)
            val gap = 12.dp
            val w = (width - 2 * pad - gap * (cols - 1)) / cols
            return w to w * sh / sw + 30.dp
        }

        private val split = android.graphics.Path()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val (sw, sh) = Backdrop.screenSize(this@SettingsActivity)
            val cw = (w - 2 * pad - 12.dp * (cols - 1)) / cols
            val ch = cw * sh / sw + 30.dp
            val rows = (all.size + cols - 1) / cols
            setMeasuredDimension(w, (rows * (ch + 12.dp)).roundToInt() + 8.dpi)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {}

        override fun onDraw(c: Canvas) {
            val (cw, ch) = cell()
            val gap = 12.dp
            fun tile(b: Bitmap) {
                val sh = android.graphics.BitmapShader(b, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP)
                val m = android.graphics.Matrix()
                m.setScale(r.width() / b.width, r.height() / b.height)
                m.postTranslate(r.left, r.top)
                sh.setLocalMatrix(m)
                // opaque: the placeholder below leaves a see-through fill colour on the shared paint
                p.color = Color.BLACK
                p.shader = sh
                c.drawRoundRect(r, 14.dp, 14.dp, p)
                p.shader = null
            }
            for ((i, s) in all.withIndex()) {
                val x = pad + (i % cols) * (cw + gap)
                val y = 8.dp + (i / cols) * (ch + gap)
                r.set(x, y, x + cw, y + ch - 30.dp)
                val b = thumbs[s.id]
                val halves = when (s.id) { "liquid" -> "obsidian" to "pearl"; "horizon" -> "horizon-dark" to "horizon-light"; "dot" -> "dot-dark" to "dot-light"; else -> null }
                val dark = halves?.let { thumbs[it.first] }
                val light = halves?.let { thumbs[it.second] }
                if (dark != null && light != null) {
                    // follows Dark / Light mode: show both halves, split on the diagonal
                    tile(dark)
                    split.reset()
                    split.moveTo(r.right, r.top); split.lineTo(r.right, r.bottom); split.lineTo(r.left, r.bottom); split.close()
                    c.save(); c.clipPath(split); tile(light); c.restore()
                } else if (b != null) {
                    tile(b)
                } else {
                    p.color = Theme.fill
                    c.drawRoundRect(r, 14.dp, 14.dp, p)
                }
                if (Prefs.wallpaper == s.id) {
                    ring.color = Theme.accent
                    ring.strokeWidth = 3.dp
                    r.inset(-4.dp, -4.dp)
                    c.drawRoundRect(r, 17.dp, 17.dp, ring)
                    r.inset(4.dp, 4.dp)
                }
                tp.color = Theme.text
                tp.textSize = 14.dp
                tp.typeface = Ui.font(if (Prefs.wallpaper == s.id) 600 else 400)
                c.drawText(s.name, x + cw / 2f, y + ch - 10.dp, tp)
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(ev: android.view.MotionEvent): Boolean {
            if (ev.actionMasked == android.view.MotionEvent.ACTION_UP) {
                val (cw, ch) = cell()
                val gap = 12.dp
                val col = ((ev.x - pad) / (cw + gap)).toInt()
                val row = ((ev.y - 8.dp) / (ch + gap)).toInt()
                val i = row * cols + col
                if (col in 0 until cols && i in all.indices) {
                    Prefs.wallpaper = all[i].id
                    Backdrop.ensure(this@SettingsActivity)
                    Ui.tick(this)
                    invalidate()
                }
            }
            return true
        }
    }

    /** One icon style with four real app icons rendered in that style. */
    @SuppressLint("ViewConstructor")
    private inner class IconStyleRow(private val style: String, private val name: String, private val desc: String, private val selected: Boolean, onClick: () -> Unit) :
        LinearLayout(this@SettingsActivity) {
        private val samples = ArrayList<Bitmap>()

        init {
            orientation = VERTICAL
            setPadding(16.dpi, 12.dpi, 16.dpi, 12.dpi)
            val head = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val texts = LinearLayout(context).apply { orientation = VERTICAL }
            texts.addView(Kit(context).text(name, 17.dp, Theme.text, if (selected) 600 else 400))
            texts.addView(Kit(context).text(desc, 13.dp, Theme.text2).apply { setPadding(0, 3.dpi, 0, 0) })
            head.addView(texts, LayoutParams(0, -2, 1f))
            head.addView(object : View(context) {
                override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(24.dpi, 24.dpi)
                override fun onDraw(c: Canvas) { if (selected) dev.mango.os.gfx.Glyphs.draw(c, Glyph.CHECK, width / 2f, height / 2f, 20.dp, Theme.accent, 2.6f) }
            })
            addView(head)
            val strip = object : View(context) {
                private val bp = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
                private val plate = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40808088 }
                private val rr = RectF()
                override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), 60.dpi)
                override fun onDraw(c: Canvas) {
                    val s = 48.dp
                    for ((i, b) in samples.withIndex()) {
                        val x = i * (s + 14.dp)
                        rr.set(x, 6.dp, x + s, 6.dp + s)
                        if (style == "clear") c.drawPath(dev.mango.os.gfx.Squircle.path(s).apply { offset(x, 6.dp) }, plate)
                        c.drawBitmap(b, null, rr, bp)
                    }
                }
            }
            addView(strip, LayoutParams(-1, 60.dpi).apply { topMargin = 8.dpi })
            setOnClickListener { onClick() }
            val tv = TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
            setBackgroundResource(tv.resourceId)
            // render samples off the main thread
            val keys = sampleKeys()
            val size = 48.dpi * 2
            Thread {
                val out = keys.mapNotNull { k -> AppRepository[k]?.let { IconFactory.render(it, size, IconFactory.styleFor(style), Prefs.tintColor) } }
                post { samples.clear(); samples.addAll(out); strip.invalidate() }
            }.start()
        }
    }

    private fun sampleKeys(): List<String> {
        val pkgs = listOf("com.samsung.android.dialer", "com.google.android.dialer", "com.samsung.android.messaging", "com.google.android.apps.messaging",
            "com.sec.android.app.camera", "com.android.chrome", "com.sec.android.gallery3d", "com.android.settings", "com.google.android.youtube")
        val found = pkgs.mapNotNull { AppRepository.forPackage(it)?.key }.distinct()
        return (found + AppRepository.visibleApps().map { it.key }).distinct().take(5)
    }

    /** Colour dots for the Tinted icon style. */
    @SuppressLint("ViewConstructor")
    private inner class TintPicker : View(this@SettingsActivity) {
        private val colors = intArrayOf(0xFF64D2FF.toInt(), 0xFF0A84FF.toInt(), 0xFF5E5CE6.toInt(), 0xFFBF5AF2.toInt(), 0xFFFF375F.toInt(), 0xFFFF9F0A.toInt(), 0xFFFFD60A.toInt(), 0xFF30D158.toInt(), 0xFFE5E5EA.toInt())
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), 64.dpi)
        private fun step() = (width - 32.dp) / colors.size
        override fun onDraw(c: Canvas) {
            val st = step()
            for ((i, col) in colors.withIndex()) {
                val cx = 16.dp + st * (i + 0.5f)
                p.style = Paint.Style.FILL
                p.color = col
                c.drawCircle(cx, height / 2f, 13.dp, p)
                if (Prefs.tintColor == col) {
                    p.style = Paint.Style.STROKE
                    p.strokeWidth = 2.5f.dp
                    p.color = Theme.text
                    c.drawCircle(cx, height / 2f, 18.dp, p)
                }
            }
        }
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(ev: android.view.MotionEvent): Boolean {
            if (ev.actionMasked == android.view.MotionEvent.ACTION_UP) {
                val i = ((ev.x - 16.dp) / step()).toInt().coerceIn(0, colors.size - 1)
                Prefs.tintColor = colors[i]
                refresh()
            }
            return true
        }
    }

    /** The accent colours as a row of dots. */
    private inner class AccentPicker : View(this@SettingsActivity) {
        private val ids = Theme.accents.keys.toList()
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), 64.dpi)
        private fun step() = (width - 24.dp) / ids.size
        override fun onDraw(c: Canvas) {
            val st = step()
            val r = minOf(13.dp, st * 0.36f)
            for ((i, id) in ids.withIndex()) {
                val cx = 12.dp + st * (i + 0.5f)
                p.style = Paint.Style.FILL
                p.color = Theme.accentOf(id)
                c.drawCircle(cx, height / 2f, r, p)
                if (Prefs.accent == id) {
                    p.style = Paint.Style.STROKE
                    p.strokeWidth = 2.5f.dp
                    p.color = Theme.text
                    c.drawCircle(cx, height / 2f, r + 5.dp, p)
                }
            }
        }
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(ev: android.view.MotionEvent): Boolean {
            if (ev.actionMasked == android.view.MotionEvent.ACTION_UP) {
                val i = ((ev.x - 12.dp) / step()).toInt().coerceIn(0, ids.size - 1)
                if (Prefs.accent != ids[i]) {
                    Prefs.accent = ids[i]
                    Theme.update(this@SettingsActivity)
                    Ui.tick(this)
                    recreate()
                }
            }
            return true
        }
    }

    companion object {
        const val EXTRA_SECTION = "section"
        private const val REQ_PHOTO = 61
    }
}
