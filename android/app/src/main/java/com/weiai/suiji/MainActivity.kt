package com.weiai.suiji

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

class MainActivity : ComponentActivity() {

    private lateinit var oauth: OAuthManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** 批量清理的持久队列（v2852）：先落盘再改界面，杀进程后可续跑。 */
    private val cleanQueue by lazy { CleanQueue(this) }
    private var cleanJob: Job? = null

    /**
     * 拖动排序的持久队列（0.9.139）。排序是唯一「本地改了、云端没写上、刷新就丢」的乐观改动，
     * 落盘后由 [kickSortWorker] 在松手 / 刷新回包 / 回前台时补写。
     */
    private val sortQueue by lazy { SortQueue(this) }
    private var sortJob: Job? = null
    /** 撤销时挡掉后台：进了这个集合的 id 不再写云端、也不回填回收站。 */
    private val cleanCancelled = java.util.Collections.synchronizedSet(HashSet<String>())
    /** 已经确认写进云端的 id：撤销只需要把这些改回去。 */
    private val cleanWritten = java.util.Collections.synchronizedSet(HashSet<String>())
    /** 队列里的条目在列表里被藏起来之前的原样：后台续跑要拿它当写入底稿。 */
    private val cleanPendingNotes = HashMap<String, Note>()
    private var cleanResumeNotified = false

    private var phase by mutableStateOf(Phase.BOOT)
    private var email by mutableStateOf("")
    private var notes by mutableStateOf<List<Note>>(emptyList())

    /**
     * 用户头像。基础包只申请了 Files.ReadWrite，没有 User.Read，`/me/photo` 会 403，
     * 所以微软账号那张拿不到 —— 头像由用户自己从相册选，落在 filesDir/avatar.jpg。
     * 没选过就显示账号首字母占位。
     */
    private var avatarBmp by mutableStateOf<ImageBitmap?>(null)
    private fun avatarFile(): java.io.File = java.io.File(filesDir, "avatar.jpg")

    private val pickAvatar = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@registerForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    contentResolver.openInputStream(uri)?.use { ins ->
                        avatarFile().outputStream().use { outs -> ins.copyTo(outs) }
                    }
                    true
                }.getOrDefault(false)
            }
            if (ok) {
                val bmp = withContext(Dispatchers.IO) {
                    runCatching { BitmapFactory.decodeFile(avatarFile().absolutePath) }.getOrNull()
                }
                avatarBmp = bmp?.asImageBitmap()
                banner = "头像已更新"
            }
        }
    }

    /** 老系统（<29）存公共目录要先拿写权限：记住用户点的是哪个附件，授权回来接着存。 */
    private var pendingSave: Pair<Note, Att>? = null
    /** 点 APK 时「安装未知应用」还没开：记住这个文件，用户去系统设置开完回来接着装。 */
    private var pendingInstall: java.io.File? = null
    private val savePermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val p = pendingSave
        pendingSave = null
        if (granted && p != null) saveAttToPhone(p.first, p.second)
        else if (!granted) notifySave("没拿到存储权限，存不到手机")
    }
    /** Android 13+ 显示下载进度通知要的权限；不授权也能继续下（前台服务照常保活），只是通知栏不显示。 */
    private val notifPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> }
    /** 后台下完、回前台再补做的「自动打开 / 分享」。 */
    private val pendingDlOpen = mutableMapOf<String, Pair<Att, java.io.File>>()
    private val pendingDlShare = mutableMapOf<String, Pair<Att, java.io.File>>()
    /** 前台轻量轮询（只在列表页前台跑，退后台/进编辑页就停）。 */
    private var pollJob: Job? = null
    /** DownloadCenter 回调：只清自己设的那份，避免 Activity 重建时误清掉新实例的。 */
    private val dlOnChanged: () -> Unit = { attVersion++ }
    private val dlOnError: (Throwable) -> Unit = { t -> handleDownloadError(t) }
    private val dlOnDone: (String, Att, java.io.File) -> Unit = { noteId, att, file -> handleDownloadDone(noteId, att, file) }

    /** 回收站（status ≥ 2）。列表页只铺 status<2，所以这里单独存一份。 */
    private var trashNotes by mutableStateOf<List<Note>>(emptyList())

    /**
     * 回收站里的附件：从所有笔记的 `removed` 汇总，带上宿主（恢复/彻底删都要写回那条笔记）。
     * 按摘下来的时间倒序，最近删的在最上面。
     */
    private val trashAtts: List<TrashAtt>
        get() = (notes + trashNotes)
            .flatMap { n -> n.removed.map { TrashAtt(n, it) } }
            .sortedByDescending { it.att.removedAt }
    private var trashOpen by mutableStateOf(false)

    /** 待确认「彻底删除」的回收站笔记。 */
    private var purgeTarget by mutableStateOf<Note?>(null)

    /** 待确认「清空回收站」。 */
    private var emptyConfirm by mutableStateOf(false)

    /** 待确认「清理」：把「已完成」里的全部移入回收站（跟桌面端 batchbar 的清理一致）。 */
    private var cleanConfirm by mutableStateOf(false)

    /** 附件上传 / 删除在飞。编辑页据此显示「正在上传…」并挡住重复点。 */
    private var uploading by mutableStateOf(false)

    /**
     * 附件写入必须一条一条来：addAttachment / removeAttachment 都是
     * 「读当前 json → 改 atts → 整份 PUT」，并发两次后写会吃掉先写的那条。
     */
    private val uploadLock = Mutex()

    /** 多选（桌面端 batchbar 那套）：进入后点卡片=勾选，不再打开预览。 */
    private var batchMode by mutableStateOf(false)
    private var selected by mutableStateOf<Set<String>>(emptySet())

    /**
     * 拖动排序模式（桌面端 Sortable 那套）：进入后顶部只剩「取消 / 完成」，
     * 卡片把手变三道横线，整卡只有上下拖这一种手势。
     */
    private var sortMode by mutableStateOf(false)
    private var busy by mutableStateOf(false)

    /** 只有「正在拉列表」才显示下拉圈；保存/删除/置顶不再触发刷新指示器。 */
    private var refreshing by mutableStateOf(false)

    /** 下拉刷新的结果：短暂显示在标题栏，不再走底部 toast。 */
    private var refreshNotice by mutableStateOf<String?>(null)
    private var refreshNoticeError by mutableStateOf(false)
    private var refreshNoticeJob: Job? = null
    /** 当前这轮加载是否要补标题栏回执（用户下拉时，哪怕当时已有后台刷新在跑也要接上）。 */
    private var loadFeedback = false
    private var loadBeforeCount = 0
    private var loadFailed = false

    /** 首屏同步进度：已到条数 / 总条数。都为 0 表示不显示进度条。 */
    private var syncLoaded by mutableStateOf(0)
    private var syncTotal by mutableStateOf(0)

    /**
     * 附件下载：一律在文件格里显示（进度环 / 下载按钮），不再占用顶部。
     * key 是附件 id；离开表就是「没在下」。真正的状态在进程级 DownloadCenter，
     * Activity 重建/退后台都不会把下载任务带走。
     */
    private val dlProgress: Map<String, AttDl> get() = DownloadCenter.progress
    /** 用户主动点开的、还没下完的附件：下载完成后才自动用外部 App 打开。预取/预览不碰它。 */
    private val openAfterDownload = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    /** 用户点了「分享」但原件还没在本地：下完再弹分享面板（和上面的自动打开同一条通道）。 */
    private val shareAfterDownload = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    /** 本次会话已经自动下过（成功或失败）的附件，避免每次刷新都重来一遍。 */
    private val autoTried = java.util.HashSet<String>()
    /** 缓存是否变化（下完 / 取消 / 删掉）：读它的组合会重算「已下载」 */
    private var attVersion by mutableIntStateOf(0)
    /** 超过这个大小的附件，点下载要先弹一次确认。 */
    private var dlConfirm by mutableStateOf<Pair<Note, Att>?>(null)
    /** 这次「下载」是不是用户点附件触发的：确认下载完要直接交给系统打开。 */
    private var dlConfirmOpenAfter = false

    private var banner by mutableStateOf<String?>(null)
    /** 当前横幅是不是「上次闪退」：用户关掉时一并删掉 crash/last.txt，避免每次启动都弹。 */
    private var bannerIsCrash by mutableStateOf(false)
    private var editor by mutableStateOf<EditorState?>(null)

    /* ---------- 设置（对齐桌面端 设置面板，落 SharedPreferences） ---------- */
    private val prefs by lazy { getSharedPreferences("suiji_prefs", android.content.Context.MODE_PRIVATE) }
    /** 个人中心 / 设置面板是否打开 */
    private var settingsOpen by mutableStateOf(false)
    private var themeId by mutableIntStateOf(9)
    private var swipeToDone by mutableStateOf(true)
    private var autoDl by mutableStateOf(true)
    /** 链接默认打开方式：false = 系统默认浏览器，true = App 内 WebView（设置里可切） */
    private var linkInApp by mutableStateOf(false)
    /** 附件缓存占用（打开设置时算一次） */
    private var cacheText by mutableStateOf("—")

    /** 优先级名字（云端 随记/labels.json，和桌面端同一份）：顶部筛选条用它画「重要/工作/…」 */
    private var labels by mutableStateOf(NotesRepo.EMPTY_LABELS)

    /** 待确认删除的笔记：点「删除」先弹确认，同意后才改云端。 */
    private var deleteTarget by mutableStateOf<Note?>(null)

    /** 图片预览：哪条笔记、从第几张看起。 */
    private var viewer by mutableStateOf<Pair<Note, String>?>(null)

    /** 底部提示条（可撤销）。 */
    private var snackbarMsg by mutableStateOf<String?>(null)
    private var snackbarToken by mutableIntStateOf(0)

    /** 这条提示能不能「撤销」。彻底删除是物理删除，不能给撤销按钮。 */
    private var snackbarUndo by mutableStateOf(true)
    private var pendingUndo: (() -> Unit)? = null

    /**
     * 系统分享进来的内容。登录/同步没就绪时先挂在这里，
     * 等 READY 之后由 maybeApplyShare() 落地，避免「分享完没反应」。
     */
    private var sharedPayload by mutableStateOf<SharedPayload?>(null)

    /** 进入 App 时剪贴板里的链接；非空时底部显示一条弱提示。 */
    private var clipboardLink by mutableStateOf<String?>(null)
    private var clipboardLinkToken by mutableLongStateOf(0L)
    /** 分享文案里拆出来的标题/作者，点「存成待办」时直接带进链接卡。 */
    private var clipboardLinkTitle = ""
    private var clipboardLinkAuthor = ""
    private var clipboardLinkHash = ""
    /**
     * 本次运行里用户点过「先不用」或 5 秒自动收起的链接。
     * 不写进 prefs：下次启动还应该提醒；只有真正建了卡 / 已在待办里才永久记住。
     */
    private val clipboardDismissed = mutableSetOf<String>()
    /** 每次回到前台只检查一次剪贴板，避免窗口焦点来回切时反复读、反复弹系统提示。 */
    private var clipboardCheckedThisForeground = false
    private var lastStopAt = 0L
    /** 最近一次完整同步成功的时间：编辑页返回时用它决定要不要补刷。 */
    private var lastSyncAt = 0L
    /** 回前台自动刷新阈值：离开 5 秒以上回来就静默拉一次（以前 30 秒，切出去回来看不到最新）。 */
    private val autoRefreshTtlMs = 5_000L
    /** 前台轻量轮询间隔：列表页每 20 秒比一次云端 eTag，没变化不下载内容。 */
    private val foregroundPollMs = 20_000L
    /** 网络恢复监听：网络一回来就静默补刷，不用用户下拉。 */
    private var netWatch: ConnectivityManager.NetworkCallback? = null
    private var lastNetRetryAt = 0L
    /** 设置里的「剪贴板链接提醒」开关，默认开。 */
    private var clipboardLinkPrompt by mutableStateOf(true)
    /** 剪贴板链接正在后台建卡：挡住后台刷新，别把本地临时卡按服务器 id 剪掉。 */
    private var pendingLinkCreateId: String? = null

    /** 分享进来的纯文字：塞进输入框让用户先看一眼再保存。 */
    private var composerPrefill by mutableStateOf("")
    private var composerPrefillToken by mutableLongStateOf(0L)
    /** 恢复草稿时只填字、不弹键盘；系统分享才聚焦 */
    private var composerPrefillFocus by mutableStateOf(true)
    /** 分享/新建后让列表滚到新卡并闪一下：itemId + 一次性 token */
    private var newNoteSignal by mutableStateOf<Pair<String, Long>?>(null)
    /* 输入框草稿：还没提交的文字 + 占位附件。进程被杀也不丢（文件已复制进 filesDir/draft）。 */
    private var draftText by mutableStateOf("")
    private var draftPicks by mutableStateOf<List<DraftPick>>(emptyList())
    private var draftSaveJob: Job? = null

    /** 分享进来的一份内容：正文 + 可选链接 + 附件。链接不能混进正文。 */
    private data class SharedPayload(
        val text: String,
        val uris: List<Uri>,
        val link: LinkInfo? = null
    )

    /** 目录 ID 的缓存失效（404）后最多自愈一次，避免死循环重试。 */
    private var folderIdReloaded = false

    /** 在飞的列表加载。用它做互斥，避免多路 refresh 互相覆盖。 */
    private var loadJob: Job? = null

    private var graph: GraphClient? = null
    private var folderId: String? = null
    private var blobsId: String? = null
    private var deletedId: String? = null

    private fun noteCache(): java.io.File = java.io.File(cacheDir, "notes")
    private fun thumbCache(): java.io.File = java.io.File(cacheDir, "thumbs")

    /**
     * 收键盘。从输入框直接进笔记页时，键盘会留在屏幕上把内容挡掉一半；
     * 这里顺手把焦点也清掉，否则 Compose 的输入框会立刻把键盘抢回来。
     */
    private fun hideIme() {
        runCatching {
            val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                as android.view.inputmethod.InputMethodManager
            currentFocus?.let {
                imm.hideSoftInputFromWindow(it.windowToken, 0)
                it.clearFocus()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        oauth = OAuthManager(this)
        DownloadCenter.init(applicationContext)
        DownloadCenter.onChanged = dlOnChanged
        DownloadCenter.onError = dlOnError
        DownloadCenter.onDone = dlOnDone

        // 输入框草稿：上次没提交的文字 + 占位附件先回到界面（不聚焦、不弹键盘）
        runCatching {
            val d = DraftStore.load(this)
            draftText = d.text
            draftPicks = d.picks
            if (d.text.isNotBlank()) {
                composerPrefill = d.text
                composerPrefillFocus = false
                composerPrefillToken = System.nanoTime()
            }
        }

        // 上次闪退的现场：只弹一条可截图的文字，不打断使用。
        // 手机没连电脑时，这是唯一能拿到异常类型的入口。
        // 只认当前版本：升级后旧版本残留的栈已不可复现，继续弹会误导（归档到 crash/last-old.txt）。
        runCatching { Diag.lastCrashForCurrentVersion(this) }.getOrNull()?.let { txt ->
            val line = txt.lineSequence().firstOrNull {
                it.contains("Exception") || it.startsWith("java.") || it.startsWith("kotlin.")
            } ?: "堆栈已存 files/crash/last.txt"
            val stage = txt.lineSequence().firstOrNull { it.startsWith("阶段：") }
                ?.removePrefix("阶段：")?.trim().orEmpty()
            val ver = txt.lineSequence().firstOrNull { it.startsWith("版本：") }
                ?.removePrefix("版本：")?.trim().orEmpty()
            // 带上前几层堆栈：截图就能定位到具体调用点，不用再猜是哪种异常。
            val frames = txt.lineSequence()
                .map { it.trim() }
                .filter { it.startsWith("at ") }
                .take(3)
                .joinToString("\n") { "· " + it.removePrefix("at ").take(90) }
            if (banner == null) {
                banner = "上次运行异常" + (if (ver.isNotEmpty()) " v$ver" else "") +
                    (if (stage.isNotEmpty()) "[$stage]" else "") +
                    "：" + line.take(100) + (if (frames.isNotEmpty()) "\n$frames" else "")
                bannerIsCrash = true
            }
        }
        Diag.mark("MainActivity.onCreate")
        watchNetwork()

        // 先恢复设置再 setContent：主题色一进场就是用户选的那套，不会闪一下默认绿
        themeId = prefs.getInt("theme", 9)
        applyTheme(themeId)

        // 附件格实测高度跨进程复用：不恢复的话冷启动会先按 96dp 估值排一遍，
        // 量到真实高度后整张卡变矮，下面的卡片再用让位动画往上挪（「第三个卡片慢慢往上移一点」）。
        runCatching {
            val fs = resources.configuration.fontScale
            TileMetricsStore.save = { key, h, scale ->
                prefs.edit()
                    .putFloat("${key}_tile_hpx", h)
                    .putFloat("${key}_tile_font_scale", scale)
                    .apply()
            }
            fun restoreMetric(key: String, apply: (Float) -> Unit) {
                if (kotlin.math.abs(prefs.getFloat("${key}_tile_font_scale", 0f) - fs) < 0.01f) {
                    val h = prefs.getFloat("${key}_tile_hpx", 0f)
                    if (h > 0f) apply(h)
                }
            }
            restoreMetric("att") { AttTileMetrics.heightPx = it }
            restoreMetric("draft") { DraftTileMetrics.heightPx = it }
        }

        // 头像：读上次从相册选的那张（没有就保持首字母占位）
        scope.launch {
            avatarBmp = withContext(Dispatchers.IO) {
                runCatching {
                    val f = avatarFile()
                    if (f.exists()) BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap() else null
                }.getOrNull()
            }
        }
        swipeToDone = prefs.getBoolean("swipe_done", true).also { SwipeToDone = it }
        autoDl = prefs.getBoolean("auto_dl", true).also { AutoDownloadSmall = it }
        linkInApp = prefs.getBoolean("link_inapp", false).also { LinkInApp = it }
        clipboardLinkPrompt = prefs.getBoolean(ClipboardLink.PREF_ENABLED, true)
        // 卡片正文里的链接：统一点这里分发（系统浏览器 / App 内 WebView）
        LinkHandler = { url -> runOnUiThread { openLink(url) } }
        // 附件分享角标：先确保原件在本地，再交给系统分享
        ShareAttHandler = { n, a -> runOnUiThread { requestShare(n, a) } }
        // 附件保存角标：原件在本地就复制进 Download/随记
        SaveAttHandler = { n, a -> runOnUiThread { saveAttToPhone(n, a) } }

        setContent {
            SuijiTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = Bg) {
                    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
                    SuijiApp(
                        phase = phase,
                        email = email,
                        notes = notes,
                        trashNotes = trashNotes,
                        trashAtts = trashAtts,
                        trashOpen = trashOpen,
                        purgeTarget = purgeTarget,
                        busy = busy,
                        refreshing = refreshing,
                        refreshNotice = refreshNotice,
                        refreshNoticeError = refreshNoticeError,
                        labels = labels,
                        // 先本地生效（拖完立刻按新顺序排，不等云端回包），再后台写 labels.json
                onLabelOrder = { order ->
                    labels = labels.copy(order = order)
                    saveLabelOrder(order)
                },
                        syncLoaded = syncLoaded,
                        syncTotal = syncTotal,
                        // 下载进度与状态在下面统一接线（dlProgress / isAttCached / onDownloadAtt）
                        dlProgress = dlProgress,
                        isAttCached = { n, a -> isAttCached(n, a) },
                        onDownloadAtt = { n, a -> requestDownload(n, a) },
                        onPrefetchMedia = { n, a -> startDownload(n, a) },
                        onCancelDownload = { n, a -> cancelDownload(n, a) },
                        banner = banner,
                        clipboardLink = clipboardLink,
                        clipboardLinkToken = clipboardLinkToken,
                        onClipboardLinkAdd = { url -> createLinkFromClipboard(url) },
                        onClipboardLinkDismiss = {
                            if (clipboardLinkHash.isNotBlank()) clipboardDismissed.add(clipboardLinkHash)
                            clipboardLinkHash = ""
                            clipboardLink = null
                        },
                        editor = editor,
                        deleteTarget = deleteTarget,
                        viewer = viewer,
                        snackbar = snackbarMsg,
                        snackbarToken = snackbarToken,
                        snackbarUndo = snackbarUndo,
                        onLogin = { login() },
                        onRefresh = { refresh(feedback = true) },
                        onLogout = { logout() },
                        onDismissBanner = {
                            banner = null
                            if (bannerIsCrash) {
                                bannerIsCrash = false
                                Diag.clearLastCrash(this@MainActivity)
                            }
                        },
                        onCreate = { text -> quickCreate(text) },
                        onOpen = { n ->
                            if (isLocalNote(n)) showTip("这条还在保存，稍等一下再打开")
                            else { hideIme(); editor = EditorState(n, n.text, System.nanoTime(), editMode = false) }
                        },
                        onEdit = { n ->
                            if (isLocalNote(n)) showTip("这条还在保存，稍等一下再编辑")
                            else { hideIme(); editor = EditorState(n, n.text, System.nanoTime(), editMode = true) }
                        },
                        onPin = { n -> togglePin(n) },
                        onDone = { n -> toggleDone(n) },
                        onColor = { n, hex -> setColor(n, hex) },
                        onDeleteRequest = { n ->
                            if (isLocalNote(n)) showTip("这条还在保存，稍等一下再删除")
                            else { editor = null; deleteTarget = n }
                        },
                        onDeleteConfirm = { deleteTarget?.let { trash(it) } },
                        onDeleteCancel = { deleteTarget = null },
                        onOpenTrash = { trashOpen = true },
                        onOpenProfile = {
                            settingsOpen = true
                            refreshCacheSize()
                        },
                        avatar = avatarBmp,
                        onCloseTrash = { trashOpen = false; purgeTarget = null },
                        onRestoreTrash = { n -> restoreFromTrash(n) },
                        onRestoreTrashAtt = { n, a -> restoreTrashAtt(n, a) },
                        onPurgeTrashAtt = { n, a -> purgeTrashAtt(n, a) },
                        onPurgeRequest = { n -> purgeTarget = n },
                        onPurgeConfirm = { purgeTarget?.let { purge(it) } },
                        onPurgeCancel = { purgeTarget = null },
                        emptyConfirm = emptyConfirm,
                        onEmptyRequest = { emptyConfirm = true },
                        onEmptyConfirm = { emptyTrash() },
                        onEmptyCancel = { emptyConfirm = false },
                        batchMode = batchMode,
                        selected = selected,
                        onSelect = { n -> if (!batchMode) enterBatch(n) else toggleSelect(n) },
                        onBatchExit = { exitBatch() },
                        onBatchEnter = { hideIme(); enterBatch() },
                        onBatchAll = { selected = notes.map { it.itemId }.toSet() },
                        onBatchStatus = { st -> batchStatus(st) },
                        onBatchColorPick = { hex -> batchColor(hex) },
                        onBatchDelete = { batchTrash() },
                        onBatchCleanRequest = { cleanConfirm = true },
                        cleanConfirm = cleanConfirm,
                        onCleanConfirm = { cleanDone() },
                        onCleanCancel = { cleanConfirm = false },
                        onAttDeleteNow = { n, a -> removeAttachment(n, a) },
                        onStageAttRemove = { a -> stageAttRemove(a) },
                        onRemovePending = { p -> removePending(p) },
                        uploading = uploading,
                        onAddPicked = { uri -> stagePicked(uri) },
                        dlConfirm = dlConfirm,
                        onDownloadConfirm = {
                            dlConfirm?.let { (n, a) ->
                                dlConfirm = null
                                if (dlConfirmOpenAfter) openAfterDownload.add(a.id)
                                dlConfirmOpenAfter = false
                                startDownload(n, a)
                            }
                        },
                        onDownloadCancel = {
                            dlConfirm = null
                            dlConfirmOpenAfter = false
                        },
                        sortMode = sortMode,
                        composerPrefill = composerPrefill,
                        composerPrefillToken = composerPrefillToken,
                        composerPrefillFocus = composerPrefillFocus,
                        newNoteSignal = newNoteSignal,
                        draftPicks = draftPicks,
                        onDraftText = { s -> draftText = s; persistDraftSoon() },
                        onPickFiles = { uris -> addPickedToDraft(uris) },
                        onRemovePick = { id -> removeDraftPick(id) },
                        onReorderPicks = { list -> draftPicks = list },
                        onReorderDone = { persistDraftNow() },
                        onClearDraft = {
                            DraftStore.clear(draftPicks)
                            draftPicks = emptyList()
                            draftText = ""
                            persistDraftNow()
                        },
                        onCommitDraft = { text -> commitDraft(text) },
                        onSortEnter = {
                            hideIme()
                            selected = emptySet()
                            batchMode = false
                            sortMode = true
                        },
                        onSortDone = { ordered ->
                            sortMode = false
                            applyOrder(ordered)
                        },
                        onSortCancel = { sortMode = false },
                        onOpenMedia = { n, attId -> viewer = n to attId },
                        onOpenFile = { n, a -> openAttachment(n, a) },
                        onMoveAttachment = { src, dst, a, at -> moveAttachment(src, dst, a, at) },
                        onReorderAttachments = { n, ids -> reorderAttachments(n, ids) },
                        onCloseViewer = { viewer = null },
                        onSave = { text, link -> saveEditor(text, link) },
                        onEditorClose = { hideIme(); editor = null; refreshAfterEditor() },
                        onOpenLink = { url -> openExternalLink(url) },
                        onUndo = { undoLast() },
                        onCopyText = { text ->
                            val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                                as android.content.ClipboardManager
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("随记", text))
                            // 自己写进剪贴板的链接不要在下一次进前台时弹回自己
                            ClipboardLink.extract(text)?.let {
                                prefs.edit().putString(ClipboardLink.PREF_LAST_HASH, ClipboardLink.hash(it)).apply()
                            }
                            showTip(if (text.isBlank()) "这条没有正文" else "已复制正文")
                        },
                        loadThumb = { n, name -> loadThumb(n, name) },
                        loadFullImage = { n, a -> loadFullImage(n, a) },
                        loadVideoFile = { n, a -> attFile(n, a)?.takeIf { it.exists() && it.length() > 0 } },
                        attVersion = attVersion
                    )

                    if (settingsOpen) {
                        SettingsSheet(
                            email = email,
                            version = BuildConfig.VERSION_NAME,
                            themeId = themeId,
                            onTheme = { id ->
                                themeId = id
                                applyTheme(id)
                                prefs.edit().putInt("theme", id).apply()
                            },
                            swipeToDone = swipeToDone,
                            onSwipeToDone = {
                                swipeToDone = it
                                SwipeToDone = it
                                prefs.edit().putBoolean("swipe_done", it).apply()
                            },
                            autoDl = autoDl,
                            onAutoDl = {
                                autoDl = it
                                AutoDownloadSmall = it
                                prefs.edit().putBoolean("auto_dl", it).apply()
                            },
                            linkInApp = linkInApp,
                            onLinkInApp = {
                                linkInApp = it
                                LinkInApp = it
                                prefs.edit().putBoolean("link_inapp", it).apply()
                            },
                            clipboardLinkPrompt = clipboardLinkPrompt,
                            onClipboardLinkPrompt = {
                                clipboardLinkPrompt = it
                                prefs.edit().putBoolean(ClipboardLink.PREF_ENABLED, it).apply()
                                if (!it) {
                                    if (clipboardLinkHash.isNotBlank()) clipboardDismissed.add(clipboardLinkHash)
                                    clipboardLinkHash = ""
                                    clipboardLink = null
                                }
                            },
                            labels = labels,
                            onSaveLabels = { names -> saveLabels(names) },
                            cacheText = cacheText,
                            onClearCache = { clearAttCache() },
                            trashCount = trashNotes.size + trashAtts.size,
                            onOpenTrash = { settingsOpen = false; trashOpen = true },
                            onLogout = { settingsOpen = false; logout() },
                            onClose = { settingsOpen = false },
                            avatar = avatarBmp,
                            avatarLetter = email.substringBefore('@').take(1).uppercase(),
                            onPickAvatar = { pickAvatar.launch("image/*") },
                            onResetAvatar = {
                                runCatching { avatarFile().delete() }
                                avatarBmp = null
                                banner = "已恢复默认头像"
                            }
                        )
                    }
                    }
                }
            }
        }

        scope.launch {
            bootstrap()
            maybeApplyShare()
            maybeCheckClipboard()
        }
        // 旋屏/配置变化重建时同一份分享 Intent 还在 getIntent() 里，
        // 再消费一次就会重复建一条笔记；首次创建才读 Intent，未落地完的分享从 savedInstanceState 恢复。
        if (savedInstanceState == null) {
            consumeShareIntent(intent)
        } else {
            runCatching {
                val text = savedInstanceState.getString("share_text") ?: ""
                @Suppress("DEPRECATION")
                val uris = savedInstanceState.getParcelableArrayList<Uri>("share_uris").orEmpty()
                val linkUrl = savedInstanceState.getString("share_link_url").orEmpty()
                val linkTitle = savedInstanceState.getString("share_link_title").orEmpty()
                val linkAuthor = savedInstanceState.getString("share_link_author").orEmpty()
                if (text.isNotBlank() || uris.isNotEmpty()) {
                    val link = if (linkUrl.isNotBlank()) LinkInfo(linkUrl, linkTitle, linkAuthor) else null
                    sharedPayload = SharedPayload(text, uris, link)
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        sharedPayload?.let { p ->
            outState.putString("share_text", p.text)
            outState.putParcelableArrayList("share_uris", ArrayList(p.uris))
            outState.putString("share_link_url", p.link?.url.orEmpty())
            outState.putString("share_link_title", p.link?.title.orEmpty())
            outState.putString("share_link_author", p.link?.author.orEmpty())
        }
    }

    override fun onDestroy() {
        netWatch?.let { cb ->
            runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
        }
        netWatch = null
        if (DownloadCenter.onChanged === dlOnChanged) DownloadCenter.onChanged = null
        if (DownloadCenter.onError === dlOnError) DownloadCenter.onError = null
        if (DownloadCenter.onDone === dlOnDone) DownloadCenter.onDone = null
        scope.cancel()
        super.onDestroy()
    }

    /** singleTask：应用已经在前台时再分享一次，走这里而不是重建 Activity。 */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeShareIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        // 从「安装未知应用」设置页回来：权限开了就把刚才点的 APK 直接交给安装器。
        pendingInstall?.let { f ->
            pendingInstall = null
            if (canRequestInstall()) openLocalFile(f)
        }
        oauth.consumeError()?.let { msg -> banner = msg }
        if (phase == Phase.LOGIN && oauth.isSignedIn()) {
            // 回调页换完 token 后才会有 refresh_token；刚回来时可能还没写完
            oauth.email().takeIf { it.isNotBlank() }?.let { email = it }
            phase = Phase.READY
            refresh()
            maybeCheckClipboard()
        }
        maybeAutoRefresh()
        if (phase == Phase.READY) DownloadCenter.resumePending(this)
        startForegroundPoll()
        if (phase == Phase.READY) kickLinkRetries()
        // 清理队列只要还非空就继续补（断网时这里失败也无所谓，队列还在）
        if (phase == Phase.READY && lastSyncAt > 0L) {
            graph?.let { g ->
                if (cleanQueue.ids().isNotEmpty()) kickCleanWorker(g)
                if (sortQueue.size() > 0) kickSortWorker(g, showResult = false)
            }
        }
        maybeApplyShare()
        flushPendingDownloadUi()
    }

    override fun onStart() {
        super.onStart()
        AppForeground.isForeground = true
        clipboardCheckedThisForeground = false
        // 冷启动和从后台回来都检查一次；刚切出去又马上切回来（<1.2s）不读，
        // 避免窗口一失焦就触发 Android 系统的「已读取剪贴板」提示。
        if (System.currentTimeMillis() - lastStopAt >= 1200L) {
            scope.launch {
                delay(350)
                maybeCheckClipboard()
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // 刚切出去又立刻切回来时不读，避免触发系统的「已读取剪贴板」提示。
        if (hasFocus && System.currentTimeMillis() - lastStopAt >= 1200L) maybeCheckClipboard()
    }

    override fun onStop() {
        lastStopAt = System.currentTimeMillis()
        AppForeground.isForeground = false
        pollJob?.cancel()
        pollJob = null
        super.onStop()
        // 退到后台/被系统收走前一定收键盘、清焦点：Compose 的输入框状态不能跨进程/任务恢复，
        // 否则再进来光标还会在闪（用户报的就是这个）。
        hideIme()
        window.decorView.clearFocus()
        // 草稿最后一笔立刻落盘：防抖窗口里被系统杀掉也不会丢
        persistDraftNow()
    }

    /**
     * 网络一恢复就静默补一次：断网/DNS 抖动结束、Wi‑Fi 与流量切换完成时，
     * 不需要用户自己去下拉。只在列表页、数据已过期时做，失败仍然静默。
     */
    private fun watchNetwork() {
        if (netWatch != null) return
        runCatching {
            val cm = getSystemService(ConnectivityManager::class.java) ?: return
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val now = System.currentTimeMillis()
                    if (now - lastNetRetryAt < 5_000L) return
                    lastNetRetryAt = now
                    runOnUiThread {
                        // 网络一恢复就把正在退避的附件下载叫醒，不用等 30 秒退避
                        DownloadCenter.kickRetries()
                        if (phase != Phase.READY) return@runOnUiThread
                        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                            // 断网恢复：上一轮临时失败的链接重新给一轮
                            resetTransientLinkRetries()
                            kickLinkRetries()
                        }
                        if (System.currentTimeMillis() - lastSyncAt < autoRefreshTtlMs) return@runOnUiThread
                        autoRefresh()
                    }
                }
            }
            cm.registerDefaultNetworkCallback(cb)
            netWatch = cb
        }
    }

    /**
     * 进入 App 时看一次剪贴板：只认「以链接为主体」的文本。
     * 不监听剪贴板、不后台读；每次前台只查一次，同一链接只提示一次。
     */
    private fun maybeCheckClipboard() {
        if (!clipboardLinkPrompt || clipboardCheckedThisForeground) return
        if (phase != Phase.READY) return
        // 正在编辑/回收站/设置里时不打扰，回到首页后的下一次前台再检查。
        if (editor != null || trashOpen || settingsOpen) return

        val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE)
            as? android.content.ClipboardManager ?: return
        val clip = runCatching { cm.primaryClip }.getOrNull() ?: return
        if (clip.itemCount == 0) return
        clipboardCheckedThisForeground = true
        val raw = runCatching {
            (0 until clip.itemCount)
                .joinToString("\n") { clip.getItemAt(it).coerceToText(this)?.toString().orEmpty() }
        }.getOrDefault("")
        val hit = ClipboardLink.detect(raw) ?: return
        val url = hit.url
        val hash = ClipboardLink.hash(url)

        // 已经建过卡 / 已经在待办里：永久记住，不再弹。
        if (prefs.getString(ClipboardLink.PREF_LAST_HASH, "").orEmpty() == hash) return
        // 本次运行里已经提示过又被忽略的：先不重复打扰，下次启动还能再提醒。
        if (hash in clipboardDismissed) return
        if (notes.any { n -> n.link?.url == url || n.links.any { it.url == url } || n.text.contains(url) }) {
            prefs.edit().putString(ClipboardLink.PREF_LAST_HASH, hash).apply()
            return
        }

        clipboardLinkHash = hash
        clipboardLinkTitle = hit.title
        clipboardLinkAuthor = hit.author
        clipboardLink = url
        clipboardLinkToken++
    }

    /** 底部提示条点「存成待办」：先本地乐观插卡，再后台建云端；解析只补标题，不挡卡片。 */
    private fun createLinkFromClipboard(url: String) {
        clipboardLink = null
        // 用户真正点了「存成待办」：这条链接以后不再提醒（失败也放回输入框了）。
        if (clipboardLinkHash.isNotBlank()) {
            prefs.edit().putString(ClipboardLink.PREF_LAST_HASH, clipboardLinkHash).apply()
        }
        clipboardLinkHash = ""
        val clean = LinkPreview.cleanUrl(url)
        // 分享文案里已经拆出来的标题/作者：先带上，别等网络解析（抖音接口拿不到）。
        val title = clipboardLinkTitle
        val author = clipboardLinkAuthor
        clipboardLinkTitle = ""
        clipboardLinkAuthor = ""
        val now = System.currentTimeMillis()
        val localId = "local-$now"
        val local = Note(
            id = localId,
            itemId = localId,
            name = "",
            text = "",
            display = "",
            status = 0,
            pinned = false,
            created = now,
            updated = now,
            sort = now,
            color = "",
            eTag = "",
            rawJson = "",
            link = LinkInfo(url = clean, title = title, author = author)
        )
        // 乐观更新：卡片先出现在待办区，并主动滚到可见位置。
        // 云端 createLink 的 1~4 秒网络往返只影响「换真身」，不影响用户先看到卡。
        pendingLinkCreateId = localId
        // 正在跑的后台刷新会按服务器 id 剪掉本地临时卡，先掐掉；
        // 等真身回来，下一次正常刷新再和云端收敛。
        loadJob?.cancel()
        loadJob = null
        refreshing = false
        notes = (notes + local).sortedWith(noteOrder)
        newNoteSignal = localId to System.nanoTime()

        scope.launch {
            try {
                // 冷启动时可能缓存列表已经铺好、但 graph/folderId 还没建；这里补上，
                // 保证点「存成待办」一定是直接建，不退化成让用户再编辑。
                val g = graph ?: GraphClient(
                    tokenProvider = { oauth.accessToken() },
                    forceRefresh = { oauth.forceRefresh() }
                ).also { graph = it }
                val ids = getSharedPreferences("suiji_ids", MODE_PRIVATE)
                val fid = folderId
                    ?: withContext(Dispatchers.IO) {
                        ids.getString("notes", null) ?: NotesRepo.resolveFolderId(g).also {
                            ids.edit().putString("notes", it).apply()
                        }
                    }.also { folderId = it }
                val saved = withContext(Dispatchers.IO) {
                    NotesRepo.createLink(g, fid, "", LinkInfo(url = clean, title = title, author = author), noteCache())
                }
                notes = (notes.filterNot { it.itemId == localId || it.itemId == saved.itemId } + saved)
                    .sortedWith(noteOrder)
                trashOpen = false
                viewer = null
                showUndo("已存进待办") { trash(saved) }
                applyPendingStatus(localId, saved)
                resolveLinkAsync(saved, fresh = true)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                pendingStatus.remove(localId)
                notes = notes.filterNot { it.itemId == localId }
                composerPrefill = url
                composerPrefillToken = System.nanoTime()
                showTip("这条链接没存上，已放进输入框")
            } finally {
                if (pendingLinkCreateId == localId) pendingLinkCreateId = null
            }
        }
    }

    private suspend fun bootstrap() {
        // 登录票只读本地：refresh_token 在不在。不要在启动路径上用 accessToken() 换票——
        // 隔久了 access_token 过期，这一步会走网络（超时 20~30 秒），BootView 那个大转圈就是它。
        if (!oauth.isSignedIn()) {
            phase = Phase.LOGIN
            return
        }
        email = oauth.email()
        // 优先级名字也先铺缓存那份（否则首屏筛选条要等一轮网络才出现）
        withContext(Dispatchers.IO) {
            getSharedPreferences("suiji_labels", MODE_PRIVATE).getString("json", null)
        }?.let { json -> NotesRepo.parseLabels(json)?.let { labels = it } }
        // 先把上次缓存的笔记铺出来（毫秒级），网络同步在后台接着跑；离线也能看。
        // 但不能无脑铺：缓存里可能有服务器上已经删掉的旧笔记（墓碑/外部写入留下的），
        // 冷启动会先闪出来，刷新才消失。这里按「上次成功同步的服务器 id 集合」过滤，
        // 并把不在集合里的缓存文件直接删掉。
        // 0.9.152 起升级后第一次打开同样先铺缓存：以前特判 `upgraded` 不铺，结果每次
        // 装新版后打开都是几秒空骨架屏（用户 12-17 反馈「数据不是都在吗，为什么是空的」）。
        // 0.9.151 的读取兜底（24 并发→降 6 并发→旧缓存顶上+按服务端 id 裁剪）已经让
        // 显示旧内容很安全：别处删掉的笔记最多闪几秒，网络回包后自然被裁掉。
        val idsPrefs = getSharedPreferences("suiji_ids", MODE_PRIVATE)
        idsPrefs.edit().putInt("cache_ver", BuildConfig.VERSION_CODE).apply()
        val knownIds = idsPrefs.getStringSet("cache_ids", null)
        val cached = withContext(Dispatchers.IO) {
            val all = runCatching { NotesRepo.loadFromCache(noteCache()) }.getOrNull().orEmpty()
            if (knownIds.isNullOrEmpty()) {
                all
            } else {
                val dir = noteCache()
                all.filter { it.itemId !in knownIds }.forEach { n ->
                    java.io.File(dir, "${n.itemId}.json").delete()
                    java.io.File(dir, "${n.itemId}.etag").delete()
                }
                all.filter { it.itemId in knownIds }
            }
        }
        cached.filter { it.status < 2 }.takeIf { it.isNotEmpty() }?.let { notes = hidePendingClean(it) }
        trashNotes = withPendingTrash(cached.filter { it.status >= 2 }.sortedWith(trashOrder))
        phase = Phase.READY
        refresh(clearBanner = false)
        // 残片清理不挡首屏；0 字节的 .part 没有续传价值，有内容的保留。
        // 清理完再把上次没下完的队列接上（先清再续，避免把刚落盘的 0 字节残片删掉）。
        scope.launch {
            withContext(Dispatchers.IO) { cleanPartialDownloads() }
            DownloadCenter.resumePending(this@MainActivity)
        }
    }

    private fun login() {
        banner = null
        try {
            startActivity(Intent(Intent.ACTION_VIEW, oauth.begin()))
        } catch (t: Throwable) {
            banner = "打不开浏览器：${t.message}"
        }
    }

    /** 下拉刷新（或中途接手的后台刷新）收尾：统一在标题栏显示这一轮的回执。 */
    private fun finishLoadFeedback() {
        if (!loadFeedback) return
        loadFeedback = false
        if (phase != Phase.READY) return
        val after = notes.size + trashNotes.size
        val failed = loadFailed
        showRefreshNotice(
            when {
                failed -> "刷新失败 · 下拉重试"
                after != loadBeforeCount -> "已刷新 · 共 $after 条"
                else -> "已是最新 · 共 $after 条"
            },
            error = failed
        )
    }

    /**
     * 刷新列表。互斥：上一次还没回来就直接忽略；
     * 但用户下拉触发时，即使已有后台/自动刷新在跑，也要把标题栏「刷新中」和结束回执接上，不能静默吞掉。
     */
    private fun refresh(clearBanner: Boolean = true, feedback: Boolean = false, silent: Boolean = false) {
        if (pendingLinkCreateId != null) {
            if (feedback) showRefreshNotice("正在保存，稍后再试")
            return
        }
        val active = loadJob
        if (active?.isActive == true) {
            if (!feedback) return
            // 复用在飞的那一轮，标题栏先亮三点呼吸，结束后补一次回执
            loadFeedback = true
            loadBeforeCount = notes.size + trashNotes.size
            clearRefreshNotice()
            refreshing = true
            scope.launch {
                runCatching { active.join() }
                refreshing = false
                finishLoadFeedback()
            }
            return
        }
        loadFailed = false
        if (feedback) {
            loadFeedback = true
            loadBeforeCount = notes.size + trashNotes.size
            clearRefreshNotice()
            refreshing = true
        }
        loadJob = scope.launch {
            if (clearBanner) banner = null
            refreshing = true
            busy = true
            var failed = false
            try {
                doRefresh(live = !feedback, manualLink = feedback)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                failed = true
                loadFailed = true
                // 下拉刷新的失败结果放标题栏，不再在输入框下面多挂一条 banner。
                // 自动刷新失败静默；登录失效必须报，否则卡在空列表。
                if (t is AuthExpiredException) report(t, toBanner = !feedback)
                else if (!silent) report(t, toBanner = !feedback)
            } finally {
                refreshing = false
                busy = false
                finishLoadFeedback()
                // 首屏/后台刷新失败：6 秒后静默再补一次（DNS 抖动通常这时已恢复），
                // 不重复弹错误；仍失败就等网络回调或用户下拉。
                if (failed && !feedback) {
                    scope.launch {
                        delay(6_000)
                        if (phase == Phase.READY && !refreshing && !busy && !uploading &&
                            loadJob?.isActive != true
                        ) autoRefresh()
                    }
                }
                // graph / 目录 id 这时才齐；分享进来的文件要等到这里才落地
                maybeApplyShare()
            }
        }
    }

    /**
     * 回前台自动刷新：后台待满 30 秒就静默拉一次，避免切进切出反复请求。
     * 冷启动 lastStopAt=0，由 bootstrap 刷；这里只处理「进程还在、从后台回来」。
     * 编辑/设置/回收站/图片预览/批量/排序时不打断；失败静默（登录失效除外）。
     */
    private fun maybeAutoRefresh() {
        if (phase != Phase.READY) return
        if (loadJob?.isActive == true) return
        if (editor != null || settingsOpen || trashOpen || viewer != null || batchMode || sortMode) return
        val stoppedAt = lastStopAt
        if (stoppedAt <= 0L) return
        if (System.currentTimeMillis() - stoppedAt < autoRefreshTtlMs) return
        autoRefresh()
    }

    /**
     * 静默自动刷新：不置 refreshing/busy，不转圈、不弹提示、不显示同步进度。
     * 只在列表页、没有编辑/设置/回收站/看图/批量/排序、没有上传/保存时跑；
     * 失败也静默（登录失效例外），用户下拉时才需要看到失败。
     */
    private fun autoRefresh() {
        if (phase != Phase.READY) return
        if (pendingLinkCreateId != null) return
        if (loadJob?.isActive == true) return
        if (editor != null || settingsOpen || trashOpen || viewer != null || batchMode || sortMode) return
        if (uploading || busy) return
        loadFailed = false
        loadJob = scope.launch {
            try {
                doRefresh(live = false)
                // 之前那条「连不上 OneDrive」如果还挂着，现在通了就撤掉，不用用户点关闭。
                if (!bannerIsCrash && banner?.contains("OneDrive") == true) banner = null
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                loadFailed = true
                if (t is AuthExpiredException) report(t, toBanner = true)
            }
        }
    }

    /** 从编辑页回到列表：距上次同步超过 30 秒就静默补一次。 */
    private fun refreshAfterEditor() {
        if (System.currentTimeMillis() - lastSyncAt < autoRefreshTtlMs) return
        autoRefresh()
    }

    private suspend fun doRefresh(live: Boolean, manualLink: Boolean = false) {
        var healed = false
        var netRetried = false
        var dnsTries = 0
        while (true) {
            try {
                loadOnce(live, manualLink)
                repairDuplicateAtts()
                return
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                // 目录 id 过期（被删/重建）→ 清缓存自愈一次，再重来
                val notFound = t is ApiException && t.code == 404
                if (notFound && !healed && !folderIdReloaded) {
                    healed = true
                    folderIdReloaded = true
                    getSharedPreferences("suiji_ids", MODE_PRIVATE).edit().clear().apply()
                    folderId = null
                    blobsId = null
                    deletedId = null
                    continue
                }
                // DNS 抖动最常见（Wi‑Fi/流量切换、刚回前台、路由器 DNS 抽风）：
                // 多试几次再报错，别让用户刚打开就看到红色的「域名解析失败」。
                if (isDnsFailure(t) && dnsTries < 3) {
                    dnsTries++
                    delay(900L * dnsTries)
                    continue
                }
                // 其它网络抖动（超时/连不上/断连）：静默再试一次
                if (!netRetried && isTransientNet(t)) {
                    netRetried = true
                    delay(800)
                    continue
                }
                throw t
            }
        }
    }

    private fun isDnsFailure(t: Throwable): Boolean {
        if (t is java.net.UnknownHostException) return true
        val m = (t.message ?: "").lowercase()
        return m.contains("unable to resolve host") || m.contains("no address associated")
    }

    /** 值得自动重试一次的临时性故障：超时、连不上、断连、限流、5xx。 */
    private fun isTransientNet(t: Throwable): Boolean {
        if (t is ApiException) return t.code == 429 || t.code in 500..599
        if (t is AuthExpiredException || t is ConflictException) return false
        val m = (t.message ?: "").lowercase()
        return t is java.io.IOException ||
            m.contains("timeout") || m.contains("timed out") ||
            m.contains("unable to resolve host") || m.contains("failed to connect") ||
            m.contains("connection reset") || m.contains("econnreset") ||
            m.contains("broken pipe") || m.contains("stream reset")
    }

    private suspend fun loadOnce(live: Boolean, manualLink: Boolean = false) {
        val g = graph ?: GraphClient(
            tokenProvider = { oauth.accessToken() },
            forceRefresh = { oauth.forceRefresh() }
        ).also { graph = it }

        val ids = getSharedPreferences("suiji_ids", MODE_PRIVATE)
        val fid = withContext(Dispatchers.IO) {
            folderId ?: ids.getString("notes", null)
                ?: NotesRepo.resolveFolderId(g).also { ids.edit().putString("notes", it).apply() }
        }
        folderId = fid
        // 优先级名字（随记/labels.json，和桌面端是同一份文件）：拉列表时顺手更新一次
        withContext(Dispatchers.IO) { runCatching { NotesRepo.loadLabels(g, fid) }.getOrNull() }?.let { (lb, raw) ->
            if (lb.names != labels.names || lb.order != labels.order) labels = lb
            withContext(Dispatchers.IO) {
                getSharedPreferences("suiji_labels", MODE_PRIVATE).edit()
                    .putString("json", raw).apply()
            }
        }
        if (blobsId == null) {
            blobsId = withContext(Dispatchers.IO) {
                ids.getString("blobs", null)
                    ?: runCatching { NotesRepo.resolveBlobsFolderId(g) }.getOrNull()
                        ?.also { ids.edit().putString("blobs", it).apply() }
            }
        }
        // 下拉刷新（live=false）不把半成品列表推给界面：卡片保持原样，等完整结果回来一次替换，
        // 不再出现「列表先缩水、再一条条长回来」的全量刷新感，也不显示首屏同步进度条。
        if (!live) {
            syncLoaded = 0
            syncTotal = 0
        }
        val result = NotesRepo.load(g, fid, noteCache(), notes + trashNotes) { partial, loaded, total ->
            if (live) {
                // 首屏/收件箱首次加载才边到边显示
                val fresh = partial.filter { it.status < 2 }
                notes = applyQueuedSorts(hidePendingClean(applyLocalEdits(withPendingNew(fresh))))
                trashNotes = withPendingTrash(partial.filter { it.status >= 2 }.sortedWith(trashOrder))
                syncLoaded = loaded
                syncTotal = total
            }
        }
        val freshAll = result.notes.filter { it.status < 2 }
        notes = applyQueuedSorts(hidePendingClean(applyLocalEdits(withPendingNew(freshAll))))
        trashNotes = withPendingTrash(result.notes.filter { it.status >= 2 }.sortedWith(trashOrder))
        backfillLinkTitles(manual = manualLink)
        // 记下这次服务器真实返回的 id 集合：下次冷启动只铺这些缓存，
        // 服务器上已经删掉、但缓存文件还在的旧笔记不会再闪出来。
        getSharedPreferences("suiji_ids", MODE_PRIVATE).edit()
            .putStringSet("cache_ids", result.notes.map { it.itemId }.toSet()).apply()
        lastSyncAt = System.currentTimeMillis()
        // 未完成的小附件（<10MB）自动下到本地；已完成的一律不下，点下载才下
        autoDownloadSmall(notes.filter { it.status == 0 })
        syncLoaded = 0
        syncTotal = 0
        // 真失败（两轮网络 + 旧缓存兜底后仍读不到的）才提示：下拉刷新能补齐，不弹吓人的红条。
        // 有旧缓存顶上的（stale）不提示：卡片在，只是可能不是最新，等下次刷新自然更新。
        if (result.failed > 0) {
            val missing = result.failedIds.take(3).joinToString { it.take(8) }
            showTip("有 ${result.failed} 条没同步到，下拉重试（$missing…）")
        }

        if (email.isBlank()) {
            val label = withContext(Dispatchers.IO) {
                // /me 需要 User.Read，我们只申请了 Files.ReadWrite → 403；用 drive owner 兜底
                val me = runCatching { g.me() }.getOrNull()
                val a = me?.optString("mail").orEmpty()
                    .ifBlank { me?.optString("userPrincipalName").orEmpty() }
                if (a.isNotBlank()) a else runCatching {
                    g.driveOwner().optJSONObject("owner")
                        ?.optJSONObject("user")
                        ?.let { u -> u.optString("email").ifBlank { u.optString("displayName") } }
                        .orEmpty()
                }.getOrNull().orEmpty()
            }
            if (label.isNotBlank()) {
                email = label
                withContext(Dispatchers.IO) { oauth.saveEmail(label) }
            }
        }

        // 上次没写完的排序：列表回来了就能补（静默跑，成功了不打扰）
        if (sortQueue.size() > 0) kickSortWorker(g, showResult = false)

        // 上次「清理已完成」没走完：界面已经按队列藏好，这里接着清（幂等，成功的会自己出队）
        val pendingClean = cleanQueue.ids().size
        if (pendingClean > 0) {
            if (!cleanResumeNotified) {
                cleanResumeNotified = true
                showTip("上次清理还没走完，正在补完 $pendingClean 条")
            }
            kickCleanWorker(g)
        }
    }

    /**
     * 顶部输入框的「＋」：一步建好。
     * 与桌面端 Enter 新建走同一条路（create 一步写内容，不先建空文件）。
     *
     * 乐观：按下去先本地插一张临时卡，用户立刻看到；云端回来换成真身，失败就摘掉并把文字退回输入框。
     * 以前是等 Graph 往返（1 秒左右）才插列表 —— 慢网下像按了没反应。
     */
    private fun quickCreate(text: String) {
        val g = graph ?: run { banner = "还在连接，稍等一下再试。"; return }
        val fid = folderId ?: run { banner = "还在同步中，等列表出来再建这条。"; return }
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return

        // 输入框里粘的是「分享文案 + 链接」时，和桌面端一样当场拆成链接卡：
        // 标题/作者从分享文案里取，正文不保留平台导购文案；普通文字里夹链接则保留用户正文。
        val parts = LinkPreview.split(trimmed, fromShare = true)
        val url = parts.url.trim()
        val isLink = url.startsWith("http://", ignoreCase = true) ||
            url.startsWith("https://", ignoreCase = true)
        val hit = if (isLink) ClipboardLink.detect(trimmed) else null
        val isShare = hit != null && (hit.title.isNotBlank() || hit.author.isNotBlank())
        val body = when {
            !isLink -> trimmed
            isShare -> ""
            else -> parts.body.trim()
        }
        val link = if (isLink) {
            LinkInfo(
                url = LinkPreview.cleanUrl(url),
                title = if (isShare) hit?.title.orEmpty() else "",
                author = if (isShare) hit?.author.orEmpty() else ""
            )
        } else null

        val now = System.currentTimeMillis()
        val localId = "local-" + now
        val local = Note(
            id = localId,
            itemId = localId,
            name = "",
            text = body,
            display = "",
            status = 0,
            pinned = false,
            created = now,
            updated = now,
            sort = now,
            color = "",
            eTag = "",
            rawJson = "",
            link = link
        )
        notes = (notes + local).sortedWith(noteOrder)
        draftText = ""
        persistDraftNow()

        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    if (link != null) NotesRepo.createLink(g, fid, body, link, noteCache())
                    else NotesRepo.create(g, fid, trimmed, noteCache())
                }
                notes = notes.filterNot { it.itemId == localId } + saved
                notes = notes.sortedWith(noteOrder)
                showUndo(if (link != null) "已存进待办" else "已新建笔记") { trash(saved) }
                applyPendingStatus(localId, saved)
                if (link != null) resolveLinkAsync(saved, fresh = true)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                pendingStatus.remove(localId)
                notes = notes.filterNot { it.itemId == localId }
                // 失败：把文字退回输入框，别让用户白打一遍
                composerPrefill = trimmed
                composerPrefillFocus = true
                composerPrefillToken = System.nanoTime()
                draftText = trimmed
                persistDraftNow()
                report(t)
            }
        }
    }

    private fun saveEditor(text: String, linkUrls: List<String>? = null) {
        val g = graph ?: return
        val fid = folderId
        if (fid == null) {
            banner = "还在同步中，等列表出来再保存这条。"
            return
        }
        val st = editor ?: return
        var trimmed = text.trim()
        val oldText = st.note?.text.orEmpty()
        val oldUrls = st.note?.links?.map { it.url } ?: listOfNotNull(st.note?.link?.url)
        // linkUrls != null = 用户动了编辑页里的链接行（整份以用户为准）；
        // null = 没动链接行，只审视「正文这次新加的那一段」是否以链接为主体（2860 规则）。
        var finalUrls: List<String> = linkUrls ?: oldUrls
        val auto = if (linkUrls == null) CoreLinks.fromEdit(oldText, trimmed) else null
        if (auto != null) {
            trimmed = auto.first
            for (u in auto.second) if (finalUrls.none { it.equals(u, true) }) finalUrls = finalUrls + u
        }
        val linksChanged = finalUrls.size != oldUrls.size ||
            finalUrls.zip(oldUrls).any { (x, y) -> !x.equals(y, true) }
        val pendingPicks = st.pending
        val removedAtts = st.removed
        if (st.note == null && trimmed.isEmpty() && finalUrls.isEmpty() && pendingPicks.isEmpty()) return

        // 保存前掐掉在飞的加载：否则那份「保存前的云端快照」回来会把刚改好的内容盖回去。
        loadJob?.cancel()
        loadJob = null
        refreshing = false

        scope.launch {
            busy = true
            editor = editor?.copy(status = null)
            try {
                var saved = withContext(Dispatchers.IO) {
                    when {
                        st.note == null && finalUrls.isNotEmpty() ->
                            NotesRepo.createWithLinks(g, fid, trimmed, finalUrls.map { LinkInfo(url = it) }, noteCache())
                        st.note == null -> NotesRepo.create(g, fid, trimmed, noteCache())
                        else -> NotesRepo.update(g, st.note, trimmed, noteCache(),
                            linkUrls = if (linksChanged) finalUrls else null)
                    }
                }
                if (st.note == null) {
                    notes = (notes + saved).sortedWith(noteOrder)
                } else {
                    applyNote(saved)
                }
                var remainingPending = pendingPicks
                var remainingRemoved = removedAtts
                val failures = ArrayList<String>()
                if (pendingPicks.isNotEmpty() || removedAtts.isNotEmpty()) {
                    uploadLock.withLock {
                        uploading = true
                        val b = blobsFolder(g)

                        // 先上新附件：成功后 note.atts 里已有新名字，后面摘旧附件不会撞名。
                        for (p in pendingPicks) {
                            var picked: Picked? = null
                            try {
                                val got = withContext(Dispatchers.IO) { readPicked(p.uri) }
                                picked = got
                                if (b == null) throw GraphException("云端没找到 blobs 附件目录，先到桌面端确认「随记」已同步。")
                                val before = saved
                                saved = withContext(Dispatchers.IO) {
                                    NotesRepo.addAttachment(
                                        g, b, saved,
                                        p.name.ifBlank { got.name },
                                        p.mime.ifBlank { got.mime },
                                        got.file, noteCache(), thumbCache()
                                    )
                                }
                                applyNote(saved)
                                val added = saved.atts.firstOrNull { a -> before.atts.none { it.id == a.id } }
                                if (added != null && got.size <= CACHE_ORIGINAL_MAX) {
                                    // 缓存失败不能算上传失败，否则重试会重复上传同一个附件。
                                    // 流式复制，不整份 readBytes 进内存（多张 12MP 原图会瞬间打满内存）。
                                    withContext(Dispatchers.IO) {
                                        runCatching {
                                            val cf = java.io.File(attDir(saved.id), added.name)
                                            cf.parentFile?.mkdirs()
                                            if (cf.exists()) cf.delete()
                                            got.file.copyTo(cf, overwrite = true)
                                        }
                                    }
                                    attVersion++
                                }
                                remainingPending = remainingPending.filterNot { it.uri == p.uri }
                            } catch (t: Throwable) {
                                if (t is CancellationException) throw t
                                failures.add("「${p.name}」没传上：${t.message ?: t.javaClass.simpleName}")
                            } finally {
                                picked?.file?.delete()
                            }
                        }

                        // 再摘旧附件：仍然只改 json 的 atts/removed，文件留在原处可恢复。
                        for (att in removedAtts) {
                            try {
                                saved = withContext(Dispatchers.IO) {
                                    NotesRepo.removeAttachment(g, b.orEmpty(), saved, att, noteCache(), thumbCache())
                                }
                                applyNote(saved)
                                remainingRemoved = remainingRemoved.filterNot { it.id == att.id }
                            } catch (t: Throwable) {
                                if (t is CancellationException) throw t
                                failures.add("「${att.name}」没摘下来：${t.message ?: t.javaClass.simpleName}")
                            }
                        }
                    }
                }

                if (editor == null) {
                    // 用户在上传途中退出了：正文/已成功的附件已经落库，这里只补一句提示。
                    if (failures.isEmpty()) showTip("已保存") else showTip("正文已保存；${failures.size} 个附件没处理成功")
                    return@launch
                }

                if (remainingPending.isEmpty() && remainingRemoved.isEmpty()) {
                    hideIme()
                    editor = null
                    showTip(
                        if (pendingPicks.isNotEmpty() || removedAtts.isNotEmpty()) "已保存，附件已更新"
                        else "已保存"
                    )
                    // 新加/改过的链接要解析标题；没改但之前没解析出标题/作者，重新保存也算手动重试
                    val savedLs = saved.links.ifEmpty { listOfNotNull(saved.link) }
                    for (lk in savedLs) {
                        if (lk.title.isBlank() && lk.author.isBlank() &&
                            (linksChanged || savedLs.size == 1)) {
                            resolveLinkAsync(saved, fresh = true, url = lk.url)
                        }
                    }
                } else {
                    editor = editor?.copy(
                        note = saved,
                        pending = remainingPending,
                        removed = remainingRemoved,
                        status = "正文已保存；${failures.size} 个附件没处理成功。失败项还在下面，点保存重试。"
                    )
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                report(t)
                // 冲突不能把整次编辑直接扔掉（用户看到的就是「保存完什么都没变」）：
                // 保留编辑页 + 提示再点一次保存；writeEdit 会用最新 eTag 重试。
                editor = editor?.copy(
                    status = if (t is ConflictException)
                        "云端刚有改动，再点一次保存"
                    else "保存失败：${t.message ?: t.javaClass.simpleName}"
                )
            } finally {
                uploading = false
                busy = false
                // 保存/冲突关闭编辑页后回到列表：静默补一次，能看到别的设备刚改的内容。
                if (editor == null) refreshAfterEditor()
            }
        }
    }

    /* ---------------- 链接标题解析的重试闭环（0.9.150） ----------------
       每条空标题链接卡最多连试 4 次（首试 + 失败后隔 2 秒 / 15 秒 / 2 分钟），
       第 4 次仍失败就停 24 小时，到期自动开新一轮；成功或永久性失败（抖音 / 404 / 无标题）即止。
       状态落盘（LinkRetryStore），进程重启后接着走；下拉刷新、重新保存链接、断网恢复会立即重置。
       每次刷新最多处理 3 条，避免批量打接口。 */
    private val linkRetry by lazy { LinkRetryStore.load(this) }
    private val linkInFlight = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private var linkRetryTick: Job? = null
    private val linkBackfillPerRun = 3

    /** 清掉某条链接的重试状态（成功、用户重新保存、链接换了都走这里）。 */
    private fun clearLinkRetry(id: String) {
        if (linkRetry.remove(id) != null) LinkRetryStore.save(this, linkRetry)
    }

    /** 断网恢复：上一轮是临时失败的条目重新给一轮，永久性失败的（抖音/404/无标题）不动。 */
    private fun resetTransientLinkRetries() {
        var changed = false
        val it = linkRetry.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (!e.value.permanent) {
                it.remove()
                changed = true
            }
        }
        if (changed) LinkRetryStore.save(this, linkRetry)
    }

    /**
     * 处理到期的空标题链接卡。manual=true（下拉刷新）无视等待时间、全部重置；否则只挑到期的。
     * 顺带清掉已删除 / 已换链接 / 已经有标题或作者的旧状态。
     */
    private fun backfillLinkTitles(manual: Boolean = false) {
        // 列表还没加载好时什么都不做：prune 会把还没出现的笔记的退避状态误删
        if (notes.isEmpty()) return
        val now = System.currentTimeMillis()
        // 只有「标题和作者都空」的笔记还需要补；local- 临时卡等真身回来再说
        val live = HashMap<String, String?>()
        notes.forEach { n ->
            val lk = n.link
            if (lk != null && lk.title.isBlank() && lk.author.isBlank() &&
                !n.itemId.startsWith("local-")) {
                live[n.itemId] = lk.url
            }
        }
        LinkRetryStore.prune(this, linkRetry, live)
        if (manual) {
            // 用户明确要补：所有缺标题的链接重新开一轮
            var changed = false
            for (id in live.keys) {
                if (linkRetry.remove(id) != null) changed = true
            }
            if (changed) LinkRetryStore.save(this, linkRetry)
        }
        val due = ArrayList<Pair<Note, Long>>()
        notes.forEach { n ->
            val lk = n.link ?: return@forEach
            if (n.itemId.startsWith("local-")) return@forEach
            if (lk.title.isNotBlank() || lk.author.isNotBlank()) return@forEach
            val info = linkRetry[n.itemId]
            when {
                info == null -> due.add(n to 0L)
                info.url != lk.url -> due.add(n to 0L)
                info.permanent -> Unit
                now >= info.nextAt -> due.add(n to info.nextAt)
            }
        }
        due.sortBy { it.second }
        var started = 0
        for ((n, _) in due) {
            if (started >= linkBackfillPerRun) break
            if (linkInFlight.any { it.startsWith(n.itemId + "|") }) continue
            val cur = linkRetry[n.itemId]
            // 链接换了 / 冷却结束（24 小时）开新一轮：从第 1 次重新计数（只对真正本批启动的条目清）
            val cooldownOver = cur != null && !cur.permanent &&
                cur.tries >= LinkRetryStore.MAX_TRIES && now >= cur.nextAt
            if (cur != null && (cur.url != n.link?.url || cooldownOver)) clearLinkRetry(n.itemId)
            resolveLinkAsync(n)
            started++
        }
    }

    /** 空闲时到点自动补：只在前台跑，退后台就停，回前台由 onResume 重新接上（不做后台定时）。 */
    private fun scheduleLinkRetryTick() {
        linkRetryTick?.cancel()
        linkRetryTick = null
        val now = System.currentTimeMillis()
        var earliest = Long.MAX_VALUE
        notes.forEach { n ->
            val lk = n.link ?: return@forEach
            if (n.itemId.startsWith("local-")) return@forEach
            if (lk.title.isNotBlank() || lk.author.isNotBlank()) return@forEach
            // 只给「已经试过、正在等退避」的卡挂定时器；从没试过的由刷新时的 backfill 一次补 3 条，
            // 不然升级后几十张旧卡会在这里连锁触发、一次把接口打爆。
            val info = linkRetry[n.itemId] ?: return@forEach
            if (info.permanent || info.url != lk.url) return@forEach
            val at = info.nextAt
            if (at < earliest) earliest = at
        }
        if (earliest == Long.MAX_VALUE) return
        linkRetryTick = scope.launch {
            delay((earliest - System.currentTimeMillis()).coerceAtLeast(1L))
            if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) return@launch
            backfillLinkTitles()
        }
    }

    /** 回前台 / 网络恢复 / 刷新完成后的统一入口：先处理到期的，再把下一次到点挂上。 */
    private fun kickLinkRetries() {
        if (phase != Phase.READY) return
        backfillLinkTitles()
        scheduleLinkRetryTick()
    }

    /**
     * 解析一条链接的标题/作者并回填。fresh=true 表示用户刚建/刚改/重新保存的链接：
     * 清掉旧状态从第 1 次算起；fresh=false 走已有状态（失败后按退避记第 N 次）。
     */
    private fun resolveLinkAsync(note: Note, fresh: Boolean = false, url: String = "") {
        val g = graph ?: return
        val lk = note.links.firstOrNull { url.isBlank() || it.url.equals(url, true) } ?: note.link ?: return
        val id = note.itemId
        if (id.startsWith("local-")) return
        if (fresh) clearLinkRetry(id)
        val flightKey = id + "|" + lk.url
        if (!linkInFlight.add(flightKey)) return
        scope.launch {
            var attempt = LinkPreview.Attempt(retryable = true, reason = "cancelled")
            try {
                attempt = withContext(Dispatchers.IO) {
                    runCatching { LinkPreview.resolve(lk.url) }.getOrElse {
                        LinkPreview.Attempt(retryable = true, reason = "err:" + it.javaClass.simpleName)
                    }
                }
                val gotSomething = attempt.title.isNotBlank() || attempt.author.isNotBlank()
                if (gotSomething) {
                    // 用户可能刚改了链接或删了这条：旧 URL 的结果不许盖回去
                    val cur = notes.firstOrNull { it.itemId == id }
                    if (cur == null || (cur.link?.url != lk.url && cur.links.none { it.url.equals(lk.url, true) })) return@launch
                    val saved = withContext(Dispatchers.IO) {
                        NotesRepo.updateLinkMeta(
                            g, note,
                            title = attempt.title.ifBlank { lk.title },
                            author = attempt.author.ifBlank { lk.author },
                            cacheDir = noteCache(),
                            url = lk.url
                        )
                    }
                    notes = notes.map { if (it.itemId == saved.itemId) saved else it }.sortedWith(noteOrder)
                    if (localEdits.containsKey(saved.itemId)) markLocalEdit(saved, 30_000L)
                    editor?.let { st -> if (st.note?.itemId == saved.itemId) editor = st.copy(note = saved) }
                    clearLinkRetry(id)
                } else {
                    recordLinkFail(id, lk, attempt, null)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                // 包括「标题拿到了但写回云端失败」：按临时失败继续重试
                recordLinkFail(id, lk, attempt, t)
            } finally {
                linkInFlight.remove(flightKey)
                scheduleLinkRetryTick()
            }
        }
    }

    /** 记一次失败：算下一次时间、落盘、写 link-fail.log；成功会清掉这条记录。 */
    private fun recordLinkFail(id: String, lk: LinkInfo, attempt: LinkPreview.Attempt, io: Throwable?) {
        val now = System.currentTimeMillis()
        val prev = linkRetry[id]
        val tries = if (prev != null && prev.url == lk.url) prev.tries + 1 else 1
        val retryable = if (io != null) true else attempt.retryable
        val reason = if (io != null) "save:" + io.javaClass.simpleName else attempt.reason.ifBlank { "empty" }
        val info = if (retryable) {
            val n = tries.coerceAtMost(LinkRetryStore.MAX_TRIES)
            LinkRetryStore.Info(lk.url, n, now + LinkRetryStore.delayAfter(n), reason, permanent = false)
        } else {
            LinkRetryStore.Info(lk.url, LinkRetryStore.MAX_TRIES, Long.MAX_VALUE, reason, permanent = true)
        }
        linkRetry[id] = info
        LinkRetryStore.save(this, linkRetry)
        val host = runCatching { android.net.Uri.parse(lk.url).host.orEmpty() }.getOrDefault("")
        WriteLog.linkFail(this, id, host, tries, reason, retryable)
    }

    private fun openExternalLink(url: String) {
        if (url.isBlank()) return
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure { banner = "打不开这个链接：$url" }
    }

    /**
     * 用户刚做的本地改动（乐观更新）：在过期前压过任何刷新结果。
     * 不加这层的话，启动/回前台那次 loadList 一完成就用云端旧数据把「刚置顶的卡」冲回原位 ——
     * 现象就是「跑到第一个 → 回到第二个 → 又回第一个」（用户 2026-12-09 反馈）。
     */
    private val localEdits = java.util.concurrent.ConcurrentHashMap<String, Pair<Note, Long>>()

    /**
     * 跨卡附件移动同一时间只允许一个：一次移动是「先写目标、再删来源」两次网络写，
     * 同时拖两个附件时并发跑会互相覆盖——轻则被刷新盖回去退到原卡，
     * 重则两边都不落，附件直接消失。第二个拖放在上一个完成前会提示稍等。
     */
    private val moveInFlight = java.util.concurrent.atomic.AtomicBoolean(false)

    // 置顶连点合并：desired = 用户最后想要的状态，confirmed = 云端最后确认的状态，busy = 当前正在写的卡
    private val pinDesired = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private val pinConfirmed = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    /** 点击前的 sort：写失败回滚要连排序键一起还原。 */
    private val pinSortBefore = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val pinBusy = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun markLocalEdit(n: Note, ttlMs: Long = 8_000L) {
        localEdits[n.itemId] = n to (System.currentTimeMillis() + ttlMs)
    }

    private fun clearLocalEdit(id: String) {
        localEdits.remove(id)
    }

    /** 把仍在有效期内的本地改动盖回刷新结果上 */
    private fun applyLocalEdits(list: List<Note>): List<Note> {
        if (localEdits.isEmpty()) return list
        val now = System.currentTimeMillis()
        localEdits.entries.removeAll { it.value.second < now }
        if (localEdits.isEmpty()) return list
        return list.map { n -> localEdits[n.itemId]?.first ?: n }.sortedWith(noteOrder)
    }

    /**
     * 分享/乐观新建正在上传的卡片 id：列表刷新回来时如果还是分享前的旧快照，
     * 结果里没有这张卡，就把它补回去，别让卡片闪没（本地临时卡不受服务器 id 集合约束）。
     */
    private val pendingNewIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun withPendingNew(list: List<Note>): List<Note> {
        if (pendingNewIds.isEmpty()) return list
        val have = list.mapTo(HashSet()) { it.itemId }
        val extra = notes.filter { it.itemId in pendingNewIds && it.itemId !in have }
        return if (extra.isEmpty()) list else list + extra
    }

    /** 新一轮刷新回来前先别撤掉保护；等正在跑的那轮刷新结束（它回来时还能把新卡补上）再撤。 */
    private fun releasePendingNew(id: String) {
        val job = loadJob
        if (job == null || !job.isActive) {
            pendingNewIds.remove(id)
            return
        }
        scope.launch {
            runCatching { job.join() }
            pendingNewIds.remove(id)
        }
    }

    private fun togglePin(n: Note) {
        val g = graph ?: return
        // 连点时第二下必须基于「当前界面上的状态」，不能用卡片组合时捕获的旧 Note：
        // 否则两下都算成置顶，界面和云端来回打架，看起来就是卡住/延迟。
        val live = notes.firstOrNull { it.itemId == n.itemId } ?: n
        if (isLocalNote(live)) { showTip("这条还在保存，稍等一下再置顶"); return }
        val want = !live.pinned
        val optimistic = live.copy(
            pinned = want,
            sort = if (want) System.currentTimeMillis() else live.sort
        )
        Diag.mark("置顶 本地 pinned=$want sort=${optimistic.sort}")
        // 网络可能因连点延后，本地改动别被刷新盖回去
        markLocalEdit(optimistic, 30_000L)
        notes = notes.map { if (it.itemId == live.itemId) optimistic else it }.sortedWith(noteOrder)
        editor?.let { st -> if (st.note?.itemId == live.itemId) editor = st.copy(note = optimistic) }
        // 提示立刻出，不等网络；失败时再报错并把状态还原
        showUndo(if (want) "已置顶" else "已取消置顶") {
            restore(optimistic, live.status, live.pinned, sort = live.sort)
        }
        pinDesired[live.itemId] = want
        // 记下点击前的 sort：写失败回滚时要连排序键一起还原，否则卡片虽然取消置顶却还停在区首
        pinSortBefore.putIfAbsent(live.itemId, live.sort)
        if (pinBusy.add(live.itemId)) {
            scope.launch { pinWorker(g, live.itemId) }
        }
    }

    /**
     * 置顶的网络写合并器：同一张卡同一时间只跑一个写入。
     * 连点时界面已经即时翻好；等手指停 200ms，再把「最终想要的值」写一次。
     * 写在飞的过程中又点了，就等这次回包后再写一次——不会为每一下点击各排一次网络。
     */
    private suspend fun pinWorker(g: GraphClient, id: String) {
        try {
            while (true) {
                delay(200)
                val want = pinDesired[id] ?: return
                val cur = notes.firstOrNull { it.itemId == id } ?: return
                try {
                    val saved = withContext(Dispatchers.IO) {
                        NotesRepo.setPinned(g, cur, want, noteCache())
                    }
                    pinConfirmed[id] = saved.pinned
                    if (pinDesired[id] == want) {
                        // 期望没再变：以回包为准收口
                        markLocalEdit(saved, 8_000L)
                        notes = notes.map { if (it.itemId == saved.itemId) saved else it }.sortedWith(noteOrder)
                        editor?.let { st -> if (st.note?.itemId == saved.itemId) editor = st.copy(note = saved) }
                        return
                    }
                    // 期望又变了：回包先不贴界面（否则会闪回旧状态），继续下一轮
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    val fatal = writeFailed("置顶", t, id)
                    // 乐观改动挂在 localEdits 里 30 秒：不清掉，接下来几秒的刷新会把它又盖回来，
                    // 看起来「置顶成功」，云端其实没写
                    clearLocalEdit(id)
                    // 回滚到最近确认过的状态；没有确认过就回到点击前
                    val conf = pinConfirmed[id] ?: !want
                    val sortBefore = pinSortBefore[id]
                    notes.firstOrNull { it.itemId == id }?.let { c ->
                        val back = c.copy(pinned = conf, sort = sortBefore ?: c.sort)
                        notes = notes.map { if (it.itemId == back.itemId) back else it }.sortedWith(noteOrder)
                        editor?.let { st -> if (st.note?.itemId == back.itemId) editor = st.copy(note = back) }
                    }
                    if (!fatal) showTip("置顶没写进云端，已还原")
                    pinDesired.remove(id)
                    return
                }
            }
        } finally {
            pinBusy.remove(id)
            val want = pinDesired[id]
            val conf = pinConfirmed[id]
            if (want != null && want != conf && pinBusy.add(id)) {
                // 收尾这一瞬间又点了：再起一个 worker
                runCatching { scope.launch { pinWorker(g, id) } }
            } else {
                pinDesired.remove(id)
                pinConfirmed.remove(id)
                pinSortBefore.remove(id)
            }
        }
    }

    /**
     * 临时卡（`local-…`）还没换成云端 id 时用户就点了完成：
     * 先记下想要的状态并本地翻好，等创建回包后用真身 id 补写。
     * 不直接写云端 —— `local-` 不是有效 itemId，PUT 必失败，catch 会把卡片放回原处（「滑完又回来」）。
     */
    private val pendingStatus = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private fun isLocalNote(n: Note) = n.itemId.startsWith("local-")

    /** 新建请求回来后，把临时卡期间用户做的状态改动补写到云端。 */
    private fun applyPendingStatus(localId: String, saved: Note) {
        val want = pendingStatus.remove(localId) ?: return
        if (want != saved.status) toggleDone(saved)
    }

    private fun toggleDone(n: Note) {
        val next = if (n.status >= 1) 0 else 1
        val now = System.currentTimeMillis()
        if (isLocalNote(n) || n.atts.any { it.id in UploadBus.pending }) {
            // 临时卡或这张卡有附件正在上传：现在直接写云端，会和正在挂附件的写入并发冲突（412），
            // 而且每传完一张都会用云端旧状态重建卡片、把新状态盖回去（用户看到「设了完成又跳回未完成」）。
            // 先把目标状态记下来，等上传循环统一补写；本地先乐观翻好。
            // 注意：只对「这张卡在传」延迟，别用全局 uploading（会误伤编辑保存期间点别的卡）。
            pendingStatus[n.itemId] = next
            val optimistic = n.copy(status = next, pinned = false, sort = now, updated = now)
            notes = notes.map { if (it.itemId == n.itemId) optimistic else it }.sortedWith(noteOrder)
            Diag.mark("toggleDone 上传中 ${n.itemId.take(12)} -> $next 待补写")
            return
        }
        val g = graph ?: return
        Diag.mark("toggleDone ${n.itemId.take(8)} -> $next")
        // 乐观更新：勾上就先本地改 status（非 0 顺手清置顶，跟 NotesRepo.toggleDone 一致），
        // 列表马上按新分区重排滑过去，不等网络。失败回滚并报错。
        val optimistic = n.copy(
            status = next,
            // 和 NotesRepo.toggleDone 保持一致：不管完成还是撤销完成，都清掉陈旧置顶；
            // 否则旧数据里 completed+pinned 的卡会先跳到置顶区，等云端回包再掉回待办区。
            pinned = false,
            // 排序键一起改：乐观更新这一帧就要把它排到目标区第一条，不等云端回包
            sort = now,
            updated = now
        )
        notes = notes.map { if (it.itemId == n.itemId) optimistic else it }.sortedWith(noteOrder)
        markLocalEdit(optimistic)
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { NotesRepo.toggleDone(g, n, noteCache()) }
                markLocalEdit(saved)
                notes = notes.map { if (it.itemId == saved.itemId) saved else it }.sortedWith(noteOrder)
                editor?.let { st -> if (st.note?.itemId == saved.itemId) editor = st.copy(note = saved) }
                Diag.mark("toggleDone 成功 ${saved.itemId.take(8)} status=${saved.status}")
                showUndo(if (saved.status >= 1) "已标记完成" else "已回到待办") {
                    restore(saved, n.status, n.pinned, sort = n.sort)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                val fatal = writeFailed("完成/撤销", t, n.itemId)
                // 乐观改动还挂在 localEdits 里（8 秒）：不清掉的话，这几秒内任何一次刷新
                // 都会把「没写成功」的状态又盖回界面，看起来像成功了。
                clearLocalEdit(n.itemId)
                if (t is ConflictException) {
                    // 412 时 report 已经会拉一次云端；不要先改本地再刷新，否则卡片先掉回完成区、
                    // 刷新后又回待办区，看起来就是「下去又上来」。
                    report(t)
                } else {
                    // 只回滚这一条：以前恢复整表快照，会把失败期间已经落地的其它改动一起抹掉
                    notes = notes.map { cur ->
                        if (cur.itemId != n.itemId) cur
                        else cur.copy(status = n.status, pinned = n.pinned, sort = n.sort, updated = n.updated)
                    }.sortedWith(noteOrder)
                    if (!fatal) {
                        report(t)
                        showTip("状态没写进云端，已还原")
                    }
                }
            }
        }
    }

    /** 确认后：移入回收站（status 2），本地列表立刻撤掉这条。 */
    private fun trash(n: Note) {
        if (isLocalNote(n)) { showTip("这条还在保存，稍等一下再删除"); return }
        val g = graph ?: return
        deleteTarget = null
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { NotesRepo.moveToTrash(g, n, noteCache()) }
                notes = notes.filter { it.itemId != n.itemId }
                trashNotes = (trashNotes + saved).sortedWith(trashOrder)
                showUndo("已移入回收站") { restore(saved, n.status, n.pinned, reinsert = true) }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                report(t)
            }
        }
    }

    /** 把一条笔记改回指定 status / pinned（撤销用）。 */
    private fun restore(cur: Note, status: Int, pinned: Boolean, reinsert: Boolean = false, sort: Long? = null) {
        val g = graph ?: return
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    NotesRepo.restore(g, cur, status, pinned, sort, cacheDir = noteCache())
                }
                notes = (if (reinsert) notes + saved else notes.map {
                    if (it.itemId == saved.itemId) saved else it
                }).filter { it.status < 2 }.sortedWith(noteOrder)
                trashNotes = trashNotes.filter { it.itemId != saved.itemId }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                report(t)
            }
        }
    }

    /** 改优先级颜色（#RRGGBB，空串=不用颜色）。桌面端读同一字段。 */
    private fun setColor(n: Note, hex: String, silent: Boolean = false) {
        if (isLocalNote(n)) { showTip("这条还在保存，稍等一下再改颜色"); return }
        val g = graph ?: return
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { NotesRepo.setColor(g, n, hex, noteCache()) }
                notes = notes.map { if (it.itemId == saved.itemId) saved else it }.sortedWith(noteOrder)
                trashNotes = trashNotes.map { if (it.itemId == saved.itemId) saved else it }
                editor?.let { st -> if (st.note?.itemId == saved.itemId) editor = st.copy(note = saved) }
                if (!silent) {
                    showUndo(if (hex.isBlank()) "已去掉颜色" else "已设置颜色") {
                        setColor(saved, n.color, silent = true)
                    }
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                report(t)
            }
        }
    }

    /** 从回收站恢复：status 回 0、取消置顶（跟桌面端恢复一致）。 */
    private fun restoreFromTrash(n: Note) {
        val g = graph ?: return
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { NotesRepo.restore(g, n, 0, false, cacheDir = noteCache()) }
                trashNotes = trashNotes.filter { it.itemId != saved.itemId }
                notes = (notes + saved).sortedWith(noteOrder)
                showUndo("已恢复到列表") { trash(saved) }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                report(t)
            }
        }
    }

    /** 回收站里恢复一个附件：从 removed 挪回 atts，文件一直没动，挂回去就能用。 */
    private fun restoreTrashAtt(n: Note, a: Att) {
        val g = graph ?: return
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    NotesRepo.restoreAttachment(g, n, a, noteCache())
                }
                applyNote(saved)
                showTip("已恢复附件 ${a.name}")
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                report(t)
            }
        }
    }

    /** 彻底删除回收站里的附件：这一步才真删云端文件（进 OneDrive 站点回收站）。 */
    private fun purgeTrashAtt(n: Note, a: Att) {
        val g = graph ?: return
        scope.launch {
            busy = true
            try {
                val b = withContext(Dispatchers.IO) { blobsFolder(g) }
                val saved = withContext(Dispatchers.IO) {
                    NotesRepo.purgeAttachment(g, b, n, a, noteCache(), thumbCache())
                }
                applyNote(saved)
                showTip("已彻底删除附件 ${a.name}")
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                report(t)
            } finally {
                busy = false
            }
        }
    }

    /** 同一条笔记的新版本写回三个地方：主列表、回收站、正在开的编辑器。 */
    private fun applyNote(saved: Note) {
        Diag.mark("applyNote ${saved.itemId.take(8)} 命中=${notes.any { it.itemId == saved.itemId }} updated=${saved.updated} atts=${saved.atts.map { it.id.take(4) }}")
        notes = notes.map { if (it.itemId == saved.itemId) saved else it }.sortedWith(noteOrder)
        trashNotes = trashNotes.map { if (it.itemId == saved.itemId) saved else it }.sortedWith(trashOrder)
        editor?.let { st -> if (st.note?.itemId == saved.itemId) editor = st.copy(note = saved) }
    }

    /** 附件管理态：把一条附件拖到另一条待办（桌面端 MoveAttachment 同语义）。 */
    private fun moveAttachment(source: Note, target: Note, att: Att, index: Int = -1): Boolean {
        val g = graph ?: return false
        // 上一笔移动还没写完：拒绝这次拖放，避免两次「先写目标、再删来源」互相覆盖。
        if (!moveInFlight.compareAndSet(false, true)) {
            showTip("上一个附件还在移动，稍等一下再拖")
            return false
        }
        // 附件的主键口径必须和界面完全一致（id 为空的老附件用 stored 兜底）：
        // 只按 id 比，遇到没有 id 的老附件会「目标判重判不到、来源过滤删不掉」，
        // 表现就是松手后旧卡还留着同一份，等网络回包（1~2 秒）才消失。
        fun keyOf(a: Att): String = a.id.ifBlank { a.stored }
        val attKey = keyOf(att)
        if (target.atts.any { keyOf(it) == attKey || it.name == att.name }) {
            showTip("目标待办已有同名附件，先改名再移")
            moveInFlight.set(false)
            return false
        }
        val now = System.currentTimeMillis()
        val optSource = source.copy(atts = source.atts.filterNot { keyOf(it) == attKey }, updated = now)
        val noText = optSource.text.isBlank() && optSource.display.isBlank() &&
            optSource.link?.url.isNullOrBlank()
        val sourceEmptied = noText && optSource.atts.isEmpty() && optSource.status != 2
        if (sourceEmptied) {
            // 和桌面端 PruneIfEmpty 一样：空卡立刻从列表消失；还有回收站附件就先挂到回收站
            notes = notes.filterNot { it.itemId == source.itemId }
            if (optSource.removed.isNotEmpty()) {
                trashNotes = (trashNotes + optSource.copy(status = 2, pinned = false)).sortedWith(trashOrder)
            }
        } else {
            markLocalEdit(optSource, 60_000L)
            applyNote(optSource)
        }
        // 目标卡可能已含同 id 附件（UI 还没刷新到最新）：先剔除再加，避免卡片网格出现重复 key。
        // 插到目标卡的第 index 位（-1 = 追加到末尾）
        val baseAtts = target.atts.filterNot { keyOf(it) == attKey }
        val at = if (index in 0..baseAtts.size) index else baseAtts.size
        val optTarget = target.copy(
            atts = baseAtts.toMutableList().apply { add(at, att) },
            updated = now
        )
        markLocalEdit(optTarget, 60_000L)
        applyNote(optTarget)
        scope.launch {
            busy = true
            try {
                    val folder = deletedFolderId(g)
                    val res = withContext(Dispatchers.IO) {
                        NotesRepo.moveAttachment(g, source, target, att, folder, noteCache(), index = index)
                    }
                    markLocalEdit(res.target)
                    applyNote(res.target)
                    val src = res.source
                    if (src == null) {
                        notes = notes.filterNot { it.itemId == source.itemId }
                        trashNotes = trashNotes.filterNot { it.itemId == source.itemId }
                    } else if (src.status == 2) {
                        notes = notes.filterNot { it.itemId == src.itemId }
                        trashNotes = (trashNotes.filterNot { it.itemId == src.itemId } + src).sortedWith(trashOrder)
                    } else {
                        markLocalEdit(src)
                        applyNote(src)
                    }
                    // 乐观更新已经即时反映在界面上；成功不再弹提示，只在失败时提示。
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    // 只回滚这两张卡。以前恢复整表快照，会把期间已经落地的其它移动一起抹掉，
                    // 表现就是「刚拖过去的那条又少了」。
                    applyNote(source)
                    if (notes.none { it.itemId == source.itemId } &&
                        trashNotes.none { it.itemId == source.itemId }
                    ) {
                        notes = (notes + source).sortedWith(noteOrder)
                    }
                    applyNote(target)
                    clearLocalEdit(source.itemId)
                    clearLocalEdit(target.itemId)
                    report(t)
                } finally {
                    busy = false
                    moveInFlight.set(false)
                }
        }
        return true
    }

    /** 卡片内附件重排：乐观更新顺序，网络失败回滚。 */
    private fun reorderAttachments(source: Note, orderedIds: List<String>) {
        // 一律用「当前真实数据」而不是拖动开始那一刻的旧对象。
        // 跨卡移动刚把某条附件从这条待办里移走时，库的 onDragEnd 仍会按旧顺序回调一次重排，
        // 旧对象里还带着那条附件；按旧对象重排会把它重新写回源卡，
        // 表现就是「松手后旧位置又出现，一两秒后等网络回包才消失」。
        // 这里只认当前还挂在这一条里的附件 id，已经移走的一律忽略。
        // 这条已经不在任何列表里（比如最后一条附件刚被拖走、空卡被收掉）就别再写：
        // 拿旧对象去重排只会把已移走的附件又塞回去。
        val live = notes.firstOrNull { it.itemId == source.itemId }
            ?: trashNotes.firstOrNull { it.itemId == source.itemId }
            ?: return
        val liveIds = live.atts.map { it.id }
        val ids = orderedIds.filter { it in liveIds }
        if (ids == liveIds) return
        val g = graph ?: return
        val before = live
        // 按 id 逐个取出（不用 associateBy：重复 id / 空 id 的老附件会丢）
        val rest = live.atts.toMutableList()
        val reordered = ArrayList<Att>(live.atts.size)
        for (id in ids) {
            val at = rest.indexOfFirst { it.id == id }
            if (at >= 0) reordered.add(rest.removeAt(at))
        }
        reordered.addAll(rest)
        val optimistic = live.copy(atts = reordered, updated = System.currentTimeMillis())
        Diag.mark("重排开始 ${live.atts.map { it.name.take(4) }} -> ${ids.map { it.take(4) }}")
        markLocalEdit(optimistic)
        applyNote(optimistic)
        Diag.mark("重排 optimize -> ${optimistic.atts.map { it.name.take(4) }}")
        scope.launch {
            busy = true
            try {
                val saved = withContext(Dispatchers.IO) {
                    NotesRepo.reorderAttachments(g, live, ids, noteCache())
                }
                Diag.mark("重排 saved -> ${saved.atts.map { it.name.take(4) }}")
                markLocalEdit(saved)
                applyNote(saved)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                clearLocalEdit(source.itemId)
                applyNote(before)
                report(t)
            } finally {
                busy = false
            }
        }
    }

    /** 刷新完收敛一遍跨笔记重复附件（移动第二步失败留下的残留）。 */
    private suspend fun repairDuplicateAtts() {
        val g = graph ?: return
        val r = runCatching { NotesRepo.repairDuplicateAtts(g, notes, noteCache()) }.getOrNull() ?: return
        if (r.removed <= 0) return
        r.notes.forEach { markLocalEdit(it); applyNote(it) }
        Diag.mark("重复附件已收敛 ${r.removed} 条")
        showTip("已修正 ${r.removed} 条重复附件")
    }

    /** deleted/ 目录 id：内存 → SharedPreferences → 现查，三级兜底。 */
    private suspend fun deletedFolderId(g: GraphClient): String? = withContext(Dispatchers.IO) {
        deletedId ?: getSharedPreferences("suiji_ids", MODE_PRIVATE)
            .getString("deleted", null)
            ?: runCatching { NotesRepo.resolveDeletedFolderId(g) }.getOrNull()?.also { id ->
                deletedId = id
                getSharedPreferences("suiji_ids", MODE_PRIVATE).edit()
                    .putString("deleted", id).apply()
            }
    }

    /**
     * 彻底删除：DELETE 云端 json，并在 deleted/ 写墓碑。
     * 不可撤销 —— 提示条不给「撤销」按钮。
     */
    private fun purge(n: Note) {
        val g = graph ?: return
        purgeTarget = null
        scope.launch {
            busy = true
            try {
                val folder = deletedFolderId(g)
                val b = withContext(Dispatchers.IO) { blobsFolder(g) }
                withContext(Dispatchers.IO) { NotesRepo.purge(g, n, folder, noteCache(), b) }
                trashNotes = trashNotes.filter { it.itemId != n.itemId }
                showTip("已彻底删除")
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                report(t)
            } finally {
                busy = false
            }
        }
    }

    /**
     * 清空回收站：逐条走同一个 purge。
     * 一条失败不影响后面的（弱网常态），最后按成功/失败给不同提示，
     * 失败的条目留在回收站里可以重试。
     */
    private fun emptyTrash() {
        val g = graph ?: return
        val targets = trashNotes
        // 回收站里还有一堆「从活着的待办上摘下来的附件」，清空时也要一起清掉
        val attTargets = trashAtts
        emptyConfirm = false
        if (targets.isEmpty() && attTargets.isEmpty()) return
        scope.launch {
            busy = true
            var ok = 0
            var fail = 0
            var authGone = false
            val reasons = HashMap<String, Int>()
            fun markFail(x: Throwable, id: String): Boolean {
                fail++
                val r = why(x)
                reasons[r] = (reasons[r] ?: 0) + 1
                if (writeFailed("清空回收站", x, id)) authGone = true
                return authGone
            }
            try {
                val folder = deletedFolderId(g)
                val b = withContext(Dispatchers.IO) { blobsFolder(g) }
                for (n in targets) {
                    try {
                        withContext(Dispatchers.IO) { NotesRepo.purge(g, n, folder, noteCache(), b) }
                        trashNotes = trashNotes.filter { it.itemId != n.itemId }
                        ok++
                    } catch (t: Throwable) {
                        if (t is CancellationException) throw t
                        if (markFail(t, n.itemId)) break
                    }
                }
                // 附件逐条走：一条失败不影响后面的，最后统一报数
                val gone = HashSet<String>()
                if (!authGone) for (t in attTargets) {
                    val key = "${t.note.itemId}/${t.att.name}"
                    if (!gone.add(key)) continue
                    try {
                        val host = (notes + trashNotes).firstOrNull { it.itemId == t.note.itemId } ?: continue
                        val saved = withContext(Dispatchers.IO) {
                            NotesRepo.purgeAttachment(g, b, host, t.att, noteCache(), thumbCache())
                        }
                        applyNote(saved)
                        ok++
                    } catch (x: Throwable) {
                        if (x is CancellationException) throw x
                        if (markFail(x, t.note.itemId)) break
                    }
                }
                if (!authGone) when {
                    fail == 0 -> showTip("回收站已清空（$ok 项）")
                    ok == 0 -> banner = "清空失败：" + (targets.size + attTargets.size) +
                        " 项都没删掉（${topReason(reasons)}），检查网络后重试"
                    else -> banner = "已清 $ok 项，$fail 项没删掉（${topReason(reasons)}），可重试"
                }
            } finally {
                busy = false
            }
        }
    }

    /* ------------------------------ 多选 ------------------------------ */

    private fun enterBatch(n: Note? = null) {
        batchMode = true
        selected = if (n == null) emptySet() else setOf(n.itemId)
    }

    private fun exitBatch() {
        batchMode = false
        selected = emptySet()
    }

    private fun toggleSelect(n: Note) {
        selected = if (n.itemId in selected) selected - n.itemId else selected + n.itemId
    }

    /** 批量改状态：0 待办 / 1 已办。逐条写云端，一条失败不影响其余。 */
    private fun batchStatus(status: Int) {
        val g = graph ?: return
        val targets = notes.filter { it.itemId in selected }
        if (targets.isEmpty()) return
        val op = if (status == 1) "已设为已办" else "已设为待办"
        scope.launch {
            busy = true
            var ok = 0
            var authGone = false
            val reasons = HashMap<String, Int>()
            val failedIds = HashSet<String>()
            try {
                // 批量完成也按「目标区最上面」排：给每条一个递减的排序键，
                // 处理到的那条就压在前一条上面，整批整齐地落在区首，不会散回创建时间里
                val base = System.currentTimeMillis() + targets.size
                for ((idx, n) in targets.withIndex()) {
                    if (authGone) break
                    try {
                        val saved = withContext(Dispatchers.IO) {
                            NotesRepo.setStatus(g, n, status, noteCache(), sort = base - idx)
                        }
                        notes = notes.map { if (it.itemId == saved.itemId) saved else it }
                        ok++
                    } catch (t: Throwable) {
                        if (t is CancellationException) throw t
                        failedIds.add(n.itemId)
                        val r = why(t)
                        reasons[r] = (reasons[r] ?: 0) + 1
                        if (writeFailed("批量改状态", t, n.itemId)) authGone = true
                    }
                }
                notes = notes.sortedWith(noteOrder)
                // 不管停没停都退出多选：停在多选态里又跳去登录页，回来会看到一个空的选中态
                exitBatch()
                if (!authGone) {
                    when {
                        failedIds.isEmpty() -> showTip("$op（$ok 条）")
                        ok == 0 -> banner = "${op}没成功（${topReason(reasons)}），检查网络后重试"
                        else -> banner = "$op $ok 条，${failedIds.size} 条失败（${topReason(reasons)}），可重试"
                    }
                }
            } finally {
                busy = false
            }
        }
    }

    /** 批量改颜色。颜色是同一个值，所以走一条成功一条的写。 */
    private fun batchColor(hex: String) {
        val g = graph ?: return
        val targets = notes.filter { it.itemId in selected }
        if (targets.isEmpty()) return
        scope.launch {
            busy = true
            var ok = 0
            var authGone = false
            val reasons = HashMap<String, Int>()
            val failedIds = HashSet<String>()
            try {
                for (n in targets) {
                    if (authGone) break
                    try {
                        val saved = withContext(Dispatchers.IO) {
                            NotesRepo.setColor(g, n, hex, noteCache())
                        }
                        notes = notes.map { if (it.itemId == saved.itemId) saved else it }
                        ok++
                    } catch (t: Throwable) {
                        if (t is CancellationException) throw t
                        failedIds.add(n.itemId)
                        val r = why(t)
                        reasons[r] = (reasons[r] ?: 0) + 1
                        if (writeFailed("批量改颜色", t, n.itemId)) authGone = true
                    }
                }
                // 不管停没停都退出多选：停在多选态里又跳去登录页，回来会看到一个空的选中态
                exitBatch()
                if (!authGone) {
                    val what = if (hex.isBlank()) "已取消颜色" else "已设置颜色"
                    when {
                        failedIds.isEmpty() -> showTip("$what（$ok 条）")
                        ok == 0 -> banner = "${what}没成功（${topReason(reasons)}），检查网络后重试"
                        else -> banner = "$what $ok 条，${failedIds.size} 条失败（${topReason(reasons)}），可重试"
                    }
                }
            } finally {
                busy = false
            }
        }
    }

    /** 批量删除 = 全部移入回收站（不物理删），可整体撤销。 */
    private fun batchTrash() {
        val g = graph ?: return
        val targets = notes.filter { it.itemId in selected }
        if (targets.isEmpty()) return
        scope.launch {
            busy = true
            var ok = 0
            var authGone = false
            val reasons = HashMap<String, Int>()
            val failedIds = HashSet<String>()
            // 记住每条原来的 status / pinned：撤销要回原样，不能一律当待办
            val moved = ArrayList<Triple<Note, Int, Boolean>>()
            try {
                for (n in targets) {
                    if (authGone) break
                    try {
                        val saved = withContext(Dispatchers.IO) {
                            NotesRepo.moveToTrash(g, n, noteCache())
                        }
                        notes = notes.filter { it.itemId != n.itemId }
                        trashNotes = (trashNotes + saved).sortedWith(trashOrder)
                        moved.add(Triple(saved, n.status, n.pinned))
                        ok++
                    } catch (t: Throwable) {
                        if (t is CancellationException) throw t
                        failedIds.add(n.itemId)
                        val r = why(t)
                        reasons[r] = (reasons[r] ?: 0) + 1
                        if (writeFailed("批量移入回收站", t, n.itemId)) authGone = true
                    }
                }
                // 不管停没停都退出多选：停在多选态里又跳去登录页，回来会看到一个空的选中态
                exitBatch()
                if (!authGone) {
                    if (failedIds.isNotEmpty()) {
                        banner = if (ok == 0) "移入回收站没成功（${topReason(reasons)}），检查网络后重试"
                        else "已移入回收站 $ok 条，${failedIds.size} 条失败（${topReason(reasons)}），可重试"
                    } else showUndo("已移入回收站（$ok 条）") {
                        // 撤销：把这一批都改回原状态并放回列表
                        scope.launch {
                            var lost = 0
                            moved.forEach { (m, st, pin) ->
                                runCatching {
                                    withContext(Dispatchers.IO) {
                                        NotesRepo.restore(g, m, st, pin, cacheDir = noteCache())
                                    }
                                }.onFailure {
                                    lost++
                                    WriteLog.note(this@MainActivity, "撤销移入回收站", m.itemId, it)
                                }
                            }
                            if (phase == Phase.READY) refresh()
                            if (lost > 0) banner = "撤销有 $lost 条没写回云端，刷新后按云端显示"
                        }
                    }
                }
            } finally {
                busy = false
            }
        }
    }

    /**
     * 批量「清理」：把「已完成」里的全部移进回收站（v2852 乐观化）。
     *
     * 以前是串行一条一条 PUT、成功一条才从列表摘一条 —— 90 条要 20~40 秒，
     * 看起来就是「一条一条清」，中途退出还会停在半路，而且没有任何记录。
     * 现在：
     *   ① 先把这批 id 落盘（CleanQueue，commit 同步写），落盘成功才动界面；
     *   ② 界面立刻按「已清理」翻好（主列表移除、回收站先铺乐观条目）；
     *   ③ 后台 6 路并发补写云端，成功一条删一条；
     *   ④ 进程被杀：下次启动按队列把这几条先藏起来、再接着清（幂等）。
     */
    private fun cleanDone() {
        cleanConfirm = false
        val targets = notes.filter { it.status == 1 }
        if (targets.isEmpty()) {
            exitBatch()
            showTip("已完成里没有可清理的")
            return
        }
        val g = graph
        if (g == null) {
            exitBatch()
            showTip("还在连接，稍等一下再试")
            return
        }
        val now = System.currentTimeMillis()
        cleanCancelled.clear()
        cleanWritten.clear()
        // ① 先落盘再改界面：这一步返回后，进程随时被杀都不会「清了一半没记录」
        cleanQueue.add(targets.map { it.itemId }, now)
        targets.forEach { cleanPendingNotes[it.itemId] = it }
        // ② 界面立刻翻好
        val ids = targets.mapTo(HashSet()) { it.itemId }
        notes = notes.filter { it.itemId !in ids }
        trashNotes = (trashNotes + targets.map { it.copy(status = 2, pinned = false, updated = now) })
            .sortedWith(trashOrder)
        exitBatch()
        // ③ 5 秒内可撤销；后台同时开始补写
        showUndo("已清理 ${targets.size} 条") { undoClean(targets) }
        kickCleanWorker(g, showResult = true)
    }

    /** 撤销清理：未写云的从队列撤掉，已写云的改回原状态。 */
    private fun undoClean(targets: List<Note>) {
        val g = graph ?: return
        val ids = targets.mapTo(HashSet()) { it.itemId }
        // 先从队列撤掉：后台还没写的那几条就不会再写了
        cleanCancelled.addAll(ids)
        ids.forEach { cleanQueue.remove(it) }
        // 界面先还原，别等网络
        notes = (notes + targets).sortedWith(noteOrder)
        trashNotes = trashNotes.filter { it.itemId !in ids }
        showTip("正在撤销…")
        scope.launch {
            // 等后台手头那几条收口，避免「撤销完又被写回回收站」
            cleanJob?.join()
            val toRestore = targets.filter { it.itemId in cleanWritten }
            val fails = if (toRestore.isEmpty()) 0 else coroutineScope {
                toRestore.map { t ->
                    async(Dispatchers.IO) {
                        runCatching {
                            NotesRepo.restore(g, t, t.status, t.pinned, t.sort, noteCache())
                        }.isFailure
                    }
                }.awaitAll().count { it }
            }
            cleanCancelled.removeAll(ids)
            if (fails > 0) banner = "有 $fails 条撤销没写回云端，下拉刷新可重试"
            else showTip(if (toRestore.isEmpty()) "已撤销" else "已撤销并写回云端")
            refresh()
        }
    }

    /** 后台执行清理队列：6 路并发；失败留在队列，下次启动/回前台接着来。 */
    private fun kickCleanWorker(g: GraphClient, showResult: Boolean = false) {
        if (cleanJob?.isActive == true) return
        if (cleanQueue.all().isEmpty()) return
        cleanJob = scope.launch {
            var ok = 0
            var fatal = false
            try {
                for (round in 0 until 40) {
                    val batch = cleanQueue.all()
                        .filter { it.id !in cleanCancelled }
                        .take(6)
                    if (batch.isEmpty()) break
                    val jobs = ArrayList<Pair<CleanQueue.Item, Note>>(batch.size)
                    batch.forEach { item ->
                        val n = cleanPendingNotes[item.id] ?: notes.firstOrNull { it.itemId == item.id }
                        if (n == null) {
                            // 服务器已经不返回这条：要么早清掉了、要么在别处删了 —— 队列里不用再留
                            cleanQueue.remove(item.id)
                            cleanPendingNotes.remove(item.id)
                        } else {
                            jobs.add(item to n)
                        }
                    }
                    if (jobs.isEmpty()) continue
                    val results = coroutineScope {
                        jobs.map { (item, n) ->
                            async(Dispatchers.IO) { processClean(g, item.id, n) }
                        }.awaitAll()
                    }
                    var progressed = false
                    results.forEach { r ->
                        if (r.fatal) fatal = true
                        when {
                            r.ok -> {
                                cleanQueue.remove(r.id)
                                cleanPendingNotes.remove(r.id)
                                cleanWritten.add(r.id)
                                // 先摘掉乐观占位：云端可能已经不存在这条（404 当成功），
                                // 那种情况没有 saved，不摘的话回收站里会留一张永远点不开的卡。
                                if (r.id !in cleanCancelled) {
                                    trashNotes = trashNotes.filter { it.itemId != r.id }
                                    r.saved?.let { s ->
                                        trashNotes = (trashNotes + s).sortedWith(trashOrder)
                                    }
                                }
                                ok++
                                progressed = true
                            }
                            r.fatal -> Unit
                            else -> cleanQueue.bump(r.id)
                        }
                    }
                    if (fatal) break
                    if (!progressed) {
                        // 这一轮一条都没成（断网/服务端抖动）：别在后台空转，留队列等下次
                        break
                    }
                }
            } finally {
                cleanJob = null
                val left = cleanQueue.ids().size
                // 撤销条还挂着的时候别用 showTip 顶掉它：那会顺手清掉 pendingUndo，
                // 用户就再也点不到「撤销」了。结果放进 banner，不和 snackbar 抢。
                if (showResult && pendingUndo == null) {
                    if (left == 0 && ok > 0) showTip("已清理 $ok 条到回收站")
                    else if (left > 0) banner = "已清理 $ok 条，$left 条待同步，稍后会自动重试"
                } else if (left > 0) {
                    banner = "还有 $left 条清理没同步，稍后会自动重试"
                }
            }
        }
    }

    private data class CleanRes(val id: String, val ok: Boolean, val fatal: Boolean = false, val saved: Note? = null)

    private suspend fun processClean(g: GraphClient, id: String, n: Note): CleanRes =
        try {
            val saved = withContext(Dispatchers.IO) { NotesRepo.moveToTrash(g, n, noteCache()) }
            CleanRes(id, true, false, saved)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            when {
                // 云端已经不存在这条：目的达成，当成功（幂等）
                t is ApiException && t.code == 404 -> CleanRes(id, true)
                t is AuthExpiredException -> { report(t, toBanner = true); CleanRes(id, false, true) }
                else -> CleanRes(id, false)
            }
        }

    /** 队列里的条目还没真正写进云端，列表里先别显示（否则下拉刷新会「复活」）。 */
    private fun hidePendingClean(list: List<Note>): List<Note> {
        val ids = cleanQueue.ids()
        if (ids.isEmpty()) return list
        val out = ArrayList<Note>(list.size)
        list.forEach { n ->
            if (n.itemId in ids) cleanPendingNotes[n.itemId] = n else out.add(n)
        }
        return out
    }

    /** 回收站同理：还没写完的那几条先按乐观数据挂着，刷新时不至于从回收站消失一下。 */
    private fun withPendingTrash(list: List<Note>): List<Note> {
        val ids = cleanQueue.ids()
        if (ids.isEmpty()) return list
        val extra = cleanPendingNotes.entries
            .filter { it.key in ids }
            .map { it.value.copy(status = 2, pinned = false) }
        if (extra.isEmpty()) return list
        return (list + extra).distinctBy { it.itemId }.sortedWith(trashOrder)
    }

    /* ------------------------------ 拖动排序 ------------------------------ */

    /**
     * 提交拖动结果：只写 `sort`，不碰 `updated`（和桌面端 Store.ApplyOrder 一致）。
     *
     * 桌面端 ApplyOrder 会把整区压成连续整数（now+count+10-i，间隔 1），所以我们不能指望
     * 「两邻居之间有空隙」永远成立。策略是：先试在窗口间隙里均匀插值，缝隙不够就把这一区
     * 整段按 10000 的间距重排 —— 从此这一区又能插很多次。写回只动变化的那几条，
     * 并且并发 6 条（每条是独立的 json，互不影响）。
     */
    private fun applyOrder(ordered: List<Note>) {
        val g = graph ?: return
        if (ordered.isEmpty()) return

        fun zoneOf(n: Note) = when {
            n.status == 1 -> 2
            n.pinned -> 0
            else -> 1
        }

        fun sortOf(n: Note) = if (n.sort > 0L) n.sort else n.created

        val now = System.currentTimeMillis()
        val newByZone = ordered.groupBy { zoneOf(it) }
        val oldByZone = notes.sortedWith(noteOrder).groupBy { zoneOf(it) }
        val changes = LinkedHashMap<String, Long>()

        for ((zone, list) in newByZone) {
            val old = oldByZone[zone] ?: continue
            if (list.size != old.size) continue
            if (list.map { it.itemId } == old.map { it.itemId }) continue

            // 只有一条被移动 → 换位窗口就是「最长相同前缀」到「最长相同后缀」之间
            var pre = 0
            while (pre < list.size && list[pre].itemId == old[pre].itemId) pre++
            var suf = 0
            while (suf < list.size - pre && list[list.size - 1 - suf].itemId == old[old.size - 1 - suf].itemId) suf++
            val end = list.size - suf
            val need = end - pre
            if (need <= 0) continue

            val up = if (pre > 0) sortOf(list[pre - 1]) else null
            val low = if (end < list.size) sortOf(list[end]) else null
            val room = if (up != null && low != null) up - low - 1 else Long.MAX_VALUE

            if (room >= need) {
                val gap = if (up != null && low != null) (up - low) / (need + 1) else 1L
                for (i in 0 until need) {
                    val v = when {
                        up != null && low != null -> low + (need - i) * gap
                        up != null -> up - (i + 1)
                        low != null -> low + (need - i)
                        else -> now + (need - i) * 1000L
                    }
                    changes[list[pre + i].itemId] = v
                }
            } else {
                val base = maxOf(now, sortOf(list[0]) + need * 10_000L)
                for (i in list.indices) changes[list[i].itemId] = base - i * 10_000L
            }
        }

        if (changes.isEmpty()) return

        // 先本地更新，界面立刻是新顺序；写云端在后台跑
        val touched = notes.map { n ->
            val v = changes[n.itemId] ?: return@map n
            n.copy(sort = v)
        }
        notes = touched.sortedWith(noteOrder)

        // 先落盘再写：排序没有回滚，写不上就刷新跳回去，只有队列能把这次拖动的结果留住
        sortQueue.put(changes, now)
        kickSortWorker(g, showResult = true)
    }

    /**
     * 把排序队列写回云端：6 路并发，成功的出队、失败的留队列等下次。
     *
     * showResult 只在用户松手那一刻传 true：失败要当场说清「没写进云端、已排队」；
     * 回前台 / 刷新回包触发的补写静默跑 —— 成了不用说，没成也不用在打开 App 时糊一条红条。
     */
    private fun kickSortWorker(g: GraphClient, showResult: Boolean = false) {
        if (sortJob?.isActive == true) return
        if (sortQueue.size() == 0) return
        sortJob = scope.launch {
            var ok = 0
            var stop = false
            val reasons = HashMap<String, Int>()
            val failed = HashSet<String>()
            try {
                val dropped = sortQueue.prune()
                if (dropped > 0) Diag.mark("排序队列丢弃过期 $dropped 条")
                // 最多两轮：第二轮是给网络抖动的一次机会（底层 writeEdit 自己还会对 429/5xx 退避重试）
                for (round in 0 until 2) {
                    val items = sortQueue.all()
                    if (items.isEmpty() || stop) break
                    if (round > 0) delay(600)
                    for (chunk in items.chunked(6)) {
                        if (stop) break
                        val results = coroutineScope {
                            chunk.map { item ->
                                async(Dispatchers.IO) {
                                    val n = notes.firstOrNull { it.itemId == item.id }
                                        ?: return@async SortWrite(item, null, null)
                                    try {
                                        SortWrite(item, NotesRepo.setSort(g, n, item.sort, noteCache()), null)
                                    } catch (t: Throwable) {
                                        if (t is CancellationException) throw t
                                        SortWrite(item, null, t)
                                    }
                                }
                            }.awaitAll()
                        }
                        for (r in results) {
                            val err = r.err
                            // 列表里暂时没有这条（被删/在回收站）：不算失败，留着等下次刷新再认
                            if (err == null && r.saved == null) continue
                            if (err == null) {
                                // 期间用户又拖了这条：队列里已是新值，removeIfSame 不会误删
                                if (!sortQueue.removeIfSame(r.item.id, r.item.sort)) continue
                                ok++
                                failed.remove(r.item.id)
                                val saved = r.saved!!
                                notes = notes.map { cur ->
                                    when {
                                        cur.itemId != r.item.id -> cur
                                        cur.sort == r.item.sort -> saved
                                        // 又拖过了：只同步 eTag，本地新顺序和它的队列条目都留着
                                        else -> cur.copy(eTag = saved.eTag)
                                    }
                                }.sortedWith(noteOrder)
                            } else {
                                failed.add(r.item.id)
                                val reason = why(err)
                                reasons[reason] = (reasons[reason] ?: 0) + 1
                                if (writeFailed("拖动排序", err, r.item.id)) {
                                    stop = true
                                } else if (err is ApiException && err.code == 404) {
                                    // 云端已经没有这条：再排队也写不上，出队
                                    sortQueue.removeIfSame(r.item.id, r.item.sort)
                                    failed.remove(r.item.id)
                                } else {
                                    sortQueue.bump(r.item.id, r.item.sort)
                                }
                            }
                        }
                    }
                }
            } finally {
                sortJob = null
            }
            val fail = failed.size
            if (fail > 0 && showResult && !stop) {
                val tail = if (sortQueue.size() > 0) "，已排队，联网后自动补写" else ""
                banner = "顺序已保存 $ok 条，$fail 条没写进云端（${topReason(reasons)}）$tail"
            }
        }
    }

    private data class SortWrite(val item: SortQueue.Item, val saved: Note?, val err: Throwable?)

    /**
     * 刷新回来的云端顺序先让位给还没写成功的本地排序。
     *
     * 不做这一步，队列虽然会补写，但每次刷新都会先把卡片弹回云端旧位置、写成功后再跳回来，
     * 用户看到的就是「保存了又没保存」。rawJson 一起改：否则接下来改颜色这类写操作
     * 会把旧 sort 又带回去。
     */
    private fun applyQueuedSorts(list: List<Note>): List<Note> {
        if (sortQueue.size() == 0) return list
        val now = System.currentTimeMillis()
        val live = sortQueue.all()
            .filter { now - it.at <= SortQueue.MAX_AGE }
            .associate { it.id to it.sort }
        if (live.isEmpty()) return list
        var hit = 0
        val out = list.map { n ->
            val v = live[n.itemId] ?: return@map n
            if (v == n.sort) return@map n
            hit++
            n.copy(sort = v, rawJson = withSort(n.rawJson, v))
        }
        if (hit == 0) return out
        Diag.mark("排序队列覆盖本地 $hit 条")
        return out.sortedWith(noteOrder)
    }

    /** 把 rawJson 里的 sort 改成 v；解析失败就原样返回，不因为补一条顺序把整条笔记弄坏。 */
    private fun withSort(raw: String, v: Long): String =
        runCatching { JSONObject(raw).put("sort", v).toString() }.getOrDefault(raw)

    /* ------------------------------ 系统分享进来 ------------------------------ */

    /**
     * 浏览器 / 相册 / 别的 App「分享 → 随记」的入口（ACTION_SEND / SEND_MULTIPLE）。
     *
     * 纯文字（常见于浏览器分享网页）：塞进顶部输入框，用户看一眼再点 ＋；
     * 带链接或文件：先本地乐观插一张临时卡（图片立刻有本地缩略图、文件立刻有类型格），
     * 云端建笔记/复制/上传都在后台跑，不再先建出一条空待办再慢慢长图。
     */
    private fun consumeShareIntent(intent: Intent?) {
        val i = intent ?: return
        val act = i.action ?: return
        if (act != Intent.ACTION_SEND && act != Intent.ACTION_SEND_MULTIPLE) return
        val text = runCatching { i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() }.getOrNull()
            ?.trim().orEmpty()
        // 浏览器有时只给 HTML
        val html = runCatching { i.getStringExtra(Intent.EXTRA_HTML_TEXT) }.getOrNull().orEmpty()
        val body = if (text.isNotBlank()) text else html.trim()
        val uris = shareUrisFrom(i)
        if (body.isBlank() && uris.isEmpty()) {
            showTip("这次分享没带内容")
            return
        }
        // 带 URL 的分享：链接单独成块，链接前的平台文案只当只读标题种子，
        // 不再把「@作者：正文 https://…」整段塞进正文。
        val parts = if (body.isNotBlank()) LinkPreview.split(body, fromShare = true)
                    else LinkPreview.Parts("", "", "")
        val link = if (parts.url.isNotBlank())
            LinkInfo(url = parts.url, title = parts.seed, author = "") else null
        sharedPayload = SharedPayload(
            text = if (link != null) parts.body else body,
            uris = uris,
            link = link
        )
        maybeApplyShare()
    }

    /**
     * 不同分享来源对 EXTRA_STREAM / ClipData 的打包方式不一致：
     * Uri、Uri 数组/列表、字符串路径都接；只认本地文件 scheme（content/file/android.resource），
     * 避免把浏览器 ClipData 里的 http 网址误当附件。
     */
    private fun shareUrisFrom(intent: Intent): List<Uri> {
        val out = ArrayList<Uri>()
        fun add(x: Any?) {
            when (x) {
                null -> {}
                is Uri -> {
                    when (x.scheme?.lowercase()) {
                        "content", "file", "android.resource" -> out.add(x)
                        null -> {
                            val path = x.path.orEmpty()
                            if (path.isNotBlank() && java.io.File(path).isFile) {
                                runCatching { out.add(Uri.fromFile(java.io.File(path))) }
                            }
                        }
                    }
                }
                is String -> {
                    val t = x.trim()
                    if (t.isNotEmpty()) {
                        val u = runCatching { Uri.parse(t) }.getOrNull()
                        if (u != null) {
                            if (u.scheme == null) {
                                val f = java.io.File(t)
                                if (f.isFile) runCatching { out.add(Uri.fromFile(f)) }
                            } else add(u)
                        }
                    }
                }
                is Array<*> -> x.forEach { add(it) }
                is Iterable<*> -> x.forEach { add(it) }
            }
        }
        runCatching { intent.extras?.get(Intent.EXTRA_STREAM) }.getOrNull()?.let { add(it) }
        // EXTRA_STREAM 没给时才读 ClipData：有些浏览器把页面文本也塞进 ClipData，不能当附件收。
        if (out.isEmpty()) {
            runCatching {
                val clip = intent.clipData
                if (clip != null) for (k in 0 until clip.itemCount) add(clip.getItemAt(k).uri)
            }
        }
        return out.filter { it.toString().isNotBlank() }.distinctBy { it.toString() }
    }

    /** 有分享内容、并且已经登录时，才真正落地。 */
    private fun maybeApplyShare() {
        val p = sharedPayload ?: return
        if (phase != Phase.READY) return
        // 纯文字：有链接直接建卡片（乐观卡 + 后台解析），没链接仍放进输入框。
        if (p.uris.isEmpty()) {
            if (p.link != null) {
                sharedPayload = null
                shareLinkOptimistic(p)
            } else {
                sharedPayload = null
                composerPrefill = p.text
                composerPrefillToken = System.nanoTime()
                // 分享过来时用户可能正停在回收站/预览页，先退回首页，否则看不到落进去的文字
                if (editor == null) {
                    trashOpen = false
                    viewer = null
                    showTip("已接收分享，确认内容后点 ＋ 保存")
                } else {
                    // 正在写别的笔记：不打断、不丢草稿，等回到首页自然生效
                    showTip("分享已放进首页输入框，先存下当前这条")
                }
            }
            return
        }
        sharedPayload = null
        shareFilesOptimistic(p)
    }

    /** 冷启动分享不必等首屏 refresh 把 graph 建出来。 */
    private fun ensureGraph(): GraphClient = graph ?: GraphClient(
        tokenProvider = { oauth.accessToken() },
        forceRefresh = { oauth.forceRefresh() }
    ).also { graph = it }

    /** notes 目录 id：优先用上次缓存的 id；没有才现查，同样不等整轮列表同步。 */
    private suspend fun ensureFolderId(g: GraphClient): String {
        folderId?.let { return it }
        val ids = getSharedPreferences("suiji_ids", MODE_PRIVATE)
        ids.getString("notes", null)?.takeIf { it.isNotBlank() }?.let {
            folderId = it
            return it
        }
        val id = withContext(Dispatchers.IO) { NotesRepo.resolveFolderId(g) }
        folderId = id
        ids.edit().putString("notes", id).apply()
        return id
    }

    /** 一条带本地占位附件的分享卡片状态：还没传完的显示本地文件，传完换成云端附件。 */
    private class ShareItem(
        val id: String,
        val uri: Uri,
        val name: String,
        var mime: String,
        var size: Long,
        var pick: DraftPick? = null,
        var uploaded: Att? = null,
        var failed: Boolean = false
    )

    private fun localAttOf(item: ShareItem): Att = Att(
        id = item.id,
        kind = if (item.mime.startsWith("image/")) "image" else "file",
        name = item.name,
        size = item.pick?.size ?: item.size,
        stored = item.pick?.file?.absolutePath.orEmpty()
    )

    private fun localShareNote(
        localId: String,
        now: Long,
        text: String,
        link: LinkInfo?,
        atts: List<Att>,
        rev: Int
    ): Note {
        val summary = atts.joinToString(" · ") { it.name }
        return Note(
            id = localId,
            itemId = localId,
            name = "",
            text = text,
            display = "",
            status = 0,
            pinned = false,
            created = now,
            updated = now,
            sort = now,
            color = "",
            eTag = "local-$now-$rev",
            rawJson = "",
            attSummary = summary,
            imageAtt = atts.firstOrNull { it.isImage }?.name,
            link = link,
            atts = atts
        )
    }

    /** 云端卡 + 还没传完的本地占位格，按原分享顺序合并；失败的直接不显示。 */
    private fun mergedShareNote(base: Note, items: List<ShareItem>): Note {
        val uiAtts = items.mapNotNull { item ->
            item.uploaded ?: if (!item.failed) localAttOf(item) else null
        }
        return base.copy(
            atts = uiAtts,
            attSummary = uiAtts.joinToString(" · ") { it.name },
            imageAtt = uiAtts.firstOrNull { it.isImage }?.name
        )
    }

    /** 用新卡片替换指定 id（本地临时卡换成云端真身时连 localId 一起清掉），保持排序。 */
    private fun publishNote(note: Note, dropId: String? = null) {
        val old = notes.firstOrNull { it.itemId == dropId }
        if (old != null && old.itemId.startsWith("local-") && old.itemId != note.itemId) {
            // 本地临时卡→云端真身：把缩略图位图缓存键从 local-… 迁到云端 itemId，避免整批重新解码
            GlobalThumbCache.migrateNoteAtts(old.itemId, note.itemId, old.atts)
        }
        notes = (notes.filterNot { it.itemId == note.itemId || (dropId != null && it.itemId == dropId) } + note)
            .sortedWith(noteOrder)
    }

    private fun safeShareMeta(uri: Uri): PendingPick =
        runCatching { readPickedMeta(uri) }.getOrElse {
            val raw = uri.lastPathSegment?.substringAfterLast('/').orEmpty().trim()
            val name = raw.ifBlank { "随记-${System.currentTimeMillis()}.bin" }
            PendingPick(uri, name, "application/octet-stream", -1L)
        }

    /** 上传回调在 IO 线程：回主线程更新进度；只写仍属于上传批次的格子，避免收尾后残留。 */
    private fun uploadProgressFor(attId: String): (Long, Long) -> Unit = { done, total ->
        val pct = if (total > 0L) (done.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f) else 0f
        runOnUiThread {
            if (attId in UploadBus.pending) UploadBus.progress[attId] = pct
        }
    }

    /** 多选里可能有两个同名文件（不同目录的 image.jpg）：先各自加序号，本地缩略图和云端附件才对得上。 */
    private fun uniqueShareName(raw: String, used: Set<String>): String {
        val name = raw.trim().ifBlank { "附件" }
        if (name !in used) return name
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 2
        while ("$base ($i)$ext" in used) i++
        return "$base ($i)$ext"
    }

    /** 纯链接分享：先本地乐观卡，再后台建云端链接卡；标题作者照旧后台补。 */
    private fun shareLinkOptimistic(p: SharedPayload) {
        val lk = p.link ?: return
        val now = System.currentTimeMillis()
        val localId = "local-$now"
        val local = localShareNote(localId, now, p.text, lk, emptyList(), 0)
        pendingNewIds.add(localId)
        notes = (notes + local).sortedWith(noteOrder)
        newNoteSignal = localId to System.nanoTime()
        if (editor == null) {
            trashOpen = false
            viewer = null
        }
        scope.launch {
            try {
                val g = ensureGraph()
                val fid = ensureFolderId(g)
                val saved = withContext(Dispatchers.IO) {
                    NotesRepo.createLink(g, fid, p.text, lk, noteCache())
                }
                pendingNewIds.remove(localId)
                pendingNewIds.add(saved.itemId)
                publishNote(saved, dropId = localId)
                markLocalEdit(saved, 30_000L)
                newNoteSignal = saved.itemId to (newNoteSignal?.second ?: System.nanoTime())
                applyPendingStatus(localId, saved)
                showTip("已从分享建好一条链接笔记")
                resolveLinkAsync(saved, fresh = true)
                releasePendingNew(saved.itemId)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                pendingStatus.remove(localId)
                pendingNewIds.remove(localId)
                notes = notes.filterNot { it.itemId == localId }
                val back = p.text.ifBlank { lk.url }
                composerPrefill = back
                composerPrefillFocus = true
                composerPrefillToken = System.nanoTime()
                draftText = back
                persistDraftNow()
                report(t)
            }
        }
    }

    /**
     * 分享带文件：立刻插入带本地占位格的临时卡（图片马上显示本地缩略图、视频/文件显示类型格），
     * 后台上传：云端建笔记与复制文件并行，再逐个传成附件；每传完一个替换一格，不再先出空卡。
     */
    private fun shareFilesOptimistic(p: SharedPayload) {
        scope.launch {
            val metas = withContext(Dispatchers.IO) { p.uris.map { safeShareMeta(it) } }
            if (metas.isEmpty()) {
                if (p.text.isBlank() && p.link == null) showTip("这次分享没带内容")
                return@launch
            }
            val now = System.currentTimeMillis()
            val localId = "local-$now"
            val usedNames = HashSet<String>()
            val items = metas.map { m ->
                val nm = uniqueShareName(m.name, usedNames)
                usedNames.add(nm)
                ShareItem(
                    id = DraftStore.newId(),
                    uri = m.uri,
                    name = nm,
                    mime = m.mime,
                    size = m.size
                )
            }
            var rev = 0
            fun currentLocal(): Note {
                val base = localShareNote(
                    localId, now, p.text, p.link,
                    items.filterNot { it.failed }.map { localAttOf(it) }, rev
                )
                // 上传/复制期间用户可能已经左滑了临时卡：保留当前乐观状态，别被重画打回未完成
                val cur = notes.firstOrNull { it.itemId == localId } ?: return base
                return if (cur.status != base.status || cur.pinned != base.pinned || cur.sort != base.sort) {
                    base.copy(status = cur.status, pinned = cur.pinned, sort = cur.sort, updated = cur.updated)
                } else base
            }
            pendingNewIds.add(localId)
            publishNote(currentLocal())
            newNoteSignal = localId to System.nanoTime()
            if (editor == null) {
                trashOpen = false
                viewer = null
            }

            uploadLock.withLock {
                uploading = true
                val pendingIds = items.map { it.id }.toSet()
                UploadBus.pending = pendingIds
                UploadBus.uploading = null
                UploadBus.progress.clear()
                var ok = 0
                var fail = 0
                var firstErr = ""
                val copied = ArrayList<DraftPick>()
                var cloud: Note? = null
                var wantedStatus: Int? = null
                var statusErrMsg: String? = null
                try {
                    val g = ensureGraph()
                    val createErr = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
                    val createJob = async {
                        try {
                            val fid = ensureFolderId(g)
                            withContext(Dispatchers.IO) {
                                if (p.link != null) NotesRepo.createLink(g, fid, p.text, p.link, noteCache())
                                else NotesRepo.create(g, fid, p.text, noteCache())
                            }
                        } catch (t: Throwable) {
                            if (t is CancellationException) throw t
                            createErr.set(t)
                            null
                        }
                    }

                    fun displayCloud(base: Note): Note {
                        // 上传中用户又点了完成/撤销：键是云端 id（toggleDone 上传中分支写入），
                        // 这里持续读最新目标状态，避免「传回包用旧状态把新状态盖回去」
                        pendingStatus[base.itemId]?.let { wantedStatus = it }
                        pendingStatus.remove(base.itemId)
                        val m = mergedShareNote(base, items)
                        val st = wantedStatus ?: return m
                        return if (m.status == st) m else m.copy(
                            status = st,
                            pinned = false,
                            sort = System.currentTimeMillis(),
                            updated = System.currentTimeMillis()
                        )
                    }

                    // 先快速把文件全部复制完：本地 IO 不做网络，所有格子立刻出缩略图/类型格，
                    // 再统一逐个上传。不能「复制一张就传一张」——上传是慢网络，会把后面的复制堵住，
                    // 导致后面的图一直停在「等待」灰块（0.9.145 的教训，用户截图实测）。云端建笔记并行跑。
                    for (item in items) {
                        if (createErr.get() != null) break
                        val pick = withContext(Dispatchers.IO) {
                            runCatching {
                                val p = DraftStore.copyIn(this@MainActivity, item.id, item.uri, item.name, item.mime)
                                if (p != null) {
                                    val sniffed = sniffMime(p.file, item.mime, item.name)
                                    if (sniffed != item.mime) {
                                        item.mime = sniffed
                                        p.copy(mime = sniffed)
                                    } else p
                                } else null
                            }.getOrNull()
                        }
                        if (pick != null) {
                            item.pick = pick
                            item.size = pick.size
                            copied.add(pick)
                        } else {
                            item.failed = true
                            fail++
                            UploadBus.pending = UploadBus.pending - item.id
                            UploadBus.progress.remove(item.id)
                            if (firstErr.isBlank()) firstErr = "读不到「${item.name}」"
                        }
                        rev++
                        if (cloud == null) {
                            publishNote(currentLocal())
                        } else {
                            val m = displayCloud(cloud!!)
                            publishNote(m)
                            markLocalEdit(m, 600_000L)
                        }
                    }

                    // 云端建好笔记（复制期间已在后台并行），本地临时卡换成云端真身
                    val saved = createJob.await() ?: throw (createErr.get() ?: GraphException("新建笔记失败"))
                    var base = saved
                    cloud = saved
                    wantedStatus = pendingStatus.remove(localId)
                    pendingNewIds.remove(localId)
                    pendingNewIds.add(saved.itemId)
                    val firstMerge = displayCloud(saved)
                    publishNote(firstMerge, dropId = localId)
                    markLocalEdit(firstMerge, 600_000L)
                    newNoteSignal = saved.itemId to (newNoteSignal?.second ?: System.nanoTime())
                    val b = withContext(Dispatchers.IO) { blobsFolder(g) }

                    // 逐个上传：每传完一张原地换成云端附件，其余格子保持本地缩略图
                    for (item in items) {
                        val pick = item.pick
                        if (item.failed || pick == null) continue
                        UploadBus.uploading = item.id
                        UploadBus.progress.remove(item.id)
                        try {
                            if (b == null) throw GraphException("云端没找到 blobs 附件目录")
                            val before = base
                            val addedNote = withContext(Dispatchers.IO) {
                                NotesRepo.addAttachment(
                                    g, b, base, item.name, item.mime, pick.file,
                                    noteCache(), thumbCache(), onProgress = uploadProgressFor(item.id)
                                )
                            }
                            val added = addedNote.atts.firstOrNull { a -> before.atts.none { it.id == a.id } }
                                ?: throw GraphException("云端没有返回新附件")
                            base = addedNote
                            cloud = addedNote
                            item.uploaded = added
                            ok++
                            copied.remove(pick)
                            runCatching { cacheSharedOriginal(addedNote, added, pick) }
                            UploadBus.pending = UploadBus.pending - item.id
                            UploadBus.progress.remove(item.id)
                            UploadBus.uploading = null
                            DraftStore.removePick(pick)
                            val m = displayCloud(addedNote)
                            publishNote(m)
                            markLocalEdit(m, 600_000L)
                        } catch (t: Throwable) {
                            if (t is CancellationException) throw t
                            item.failed = true
                            fail++
                            copied.remove(pick)
                            UploadBus.pending = UploadBus.pending - item.id
                            UploadBus.progress.remove(item.id)
                            UploadBus.uploading = null
                            DraftStore.removePick(pick)
                            if (firstErr.isBlank()) firstErr = t.message ?: t.javaClass.simpleName
                            val m = displayCloud(base)
                            publishNote(m)
                            markLocalEdit(m, 600_000L)
                        }
                    }

                    // 临时卡期间用户点过完成：等附件传完再写状态，避免这中间的网络回包把本地占位格盖掉
                    var nb = base ?: throw GraphException("新建笔记失败")
                    // 最后一片刚传完、补写前又点了状态：再吸收一次，别漏
                    wantedStatus = wantedStatus ?: pendingStatus.remove(nb.itemId)
                    val want = wantedStatus
                    if (want != null && nb.status != want) {
                        val statusErr = try {
                            val stSaved = withContext(Dispatchers.IO) {
                                NotesRepo.setStatus(g, nb, want, noteCache())
                            }
                            nb = stSaved
                            cloud = stSaved
                            wantedStatus = null
                            null
                        } catch (t: Throwable) {
                            if (t is CancellationException) throw t
                            t
                        }
                        if (statusErr != null) {
                            statusErrMsg = "完成状态没写进云端：${statusErr.message ?: statusErr.javaClass.simpleName}"
                        }
                    }

                    val isEmptyNote = ok == 0 && p.text.isBlank() && p.link == null
                    if (isEmptyNote) {
                        // 空壳不留：正文/链接都没有、附件全失败 → 直接真删（写墓碑），
                        // 不再进回收站（和桌面端 PruneEmptyNotes 同一口径，不污染回收站）
                        notes = notes.filterNot { it.itemId == nb.itemId || it.itemId == localId }
                        pendingNewIds.remove(nb.itemId)
                        runCatching {
                            val folder = deletedFolderId(g)
                            val b2 = withContext(Dispatchers.IO) { blobsFolder(g) }
                            withContext(Dispatchers.IO) { NotesRepo.purge(g, nb, folder, noteCache(), b2) }
                        }.onSuccess {
                            trashNotes = trashNotes.filterNot { it.itemId == nb.itemId }
                            clearLocalEdit(nb.itemId)
                        }.onFailure {
                            // 真删失败也不把空壳放回回收站：写一条提示，靠墓碑/后续同步清理
                            android.util.Log.w("SuijiShare", "空壳清理失败：${it.message}")
                        }
                    } else {
                        val last = displayCloud(nb)
                        publishNote(last)
                        markLocalEdit(last, 30_000L)
                        pendingNewIds.remove(localId)
                        releasePendingNew(nb.itemId)
                        // 等附件都挂完再解析链接标题：避免解析回包用「还没附件」的旧 json 把卡片盖空
                        if (p.link != null) resolveLinkAsync(nb, fresh = true)
                    }
                    val tail = if (statusErrMsg != null) "；$statusErrMsg" else ""
                    when {
                        ok == 0 && fail == 0 -> {
                            showTip("已新建笔记")
                            if (statusErrMsg != null) banner = "附件已传完，但$statusErrMsg"
                        }
                        fail == 0 -> {
                            showTip("已存为笔记，附带 $ok 个附件")
                            if (statusErrMsg != null) banner = "附件已传完，但$statusErrMsg"
                        }
                        ok == 0 -> banner = (if (isEmptyNote) "附件没传上去，已撤回空笔记：$firstErr"
                                             else "笔记已建好，附件没传上去：$firstErr") + tail
                        else -> banner = "笔记已建好，$ok 个附件成功、$fail 个失败：$firstErr$tail"
                    }
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    // 建笔记失败：撤掉本地卡，已复制的文件全部退回输入框草稿，文字也退回
                    pendingStatus.remove(localId)
                    pendingNewIds.remove(localId)
                    cloud?.let { pendingNewIds.remove(it.itemId) }
                    notes = notes.filterNot { it.itemId == localId || (cloud != null && it.itemId == cloud!!.itemId) }
                    if (copied.isNotEmpty()) {
                        draftPicks = draftPicks + copied
                        persistDraftNow()
                    }
                    val fallback = p.text.ifBlank { p.link?.url.orEmpty() }
                    if (fallback.isNotBlank()) {
                        composerPrefill = fallback
                        composerPrefillFocus = true
                        composerPrefillToken = System.nanoTime()
                        draftText = fallback
                        persistDraftNow()
                    }
                    if (editor == null) {
                        trashOpen = false
                        viewer = null
                    }
                    report(t)
                } finally {
                    pendingIds.forEach { UploadBus.progress.remove(it) }
                    UploadBus.pending = UploadBus.pending - pendingIds
                    UploadBus.uploading = null
                    uploading = false
                }
            }
        }
    }

    /* ------------------------------ 附件上传 ------------------------------ */

    /** blobs 目录 id：内存 → SharedPreferences → 现查。缩略图和上传共用。 */
    private fun blobsFolder(g: GraphClient): String? = blobsId ?: runCatching {
        val ids = getSharedPreferences("suiji_ids", MODE_PRIVATE)
        ids.getString("blobs", null) ?: NotesRepo.resolveBlobsFolderId(g)?.also { id ->
            blobsId = id
            ids.edit().putString("blobs", id).apply()
        }
    }.getOrNull()?.also { blobsId = it }

    /**
     * 输入框的「＋」/Enter，带占位附件：先建一条待办（正文 = 输入的文字），再把草稿文件逐个挂上去。
     * 草稿文件已经是本地实体（filesDir/draft/），不用再从 content:// 读一遍。
     * 同样乐观：先插临时卡，用户立刻看到这条已经建了。
     */
    private fun createWithFiles(text: String, picks: List<DraftPick>) {
        val g = graph ?: run { banner = "还在连接，稍等一下再试。"; return }
        val fid = folderId ?: run { banner = "还在同步中，等列表出来再建。"; return }
        val now = System.currentTimeMillis()
        val localId = "local-" + now
        val body = text.trim()
        // 按 Enter 的这一刻输入框和草稿立刻清空：附件已经复制进 filesDir/draft，
        // 上传用的是这些文件；草稿 JSON 不再引用它们，失败时再把未传的还回输入框。
        val remaining = picks.toMutableList()
        draftText = ""
        draftPicks = emptyList()
        persistDraftNow()
        // 本地草稿附件先跟着临时卡一起出现：按文件类型给 kind，stored 指到 filesDir/draft 的实体，
        // loadThumb 会优先读这个本地文件，所以图片选中后立刻能看到缩略图，不会先出现一张空卡。
        val localAtts = picks.map { p ->
            Att(
                id = p.id,
                kind = if (p.mime.startsWith("image/")) "image" else "file",
                name = p.name,
                size = p.size,
                stored = p.file.absolutePath
            )
        }
        notes = (notes + Note(
            id = localId,
            itemId = localId,
            name = "",
            text = body,
            display = "",
            status = 0,
            pinned = false,
            created = now,
            updated = now,
            sort = now,
            color = "",
            eTag = "",
            rawJson = "",
            attSummary = if (localAtts.isEmpty()) "" else localAtts.joinToString(" · ") { it.name },
            imageAtt = localAtts.firstOrNull { it.isImage }?.name,
            atts = localAtts
        )).sortedWith(noteOrder)
        scope.launch {
            uploadLock.withLock {
                uploading = true
                // 进锁后再占 UploadBus：和分享上传共用同一把锁，不会互相冲掉「等待/上传中」状态
                UploadBus.pending = picks.map { it.id }.toSet()
                UploadBus.uploading = null
                UploadBus.progress.clear()
                try {
                    var saved = withContext(Dispatchers.IO) { NotesRepo.create(g, fid, body, noteCache()) }
                    // 云端附件刚挂上时缩略图还要等；先把本地图降采样成小图按「云端 noteId|文件名」存一份，
                    // loadThumb 优先读它，格子不会从本地缩略图变成转圈。只存图片，文件格不走缩略图。
                    val localThumbBytes = withContext(Dispatchers.IO) {
                        picks.filter { it.mime.startsWith("image/") }
                            .associate { p -> p.id to sampleThumbBytes(p.file) }
                    }
                    localThumbBytes.forEach { (pid, bytes) ->
                        bytes?.let { LocalThumb.put(saved.itemId + "|" + picks.first { it.id == pid }.name, it) }
                    }
                    // 上传过程中这张卡要一直显示「已传的云端附件 + 还没传的本地附件」，
                    // 按 picks 原顺序合并，避免传一个就少一个、卡片先空后满。
                    fun merged(base: Note): Note {
                        val uiAtts = picks.map { p ->
                            base.atts.firstOrNull { it.name == p.name }
                                ?: localAtts.first { it.id == p.id }
                        }
                        val m = base.copy(
                            atts = uiAtts,
                            attSummary = uiAtts.joinToString(" · ") { it.name },
                            imageAtt = uiAtts.firstOrNull { it.isImage }?.name
                        )
                        // 上传中用户点过完成/撤销：保留本地乐观状态，别被云端回包（默认未完成）盖回去——
                        // 否则就是「设了完成又跳回未完成」。
                        val des = pendingStatus[m.itemId] ?: pendingStatus[localId] ?: return m
                        return if (m.status == des) m else m.copy(
                            status = des, pinned = false,
                            sort = System.currentTimeMillis(), updated = System.currentTimeMillis()
                        )
                    }
                    notes = notes.filterNot { it.itemId == localId } + merged(saved)
                    notes = notes.sortedWith(noteOrder)
                    val b = blobsFolder(g)
                        ?: throw GraphException("云端没找到 blobs 附件目录，先到桌面端确认「随记」已同步。")
                    for (p in picks) {
                        UploadBus.uploading = p.id
                        UploadBus.progress.remove(p.id)
                        val before = saved
                        saved = withContext(Dispatchers.IO) {
                            NotesRepo.addAttachment(
                                g, b, saved, p.name, p.mime, p.file, noteCache(), thumbCache(),
                                onProgress = uploadProgressFor(p.id)
                            )
                        }
                        UploadBus.pending = UploadBus.pending - p.id
                        UploadBus.progress.remove(p.id)
                        UploadBus.uploading = null
                        remaining.remove(p)
                        val added = saved.atts.firstOrNull { a -> before.atts.none { it.id == a.id } }
                        if (added != null && p.size in 1..CACHE_ORIGINAL_MAX) {
                            // 流式复制原图到本机附件缓存，不整份 readBytes 进内存（多张原图会打满内存）
                            withContext(Dispatchers.IO) {
                                runCatching {
                                    val cf = java.io.File(attDir(saved.id), added.name)
                                    cf.parentFile?.mkdirs()
                                    if (cf.exists()) cf.delete()
                                    p.file.copyTo(cf, overwrite = true)
                                }
                            }
                            attVersion++
                        }
                        // 这一格已经从草稿变成真附件：草稿记录和实体都清掉
                        draftPicks = draftPicks.filterNot { it.id == p.id }
                        DraftStore.removePick(p)
                        persistDraftNow()
                        notes = notes.map { if (it.itemId == saved.itemId) merged(saved) else it }.sortedWith(noteOrder)
                    }
                    draftText = ""
                    persistDraftNow()
                    // 上传中用户点过完成/撤销：等附件全传完再补写状态（避免和挂附件并发 412）。
                    // 本地卡阶段存的 key 是 localId，换成云端卡后是 saved.itemId，两个都查。
                    val want = pendingStatus.remove(localId) ?: pendingStatus.remove(saved.itemId)
                    if (want != null && saved.status != want) {
                        runCatching {
                            withContext(Dispatchers.IO) { NotesRepo.setStatus(g, saved, want, noteCache()) }
                        }.onSuccess { st ->
                            notes = notes.map { if (it.itemId == st.itemId) merged(st) else it }.sortedWith(noteOrder)
                        }.onFailure { e ->
                            android.util.Log.w("SuijiCreate", "新建附件的状态补写失败：${e.message}")
                        }
                    }
                    // 卡片本身已经即时显示；成功不再弹提示，只有失败才 report/banner。
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    // 失败：已传的留在卡片里，没传的退回输入框，文件还在，用户点一下就能重试。
                    UploadBus.pending = emptySet()
                    UploadBus.uploading = null
                    UploadBus.progress.clear()
                    draftText = body
                    draftPicks = remaining
                    persistDraftNow()
                    notes = notes.filterNot { it.itemId == localId }
                    // 上传失败退回草稿：清掉这条临时卡的状态记忆，避免下次误用
                    pendingStatus.remove(localId)
                    report(t)
                } finally {
                    UploadBus.pending = emptySet()
                    UploadBus.uploading = null
                    UploadBus.progress.clear()
                    uploading = false
                }
            }
        }
    }

    /* ---------------------------- 输入框草稿 ---------------------------- */

    /** 打字 400ms 防抖落盘（每敲一个字都写文件太费电，防抖窗口里被杀的损失可以忽略） */
    private fun persistDraftSoon() {
        draftSaveJob?.cancel()
        draftSaveJob = scope.launch {
            delay(400)
            DraftStore.save(this@MainActivity, DraftStore.State(draftText, draftPicks))
        }
    }

    /** 立刻落盘：提交 / 删除 / 退到后台 / 选完附件 */
    private fun persistDraftNow() {
        draftSaveJob?.cancel()
        val t = draftText
        val p = draftPicks
        scope.launch(Dispatchers.IO) { DraftStore.save(this@MainActivity, DraftStore.State(t, p)) }
    }

    /**
     * 输入框「＋」选完文件：立刻复制进草稿目录并持久化。
     * 不复制就保不住 —— content:// 的临时读权限进程一死就失效，下次打开只剩一个打不开的空格子。
     * 先插一格「准备中」，复制完再换成真缩略图。
     */
    private fun addPickedToDraft(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            for (uri in uris) {
                val (name, mime) = withContext(Dispatchers.IO) { DraftStore.metaOf(this@MainActivity, uri) }
                val id = DraftStore.newId()
                val ghost = java.io.File(DraftStore.filesDir(this@MainActivity), "${id}_$name")
                draftPicks = draftPicks + DraftPick(id, name, mime, -1, ghost, ready = false)
                persistDraftSoon()
                val pick = withContext(Dispatchers.IO) { DraftStore.copyIn(this@MainActivity, id, uri, name, mime) }
                if (pick == null) {
                    draftPicks = draftPicks.filterNot { it.id == id }
                    showTip("「$name」读不出来，换一个再试")
                } else {
                    draftPicks = draftPicks.map { if (it.id == id) pick else it }
                }
                persistDraftNow()
            }
            hideIme()
        }
    }

    private fun removeDraftPick(id: String) {
        val p = draftPicks.firstOrNull { it.id == id } ?: return
        draftPicks = draftPicks.filterNot { it.id == id }
        DraftStore.removePick(p)
        persistDraftNow()
    }

    /** Enter / 「＋ 新建这条」：有占位附件走上传，没有就走纯文字。 */
    private fun commitDraft(text: String) {
        val picks = draftPicks
        if (picks.any { !it.ready }) {
            banner = "还有文件在准备，等一下再新建这条。"
            return
        }
        if (picks.isEmpty()) {
            quickCreate(text)
            draftText = ""
            persistDraftNow()
        } else {
            createWithFiles(text, picks)
        }
    }

    /**
     * 编辑页选中的附件：这里只读名字/类型/大小，做一格本地占位，不碰网络。
     * 真正读文件、上传、写 json 全部等到用户点「保存」。
     */
    private fun stagePicked(uri: Uri) {
        if (busy) return
        val st = editor ?: return
        scope.launch {
            val pick = withContext(Dispatchers.IO) {
                runCatching { readPickedMeta(uri) }.getOrNull()
            }
            if (pick == null) {
                editor = editor?.let { cur ->
                    if (cur.token == st.token) cur.copy(status = "读不到这个文件，换一个再试。") else cur
                }
                return@launch
            }
            editor = editor?.let { cur ->
                when {
                    cur.token != st.token -> cur
                    cur.pending.any { it.uri == uri } -> cur
                    else -> cur.copy(pending = cur.pending + pick, status = null)
                }
            }
        }
    }

    /** 从编辑草稿里移除一个还没上传的占位附件；不产生任何云端写入。 */
    private fun removePending(p: PendingPick) {
        if (busy) return
        editor = editor?.let { st ->
            st.copy(pending = st.pending.filterNot { it.uri == p.uri }, status = null)
        }
    }

    /** 标记移除一个旧附件：只在 EditorState.removed 里记一笔，等保存时再真正摘。 */
    private fun stageAttRemove(a: Att) {
        if (busy) return
        editor = editor?.let { st ->
            val belongs = st.note?.atts?.any { it.id == a.id } == true
            if (belongs && st.removed.none { it.id == a.id }) {
                st.copy(removed = st.removed + a, status = null)
            } else st
        }
    }

    /** 只取元数据；不打开输入流，所以选完不会“先读一遍再上传”。 */
    private fun readPickedMeta(uri: Uri): PendingPick {
        var name = ""
        var size = -1L
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst()) {
                        name = c.getString(0).orEmpty()
                        if (!c.isNull(1)) size = c.getLong(1)
                    }
                }
        }
        if (name.isBlank()) name = uri.lastPathSegment?.substringAfterLast('/').orEmpty()
        val rawMime = runCatching { contentResolver.getType(uri) }.getOrNull()?.trim().orEmpty()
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
        return PendingPick(uri, name, mime, size)
    }

    /** 分享来源偶尔不给 MIME 或只给 application/octet-stream：复制完后按文件头补判常见类型。 */
    private fun sniffMime(file: java.io.File, fallback: String, displayName: String): String {
        if (fallback.startsWith("image/") || fallback.startsWith("video/") ||
            fallback.startsWith("audio/") || fallback == "application/pdf") {
            return fallback
        }
        val head = ByteArray(16)
        val n = runCatching { file.inputStream().use { it.read(head) } }.getOrDefault(0)
        if (n >= 4) {
            val b0 = head[0].toInt() and 0xFF
            val b1 = head[1].toInt() and 0xFF
            val b2 = head[2].toInt() and 0xFF
            val b3 = head[3].toInt() and 0xFF
            if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) return "image/jpeg"
            if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) return "image/png"
            if (b0 == 0x47 && b1 == 0x49 && b2 == 0x46 && b3 == 0x38) return "image/gif"
            if (b0 == 0x25 && b1 == 0x50 && b2 == 0x44 && b3 == 0x46) return "application/pdf"
            if (n >= 12 && b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46 &&
                head[8].toInt() == 0x57 && head[9].toInt() == 0x45 &&
                head[10].toInt() == 0x42 && head[11].toInt() == 0x50) return "image/webp"
            if (n >= 12 && head[4].toInt() == 'f'.code && head[5].toInt() == 't'.code &&
                head[6].toInt() == 'y'.code && head[7].toInt() == 'p'.code) {
                val brand = String(head, 8, 4)
                return when (brand) {
                    "heic", "heix", "hevc", "hevx", "mif1", "msf1" -> "image/heic"
                    "avif", "avis" -> "image/avif"
                    else -> "video/mp4"
                }
            }
        }
        val ext = displayName.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: fallback
    }

    /**
     * 摘附件：只是从这条待办上摘下来，文件留在原处，能到回收站里恢复。
     * 摘完这条待办既没文字又没附件了 → 整条进回收站，而不是留在列表里当空壳。
     */
    private fun removeAttachment(n: Note, a: Att) {
        val g = graph ?: return

        fun attKey(x: Att): String = x.id.ifBlank { x.stored }

        // 乐观更新：卡片里删附件是确认过的动作，界面立刻拿掉，网络在后台跑。
        // 以前等 removeAttachment 回包（1~2 秒）才 applyNote，用户看到的就是「点了没反应」。
        val cur = notes.firstOrNull { it.itemId == n.itemId } ?: n
        val at = cur.atts.indexOfFirst { attKey(it) == attKey(a) }
        val optimistic = at >= 0
        var optimisticNote: Note? = null
        if (optimistic) {
            val kept = cur.atts.filterIndexed { i, _ -> i != at }
            if (kept.isEmpty() && cur.text.isBlank()) {
                // 只剩附件、删完就空了：整张卡先收掉，等回包再进回收站
                notes = notes.filterNot { it.itemId == cur.itemId }
            } else {
                optimisticNote = cur.copy(
                    atts = kept,
                    attSummary = NotesRepo.summaryOf(kept),
                    imageAtt = kept.firstOrNull { it.isImage }?.name
                )
                // 删除是本地先落地、网络后回包的两步动作。回包前若正好有一次刷新
                // （回前台、下拉、网络恢复），云端旧版本会把这一格重新铺出来，
                // 用户看到的就是「删掉 → 又出现 → 再消失」。和置顶/完成一样，
                // 用本地改动压住这段时间内的刷新结果。
                markLocalEdit(optimisticNote, 60_000L)
                applyNote(optimisticNote)
            }
        }

        scope.launch {
            uploadLock.withLock {
                uploading = true
                try {
                    val b = blobsFolder(g) ?: throw GraphException("云端没找到 blobs 附件目录，先到桌面端确认同步。")
                    val saved = withContext(Dispatchers.IO) {
                        NotesRepo.removeAttachment(g, b, n, a, noteCache(), thumbCache())
                    }
                    applyNote(saved)
                    if (saved.text.isBlank() && saved.atts.isEmpty() && saved.removed.isEmpty()) {
                        // 空壳不留：既没文字又没附件、回收站里也没有可恢复的附件 → 直接真删（写墓碑），
                        // 不再进回收站（和桌面端 PruneEmptyNotes 同一口径，不污染回收站）
                        val folder = deletedFolderId(g)
                        withContext(Dispatchers.IO) { NotesRepo.purge(g, saved, folder, noteCache(), b) }
                        notes = notes.filterNot { it.itemId == saved.itemId }
                        trashNotes = trashNotes.filterNot { it.itemId == saved.itemId }
                        showTip("已删除空笔记")
                    } else if (saved.text.isBlank() && saved.atts.isEmpty()) {
                        // 还有摘下来的附件挂在回收站（removed）：整条进回收站，附件还能恢复
                        trash(saved)
                    } else {
                        markLocalEdit(saved, 15_000L)
                        showTip("已把附件 ${a.name} 放进回收站")
                    }
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    // 失败回滚：把这一格放回原来的位置，别覆盖这期间的其它改动
                    if (optimistic) {
                        val now = notes.firstOrNull { it.itemId == cur.itemId }
                        if (now == null) {
                            markLocalEdit(cur, 15_000L)
                            notes = (notes.filterNot { it.itemId == cur.itemId } + cur).sortedWith(noteOrder)
                        } else if (now.atts.none { attKey(it) == attKey(a) }) {
                            val list = now.atts.toMutableList()
                            list.add(at.coerceIn(0, list.size), a)
                            val restored = now.copy(
                                atts = list,
                                attSummary = NotesRepo.summaryOf(list),
                                imageAtt = list.firstOrNull { it.isImage }?.name
                            )
                            // 乐观改动还挂在 localEdits 里；失败后必须用“带附件”的版本覆盖它，
                            // 否则下一次刷新仍会按删除后的状态把附件压掉。
                            markLocalEdit(restored, 15_000L)
                            applyNote(restored)
                        } else {
                            // 这期间已有别的路径把附件放回来了：只把本地保护也换成现状。
                            markLocalEdit(now, 15_000L)
                        }
                    }
                    report(t)
                } finally {
                    uploading = false
                }
            }
        }
    }

    /**
     * 读一个选中的 uri：只把名字和类型读出来，内容边读边落到本机临时文件。
     *
     * 以前是整份读进 ByteArray，所以强行卡了 30MB。现在走 createUploadSession 分片，
     * 内存里只有一块 10MB 的缓冲，附件大小只受 OneDrive 配额限制。
     */
    private fun readPicked(uri: Uri): Picked {
        val mime = contentResolver.getType(uri)
            ?: android.webkit.MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(uri.lastPathSegment?.substringAfterLast('.', "").orEmpty())
            ?: "application/octet-stream"
        var name = ""
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0).orEmpty()
            }
        }
        if (name.isBlank()) name = uri.lastPathSegment?.substringAfterLast('/').orEmpty()
        if (name.isBlank()) {
            val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "bin"
            name = "随记-${System.currentTimeMillis()}.$ext"
        }

        val tmp = java.io.File(cacheDir, "upload_${System.nanoTime()}.bin")
        // 分享来源千奇百怪：content:// 走 ContentResolver，个别浏览器/旧 App 会给 file://
        val ins: java.io.InputStream = (if (uri.scheme == "file") {
            uri.path?.let { p -> runCatching { java.io.FileInputStream(p) }.getOrNull() }
        } else {
            runCatching { contentResolver.openInputStream(uri) }.getOrNull()
        }) ?: throw GraphException("读不到这个文件，换一个再试。")
        try {
            ins.use { input ->
                java.io.FileOutputStream(tmp).use { out -> input.copyTo(out, 64 * 1024) }
            }
        } catch (t: Throwable) {
            tmp.delete()
            throw GraphException("读这个文件时断开了：${t.message ?: t.javaClass.simpleName}")
        }
        if (tmp.length() <= 0) {
            tmp.delete()
            throw GraphException("这个文件是空的，没东西可加。")
        }
        return Picked(name, mime, tmp)
    }

    private data class Picked(val name: String, val mime: String, val file: java.io.File) {
        val size: Long get() = file.length()
    }

    private companion object {
        /** 超过这个大小的本地原件不再复制第二份进预览缓存，按需下载。 */
        const val CACHE_ORIGINAL_MAX = 64L * 1024 * 1024
        /** 小于这个的附件，未完成笔记进列表时自动下（已完成的一律不下）。 */
        const val AUTO_DL_BYTES = 10L * 1024 * 1024
        /** 超过这个大小，点下载要先确认一次。 */
        const val DL_CONFIRM_BYTES = 200L * 1024 * 1024
    }

    private fun showUndo(msg: String, action: () -> Unit) {        pendingUndo = action
        snackbarUndo = true
        snackbarMsg = msg
        snackbarToken++
    }

    /** 不可撤销的提示（没有「撤销」按钮）。 */
    private fun showTip(msg: String) {
        pendingUndo = null
        snackbarUndo = false
        snackbarMsg = msg
        snackbarToken++
    }

    /** 下拉刷新结果：只在标题栏停一小会，不占底部 toast。 */
    private fun showRefreshNotice(msg: String, error: Boolean = false) {
        refreshNoticeJob?.cancel()
        refreshNotice = msg
        refreshNoticeError = error
        refreshNoticeJob = scope.launch {
            delay(2600L)
            refreshNotice = null
            refreshNoticeError = false
        }
    }

    private fun clearRefreshNotice() {
        refreshNoticeJob?.cancel()
        refreshNoticeJob = null
        refreshNotice = null
        refreshNoticeError = false
    }

    private fun undoLast() {
        val action = pendingUndo ?: return
        pendingUndo = null
        snackbarMsg = null
        action()
    }

    private fun loadThumb(n: Note, name: String): ByteArray? {
        // 新建待办的临时卡：附件还是 filesDir/draft 里的本地实体，直接读，别去云端绕一圈。
        // 只返回降采样后的 JPEG 小图（几百字节～几十 KB），不再把 12MP 原图整份 readBytes 进内存。
        val localPath = n.atts.firstOrNull { it.name == name }?.stored.orEmpty()
        if (localPath.isNotBlank()) {
            val f = java.io.File(localPath)
            if (f.isFile && f.length() > 0) {
                return sampleThumbBytes(f) ?: runCatching { f.readBytes() }.getOrNull()
            }
        }
        // 本地临时卡还没复制完：直接返回空，别拿 local- id 去云端找一个不存在的缩略图。
        if (isLocalNote(n)) return null
        // 刚上传的云端附件：先用本地原图字节顶上，等云端缩略图回来再自然替换。
        LocalThumb.map[n.itemId + "|" + name]?.let { return it }
        val g = graph ?: return null
        // blobs 目录 id 可能还没解析好（冷启动那一两秒），这里自己补一次，
        // 否则首屏缩略图会一直停在「图片」占位。
        val b = blobsId ?: runCatching {
            val ids = getSharedPreferences("suiji_ids", MODE_PRIVATE)
            ids.getString("blobs", null) ?: NotesRepo.resolveBlobsFolderId(g)?.also { id ->
                blobsId = id
                ids.edit().putString("blobs", id).apply()
            }
        }.getOrNull()
        if (b == null) {
            android.util.Log.w("SuijiThumb", "blobs 目录 id 还没解析出来")
            return null
        }
        return try {
            NotesRepo.thumbnail(g, b, n.id, name, thumbCache())
        } catch (t: Throwable) {
            android.util.Log.w("SuijiThumb", "${n.id}/$name 取缩略图失败：${t.message}")
            null
        }
    }

    /** 点文件附件：已缓存就直接开；没缓存就下（下完自动开，这是用户主动点的）。 */
    private fun openAttachment(n: Note, att: Att) {
        if (attFile(n, att)?.let { it.exists() && it.length() > 0 } == true) {
            openLocalFile(attFile(n, att)!!)
            return
        }
        requestDownload(n, att, openAfter = true)
    }

    /** 用户点「下载」或点没缓存的文件格：超过 200MB 先确认，其余直接下。 */
    private fun requestDownload(n: Note, att: Att, openAfter: Boolean = false) {
        if (att.size > DL_CONFIRM_BYTES) {
            dlConfirm = n to att
            dlConfirmOpenAfter = openAfter
            return
        }
        if (openAfter) openAfterDownload.add(att.id)
        startDownload(n, att)
    }

    private fun attDir(noteId: String) = java.io.File(cacheDir, "attachments/$noteId")

    /* ------------------------------ 设置：分类名 / 缓存 ------------------------------ */

    /** 分类名字写回云端 labels.json（桌面端读同一份），成功后本地也换掉。 */
    private fun saveLabels(names: List<String>) {
        val g = graph ?: return
        val fid = folderId
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { NotesRepo.saveLabels(g, fid, NotesRepo.Labels(names, labels.order)) }
            }
            r.exceptionOrNull()?.let { if (writeFailed("保存分类名", it)) return@launch }
            if (r.getOrDefault(false)) {
                labels = labels.copy(names = names)
                showTip("分类名字已保存，桌面端会同步")
            } else {
                val reason = r.exceptionOrNull()?.let { why(it) } ?: "云端没接受这份分类名"
                showTip("保存失败（$reason），检查网络后再试")
            }
        }
    }

    /** 长按拖动分类条之后，把新的 order 写回云端 labels.json（桌面端读同一份，排序两边一致）。 */
    private fun saveLabelOrder(order: List<Int>) {
        val g = graph ?: return
        val fid = folderId
        val names = labels.names
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { NotesRepo.saveLabels(g, fid, NotesRepo.Labels(names, order)) }
            }
            r.exceptionOrNull()?.let { if (writeFailed("保存分类排序", it)) return@launch }
            if (r.getOrDefault(false)) labels = labels.copy(order = order)
            else showTip("排序没存上（${r.exceptionOrNull()?.let { why(it) } ?: "云端没接受"}），检查网络后再试")
        }
    }

    /** 附件缓存占用：给设置里显示一行「已用 x MB」 */
    private fun refreshCacheSize() {
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching {
                    var n = 0L
                    java.io.File(cacheDir, "attachments").walkTopDown().forEach { if (it.isFile) n += it.length() }
                    n
                }.getOrDefault(0L)
            }
            cacheText = when {
                bytes <= 0L -> "空"
                bytes < 1024 * 1024 -> "${bytes / 1024} KB"
                else -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
            }
        }
    }

    /** 清空本地附件缓存（含未下完的 .part）；云端原件和笔记数据都不动，需要时会重新下。 */
    private fun clearAttCache() {
        // 先停掉在飞的下载并清空「还要下」的队列（否则删完目录它们又写回来）。
        DownloadCenter.pauseAll()
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching { java.io.File(cacheDir, "attachments").deleteRecursively() }
            }
            attVersion++
            refreshCacheSize()
            showTip("本地附件缓存已清空（云端原件没动）")
        }
    }

    private fun attFile(n: Note, att: Att): java.io.File? {
        // 读一下 attVersion，缓存变了这里会重新算
        @Suppress("UNUSED_EXPRESSION") attVersion
        return java.io.File(attDir(n.id), att.name)
    }

    /** 这个附件是否已完整落在本地（length 对得上；老数据没记大小就只认非空）。 */
    private fun isAttCached(n: Note, att: Att): Boolean {
        @Suppress("UNUSED_EXPRESSION") attVersion
        // 新建待办临时卡上的草稿附件：本地实体就是原件，直接算已缓存，别显示下载角标。
        if (att.stored.isNotBlank()) {
            val local = java.io.File(att.stored)
            if (local.isFile && local.length() > 0) return true
        }
        val f = java.io.File(attDir(n.id), att.name)
        return f.exists() && f.length() > 0 && (att.size <= 0L || f.length() == att.size)
    }

    /**
     * 大图查看器用的原图：读本地缓存里的原文件再解码。
     * 以前这里只给 256px 缩略图（thumbs/），放大就是糊的 —— 原图必须走 blob 缓存。
     * 按目标 2048px 抽样解码，避免 4000px 手机原图直接吃满内存。
     */
    /**
     * 原图解码缓存：翻页来回看、关了再开，不再反复读盘 + 解码。
     * key 里带「长度 + 修改时间」：文件被替换或重下后自动失效，不会拿到旧图。
     * 按像素字节计额（ARGB_8888 = w*h*4），上限 48MB，超出按 LRU 淘汰。
     */
    private val fullCache = object : android.util.LruCache<String, ImageBitmap>(48 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int =
            (value.width * value.height * 4 / 1024).coerceAtLeast(1)
    }

    private fun loadFullImage(n: Note, att: Att): ImageBitmap? {
        @Suppress("UNUSED_EXPRESSION") attVersion
        val f = java.io.File(attDir(n.id), att.name)
        if (!f.exists() || f.length() <= 0L) return null
        val key = n.id + "/" + att.name + ":" + f.length() + ":" + f.lastModified()
        fullCache.get(key)?.let { return it }
        return runCatching {
            val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(f.absolutePath, opts)
            var sample = 1
            val longest = maxOf(opts.outWidth, opts.outHeight)
            while (longest / sample > 2048) sample *= 2
            val real = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
            android.graphics.BitmapFactory.decodeFile(f.absolutePath, real)?.asImageBitmap()
        }.getOrNull()?.also { fullCache.put(key, it) }
    }

    /**
     * 分享上传成功后立刻铺本地缓存：图片给降采样缩略图（LocalThumb + thumbs 磁盘缓存）+ 原图缓存，
     * 其它文件（视频/PDF…）在 64MB 内也写进附件缓存，点开/点播放不用再等下载。
     * 超过上限的不复制，仍按需下载。
     */
    private suspend fun cacheSharedOriginal(note: Note, att: Att, pick: DraftPick) {
        val size = pick.file.length()
        if (size <= 0L || size > CACHE_ORIGINAL_MAX) return
        if (att.isImage) {
            // 小缩略图进内存表 + thumbs 磁盘缓存：重开列表直接命中，不再联网拉云端缩略图
            val bytes = withContext(Dispatchers.IO) { sampleThumbBytes(pick.file) }
            if (bytes != null && bytes.isNotEmpty()) {
                LocalThumb.put(note.itemId + "|" + att.name, bytes)
                runCatching {
                    val disk = java.io.File(thumbCache(), NotesRepo.md5(note.id + "/" + att.name) + ".bin")
                    disk.parentFile?.mkdirs()
                    disk.writeBytes(bytes)
                }
            }
            // 原图照旧写本机附件缓存（流式复制，不 readBytes 整张进内存）
            withContext(Dispatchers.IO) {
                runCatching {
                    val f = java.io.File(attDir(note.id), att.name)
                    f.parentFile?.mkdirs()
                    if (f.exists()) f.delete()
                    pick.file.copyTo(f, overwrite = true)
                }
            }
            attVersion++
            return
        }
        withContext(Dispatchers.IO) {
            runCatching {
                val f = java.io.File(attDir(note.id), att.name)
                f.parentFile?.mkdirs()
                if (f.exists()) f.delete()
                pick.file.copyTo(f, overwrite = true)
            }
        }
        attVersion++
    }

    /** 本地图片降采样成小 JPEG：两趟解码，先量尺寸再按 2 的幂降采样到 ~512px。 */
    private fun sampleThumbBytes(file: java.io.File, max: Int = 512): ByteArray? = runCatching {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var s = 1
        while (bounds.outWidth / s > max * 2 || bounds.outHeight / s > max * 2) s *= 2
        val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = s }
        val bmp = android.graphics.BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
        val out = java.io.ByteArrayOutputStream()
        bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out)
        out.toByteArray()
    }.getOrNull()

    /**
     * 下载入口：真正的排队、断点续传、退避重试在进程级 DownloadCenter；
     * 这里只做「缓存过就不重复下 + 通知权限 + 交给 DownloadCenter」。
     */
    private fun startDownload(n: Note, att: Att, silent: Boolean = false) {
        if (graph == null || blobsId == null) return
        if (isAttCached(n, att)) return
        if (!silent) ensureNotifPermission()
        DownloadCenter.start(this, n.id, att, silent = silent)
    }

    /** 暂停：保留 .part，下次点下载从断点接着下；要清掉用设置里的「清空缓存」。 */
    private fun cancelDownload(n: Note, att: Att) {
        DownloadCenter.pause(att.id)
        showTip("已暂停「${att.name}」，再点下载继续")
    }

    private fun ensureNotifPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            runCatching { notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
    }

    /** 下载完成（主线程）：只有用户主动点开/点分享的附件才自动弹；退后台时等回前台再弹。 */
    private fun handleDownloadDone(noteId: String, att: Att, file: java.io.File) {
        val open = openAfterDownload.remove(att.id) == true
        val share = !open && shareAfterDownload.remove(att.id) == true
        if (!open && !share) return
        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            if (open) openLocalFile(file) else shareFile(file, att)
        } else {
            if (open) pendingDlOpen[att.id] = att to file else pendingDlShare[att.id] = att to file
        }
    }

    private fun flushPendingDownloadUi() {
        pendingDlOpen.values.firstOrNull()?.let { (_, file) ->
            pendingDlOpen.clear()
            openLocalFile(file)
        }
        pendingDlShare.values.firstOrNull()?.let { (att, file) ->
            pendingDlShare.clear()
            shareFile(file, att)
        }
    }

    /** 下载遇到不可重试错误（404/无权限/登录失效）：走统一错误出口，文案交给 friendly()。 */
    private fun handleDownloadError(t: Throwable) {
        report(t, toBanner = true)
    }

    /**
     * 前台轻量轮询：只在列表页、屏幕开着、没有编辑/设置/回收站/预览/批量/排序时跑。
     * NotesRepo.load 只列一次 notes 目录比 eTag，内容没变不会重新下载 json；有变化才静默更新。
     */
    private fun startForegroundPoll() {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (isActive) {
                delay(foregroundPollMs)
                if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) continue
                if (phase != Phase.READY) continue
                if (System.currentTimeMillis() - lastSyncAt < foregroundPollMs) continue
                autoRefresh()
            }
        }
    }

    /** 小于 10MB 且未完成的附件：进列表后自动下，省一次点击。 */
    private fun autoDownloadSmall(todo: List<Note>) {
        if (graph == null || blobsId == null) return
        if (!AutoDownloadSmall) return   // 设置里关掉「自动下载」就一条都不预取
        todo.take(40).forEach { n ->
            // 正在上传的卡片（本地临时卡 / UploadBus 有它）云端还没定稿，不预取
            if (n.itemId.startsWith("local-")) return@forEach
            n.atts.filter { it.size in 1..AUTO_DL_BYTES }.forEach { a ->
                val key = "${n.id}/${a.id}"
                if (autoTried.add(key) && !isAttCached(n, a)) {
                    startDownload(n, a, silent = true)
                }
            }
        }
    }

    private fun canRequestInstall(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()

    private fun openLocalFile(file: java.io.File) {
        // APK 要先有「安装未知应用」授权；没开就直接把用户送到系统开关页，
        // 开完返回时 onResume 会自动继续，不用再点一次。
        if (file.name.endsWith(".apk", ignoreCase = true) && !canRequestInstall()) {
            pendingInstall = file
            banner = "先允许「随记」安装应用：系统设置 → 安装未知应用 → 随记 → 允许；回来会自动继续。"
            val opened = runCatching {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:$packageName")
                    )
                )
            }.isSuccess
            if (!opened) {
                runCatching {
                    startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:$packageName")
                        )
                    )
                }
            }
            return
        }
        val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", file)
        val mime = mimeFor(file.name).let {
            if (it == "application/octet-stream") "*/*" else it
        }
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(intent)
        } catch (t: android.content.ActivityNotFoundException) {
            banner = "没有能打开 ${file.name} 的应用；可以先在附件管理里「存到手机」，再从文件管理器打开。"
        }
    }

    /**
     * 分享角标：原件在本地就直接弹系统分享面板；还没下就先下，下完由 startDownload 收尾时补弹。
     * 不复制、不转码 —— 发出去的就是那条笔记里的原文件。
     */
    private fun requestShare(n: Note, att: Att) {
        val f = attFile(n, att)
        if (f != null && f.exists() && f.length() > 0) {
            shareFile(f, att)
            return
        }
        shareAfterDownload.add(att.id)
        startDownload(n, att)
        banner = "正在下载「${att.name}」，完成后自动弹出分享"
    }

    private fun shareFile(file: java.io.File, att: Att) {
        runCatching {
            val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", file)
            val mime = mimeFor(file.name)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TITLE, att.name)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, "分享「${att.name}」"))
        }.onFailure {
            banner = "分享失败：${it.message ?: "没有可用的分享目标"}"
        }
    }

    /** 附件扩展名 → MIME。分享和「存到手机」用同一份判断。 */
    private fun mimeFor(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "heic", "heif" -> "image/heic"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "mp4" -> "video/mp4"
            "mov" -> "video/quicktime"
            "pdf" -> "application/pdf"
            "txt", "md" -> "text/plain"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                ?: "application/octet-stream"
        }
    }

    /**
     * 管理态「存到手机」：把已经落在 cache/attachments 里的原件统一复制到 Download/随记。
     * Android 10+ 走 MediaStore（不要存储权限，文件管理器立刻能看到）；
     * 8/9 走公共目录 + 写权限。成功/失败只弹一条 Snackbar。
     */
    private fun saveAttToPhone(n: Note, att: Att) {
        val src = attFile(n, att)
        if (src == null || !src.exists() || src.length() <= 0L) {
            notifySave("「${att.name}」还没下载完，等下载好再存")
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingSave = n to att
            savePermLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        val display = att.name.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_")
            .trim()
            .ifBlank { "附件" }
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { writeAttToPhone(src, display) }
            }
            res.onSuccess { place -> notifySave("已保存到 $place") }
                .onFailure { t -> notifySave("保存失败：${(t.message ?: "未知错误").take(80)}") }
        }
    }

    /**
     * 保存结果提示：主界面用 App 的底部 Snackbar；编辑页是独立的 Dialog 窗口，
     * Snackbar 会被它盖住，所以那里改用系统 Toast —— 不然点完像没反应。
     */
    private fun notifySave(msg: String) {
        if (editor != null) {
            android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show()
        } else {
            showTip(msg)
        }
    }

    private fun writeAttToPhone(src: java.io.File, display: String): String {
        val mime = mimeFor(display)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveAttViaMediaStore(src, display, mime)
        } else {
            saveAttViaPublicDir(src, display, mime)
        }
    }

    /** Android 10+：所有附件统一进 Download/随记，文件管理器一处就能看到。 */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun saveAttViaMediaStore(src: java.io.File, rawName: String, mime: String): String {
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val rel = Environment.DIRECTORY_DOWNLOADS + "/随记/"
        val name = uniqueMediaName(collection, rel, rawName)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(collection, values)
            ?: throw java.io.IOException("系统没有返回保存位置")
        try {
            contentResolver.openOutputStream(uri)?.use { out ->
                src.inputStream().use { input -> input.copyTo(out, 64 * 1024) }
            } ?: throw java.io.IOException("打不开保存位置")
            contentResolver.update(
                uri,
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                null, null
            )
        } catch (t: Throwable) {
            runCatching { contentResolver.delete(uri, null, null) }
            throw t
        }
        return "$rel$name"
    }

    /** 同一个目录里已有同名文件时，自动改成「名字 (2).pdf」，不覆盖。 */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun uniqueMediaName(collection: Uri, rel: String, rawName: String): String {
        fun exists(candidate: String): Boolean = contentResolver.query(
            collection,
            arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?",
            arrayOf(rel, candidate),
            null
        )?.use { it.count > 0 } == true
        if (!exists(rawName)) return rawName
        val dot = rawName.lastIndexOf('.')
        val stem = if (dot > 0) rawName.substring(0, dot) else rawName
        val ext = if (dot > 0) rawName.substring(dot) else ""
        var i = 2
        while (i < 1000) {
            val candidate = "$stem ($i)$ext"
            if (!exists(candidate)) return candidate
            i++
        }
        return "$stem (${System.currentTimeMillis()})$ext"
    }

    /** Android 8/9：同样统一进 Download/随记，写完做一次媒体扫描。 */
    @Suppress("DEPRECATION")
    private fun saveAttViaPublicDir(src: java.io.File, rawName: String, mime: String): String {
        val dirName = Environment.DIRECTORY_DOWNLOADS
        val dir = java.io.File(Environment.getExternalStoragePublicDirectory(dirName), "随记").apply { mkdirs() }
        var dest = java.io.File(dir, rawName)
        if (dest.exists()) {
            val dot = rawName.lastIndexOf('.')
            val stem = if (dot > 0) rawName.substring(0, dot) else rawName
            val ext = if (dot > 0) rawName.substring(dot) else ""
            var i = 2
            while (dest.exists() && i < 1000) {
                dest = java.io.File(dir, "$stem ($i)$ext")
                i++
            }
        }
        src.copyTo(dest, overwrite = false)
        MediaScannerConnection.scanFile(this, arrayOf(dest.absolutePath), arrayOf(mime), null)
        return "$dirName/随记/${dest.name}"
    }

    /**
     * 卡片正文里的链接：按设置分发。
     *  · 系统浏览器：ACTION_VIEW，交给用户设的默认浏览器（Chrome / 夸克 / 自带都行）
     *  · App 内：开内置 WebView 查看器
     * 手机上没装任何浏览器时退回内置查看器 —— 点了没反应是最差的结果。
     */
    private fun openLink(url: String) {
        if (linkInApp) {
            LinkViewerUrl = url
            return
        }
        val ok = runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.isSuccess
        if (!ok) LinkViewerUrl = url
    }

    /** 启动清理：只删 0 字节的 .part；有内容的保留，下次点下载从断点继续。 */
    private fun cleanPartialDownloads() {
        runCatching {
            java.io.File(cacheDir, "attachments").walkTopDown().forEach { f ->
                if (f.isFile && f.name.endsWith(".part") && f.length() == 0L) f.delete()
            }
        }
    }

    private fun logout() {
        scope.launch {
            loadJob?.cancel()
            loadJob = null
            // 换账号/退出登录：上一账号没下完的附件队列不能留
            DownloadCenter.pauseAll()
            withContext(Dispatchers.IO) {
                oauth.logout()
                // 不清缓存的话，换账号登录会先把上一个账号的笔记铺在屏幕上
                NotesRepo.clearCache(noteCache(), thumbCache(), java.io.File(cacheDir, "attachments"))
            }
            getSharedPreferences("suiji_ids", MODE_PRIVATE).edit().clear().apply()
            folderIdReloaded = false
            graph = null
            folderId = null
            blobsId = null
            deletedId = null
            notes = emptyList()
            trashNotes = emptyList()
            trashOpen = false
            purgeTarget = null
            email = ""
            editor = null
            viewer = null
            refreshing = false
            busy = false
            banner = null
            phase = Phase.LOGIN
        }
    }

    /**
     * 逐条写云端时的统一失败收口：留一条可查记录（logcat + files/log/write-fail.log），
     * 登录失效立刻回登录页并让整批停下 —— 以前这些循环只把异常吞成「N 条失败」，
     * 用户看到失败却不知道是限流、断网还是要重新登录，事后也无从查证。
     *
     * @return true = 这条失败是「别再继续」的级别（登录已失效）
     */
    private fun writeFailed(where: String, t: Throwable, id: String = ""): Boolean {
        if (t is CancellationException) throw t
        WriteLog.note(this, where, id, t)
        Diag.log("$where 失败", t)
        val authGone = t is AuthExpiredException || (t is ApiException && t.code == 401)
        if (authGone) report(t)
        return authGone
    }

    /** 失败原因的一句话：给横幅用，比 friendly() 短，不带处置建议。 */
    private fun why(t: Throwable): String = when {
        t is ApiException -> when (t.code) {
            401 -> "登录过期"
            403 -> "授权不足"
            404 -> "云端已找不到这条"
            429 -> "微软在限流"
            in 500..599 -> "微软服务器 ${t.code}"
            else -> "HTTP ${t.code}"
        }
        t is AuthExpiredException -> "登录过期"
        t is ConflictException -> "云端版本已变"
        t is java.net.SocketTimeoutException -> "网络超时"
        isDnsFailure(t) -> "域名解析失败"
        isTransientNet(t) -> "网络断开或超时"
        else -> (t.message ?: t.javaClass.simpleName).replace('\n', ' ').take(40)
    }

    /** 一批失败里出现最多的那个原因（一条记录都没有时给个兜底）。 */
    private fun topReason(reasons: Map<String, Int>): String =
        reasons.maxByOrNull { it.value }?.key ?: "原因不明"

    /** 统一错误出口：冲突（412）时顺手刷新一遍，让列表回到云端最新状态。 */
    private fun report(t: Throwable, toBanner: Boolean = true) {
        if (toBanner) banner = friendly(t)
        when (t) {
            is ConflictException -> refresh(clearBanner = false)
            is AuthExpiredException -> {
                // 刷新失败 = refresh_token 都废了，只能回登录页
                oauth.logout()
                graph = null
                phase = Phase.LOGIN
            }
            else -> Unit
        }
    }

    private fun friendly(t: Throwable): String = when (t) {
        is ConflictException -> "${t.message} 已重新拉取云端内容，确认后再改一次。"
        is AuthExpiredException -> "登录过期了，请重新登录。${t.message.orEmpty().takeIf { it != "登录已失效，请重新登录" }?.let { "\n$it" }.orEmpty()}"
        is ApiException -> when (t.code) {
            401 -> "登录过期了，请重新登录。"
            403 -> "授权不足。确认 API 权限里已添加 Microsoft Graph · 委托的 Files.ReadWrite，然后重新登录同意一次。"
            404 -> "云端找不到这条内容（可能已被删除或移动）。\n${t.body.take(120)}"
            429 -> "微软服务器在限流，稍后再试。"
            in 500..599 -> "微软服务器暂时不可用（${t.code}），稍后再试。"
            else -> "请求失败（${t.code}）。\n${t.body.take(160)}"
        }
        else -> {
            val raw = (t.message ?: t.javaClass.simpleName).trim()
            when {
                raw.contains("AADSTS50011") ->
                    "重定向 URI 不匹配（AADSTS50011）。去 Azure 核对 msauth:// 那条与 App 里的是否完全一致。\n$raw"
                raw.contains("invalid_client") ->
                    "客户端 ID 对不上（invalid_client）。核对 Application (client) ID。\n$raw"
                raw.contains("AADSTS65001") -> "授权不足，重新登录同意一次。\n$raw"
                raw.contains("Unable to resolve host") ->
                    "网络暂时连不上 OneDrive（域名解析失败），先显示本地内容；网络恢复会自动刷新，也可以下拉重试。"
                raw.contains("timeout") || raw.contains("timed out") ||
                    raw.contains("Failed to connect") || raw.contains("Connection reset") ||
                    raw.contains("broken pipe") ->
                    "网络暂时连不上 OneDrive（超时），先显示本地内容；稍后会自动重试，也可以下拉刷新。"
                else -> raw
            }
        }
    }
}
