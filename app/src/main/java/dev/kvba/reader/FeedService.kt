package dev.kvba.reader

import android.app.*
import android.content.Intent
import android.content.pm.PackageManager
import android.os.*
import java.io.IOException
import java.util.concurrent.*
import androidx.core.content.edit
import kotlin.concurrent.thread

private const val CHANNEL = "local_reader"
private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
private const val NEWS = 2

private val Library.center get() = getSystemService(NotificationManager::class.java)
internal var Library.notices: Boolean
    get() = reading.getBoolean("notify", false) && center.areNotificationsEnabled()
    set(enabled) {
        reading.edit { putBoolean("notify", enabled) }
        if (!enabled) center.activeNotifications.filter { it.id == NEWS }.forEach { center.cancel(it.tag, NEWS) }
    }

internal fun Library.clearNotice(project: String, id: String) = center.cancel(project + id, NEWS)

// Use only fixed wording outside the reader. An update to the same GUID is silent.
internal fun Library.announce(e: Library.Entry, before: Issue, after: Issue) {
    if (!notices) return
    if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
    val project = e.feed.id
    for (old in before.stories) if (after.stories.none { it.id == old.id && it.category == old.category })
        clearNotice(project, old.id)
    if (render != null || !running) return
    for (s in after.arrivals(before, e.read())) {
        val pending = s.pending()
        val channel = if (pending) NotificationChannel("action", "待确认", NotificationManager.IMPORTANCE_DEFAULT)
            else NotificationChannel("digest", "进展汇总", NotificationManager.IMPORTANCE_LOW)
        center.createNotificationChannel(channel)
        val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra("project", project).putExtra("shelf", (if (pending) Shelf.PENDING else Shelf.DIGEST).ordinal)
        val tag = project + s.id
        center.notify(tag, NEWS, Notification.Builder(this, channel.id).setSmallIcon(R.drawable.ic_kvba)
            .setContentTitle(if (pending) "有一项工作需要确认" else "有一份新进展汇总")
            .setContentText("打开 KVBA 查看简报").setAutoCancel(true).setVisibility(Notification.VISIBILITY_SECRET)
            .setContentIntent(PendingIntent.getActivity(this, tag.hashCode(), open, FLAGS)).build())
    }
}

/** Only started from the app. No boot receiver or implicit service restart. */
internal class FeedService : Service() {
    private val app get() = application as Library
    @Volatile private var stopped = false
    @Volatile private var server: Loopback? = null
    private var updates: ScheduledFuture<*>? = null

    override fun onBind(intent: Intent): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") stopSelf()
        return START_NOT_STICKY
    }
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "本机订阅", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, FeedService::class.java).setAction("stop"), FLAGS)
        startForeground(1, Notification.Builder(this, CHANNEL)
            .setContentTitle("KVBA 简报 · 本机订阅中").setContentText("定期检查新简报，供本机 RSS 阅读器读取")
            .setSmallIcon(R.drawable.ic_kvba).setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), FLAGS))
            .addAction(Notification.Action.Builder(null, "停止", stop).build()).build())
        updates = app.worker.scheduleWithFixedDelay({
            for (entry in app.entries) if (!stopped) entry.refreshIfOlderThan(60_000)
        }, 0, 5, TimeUnit.MINUTES)
        thread(name = "kvba-reader") {
            try {
                val listener = Loopback(app)
                server = listener
                if (stopped) return@thread listener.close()
                app.running = true
                app.changed()
                listener.serve()
            } catch (_: IOException) {
                app.message = "本机端口 17865 不可用，请稍后重新开启。"
                stopSelf()
            }
        }
    }
    override fun onDestroy() {
        stopped = true
        updates?.cancel(false)
        server?.close()
        app.running = false
        app.changed()
        super.onDestroy()
    }
}
