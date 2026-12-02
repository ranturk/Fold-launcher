package com.ranturk.foldlauncher

import android.app.Notification
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.WeakHashMap

/** Notification counts per app, pushed to every icon on screen. */
object Badges {
    var enabled = true
    private var counts: Map<String, Int> = emptyMap()
    private val views = WeakHashMap<IconView, List<String>>()

    private fun pkgOf(key: String) = key.substringBefore('/')

    fun countFor(keys: List<String>): Int =
        if (!enabled) 0 else keys.map { pkgOf(it) }.distinct().sumOf { counts[it] ?: 0 }

    fun bind(v: IconView, keys: List<String>) {
        views[v] = keys
        v.setBadge(countFor(keys))
    }

    fun update(newCounts: Map<String, Int>) {
        counts = newCounts
        refresh()
    }

    fun refresh() {
        views.entries.toList().forEach { (v, k) -> v.setBadge(countFor(k)) }
    }
}

class BadgeService : NotificationListenerService() {
    private val main = Handler(Looper.getMainLooper())

    override fun onListenerConnected() = recompute()
    override fun onListenerDisconnected() {
        main.post { Badges.update(emptyMap()) }
    }
    override fun onNotificationPosted(sbn: StatusBarNotification?) = recompute()
    override fun onNotificationRemoved(sbn: StatusBarNotification?) = recompute()
    override fun onNotificationRankingUpdate(rankingMap: RankingMap?) = recompute()

    private fun recompute() {
        val list = try {
            activeNotifications
        } catch (e: Exception) {
            null
        } ?: return
        val rankings = try {
            currentRanking
        } catch (e: Exception) {
            null
        }
        val r = Ranking()
        val map = HashMap<String, Int>()
        for (sbn in list) {
            if (sbn.isOngoing) continue
            if ((sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) continue
            if (rankings != null && rankings.getRanking(sbn.key, r) && !r.canShowBadge()) continue
            map[sbn.packageName] = (map[sbn.packageName] ?: 0) + 1
        }
        main.post { Badges.update(map) }
    }
}
