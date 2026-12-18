package dev.kvba.reader

import android.app.Instrumentation
import android.app.NotificationManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.io.File

/** Only synthetic assets from android_editions. No subscriptions, network access or persistent keys. */
internal fun Instrumentation.checkEditions(app: Library, manager: NotificationManager): String {
    check(app.packageName == "dev.kvba.reader.lab" && app.entries.isEmpty() && app.ready)
    fun asset(name: String) = context.assets.open("example$name").use { it.readBytes() }
    val code = asset(".code").decodeToString()
    check(code.startsWith("KVBA1:example/kvba-pages-lab:"))
    val entry = app.Entry(code, "/feeds/" + "D".repeat(43))
    // Instrumentation exits without a normal activity lifecycle. Synchronously
    // isolate just this synthetic feed so a repeated run starts unread.
    fun resetReading() = check(app.reading.edit().remove(entry.feed.id).remove("current").commit())
    resetReading()
    check(entry.read().isEmpty())
    fun receive(seq: Int, vararg expected: String) {
        entry.load(asset("-$seq.json"), persist = false)
        waitForIdleSync()
        check(entry.edition.snapshot.seq == seq.toLong())
        repeat(80) {
            Thread.sleep(40)
            val channels = manager.activeNotifications.map { it.notification.channelId }.sorted()
            if (channels == expected.sorted()) return
        }
        error("Unexpected notifications at edition $seq, unread remaining: ${entry.edition.issue.stories.count { it.id !in entry.read() }}, channels: ${manager.activeNotifications.map { it.notification.channelId }}")
    }
    app.running = true
    app.notices = false
    app.notices = true
    receive(1)
    app.entries.add(entry)
    try {
        receive(2, "action")
        val original = entry.edition.issue.stories.single()
        check(original.pending() && original.title.startsWith("2 项检查失败"))
        entry.mark(original.id, true)
        receive(3, "digest")
        val partial = entry.edition.issue.stories
        check(partial.size == 2 && partial.last().pending())
        check(partial.first().summary.contains("还有 1 项待复查（类型检查）"))
        val remaining = partial.last()
        check(remaining.id == original.id && remaining.id in entry.read())
        check(remaining.title == "还有 1 项待复查（类型检查）")
        check(remaining.paragraphs.any { "第一处类型错误" in it })
        check(remaining.paragraphs.none { "fake-argument" in it })
        val intent = Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("project", entry.feed.id)
        var activity = startActivitySync(Intent(intent).putExtra("shelf", Shelf.PENDING.ordinal))
        try {
            fun walk(view: View): Sequence<View> = sequence {
                yield(view)
                if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(walk(view.getChildAt(i)))
            }
            fun screen(name: String, expectedText: String, open: String? = null, excluded: String? = null) {
                Thread.sleep(150)
                waitForIdleSync()
                runOnMainSync {
                    val root = activity.window.decorView
                    val texts = walk(root).filterIsInstance<TextView>().toList()
                    check(texts.any { expectedText in it.text.toString() }) { "Missing text on $name" }
                    if (excluded != null) check(texts.none { excluded in it.text.toString() }) { "Mixed sections on $name" }
                    check(texts.none { "fake-argument" in it.text || "auth.rs" in it.text })
                    check(texts.filter { it.text.startsWith("KVBA") || "返回简报" in it.text }.all {
                        it.layout.getEllipsisCount(0) == 0
                    }) { "Truncated title on $name" }
                    val tabs = texts.filter { view -> view.isClickable && Shelf.entries.any { it.label == view.text.toString().substringBefore(' ') } }
                    if (tabs.isNotEmpty()) check(tabs.size == Shelf.entries.size && tabs.all { it.layout.getEllipsisCount(0) == 0 }) { "Truncated filter on $name" }
                    val bmp = Bitmap.createBitmap(root.width,root.height,Bitmap.Config.ARGB_8888)
                    root.draw(Canvas(bmp))
                    File(app.cacheDir,"fixture-$name.png").outputStream().use {
                        check(bmp.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                    bmp.recycle()
                    if (open != null) {
                        val label = texts.first { open in it.text.toString() }
                        val target = generateSequence<View>(label) { it.parent as? View }.first { it.isClickable }
                        check(target.performClick())
                    }
                }
            }
            fun finishReading() {
                runOnMainSync { activity.finish() }
                for (attempt in 1..80) {
                    waitForIdleSync()
                    if (app.render == null) break
                    Thread.sleep(40)
                }
                check(app.render == null)
            }
            screen("partial-list", "还有 1 项待复查（类型检查）", "还有 1 项待复查", original.title)
            screen("partial", "第一处类型错误", excluded = original.title)
            finishReading()
            entry.mark(partial.first().id, true)
            receive(4, "digest")
            val done = entry.edition.issue.stories
            check(done.size == 3 && done.none { it.pending() })
            check(done.last().id == original.id && done.last().category == "已复查")
            check(done.count { it.id !in entry.read() } == 1)
            receive(4, "digest")
            receive(5, "action", "digest")
            check(runCatching { entry.load(asset("-3.json"), persist = false) }.isFailure)
            check(entry.edition.snapshot.seq == 5L)
            activity = startActivitySync(Intent(intent).putExtra("shelf", Shelf.PENDING.ordinal))
            screen("alert-launch", "第一处类型错误", "全部", "类型检查已通过")
            screen("list", "未读 2", "待确认 1")
            screen("pending", "第一处类型错误", "进展", "类型检查已通过")
            screen("reports", "类型检查已通过", "全部", "类型检查再次失败")
            screen("returned", "第一处类型错误", "类型检查再次失败")
            screen("typecheck", "第一处类型错误", "返回简报")
            screen("read", "未读 1", "类型检查已通过")
            screen("digest", "此前的失败项都已完成复查", "返回简报")
            screen("all-read","未读 0", "还有 1 项待复查")
            screen("earlier", "还有 1 项待复查")
            finishReading()
            receive(6, "action", "action")
            val lost = entry.edition.issue.stories.take(2)
            check(lost.all { it.pending() })
            entry.mark(lost.first().id, true)
            receive(7, "digest")
            val corrected = entry.edition.issue.stories
            check(lost.all { before -> corrected.single { it.id == before.id }.category == "已恢复" })
            check(lost.first().id in entry.read() && lost.last().id !in entry.read())
            check(corrected.count { it.id !in entry.read() } == 2)
            receive(8, "action", "digest")
            check(entry.edition.issue.stories.count { it.pending() } == 2)
            activity = startActivitySync(Intent(intent).putExtra("shelf", Shelf.DIGEST.ordinal))
            val last = entry.edition.issue.stories
            check("只编译测试，用例还没运行" in last.first().summary)
            check(!last[1].summary.startsWith("npm 包已恢复发布限制"))
            screen("digest-launch", "恢复了 test 脚本", "全部", "Rust 测试编译失败")
            screen("restored-list", "未读 3", "Rust 测试编译失败", "修复后先重新编译")
            screen("compile", "修复后先重新编译，再运行用例。", "返回简报")
            screen("restored-read", "未读 2", "恢复了 test 脚本")
            screen("restored", "尚未核对实际发布记录", "返回简报")
            receive(9)
            val mixed = entry.edition.issue.stories
            check(mixed.size == last.size + 1 && mixed.single { it.pending() }.id == last.first().id)
            check(mixed.first().digest() && mixed.first().title.startsWith("类型检查已通过，"))
            check(mixed.first().teaser().contains("还有 1 项待复查（Rust 测试编译）"))
            app.changed()
            screen("mixed-list", "待确认 1", "另有 2 项进展")
            screen("mixed", "查看编译日志中最早失败的步骤", "返回简报")
            receive(10)
            val current = entry.edition.issue.stories
            check(current.size == mixed.size + 1 && current.single { it.pending() }.id == last.first().id)
            check(current.first().digest() && current.first().title == "工作流新增自动测试步骤，配置了产物上传")
            app.changed()
            screen("workflows-list", "待确认 1", "工作流新增自动测试步骤", "自动化流程新增一步")
            screen("workflows", "核对执行数、跳过数和失败项", excluded = "npm test")
        } finally {
            runOnMainSync { activity.finish() }
        }
        // The UI had queued a refresh right after removal. Even a subsequent
        // pairing with the same feed id must not let that request reach the wire.
        entry.forget()
        app.worker.submit {
            check(entry !in app.entries)
            check(entry.read().isEmpty() && !app.reading.contains("current"))
            val replacement = app.Entry(code, "/feeds/" + "X".repeat(43))
            replacement.load(asset("-8.json"), persist = false)
            app.entries.add(replacement)
            try {
                var fetched = false
                entry.refresh { fetched = true; throw AssertionError("stale request") }
                entry.mark(original.id, true)
                check(!fetched && replacement.read().isEmpty())
            } finally {
                app.entries.remove(replacement)
            }
        }.get()
        return "staleRefresh=blocked decrypted=10 retained=2 pending=1 regression=1 restored=2 mixed=1 rollback=blocked workflows=1 captured=21"
    } finally {
        app.running = false
        app.notices = false
        app.entries.remove(entry)
        resetReading()
    }
}
