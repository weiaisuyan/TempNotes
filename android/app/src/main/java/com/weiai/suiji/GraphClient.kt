package com.weiai.suiji

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit

/**
 * 带状态码的接口异常。
 *
 * 上一版只会抛 `GraphException("HTTP 401 ...")`，上层只能靠字符串 contains 去猜，
 * 改一句文案就失效。现在状态码是结构化字段，`friendly()` 可以直接 when(code)。
 */
class ApiException(
    val code: Int,
    val body: String = "",
    val retryAfter: Int? = null
) : IOException("HTTP $code")

/** 语义化的老异常，保留给附件大小限制这类本地错误用。 */
class GraphException(message: String) : IOException(message)

/** 412：这条笔记的 eTag 已经变了（别的设备/桌面端改过），这次写入被挡住。 */
class ConflictException(message: String) : IOException(message)

/** 401 且刷新失败：必须回登录页，而不是弹一句提示然后继续发无效请求。 */
class AuthExpiredException(message: String = "登录已失效，请重新登录") : IOException(message)

/**
 * 极简 Graph 客户端：只做 OneDrive 文件读写，不引入 Graph SDK。
 *
 * tokenProvider 每次请求现取，避免长会话里 access token 过期后整页失效；
 * forceRefresh 用于 401 时强制换一次 token 再重试 —— 没有这一步，
 * 用户在 Entra 侧撤销过授权后就只能杀进程重开。
 */
class GraphClient(
    private val tokenProvider: () -> String,
    private val forceRefresh: () -> String? = { null }
) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    /** 分片上传专用：单块 10MiB，弱网下 30s 读写超时不够用。 */
    private val uploadHttp = http.newBuilder()
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(180, TimeUnit.SECONDS)
        .build()

    private fun builder(url: String, token: String? = null): Request.Builder = Request.Builder()
        .url(url)
        .header("Authorization", "Bearer ${token ?: runCatching { tokenProvider() }.getOrElse { throw AuthExpiredException() }}")
        .header("Accept", "application/json")

    /**
     * 统一出口：
     * - 401 → 强制刷新 token 后重试一次；仍失败就抛 AuthExpiredException（上层回登录页）
     * - 429 / 503 → 按 Retry-After 退避重试（最多 2 次），避免并发 16 时把限流当成「读取失败」静默丢掉
     * - 其余非 2xx → 抛带状态码的 ApiException
     */
    private fun execute(request: Request): String {
        var req = request
        var throttled = 0
        var refreshed = false
        while (true) {
            val resp = try {
                http.newCall(req).execute()
            } catch (e: IOException) {
                throw e
            }
            val code = resp.code
            val body = resp.body?.string().orEmpty()
            resp.close()

            if (code in 200..299) return body

            if (code == 401) {
                if (!refreshed) {
                    refreshed = true
                    val fresh = runCatching { forceRefresh() }.getOrNull()
                    if (!fresh.isNullOrBlank()) {
                        req = req.newBuilder().header("Authorization", "Bearer $fresh").build()
                        continue
                    }
                }
                throw AuthExpiredException()
            }

            if ((code == 429 || code == 503) && throttled < 2) {
                val wait = resp.header("Retry-After")?.toIntOrNull()?.coerceIn(0, 20)
                    ?: (1 shl throttled) // 1s, 2s
                Thread.sleep(wait * 1000L)
                throttled++
                continue
            }

            throw ApiException(code, body, resp.header("Retry-After")?.toIntOrNull())
        }
    }

    fun me(): JSONObject =
        JSONObject(
            execute(
                builder("https://graph.microsoft.com/v1.0/me?\$select=displayName,userPrincipalName,mail").get().build()
            )
        )

    /**
     * 账号名兜底：本应用只申请了 Files.ReadWrite，没有 User.Read，/me 会 403。
     * 但 drive 本身可读，owner 里有邮箱/显示名。
     */
    fun driveOwner(): JSONObject =
        JSONObject(
            execute(builder("https://graph.microsoft.com/v1.0/me/drive?\$select=owner,id").get().build())
        )

    fun special(name: String): JSONObject =
        JSONObject(execute(builder("https://graph.microsoft.com/v1.0/me/drive/special/$name").get().build()))

    fun rootChildren(): JSONArray = paged(
        "https://graph.microsoft.com/v1.0/me/drive/root/children?\$select=name,id,folder,file"
    )

    /**
     * 列举目录子项。**必须跟 nextLink**：Graph 对 $top 有上限，
     * 超过一页会返回 `@odata.nextLink`，不跟就会静默丢掉后面的笔记。
     */
    fun children(folderId: String): JSONArray = paged(
        "https://graph.microsoft.com/v1.0/me/drive/items/$folderId/children" +
            "?\$top=999&\$select=name,id,eTag,size,lastModifiedDateTime,file,folder"
    )

    private fun paged(firstUrl: String): JSONArray {
        val all = JSONArray()
        var next: String? = firstUrl
        var guard = 0
        while (!next.isNullOrBlank() && guard < 60) {
            val page = JSONObject(execute(builder(next).get().build()))
            page.optJSONArray("value")?.let { arr ->
                for (i in 0 until arr.length()) all.put(arr.optJSONObject(i) ?: continue)
            }
            next = page.optString("@odata.nextLink").takeIf { it.isNotBlank() && it != "null" }
            guard++
        }
        return all
    }

    fun downloadText(itemId: String): String =
        execute(builder("https://graph.microsoft.com/v1.0/me/drive/items/$itemId/content").get().build())

    /**
     * 一次 HTTP 取回多条笔记的正文（Graph JSON 批处理，单批最多 20 个）。
     *
     * 首次登录要把 147 条 json 全下下来，逐条发就是 147 个请求，手机上光排队就要半分钟。
     * 批处理把 20 条并成 1 个请求，147 条只剩 8 个来回。
     *
     * 返回 map 里没有的 id 表示这一条没拿到（批处理里单项失败、或整体不支持批处理），
     * 调用方据此逐条重试，不会静默丢笔记。
     */
    fun downloadTexts(itemIds: List<String>): Map<String, String> {
        if (itemIds.isEmpty()) return emptyMap()
        if (itemIds.size == 1) return mapOf(itemIds[0] to downloadText(itemIds[0]))

        val requests = JSONArray()
        itemIds.forEachIndexed { i, id ->
            requests.put(
                JSONObject()
                    .put("id", (i + 1).toString())
                    .put("method", "GET")
                    .put("url", "/me/drive/items/$id/content")
            )
        }
        val raw = execute(
            builder("https://graph.microsoft.com/v1.0/\$batch")
                .post(JSONObject().put("requests", requests).toString().toRequestBody(jsonMedia))
                .build()
        )
        val responses = JSONObject(raw).optJSONArray("responses") ?: return emptyMap()
        val out = HashMap<String, String>(itemIds.size)
        for (i in 0 until responses.length()) {
            val r = responses.optJSONObject(i) ?: continue
            if (r.optInt("status") !in 200..299) continue
            val idx = r.optString("id").toIntOrNull()?.minus(1) ?: continue
            val id = itemIds.getOrNull(idx) ?: continue
            val body = r.opt("body") ?: continue
            out[id] = when (body) {
                is String -> body
                // 服务器把 application/json 的响应直接解析成对象了，序列化回去即可
                is org.json.JSONObject -> body.toString()
                is org.json.JSONArray -> body.toString()
                else -> body.toString()
            }
        }
        return out
    }

    /**
     * 覆盖写入文件内容。ifMatch 非空时带 If-Match，走乐观锁：
     * 云端 eTag 已经变了就返回 412，避免把桌面端刚改的内容静默覆盖掉。
     */
    fun uploadText(itemId: String, content: String, ifMatch: String? = null): String {
        val body = content.toByteArray(Charsets.UTF_8).toRequestBody(jsonMedia)
        val req = builder("https://graph.microsoft.com/v1.0/me/drive/items/$itemId/content")
            .apply { if (!ifMatch.isNullOrBlank()) header("If-Match", ifMatch) }
            .put(body)
            .build()
        val resp = http.newCall(req).execute()
        val text = resp.body?.string().orEmpty()
        val code = resp.code
        resp.close()
        if (code == 412) {
            throw ConflictException("这条笔记已在别处被修改（云端版本更新过），这次没写入。")
        }
        if (code !in 200..299) {
            if (code == 401) throw AuthExpiredException()
            throw ApiException(code, text)
        }
        return text
    }

    /** 在指定目录下按文件名新建一个文本文件（没有就建、有就覆盖），返回 itemId。 */
    fun uploadNewText(parentId: String, name: String, content: String): String? {
        val path = java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20")
        val body = content.toByteArray(Charsets.UTF_8).toRequestBody(jsonMedia)
        val req = builder("https://graph.microsoft.com/v1.0/me/drive/items/$parentId:/$path:/content")
            .put(body)
            .build()
        val resp = http.newCall(req).execute()
        val text = resp.body?.string().orEmpty()
        val code = resp.code
        resp.close()
        if (code !in 200..299) {
            if (code == 401) throw AuthExpiredException()
            throw ApiException(code, text)
        }
        return runCatching { org.json.JSONObject(text).optString("id") }.getOrNull()?.ifBlank { null }
    }

    /** 把文件内容流式下载到本地文件（带鉴权；大附件不会整包塞进内存）。 */
    /**
     * 下载附件到本地。
     *
     * 先写 `xxx.part`，校验长度对了再改名成正式文件 —— 中途断网/取消只会留下一个
     * .part，不会让主界面把半截文件当成「已下载」打开。
     *
     * 内存占用与文件大小无关（64KB 缓冲边读边写），所以上限可以放得比现在还宽。
     */
    fun downloadToFile(
        itemId: String,
        dest: java.io.File,
        expectedTotal: Long = 0L,
        onProgress: ((done: Long, total: Long) -> Unit)? = null,
        isCancelled: () -> Boolean = { false }
    ): java.io.File {
        dest.parentFile?.mkdirs()
        val tmp = java.io.File(dest.parentFile, dest.name + ".part")
        var offset = if (tmp.exists()) tmp.length() else 0L
        val known = if (expectedTotal > 0L) expectedTotal else 0L
        // 残片比云端文件还大：不是这份文件的，丢了重下
        if (known > 0L && offset > known) {
            tmp.delete()
            offset = 0L
        }
        // 上次已经下满、只差改名（进程正好在最后一步被杀）
        if (known > 0L && offset == known && offset > 0L) {
            dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            onProgress?.invoke(known, known)
            return dest
        }

        var restarted = false
        while (true) {
            if (isCancelled()) throw GraphException("已取消下载")
            val req = builder("https://graph.microsoft.com/v1.0/me/drive/items/$itemId/content")
                .apply { if (offset > 0L) header("Range", "bytes=$offset-") }
                .get().build()
            val resp = http.newCall(req).execute()
            var retryZero = false
            try {
                if (resp.code == 416) {
                    // 断点位置超过服务端长度：残片作废，从头来
                    retryZero = true
                } else {
                    if (!resp.isSuccessful) {
                        if (resp.code == 401) throw AuthExpiredException()
                        throw ApiException(resp.code, "附件下载失败")
                    }
                    val body = resp.body ?: throw GraphException("附件内容为空")
                    var start = offset
                    // 服务端没按 Range 回 206：这份响应是从头开始的，旧残片作废
                    if (start > 0L && resp.code != 206) {
                        tmp.delete()
                        start = 0L
                    }
                    val remaining = body.contentLength()
                    val total = when {
                        resp.code == 206 -> {
                            val cr = totalFromContentRange(resp.header("Content-Range"))
                            when {
                                cr > 0L -> cr
                                remaining > 0L -> start + remaining
                                else -> known
                            }
                        }
                        remaining > 0L -> remaining
                        else -> known
                    }
                    // 云端文件大小变了：旧断点不可信，丢掉重下
                    if (start > 0L && known > 0L && total > 0L && total != known) {
                        tmp.delete()
                        retryZero = true
                    } else {
                        java.io.FileOutputStream(tmp, start > 0L).use { out ->
                            body.byteStream().use { input ->
                                val buf = ByteArray(64 * 1024)
                                var read = 0L
                                var lastPush = 0L
                                onProgress?.invoke(start, total)
                                while (true) {
                                    if (isCancelled()) throw GraphException("已取消下载")
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    read += n
                                    val done = start + read
                                    // 每 512KB 或最后一包刷一次，别让 UI 每 64KB 就重组一遍
                                    if (onProgress != null && (done - lastPush >= 512 * 1024 || (total > 0L && done >= total))) {
                                        lastPush = done
                                        onProgress(done, total)
                                    }
                                }
                            }
                        }
                        if (total > 0L && tmp.length() != total) {
                            throw GraphException("下载不完整（${tmp.length()}/$total 字节），已保留进度")
                        }
                        dest.delete()
                        if (!tmp.renameTo(dest)) {
                            // 有些文件系统 rename 到已存在文件会失败，退一步复制
                            tmp.copyTo(dest, overwrite = true)
                            tmp.delete()
                        }
                        return dest
                    }
                }
            } finally {
                resp.close()
            }
            if (retryZero) {
                if (restarted) throw GraphException("续传失败，请重试")
                restarted = true
                tmp.delete()
                offset = 0L
                continue
            }
            throw GraphException("下载失败")
        }
    }

    /** 从 `Content-Range: bytes 0-1023/4096` 里取总长度 4096。 */
    private fun totalFromContentRange(value: String?): Long {
        if (value.isNullOrBlank()) return 0L
        val slash = value.lastIndexOf('/')
        if (slash < 0 || slash == value.lastIndex) return 0L
        return value.substring(slash + 1).trim().toLongOrNull() ?: 0L
    }

    /**
     * 一步建文件并写内容：`PUT /items/{parentId}:/{name}:/content`。
     *
     * 上一版是「先 POST 建空文件、再 PUT 内容」两步，第二步失败会在 notes 目录里
     * 留下一个空 json，桌面端会把它当成一条空笔记列出来。单步写入没有中间态。
     */
    fun createText(parentId: String, name: String, content: String): JSONObject {
        val encoded = java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20")
        val body = content.toByteArray(Charsets.UTF_8).toRequestBody(jsonMedia)
        val raw = execute(
            builder("https://graph.microsoft.com/v1.0/me/drive/items/$parentId:/$encoded:/content")
                .header("Content-Type", "application/json; charset=utf-8")
                .put(body)
                .build()
        )
        return JSONObject(raw)
    }

    /**
     * 上传二进制到「父目录 + 相对路径」，路径里的目录不存在会一并建出来。
     * 附件走这条：`PUT /items/{blobsId}:/{noteId}/{文件名}:/content`。
     * 单步写入，不存在「建了空文件却没内容」的中间态。
     */
    fun uploadBinary(
        parentId: String,
        relativePath: String,
        bytes: ByteArray,
        mime: String,
        onProgress: ((done: Long) -> Unit)? = null
    ): JSONObject {
        val encoded = relativePath.split("/").joinToString("/") { seg ->
            java.net.URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
        }
        val media = runCatching { mime.toMediaType() }
            .getOrElse { "application/octet-stream".toMediaType() }
        // 小文件一步 PUT；大文件走 uploadBinaryFile 的分片会话，不再整份读进内存。
        // 有进度回调时按 256KB 写块并 flush 到 socket：flush 会被真实网络发送速度顶住，
        // 这样 done/total 和下载读数一样能反映实际发送进度（100% 留给服务端返回）。
        // 块别太小：HTTP/2 流控窗口下每块 flush 太碎会多等 RTT，256KB 对几 MB 图片也有十几步百分比。
        val body = if (onProgress == null) {
            bytes.toRequestBody(media)
        } else {
            val total = bytes.size.toLong()
            object : okhttp3.RequestBody() {
                override fun contentType() = media
                override fun contentLength(): Long = total
                override fun writeTo(sink: okio.BufferedSink) {
                    var off = 0
                    val step = 256 * 1024
                    while (off < bytes.size) {
                        val n = minOf(step, bytes.size - off)
                        sink.write(bytes, off, n)
                        sink.flush()
                        off += n
                        onProgress(off.toLong())
                    }
                }
            }
        }
        val req = builder("https://graph.microsoft.com/v1.0/me/drive/items/$parentId:/$encoded:/content")
            .put(body)
            .build()
        return JSONObject(execute(req))
    }

    /** 会话失效（404/416）：uploadUrl 过期或服务端把这次会话清掉了，只能重开会话从头传。 */
    private class UploadSessionGone : IOException("upload session gone")

    /**
     * 上传本地文件：小文件走一步 PUT；大文件走 createUploadSession 分片（可断点续传）。
     *
     * 不再把整份文件读进内存 —— 分片固定 10MiB（320KiB 的整数倍，满足 Graph 对分片对齐的要求），
     * 单次只占一块缓冲区，几百 MB 的 exe / HEIC 也能传。除了 OneDrive 自己的配额，
     * 客户端不设任何大小上限。
     */
    fun uploadBinaryFile(
        parentId: String,
        relativePath: String,
        file: java.io.File,
        mime: String,
        onProgress: ((done: Long, total: Long) -> Unit)? = null
    ): JSONObject {
        val total = file.length()
        if (total <= 0) throw GraphException("这个文件是空的，没东西可加。")
        val media = runCatching { mime.toMediaType() }
            .getOrElse { "application/octet-stream".toMediaType() }

        if (total <= SIMPLE_UPLOAD_BYTES) {
            onProgress?.invoke(0, total)
            val bytes = file.readBytes()
            // 发送阶段最多报 99%，服务器返回成功后才报 100%（随后还有 JSON 挂附件）
            val progressCb: ((Long) -> Unit)? = onProgress?.let { cb ->
                { done: Long ->
                    val capped = if (total > 1L) minOf(done, total - 1L) else 0L
                    cb(capped, total)
                }
            }
            val res = uploadBinary(parentId, relativePath, bytes, mime, progressCb)
            onProgress?.invoke(total, total)
            return res
        }

        val encoded = relativePath.split("/").joinToString("/") { seg ->
            java.net.URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
        }
        val sessionUrl = "https://graph.microsoft.com/v1.0/me/drive/items/$parentId:/$encoded:/createUploadSession"

        fun newSession(): String {
            val body = JSONObject()
                .put("item", JSONObject().put("@microsoft.graph.conflictBehavior", "replace"))
                .toString()
                .toRequestBody(jsonMedia)
            val raw = execute(builder(sessionUrl).post(body).build())
            return JSONObject(raw).optString("uploadUrl").ifBlank {
                throw GraphException("云端没有返回分片上传地址")
            }
        }

        var uploadUrl = newSession()
        var offset = 0L
        var restarts = 0
        onProgress?.invoke(0, total)
        RandomAccessFile(file, "r").use { raf ->
            while (offset < total) {
                val len = minOf(UPLOAD_CHUNK_BYTES, total - offset).toInt()
                val chunk = ByteArray(len)
                raf.seek(offset)
                raf.readFully(chunk)

                var attempt = 0
                var chunkDone = false
                var needNewSession = false
                while (!chunkDone) {
                    try {
                        val req = Request.Builder()
                            .url(uploadUrl)
                            .put(chunk.toRequestBody(media))
                            .header("Content-Range", "bytes $offset-${offset + len - 1}/$total")
                            .build()
                        uploadHttp.newCall(req).execute().use { resp ->
                            val code = resp.code
                            val text = resp.body?.string().orEmpty()
                            when {
                                code in 200..299 -> {
                                    offset += len
                                    chunkDone = true
                                    onProgress?.invoke(offset, total)
                                    if (offset >= total) {
                                        if (text.isBlank()) throw GraphException("上传完成但云端没有返回文件信息")
                                        return JSONObject(text)
                                    }
                                }
                                code == 404 || code == 416 -> throw UploadSessionGone()
                                code == 429 || code in 500..599 -> {
                                    if (attempt >= 4) throw ApiException(code, text)
                                    attempt++
                                    Thread.sleep((attempt * 1000L).coerceAtMost(8000))
                                }
                                else -> throw ApiException(code, text)
                            }
                        }
                    } catch (e: UploadSessionGone) {
                        if (restarts >= 3) throw GraphException("分片上传会话反复失效，换网络再试")
                        restarts++
                        uploadUrl = newSession()
                        offset = 0L
                        needNewSession = true
                        chunkDone = true
                        onProgress?.invoke(0, total)
                    } catch (e: ApiException) {
                        throw e
                    } catch (e: IOException) {
                        if (attempt >= 4) throw e
                        attempt++
                        Thread.sleep((attempt * 1000L).coerceAtMost(8000))
                    }
                }
                if (needNewSession) continue
            }
        }
        throw GraphException("上传没有完成，重试一次")
    }

    private companion object {
        /** 不超过 10MiB 的文件用一步 PUT，省掉建会话的两次往返。 */
        const val SIMPLE_UPLOAD_BYTES = 10L * 1024 * 1024
        /** Graph 要求分片是 320KiB 的整数倍；10MiB = 32 × 320KiB。 */
        const val UPLOAD_CHUNK_BYTES = 10L * 1024 * 1024
    }

    /**
     * 按「父目录 + 相对路径」直接取一个子项，不用先 list 整个目录。
     * 只吞 404（真的不存在）；401/断网/超时照常抛，否则上层会把「没登录」
     * 误当成「这个附件不存在」，缩略图位置永久空白且无从解释。
     */
    fun childByPath(parentId: String, relativePath: String): JSONObject? {
        val encoded = relativePath.split("/").joinToString("/") { seg ->
            java.net.URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
        }
        val raw = try {
            execute(
                builder("https://graph.microsoft.com/v1.0/me/drive/items/$parentId:/$encoded?\$select=id,name,size").get().build()
            )
        } catch (e: ApiException) {
            if (e.code == 404) return null
            throw e
        }
        return JSONObject(raw)
    }

    /** 某一项的父目录 id。labels.json 就躺在 notes 的父目录（随记/）里，这样不用再走一遍目录树。 */
    fun parentId(itemId: String): String? {
        // 不带 $select：只挑 parentReference 时 Graph 会 400，整份元数据反而最稳。
        val raw = execute(
            builder("https://graph.microsoft.com/v1.0/me/drive/items/$itemId").get().build()
        )
        return JSONObject(raw).optJSONObject("parentReference")?.optString("id")?.ifEmpty { null }
    }

    /** 只取这项当前的 eTag。412 之后重新写之前用它：正文用 downloadText 拉，版本号用这个取。 */
    fun eTagOf(itemId: String): String {
        val raw = execute(
            builder("https://graph.microsoft.com/v1.0/me/drive/items/$itemId?\$select=eTag").get().build()
        )
        return JSONObject(raw).optString("eTag")
    }

    /** 永久删除一项（回收站彻底删除用）。204 无响应体；404 视为已经删了。 */
    fun deleteItem(itemId: String) {
        try {
            execute(
                builder("https://graph.microsoft.com/v1.0/me/drive/items/$itemId").delete().build()
            )
        } catch (e: ApiException) {
            if (e.code != 404) throw e
        }
    }

    /** 缩略图直链（Graph 返回的是带签名的临时 URL，下载时不要带 Authorization）。 */
    fun thumbUrl(itemId: String, size: String = "large"): String? {
        val raw = try {
            execute(
                builder("https://graph.microsoft.com/v1.0/me/drive/items/$itemId/thumbnails?\$select=$size").get().build()
            )
        } catch (e: ApiException) {
            if (e.code == 404) return null
            throw e
        }
        val arr = JSONObject(raw).optJSONArray("value") ?: return null
        val first = arr.optJSONObject(0) ?: return null
        return first.optJSONObject(size)?.optString("url")?.takeIf { it.isNotBlank() }
    }

    /** 拉二进制内容（缩略图或原文件）。url 是签名直链，不带 token，避免把凭据发给别的域。 */
    fun downloadBytes(url: String): ByteArray? =
        runCatching {
            http.newCall(Request.Builder().url(url).get().build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.bytes()
            }
        }.getOrNull()
}
