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

    private val listeners = mutableListOf<() -> Unit>()
    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    /** Packages that currently have notifications, most first. */
    fun activePackages(): List<String> = counts.entries.filter { it.value > 0 }.sortedByDescending { it.value }.map { it.key }

    fun update(newCounts: Map<String, Int>) {
        counts = newCounts
        refresh()
        listeners.toList().forEach { it() }
    }

    fun refresh() {
        views.entries.toList().forEach { (v, k) -> v.setBadge(countFor(k)) }
    }
}

/** Recent email notifications (from any mail app), for the Inbox widget. */
object MailStore {
    class Mail(val pkg: String, val sender: String, val subject: String, val time: Long, val intent: android.app.PendingIntent?)

    private val MAIL_APPS = setOf(
        "com.google.android.gm", "com.microsoft.office.outlook", "com.samsung.android.email.provider",
        "com.yahoo.mobile.client.android.mail", "ch.protonmail.android", "com.fsck.k9", "com.android.email",
        "com.readdle.spark", "com.easilydo.mail", "me.bluemail.mail",
    )
    var mails: List<Mail> = emptyList()
        private set
    private val listeners = mutableListOf<() -> Unit>()
    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    fun isMail(sbn: StatusBarNotification) =
        sbn.packageName in MAIL_APPS || sbn.notification.category == Notification.CATEGORY_EMAIL

    fun update(list: List<Mail>) {
        mails = list.sortedByDescending { it.time }
        listeners.toList().forEach { it() }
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
        val mails = ArrayList<MailStore.Mail>()
        val withChildren = HashSet<String>()
        for (sbn in list) {
            if (!MailStore.isMail(sbn)) continue
            val n = sbn.notification
            val ex = n.extras
            val summary = (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0
            if (!summary) {
                val sender = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: continue
                val subject = (ex.getCharSequence(Notification.EXTRA_TEXT) ?: ex.getCharSequence(Notification.EXTRA_BIG_TEXT))?.toString() ?: ""
                mails.add(MailStore.Mail(sbn.packageName, sender, subject, sbn.postTime, n.contentIntent))
                withChildren.add(sbn.packageName)
            }
        }
        for (sbn in list) {
            if (!MailStore.isMail(sbn) || sbn.packageName in withChildren) continue
            val n = sbn.notification
            if ((n.flags and Notification.FLAG_GROUP_SUMMARY) == 0) continue
            n.extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.forEach { line ->
                val t = line.toString()
                val sender = t.substringBefore("  ").ifBlank { t.substringBefore(" ") }
                mails.add(MailStore.Mail(sbn.packageName, sender, t.removePrefix(sender).trim(), sbn.postTime, n.contentIntent))
            }
        }
        main.post { MailStore.update(mails) }
        for (sbn in list) {
            if (sbn.isOngoing) continue
            if ((sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) continue
            if (rankings != null && rankings.getRanking(sbn.key, r) && !r.canShowBadge()) continue
            map[sbn.packageName] = (map[sbn.packageName] ?: 0) + 1
        }
        main.post { Badges.update(map) }
    }
}
