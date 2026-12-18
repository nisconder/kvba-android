package dev.kvba.reader

import android.app.*
import android.os.Bundle

/** Real system notifications for synthetic, in-memory stories. Never pair or connect to a network. */
class NoticeChecks : Instrumentation() {
    private var editions = false
    override fun onCreate(arguments: Bundle?) {
        editions = arguments?.getString("editions") == "yes"
        start()
    }

    private fun issue(vararg categories: String): Issue {
        val stories = categories.mapIndexed { index, category ->
            """<item><guid>brief-${index.toString().padStart(24,'0')}</guid>
              <pubDate>Fri, 18 Dec 2026 03:59:00 +0000</pubDate><category>$category</category>
              <title>private-story</title><description>private-content</description>
              <content:encoded>&lt;p&gt;one&lt;/p&gt;&lt;p&gt;two&lt;/p&gt;&lt;p&gt;three&lt;/p&gt;</content:encoded></item>"""
        }.joinToString("")
        return Issue("""<rss xmlns:content="http://purl.org/rss/1.0/modules/content/"><channel><title>private-name</title>$stories</channel></rss>""".toByteArray())
    }

    override fun onStart() {
        try {
            waitForIdleSync()
            val app = targetContext.applicationContext as Library
            check(app.packageName == "dev.kvba.reader.lab")
            val manager = app.getSystemService(NotificationManager::class.java)
            check(manager.areNotificationsEnabled()) { "Grant POST_NOTIFICATIONS to the lab application only." }
            if (editions) {
                app.worker.submit {}.get()
                val result = checkEditions(app, manager)
                finish(Activity.RESULT_OK, Bundle().apply { putString("result", result) })
                return
            }
            val entry = app.Entry("KVBA1:owner/demo:" + "1".repeat(32) + ":" + "A".repeat(43), "/feeds/" + "A".repeat(43))
            val initial = issue()
            val mixed = issue("待确认", "进展汇总", "学习", "已复查")
            fun assertCount(n: Int) {
                repeat(60) {
                    Thread.sleep(50)
                    if (manager.activeNotifications.size == n) return
                }
                error("Expected $n notifications, got " + manager.activeNotifications.size)
            }
            app.notices = false
            app.running = true
            app.announce(entry, initial, mixed)
            assertCount(0)
            app.notices = true
            app.render = {}
            app.announce(entry, initial, mixed)
            assertCount(0)
            app.render = null
            app.announce(entry, initial, mixed)
            assertCount(2)
            for (post in manager.activeNotifications) {
                val n = post.notification
                check(n.visibility == Notification.VISIBILITY_SECRET && n.contentIntent != null)
                check("private" !in n.extras.getString(Notification.EXTRA_TITLE).orEmpty())
                check("private" !in n.extras.getString(Notification.EXTRA_TEXT).orEmpty())
            }
            check(manager.getNotificationChannel("action").importance == NotificationManager.IMPORTANCE_DEFAULT)
            check(manager.getNotificationChannel("digest").importance == NotificationManager.IMPORTANCE_LOW)
            val revised = issue("已复查","进展汇总")
            app.announce(entry, mixed, revised)
            assertCount(1)
            check(manager.activeNotifications.single().notification.channelId == "digest")
            app.notices = false
            assertCount(0)
            app.running = false
            finish(Activity.RESULT_OK, Bundle().apply { putString("result", "alerts=1 digests=1 silent=2 closed=1 cleared=true") })
        } catch (e: Throwable) {
            finish(Activity.RESULT_CANCELED, Bundle().apply { putString("reason", e.stackTraceToString().take(800)) })
        }
    }
}
