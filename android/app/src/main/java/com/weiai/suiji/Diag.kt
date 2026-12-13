package com.weiai.suiji

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * 轻量现场记录：拖动/落位每一步留一行，未捕获异常落盘。
 *
 * 为什么要有它：用户报「一松手就闪退」时，手机没连电脑就没有 logcat；
 * 只靠读代码只能猜。这里把「最后一步 + 堆栈」写进 filesDir/crash/last.txt，
 * 下次启动会带一行提示，用户截图即可定位。
 */
object Diag {
    private const val TAG = "Suiji"
    private const val MAX_LINES = 80

    @Volatile
    var stage: String = "启动"
        private set

    private val ring = ArrayDeque<String>(MAX_LINES)
    private val lock = Any()

    fun mark(s: String) {
        stage = s
        synchronized(lock) {
            if (ring.size >= MAX_LINES) ring.removeFirst()
            ring.addLast(now() + " " + s)
        }
        Log.i(TAG, s)
    }

    fun log(where: String, t: Throwable) {
        val msg = where + " @ " + stage + ": " + t.javaClass.name + ": " + (t.message ?: "")
        synchronized(lock) {
            if (ring.size >= MAX_LINES) ring.removeFirst()
            ring.addLast(now() + " " + msg)
        }
        Log.e(TAG, msg, t)
    }

    fun writeCrash(ctx: Context, t: Throwable) {
        runCatching {
            val dir = File(ctx.filesDir, "crash")
            dir.mkdirs()
            val body = StringBuilder()
            body.append("时间：").append(now()).append('\n')
            body.append("阶段：").append(stage).append('\n')
            body.append("版本：").append(BuildConfig.VERSION_NAME)
                .append(" (").append(BuildConfig.VERSION_CODE).append(")\n\n")
            body.append(Log.getStackTraceString(t)).append("\n\n--- 最近记录 ---\n")
            synchronized(lock) { ring.forEach { body.append(it).append('\n') } }
            File(dir, "last.txt").writeText(body.toString())
        }
    }

    fun lastCrash(ctx: Context): String? = runCatching {
        val f = File(File(ctx.filesDir, "crash"), "last.txt")
        if (f.exists()) f.readText() else null
    }.getOrNull()

    /**
     * 只返回**当前版本**的崩溃现场。
     *
     * 升级后旧版本留下的栈已经不可复现，再每次启动都弹「上次运行异常」只会误导；
     * 把它归档成 last-old.txt 保留现场，主提示不再出现。
     */
    fun lastCrashForCurrentVersion(ctx: Context): String? = runCatching {
        val f = File(File(ctx.filesDir, "crash"), "last.txt")
        if (!f.exists()) return@runCatching null
        val txt = f.readText()
        val code = Regex("""版本：.*\((\d+)\)""").find(txt)
            ?.groupValues?.get(1)?.toIntOrNull()
        if (code != null && code != BuildConfig.VERSION_CODE) {
            runCatching {
                File(f.parentFile, "last-old.txt").writeText(txt)
                f.delete()
            }
            return@runCatching null
        }
        txt
    }.getOrNull()

    fun clearLastCrash(ctx: Context) {
        runCatching { File(File(ctx.filesDir, "crash"), "last.txt").delete() }
    }

    private fun now(): String =
        SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
}
