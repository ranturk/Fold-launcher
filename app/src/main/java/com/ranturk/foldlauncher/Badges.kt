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

/** Every app's current notifications (newest first), for previews on the clean screen. */
object NotifStore {
    class Note(val title: String, val text: String, val time: Long, val content: android.app.PendingIntent?, val key: String)
    @Volatile var byPkg: Map<String, List<Note>> = emptyMap()
        private set
    private val listeners = mutableListOf<() -> Unit>()
    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    fun update(m: Map<String, List<Note>>) {
        byPkg = m
        listeners.toList().forEach { it() }
    }
}

/** Recent email notifications (from any mail app), for the Inbox widget. */
/** The latest notification each app is showing, for live app bubbles (e.g. a VPN's "Connected to Seattle"). */
object LiveStore {
    class Live(
        val title: String, val text: String, val color: Int,
        val content: android.app.PendingIntent?, val actions: List<Pair<String, android.app.PendingIntent>>,
    )
    @Volatile var live: Map<String, Live> = emptyMap()
        private set
    private val listeners = mutableListOf<() -> Unit>()
    fun add(l: () -> Unit) { listeners.add(l) }
    fun remove(l: () -> Unit) { listeners.remove(l) }
    fun update(m: Map<String, Live>) {
        live = m
        listeners.toList().forEach { it() }
    }
}

object MailStore {
    class Mail(
        val pkg: String, val sender: String, val subject: String, val time: Long, val intent: android.app.PendingIntent?,
        val account: String = "", val reply: Notification.Action? = null,
        val key: String = "", val actions: List<Notification.Action> = emptyList(), val body: String = "",
    )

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

    companion object {
        @Volatile var instance: BadgeService? = null

        /** Swipe an email away from a card: clears its notification (like sliding it off the shade). */
        fun dismiss(key: String) = try { instance?.cancelNotification(key); true } catch (e: Exception) { false }
    }

    override fun onCreate() { super.onCreate(); instance = this }
    override fun onDestroy() { instance = null; super.onDestroy() }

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
        // Outlook / Gmail put the account address on the group summary; children borrow it.
        val groupAccount = HashMap<String, String>()
        for (sbn in list) {
            val n = sbn.notification
            if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0 && n.group != null) {
                val a = (n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT) ?: n.extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT))?.toString()
                if (!a.isNullOrBlank()) groupAccount[sbn.packageName + "|" + n.group] = a
            }
        }
        for (sbn in list) {
            if (!MailStore.isMail(sbn)) continue
            val n = sbn.notification
            val ex = n.extras
            val summary = (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0
            if (!summary) {
                val sender = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: continue
                val subject = (ex.getCharSequence(Notification.EXTRA_TEXT) ?: ex.getCharSequence(Notification.EXTRA_BIG_TEXT))?.toString() ?: ""
                val acct = (ex.getCharSequence(Notification.EXTRA_SUB_TEXT) ?: ex.getCharSequence(Notification.EXTRA_SUMMARY_TEXT))?.toString()
                    ?.takeIf { it.isNotBlank() } ?: groupAccount[sbn.packageName + "|" + n.group] ?: ""
                val reply = n.actions?.firstOrNull { it.remoteInputs?.isNotEmpty() == true }
                val body = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString() ?: ""
                mails.add(MailStore.Mail(sbn.packageName, sender, subject, sbn.postTime, n.contentIntent, acct, reply,
                    sbn.key, n.actions?.toList() ?: emptyList(), body))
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
                val acct = (n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT) ?: n.extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT))?.toString() ?: ""
                mails.add(MailStore.Mail(sbn.packageName, sender, t.removePrefix(sender).trim(), sbn.postTime, n.contentIntent, acct))
            }
        }
        main.post { MailStore.update(mails) }
        // Remember every account seen in mail notifications, so cards can be set to one even when the inbox is empty.
        try {
            val sp = androidx.preference.PreferenceManager.getDefaultSharedPreferences(this)
            mails.filter { it.account.isNotBlank() }.groupBy { it.pkg }.forEach { (pkg, list) ->
                val key = "mail_accounts_$pkg"
                val old = sp.getStringSet(key, emptySet()) ?: emptySet()
                val all = old + list.map { it.account.trim() }
                if (all.size != old.size) sp.edit().putStringSet(key, all).apply()
            }
        } catch (_: Exception) {
        }
        for (sbn in list) {
            if (sbn.isOngoing) continue
            if ((sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) continue
            if (rankings != null && rankings.getRanking(sbn.key, r) && !r.canShowBadge()) continue
            map[sbn.packageName] = (map[sbn.packageName] ?: 0) + 1
        }
        main.post { Badges.update(map) }
        // Live bubbles: prefer an app's ongoing notification (status), else its newest one.
        val live = HashMap<String, LiveStore.Live>()
        val best = HashMap<String, StatusBarNotification>()
        for (sbn in list) {
            if ((sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) continue
            val cur = best[sbn.packageName]
            if (cur == null || (sbn.isOngoing && !cur.isOngoing) || (sbn.isOngoing == cur.isOngoing && sbn.postTime > cur.postTime)) {
                best[sbn.packageName] = sbn
            }
        }
        for ((pkg, sbn) in best) {
            val n = sbn.notification
            val ex = n.extras
            val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
            val text = (ex.getCharSequence(Notification.EXTRA_TEXT) ?: ex.getCharSequence(Notification.EXTRA_SUB_TEXT))?.toString() ?: ""
            if (title.isBlank() && text.isBlank()) continue
            val acts = n.actions?.mapNotNull { a -> a.actionIntent?.let { (a.title?.toString() ?: "") to it } }?.filter { it.first.isNotBlank() } ?: emptyList()
            live[pkg] = LiveStore.Live(title, text, n.color, n.contentIntent, acts)
        }
        main.post { LiveStore.update(live) }
        val notes = HashMap<String, MutableList<NotifStore.Note>>()
        for (sbn in list) {
            val n = sbn.notification
            if (sbn.isOngoing || (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) continue
            val ex = n.extras
            val title = (ex.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE) ?: ex.getCharSequence(Notification.EXTRA_TITLE))?.toString() ?: ""
            // Messaging apps: the newest message in the thread.
            @Suppress("DEPRECATION") val msgs = ex.getParcelableArray(Notification.EXTRA_MESSAGES)
            val lastMsg = msgs?.lastOrNull()?.let { (it as? android.os.Bundle)?.getCharSequence("text")?.toString() }
            val text = lastMsg ?: (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString() ?: ""
            if (title.isBlank() && text.isBlank()) continue
            notes.getOrPut(sbn.packageName) { ArrayList() } += NotifStore.Note(title, text, sbn.postTime, n.contentIntent, sbn.key)
        }
        val sorted = notes.mapValues { (_, v) -> v.sortedByDescending { it.time } }
        main.post { NotifStore.update(sorted) }
    }
}
