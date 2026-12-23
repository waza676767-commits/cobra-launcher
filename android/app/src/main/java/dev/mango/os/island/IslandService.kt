package dev.mango.os.island

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.RectF
import android.hardware.camera2.CameraManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import dev.mango.os.core.Prefs
import dev.mango.os.core.Ui
import dev.mango.os.core.dp
import dev.mango.os.data.AppRepository
import dev.mango.os.data.NotificationHub
import kotlin.math.max
import kotlin.math.roundToInt
import dev.mango.os.core.isTablet

/**
 * Hosts the Dynamic Island. An accessibility service is the only way an app can draw above the
 * status bar (around the camera); it reads no screen content, it only learns which app is in front
 * so that app's own activity isn't shown twice.
 *
 * Two windows: a full-width one that draws (never takes touches) and a small one exactly over
 * the island that does. Both are resized only when the island changes shape.
 */
class IslandService : AccessibilityService(), IslandView.Host {
    companion object {
        var instance: IslandService? = null
            private set
        val running get() = instance != null
        private val changeListeners = ArrayList<() -> Unit>()
        fun listen(l: () -> Unit) { changeListeners.add(l) }
        fun unlisten(l: () -> Unit) { changeListeners.remove(l) }
        private fun notifyRunning() = changeListeners.toList().forEach { it() }
        /** Bottom edge (screen px) of the resting island, 0 when there is none: the lock screen keeps clear of it. */
        var restingBottom = 0
            private set

        /** Opens this service's own Accessibility page (or the list, where that page can't be opened directly). */
        fun openSettings(ctx: android.content.Context) {
            val cn = android.content.ComponentName(ctx, IslandService::class.java).flattenToString()
            val detail = android.content.Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
                .putExtra(android.content.Intent.EXTRA_COMPONENT_NAME, cn)
            try { ctx.startActivity(detail) } catch (e: Exception) {
                try { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) } catch (e2: Exception) {}
            }
        }
    }

    private lateinit var wm: WindowManager
    private var island: IslandView? = null
    private var touch: View? = null
    private val drawLp = WindowManager.LayoutParams()
    private val touchLp = WindowManager.LayoutParams()
    private val main = Handler(Looper.getMainLooper())
    private var landscape = false
    private val hubListener: () -> Unit = { island?.refresh() }
    private val mediaListener: () -> Unit = { IslandHub.onMedia(NotificationHub.media) }
    private val prefsListener: (String) -> Unit = { key -> if (key.startsWith("island")) prefsChanged(key) }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        wm = getSystemService(WindowManager::class.java)
        IslandHub.context = applicationContext
        IslandHub.appLabel = { pkg -> AppRepository.forPackage(pkg)?.label }
        IslandHub.wantExpand = { id -> island?.expand(id) }
        IslandHub.wantCompact = { id -> island?.let { if (it.expandedLive == id) it.collapse() } }
        IslandHub.isOpen = { id -> island?.expandedLive == id }
        IslandHub.listen(hubListener)
        NotificationHub.listenMedia(mediaListener)
        IslandHub.onMedia(NotificationHub.media)
        Prefs.listen(prefsListener)
        landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (Prefs.islandEnabled) show()
        registerSystem()
        debugHooks()
        notifyRunning()
    }

    override fun onDestroy() {
        unregisterSystem()
        hide()
        IslandHub.unlisten(hubListener)
        NotificationHub.unlistenMedia(mediaListener)
        Prefs.unlisten(prefsListener)
        IslandHub.wantExpand = null
        IslandHub.wantCompact = null
        IslandHub.isOpen = null
        instance = null
        notifyRunning()
        super.onDestroy()
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = e.packageName?.toString() ?: return
        if (pkg == "com.android.systemui") {
            // shade / recents / heads-up: fold away an island you opened (not calls, alarms or messages)
            island?.collapseForShade()
            return
        }
        if (isKeyboard(pkg)) return
        IslandHub.setForeground(pkg)
    }

    private var imes: Set<String>? = null
    private fun isKeyboard(pkg: String): Boolean {
        val set = imes ?: try {
            getSystemService(android.view.inputmethod.InputMethodManager::class.java).inputMethodList.map { it.packageName }.toSet()
        } catch (e: Exception) {
            emptySet()
        }.also { imes = it }
        return pkg in set
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val l = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (l != landscape) {
            landscape = l
            updateHidden()
        }
        main.post { geometry() }
    }

    // ------------------------------------------------------------------ windows

    @SuppressLint("ClickableViewAccessibility")
    private fun show() {
        if (island != null) return
        val v = IslandView(this, this)
        island = v
        drawLp.apply {
            type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
            format = PixelFormat.TRANSLUCENT
            gravity = Gravity.TOP or Gravity.START
            width = WindowManager.LayoutParams.MATCH_PARENT
            height = 80.dp.toInt()
            x = 0
            y = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            title = "Dynamic Island"
        }
        val t = View(this)
        t.setOnTouchListener { _, ev -> island?.touch(ev, ev.rawX, ev.rawY) ?: false }
        touch = t
        touchLp.apply {
            type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            format = PixelFormat.TRANSPARENT
            gravity = Gravity.TOP or Gravity.START
            width = 1
            height = 1
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            title = "Dynamic Island touch"
        }
        try {
            wm.addView(v, drawLp)
            wm.addView(t, touchLp)
        } catch (e: Exception) {
            island = null
            touch = null
            return
        }
        geometry()
        updateHidden()
    }

    private fun hide() {
        restingBottom = 0
        island?.let { try { wm.removeViewImmediate(it) } catch (e: Exception) {} }
        touch?.let { try { wm.removeViewImmediate(it) } catch (e: Exception) {} }
        island = null
        touch = null
    }

    private fun updateHidden() {
        // Android doesn't tell overlays when an app hides the status bar, so landscape (videos, games) is the
        // cue on a phone; a tablet is used sideways all the time, so there the island stays
        val hidden = landscape && !isTablet && Prefs.islandHideFullscreen
        island?.setHiddenByApp(hidden)
    }

    /** Where the island sits: around the front camera, then your own size/offset on top. */
    private fun geometry() {
        val v = island ?: return
        val metrics = wm.currentWindowMetrics
        val bounds = metrics.bounds
        val cutout = metrics.windowInsets.displayCutout
        // the camera hole itself (the bounding boxes are often padded / off-centre)
        val cam = RectF()
        cutout?.cutoutPath?.computeBounds(cam, true)
        if (cam.isEmpty || cam.top > bounds.height() / 4f) {
            cutout?.boundingRects?.firstOrNull { !it.isEmpty && it.top < bounds.height() / 4 }?.let { cam.set(it) } ?: cam.setEmpty()
        }
        val d = resources.displayMetrics.density
        val w = (if (Prefs.islandW > 0f) Prefs.islandW else 122f) * d
        val h = (if (Prefs.islandH > 0f) Prefs.islandH else 35f) * d
        val camX = if (cam.isEmpty) bounds.width() / 2f else cam.centerX()
        val camY = if (cam.isEmpty) 12f * d else cam.centerY()
        v.screenW = bounds.width().toFloat()
        v.baseW = w
        v.baseH = h
        v.cx = (camX + Prefs.islandDx * d).coerceIn(w / 2f, bounds.width() - w / 2f)
        v.top = (max(4f * d, camY - h / 2f) + Prefs.islandDy * d).coerceIn(0f, bounds.height() / 3f)
        restingBottom = (v.top + h).roundToInt()
        v.refresh()
    }

    override fun islandBoundsChanged(island: RectF, bubble: RectF?, neededHeight: Int) {
        val v = this.island ?: return
        val t = touch ?: return
        val h = max(neededHeight, 1)
        if (drawLp.height != h) {
            drawLp.height = h
            try { wm.updateViewLayout(v, drawLp) } catch (e: Exception) {}
        }
        val r = RectF(island)
        bubble?.let { r.union(it) }
        r.inset(-4.dp, -4.dp)
        val touchable = v.touchable || v.editing
        val flags = if (touchable) touchLp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        else touchLp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val x = r.left.roundToInt()
        val y = max(0, r.top.roundToInt())
        val w = max(1, r.width().roundToInt())
        val hh = max(1, (r.bottom - y).roundToInt())
        if (flags != touchLp.flags || x != touchLp.x || y != touchLp.y || w != touchLp.width || hh != touchLp.height) {
            touchLp.flags = flags
            touchLp.x = x; touchLp.y = y; touchLp.width = w; touchLp.height = hh
            try { wm.updateViewLayout(t, touchLp) } catch (e: Exception) {}
        }
    }

    private fun prefsChanged(key: String) {
        when (key) {
            "islandEnabled" -> if (Prefs.islandEnabled) show() else hide()
            "islandW", "islandH", "islandDx", "islandDy" -> geometry()
            "islandHideFullscreen" -> updateHidden()
            else -> island?.refresh()
        }
    }

    // ------------------------------------------------------------------ actions (IslandView.Host)

    override fun open(live: Live?, alert: Alert?) {
        if (live?.kind == Kind.FLASHLIGHT) { torchOff(); return }
        val pi = live?.contentIntent ?: alert?.contentIntent
        val pkg = live?.pkg ?: alert?.pkg
        if (pi != null) {
            try {
                val opts = ActivityOptions.makeBasic()
                if (Build.VERSION.SDK_INT >= 34) opts.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                pi.send(this, 0, null, null, null, null, opts.toBundle())
                return
            } catch (e: Exception) {
            }
        }
        if (!pkg.isNullOrEmpty()) {
            try {
                packageManager.getLaunchIntentForPackage(pkg)?.let {
                    it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(it)
                }
            } catch (e: Exception) {
            }
        }
    }

    override fun runAction(a: Act) {
        try {
            val opts = ActivityOptions.makeBasic()
            if (Build.VERSION.SDK_INT >= 34) opts.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            a.intent?.send(this, 0, null, null, null, null, opts.toBundle())
        } catch (e: Exception) {
        }
        if (IslandHub.alert != null) IslandHub.dismissAlert()
        island?.collapse()
    }

    override fun hub(action: String) {
        when (action) {
            "shade" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "torch" -> try {
                val cm = getSystemService(CameraManager::class.java)
                val id = torchId ?: cm.cameraIdList.firstOrNull {
                    cm.getCameraCharacteristics(it).get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                }
                if (id != null) cm.setTorchMode(id, IslandHub.live("torch") == null)
            } catch (e: Exception) {
            }
            "ringer" -> try {
                val am = getSystemService(AudioManager::class.java)
                am.ringerMode = if (am.ringerMode == AudioManager.RINGER_MODE_NORMAL) AudioManager.RINGER_MODE_VIBRATE else AudioManager.RINGER_MODE_NORMAL
            } catch (e: Exception) {
            }
            "camera" -> {
                island?.collapse()
                try {
                    startActivity(Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e: Exception) {
                }
            }
            "shot" -> {
                // fold the hub away first so it isn't in the picture
                island?.collapse()
                main.postDelayed({ performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT) }, 550)
            }
            "lock" -> {
                island?.collapse()
                main.postDelayed({ performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) }, 250)
            }
        }
    }

    override fun media(action: String) {
        val tc = NotificationHub.media?.transportControls ?: return
        if (action.startsWith("seek:")) { action.removePrefix("seek:").toLongOrNull()?.let { tc.seekTo(it) }; return }
        when (action) {
            "play" -> tc.play()
            "pause" -> tc.pause()
            "next" -> tc.skipToNext()
            "prev" -> tc.skipToPrevious()
        }
    }

    private var editDx = 0f
    private var editDy = 0f

    /** Move-the-island mode (from Settings): drag it anywhere, tap to finish. */
    fun startEdit() {
        val v = island ?: return
        v.editing = true
        v.refresh()
    }

    override fun editStart() {
        editDx = Prefs.islandDx
        editDy = Prefs.islandDy
    }

    override fun editMoved(dxPx: Float, dyPx: Float) {
        val d = resources.displayMetrics.density
        Prefs.islandDx = editDx + dxPx / d
        Prefs.islandDy = editDy + dyPx / d
    }

    override fun editDone() {
        val v = island ?: return
        v.editing = false
        Ui.tick(v)
        v.refresh()
    }

    private val unpeek = Runnable { island?.let { it.peek = false; it.refresh() } }

    /** Shows the resting pill for a moment (while you resize it in Settings, even if idle is hidden). */
    fun peek() {
        val v = island ?: return
        v.peek = true
        v.refresh()
        main.removeCallbacks(unpeek)
        main.postDelayed(unpeek, 2500)
    }

    /** Settings → "Try It": runs through a few things the island can do. */
    fun demo() {
        val v = island ?: return
        IslandHub.post(Alert(AlertKind.SILENT, "Silent", duration = 1800))
        IslandHub.post(Alert(AlertKind.CHARGING, "Charging", level = batteryLevel(), duration = 2200))
        main.postDelayed({
            val t = Live("demo-timer", Kind.TIMER).apply {
                pkg = "demo"; title = "Timer"; text = "Tea"; countDown = true; showChrono = true
                base = System.currentTimeMillis() + 3 * 60_000L; accent = 0xFFFF9F0A.toInt()
            }
            IslandHub.putLive(t)
        }, 4200)
        main.postDelayed({
            IslandHub.post(
                Alert(
                    AlertKind.MESSAGE, "SONA", "This is how messages show up. Tap to open, hold to keep it, swipe to dismiss.",
                    "demo", IslandHub.icon(packageName), duration = 4200
                )
            )
        }, 7600)
        main.postDelayed({ IslandHub.live("demo-timer")?.let { v.expand(it.id) } }, 13000)
        main.postDelayed({ v.collapse(); IslandHub.removeLive("demo-timer") }, 17500)
    }

    // ------------------------------------------------------------------ debug builds: drive it from adb

    private var debugReceiver: BroadcastReceiver? = null

    private fun debugHooks() {
        if (!dev.mango.os.BuildConfig.DEBUG) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val v = island ?: return
                when (i.getStringExtra("do")) {
                    "snap" -> {
                        val b = android.graphics.Bitmap.createBitmap(v.width.coerceAtLeast(1), v.height.coerceAtLeast(1), android.graphics.Bitmap.Config.ARGB_8888)
                        val cv = android.graphics.Canvas(b)
                        cv.drawColor(0xFF6E7E90.toInt())
                        v.draw(cv)
                        java.io.File(filesDir, "snap-island-" + (i.getStringExtra("n") ?: "0") + ".png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                        java.io.File(filesDir, "island-state.txt").writeText(
                            "draw=${drawLp.width}x${drawLp.height} touch=${touchLp.x},${touchLp.y} ${touchLp.width}x${touchLp.height} touchable=${touchLp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE == 0} " +
                                "view=${v.width}x${v.height} vis=${v.visibility} cx=${v.cx} top=${v.top} land=$landscape fg=${IslandHub.foregroundPkg} mode=${v.debugMode} dx=${Prefs.islandDx} dy=${Prefs.islandDy}\n"
                        )
                    }
                    "demo" -> demo()
                    // fake player for testing the paused-song rule: --es state play|pause
                    "music" -> IslandHub.applyMedia("debug", "Midnight City", "M83", null, i.getStringExtra("state") != "pause",
                        243_000L, 61_000L, android.os.SystemClock.elapsedRealtime(), 1f, null)
                    "edit" -> startEdit()
                    "alert" -> IslandHub.post(Alert(AlertKind.valueOf(i.getStringExtra("k") ?: "SILENT"), i.getStringExtra("t") ?: "Test", i.getStringExtra("x") ?: "", level = 64, icon = IslandHub.icon(packageName)))
                    "live" -> {
                        val k = Kind.valueOf(i.getStringExtra("k") ?: "TIMER")
                        IslandHub.putLive(Live("debug-" + k.name, k).apply {
                            pkg = i.getStringExtra("pkg") ?: "debug"; title = i.getStringExtra("t") ?: k.name; text = i.getStringExtra("x") ?: ""
                            base = System.currentTimeMillis() + (if (k == Kind.TIMER) 95_000L else -65_000L); countDown = k == Kind.TIMER; showChrono = k != Kind.MEDIA
                            incoming = i.hasExtra("incoming"); playing = true; duration = 200_000L; position = 61_000L; positionAt = android.os.SystemClock.elapsedRealtime()
                            progress = 42; progressMax = if (k == Kind.PROGRESS) 100 else 0
                            accent = when (k) { Kind.CALL, Kind.NAV -> 0xFF30D158.toInt(); Kind.TIMER, Kind.ALARM -> 0xFFFF9F0A.toInt(); Kind.MEDIA -> 0xFFFF375F.toInt(); else -> 0xFF0A84FF.toInt() }
                            actions = if (k == Kind.CALL) listOf(Act("Decline", null, Role.DECLINE), Act("Answer", null, Role.ACCEPT)) else if (k == Kind.TIMER) listOf(Act("Pause", null, Role.NEUTRAL), Act("Cancel", null, Role.DECLINE)) else emptyList()
                        })
                        if (i.hasExtra("expand")) v.expand("debug-" + k.name)
                    }
                    "clear" -> { Kind.values().forEach { IslandHub.removeLive("debug-" + it.name) }; IslandHub.dismissAlert(); v.collapse() }
                    "expand" -> IslandHub.shown().firstOrNull()?.let { v.expand(it.id) }
                    "collapse" -> v.collapse()
                    "hub" -> v.openHub()
                    "cycle" -> IslandHub.cycle()
                    "swipe" -> {
                        val x = i.getStringExtra("x")?.toFloatOrNull() ?: return
                        val y = i.getStringExtra("y")?.toFloatOrNull() ?: return
                        val dx = i.getStringExtra("dx")?.toFloatOrNull() ?: 0f
                        val dy = i.getStringExtra("dy")?.toFloatOrNull() ?: 0f
                        val now = android.os.SystemClock.uptimeMillis()
                        for (k in 0..5) {
                            val a = if (k == 0) MotionEvent.ACTION_DOWN else if (k == 5) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE
                            val px = x + dx * k / 5f
                            val py = y + dy * k / 5f
                            val ev = MotionEvent.obtain(now, now, a, px, py, 0)
                            v.touch(ev, px, py)
                            ev.recycle()
                        }
                    }
                    "tap" -> {
                        val x = i.getStringExtra("x")?.toFloatOrNull() ?: return
                        val y = i.getStringExtra("y")?.toFloatOrNull() ?: return
                        val now = android.os.SystemClock.uptimeMillis()
                        for (a in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                            val ev = MotionEvent.obtain(now, now, a, x, y, 0)
                            v.touch(ev, x, y)
                            ev.recycle()
                        }
                    }
                    "touch" -> {
                        val x = i.getStringExtra("x")?.toFloatOrNull() ?: return
                        val y = i.getStringExtra("y")?.toFloatOrNull() ?: return
                        val now = android.os.SystemClock.uptimeMillis()
                        val a = when (i.getStringExtra("a")) { "down" -> MotionEvent.ACTION_DOWN; "up" -> MotionEvent.ACTION_UP; "outside" -> MotionEvent.ACTION_OUTSIDE; else -> MotionEvent.ACTION_MOVE }
                        val ev = MotionEvent.obtain(now, now, a, x, y, 0)
                        v.touch(ev, x, y)
                        ev.recycle()
                    }
                }
            }
        }
        debugReceiver = r
        registerReceiver(r, IntentFilter("dev.mango.ISLAND"), Context.RECEIVER_EXPORTED)
    }

    // ------------------------------------------------------------------ phone state → alerts

    private var receiver: BroadcastReceiver? = null
    private var audioCb: AudioDeviceCallback? = null
    private var torchCb: CameraManager.TorchCallback? = null
    private var torchId: String? = null

    private fun registerSystem() {
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (isInitialStickyBroadcast) return
                systemEvent(i)
            }
        }
        receiver = r
        val f = IntentFilter().apply {
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_BATTERY_LOW)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        registerReceiver(r, f, Context.RECEIVER_EXPORTED)

        val am = getSystemService(AudioManager::class.java)
        var first = true
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
                if (first) { first = false; return } // the first call lists what's already connected
                val hp = added.firstOrNull { it.isSink && it.type in headphoneTypes } ?: return
                if (!Prefs.islandHeadphones) return
                val name = hp.productName?.toString()?.trim().orEmpty()
                IslandHub.post(Alert(AlertKind.HEADPHONES, if (name.isEmpty() || name == Build.MODEL) "Connected" else name, duration = 2800))
            }
        }
        audioCb = cb
        am.registerAudioDeviceCallback(cb, main)

        try {
            val cm = getSystemService(CameraManager::class.java)
            val tcb = object : CameraManager.TorchCallback() {
                override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                    if (enabled) {
                        torchId = cameraId
                        if (IslandHub.live("torch") == null && Prefs.islandFlashlight) {
                            IslandHub.putLive(Live("torch", Kind.FLASHLIGHT).apply { pkg = "torch"; title = "Flashlight"; accent = 0xFFFFD60A.toInt() })
                        }
                    } else if (cameraId == torchId || torchId == null) IslandHub.removeLive("torch")
                }
            }
            torchCb = tcb
            cm.registerTorchCallback(tcb, main)
        } catch (e: Exception) {
        }
    }

    private val headphoneTypes = setOf(
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER
    )

    private fun unregisterSystem() {
        debugReceiver?.let { try { unregisterReceiver(it) } catch (e: Exception) {} }
        debugReceiver = null
        receiver?.let { try { unregisterReceiver(it) } catch (e: Exception) {} }
        receiver = null
        audioCb?.let { getSystemService(AudioManager::class.java).unregisterAudioDeviceCallback(it) }
        audioCb = null
        torchCb?.let { try { getSystemService(CameraManager::class.java).unregisterTorchCallback(it) } catch (e: Exception) {} }
        torchCb = null
    }

    private fun torchOff() {
        try { getSystemService(CameraManager::class.java).setTorchMode(torchId ?: return, false) } catch (e: Exception) {}
    }

    private fun batteryLevel(): Int = getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

    private var ringerMode = -1
    private var lastFocusChange = 0L
    private val ringerAlert = Runnable {
        val dnd = getSystemService(NotificationManager::class.java).currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        if (android.os.SystemClock.uptimeMillis() - lastFocusChange < 1500 || (dnd && ringerMode == AudioManager.RINGER_MODE_SILENT)) return@Runnable
        when (ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> IslandHub.post(Alert(AlertKind.SILENT, "Silent"))
            AudioManager.RINGER_MODE_VIBRATE -> IslandHub.post(Alert(AlertKind.VIBRATE, "Vibrate"))
            AudioManager.RINGER_MODE_NORMAL -> IslandHub.post(Alert(AlertKind.RING, "Ring"))
        }
    }

    private fun systemEvent(i: Intent) {
        when (i.action) {
            AudioManager.RINGER_MODE_CHANGED_ACTION -> if (Prefs.islandModes) {
                // wait a moment: Do Not Disturb mutes the ringer too, and then only the Focus alert should show
                val mode = i.getIntExtra(AudioManager.EXTRA_RINGER_MODE, -1)
                main.removeCallbacks(ringerAlert)
                ringerMode = mode
                main.postDelayed(ringerAlert, 450)
            }
            NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> if (Prefs.islandModes) {
                main.removeCallbacks(ringerAlert)
                lastFocusChange = android.os.SystemClock.uptimeMillis()
                val f = getSystemService(NotificationManager::class.java).currentInterruptionFilter
                IslandHub.post(Alert(if (f == NotificationManager.INTERRUPTION_FILTER_ALL) AlertKind.FOCUS_OFF else AlertKind.FOCUS_ON, "Focus"))
            }
            PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> if (Prefs.islandBattery) {
                val on = getSystemService(PowerManager::class.java).isPowerSaveMode
                IslandHub.post(Alert(if (on) AlertKind.LOW_POWER_ON else AlertKind.LOW_POWER_OFF, "Power Saving", level = batteryLevel()))
            }
            Intent.ACTION_AIRPLANE_MODE_CHANGED -> if (Prefs.islandModes) {
                val on = i.getBooleanExtra("state", Settings.Global.getInt(contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1)
                IslandHub.post(Alert(if (on) AlertKind.AIRPLANE_ON else AlertKind.AIRPLANE_OFF, "Airplane Mode"))
            }
            Intent.ACTION_POWER_CONNECTED -> if (Prefs.islandBattery) {
                // the level settles a moment after plugging in
                main.postDelayed({ IslandHub.post(Alert(AlertKind.CHARGING, "Charging", level = batteryLevel(), duration = 2800)) }, 250)
            }
            Intent.ACTION_BATTERY_LOW -> if (Prefs.islandBattery) IslandHub.post(Alert(AlertKind.LOW_BATTERY, "Low Battery", level = batteryLevel(), duration = 3200))
            Intent.ACTION_USER_PRESENT -> if (Prefs.islandUnlock) IslandHub.post(Alert(AlertKind.UNLOCK, "Unlocked", duration = 1100))
            Intent.ACTION_SCREEN_ON -> island?.invalidate()
        }
    }
}
