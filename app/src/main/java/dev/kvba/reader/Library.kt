package dev.kvba.reader

import android.app.Application
import android.os.Handler
import androidx.core.content.edit
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties.*
import java.io.IOException
import java.security.*
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import javax.crypto.*
import javax.crypto.spec.GCMParameterSpec

private const val ALIAS = "kvba.local.v1"
private const val SAVE_ERROR = "无法保存加密缓存，请解锁设备并检查可用空间。"
private class CacheError : Exception()

// The reader, the loopback thread and the refresh worker see one immutable revision at a time.
internal class Library : Application() {
    val worker = Executors.newSingleThreadScheduledExecutor()
    val entries = CopyOnWriteArrayList<Entry>()
    val reading by lazy { getSharedPreferences("read", MODE_PRIVATE) }
    fun find(id: String?) = entries.find { it.feed.id == id }
    val current get() = find(reading.getString("current", null)) ?: entries.firstOrNull()
    private val store by lazy { getSharedPreferences("paired", MODE_PRIVATE) }
    private val main by lazy { Handler(mainLooper) }
    private lateinit var key: SecretKey
    var render: (() -> Unit)? = null
    @Volatile var ready = false
    @Volatile var running = false
    @Volatile var busy = false
    @Volatile var message = ""

    fun changed() { main.post { render?.invoke() } }

    override fun onCreate() {
        super.onCreate()
        worker.execute {
            try {
                val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                key = if (ks.containsAlias(ALIAS)) ks.getKey(ALIAS, null) as SecretKey else KeyGenerator.getInstance("AES","AndroidKeyStore").run {
                    init(KeyGenParameterSpec.Builder(ALIAS, PURPOSE_ENCRYPT or PURPOSE_DECRYPT).setKeySize(256)
                        .setBlockModes(BLOCK_MODE_GCM).setEncryptionPaddings(ENCRYPTION_PADDING_NONE).build())
                    generateKey()
                }
                for ((id, saved) in store.all) try {
                    val bytes = Base64.getDecoder().decode(saved as String)
                    val raw = cipher(id, bytes).doFinal(bytes, 12, bytes.size - 12)
                    val (code, path, time, wire) = raw.decodeToString().split("\n", limit = 4)
                    val entry = Entry(code, path)
                    require(entry.feed.id == id && Loopback.path.matches(path))
                    entry.load(wire.toByteArray(), time.toLong(), persist = false)
                    entries += entry
                } catch (_: Exception) { message = "一份本机缓存无法验证。请重新扫描相应项目的配对码。" }
                ready = true
            } catch (_: Exception) { message = "无法打开系统密钥库，请解锁设备后重试。" }
            changed()
        }
    }

    private fun cipher(id: String, envelope: ByteArray? = null) = Cipher.getInstance(Feed.AES).apply {
        if (envelope == null) init(Cipher.ENCRYPT_MODE, key)
        else init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, envelope, 0, 12))
        updateAAD(id.toByteArray())
    }

    data class Edition(val snapshot: Feed.Snapshot, val issue: Issue, val checked: Long)

    inner class Entry(val code: String, val path: String) {
        val feed = Feed(code)
        @Volatile private var saved: Edition? = null
        val edition get() = checkNotNull(saved)
        @Volatile var served: Pair<Long,Long>? = null
        @Volatile var error = ""
        fun delivered(sequence: Long) { served = sequence to System.currentTimeMillis(); changed() }
        fun read() = reading.getStringSet(feed.id, emptySet()).orEmpty()
        fun mark(id: String, seen: Boolean) {
            if (this !in entries) return
            if (seen) clearNotice(feed.id, id)
            val ids = read().intersect(edition.issue.stories.map { it.id })
            reading.edit { putStringSet(feed.id, if (seen) ids + id else ids - id) }
        }

        fun load(wire: ByteArray, now: Long = System.currentTimeMillis(), persist: Boolean = true) {
            val previous = saved
            val snapshot = feed.open(wire, previous?.snapshot)
            if (previous?.snapshot?.seq == snapshot.seq) {
                saved = previous.copy(checked = now)
            } else {
                val next = Edition(snapshot, Issue(snapshot.xml), now)
                if (persist) try {
                    val c = cipher(feed.id)
                    val raw = "$code\n$path\n$now\n".toByteArray() + wire
                    val data = Base64.getEncoder().encodeToString(c.iv + c.doFinal(raw))
                    if (!store.edit().putString(feed.id, data).commit()) throw CacheError()
                } catch (_: Exception) { throw CacheError() }
                saved = next
                if (previous != null) main.post { if (this in entries) runCatching { announce(this, previous.issue, next.issue) } }
            }
            error = ""
        }

        // All checks and removals share the worker. A stale UI callback may have
        // queued a check behind a removal, even after a new pairing with the same id.
        fun refreshIfOlderThan(ms: Long) {
            if (kotlin.math.abs(System.currentTimeMillis() - edition.checked) > ms) refresh()
        }

        fun refresh(fetch: () -> ByteArray = feed::fetch) {
            if (this !in entries) return
            error = try { load(fetch()); "" }
            catch (_: CacheError) { SAVE_ERROR }
            catch (_: IOException) { "暂时连不上 Pages，仍提供上次的简报。" }
            catch (_: Exception) { "新文件未通过验证，已保留上一版。" }
            changed()
        }

        fun forget() = worker.execute {
            if (this !in entries) return@execute
            if (store.edit().remove(feed.id).commit()) {
                entries.remove(this)
                val prefs = reading.edit().remove(feed.id)
                if (reading.getString("current", null) == feed.id) prefs.remove("current")
                if (!prefs.commit()) message = "已移除配对，部分已读状态未能清理。"
                edition.issue.stories.forEach { clearNotice(feed.id, it.id) }
            } else message = "无法移除配对，请重试。"
            changed()
        }
    }

    fun submit(action: () -> Unit) {
        if (busy || !ready) return
        busy = true
        message = ""
        changed()
        worker.execute { try { action() } finally { busy = false; changed() } }
    }

    fun pair(code: String, success: (Entry) -> Unit) = submit {
        var reason = "配对码格式不正确，请扫描电脑上的二维码或检查输入。"
        try {
            val entry = find(Feed(code).id) ?: Entry(code, "/feeds/" + Feed.encode(ByteArray(32).also(SecureRandom()::nextBytes)))
            require(entry.code == code)
            reason = "密文验证失败，请检查频道和配对码。已保留原有缓存。"
            entry.load(entry.feed.fetch())
            entries.addIfAbsent(entry)
            main.post { success(entry) }
        } catch (_: CacheError) { message = SAVE_ERROR }
        catch (_: IOException) { message = "尚未读到密文。请确认手机联网，等 Pages 构建完成后重试。" }
        catch (_: Exception) { message = reason }
    }
}
