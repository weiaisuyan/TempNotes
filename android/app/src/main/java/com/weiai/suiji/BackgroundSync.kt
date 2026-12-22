package com.weiai.suiji

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/** 主界面是否在前台：后台定时同步遇到前台就跳过，让前台自己的刷新/轮询负责。 */
internal object AppForeground {
    @Volatile var isForeground: Boolean = false
}

/**
 * 后台定时刷新兜底（系统 JobScheduler，不引第三方依赖）。
 *
 * 大约每 15 分钟跑一次（系统会按省电策略合并延后，不保证准点），要求有网络；
 * 只做「列 notes 目录比 eTag + 拉有变化的 json 写本地缓存」，不预取附件、不改界面。
 * 下一次打开 App 时 bootstrap 先铺的就是这份已更新的缓存，再正常刷新一次。
 */
class BackgroundSyncService : JobService() {

    private val main = Handler(Looper.getMainLooper())
    private var job: kotlinx.coroutines.Job? = null
    @Volatile private var stopped = false

    override fun onStartJob(params: JobParameters): Boolean {
        if (!OAuthManager(this).isSignedIn()) return false
        if (AppForeground.isForeground) return false
        stopped = false
        job = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val ctx = applicationContext
                val oauth = OAuthManager(ctx)
                val g = GraphClient(
                    tokenProvider = { oauth.accessToken() },
                    forceRefresh = { oauth.forceRefresh() }
                )
                val ids = ctx.getSharedPreferences("suiji_ids", Context.MODE_PRIVATE)
                val fid = ids.getString("notes", null)?.takeIf { it.isNotBlank() }
                    ?: NotesRepo.resolveFolderId(g).also { ids.edit().putString("notes", it).apply() }
                val res = NotesRepo.load(g, fid, File(ctx.cacheDir, "notes"), emptyList())
                if (res.notes.isNotEmpty()) {
                    ids.edit()
                        .putStringSet("cache_ids", res.notes.map { it.itemId }.toSet())
                        .putLong("bg_sync_at", System.currentTimeMillis())
                        .apply()
                }
                android.util.Log.i("SuijiBg", "后台同步完成：${res.notes.size} 条，failed=${res.failed}")
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                // notes 目录 id 过期：下次重新解析
                if (t is ApiException && t.code == 404) {
                    applicationContext.getSharedPreferences("suiji_ids", Context.MODE_PRIVATE)
                        .edit().remove("notes").apply()
                }
                android.util.Log.w("SuijiBg", "后台同步失败：${t.message}")
            } finally {
                if (!stopped) main.post { runCatching { jobFinished(params, false) } }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped = true
        job?.cancel()
        job = null
        return true // 系统打断的周期任务交给系统安排下次
    }
}

internal object BackgroundSync {
    private const val JOB_ID = 4102
    private const val PERIOD_MS = 15 * 60 * 1000L

    /** 注册/确认后台周期同步（已存在就不重复建）。 */
    fun schedule(ctx: Context) {
        runCatching {
            val js = ctx.getSystemService(JobScheduler::class.java) ?: return
            if (js.getPendingJob(JOB_ID) != null) return
            val info = JobInfo.Builder(JOB_ID, ComponentName(ctx, BackgroundSyncService::class.java))
                .setPeriodic(PERIOD_MS)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build()
            js.schedule(info)
        }.onFailure { android.util.Log.w("SuijiBg", "注册后台同步失败：${it.message}") }
    }
}