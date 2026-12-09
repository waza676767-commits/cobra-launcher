package dev.mango.os.island

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import dev.mango.os.core.Prefs

/** What a live activity is about; also its priority (higher wins the island). */
enum class Kind(val priority: Int) {
    CALL(90), ALARM(95), TIMER(70), NAV(65), RECORDING(60), MEDIA(50), PROGRESS(40), FLASHLIGHT(30), ONGOING(20)
}

enum class Role { ACCEPT, DECLINE, NEUTRAL }

class Act(val title: String, val intent: PendingIntent?, val role: Role)

/** Something that keeps running (a call, music, a timer…): shown in the island until it ends. */
class Live(val id: String, val kind: Kind) {
    var pkg = ""
    var title = ""
    var text = ""
    /** For chronometers: the moment it counts from (or down to), wall-clock ms. */
    var base = 0L
    var countDown = false
    var showChrono = false
    var progress = -1
    var progressMax = 0
    var indeterminate = false
    var incoming = false
    var actions: List<Act> = emptyList()
    var contentIntent: PendingIntent? = null
    var art: Bitmap? = null
    var accent = Color.WHITE
    var playing = false
    var updated = 0L
    // music position
    var duration = 0L
    var position = 0L
    var positionAt = 0L
    var speed = 1f

    val priority: Int get() = if (kind == Kind.CALL && incoming) 100 else kind.priority

    /** Text a chronometer would show right now. */
    fun chrono(now: Long = System.currentTimeMillis()): String {
        val ms = if (countDown) (base - now).coerceAtLeast(0) else (now - base).coerceAtLeast(0)
        val t = ms / 1000
        val h = t / 3600
        val m = (t / 60) % 60
        val s = t % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    fun musicPosition(): Long =
        if (playing) (position + ((SystemClock.elapsedRealtime() - positionAt) * speed).toLong()).coerceIn(0, if (duration > 0) duration else Long.MAX_VALUE) else position
}

enum class AlertKind { MESSAGE, SILENT, VIBRATE, RING, FOCUS_ON, FOCUS_OFF, LOW_POWER_ON, LOW_POWER_OFF, AIRPLANE_ON, AIRPLANE_OFF, CHARGING, LOW_BATTERY, HEADPHONES, UNLOCK, DEMO }

/** A short heads-up (a message, "Silent", "Charging"…) that takes the island for a moment. */
class Alert(
    val kind: AlertKind,
    val title: String,
    val text: String = "",
    val pkg: String? = null,
    val icon: Bitmap? = null,
    val contentIntent: PendingIntent? = null,
    val level: Int = 0,
    val duration: Long = 2600L,
    val actions: List<Act> = emptyList()
)

/**
 * Everything the Dynamic Island can show. Fed by the notification listener (calls, timers,
 * navigation, downloads, messages…), the media session (music) and the island service (battery,
 * ring/silent, Focus, headphones…). The view just asks for [shown] and [alert].
 */
object IslandHub {
    private val lives = LinkedHashMap<String, Live>()
    private val alerts = ArrayDeque<Alert>()
    var alert: Alert? = null
        private set
    private val snoozed = HashMap<String, Long>()
    private val listeners = ArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    var foregroundPkg: String? = null
        private set
    private var ownPkg = "dev.mango.os"
    private val seenMessages = LinkedHashMap<String, Int>()

    fun listen(l: () -> Unit) { listeners.add(l) }
    fun unlisten(l: () -> Unit) { listeners.remove(l) }
    private fun changed() = listeners.toList().forEach { it() }

    /** Live activities to show, best first (snoozed ones and the app you're in are left out). */
    fun shown(): List<Live> = lives.values
        .filter { allowed(it.kind) && (snoozed[it.id]?.let { at -> it.updated > at } ?: true) && it.pkg != foregroundPkg }
        .sortedWith(compareByDescending<Live> { if (it.id == front && it.priority < 100) 99 else it.priority }.thenByDescending { it.updated })

    /** The activity you swiped to: it stays in front of the others until it ends. */
    private var front: String? = null

    /** Swipe on the island with two activities: the other one comes to the front. */
    fun cycle() {
        val list = shown()
        if (list.size < 2) return
        front = list[1].id
        changed()
    }

    private fun allowed(k: Kind) = when (k) {
        Kind.CALL -> Prefs.islandCalls
        Kind.ALARM, Kind.TIMER -> Prefs.islandTimers
        Kind.NAV -> Prefs.islandNav
        Kind.MEDIA -> Prefs.islandMusic
        Kind.RECORDING -> Prefs.islandRecording
        Kind.PROGRESS, Kind.ONGOING -> Prefs.islandProgress
        Kind.FLASHLIGHT -> Prefs.islandFlashlight
    }

    /** The user swiped it away: hide until it changes. */
    fun snooze(id: String) {
        snoozed[id] = lives[id]?.updated ?: System.currentTimeMillis()
        changed()
    }

    fun setForeground(pkg: String?) {
        if (pkg == foregroundPkg) return
        foregroundPkg = pkg
        changed()
    }

    // ------------------------------------------------------------------ alerts

    fun post(a: Alert) {
        if (dev.mango.os.BuildConfig.DEBUG) android.util.Log.d("IslandAlert", "${a.kind} ${a.title}")
        // the same kind again (e.g. flipping Silent on and off quickly): update it instead of queueing
        if (a.kind != AlertKind.MESSAGE) {
            if (alert?.kind?.let { sameGroup(it, a.kind) } == true) {
                alert = a
                main.removeCallbacks(endAlert)
                main.postDelayed(endAlert, a.duration)
                changed()
                return
            }
            val i = alerts.indexOfLast { sameGroup(it.kind, a.kind) }
            if (i >= 0) { alerts[i] = a; return }
        }
        if (alert == null) {
            alert = a
            main.postDelayed(endAlert, a.duration)
        } else {
            if (alerts.size > 4) alerts.removeFirst()
            alerts.addLast(a)
        }
        changed()
    }

    private fun sameGroup(x: AlertKind, y: AlertKind): Boolean {
        fun g(k: AlertKind) = when (k) {
            AlertKind.SILENT, AlertKind.VIBRATE, AlertKind.RING -> 1
            AlertKind.FOCUS_ON, AlertKind.FOCUS_OFF -> 2
            AlertKind.LOW_POWER_ON, AlertKind.LOW_POWER_OFF -> 3
            AlertKind.AIRPLANE_ON, AlertKind.AIRPLANE_OFF -> 4
            else -> 10 + k.ordinal
        }
        return g(x) == g(y)
    }

    /** Keep the current alert up while it's being looked at (expanded / touched). */
    fun holdAlert() = main.removeCallbacks(endAlert)
    fun releaseAlert(delay: Long = 1800L) { main.removeCallbacks(endAlert); main.postDelayed(endAlert, delay) }

    fun dismissAlert() {
        main.removeCallbacks(endAlert)
        endAlert.run()
    }

    private val endAlert: Runnable = object : Runnable {
        override fun run() {
            alert = alerts.removeFirstOrNull()
            alert?.let { main.postDelayed(this, it.duration) }
            changed()
        }
    }

    // ------------------------------------------------------------------ live activities

    fun putLive(l: Live) {
        l.updated = System.currentTimeMillis()
        lives[l.id] = l
        changed()
    }

    fun removeLive(id: String) {
        if (front == id) front = null
        if (lives.remove(id) != null) changed()
    }

    fun live(id: String): Live? = lives[id]

    // ------------------------------------------------------------------ notifications

    /** [quiet]: it was already there when we connected, so no heads-up for it. */
    fun onPosted(sbn: StatusBarNotification, ranking: NotificationListenerService.RankingMap?, quiet: Boolean = false) {
        if (sbn.packageName == ownPkg) return
        val n = sbn.notification
        val ex = n.extras
        if (ex.containsKey(Notification.EXTRA_MEDIA_SESSION)) return // music comes from the media session
        val title = (ex.getCharSequence(Notification.EXTRA_TITLE) ?: ex.getCharSequence(Notification.EXTRA_TITLE_BIG))?.toString().orEmpty().trim()
        val text = (ex.getCharSequence(Notification.EXTRA_TEXT) ?: ex.getCharSequence(Notification.EXTRA_BIG_TEXT))?.toString().orEmpty().trim()
        val cat = n.category
        val ongoing = sbn.isOngoing
        val callType = ex.getInt("android.callType", 0)
        val chrono = ex.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)
        val countDown = ex.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN)
        val pMax = ex.getInt(Notification.EXTRA_PROGRESS_MAX, 0)
        val indet = ex.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)
        val pkgLow = sbn.packageName.lowercase()
        val kind: Kind? = when {
            cat == Notification.CATEGORY_CALL || callType != 0 -> Kind.CALL
            // running timers / stopwatches tick a chronometer (Google Clock files timers under "alarm")
            cat == Notification.CATEGORY_STOPWATCH || (ongoing && chrono && (cat == Notification.CATEGORY_ALARM || "clock" in pkgLow || "timer" in title.lowercase())) -> Kind.TIMER
            cat == Notification.CATEGORY_ALARM && ongoing -> Kind.ALARM
            cat == Notification.CATEGORY_NAVIGATION -> Kind.NAV
            ongoing && "clock" in pkgLow && cat != Notification.CATEGORY_REMINDER -> Kind.TIMER
            ongoing && (("recorder" in pkgLow) || ("record" in title.lowercase())) -> Kind.RECORDING
            ongoing && (pMax > 0 || indet) && cat != Notification.CATEGORY_SERVICE -> Kind.PROGRESS
            ongoing && chrono -> Kind.ONGOING
            else -> null
        }
        if (kind != null) {
            val l = lives[sbn.key]?.takeIf { it.kind == kind } ?: Live(sbn.key, kind)
            l.pkg = sbn.packageName
            l.title = when (kind) {
                Kind.CALL -> {
                    @Suppress("DEPRECATION")
                    val person = ex.getParcelable<android.app.Person>("android.callPerson")
                    (person?.name?.toString() ?: title).ifEmpty { "Call" }
                }
                Kind.ALARM -> title.ifEmpty { "Alarm" }
                Kind.TIMER -> title.ifEmpty { "Timer" }
                else -> title
            }
            l.text = text
            l.base = n.`when`
            l.countDown = countDown
            l.showChrono = chrono
            l.progress = ex.getInt(Notification.EXTRA_PROGRESS, -1)
            l.progressMax = pMax
            l.indeterminate = indet
            l.incoming = kind == Kind.CALL && (callType == 1 || (n.fullScreenIntent != null && !chrono && !ongoingCallText(text)))
            l.contentIntent = n.contentIntent
            l.actions = (n.actions ?: emptyArray()).take(3).map { a -> Act(a.title?.toString().orEmpty(), a.actionIntent, roleOf(a)) }
            val large = n.getLargeIcon()?.let { loadIcon(it, sbn) }
            l.art = if (kind == Kind.CALL) large else large ?: icon(sbn.packageName)
            l.accent = when (kind) {
                Kind.CALL -> 0xFF30D158.toInt()
                Kind.ALARM, Kind.TIMER -> 0xFFFF9F0A.toInt()
                Kind.NAV -> 0xFF30D158.toInt()
                Kind.RECORDING -> 0xFFFF453A.toInt()
                else -> 0xFF0A84FF.toInt()
            }
            val isNew = !lives.containsKey(sbn.key)
            val wasIncoming = lives[sbn.key]?.incoming == true
            putLive(l)
            if (wasIncoming && !l.incoming) wantCompact?.invoke(l.id)
            if (isNew && !quiet && (l.incoming || kind == Kind.ALARM)) wantExpand?.invoke(l.id)
            return
        }
        // a new message / notification: brief heads-up
        if (ongoing || quiet || !Prefs.islandMessages) return
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if (title.isEmpty() && text.isEmpty()) return
        val r = NotificationListenerService.Ranking()
        val importance = if (ranking?.getRanking(sbn.key, r) == true) r.importance else NotificationManager.IMPORTANCE_DEFAULT
        if (importance < NotificationManager.IMPORTANCE_DEFAULT) return
        if (sbn.packageName == foregroundPkg) return
        val sig = (title + "|" + text).hashCode()
        if (seenMessages[sbn.key] == sig) return
        if ((n.flags and Notification.FLAG_ONLY_ALERT_ONCE) != 0 && seenMessages.containsKey(sbn.key)) return
        seenMessages[sbn.key] = sig
        if (seenMessages.size > 60) seenMessages.remove(seenMessages.keys.first())
        val replyless = (n.actions ?: emptyArray()).filter { it.remoteInputs.isNullOrEmpty() }.take(2)
        // chats: the newest message and who sent it (group chats: "Name: message" under the group name)
        var showTitle = title
        var showText = text
        try {
            @Suppress("DEPRECATION")
            val last = ex.getParcelableArray(Notification.EXTRA_MESSAGES)?.lastOrNull() as? android.os.Bundle
            if (last != null) {
                @Suppress("DEPRECATION")
                val sender = (last.getParcelable<android.app.Person>("sender_person")?.name ?: last.getCharSequence("sender"))?.toString()
                val body = last.getCharSequence("text")?.toString()
                val convo = ex.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
                val group = ex.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)
                if (!body.isNullOrBlank()) {
                    showTitle = (if (group) convo else sender ?: convo) ?: title
                    showText = if (group && !sender.isNullOrBlank()) "$sender: $body" else body
                }
            }
        } catch (e: Exception) {
        }
        post(
            Alert(
                AlertKind.MESSAGE, showTitle.ifEmpty { appLabel?.invoke(sbn.packageName) ?: "" }, showText, sbn.packageName,
                n.getLargeIcon()?.let { loadIcon(it, sbn) } ?: icon(sbn.packageName), n.contentIntent, duration = 4200L,
                actions = replyless.map { a -> Act(a.title?.toString().orEmpty(), a.actionIntent, Role.NEUTRAL) }
            )
        )
    }

    fun onRemoved(sbn: StatusBarNotification) {
        removeLive(sbn.key)
        seenMessages.remove(sbn.key)
    }

    /** Ask the island to open an activity right away (incoming call, ringing alarm). */
    var wantExpand: ((String) -> Unit)? = null
    /** An incoming call was answered: fold the island back to the compact call timer. */
    var wantCompact: ((String) -> Unit)? = null
    var appLabel: ((String) -> String?)? = null
    var context: android.content.Context? = null

    private fun ongoingCallText(t: String) = t.any { it.isDigit() } && ':' in t

    private fun roleOf(a: Notification.Action): Role {
        if (a.semanticAction == Notification.Action.SEMANTIC_ACTION_CALL) return Role.ACCEPT
        val t = a.title?.toString()?.lowercase().orEmpty()
        val decline = listOf("decline", "reject", "hang up", "end", "stop", "dismiss", "cancel", "respinge", "închide", "inchide", "refuz", "oprește", "opreste", "anul")
        val accept = listOf("answer", "accept", "răspunde", "raspunde", "preia")
        return when {
            accept.any { it in t } -> Role.ACCEPT
            decline.any { it in t } -> Role.DECLINE
            else -> Role.NEUTRAL
        }
    }

    private val icons = android.util.LruCache<String, Bitmap>(24)

    /** The app's icon in the current Mango style (cached). */
    fun icon(pkg: String): Bitmap? {
        icons.get(pkg)?.let { return it }
        val b = try {
            val e = dev.mango.os.data.AppRepository.forPackage(pkg)
            if (e != null) dev.mango.os.gfx.IconFactory.render(e, 144, dev.mango.os.gfx.IconFactory.style, dev.mango.os.gfx.IconFactory.tint)
            else context?.packageManager?.getApplicationIcon(pkg)?.let { d ->
                dev.mango.os.gfx.IconFactory.renderDrawable(d, 144, dev.mango.os.gfx.IconFactory.style, dev.mango.os.gfx.IconFactory.tint)
            }
        } catch (e: Throwable) {
            null
        } ?: return null
        icons.put(pkg, b)
        return b
    }

    fun flushIcons() = icons.evictAll()

    private fun loadIcon(i: Icon, sbn: StatusBarNotification): Bitmap? = try {
        val ctx = context ?: return null
        val d = i.loadDrawable(ctx) ?: return null
        val s = 144
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, s, s)
        d.draw(android.graphics.Canvas(b))
        b
    } catch (e: Exception) {
        null
    }

    // ------------------------------------------------------------------ music

    /**
     * Like iOS: a paused song leaves the island a few seconds after it stops (it stays while you
     * have it open), and a session that's already paused never shows up there at all.
     */
    private val pauseTimeout: Runnable = object : Runnable {
        override fun run() {
            if (isOpen?.invoke("media") == true) { main.postDelayed(this, PAUSED_LINGER); return }
            if (lives["media"]?.playing == false) removeLive("media")
        }
    }
    /** Asks the island whether an activity is open (expanded) right now. */
    var isOpen: ((String) -> Boolean)? = null
    private const val PAUSED_LINGER = 6_000L

    fun onMedia(mc: MediaController?) {
        val md = mc?.metadata
        if (mc == null || md == null) {
            removeLive("media")
            return
        }
        val st = mc.playbackState
        val playing = st?.state == PlaybackState.STATE_PLAYING || st?.state == PlaybackState.STATE_BUFFERING
        val art = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        applyMedia(
            mc.packageName, md.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty(),
            md.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty(),
            art, playing, md.getLong(MediaMetadata.METADATA_KEY_DURATION), st?.position ?: 0L,
            st?.lastPositionUpdateTime ?: SystemClock.elapsedRealtime(), st?.playbackSpeed ?: 1f, mc.sessionActivity
        )
    }

    /** Everything [onMedia] does once the controller is read (also driven by the debug hook). */
    fun applyMedia(
        pkg: String, titleNow: String, artist: String, art: Bitmap?, playing: Boolean,
        duration: Long, position: Long, positionAt: Long, speed: Float, intent: android.app.PendingIntent?
    ) {
        if (!playing && !lives.containsKey("media")) return
        val l = lives["media"] ?: Live("media", Kind.MEDIA)
        val wasTitle = l.title
        val wasPlaying = l.playing
        val fresh = !lives.containsKey("media")
        if (art !== l.art) l.accent = if (art != null) accentOf(art) else 0xFFFF375F.toInt()
        l.pkg = pkg
        l.title = titleNow
        l.text = artist
        l.art = art
        l.playing = playing
        l.duration = duration
        l.position = position
        l.positionAt = positionAt
        l.speed = speed
        l.contentIntent = intent
        // only a real play → pause change starts the countdown; later updates while paused don't reset it
        if (playing) main.removeCallbacks(pauseTimeout)
        else if (wasPlaying || fresh) { main.removeCallbacks(pauseTimeout); main.postDelayed(pauseTimeout, PAUSED_LINGER) }
        // keep its place in the "newest" order unless the song changed
        lives["media"] = l
        if (fresh || wasTitle != titleNow || wasPlaying != playing) l.updated = System.currentTimeMillis()
        changed()
    }

    var mediaController: MediaController? = null

    /** The most colourful pixel colour of the artwork: tints the waveform like iOS does. */
    fun accentOf(b: Bitmap): Int {
        val s = Bitmap.createScaledBitmap(b, 12, 12, true)
        var best = 0xFFFF375F.toInt()
        var bestScore = -1f
        val hsv = FloatArray(3)
        for (y in 0 until 12) for (x in 0 until 12) {
            val c = s.getPixel(x, y)
            Color.colorToHSV(c, hsv)
            val score = hsv[1] * (0.4f + hsv[2])
            if (hsv[2] > 0.35f && score > bestScore) { bestScore = score; best = c }
        }
        Color.colorToHSV(best, hsv)
        hsv[2] = maxOf(hsv[2], 0.85f)
        hsv[1] = maxOf(hsv[1], 0.45f)
        return Color.HSVToColor(hsv)
    }
}
