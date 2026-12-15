package com.weiai.suiji

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 写云端失败的持久记录。
 *
 * 为什么要有它：批量写失败以前只报「N 条失败」，异常被 runCatching 吞掉 ——
 * 手机没连电脑时既没有 logcat、崩溃文件里也只留崩溃，用户报「顺序没保存」时无从判断
 * 到底是限流、断网还是登录过期。这里每次失败追加一行（带时间、动作、itemId、异常与消息），
 * 攒到上限就滚一份 `.1`，需要时用 `adb shell run-as com.weiai.suiji cat files/log/write-fail.log` 取。
 *
 * 只记失败，不记成功；量很小（正常一天零行），不做后台写盘队列。
 */
object WriteLog {

    private const val TAG = "SuijiWrite"
    private const val NAME = "write-fail.log"
    private const val TAG_LINK = "SuijiLink"
    private const val LINK_NAME = "link-fail.log"
    private const val MAX_BYTES = 64 * 1024
    private val lock = Any()

    /** 记一条失败：logcat 一行 + 落盘一行。任何异常都不向外抛。 */
    fun note(ctx: Context, where: String, id: String, t: Throwable) {
        val line = buildString {
            append(SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date()))
            append(' ').append(where)
            if (id.isNotBlank()) append(" id=").append(id.take(12))
            append(' ').append(t.javaClass.simpleName)
            append(": ").append((t.message ?: "").replace('\n', ' ').take(200))
        }
        runCatching { Log.w(TAG, line) }
        appendRotated(ctx, NAME, line)
    }

    /** 链接标题解析失败一行：时间、第几次、笔记 id、域名、是否还会自动重试、原因。 */
    fun linkFail(ctx: Context, id: String, host: String, attempt: Int, reason: String, retryable: Boolean) {
        val line = buildString {
            append(SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date()))
            append(" #").append(attempt)
            if (id.isNotBlank()) append(" id=").append(id.take(12))
            append(" host=").append(host.ifBlank { "-" })
            append(" retry=").append(if (retryable) "yes" else "no")
            append(' ').append(reason.replace('\n', ' ').take(160))
        }
        runCatching { Log.w(TAG_LINK, line) }
        appendRotated(ctx, LINK_NAME, line)
    }

    private fun appendRotated(ctx: Context, name: String, line: String) {
        synchronized(lock) {
            runCatching {
                val dir = File(ctx.filesDir, "log").also { it.mkdirs() }
                val f = File(dir, name)
                if (f.length() > MAX_BYTES) {
                    val old = File(dir, "$name.1")
                    old.delete()
                    f.renameTo(old)
                }
                f.appendText(line + "\n")
            }
        }
    }
}
