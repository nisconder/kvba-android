package dev.kvba.reader

import android.app.AlertDialog
import android.content.*
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.text.LineBreaker
import android.os.*
import android.text.InputType
import android.text.TextUtils
import androidx.activity.result.contract.ActivityResultContracts
import android.view.*
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.activity.*
import androidx.core.view.*
import androidx.core.content.edit
import androidx.core.os.bundleOf
import androidx.lifecycle.Lifecycle
import com.journeyapps.barcodescanner.*
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.roundToInt

private val INK = 0xff201a19.toInt()
private val TEXT = 0xff605b60.toInt()
private val BLUE = 0xff3a4dac.toInt()
private val RED = 0xffae291f.toInt()
private const val WHITE = -1

internal enum class Shelf(val label: String, val empty: String, val counted: Boolean = false) {
    ALL("全部", "目前没有需要处理的事。工作告一段落 15 分钟后，有新成果才会收到汇总。"),
    UNREAD("未读", "已读完全部简报。", true), PENDING("待确认", "暂无待确认项。", true),
    DIGEST("进展", "还没有汇总。安静 15 分钟后，有新成果才会收到。")
}

class MainActivity : ComponentActivity() {
    private val app get() = application as Library
    private val service get() = Intent(this, FeedService::class.java)
    private val scroll by lazy { ScrollView(this) }
    private val narrow get() = resources.configuration.run { screenWidthDp - 46 < 270 * fontScale }
    private val page by lazy { column() }
    private val scan = registerForActivityResult(ScanContract()) { it.contents?.let(::pair) }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { enableNotices(it) }
    private val back by lazy { onBackPressedDispatcher.addCallback(this, false) { navigate() } }
    private var managing = false
    private var shelf = Shelf.ALL
    private var position = 0
    private var restore: Int? = null
    private var article: String? = null
    private var checkOnOpen = false
    private var target: String? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        target = if (state == null) intent.getStringExtra("project") else state.getString("target")
        managing = state?.getBoolean("manage") == true
        article = state?.getString("article")
        shelf = Shelf.entries.getOrElse(state?.getInt("filter") ?: 0) { Shelf.ALL }
        position = state?.getInt("list") ?: 0
        restore = state?.getInt("scroll")
        WindowCompat.setDecorFitsSystemWindows(window, false)
        scroll.setBackgroundColor(0xfffaf8f7.toInt())
        page.setPadding(dp(23), dp(28), dp(23), dp(32))
        scroll.addView(page)
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(scroll)
        WindowCompat.getInsetsController(window, scroll).isAppearanceLightStatusBars = true
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putAll(bundleOf("manage" to managing, "article" to article, "filter" to shelf.ordinal,
            "list" to position, "scroll" to scroll.scrollY, "target" to target))
    }

    override fun onStart() {
        super.onStart()
        checkOnOpen = true
        app.render = ::draw
        draw()
    }

    override fun onStop() { app.render = null; super.onStop() }

    private fun dp(n: Int) = (n * resources.displayMetrics.density).roundToInt()
    private fun time(ms: Long) = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(ms))
    private fun fill(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; page.addView(this, -1, -2) }
    private fun LinearLayout.label(value: String, size: Int, color: Int = TEXT, space: Int = 0) =
        TextView(context).also { addView(it) }.apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            setPadding(0, dp(space), 0, 0)
            setLineSpacing(dp(3).toFloat(), 1f)
            if (Build.VERSION.SDK_INT >= 29) breakStrategy = LineBreaker.BREAK_STRATEGY_BALANCED
            if (size >= 18) typeface = Typeface.DEFAULT_BOLD
            if (size >= 20) {
                val width = scroll.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
                val available = width - page.paddingLeft - page.paddingRight - scroll.paddingLeft - scroll.paddingRight
                val parts = value.split("，", limit = 2)
                if (parts.size == 2 && parts.all { it.length >= 4 } && paint.measureText(value) > available)
                    text = parts.joinToString("，\n")
            }
        }

    private fun LinearLayout.grow(value: String, size: Int, color: Int) = label(value, size, color).apply {
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        gravity = Gravity.CENTER_VERTICAL
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
    }
    private fun LinearLayout.link(value: String, color: Int = BLUE, action: () -> Unit) = label(value, 14, color).apply {
        minHeight = dp(48)
        gravity = Gravity.CENTER
        setPadding(dp(9), 0, dp(5), 0)
        setOnClickListener { action() }
    }
    private fun LinearLayout.button(value: String, primary: Boolean = false, action: () -> Unit) =
        addView(Button(context).apply {
            isAllCaps = false
            text = value
            textSize = 15f
            setTextColor(if (primary) WHITE else BLUE)
            background = fill(if (primary) BLUE else 0xffebedfa.toInt(), 14)
            isEnabled = app.ready && !app.busy
            alpha = if (isEnabled) 1f else .55f
            minHeight = dp(48)
            setOnClickListener { action() }
        }, LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(12) })

    private fun navigate(id: String? = null, manage: Boolean = false) {
        val home = id == null && !manage
        if (!home && article == null) position = scroll.scrollY
        article = id
        managing = manage
        restore = if (home) position else 0
        draw()
    }
    private fun select(e: Library.Entry, tab: Shelf = Shelf.ALL) {
        app.reading.edit { putString("current", e.feed.id) }
        position = 0
        shelf = tab
    }
    private fun choose(e: Library.Entry) { select(e); navigate() }
    private fun check(e: Library.Entry) = app.submit { e.refresh() }

    private fun draw() {
        page.removeAllViews()
        if (app.ready) target?.let { id ->
            app.find(id)?.let { select(it, Shelf.entries.getOrElse(intent.getIntExtra("shelf", 0)) { Shelf.ALL }) }
            target = null
        }
        val entry = app.current
        val edition = entry?.edition
        val story = edition?.issue?.stories?.find { it.id == article }
        if (app.ready) {
            article = story?.id
            if (entry == null) managing = false
            if (checkOnOpen && entry != null) {
                checkOnOpen = false
                if (!app.running) app.worker.execute { entry.refreshIfOlderThan(300_000) }
            }
        }
        back.isEnabled = managing || story != null
        val head = row()
        val name = if (back.isEnabled) "‹   返回简报" else if (entry == null) "KVBA   /   项目简报"
            else if (narrow) "KVBA" else "KVBA   /   简报"
        head.grow(name, 15, INK).apply {
            if (back.isEnabled) setOnClickListener { navigate() }
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_kvba, 0, 0, 0)
            compoundDrawablePadding = dp(6)
        }
        when {
            entry == null || edition == null || managing -> manage(entry == null)
            story == null -> inbox(head, entry, edition)
            else -> detail(head, entry, edition.issue, story)
        }
        if (app.ready) restore?.let { y ->
            restore = null
            scroll.post { scroll.scrollTo(0,y) }
        }
    }

    private fun inbox(head: LinearLayout, entry: Library.Entry, edition: Library.Edition) {
        head.link(if (app.busy) "同步中…" else "刷新") { check(entry) }
        head.link("管理") { navigate(manage = true) }
        val (snapshot, issue, checked) = edition
        val read = entry.read()
        page.label(issue.name, 30, INK, 20)
        with(row()) {
            grow("第 ${snapshot.seq} 版   ·   ${time(checked)}", 13, TEXT)
            if (app.running) link("获取 RSS") { subscribe(entry) } else link("开启订阅") { start() }
        }
        for (msg in listOf(entry.error, app.message)) if (msg.isNotEmpty()) page.label(msg, 14, RED, 4)
        val groups = mapOf(
            Shelf.ALL to issue.stories, Shelf.UNREAD to issue.stories.filterNot { it.id in read },
            Shelf.PENDING to issue.stories.filter { it.pending() }, Shelf.DIGEST to issue.stories.filter { it.digest() }
        )
        var tabs = row()
        for ((tab, items) in groups) {
            if (narrow && tabs.childCount == 2) tabs = row()
            val title = if (tab.counted) "${tab.label} ${items.size}" else tab.label
            tabs.grow(title, 14, if (tab == shelf) WHITE else TEXT).apply {
                gravity = Gravity.CENTER
                minHeight = dp(40)
                isSelected = tab == shelf
                if (isSelected) background = fill(INK, 20)
                setOnClickListener { shelf = tab; draw() }
            }
        }
        val stories = groups.getValue(shelf)
        if (stories.isEmpty()) page.label(shelf.empty, 16, TEXT, 32)
        for (s in stories) {
            val fresh = s.id !in read
            val color = if (s.pending() || s.correction()) RED else if (fresh) BLUE else TEXT
            page.addView(column().apply {
                setPadding(0, dp(19), 0, dp(18))
                label((if (fresh) "●  " else "") + s.category + "     " + time(s.time), 13, color)
                label(s.title, 20, if (fresh) INK else TEXT, 5)
                label(s.teaser(), 15, TEXT, 5).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
                isFocusable = true
                setOnClickListener { entry.mark(s.id, true); navigate(s.id) }
            })
            page.addView(View(this).apply { setBackgroundColor(0xffdfdcdb.toInt()) }, -1, dp(1))
        }
    }

    private fun detail(head: LinearLayout, entry: Library.Entry, issue: Issue, s: Issue.Story) {
        head.link("标为未读") { entry.mark(s.id, false); navigate() }
        page.label("${issue.name}   /   ${s.category}", 14, if (s.pending()) RED else BLUE, 26)
        page.label(s.title, 26, INK, 6)
        page.label(time(s.time), 14, TEXT, 6)
        for (p in s.paragraphs) {
            if (s.correction() && p.startsWith("更正原条目 ")) {
                page.label("这条更正更新了先前的检查结论。", 15, TEXT, 22)
                continue
            }
            val parts = p.split("　", limit=2)
            if (parts.size == 2) page.label(parts.first(), 15, BLUE, 24).typeface = Typeface.DEFAULT_BOLD
            page.label(parts.last(), 18, INK, if (parts.size == 2) 6 else 22).apply {
                typeface = Typeface.DEFAULT
                setLineSpacing(dp(7).toFloat(), 1f)
                setTextIsSelectable(true)
            }
        }
        if (s.correction()) issue.stories.find { s.id.startsWith(it.id + "-c") }?.let {
            page.button("查看对应简报") { entry.mark(it.id, true); navigate(it.id) }
        }
    }

    private fun manage(empty: Boolean) {
        page.label(when {
            app.busy -> "正在验证简报…"
            !app.ready -> "正在打开密钥库…"
            empty -> "把简报带到手机"
            app.running -> "本机订阅已开启"
            else -> "本机订阅已停止"
        }, 29, INK, 22)
        page.label(when {
            empty -> "在电脑的「项目简报 → 获取 RSS」开启 GitHub Pages，扫码后即可在本机解密。"
            app.running -> "约每 5 分钟检查一次更新。阅读器按自己的同步间隔读取，也可以手动刷新。"
            else -> "开启后，阅读器可通过本机地址读取简报。重启手机后请在这里重新开启。"
        }, 15, TEXT, 8)
        if (app.message.isNotEmpty()) page.label(app.message, 14, RED, 14)
        if (!empty) {
            if (!app.running) page.button("开启本机订阅", true, ::start)
            page.button(if (app.notices) "关闭新简报通知" else "开启新简报通知") {
                if (app.notices) { app.notices = false; app.message = ""; draw() }
                else if (Build.VERSION.SDK_INT >= 33) notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                else enableNotices(true)
            }
            page.label("本机订阅在后台运行时，待确认项单独提醒，进展汇总静默显示。通知不含项目名和正文。", 13, TEXT, 8)
        }
        app.entries.forEach(::project)
        page.button(if (empty) "扫码配对并开启订阅" else "配对其他项目", empty) {
            scan.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setOrientationLocked(false).setBeepEnabled(false).setPrompt("扫描电脑上显示的 KVBA 配对码"))
        }
        page.button("输入配对码", action = ::typeCode)
        if (app.running) page.button("停止本机订阅") { stopService(service) }
        page.label(if (empty) "配对码含解密密钥，请勿分享。配对后可直接阅读，也可以获取 RSS 地址。"
            else "订阅地址只在这台手机上可用。请使用阅读器的本地账户，避免将地址同步到云端。", 13, TEXT, 18)
    }

    private fun project(e: Library.Entry) = with(column()) {
        setPadding(dp(18), dp(17), dp(18), dp(14))
        background = fill(WHITE, 18)
        page.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(22) })
        val data = e.edition
        label("${e.feed.repo}   /   ${e.feed.id.take(6)}", 13)
        label("已解密第 ${data.snapshot.seq} 版", 21, BLUE, 10)
        label("上次检查   " + time(data.checked), 14, TEXT, 8)
        label(e.served?.let { (v, at) -> "本次运行已提供第 $v 版   " + time(at) } ?: "等待阅读器首次读取", 14, TEXT, 2)
        if (e.error.isNotEmpty()) label(e.error, 14, RED, 8)
        button("阅读「${data.issue.name}」", true) { choose(e) }
        if (app.running) button("获取 RSS") { subscribe(e) }
        button("立即检查") { check(e) }
        link("移除配对", RED) {
            dialog("移除本机配对？", "将清除这个项目的本机密钥和缓存。阅读器中已保存的文章和订阅需要单独删除。", "移除") {
                if (app.entries.size == 1) stopService(service)
                e.forget()
            }
        }
    }

    private fun dialog(title: String, message: String, yes: String, field: EditText? = null, action: () -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setMessage(message).apply { field?.let { setView(it) } }
            .setNegativeButton(if (yes == "复制地址") "关闭" else "取消", null)
            .setPositiveButton(yes) { _, _ -> action() }.create().apply {
                window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                show()
                field?.requestFocus()
            }
    }

    private fun subscribe(e: Library.Entry) {
        val url = "http://${Loopback.HOST}${e.path}"
        dialog("获取 RSS", "在本机阅读器中添加下面的订阅地址。链接包含访问凭证，请勿分享。\n\n$url", "复制地址") {
            val clip = ClipData.newPlainText("KVBA RSS", url)
            clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
            getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
            Toast.makeText(this, "已复制本机 RSS 地址", Toast.LENGTH_SHORT).show()
        }
    }

    private fun enableNotices(allowed: Boolean) {
        app.notices = allowed
        app.message = if (app.notices) "" else "系统未允许通知，仍可在应用内阅读。"
        draw()
    }

    private fun start() { app.message = ""; startForegroundService(service) }
    private fun pair(code: String) = app.pair(code.trim()) {
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) { start(); choose(it) }
    }
    private fun typeCode() {
        val field = EditText(this).apply {
            hint = "KVBA1:…"
            setSingleLine()
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        dialog("输入配对码", "只输入来自自己电脑的配对码。验证成功后将开启本机订阅。", "配对并开启", field) {
            pair(field.text.toString())
        }
    }
}
