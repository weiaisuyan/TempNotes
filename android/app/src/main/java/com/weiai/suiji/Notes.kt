package com.weiai.suiji

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/**
 * 一条附件。桌面端 `stored` 是本地绝对路径，`name` 取路径最后一段。
 *
 * `stored` 必须保留：桌面端有历史数据把同一条附件挂在别的笔记的 blob 目录下
 * （复制/拆分笔记、批量拖入时用过旧 noteId），只按「本笔记 id + 文件名」拼云端路径会 404，
 * 表现为「云端找不到附件」。下载前优先按 stored 里的 `blobs\<dir>\<file>` 反推真实路径。
 */
@Immutable
data class Att(
    val id: String,
    val kind: String,
    val name: String,
    val size: Long,
    val stored: String = "",
    /** 从待办上摘下来的时间；>0 表示这条附件正在回收站里（文件还没删）。 */
    val removedAt: Long = 0L,
    /**
     * 跨待办移动落到这条笔记的时间。
     * 移动是"先写目标、再删来源"两次独立网络写，第二步失败/进程被杀时云端会两边都有；
     * 收敛重复时用这个字段判谁是新家（大的留下）。0 = 老数据，没有这个信息。
     */
    val movedAt: Long = 0L
) {
    val isImage: Boolean get() = kind == "image"

    /** 云端 blobs 下的相对路径：stored 里有 `\blobs\` 就用它反推，否则退回「本笔记 id/文件名」。 */
    fun cloudRel(noteId: String): String {
        val i = stored.indexOf("\\blobs\\", ignoreCase = true)
        if (i >= 0) {
            val rel = stored.substring(i + 7).replace('\\', '/').trim('/')
            if (rel.isNotEmpty()) return rel
        }
        return "$noteId/$name"
    }
}

/**
 * 一条笔记。
 *
 * 注意 `rawJson` 是 String 而不是 JSONObject：JSONObject 没有稳定 equals，
 * Compose 会把整个 Note 判成 unstable → 列表任何一次变化都让所有可见卡片全部重组；
 * 而且它是可变对象、在 IO 线程构造、主线程读取，跨线程没有可见性保证。
 * 需要写回时现解析（一条笔记几 KB，parse 成本远低于全列表重组）。
 */
@Immutable
data class LinkInfo(
    val url: String,
    val title: String = "",
    val author: String = ""
)

@Immutable
data class Note(
    val id: String,
    val itemId: String,
    val name: String,
    val text: String,
    val display: String,
    val status: Int,
    val pinned: Boolean,
    val created: Long,
    val updated: Long,
    val sort: Long,
    /** 桌面端的优先级颜色（#RRGGBB），用于卡片左侧那条颜色。 */
    val color: String,
    val eTag: String,
    val rawJson: String,
    /** 附件摘要，例如「图片 2 · 文件 1」；无附件时为空串。 */
    val attSummary: String = "",
    /** 第一个图片附件的文件名（blobs/{noteId}/ 下的名字），没有图片就是 null。 */
    val imageAtt: String? = null,
    /** 链接与解析结果：text 只放用户正文，link 只放只读内容。 */
    val link: LinkInfo? = null,
    /** 全部链接卡片（2860 多卡）；link 保留为第一张的镜像，兼容旧代码。 */
    val links: List<LinkInfo> = emptyList(),
    /** 全部附件，按 json 里的原顺序。 */
    val atts: List<Att> = emptyList(),
    /**
     * 从这条待办上摘下来、还没彻底删的附件（json 里的 `removed` 数组）。
     * 文件仍在 blobs 里，回收站页可以原样挂回去 —— 这是「删附件不丢东西」的闭环。
     */
    val removed: List<Att> = emptyList()
)

data class LoadResult(
    val notes: List<Note>,
    val failed: Int,
    /** 这次真的没读到的笔记 id（网络重试 + 旧缓存兜底之后仍失败）。 */
    val failedIds: List<String> = emptyList(),
    /** 用旧缓存顶上、等下次刷新再更新的条数。卡片不会掉，只是可能不是最新。 */
    val stale: Int = 0
)

/**
 * 与桌面端 app.js 的排序保持一致（置顶区 / 待办区 / 已完成区三段 + 区内倒序）：
 * status 升序（0 未完成在前，1 已完成沉底）→ pinned 置顶优先 →
 * sort（缺失时退回 created）倒序 → created 倒序。
 */
val noteOrder: Comparator<Note> =
    compareBy<Note> { it.status }
        // 置顶优先只对「待办」生效：已完成/回收站里 pinned 可能是历史脏数据，
        // 桌面端 ActiveNotes 也只是 Status→SortKey→CreatedAt，从不按 pinned 排。
        // 以前这里无条件 thenByDescending { pinned }，导致已完成区头几条被脏置顶顶住。
        .thenByDescending { if (it.status == 0) it.pinned else false }
        .thenByDescending { if (it.sort > 0L) it.sort else it.created }
        .thenByDescending { it.created }

/**
 * 回收站专用排序：桌面端 TrashNotes 是 `OrderByDescending(UpdatedAt)`（最近删的在最前）。
 * 手机端以前也套 noteOrder（按创建时间），两端顺序不一致 —— 统一成删除时间倒序。
 */
val trashOrder: Comparator<Note> = compareByDescending { it.updated }

/**
 * 随记数据层。保持与桌面端 notes 目录下的 json 同构：
 * id / text / color / status / created / updated / atts / sort / pinned / display
 * 编辑时只改 text / updated / display，其余字段（含将来的 ver）原样保留，保证向后兼容。
 */
object NotesRepo {

    private fun findFolder(items: JSONArray, name: String): String? {
        for (i in 0 until items.length()) {
            val o = items.optJSONObject(i) ?: continue
            if (o.optString("name") == name && o.has("folder")) return o.optString("id")
        }
        return null
    }

    /** 定位 文档/数据/随记/notes。兼容 OneDrive 把「文档」显示成 Documents 的情况。 */
    fun resolveFolderId(g: GraphClient): String = resolveSuijiChild(g, "notes")
        ?: throw GraphException("OneDrive 里没找到 文档/数据/随记/notes，确认桌面端已经同步到云端。")

    /** 定位 文档/数据/随记/blobs（附件目录）。失败不算错，只是附件不显示。 */
    fun resolveBlobsFolderId(g: GraphClient): String? = resolveSuijiChild(g, "blobs")

    /** 定位 文档/数据/随记/deleted（墓碑目录，彻底删除时写一份防止桌面端复活）。 */
    fun resolveDeletedFolderId(g: GraphClient): String? = resolveSuijiChild(g, "deleted")

    /**
     * 走一遍 文档 → 数据 → 随记 → 目标目录。整条链只查一次 children，
     * notes 和 blobs 共用同一套定位逻辑。
     */
    private fun resolveSuijiChild(g: GraphClient, child: String): String? {
        val suijiId = resolveSuijiRootId(g) ?: return null
        return runCatching { findFolder(g.children(suijiId), child) }.getOrNull()
    }

    /** 定位 文档/数据/随记 这一层（labels.json 就躺在它下面，两端共用同一份）。 */
    fun resolveSuijiRootId(g: GraphClient): String? {
        val docCandidates = ArrayList<String>()
        runCatching { g.special("documents").optString("id") }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
            ?.let { docCandidates.add(it) }
        val root = runCatching { g.rootChildren() }.getOrNull()
        if (root != null) {
            findFolder(root, "文档")?.let { docCandidates.add(it) }
            findFolder(root, "Documents")?.let { docCandidates.add(it) }
        }
        for (docId in docCandidates.distinct()) {
            val dataId = runCatching { findFolder(g.children(docId), "数据") }.getOrNull() ?: continue
            runCatching { findFolder(g.children(dataId), "随记") }.getOrNull()?.let { return it }
        }
        return null
    }

    /* ---------------------------- 优先级名称（labels.json） ---------------------------- */

    /**
     * 桌面端优先级色板（src2/web/app.js 的 NOTE_COLORS），10 个色位。
     * labels.json 的 labels[i] 就是第 i 个色位的名字，两端共用同一份文件。
     */
    val NOTE_COLORS = listOf(
        "#E2645C", "#E08A4B", "#D9B94E", "#7FAF7A", "#5FA8A0",
        "#5B9DFF", "#8E7BE0", "#D07BA8", "#A9866B", "#8FA3AE"
    )

    /** labels.json：每个色位一个名字（空串 = 没起名）+ 筛选条里的先后顺序。 */
    data class Labels(val names: List<String>, val order: List<Int>) {
        fun nameOf(hex: String): String {
            val i = NOTE_COLORS.indexOfFirst { it.equals(hex, true) }
            return if (i >= 0) names.getOrElse(i) { "" } else ""
        }

        /** 桌面 hasLabels()：只要有一个色位起了名，筛选条才出现。 */
        fun any(): Boolean = names.any { it.isNotBlank() }
    }

    val EMPTY_LABELS = Labels(List(10) { "" }, (0..9).toList())

    fun parseLabels(json: String): Labels? = runCatching {
        val o = JSONObject(json)
        val arr = o.optJSONArray("labels") ?: return@runCatching null
        val names = (0 until 10).map { i -> arr.optString(i, "").trim() }
        val ord = o.optJSONArray("order")
        val order = if (ord == null) (0..9).toList()
        else (0 until ord.length()).map { i -> ord.optInt(i, i) }.filter { it in 0..9 }
        Labels(names, order.ifEmpty { (0..9).toList() })
    }.getOrNull()

    /**
     * 把分类名字写回云端 随记/labels.json（桌面端读同一份）。
     * 格式跟桌面完全一致：{"v":1,"labels":[10 个名字],"order":[10 个下标]}。
     * 找不到文件就新建；返回是否写成功。
     */
    fun saveLabels(
        g: GraphClient,
        notesFolderId: String?,
        labels: Labels,
        ifMatch: String? = null
    ): Boolean = runCatching {
        val parentId = notesFolderId?.let { runCatching { g.parentId(it) }.getOrNull() }
            ?: resolveSuijiRootId(g) ?: return false
        val body = JSONObject().apply {
            put("v", 1)
            put("labels", JSONArray(labels.names.map { it.trim().take(5) }))
            put("order", JSONArray(labels.order))
        }.toString()
        val f = g.childByPath(parentId, "labels.json")
        val id = f?.optString("id").orEmpty()
        if (id.isBlank()) g.uploadNewText(parentId, "labels.json", body) != null
        else g.uploadText(id, body, ifMatch).isNotEmpty()
    }.getOrDefault(false)

    /** 读云端 随记/labels.json（连同原文，好落本地缓存）；读不到返回 null。     *  notesFolderId 给了就直接由它的父目录定位（随记/），不再重走 文档→数据→随记 这棵树。
     *  注意：里面有网络请求，调用方必须在 IO 线程（NetworkOnMainThreadException 会静默变成「没有名字」）。 */
    fun loadLabels(g: GraphClient, notesFolderId: String? = null): Pair<Labels, String>? {
        val parentId = notesFolderId?.let { id ->
            runCatching { g.parentId(id) }.getOrNull()
        }
        val suijiId = parentId ?: resolveSuijiRootId(g) ?: return null
        val f = runCatching { g.childByPath(suijiId, "labels.json") }.getOrNull() ?: return null
        val id = f.optString("id")
        if (id.isEmpty()) return null
        val txt = runCatching { g.downloadText(id) }.getOrNull() ?: return null
        return parseLabels(txt)?.let { it to txt }
    }

    /* ---------------------------- 缩略图 ---------------------------- */

    /** 缩略图内存缓存。按字节数封顶 8MB，避免大 PNG 把内存吃掉。 */
    private val thumbs = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, ByteArray>(16, 0.75f, true) {
            private var bytes = 0
            override fun put(key: String, value: ByteArray): ByteArray? {
                bytes += value.size
                val old = super.put(key, value)
                if (old != null) bytes -= old.size
                return old
            }

            override fun removeEldestEntry(e: MutableMap.MutableEntry<String, ByteArray>?): Boolean {
                if (size > 48 || bytes > 8 * 1024 * 1024) {
                    e?.value?.let { bytes -= it.size }
                    return true
                }
                return false
            }

            override fun clear() {
                super.clear()
                bytes = 0
            }
        }
    )

    /** blobs 子项的 itemId 缓存：命中后一张图只要 1 次 thumbUrl + 1 次下载。 */
    private val thumbItems = java.util.Collections.synchronizedMap(HashMap<String, String>())

    internal fun md5(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    /**
     * 取某张图片的缩略图字节。走 threadsafe 的 Graph 直链，
     * 不做整包下载 —— 附件目录 684MB，全量同步不现实。
     * 落盘缓存：缓存目录里存过一次，之后连网络都不用走。
     */
    fun thumbnail(g: GraphClient, blobsId: String, noteId: String, name: String, dir: File? = null): ByteArray? {
        val key = "$noteId/$name"
        thumbs[key]?.let { return it }

        val disk = dir?.let { File(it, md5(key) + ".bin") }
        if (disk != null && disk.exists() && disk.length() > 0) {
            val bytes = runCatching { disk.readBytes() }.getOrNull()
            if (bytes != null && bytes.isNotEmpty()) {
                thumbs[key] = bytes
                return bytes
            }
        }

        val itemId = thumbItems[key] ?: run {
            val child = g.childByPath(blobsId, "$noteId/$name") ?: run {
                android.util.Log.w("SuijiThumb", "找不到附件实体 $key")
                return null
            }
            child.optString("id").takeIf { it.isNotBlank() }?.also { thumbItems[key] = it }
        } ?: return null

        val url = g.thumbUrl(itemId) ?: run {
            android.util.Log.w("SuijiThumb", "$key 没有 large 缩略图")
            return null
        }
        val bytes = g.downloadBytes(url) ?: run {
            android.util.Log.w("SuijiThumb", "$key 缩略图下载失败")
            return null
        }
        thumbs[key] = bytes
        if (disk != null) runCatching {
            dir!!.mkdirs()
            disk.writeBytes(bytes)
        }
        return bytes
    }

    fun thumbnail(g: GraphClient, blobsId: String, note: Note, dir: File? = null): ByteArray? {
        val name = note.imageAtt ?: return null
        return thumbnail(g, blobsId, note.id, name, dir)
    }

    /* ---------------------------- 附件 ---------------------------- */

    /**
     * 把附件实体下载到本地目录，返回可交给系统打开的文件。
     * 超过 30MB 的不下（桌面端那个 134MB 的 exe 就是反例），提示去桌面端打开。
     */
    /**
     * 上限 200MB。下载是流式写盘（64KB 缓冲），内存占用与文件大小无关，
     * 所以这里不再是「怕 OOM」，只是给个防止误点几百 MB 文件的边界；
     * 超过这个数才建议去桌面端。
     */
    fun downloadAttachment(
        g: GraphClient,
        blobsId: String,
        noteId: String,
        att: Att,
        dir: File,
        onProgress: ((done: Long, total: Long) -> Unit)? = null,
        isCancelled: () -> Boolean = { false }
    ): File {
        // 200MB 以上不再在这里拦：调用方（MainActivity）已经弹过二次确认，允许继续下
        dir.mkdirs()
        val dest = File(dir, att.name)
        // size 为 0（老数据没记大小）时也认已有文件，别每次都重下
        if (dest.exists() && (att.size <= 0L || dest.length() == att.size) && dest.length() > 0) return dest
        // 先按 stored 反推的真实路径找；老数据/异常数据再退回「本笔记 id/文件名」
        var child = g.childByPath(blobsId, att.cloudRel(noteId))
        if (child == null || child.optString("id").isBlank()) {
            val alt = "$noteId/${att.name}"
            if (alt != att.cloudRel(noteId)) child = g.childByPath(blobsId, alt)
        }
        if (child == null) throw GraphException("云端找不到附件 ${att.name}（可能还没同步上来）")
        val itemId = child.optString("id")
        if (itemId.isBlank()) throw GraphException("云端找不到附件 ${att.name}")
        return g.downloadToFile(
            itemId, dest,
            expectedTotal = att.size,
            onProgress = onProgress,
            isCancelled = isCancelled
        )
    }

    /** 手机端下载附件的硬化常量（仅日志/展示用，实际门槛在 MainActivity 的确认弹窗）。 */
    private const val MAX_ATTACHMENT_BYTES = 200L * 1024 * 1024

    /**
     * 手机端不知道电脑端数据目录的绝对位置，但桌面端约定附件放在
     * `blobs\{noteId}\{原文件名}`；这里按默认根拼一份，桌面端启动时的
     * RepointBlobs 还会用「blobs\笔记 id\文件名」再兜底纠正一次。
     */
    private const val DESKTOP_ROOT = "C:\\Users\\weiai\\OneDrive\\文档\\数据\\随记"

    /** 清洗成 OneDrive 能接受的文件名：路径分隔符与保留字符一律换成下划线。 */
    private fun safeName(raw: String, fallback: String): String {
        var s = raw.substringAfterLast('/').substringAfterLast('\\')
        s = s.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_").trim().trimEnd('.')
        if (s.isBlank()) s = fallback
        if (s.length > 90) {
            val dot = s.lastIndexOf('.')
            s = if (dot > 40) s.take(80) + s.substring(dot) else s.take(90)
        }
        return s
    }

    /** 同名加序号，绝不覆盖云端已有的同名附件（桌面端那个「同名跳过」在这里会丢新图）。 */
    private fun uniqueName(name: String, used: Collection<String>): String {
        if (name !in used) return name
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 2
        while ("$base ($i)$ext" in used) i++
        return "$base ($i)$ext"
    }

    /**
     * 给已有笔记加一个附件：先传实体到 blobs/{noteId}/，再把 atts 追加进 json。
     *
     * 顺序很重要 —— 先传实体再写 json。反过来的话，json 里会短暂出现一条
     * 指向不存在文件的附件，桌面端打开就是「附件缺失」。
     */
    fun addAttachment(
        g: GraphClient,
        blobsId: String,
        note: Note,
        displayName: String,
        mime: String,
        file: File,
        cacheDir: File? = null,
        thumbDir: File? = null,
        onProgress: ((done: Long, total: Long) -> Unit)? = null
    ): Note {
        val kind = if (mime.startsWith("image/")) "image" else "file"
        val name = uniqueName(safeName(displayName, if (kind == "image") "图片" else "附件"), note.atts.map { it.name })
        g.uploadBinaryFile(blobsId, "${note.id}/$name", file, mime, onProgress)
        val size = file.length()
        val saved = mutate(g, note, cacheDir, force = true) { o ->
            val atts = o.optJSONArray("atts") ?: JSONArray()
            atts.put(
                JSONObject()
                    .put("id", UUID.randomUUID().toString().replace("-", ""))
                    .put("kind", kind)
                    .put("orig", displayName.ifBlank { name })
                    .put("stored", "$DESKTOP_ROOT\\blobs\\${note.id}\\$name")
                    .put("size", size)
                    .put("linked", false)
            )
            o.put("atts", atts)
            o.put("updated", System.currentTimeMillis())
        }
        thumbs.remove("${note.id}/$name")
        thumbItems.remove("${note.id}/$name")
        // 同名文件以前被删过的话，磁盘上还留着按 key 命名的旧缩略图，会显示成上一张
        runCatching { thumbDir?.let { File(it, md5("${note.id}/$name") + ".bin").delete() } }
        return saved
    }

    /**
     * 删一个附件 —— 不是真删，是「摘下来放进这条待办的 removed 数组」。
     *
     * 之前的实现是直接 `g.deleteItem` 把云端文件删了：删错就只剩 OneDrive 网页
     * 回收站这一条路，app 里根本找不回来，跟桌面端（只解绑、不动原文件）也不一致。
     * 现在两边统一：文件原地不动，只是不再挂在 atts 上；回收站页能把它挂回去，
     * 只有「彻底删除」才真的删云端文件。
     */
    fun removeAttachment(
        g: GraphClient,
        blobsId: String,
        note: Note,
        att: Att,
        cacheDir: File? = null,
        thumbDir: File? = null
    ): Note {
        thumbs.remove("${note.id}/${att.name}")
        thumbItems.remove("${note.id}/${att.name}")
        runCatching { thumbDir?.let { File(it, md5("${note.id}/${att.name}") + ".bin").delete() } }
        return mutate(g, note, cacheDir, force = true) { o ->
            val old = o.optJSONArray("atts") ?: JSONArray()
            val next = JSONArray()
            var picked: JSONObject? = null
            for (i in 0 until old.length()) {
                val a = old.optJSONObject(i) ?: continue
                val fileName = str(a, "stored").split('\\', '/').lastOrNull().orEmpty()
                if (fileName == att.name) {
                    picked = a
                    continue
                }
                next.put(a)
            }
            o.put("atts", next)
            if (picked != null) {
                picked.put("removed", System.currentTimeMillis())
                val rem = o.optJSONArray("removed") ?: JSONArray()
                rem.put(picked)
                o.put("removed", rem)
            }
            o.put("updated", System.currentTimeMillis())
        }
    }

    /** 回收站里恢复一个附件：从 removed 挪回 atts（文件一直在，不用搬）。 */
    fun restoreAttachment(
        g: GraphClient,
        note: Note,
        att: Att,
        cacheDir: File? = null
    ): Note = mutate(g, note, cacheDir, force = true) { o ->
        val rem = o.optJSONArray("removed") ?: JSONArray()
        val keepRem = JSONArray()
        var picked: JSONObject? = null
        for (i in 0 until rem.length()) {
            val a = rem.optJSONObject(i) ?: continue
            val fileName = str(a, "stored").split('\\', '/').lastOrNull().orEmpty()
            if (fileName == att.name && picked == null) {
                picked = a
                continue
            }
            keepRem.put(a)
        }
        o.put("removed", keepRem)
        picked?.let {
            it.remove("removed")
            val atts = o.optJSONArray("atts") ?: JSONArray()
            atts.put(it)
            o.put("atts", atts)
        }
        o.put("updated", System.currentTimeMillis())
        // 挂回来了就把缩略图缓存作废，下一帧重新取
        thumbs.remove("${note.id}/${att.name}")
        thumbItems.remove("${note.id}/${att.name}")
    }

    /**
     * 彻底删掉回收站里的一条附件：这时候才动云端文件（进 OneDrive 站点回收站）。
     * 顺序：先改 json（把这条从 removed 里抹掉），再删文件。文件删失败也不回滚，
     * 因为留着一条指向不存在文件的记录比留个孤儿文件更让人困惑。
     */
    fun purgeAttachment(
        g: GraphClient,
        blobsId: String?,
        note: Note,
        att: Att,
        cacheDir: File? = null,
        thumbDir: File? = null
    ): Note {
        val saved = mutate(g, note, cacheDir, force = true) { o ->
            val rem = o.optJSONArray("removed") ?: JSONArray()
            val keep = JSONArray()
            for (i in 0 until rem.length()) {
                val a = rem.optJSONObject(i) ?: continue
                val fileName = str(a, "stored").split('\\', '/').lastOrNull().orEmpty()
                if (fileName == att.name) continue
                keep.put(a)
            }
            o.put("removed", keep)
        }
        if (!blobsId.isNullOrBlank()) {
            runCatching {
                val itemId = g.childByPath(blobsId, "${note.id}/${att.name}")?.optString("id").orEmpty()
                if (itemId.isNotBlank()) g.deleteItem(itemId)
            }
        }
        thumbs.remove("${note.id}/${att.name}")
        thumbItems.remove("${note.id}/${att.name}")
        runCatching { thumbDir?.let { File(it, md5("${note.id}/${att.name}") + ".bin").delete() } }
        return saved
    }

    /**
     * 把一条附件从一个待办移到另一个待办（桌面端 MoveAttachment 同语义）。
     * 顺序：先加到目标，再从来源移除 —— 目标写失败时来源不动；来源移除失败时两边都有，
     * 宁可重复也不丢。附件 `stored` 路径保持原样，桌面端启动时的 RepairAttachmentPaths
     * 会把它复制到新待办的 blobs 目录。
     */
    data class MoveAttachmentResult(val target: Note, val source: Note?)

    fun moveAttachment(
        g: GraphClient,
        from: Note,
        to: Note,
        att: Att,
        deletedFolderId: String? = null,
        cacheDir: File? = null,
        index: Int = -1
    ): MoveAttachmentResult {
        if (from.itemId == to.itemId) throw GraphException("来源和目标同一条待办")
        if (to.atts.any { it.id == att.id }) throw GraphException("目标待办已经有这条附件")
        if (to.atts.any { it.name == att.name }) {
            throw GraphException("目标待办已有同名附件，先改名再移")
        }

        val movedAt = System.currentTimeMillis()
        val toSaved = mutate(g, to, cacheDir) { o ->
            val atts = o.optJSONArray("atts") ?: JSONArray()
            val obj = JSONObject()
                .put("id", att.id)
                .put("kind", att.kind)
                .put("orig", att.name)
                .put("stored", att.stored)
                .put("size", att.size)
                .put("linked", false)
                .put("movedAt", movedAt)
            val at = if (index in 0..atts.length()) index else atts.length()
            val next = JSONArray()
            for (i in 0 until atts.length()) {
                if (i == at) next.put(obj)
                next.put(atts.optJSONObject(i))
            }
            if (at >= atts.length()) next.put(obj)
            o.put("atts", next)
        }
        // 第二步（从来源删）失败先重试；仍失败就把第一步加进去的删掉。
        // 不回滚的话云端会留下「同一附件在两条笔记里各一份」，
        // 之后把这拖到目标卡就会撞 LazyGrid 重复 key 直接闪退。
        var srcResult: Note? = null
        var lastErr: Throwable? = null
        for (attempt in 0..2) {
            try {
                srcResult = mutate(g, from, cacheDir) { o ->
                    val atts = o.optJSONArray("atts") ?: JSONArray()
                    val keep = JSONArray()
                    for (i in 0 until atts.length()) {
                        val a = atts.optJSONObject(i) ?: continue
                        if (str(a, "id") == att.id) continue
                        keep.put(a)
                    }
                    o.put("atts", keep)
                }
                lastErr = null
                break
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                lastErr = t
                if (attempt < 2) runCatching { Thread.sleep(350L * (attempt + 1)) }
            }
        }
        val fromSaved: Note = srcResult ?: run {
            val rolledBack = runCatching {
                mutate(g, toSaved, cacheDir) { o ->
                    val atts = o.optJSONArray("atts") ?: JSONArray()
                    val keep = JSONArray()
                    for (i in 0 until atts.length()) {
                        val a = atts.optJSONObject(i) ?: continue
                        if (str(a, "id") == att.id) continue
                        keep.put(a)
                    }
                    o.put("atts", keep)
                }
            }.isSuccess
            throw GraphException(
                (if (rolledBack) "从原待办移除失败，已回滚（不会留下重复）："
                else "从原待办移除失败，回滚也没成功，云端可能留下重复：") + (lastErr?.message ?: "")
            )
        }

        // 和桌面端 PruneIfEmpty 对齐：来源卡没有正文、链接、附件了——
        //  · 还有 removed 附件：整条进回收站，别让那些附件失去宿主；
        //  · 什么都没有：删掉这张空卡（写墓碑，但保留 blobs 目录，里面还有刚移走的附件）。
        val noText = fromSaved.text.isBlank() && fromSaved.display.isBlank() &&
            fromSaved.links.isEmpty() && fromSaved.link?.url.isNullOrBlank()
        if (noText && fromSaved.atts.isEmpty() && fromSaved.status != 2) {
            if (fromSaved.removed.isNotEmpty()) {
                val trashed = mutate(g, fromSaved, cacheDir) { o ->
                    o.put("status", 2)
                    o.put("pinned", false)
                }
                return MoveAttachmentResult(toSaved, trashed)
            }
            if (!deletedFolderId.isNullOrBlank()) {
                purge(g, fromSaved, deletedFolderId, cacheDir, blobsId = null)
            } else {
                g.deleteItem(fromSaved.itemId)
            }
            return MoveAttachmentResult(toSaved, null)
        }
        return MoveAttachmentResult(toSaved, fromSaved)
    }

    /** 重复附件收敛结果：被改写的笔记 + 清掉了几份。 */
    data class DuplicateRepair(val notes: List<Note>, val removed: Int)

    /**
     * 跨笔记重复附件收敛。
     *
     * 移动是「先写目标、再删来源」两次独立网络写：第二步失败或进程被杀，云端就会两边都有，
     * 而以前失败只回滚界面、云端那份没人管，之后再把这条拖到目标卡就会撞 LazyGrid 重复 key 闪退。
     * 这里找出同一个附件（按 id，退化成 stored）挂在多条笔记上的情况，只保留 movedAt 较大的那份，
     * 其余删掉。movedAt 完全相同（加字段之前的老重复）时**不动**——没有依据就不乱删。
     */
    suspend fun repairDuplicateAtts(
        g: GraphClient,
        notes: List<Note>,
        cacheDir: File? = null
    ): DuplicateRepair = withContext(Dispatchers.IO) {
        fun keyOf(a: Att): String = a.id.ifBlank { a.stored }
        val holders = LinkedHashMap<String, MutableList<Pair<Note, Att>>>()
        for (n in notes) for (a in n.atts) {
            if (a.removedAt > 0) continue
            val k = keyOf(a)
            if (k.isBlank()) continue
            holders.getOrPut(k) { ArrayList() }.add(n to a)
        }
        val fixed = ArrayList<Note>()
        var removed = 0
        for ((k, list) in holders) {
            if (list.size < 2) continue
            if (list.map { it.second.movedAt }.toSet().size < 2) continue
            val keep = list.maxByOrNull { it.second.movedAt }!!.first
            for ((n, a) in list) {
                if (n.itemId == keep.itemId) continue
                val saved = runCatching {
                    mutate(g, n, cacheDir) { o ->
                        val atts = o.optJSONArray("atts") ?: JSONArray()
                        val out = JSONArray()
                        for (i in 0 until atts.length()) {
                            val x = atts.optJSONObject(i) ?: continue
                            if (str(x, "id").ifBlank { str(x, "stored") } == keyOf(a)) continue
                            out.put(x)
                        }
                        o.put("atts", out)
                    }
                }.getOrNull() ?: continue
                fixed.add(saved)
                removed++
            }
        }
        DuplicateRepair(fixed, removed)
    }

    /** 按 orderedIds 重排一条笔记的 atts；不在列表里的（异常数据）原样追加。 */
    fun reorderAttachments(
        g: GraphClient,
        note: Note,
        orderedIds: List<String>,
        cacheDir: File? = null
    ): Note = mutate(g, note, cacheDir) { o ->
        val atts = o.optJSONArray("atts") ?: JSONArray()
        val byId = LinkedHashMap<String, JSONObject>()
        val extras = ArrayList<JSONObject>()
        for (i in 0 until atts.length()) {
            val a = atts.optJSONObject(i) ?: continue
            val id = str(a, "id")
            if (id.isNotBlank()) byId[id] = a else extras.add(a)
        }
        val out = JSONArray()
        for (id in orderedIds) byId.remove(id)?.let { out.put(it) }
        byId.values.forEach { out.put(it) }
        extras.forEach { out.put(it) }
        o.put("atts", out)
    }

    /* ---------------------------- 加载 ---------------------------- */

    /**
     * 拉全部笔记。
     *
     * 两处改动（0.7.0）：
     * 1. **边到边显示**：不再等全部下完才返回。先吐本地缓存，网络结果每 20 条（或 250ms）回吐一次。
     * 2. **并发 24 逐条拉**：实测 Graph `$batch` 在这家租户上是**串行**执行的，
     *    20 条一批要 ~20 秒，比并发逐条慢一个量级，所以不用批处理。
     *    并发 24 下手机首屏 1～2 秒就能出第一批卡片，剩下的在后台继续补。
     */
    suspend fun load(
        g: GraphClient,
        folderId: String,
        cacheDir: File? = null,
        seed: List<Note> = emptyList(),
        onPartial: ((List<Note>, Int, Int) -> Unit)? = null
    ): LoadResult = coroutineScope {
        val t0 = System.currentTimeMillis()
        var hits = 0
        var failed = 0
        var served = 0
        var firstEmitLogged = false
        val items = withContext(Dispatchers.IO) { g.children(folderId) }
        val entries = ArrayList<JSONObject>()
        for (i in 0 until items.length()) {
            val o = items.optJSONObject(i) ?: continue
            if (o.has("file") && o.optString("name").endsWith(".json")) entries.add(o)
        }
        val total = entries.size
        // 本次服务端真实存在的条目。种子只能从这里面取：
        // 否则「刚删掉的笔记」会在刷新前半程被 seed 重新塞回列表，
        // 用户看到的就是「打开多出两条、刷新又消失」。
        val serverIds = entries.map { it.optString("id") }.filter { it.isNotBlank() }.toSet()
        // 以当前界面上的列表做种子：刷新时网络结果还没回来，列表不会先缩水再长回来。
        // 同 itemId 的网络结果会覆盖种子；最后再按本次服务端 entries 剪掉已删除的笔记。
        val acc = LinkedHashMap<String, Note>(total + seed.size)
        for (n in seed) if (n.itemId in serverIds) acc[n.itemId] = n

        fun emit() {
            onPartial?.invoke(acc.values.sortedWith(noteOrder), served, total)
            if (!firstEmitLogged) {
                firstEmitLogged = true
                android.util.Log.i(
                    "SuijiLoad",
                    "首批 ${acc.size} 条可见 · 用时 ${System.currentTimeMillis() - t0}ms"
                )
            }
        }

        // 1) 本地缓存先铺：eTag 没变就不联网
        val misses = ArrayList<JSONObject>()
        for (o in entries) {
            val itemId = o.optString("id")
            val eTag = o.optString("eTag")
            val name = o.optString("name")
            val cached = readCache(cacheDir, itemId, eTag)
            // 缓存命中也算「这一条已经处理过」，否则加了 seed 后进度会虚高。
            served++
            if (cached != null) {
                val parsed = runCatching { parseNote(cached, itemId, name, eTag) }
                if (parsed.isSuccess) {
                    hits++
                    acc[itemId] = parsed.getOrThrow()
                } else {
                    // 本地缓存损坏：删掉 {id}.json / .etag，走网络重拉。
                    // 旧逻辑只 failed++ 跳过，整条笔记会消失并弹「有 N 条读取失败」。
                    deleteNoteCache(cacheDir, itemId)
                    misses.add(o)
                }
            } else {
                misses.add(o)
            }
        }
        if (acc.isNotEmpty() || misses.isEmpty()) emit()

        // 2) 网络补全：第一轮 24 路并发（快取），失败的降为 6 路并发再补一轮；
        //    两轮都失败且没有旧缓存可顶的才计入 failed。
        //    以前失败直接 failed++ 跳过、卡片整条消失并弹「有 N 条读取失败」，
        //    弱网/限流下一次刷新就红一次（用户 12-17 反馈「太容易报错」）。
        fun fetchNote(o: JSONObject): Note? {
            val itemId = o.optString("id")
            val eTag = o.optString("eTag")
            val name = o.optString("name")
            return runCatching {
                val json = g.downloadText(itemId)
                writeCache(cacheDir, itemId, eTag, json)
                parseNote(json, itemId, name, eTag)
            }.onFailure { e ->
                android.util.Log.w(
                    "SuijiLoad",
                    "条目读取失败（$itemId）：${e.javaClass.simpleName}: ${e.message?.take(140)}"
                )
            }.getOrNull()
        }

        /** 两轮都失败后，还有旧缓存的条目用旧缓存顶上（stale-while-revalidate），卡片不掉。 */
        fun staleJson(itemId: String): String? {
            if (cacheDir == null) return null
            val f = File(cacheDir, "$itemId.json")
            return if (f.exists()) runCatching { f.readText() }.getOrNull() else null
        }

        /** 一轮并发抓取：成功进 acc 并边回来边吐给界面；失败的返回给下一轮。 */
        suspend fun fetchRound(list: List<JSONObject>, concurrency: Int): List<JSONObject> {
            val sem = Semaphore(concurrency)
            val ch = Channel<Pair<JSONObject, Note?>>(Channel.UNLIMITED)
            val producers = list.map { o ->
                launch(Dispatchers.IO) {
                    ch.send(o to sem.withPermit { fetchNote(o) })
                }
            }
            val still = ArrayList<JSONObject>()
            var emitted = 0
            var lastEmit = System.currentTimeMillis()
            val consumer = launch {
                for ((o, note) in ch) {
                    served++
                    val itemId = o.optString("id")
                    if (note != null) acc[itemId] = note else still.add(o)
                    emitted++
                    val now = System.currentTimeMillis()
                    if (emitted >= 20 || now - lastEmit >= 250) {
                        emit()
                        emitted = 0
                        lastEmit = now
                    }
                }
            }
            producers.forEach { it.join() }
            ch.close()
            consumer.join()
            if (still.isNotEmpty()) emit()
            return still
        }

        var remaining = fetchRound(misses, 24)
        if (remaining.isNotEmpty()) {
            // 降并发补一轮：限流/抖动往往在低并发下就能过
            remaining = fetchRound(remaining, 6)
        }
        val stillFail = ArrayList<String>()
        var staleCount = 0
        for (o in remaining) {
            val itemId = o.optString("id")
            val cached = staleJson(itemId)
            if (cached != null) {
                val n = runCatching {
                    parseNote(cached, itemId, o.optString("name"), o.optString("eTag"))
                }.getOrNull()
                if (n != null) {
                    acc[itemId] = n
                    staleCount++
                } else stillFail.add(itemId)
            } else {
                stillFail.add(itemId)
            }
        }
        failed = stillFail.size
        emit()

        // 本次服务端 entries 里已经没有的笔记（例如在桌面端删掉了）不能靠 seed 留在列表里。
        // 网络失败但服务端仍存在的条目保留 seed 的旧内容，避免一断网就掉卡片。
        val ok = acc.values.filter { it.itemId in serverIds }.sortedWith(noteOrder)
        // 枚举成功就是一次可信的「服务器上有什么」。缓存里已经不在服务器上的旧笔记
        // 直接删掉，否则它们每次冷启动都会被 loadFromCache 铺出来，直到下一次刷新才消失。
        pruneCache(cacheDir, serverIds)
        android.util.Log.i(
            "SuijiLoad",
            "共 $total 条 · 命中缓存 $hits · 走网络 ${total - hits} · 失败 $failed · 旧缓存顶上 $staleCount · 用时 ${System.currentTimeMillis() - t0}ms"
        )
        LoadResult(ok, failed, stillFail, staleCount)
    }

    private fun cacheFiles(cacheDir: File?, itemId: String, eTag: String): Pair<File, File>? {
        if (cacheDir == null || itemId.isBlank() || eTag.isBlank()) return null
        val f = File(cacheDir, "$itemId.json")
        val tag = File(cacheDir, "$itemId.etag")
        return f to tag
    }

    private fun readCache(cacheDir: File?, itemId: String, eTag: String): String? {
        val (f, tag) = cacheFiles(cacheDir, itemId, eTag) ?: return null
        return runCatching {
            if (!f.exists() || !tag.exists()) return null
            if (tag.readText() != eTag) return null
            f.readText()
        }.getOrNull()
    }

    private fun writeCache(cacheDir: File?, itemId: String, eTag: String, json: String) {
        if (cacheDir == null || itemId.isBlank()) return
        runCatching {
            cacheDir.mkdirs()
            File(cacheDir, "$itemId.json").writeText(json)
            if (eTag.isNotBlank()) File(cacheDir, "$itemId.etag").writeText(eTag)
        }
    }

    /** 缓存损坏时删除这一条的 .json/.etag，让网络重拉能重新写入。 */
    private fun deleteNoteCache(cacheDir: File?, itemId: String) {
        if (cacheDir == null || itemId.isBlank()) return
        runCatching {
            File(cacheDir, "$itemId.json").delete()
            File(cacheDir, "$itemId.etag").delete()
        }
    }

    /**
     * 清掉服务器上已经不存在的笔记缓存。
     * load() 成功枚举了 notes 目录后调用；只删 {itemId}.json/.etag，
     * 不碰目录里的其它文件。离线时不会走到这里，所以断网仍能看上次的缓存。
     */
    private fun pruneCache(cacheDir: File?, serverIds: Set<String>) {
        if (cacheDir == null) return
        runCatching {
            cacheDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }?.forEach { f ->
                val itemId = f.name.removeSuffix(".json")
                if (itemId.isNotBlank() && itemId !in serverIds) {
                    f.delete()
                    File(cacheDir, "$itemId.etag").delete()
                }
            }
        }
    }

    /**
     * 只读本地缓存，完全不联网：冷启动先把列表铺出来，网络同步在后台继续。
     * 缓存文件名就是 itemId（{itemId}.json / {itemId}.etag），eTag 从旁边的文件取，
     * 这样离线状态下也能显示、并且知道每条的最新版本。
     */
    fun loadFromCache(cacheDir: File): List<Note> {
        val files = cacheDir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return emptyList()
        val out = ArrayList<Note>(files.size)
        for (f in files) {
            val itemId = f.name.removeSuffix(".json")
            val tag = File(cacheDir, "$itemId.etag").let {
                if (it.exists()) runCatching { it.readText().trim() }.getOrDefault("") else ""
            }
            val json = runCatching { f.readText() }.getOrNull() ?: continue
            val note = runCatching { parseNote(json, itemId, "$itemId.json", tag) }.getOrNull() ?: continue
            out.add(note)
        }
        return out.sortedWith(noteOrder)
    }

    /** 本地整包清空（登出用）：否则换账号会先看到上一个账号的笔记。 */
    fun clearCache(vararg dirs: File?) {
        thumbs.clear()
        thumbItems.clear()
        dirs.filterNotNull().forEach { d ->
            runCatching { d.listFiles()?.forEach { it.deleteRecursively() } }
        }
    }

    /** 本地改过内容后主动作废这条缓存，下次一定重新拉取最新 eTag。 */
    fun invalidateCache(cacheDir: File?, itemId: String) {
        if (cacheDir == null) return
        runCatching {
            File(cacheDir, "$itemId.json").delete()
            File(cacheDir, "$itemId.etag").delete()
        }
    }

    private fun parseNote(json: String, itemId: String, name: String, eTag: String): Note {
        val o = JSONObject(json)
        val fallbackId = name.removeSuffix(".json")
        val atts = parseAtts(o.optJSONArray("atts"))
        return Note(
            id = str(o, "id").ifBlank { fallbackId },
            itemId = itemId,
            name = name,
            text = str(o, "text"),
            display = str(o, "display"),
            status = o.optInt("status", 0),
            pinned = o.optBoolean("pinned", false) && o.optInt("status", 0) == 0,
            created = o.optLong("created", 0L),
            updated = o.optLong("updated", 0L),
            sort = o.optLong("sort", 0L),
            color = str(o, "color"),
            eTag = eTag,
            rawJson = json,
            attSummary = summary(atts),
            imageAtt = atts.firstOrNull { it.isImage }?.name,
            link = parseLinks(o).firstOrNull(),
            links = parseLinks(o),
            atts = atts,
            removed = parseAtts(o.optJSONArray("removed"))
        )
    }

    /** 多张链接卡：links 数组优先，空了回退旧的单个 link。 */
    private fun parseLinks(o: JSONObject): List<LinkInfo> {
        val out = ArrayList<LinkInfo>()
        val arr = o.optJSONArray("links")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val lk = parseLink(arr.optJSONObject(i)) ?: continue
                if (out.none { it.url.equals(lk.url, true) }) out.add(lk)
            }
        }
        if (out.isEmpty()) parseLink(o.optJSONObject("link"))?.let { out.add(it) }
        return out
    }

    /** 链接对象。没有 url 就当没有链接，避免渲染一个空块。 */
    private fun parseLink(o: JSONObject?): LinkInfo? {
        if (o == null) return null
        val url = str(o, "url").trim()
        if (url.isBlank()) return null
        return LinkInfo(
            url = url,
            title = str(o, "title"),
            author = str(o, "author")
        )
    }

    /** 附件列表。桌面端 stored 是本地绝对路径，默认附件名取路径最后一段。 */
    private fun parseAtts(atts: JSONArray?): List<Att> {
        if (atts == null || atts.length() == 0) return emptyList()
        val out = ArrayList<Att>(atts.length())
        for (i in 0 until atts.length()) {
            val a = atts.optJSONObject(i) ?: continue
            val stored = str(a, "stored")
            val fileName = stored.split('\\', '/').lastOrNull().orEmpty()
            if (fileName.isBlank()) continue
            out.add(
                Att(
                    id = str(a, "id"),
                    kind = str(a, "kind"),
                    name = fileName,
                    size = a.optLong("size", 0L),
                    stored = stored,
                    removedAt = a.optLong("removed", 0L),
                    movedAt = a.optLong("movedAt", 0L)
                )
            )
        }
        // 同一附件 id 在一条笔记里出现两次会让 Compose 的 key 冲突
        // （IllegalArgumentException: Key ... was already used）。跨卡移动的乐观更新
        // 遇到旧目标数据时最容易产生这种重复，解析层先按 id/stored 去重。
        return out.distinctBy { it.id.ifBlank { it.stored } }
    }

    /**
     * 取字符串字段。JSONObject.optString 遇到 JSON null 会返回字面量 "null"，
     * 桌面端 json 里 display 有 77 条就是 null，必须显式判空。
     */
    private fun str(o: JSONObject, key: String): String {
        if (o.isNull(key)) return ""
        val v = o.optString(key)
        return if (v == "null") "" else v
    }

    /** 附件摘要：「图片 2 · 文件 1」；单个附件时直接给文件名，便于一眼认出是什么。 */
    private fun summary(atts: List<Att>): String {
        if (atts.isEmpty()) return ""
        if (atts.size == 1) return atts[0].name.ifBlank { "附件 1" }
        val images = atts.count { it.isImage }
        val files = atts.size - images
        return listOfNotNull(
            if (images > 0) "图片 $images" else null,
            if (files > 0) "文件 $files" else null
        ).joinToString(" · ")
    }

    /** 乐观更新时自己算摘要：删除附件先在界面上生效，不等网络回包。 */
    fun summaryOf(atts: List<Att>): String = summary(atts)

    /* ---------------------------- 文本处理 ---------------------------- */

    /**
     * 去掉 Markdown 记号，保留换行。
     * 上一版只处理了链接，卡片上会直接看到 `**加粗**`、`# 标题`、`- 列表`，
     * 列表页观感很差。注意只清行首的列表符号，别把正文里的减号吃掉。
     */
    fun cleanMarkdown(raw: String): String {
        var t = raw.replace("\r\n", "\n").replace('\r', '\n')
        t = Regex("```[\\s\\S]*?```").replace(t, " ")
        t = Regex("!\\[([^\\]]*)\\]\\([^)]*\\)").replace(t) { m -> m.groupValues[1].ifBlank { "图片" } }
        t = Regex("\\[([^\\]]+)\\]\\([^)]*\\)").replace(t) { m -> m.groupValues[1] }
        t = Regex("[*_~`]{1,3}").replace(t, "")
        t = Regex("(?m)^\\s{0,3}(#{1,6}|>|[-*+])\\s*").replace(t, "")
        t = Regex("(?m)^\\s{0,3}(\\d+)\\.\\s+").replace(t, "$1. ")
        return t
    }

    /** 列表里的预览文本：吃掉 markdown 与换行，跟桌面端 display 的用法对齐。 */
    fun preview(text: String, limit: Int = 200): String {
        val t = Regex("\\s+").replace(cleanMarkdown(text), " ").trim()
        return if (t.length <= limit) t else t.take(limit) + "…"
    }

    /**
     * 标题：清洗后的第一行，最多 80 字。
     * 上一版是 `preview(text,300).take(48)`，中文会被硬切在半个词上。
     */
    fun heading(raw: String): String {
        val first = cleanMarkdown(raw).split('\n').map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return ""
        return if (first.length <= 80) first else first.take(78) + "…"
    }

    /**
     * 摘要：标题之后的内容。
     * 上一版从 `substring(48, ...)` 取，标题一改摘要就错位；现在两者从同一份文本分出来。
     */
    fun summary(raw: String, limit: Int = 120): String {
        val lines = cleanMarkdown(raw).split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        val head = lines.firstOrNull() ?: return ""
        var rest = if (lines.size > 1) lines.drop(1).joinToString(" ") else head.substring(minOf(head.length, 80))
        rest = Regex("\\s+").replace(rest, " ").trim()
        if (rest == head) rest = ""
        return if (rest.length <= limit) rest else rest.take(limit) + "…"
    }

    /* ---------------------------- 写入 ---------------------------- */

    fun update(g: GraphClient, note: Note, newText: String, cacheDir: File? = null,
               linkUrls: List<String>? = null): Note {
        val now = System.currentTimeMillis()
        return writeEdit(g, note, cacheDir) { o ->
            o.put("text", newText)
            o.put("updated", now)
            if (linkUrls != null) {
                // 整份替换：编辑页提交整张链接列表（顺序/增删/改地址）；同 URL 的旧卡保留解析好的 title/author。
                val old = LinkedHashMap<String, LinkInfo>()
                val oldArr = o.optJSONArray("links")
                if (oldArr != null) for (i in 0 until oldArr.length()) {
                    val lk = parseLink(oldArr.optJSONObject(i)) ?: continue
                    old[lk.url.lowercase()] = lk
                }
                parseLink(o.optJSONObject("link"))?.let { val k = it.url.lowercase(); if (!old.containsKey(k)) old[k] = it }
                val cleaned = ArrayList<String>()
                for (u in linkUrls) {
                    val t = u.trim()
                    if (t.isNotEmpty() && cleaned.none { it.equals(t, true) }) cleaned.add(t)
                }
                if (cleaned.isEmpty()) {
                    o.remove("links")
                    o.remove("link")
                } else {
                    val arr = JSONArray()
                    for (u in cleaned) {
                        val prev = old[u.lowercase()]
                        arr.put(JSONObject()
                            .put("url", u)
                            .put("title", prev?.title.orEmpty())
                            .put("author", prev?.author.orEmpty()))
                    }
                    o.put("links", arr)
                    o.put("link", arr.getJSONObject(0))   // 旧版只认 link：镜像第一张
                }
            }
            // display 只做旧数据兼容：新写入一律清空（对齐桌面 update 的 DisplayText=""）。
            // 以前无链接分支把 display 写成 preview(newText)（200 字 + …），两端读正文又都是
            // display 优先，长文在卡片/编辑页都只剩前 200 字，一保存还会把整篇覆写掉。
            o.put("display", "")
        }
    }

    /** 链接解析完成后只回填 title/author，正文一个字不动。 */
    fun updateLinkMeta(g: GraphClient, note: Note, title: String, author: String,
                       cacheDir: File? = null, url: String = ""): Note = mutate(g, note, cacheDir) { o ->
        val target = url.ifBlank { note.link?.url.orEmpty() }
        var hit = false
        val arr = o.optJSONArray("links")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val l = arr.optJSONObject(i) ?: continue
                if (l.optString("url").equals(target, true)) {
                    l.put("title", title)
                    l.put("author", author)
                    hit = true
                }
            }
            if (arr.length() > 0) o.put("link", arr.optJSONObject(0))
        }
        if (!hit) {
            val link = o.optJSONObject("link") ?: return@mutate
            if (link.optString("url").orEmpty().isBlank()) return@mutate
            link.put("title", title)
            link.put("author", author)
            o.put("link", link)
        }
        o.put("display", "")
    }

    /**
     * 只改字段里的一两个，其余（atts / created / sort / 将来的 ver）原样保留。
     * 置顶、完成、删除都用它，避免各写一遍 JSON 拼装。
     */
    /**
     * 本地改一处字段再整份 PUT 回去。
     *
     * force = true 时不带 If-Match：撤销这类「把状态改回去」的操作，
     * 手上的 eTag 很可能已经过期（PUT /content 偶尔返回空体，eTag 回退成老值 → 412），
     * 对单用户场景宁可覆盖也不要让撤销静默失败。
     */
    private fun mutate(
        g: GraphClient,
        note: Note,
        cacheDir: File?,
        force: Boolean = false,
        edits: (JSONObject) -> Unit
    ): Note = writeEdit(g, note, cacheDir, force, edits)

    /**
     * 所有写入的唯一出口：按笔记串行 + 412 自动重来一次。
     *
     * 以前的两个坑（实测：连点两三次置顶必报「已在别处被修改」）：
     *  1. 同一条笔记的两条写入并发跑，第二条手里还是旧 eTag → 必然 412；
     *  2. PUT /content 的响应体偶尔没有 eTag，回退成旧值，下一次写入又 412。
     * 现在按 itemId 加锁（连点排队），412 时拉云端最新正文、把这次要改的字段
     * 重新贴上去、用新 eTag 再写一次 —— 真正两边同时改的极端情况才会把错误抛给用户。
     */
    private val writeLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    private fun writeEdit(
        g: GraphClient,
        note: Note,
        cacheDir: File?,
        force: Boolean = false,
        edits: (JSONObject) -> Unit
    ): Note = synchronized(writeLocks.getOrPut(note.itemId) { Any() }) {
        var base = note.rawJson
        var eTag: String? = if (force) null else note.eTag
        var attempt = 0
        var netTries = 0
        var saved: Note? = null
        while (saved == null) {
            val o = JSONObject(base)
            edits(o)
            val payload = o.toString()
            try {
                var tag = g.uploadText(note.itemId, payload, eTag).etag()
                // PUT /content 的响应体偶尔没有 eTag：不能直接回退旧值，否则下一次写入必然 412。
                if (tag.isBlank()) tag = runCatching { g.eTagOf(note.itemId) }.getOrNull().orEmpty()
                if (tag.isBlank()) tag = eTag.orEmpty()
                val n = parseNote(payload, note.itemId, note.name, tag)
                // 关键：写回磁盘缓存。上一版只改内存，编辑后杀进程离线打开会看到旧文本。
                writeCache(cacheDir, n.itemId, n.eTag, payload)
                saved = n
            } catch (e: ConflictException) {
                if (attempt >= 2) throw e
                attempt++
                base = runCatching { g.downloadText(note.itemId) }.getOrDefault(base)
                eTag = runCatching { g.eTagOf(note.itemId) }.getOrNull()?.ifBlank { null }
            } catch (e: ApiException) {
                // 限流/5xx 是临时的：短退避重试，别让一次抖动把用户刚点的完成/置顶回滚。
                val retryable = e.code == 429 || e.code in 500..599
                if (!retryable || netTries >= 2) throw e
                netTries++
                Thread.sleep(250L * netTries)
            } catch (e: java.io.IOException) {
                // 真正的网络抖动（超时/断连）重试；授权失效、本地限制、冲突照常抛。
                if (e is AuthExpiredException || e is GraphException || e is ConflictException) throw e
                if (netTries >= 2) throw e
                netTries++
                Thread.sleep(250L * netTries)
            }
        }
        saved!!
    }

    /** PUT 的响应体是这一项的元数据，里面带新 eTag；拿不到就退回旧值。 */
    private fun String.etag(): String =
        runCatching { JSONObject(this).optString("eTag") }.getOrDefault("")

    /**
     * 置顶/取消置顶。不动 updated（桌面端行为：置顶不是编辑），
     * 所以列表里卡片的时间不会因为这个操作而跳。
     * 但排序键要刷新：刚置顶的那条必须落在「置顶区第一条」，
     * 否则会按创建时间插进置顶区中间（用户 2026-12-07 指出的位置问题）。
     */
    fun togglePinned(g: GraphClient, note: Note, cacheDir: File? = null): Note =
        mutate(g, note, cacheDir) { o ->
            val now = !note.pinned
            o.put("pinned", now)
            if (now) o.put("sort", System.currentTimeMillis())
        }

    /**
     * 置顶/取消置顶：直接写目标值，不做 toggle。
     * 连点合并时只认「最终想要的状态」，否则每一下点击都变成一次翻转，界面和云端会来回打架。
     */
    fun setPinned(g: GraphClient, note: Note, pinned: Boolean, cacheDir: File? = null): Note =
        mutate(g, note, cacheDir) { o ->
            o.put("pinned", pinned)
            if (pinned) o.put("sort", System.currentTimeMillis())
        }

    /**
     * 完成/撤销完成：status 1 = 已完成，0 = 未完成（桌面端以此分「待办区 / 已完成区」）。
     * 桌面端 Store.SetStatus 的规则：状态不是 0 就清掉置顶、并更新 updated —— 这里照抄。
     * 排序键同时刷新成当前时间：刚完成的排「已完成」第一条，刚撤销的排「待办」第一条，
     * 不再按创建时间沉到区中间（两端同一套规则）。
     */
    fun toggleDone(g: GraphClient, note: Note, cacheDir: File? = null): Note =
        mutate(g, note, cacheDir) { o ->
            val next = if (note.status >= 1) 0 else 1
            o.put("status", next)
            // 状态一变就一定把 pinned 写死成 false：完成要清置顶，撤销完成也不能把陈旧置顶带回来
            o.put("pinned", false)
            o.put("sort", System.currentTimeMillis())
            o.put("updated", System.currentTimeMillis())
        }

    /**
     * 批量设状态：直接给目标 status（0 待办 / 1 已办），重复点不会来回翻。
     * 规则与桌面端 Store.SetStatus 一致：非 0 就清置顶、刷新 updated、刷新排序键。
     */
    fun setStatus(
        g: GraphClient,
        note: Note,
        status: Int,
        cacheDir: File? = null,
        sort: Long? = null
    ): Note =
        mutate(g, note, cacheDir) { o ->
            o.put("status", status)
            // 与 toggleDone 一致：任何状态写入都显式清掉置顶，0 也不例外
            o.put("pinned", false)
            if (status != note.status) o.put("sort", sort ?: System.currentTimeMillis())
            o.put("updated", System.currentTimeMillis())
        }

    /**
     * 撤销用：把 status / pinned / sort 改回操作前的值。
     * 不影响 text，也不动 atts；updated 会刷新（这是真实发生的一次写入）。
     */
    fun restore(
        g: GraphClient,
        note: Note,
        status: Int,
        pinned: Boolean,
        sort: Long? = null,
        cacheDir: File? = null,
        force: Boolean = true
    ): Note = mutate(g, note, cacheDir, force) { o ->
        o.put("status", status)
        o.put("pinned", pinned)
        if (sort != null && sort > 0L) o.put("sort", sort)
        o.put("updated", System.currentTimeMillis())
    }

    /**
     * 删除＝移入回收站（status 2），跟桌面端一致：文件仍在 notes 目录里，
     * 桌面端「设置 → 回收站」能恢复。不物理删除，也就不写 deleted\ 墓碑。
     */
    fun moveToTrash(g: GraphClient, note: Note, cacheDir: File? = null): Note =
        mutate(g, note, cacheDir) { o ->
            o.put("status", 2)
            o.put("pinned", false)
            o.put("updated", System.currentTimeMillis())
        }

    /**
     * 改优先级颜色。桌面端把颜色存在同一条 json 的 color 字段里（#RRGGBB），
     * 名字（labels.json）在桌面端本地，手机上只能挑色、不能改名，
     * 所以这边只写色值、不动别的字段。
     */
    fun setColor(g: GraphClient, note: Note, color: String, cacheDir: File? = null): Note =
        mutate(g, note, cacheDir) { o -> o.put("color", color) }

    /**
     * 只改排序键（拖动排序用）。桌面端 `Store.ApplyOrder` 也只写 Sort、不刷 updated，
     * 手机端照做 —— 否则拖一下，整屏卡片的「时间」全跳到刚才。
     */
    fun setSort(g: GraphClient, note: Note, sort: Long, cacheDir: File? = null): Note =
        mutate(g, note, cacheDir, force = true) { o -> o.put("sort", sort) }

    /**
     * 彻底删除：物理 DELETE 掉 notes 里的 json，并在 deleted/ 写一份墓碑。
     *
     * 只删云端文件不够 —— 桌面端本地缓存里还有这条，下一轮同步会把它重新推回云端，
     * 用户会看到「删掉的笔记自己回来了」。墓碑是桌面端约定的「这是主动删除」标记。
     */
    fun purge(
        g: GraphClient,
        note: Note,
        deletedFolderId: String?,
        cacheDir: File? = null,
        blobsId: String? = null
    ) {
        g.deleteItem(note.itemId)
        // 笔记删了，它的附件目录也得跟着走 —— 以前只删 json，blobs/<id>/ 整个留在云端，
        // 越积越多而且从回收站里再也看不见，等于永久泄漏。
        if (!blobsId.isNullOrBlank()) {
            runCatching {
                val dirId = g.childByPath(blobsId, note.id)?.optString("id").orEmpty()
                if (dirId.isNotBlank()) g.deleteItem(dirId)
            }.onFailure { android.util.Log.w("SuijiPurge", "附件目录清理失败：${it.message}") }
        }
        if (!deletedFolderId.isNullOrBlank()) {
            runCatching {
                val tomb = JSONObject()
                    .put("id", note.id)
                    .put("at", System.currentTimeMillis())
                g.createText(deletedFolderId, "${note.id}.json", tomb.toString())
            }.onFailure { android.util.Log.w("SuijiPurge", "墓碑写入失败：${it.message}") }
        }
        if (cacheDir != null) {
            File(cacheDir, "${note.itemId}.json").delete()
            File(cacheDir, "${note.itemId}.etag").delete()
        }
        thumbs.remove(note.id)
    }

    /**
     * 新建：一次 PUT 直接建文件+写内容。
     * 上一版先 POST 建空文件再 PUT 内容，第二步失败会在 notes 里留一个空壳，
     * 桌面端把它当一条空笔记列出来，用户还不知道为什么。
     */
    fun create(g: GraphClient, folderId: String, text: String, cacheDir: File? = null): Note {
        // 2860：新文本里链接是「核心主体」（纯链接 / 分享文案）才自动成卡；普通正文里的链接留在正文。
        val scan = CoreLinks.analyze(text)
        if (scan != null) {
            val body = CoreLinks.removeAdded("", text)
            val links = scan.urls.mapIndexed { i, u -> LinkInfo(url = u, title = if (i == 0) scan.seed else "", author = "") }
            return createWithLinks(g, folderId, body, links, cacheDir)
        }
        return createWithLinks(g, folderId, text, emptyList(), cacheDir)
    }

    /** 分享进来的链接：正文 + 只读 link 一起建，display 不再拼接。 */
    fun createLink(g: GraphClient, folderId: String, text: String, link: LinkInfo,
                   cacheDir: File? = null): Note = createWithLinks(g, folderId, text, listOf(link), cacheDir)

    /** 新建（可带多张链接卡）：links 数组 + link 镜像第一张。 */
    fun createWithLinks(g: GraphClient, folderId: String, text: String, links: List<LinkInfo>,
                        cacheDir: File? = null): Note {
        val id = UUID.randomUUID().toString().replace("-", "")
        val name = "$id.json"
        val now = System.currentTimeMillis()
        val o = JSONObject()
            .put("id", id)
            .put("text", text)
            .put("color", "")
            .put("status", 0)
            .put("created", now)
            .put("updated", now)
            .put("atts", JSONArray())
            .put("sort", now)
            .put("pinned", false)
            // display 只做旧数据兼容：新建一律留空（与桌面 AddNote 一致）。
            // 以前写 preview(text) 会把 200 字预览存进 display，两端读正文都优先 display → 长文只剩 200 字。
            .put("display", "")
        val valid = links.filter { it.url.isNotBlank() }
        if (valid.isNotEmpty()) {
            val arr = JSONArray()
            for (l in valid) arr.put(JSONObject()
                .put("url", l.url)
                .put("title", l.title)
                .put("author", l.author))
            o.put("links", arr)
            o.put("link", arr.getJSONObject(0))   // 旧版只认 link：镜像第一张
        }
        val payload = o.toString()
        val meta = g.createText(folderId, name, payload)
        val itemId = meta.optString("id").takeIf { it.isNotBlank() }
            ?: throw GraphException("云端没有返回新笔记的 id")
        val tag = meta.optString("eTag").takeIf { it.isNotBlank() }.orEmpty()
        val saved = parseNote(payload, itemId, name, tag)
        writeCache(cacheDir, saved.itemId, saved.eTag, payload)
        return saved
    }
}
