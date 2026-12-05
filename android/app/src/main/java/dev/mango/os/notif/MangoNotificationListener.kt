package dev.mango.os.notif

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import dev.mango.os.data.NotificationHub
import dev.mango.os.island.IslandHub

/**
 * Gives Mango the phone's notifications (lock screen list, icon badges, now playing, and the
 * Dynamic Island's calls / timers / messages). The system keeps it bound once the user allows
 * "Notification access"; it does no work of its own.
 */
class MangoNotificationListener : NotificationListenerService() {
    override fun onListenerConnected() {
        NotificationHub.attach(this)
        IslandHub.context = applicationContext
        // things already running (a call, a timer…) show up in the island, without a heads-up
        try {
            val ranking = currentRanking
            activeNotifications?.forEach { IslandHub.onPosted(it, ranking, quiet = true) }
        } catch (e: Exception) {
        }
    }

    override fun onListenerDisconnected() {
        NotificationHub.detach()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        NotificationHub.posted(sbn)
        island(sbn, null)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification, rankingMap: RankingMap?) {
        NotificationHub.posted(sbn)
        island(sbn, rankingMap)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        NotificationHub.removed(sbn)
        IslandHub.onRemoved(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap?) {
        NotificationHub.removed(sbn)
        IslandHub.onRemoved(sbn)
    }

    private fun island(sbn: StatusBarNotification, ranking: RankingMap?) {
        try {
            IslandHub.onPosted(sbn, ranking)
        } catch (e: Exception) {
        }
    }
}
