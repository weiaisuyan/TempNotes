package com.weiai.suiji

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min
import kotlin.random.Random

/**
 * 附件下载中心（进程级单例，不跟 Activity 生命周期走）。
 *
 * 规则只有一条：用户没点暂停，就当作「还要这份文件」。
 * - 网络断流（stream reset / 超时 / 切网）按 1s→2s→4s…封顶 30s 无限重试，
 *   每次从 .part 的断点用 Range 接着下，不从头来；
 * - 用户主动发起的下载写进 SharedPreferences，进程被杀/重启后还能接着下；
 * - 下载期间由 DownloadService 以前台服务保活（带进度通知和「全部暂停」）；
 * - 只有用户点暂停、清空缓存、退出登录或云端明确 404/无权限才移出队列；
 * - silent 预取（<10MB 自动下载）不落盘、不拉起前台服务、最多试 3 次，失败即止。
 */
internal object DownloadCenter {
    private const val PREFS = "suiji_downloads"
    private const val KEY_WANTED = "wanted"
    private const val MAX_BACKOFF_MS = 30_000L
    private const val PREFETCH_TRIES = 3

    private data class Wanted(
        val noteId: String,
        val att: Att,
        val persistent: Boolean,
        val silent: Boolean
    )

    private lateinit var app: Context
    private val oauth by lazy { OAuthManager(app.applicationContext) }
    private var client: GraphClient? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** key = att.id；跟旧代码同一个 key，界面直接读这份状态。 */
    val progress = mutableStateMapOf<String, AttDl>()

    private val jobs = ConcurrentHashMap<String, Job>()
    private val wanted = ConcurrentHashMap<String, Wanted>()
    /** 正在等退避的附件：att.id → 预计下次尝试的时间戳（通知栏据此说「正在自动续传」）。 */
    private val retryAt = ConcurrentHashMap<String, Long>()
    private var wake = CompletableDeferred<Unit>()

    /** 下载文件状态变化（下完/暂停/失败）：Activity 用来 attVersion++ 触发重算。 */
    @Volatile var onChanged: (() -> Unit)? = null
    /** 用户主动下载遇到不可重试错误（404/权限/登录失效）：交给 Activity 用 friendly() 展示。 */
    @Volatile var onError: ((Throwable) -> Unit)? = null
    /** 用户主动下载完成（主线程回调），Activity 决定是否自动打开/分享。 */
    @Volatile var onDone: ((String, Att, File) -> Unit)? = null

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        loadWanted()
    }

    /** 用户发起（或界面预取）下载。silent=true 的预取不持久化、不拉服务、只试 3 次。 */
    fun start(context: Context, noteId: String, att: Att, silent: Boolean = false) {
        init(context)
        if (att.id.isBlank() || att.name.isBlank()) return
        if (isCached(noteId, att)) {
            if (wanted.remove(att.id) != null) {
                saveWanted()
                onChanged?.invoke()
            }
            return
        }
        if (silent) {
            if (wanted.containsKey(att.id)) return
            wanted[att.id] = Wanted(noteId, att, persistent = false, silent = true)
        } else {
            wanted[att.id] = Wanted(noteId, att, persistent = true, silent = false)
            saveWanted()
        }
        val w = wanted[att.id] ?: return
        if (!jobs.containsKey(att.id)) launchJob(w)
        if (!silent) ensureService(context)
    }

    /** 用户点暂停：移出队列并取消当前协程；.part 保留，下次点下载从断点接着下。 */
    fun pause(attId: String) {
        if (!::app.isInitialized) return
        val removed = wanted.remove(attId)
        retryAt.remove(attId)
        progress.remove(attId)
        if (removed != null) saveWanted()
        jobs[attId]?.cancel()
        onChanged?.invoke()
        if (wanted.values.none { it.persistent }) stopService()
    }

    /** 清空队列（清缓存、退出登录时用）。 */
    fun pauseAll() {
        if (!::app.isInitialized) return
        val hadAny = wanted.isNotEmpty() || jobs.isNotEmpty()
        wanted.clear()
        retryAt.clear()
        progress.clear()
        saveWanted()
        jobs.values.toList().forEach { it.cancel() }
        stopService()
        if (hadAny) onChanged?.invoke()
    }

    /** 回前台/启动时把上次没下完的队列接起来。 */
    fun resumePending(context: Context) {
        init(context)
        if (wanted.isEmpty()) return
        var dirty = false
        wanted.values.toList().forEach { w ->
            if (!w.persistent) {
                wanted.remove(w.att.id)
                return@forEach
            }
            if (isCached(w.noteId, w.att)) {
                wanted.remove(w.att.id)
                dirty = true
                return@forEach
            }
            if (!jobs.containsKey(w.att.id)) launchJob(w)
        }
        if (dirty) saveWanted()
        ensureService(context)
    }

    /** 网络恢复：把正在退避等待的协程叫醒，立刻重试。 */
    fun kickRetries() {
        if (!::app.isInitialized) return
        val old = wake
        wake = CompletableDeferred()
        old.complete(Unit)
    }

    fun isDownloading(attId: String): Boolean = jobs.containsKey(attId)

    fun isWanted(attId: String): Boolean = wanted.containsKey(attId)

    fun hasPersistentWork(): Boolean = wanted.values.any { it.persistent }

    data class Notice(
        val name: String,
        val done: Long,
        val total: Long,
        val count: Int,
        val waiting: Boolean
    )

    /** 给通知栏用的一行摘要：优先显示进度最多的那个附件。 */
    fun notice(): Notice? {
        val list = wanted.values.filter { it.persistent }
        if (list.isEmpty()) return null
        val primary = list.maxByOrNull { progress[it.att.id]?.done ?: -1L } ?: return null
        val p = progress[primary.att.id]
        val total = p?.total?.takeIf { it > 0L } ?: primary.att.size
        val done = p?.done ?: 0L
        val waiting = retryAt.keys.any { wanted[it]?.persistent == true }
        return Notice(primary.att.name, done, total, list.size, waiting)
    }

    private fun launchJob(w: Wanted) {
        val key = w.att.id
        if (jobs.containsKey(key)) return
        val part = partFile(w.noteId, w.att)
        val already = if (part.exists()) part.length() else 0L
        val shown = if (w.att.size > 0L) already.coerceAtMost(w.att.size) else already
        progress[key] = AttDl(shown, w.att.size)
        val job = scope.launch {
            var attempt = 0
            try {
                while (isActive && wanted.containsKey(key)) {
                    try {
                        val file = withContext(Dispatchers.IO) {
                            val g = graph()
                            val b = blobsId(g)
                            NotesRepo.downloadAttachment(
                                g, b, w.noteId, w.att, attDir(w.noteId),
                                onProgress = { done, total ->
                                    // 回调在 IO 线程，写 Compose 状态要回主线程
                                    scope.launch {
                                        if (wanted.containsKey(key)) {
                                            progress[key] = AttDl(done, if (total > 0L) total else w.att.size)
                                        }
                                    }
                                },
                                isCancelled = { !wanted.containsKey(key) }
                            )
                        }
                        wanted.remove(key)
                        retryAt.remove(key)
                        saveWanted()
                        progress.remove(key)
                        android.util.Log.i("SuijiDl", "下载完成：${w.att.name}（${file.length()} 字节）")
                        onChanged?.invoke()
                        onDone?.invoke(w.noteId, w.att, file)
                        return@launch
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        val current = wanted[key]
                        if (current == null) break // 用户暂停 / 清空队列
                        if (!isTransient(t)) {
                            wanted.remove(key)
                            retryAt.remove(key)
                            saveWanted()
                            if (!current.silent) onError?.invoke(t)
                            break
                        }
                        attempt++
                        if (current.silent && attempt >= PREFETCH_TRIES) {
                            wanted.remove(key)
                            retryAt.remove(key)
                            break
                        }
                        val wait = backoffMs(attempt, current.silent)
                        android.util.Log.w(
                            "SuijiDl",
                            "「${w.att.name}」下载中断（第 $attempt 次，${t.javaClass.simpleName}: ${t.message}），${wait}ms 后从断点自动续传"
                        )
                        retryAt[key] = System.currentTimeMillis() + wait
                        awaitRetry(wait)
                        retryAt.remove(key)
                    }
                }
            } finally {
                progress.remove(key)
                retryAt.remove(key)
                jobs.remove(key)
                onChanged?.invoke()
                val again = wanted[key]
                if (again != null) {
                    // 暂停后马上又点继续（旧协程还没退干净）：现在旧 job 已摘掉，接着开新的
                    launchJob(again)
                } else if (wanted.values.none { it.persistent }) {
                    stopService()
                }
            }
        }
        jobs[key] = job
    }

    private suspend fun awaitRetry(ms: Long) {
        val gate = wake
        withTimeoutOrNull(ms) { gate.await() }
    }

    private fun backoffMs(attempt: Int, silent: Boolean): Long {
        if (silent) return min(1500L * attempt, 5000L)
        val shift = (attempt - 1).coerceIn(0, 5)
        val base = 1000L shl shift
        val jitter = Random.nextLong(0L, 400L)
        return min(base + jitter, MAX_BACKOFF_MS)
    }

    /** 值不值得自动续传：网络类 IOException；401/404/403、取消、云端找不到不算。 */
    private fun isTransient(t: Throwable): Boolean = when (t) {
        is AuthExpiredException, is ConflictException -> false
        is ApiException -> t.code == 408 || t.code == 429 || t.code in 500..599
        is java.io.IOException -> {
            val m = (t.message ?: "").lowercase()
            !(m.contains("已取消") || m.contains("云端找不到") || m.contains("没有能打开"))
        }
        else -> false
    }

    @Synchronized
    private fun graph(): GraphClient {
        client?.let { return it }
        val g = GraphClient(
            tokenProvider = { oauth.accessToken() },
            forceRefresh = { oauth.forceRefresh() }
        )
        client = g
        return g
    }

    private fun blobsId(g: GraphClient): String {
        val ids = app.getSharedPreferences("suiji_ids", Context.MODE_PRIVATE)
        ids.getString("blobs", null)?.takeIf { it.isNotBlank() }?.let { return it }
        val id = NotesRepo.resolveBlobsFolderId(g)
            ?: throw GraphException("附件目录暂时没找到，稍后自动重试")
        ids.edit().putString("blobs", id).apply()
        return id
    }

    private fun attDir(noteId: String): File = File(app.cacheDir, "attachments/$noteId")

    private fun partFile(noteId: String, att: Att): File = File(attDir(noteId), att.name + ".part")

    private fun isCached(noteId: String, att: Att): Boolean {
        val f = File(attDir(noteId), att.name)
        if (!f.exists() || f.length() <= 0L) return false
        return att.size <= 0L || f.length() == att.size
    }

    private fun loadWanted() {
        val raw = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_WANTED, null) ?: return
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                val noteId = o.optString("noteId")
                val name = o.optString("name")
                if (id.isBlank() || noteId.isBlank() || name.isBlank()) continue
                val att = Att(
                    id = id,
                    kind = o.optString("kind"),
                    name = name,
                    size = o.optLong("size"),
                    stored = o.optString("stored")
                )
                wanted[id] = Wanted(noteId, att, persistent = true, silent = false)
            }
        }.onFailure { android.util.Log.w("SuijiDl", "读取下载队列失败：${it.message}") }
    }

    @Synchronized
    private fun saveWanted() {
        if (!::app.isInitialized) return
        val arr = JSONArray()
        wanted.values.forEach { w ->
            if (!w.persistent) return@forEach
            arr.put(JSONObject().apply {
                put("noteId", w.noteId)
                put("id", w.att.id)
                put("kind", w.att.kind)
                put("name", w.att.name)
                put("size", w.att.size)
                put("stored", w.att.stored)
            })
        }
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_WANTED, arr.toString()).apply()
    }

    private fun ensureService(context: Context) {
        if (!::app.isInitialized) return
        if (!hasPersistentWork()) return
        val ctx = app
        runCatching {
            val i = Intent(ctx, DownloadService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
        }.onFailure { android.util.Log.w("SuijiDl", "启动下载服务失败：${it.message}") }
    }

    private fun stopService() {
        if (!::app.isInitialized) return
        runCatching { app.stopService(Intent(app, DownloadService::class.java)) }
    }
}