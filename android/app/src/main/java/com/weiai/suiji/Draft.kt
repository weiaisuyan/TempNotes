package com.weiai.suiji

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * 输入框里的草稿附件。
 *
 * 从系统选择器拿到的 content:// 只有临时读权限，进程重启就失效 —— 只记 URI 的话，
 * 第二天打开就是一堆打不开的空格子。所以选完立刻把文件复制进 app 私有目录
 * （filesDir/draft/files/）。草稿不进 OneDrive：它是未提交状态，不该跟着云端跑。
 */
data class DraftPick(
    val id: String,
    val name: String,
    val mime: String,
    val size: Long,
    val file: File,
    /** 复制已完成。false = 还在读源文件，格子先摆着但缩略图/提交都还不能用 */
    val ready: Boolean = true
)

object DraftStore {
    /** 和桌面端输入框保持一致的上限 */
    const val MAX = 9

    fun dir(ctx: Context): File = File(ctx.filesDir, "draft")
    fun filesDir(ctx: Context): File = File(dir(ctx), "files")
    private fun jsonFile(ctx: Context): File = File(dir(ctx), "draft.json")

    data class State(val text: String = "", val picks: List<DraftPick> = emptyList())

    fun load(ctx: Context): State {
        val f = jsonFile(ctx)
        if (!f.exists()) return State()
        return runCatching {
            val o = JSONObject(f.readText())
            val arr = o.optJSONArray("atts") ?: JSONArray()
            val list = ArrayList<DraftPick>()
            for (i in 0 until arr.length()) {
                val a = arr.optJSONObject(i) ?: continue
                val path = a.optString("file", "")
                if (path.isEmpty()) continue
                val file = File(path)
                // .part 是没复制完的残片；不存在的一律丢掉，别在界面上留打不开的格子
                if (!file.exists() || file.name.endsWith(".part")) continue
                val id = a.optString("id")
                if (id.isEmpty()) continue
                list.add(
                    DraftPick(
                        id = id,
                        name = a.optString("name", file.name),
                        mime = a.optString("mime", "application/octet-stream"),
                        size = a.optLong("size", file.length()),
                        file = file,
                        ready = true
                    )
                )
            }
            // 残留的 .part：上一次复制到一半被杀掉，清掉
            runCatching {
                filesDir(ctx).listFiles()?.forEach { if (it.name.endsWith(".part")) it.delete() }
            }
            State(o.optString("text", ""), list.take(MAX))
        }.getOrDefault(State())
    }

    // 草稿保存可能同时被「防抖保存」和「立刻保存」两个 IO 协程调用；
    // 共用一个 draft.json.tmp 会互相删/改名，最后丢掉一份。串行化即可。
    @Synchronized
    fun save(ctx: Context, state: State) {
        runCatching {
            dir(ctx).mkdirs()
            val arr = JSONArray()
            state.picks.forEach { p ->
                arr.put(JSONObject().apply {
                    put("id", p.id)
                    put("name", p.name)
                    put("mime", p.mime)
                    put("size", p.size)
                    put("file", p.file.absolutePath)
                })
            }
            val o = JSONObject().apply {
                put("text", state.text)
                put("atts", arr)
            }
            val tmp = File(dir(ctx), "draft.json.tmp")
            tmp.writeText(o.toString())
            val dst = jsonFile(ctx)
            if (dst.exists()) dst.delete()
            tmp.renameTo(dst)
        }
    }

    /** 选完就知道名字/类型：用来先把占位格画出来（读名字不需要复制文件） */
    fun metaOf(ctx: Context, uri: Uri): Pair<String, String> {
        var name = ""
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) name = c.getString(0).orEmpty() }
        }
        if (name.isBlank()) name = uri.lastPathSegment?.substringAfterLast('/').orEmpty()
        val rawMime = runCatching { ctx.contentResolver.getType(uri) }.getOrNull()?.trim().orEmpty()
        val extName = name.substringAfterLast('.', "").lowercase()
        val extUri = uri.lastPathSegment?.substringAfterLast('.', "").orEmpty().lowercase()
        val fromExt = MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(extName.ifBlank { extUri })
        val generic = rawMime.isBlank() || rawMime == "*/*" || rawMime == "application/octet-stream"
        val mime = when {
            !generic -> rawMime
            !fromExt.isNullOrBlank() -> fromExt
            rawMime.isNotBlank() -> rawMime
            else -> "application/octet-stream"
        }
        if (name.isBlank()) {
            val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "bin"
            name = "随记-${System.currentTimeMillis()}.$ext"
        }
        return name to mime
    }

    /**
     * 把选中的文件复制进草稿目录。IO 线程调用。
     * 先写 .part 再改名：中途被杀不会留下「看起来完整、实际半截」的文件。
     */
    fun copyIn(ctx: Context, id: String, uri: Uri, name: String, mime: String): DraftPick? {
        runCatching { filesDir(ctx).mkdirs() }
        val safe = safeName(name)
        val dst = File(filesDir(ctx), "${id}_$safe")
        val part = File(filesDir(ctx), "${id}_$safe.part")
        val ins = runCatching {
            if (uri.scheme == "file") uri.path?.let { File(it).inputStream() }
            else ctx.contentResolver.openInputStream(uri)
        }.getOrNull() ?: return null
        try {
            ins.use { input -> part.outputStream().use { out -> input.copyTo(out, 64 * 1024) } }
        } catch (t: Throwable) {
            part.delete()
            return null
        }
        if (part.length() <= 0) {
            part.delete()
            return null
        }
        if (dst.exists()) dst.delete()
        if (!part.renameTo(dst)) {
            part.delete()
            return null
        }
        return DraftPick(id, name, mime, dst.length(), dst, ready = true)
    }

    fun newId(): String = UUID.randomUUID().toString().replace("-", "")

    fun removePick(pick: DraftPick) {
        runCatching { pick.file.delete() }
    }

    fun clear(picks: List<DraftPick>) {
        picks.forEach { runCatching { it.file.delete() } }
    }

    private fun safeName(name: String): String {
        val s = name.replace('\\', '/').substringAfterLast('/').trim()
        val cleaned = s.map { c -> if (c.isISOControl() || c in "\\/:*?\"<>|") '_' else c }
            .joinToString("")
        return cleaned.ifBlank { "file" }.take(80)
    }
}
