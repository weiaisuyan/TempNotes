package com.weiai.suiji

import android.graphics.BitmapFactory
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.view.ViewTreeObserver
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.snap
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutIdParentData
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.LinearEasing
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import com.mohamedrejeb.compose.dnd.DragAndDropContainer
import com.mohamedrejeb.compose.dnd.DragAndDropState
import com.mohamedrejeb.compose.dnd.rememberDragAndDropState
import com.mohamedrejeb.compose.dnd.drop.dropTarget
import com.mohamedrejeb.compose.dnd.reorder.reorderableItem
import com.mohamedrejeb.compose.dnd.scroll.dragAutoScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.layout.positionInParent
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.zIndex
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import java.text.SimpleDateFormat

/* ------------------------------ 主题 ------------------------------------------ */
/*
 * 与桌面端 src2/web/style.css 的 :root 对齐：
 *   --bg #060606 / --text #EAF3EF / --muted #A2B8B0 / --accent #4FBF95
 *   卡片是「一层很淡的白色透明玻璃」叠在纯黑上，不是实色块。
 */
internal var Bg by mutableStateOf(Color(0xFF060606))
internal var Fg by mutableStateOf(Color(0xFFEAF3EF))
internal var Sub by mutableStateOf(Color(0xFFA2B8B0))
internal var Accent by mutableStateOf(Color(0xFF4FBF95))
internal val Danger = Color(0xFFE0796F)
/** 拖到列表边界的提示色：和桌面端 --edge-r/g/b 默认值同一个暖红 #FF6F61 */
internal val EdgeWarn = Color(0xFFFF6F61)
internal var Ok by mutableStateOf(Color(0xFF4FBF95))

/**
 * 主题代数：换主题时 +1。
 * 卡片正文是把颜色烘进 AnnotatedString 再缓存的（链接用强调色），
 * 不带上这一代做 key 的话，切完主题老卡片里的链接还是上一套颜色，
 * 得杀进程才恢复 —— 之前「链接一半绿一半红」就是这个原因。
 */
internal var ThemeEpoch by mutableIntStateOf(0)

/**
 * 手机端主题预设：取桌面 PALETTES（src2/web/app.js）里偏深的那几套，
 * 只搬「底色 / 文字 / 次要文字 / 强调色」四项 —— 卡片、分割线在手机上本来就是
 * 半透明白叠在黑底上（桌面是实色卡），换底色这些叠加层会自动跟着走。
 */
internal data class ThemePreset(
    val id: Int,
    val name: String,
    val bg: Long,
    val fg: Long,
    val sub: Long,
    val accent: Long
)

internal val THEME_PRESETS = listOf(
    ThemePreset(9, "深墨绿", 0xFF060606, 0xFFEAF3EF, 0xFFA2B8B0, 0xFF4FBF95),
    ThemePreset(3, "极黑", 0xFF050505, 0xFFF5F5F5, 0xFFB5B5B5, 0xFF6EA8FF),
    ThemePreset(1, "中性石墨", 0xFF101010, 0xFFEDEDED, 0xFFA8A8A8, 0xFF6EA8FF),
    ThemePreset(5, "暖炭棕", 0xFF14100C, 0xFFF2EDE6, 0xFFB5A695, 0xFFE0A062),
    ThemePreset(11, "深青灰", 0xFF0D1214, 0xFFEAF1F3, 0xFFA3B4BA, 0xFF3FB2C4),
    ThemePreset(12, "深紫罗兰", 0xFF100D14, 0xFFF1EDF6, 0xFFB3A9BE, 0xFFA87BE0),
    ThemePreset(13, "深酒红", 0xFF140F10, 0xFFF5EDEE, 0xFFBFA9AC, 0xFFE07A80),
    ThemePreset(15, "深蓝灰", 0xFF0E1014, 0xFFEEF1F7, 0xFFAAB4C3, 0xFF5B9DFF),
    ThemePreset(10, "深橄榄", 0xFF12140E, 0xFFF0F3E8, 0xFFB4BAA4, 0xFF9DBF5A)
)

internal fun applyTheme(id: Int) {
    val p = THEME_PRESETS.firstOrNull { it.id == id } ?: THEME_PRESETS[0]
    Bg = Color(p.bg)
    Fg = Color(p.fg)
    Sub = Color(p.sub)
    Accent = Color(p.accent)
    Ok = Color(p.accent)
    ThemeEpoch++
}

/** 设置项：左右滑切换完成（关掉后卡片只剩长按菜单，不会误切状态）。 */
internal var SwipeToDone by mutableStateOf(true)

/** 设置项：<10MB 的附件自动下载。 */
internal var AutoDownloadSmall by mutableStateOf(true)

/** 新建待办里附件上传的三态：pending=等待/上传中，uploading=当前这一张。 */
internal object UploadBus {
    var pending by mutableStateOf<Set<String>>(emptySet())
    var uploading by mutableStateOf<String?>(null)
}

/** 刚选进待办的原图字节：云端附件还没回缩略图时先拿它显示，避免整格转圈。 */
internal object LocalThumb {
    val map = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
}

/**
 * 附件格子的实测高度（px），全局只增不减。
 * 以前每个卡片各记一份：卡片滚出再滚回来时从 96dp 估值重新量，整张卡会变高/变矮，
 * 下面的卡片就「往下移一下」。改成全局之后，第一张卡量一次，后面所有卡直接用同一个值。
 */
internal object AttTileMetrics {
    var heightPx by mutableFloatStateOf(0f)
}

/** 草稿格子的实测高度：同上，跨重组复用，输入框不会因为重新测量而跳高度。 */
internal object DraftTileMetrics {
    var heightPx by mutableFloatStateOf(0f)
}

/**
 * 实测格高的持久化出口。进程重启后直接用上次量到的值：
 * 否则冷启动会先按 96dp 估值排一遍，量到真实高度后整张卡变矮，
 * 下面的卡片再走 620ms 让位动画往上挪——用户看到的就是「第三个卡片慢慢往上移一点」。
 */
internal object TileMetricsStore {
    var save: ((String, Float, Float) -> Unit)? = null
    fun put(key: String, h: Float, fontScale: Float) {
        save?.invoke(key, h, fontScale)
    }
}

/** 分享附件：宿主注入（需要 FileProvider + 系统 chooser）。Ui 只负责画那颗键。 */
internal var ShareAttHandler: (Note, Att) -> Unit = { _, _ -> }

/** 把已下载的附件存到手机 Download/随记：宿主注入。 */
internal var SaveAttHandler: (Note, Att) -> Unit = { _, _ -> }

/** 卡片正文里的链接点击：宿主注入（系统浏览器 / App 内 WebView 二选一）。 */
internal var LinkHandler: ((String) -> Unit)? = null

/** 设置项：链接用 App 内打开（false = 调系统默认浏览器）。 */
internal var LinkInApp by mutableStateOf(false)

/** App 内链接查看器正在打开的地址；null = 不显示。 */
internal var LinkViewerUrl by mutableStateOf<String?>(null)

internal val CardSoft = Color(0x0BFFFFFF)
internal val CardDone = Color(0x07FFFFFF)
internal val LineSoft = Color(0x16FFFFFF)
internal val LineFaint = Color(0x0DFFFFFF)
internal val Faint = Color(0x8AA2B8B0)

/** 附件交互只走这一套时长，卡片、编辑页、输入框三处保持一致。 */
private const val ATTACH_CONFIRM_MS = 120
// 桌面端附件 FLIP 的真实参数：620ms / cubic-bezier(.25,.46,.45,.94)（app.js 的 k.animate）。
// 之前只抄了 620ms，曲线用成 .16,1,.3,1 —— 前 30% 就跑完 80%，所以手机看着比桌面快一大截。
private val ATTACH_MOVE_SPEC = tween<Float>(durationMillis = 620, easing = CubicBezierEasing(0.25f, 0.46f, 0.45f, 0.94f))
private val ATTACH_SIZE_SPEC = tween<IntSize>(durationMillis = 520, easing = CubicBezierEasing(0.16f, 1f, 0.3f, 1f))

/** 松手落位：和桌面端 `.56s cubic-bezier(.22,1,.36,1)` 同一条，别再各跑各的。 */
private val ATT_DROP_SPEC = tween<Float>(durationMillis = 560, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f))
private const val ATT_DROP_FADE_MS = 180

/** 优先级色板，和桌面端 NOTE_COLORS 同一套 10 色（红→灰），换了就不通用。
 *  真源放在 NotesRepo（labels.json 的索引与它一一对应），这里只留一个别名。 */
internal val NOTE_COLORS = NotesRepo.NOTE_COLORS

private val timeFmt = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)

enum class Phase { BOOT, LOGIN, READY }

/**
 * 一次编辑会话。token 每次新开都不同，作为 Composable 的 key：
 * 只按 note.itemId 做 key 时，连着改两条会复用同一份文本状态。
 * editMode = false 时是只读预览（桌面端点正文不进编辑态，点「编辑」才进）。
 */
internal data class PendingPick(
    val uri: Uri,
    val name: String,
    val mime: String,
    val size: Long = -1L
)

/** 附件拖拽载荷：跨卡移动与卡内排序共用同一个 DnD 状态。 */
internal data class AttDrag(
    val noteId: String,
    val attKey: String,
    val name: String,
    /** 跨卡占位预览要按原件画一格（缩略图/文件名都在缓存里），所以连附件本体和来源卡一起带上 */
    val att: Att? = null,
    val src: Note? = null
)

/**
 * 落位飞行：松手时把「被拖的那一格文件」从松手位置直线送到真实落点，200ms、缓出、不过冲。
 *
 * 为什么不交给库：compose-dnd 的落位动画是弹簧，会越过目标再回弹（用户看到的「先上去再下来」），
 * 而 dropTarget 只暴露开/关，没有曲线参数。
 * 为什么画在列表层而不是卡片里：卡片有 clip，跨卡飞行会被卡片边缘裁掉。
 */
internal data class DropFlight(
    val token: Long,
    val start: Offset,
    val end: Offset,
    val name: String,
    val kindLabel: String,
    val w: Dp,
    val h: Dp,
    /** 图片附件直接拿缓存里的缩略图飞，和格子里看到的是同一张 */
    val thumb: ImageBitmap? = null,
    /**
     * 目标附件的 id。飞行期间每帧用它去查目标格的实时矩形：
     * 数据层是乐观更新的，落点常在飞行这 200ms 里被上下卡片的高度变化带着走，
     * 用松手瞬间的死坐标就会「看着目标在动、幽灵直线飞到旧位置」——偶发的折线/错位。
     */
    val attId: String? = null
)

internal object DropFlightBus {
    var flight by mutableStateOf<DropFlight?>(null)

    fun launch(
        start: Offset,
        end: Offset,
        name: String,
        kind: String,
        thumb: ImageBitmap? = null,
        h: Dp = 92.dp,
        attId: String? = null
    ) {
        flight = DropFlight(
            token = System.nanoTime(),
            start = start,
            end = end,
            name = name,
            kindLabel = if (thumb != null) "IMG" else kind.uppercase().take(4),
            w = 72.dp,
            h = h,
            thumb = thumb,
            attId = attId
        )
    }
}

/**
 * 落位飞行的渲染：一个窗口级 Popup，从松手点直线飞到真实落点。
 * 只画 200ms，focusable = false，不抢触摸。
 */
@Composable
private fun DragOverlay(
    dndState: DragAndDropState<AttDrag>,
    dndPointer: State<Offset?>,
    thumbCache: Map<String, ImageBitmap>,
    attBounds: Map<String, Rect> = emptyMap(),
    modifier: Modifier = Modifier
) {
    var origin by remember { mutableStateOf(Offset.Zero) }
    val density = LocalDensity.current
    val w = 72.dp
    Box(modifier.onGloballyPositioned { origin = it.positionInRoot() }) {
        val f = DropFlightBus.flight
        if (f != null) {
            val p = remember(f.token) { Animatable(0f) }
            LaunchedEffect(f.token) {
                p.snapTo(0f)
                p.animateTo(1f, tween(200, easing = FastOutSlowInEasing))
                DropFlightBus.flight = null
            }
            val wPx = with(density) { f.w.toPx() }
            val hPx = with(density) { f.h.toPx() }
            // 目标格每帧取实时矩形：列表在落位后还会让位/滑动，死坐标会让飞行轨迹和格子错开。
            val liveEnd = f.attId?.let { attBounds[it]?.topLeft } ?: f.end
            val endX = liveEnd.x + wPx / 2f
            val endY = liveEnd.y + hPx / 2f
            val x = f.start.x + (endX - f.start.x) * p.value - origin.x - wPx / 2f
            val y = f.start.y + (endY - f.start.y) * p.value - origin.y - hPx / 2f
            GhostTile(f.name, f.kindLabel, f.thumb, f.w, f.h,
                Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) })
        } else {
            val dragged = dndState.draggedItem ?: return
            val pos = dndPointer.value ?: return
            val data = dragged.data
            val att = data.att ?: return
            val src = data.src
            val thumb = src?.let { thumbCache[it.itemId + "|" + att.id + "|" + it.eTag] }
            val h = 92.dp
            val wPx = with(density) { w.toPx() }
            val hPx = with(density) { h.toPx() }
            val x = pos.x - origin.x - wPx / 2f
            val y = pos.y - origin.y - hPx / 2f
            GhostTile(
                att.name,
                if (thumb != null) "IMG" else att.kind.uppercase().take(4),
                thumb, w, h,
                Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }
            )
        }
    }
}

@Composable
private fun GhostTile(
    name: String,
    kindLabel: String,
    thumb: ImageBitmap?,
    w: Dp,
    h: Dp,
    modifier: Modifier = Modifier
) {
    Box(
        modifier
            .size(w, h)
            .shadow(12.dp, RoundedCornerShape(10.dp))
            .clip(RoundedCornerShape(10.dp))
            .background(CardSoft),
        contentAlignment = Alignment.Center
    ) {
        if (thumb != null) {
            Image(bitmap = thumb, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(6.dp)) {
                Text(kindLabel, fontSize = 9.sp, color = Accent, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(2.dp))
                Text(name, fontSize = 8.sp, color = Fg, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            }
        }
    }
}


internal data class EditorState(
    val note: Note?,
    val text: String,
    val token: Long = 0L,
    val editMode: Boolean = false,
    /** 编辑态里选进来、但还没在保存时上传的本机文件。 */
    val pending: List<PendingPick> = emptyList(),
    /** 编辑态里标记移除、但还没在保存时写云端的旧附件。 */
    val removed: List<Att> = emptyList(),
    /** 保存失败等提示，显示在编辑页附件区，不靠被 Dialog 盖住的底部条。 */
    val status: String? = null
)

/**
 * 附件格的位置让位动画：布局完成时记下新位置，和上一次位置做差，
 * 先把自己画回旧位置，再滑到新位置。FlowRow 没有 LazyGrid 的 animateItem，
 * 但这样不用改布局，也能在删掉中间一格时让后面的格子滑过去。
 */
@Composable
private fun Modifier.attachmentPlacement(flipFrom: Offset? = null): Modifier {
    val scope = rememberCoroutineScope()
    // 纯观察值不要放进 mutableStateOf：onGloballyPositioned 每帧写 state 会反过来触发重组。
    val h = remember { object { var last: Offset? = null } }
    val shiftX = remember { Animatable(0f) }
    val shiftY = remember { Animatable(0f) }
    // 同一格只允许一条让位动画在跑：上一次的 snap/动画没结束就起新的，
    // 多个协程会互相抢 Animatable，视觉上就是来回抖/重影。
    val animJob = remember { object { var job: Job? = null } }
    // 跨重建 FLIP：attEpoch 重建后这一格是新实例，用重建前的窗口位置做一次初始位移。
    val flipState = remember { object { var applied = false } }
    return this
        .graphicsLayer {
            translationX = shiftX.value
            translationY = shiftY.value
        }
        .onGloballyPositioned { coords ->
            try {
                if (!flipState.applied && flipFrom != null) {
                    flipState.applied = true
                    val nowWin = coords.boundsInWindow().topLeft
                    val dx = (flipFrom.x - nowWin.x).coerceIn(-800f, 800f)
                    val dy = (flipFrom.y - nowWin.y).coerceIn(-800f, 800f)
                    h.last = coords.positionInParent()
                    if (abs(dx) > 0.5f || abs(dy) > 0.5f) {
                        animJob.job?.cancel()
                        animJob.job = scope.launch {
                            shiftX.snapTo(dx)
                            shiftY.snapTo(dy)
                            launch { shiftX.animateTo(0f, ATTACH_MOVE_SPEC) }
                            launch { shiftY.animateTo(0f, ATTACH_MOVE_SPEC) }
                        }
                    }
                    return@onGloballyPositioned
                }
                val pos = coords.positionInParent()
                val old = h.last
                h.last = pos
                if (old == null) return@onGloballyPositioned
                val dx = (old.x - pos.x).coerceIn(-600f, 600f)
                val dy = (old.y - pos.y).coerceIn(-600f, 600f)
                // 始终从「当前视觉位移 + 新差值」回 0：即使这次 dx=0，
                // 只要还有残留位移也要跑一次归零，绝不把格子永久停在半路。
                val need = abs(dx) > 0.5f || abs(dy) > 0.5f ||
                    abs(shiftX.value) > 0.5f || abs(shiftY.value) > 0.5f
                if (!need) return@onGloballyPositioned
                animJob.job?.cancel()
                animJob.job = scope.launch {
                    if (abs(dx) > 0.5f || abs(dy) > 0.5f) {
                        shiftX.snapTo((shiftX.value + dx).coerceIn(-800f, 800f))
                        shiftY.snapTo((shiftY.value + dy).coerceIn(-800f, 800f))
                    }
                    launch { shiftX.animateTo(0f, ATTACH_MOVE_SPEC) }
                    launch { shiftY.animateTo(0f, ATTACH_MOVE_SPEC) }
                }
            } catch (t: Throwable) {
                Diag.log("附件让位动画", t)
            }
        }
}

/**
 * 按 id 顺序摆放的附件流：组合顺序与摆放顺序解耦。
 *
 * 为什么不用 FlowRow：当前 Compose 版本里 FlowRow 对 keyed children 的顺序变化
 * 不会重新布局（数据已经换序，界面仍停在上一次），上一轮只能靠 key(attEpoch) 整区重建绕，
 * 代价是缩略图重载、手势节点重建、没有让位动画。
 * 这里每个子项带 Modifier.layoutId(id)，Layout 只按 order 重新 place：
 * 子项 composition 不重建，onGloballyPositioned 照常触发，FLIP 让位动画可以正常播。
 */
@Composable
private fun OrderedAttachmentFlow(
    order: List<String>,
    modifier: Modifier = Modifier,
    horizontalGap: Dp = 9.dp,
    verticalGap: Dp = 9.dp,
    content: @Composable () -> Unit
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val hGap = horizontalGap.roundToPx()
        val vGap = verticalGap.roundToPx()
        val maxW = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.minWidth
        val indexById = HashMap<String, Int>()
        measurables.forEachIndexed { i, m ->
            val id = (m.parentData as? LayoutIdParentData)?.layoutId
            if (id is String) indexById[id] = i
        }
        val orderIdx = ArrayList<Int>(measurables.size)
        val used = HashSet<Int>()
        order.forEach { id -> indexById[id]?.let { if (used.add(it)) orderIdx.add(it) } }
        measurables.indices.forEach { if (used.add(it)) orderIdx.add(it) }
        val measured = orderIdx.map { measurables[it].measure(Constraints(maxWidth = maxW)) }
        var x = 0
        var y = 0
        var rowH = 0
        val pos = measured.map { p ->
            if (x > 0 && x + p.width > maxW) {
                x = 0
                y += rowH + vGap
                rowH = 0
            }
            val at = IntOffset(x, y)
            x += p.width + hGap
            rowH = maxOf(rowH, p.height)
            at
        }
        val h = if (measured.isEmpty()) 0 else y + rowH
        layout(maxW.coerceAtLeast(0), h.coerceAtMost(constraints.maxHeight)) {
            measured.forEachIndexed { i, p -> p.place(pos[i].x, pos[i].y) }
        }
    }
}

/** 缩略图里的确认层：AttTile 和 PendingTile 共用，保证三处删除手感完全一样。 */
@Composable
private fun AttachmentDeleteConfirm(
    confirming: Boolean,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier
) {
    val a by animateFloatAsState(
        targetValue = if (confirming) 1f else 0f,
        animationSpec = tween(durationMillis = ATTACH_CONFIRM_MS, easing = FastOutSlowInEasing),
        label = "attConfirmA"
    )
    if (a > 0.01f) {
        Box(
            modifier
                .graphicsLayer {
                    alpha = a
                    scaleX = 0.94f + 0.06f * a
                    scaleY = 0.94f + 0.06f * a
                }
                .background(Color(0xF20B0F0D).copy(alpha = 0.95f * a)),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("删除？", fontSize = 10.sp, color = Fg.copy(alpha = 0.9f))
                Spacer(Modifier.height(5.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(
                        Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(Color(0x1FFFFFFF))
                            .semantics { contentDescription = "不删了" }
                            .combinedClickable(onClick = onCancel),
                        contentAlignment = Alignment.Center
                    ) { Text("✕", fontSize = 10.sp, color = Fg.copy(alpha = 0.8f)) }
                    Box(
                        Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(Danger.copy(alpha = 0.30f))
                            .border(1.dp, Danger.copy(alpha = 0.6f), CircleShape)
                            .semantics { contentDescription = "确认删除" }
                            .combinedClickable(onClick = onConfirm),
                        contentAlignment = Alignment.Center
                    ) { Text("✓", fontSize = 10.sp, color = Danger) }
                }
            }
        }
    }
}

internal fun stamp(ms: Long): String = if (ms <= 0L) "" else timeFmt.format(Date(ms))

/** 时间显示与桌面端 fmtStamp 对齐：今年内只给 MM-dd HH:mm。 */
internal fun Note.timeLabel(): String {
    val ms = if (updated > 0L) updated else created
    if (ms <= 0L) return ""
    val dt = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
    val today = LocalDate.now()
    val d = dt.toLocalDate()
    val hm = String.format(Locale.CHINA, "%02d:%02d", dt.hour, dt.minute)
    return when {
        d == today -> "今天 $hm"
        d == today.minusDays(1) -> "昨天 $hm"
        d.year == today.year -> String.format(Locale.CHINA, "%02d-%02d %s", d.monthValue, d.dayOfMonth, hm)
        else -> String.format(Locale.CHINA, "%d-%02d-%02d", d.year, d.monthValue, d.dayOfMonth)
    }
}

/** 卡片左侧那条颜色，桌面端是 note.color（#RRGGBB）。 */
internal fun colorOf(hex: String): Color? = runCatching {
    val h = hex.trim().removePrefix("#")
    if (h.length != 6) return null
    Color(0xFF000000L or h.toLong(16))
}.getOrNull()

/* ------------------------------ 根界面 ------------------------------ */

/**
 * 列表惯性滑动降速：把抛出的初速度压到 0.80 —— 比默认跟手一些，但不会一甩就飞出去十几条。
 * 手指拖动的 1:1 跟手不变。
 */
@Composable
private fun rememberSlowerFling(): FlingBehavior {
    val base = ScrollableDefaults.flingBehavior()
    val holder = remember { arrayOfNulls<FlingBehavior>(1) }
    holder[0] = base
    // 对象本身必须跨重组稳定：否则 HomePane 一重组（例如滚动超过 140px 显示「回到顶部」），
    // 就会换一个 FlingBehavior，正在跑的惯性被打断，手感就是一顿一顿的。
    return remember {
        object : FlingBehavior {
            override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
                return with(holder[0]!!) {
                    this@performFling.performFling(initialVelocity * 0.80f)
                }
            }
        }
    }
}

/**
 * 连续滚到目标项：起步加速 → 巡航 → 按剩余距离自动减速，全程一条运动，没有分段交接。
 *
 * 为什么不用 animateScrollToItem：它离目标超过 100 项会瞬移 100 项（NumberOfItemsToTeleport）；
 * 分段调用它绕开瞬移，又会在每段交接处停一下（用户说的「固定位置卡一下」）。
 * 这里每帧按剩余距离重算速度：v = sqrt(2a·剩余)，越近越慢，最后自然停在目标上。
 * 手指一碰会以更高优先级取消，和系统滚动一致。
 */
private suspend fun scrollToItemSmooth(state: LazyListState, index: Int) {
    if (state.firstVisibleItemIndex == index && state.firstVisibleItemScrollOffset == 0) return
    val forward = index > state.firstVisibleItemIndex
    val vMax = 52_000f      // 巡航速度 px/s（比上一版快约 70%）
    val accel = 200_000f    // 起步加速度 px/s²
    val brake = 60_000f     // 刹车减速度 px/s²：越大越早开始减速
    var speed = 0f
    var last = withFrameNanos { it }
    var frames = 0
    while (frames++ < 900) {
        val now = withFrameNanos { it }
        val dt = ((now - last) / 1e9f).coerceIn(0f, 0.05f)
        last = now
        val f = state.firstVisibleItemIndex
        val o = state.firstVisibleItemScrollOffset
        if (f == index && o == 0) return
        val vis = state.layoutInfo.visibleItemsInfo
        val avg = if (vis.isEmpty()) 320f else vis.sumOf { it.size }.toFloat() / vis.size
        val remaining = if (forward) (index - f) * avg - o else (f - index) * avg + o
        if (remaining <= 1f) {
            state.scrollToItem(index)
            return
        }
        val want = minOf(vMax, kotlin.math.sqrt(2f * brake * remaining))
        speed = if (speed < want) minOf(want, speed + accel * dt) else want
        val step = speed * dt
        if (step < 0.5f) continue
        val consumed = state.scrollBy(if (forward) step else -step)
        if (abs(consumed) < step - 1f) {
            // 顶到列表头/尾
            state.scrollToItem(index)
            return
        }
    }
    state.scrollToItem(index)
}

@Composable
internal fun SuijiApp(
    phase: Phase,
    email: String,
    notes: List<Note>,
    trashNotes: List<Note>,
    /** 回收站里的附件（宿主 + 附件），跟着 note 的 `removed` 数组走。 */
    trashAtts: List<TrashAtt> = emptyList(),
    trashOpen: Boolean,
    purgeTarget: Note?,
    busy: Boolean,
    refreshing: Boolean,
    /** 下拉刷新结果，显示在标题栏；null 表示当前没有结果提示。 */
    refreshNotice: String? = null,
    refreshNoticeError: Boolean = false,
    labels: NotesRepo.Labels,
    /** 分类条长按拖动后写回新的 order（和桌面共用同一份 labels.json） */
    onLabelOrder: (List<Int>) -> Unit = {},
    /** 预览里缺原图/视频时直接取，不再问「超过 200MB 要不要下」——用户都已经打开它了。 */
    onPrefetchMedia: (Note, Att) -> Unit = { _, _ -> },
    syncLoaded: Int,
    syncTotal: Int,
    /** 附件下载进度（按附件 id）：只驱动那个文件格里的圆环，不在顶部挂条。 */
    dlProgress: Map<String, AttDl>,
    /** 大图查看器要原图：已缓存就解码缓存文件，没有返回 null（此时用缩略图占位 + 触发下载） */
    loadFullImage: (Note, Att) -> ImageBitmap? = { _, _ -> null },
    /** 预览里放视频要本地文件：已缓存就返回 File，没有返回 null（由查看器触发下载） */
    loadVideoFile: (Note, Att) -> java.io.File? = { _, _ -> null },
    /** 缓存变化计数：附件下完会 +1，查看器据此重新取原图 */
    attVersion: Int = 0,
    isAttCached: (Note, Att) -> Boolean,
    onDownloadAtt: (Note, Att) -> Unit,
    onCancelDownload: (Note, Att) -> Unit,
    banner: String?,
    clipboardLink: String? = null,
    clipboardLinkToken: Long = 0L,
    onClipboardLinkAdd: (String) -> Unit = {},
    onClipboardLinkDismiss: () -> Unit = {},
    editor: EditorState?,
    deleteTarget: Note?,
    viewer: Pair<Note, String>?,
    snackbar: String?,
    snackbarToken: Int,
    snackbarUndo: Boolean,
    onLogin: () -> Unit,
    onRefresh: () -> Unit,
    onLogout: () -> Unit,
    onDismissBanner: () -> Unit,
    onCreate: (String) -> Unit,
    onOpen: (Note) -> Unit,
    onEdit: (Note) -> Unit,
    onPin: (Note) -> Unit,
    onDone: (Note) -> Unit,
    onColor: (Note, String) -> Unit,
    onDeleteRequest: (Note) -> Unit,
    onDeleteConfirm: () -> Unit,
    onDeleteCancel: () -> Unit,
    onOpenTrash: () -> Unit,
    /** 右上角头像 → 个人中心 / 设置 */
    onOpenProfile: () -> Unit = {},
    /** 用户头像（自己选的那张）；为空时用账号首字母占位 */
    avatar: ImageBitmap? = null,
    onCloseTrash: () -> Unit,
    onRestoreTrash: (Note) -> Unit,
    /** 回收站里恢复一个附件 */
    onRestoreTrashAtt: (Note, Att) -> Unit = { _, _ -> },
    /** 回收站里彻底删除一个附件 */
    onPurgeTrashAtt: (Note, Att) -> Unit = { _, _ -> },
    onPurgeRequest: (Note) -> Unit,
    onPurgeConfirm: () -> Unit,
    onPurgeCancel: () -> Unit,
    emptyConfirm: Boolean,
    onEmptyRequest: () -> Unit,
    onEmptyConfirm: () -> Unit,
    onEmptyCancel: () -> Unit,
    batchMode: Boolean,
    selected: Set<String>,
    onSelect: (Note) -> Unit,
    onBatchExit: () -> Unit,
    onBatchAll: () -> Unit,
    /** 头部「批量编辑」进入多选（与 onBatchExit 成对） */
    onBatchEnter: () -> Unit = {},
    onBatchStatus: (Int) -> Unit,
    onBatchColorPick: (String) -> Unit,
    onBatchDelete: () -> Unit,
    onBatchCleanRequest: () -> Unit,
    cleanConfirm: Boolean,
    onCleanConfirm: () -> Unit,
    onCleanCancel: () -> Unit,
    /** 卡片上「附件管理模式」里确认删除：直接删，不再走弹窗确认（确认已经在缩略图里做过） */
    onAttDeleteNow: (Note, Att) -> Unit = { _, _ -> },
    /** 编辑页里标记移除旧附件：只改 EditorState.removed，点保存才写云端 */
    onStageAttRemove: (Att) -> Unit = {},
    /** 编辑页里移除还没上传的新附件：只改 EditorState.pending */
    onRemovePending: (PendingPick) -> Unit = {},
    uploading: Boolean,
    onAddPicked: (Uri) -> Unit,
    /** 输入框加号：选完文件交给上层复制进草稿目录（占位，不立刻建卡片） */
    onPickFiles: (List<Uri>) -> Unit = {},
    /** 草稿：文字 + 占位附件由 Activity 持有并持久化 */
    composerPrefillFocus: Boolean = true,
    /** 分享/新建后滚到新卡并闪一下：itemId + 一次性 token */
    newNoteSignal: Pair<String, Long>? = null,
    draftPicks: List<DraftPick> = emptyList(),
    onDraftText: (String) -> Unit = {},
    onRemovePick: (String) -> Unit = {},
    onReorderPicks: (List<DraftPick>) -> Unit = { _ -> },
    onReorderDone: () -> Unit = {},
    onClearDraft: () -> Unit = {},
    onCommitDraft: (String) -> Unit = { _ -> },
    /** 超过 200MB 的附件：点下载后要再确认一次 */
    dlConfirm: Pair<Note, Att>? = null,
    onDownloadConfirm: () -> Unit = {},
    onDownloadCancel: () -> Unit = {},
    sortMode: Boolean,
    onSortEnter: () -> Unit,
    onSortDone: (List<Note>) -> Unit,
    onSortCancel: () -> Unit,
    composerPrefill: String,
    composerPrefillToken: Long,
    onOpenMedia: (Note, String) -> Unit,
    onOpenFile: (Note, Att) -> Unit,
    /** 附件管理态把附件拖到另一条待办；index = 插到目标卡的第几位（-1 追加到末尾） */
    onMoveAttachment: (Note, Note, Att, Int) -> Boolean = { _, _, _, _ -> false },
    /** 附件管理态在卡片内重排附件顺序 */
    onReorderAttachments: (Note, List<String>) -> Unit = { _, _ -> },
    onCloseViewer: () -> Unit,
    onSave: (String, String?) -> Unit,
    onEditorClose: () -> Unit,
    onUndo: () -> Unit,
    onCopyText: (String) -> Unit,
    onOpenLink: (String) -> Unit = {},
    loadThumb: (Note, String) -> ByteArray?
) {
    val snackbarHost = remember { SnackbarHostState() }
    // 批量改颜色用的是同一个色板；这里的「当前色」在批量场景下没有意义，传空即可
    var batchColorOpen by remember { mutableStateOf(false) }

    // 退到后台 / 回桌面 / 被系统回收前，统一把 Compose 的焦点收掉。
    // 只靠 Activity 的 currentFocus.clearFocus() 不够：Compose 的 BasicTextField 自己维护焦点状态，
    // 回来时会把光标和键盘一起恢复，表现就是「退出再进光标还在闪」。
    val rootFocus = LocalFocusManager.current
    val rootLifecycle = LocalLifecycleOwner.current
    DisposableEffect(rootLifecycle) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                rootFocus.clearFocus(force = true)
            }
        }
        rootLifecycle.lifecycle.addObserver(obs)
        onDispose { rootLifecycle.lifecycle.removeObserver(obs) }
    }

    LaunchedEffect(snackbarToken) {
        val msg = snackbar ?: return@LaunchedEffect
        snackbarHost.currentSnackbarData?.dismiss()
        // 桌面 .hint 默认 1800ms 就收；带「撤销」的给到 2200ms，够按一次就够。
        // 之前是 Long（10 秒），太长了，而且横贯整条底部会压住卡片左右两边的置顶/完成钮。
        val hideJob = launch {
            delay(if (snackbarUndo) 2200L else 1500L)
            snackbarHost.currentSnackbarData?.dismiss()
        }
        val r = snackbarHost.showSnackbar(
            message = msg,
            actionLabel = if (snackbarUndo) "撤销" else null,
            duration = SnackbarDuration.Indefinite
        )
        hideJob.cancel()
        if (r == SnackbarResult.ActionPerformed && snackbarUndo) onUndo()
    }

    LaunchedEffect(clipboardLink, clipboardLinkToken) {
        val shown = clipboardLink ?: return@LaunchedEffect
        delay(5000)
        if (clipboardLink == shown) onClipboardLinkDismiss()
    }

    Box(Modifier.fillMaxSize().background(Bg)) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding()
                // 回收站/编辑页盖在上面时，把下层的可访问性信息清掉，读屏不会念出看不见的列表
                .then(if (trashOpen) Modifier.clearAndSetSemantics {} else Modifier)
        ) {
            // 登录/启动阶段的报错才贴在最上面（那时候还没有输入框和列表）；
            // 进入主界面后，提示条一律挪到输入框和第一条待办之间（见 HomePane）
            if (phase != Phase.READY) banner?.let { msg -> Banner(msg, onDismissBanner) }
            when (phase) {
                Phase.BOOT -> Unit
                Phase.LOGIN -> LoginView(busy, onLogin)
                Phase.READY -> HomePane(
                    email = email,
                    notes = notes,
                    // 回收站里的附件也算数：只有附件在回收站时，入口也得露出来
                    trashCount = trashNotes.size + trashAtts.size,
                    busy = busy,
                    refreshing = refreshing,
                    refreshNotice = refreshNotice,
                    refreshNoticeError = refreshNoticeError,
                    labels = labels,
                    onLabelOrder = onLabelOrder,
                    onPrefetchMedia = onPrefetchMedia,
                    syncLoaded = syncLoaded,
                    syncTotal = syncTotal,
                    dlProgress = dlProgress,
                    isAttCached = isAttCached,
                    onDownloadAtt = onDownloadAtt,
                    onCancelDownload = onCancelDownload,
                    onRefresh = onRefresh,
                    onLogout = onLogout,
                    onCreate = onCreate,
                    onOpen = onOpen,
                    onEdit = onEdit,
                    onPin = onPin,
                    onDone = onDone,
                    onColor = onColor,
                    onDeleteRequest = onDeleteRequest,
                    onOpenTrash = onOpenTrash,
                    onOpenMedia = onOpenMedia,
                    onOpenFile = onOpenFile,
                    onMoveAttachment = onMoveAttachment,
                    onReorderAttachments = onReorderAttachments,
                    onCopyText = onCopyText,
                    onOpenLink = onOpenLink,
                    loadThumb = loadThumb,
                    batchMode = batchMode,
                    selected = selected,
                    onSelect = onSelect,
                    onBatchExit = onBatchExit,
                    onBatchAll = onBatchAll,
                    onBatchEnter = onBatchEnter,
                    onOpenProfile = onOpenProfile,
                    avatar = avatar,
                    avatarLetter = email.substringBefore('@').take(1).uppercase(),
                    onBatchStatus = onBatchStatus,
                    onBatchColor = { batchColorOpen = true },
                    onBatchDelete = onBatchDelete,
                    onBatchClean = onBatchCleanRequest,
                    doneCount = notes.count { it.status == 1 },
                    sortMode = sortMode,
                    onSortEnter = onSortEnter,
                    onSortDone = onSortDone,
                    onSortCancel = onSortCancel,
                    prefill = composerPrefill,
                    prefillToken = composerPrefillToken,
                    prefillFocus = composerPrefillFocus,
                    newNoteSignal = newNoteSignal,
                    draftPicks = draftPicks,
                    onDraftText = onDraftText,
                    onRemovePick = onRemovePick,
                    onReorderPicks = onReorderPicks,
                    onReorderDone = onReorderDone,
                    onClearDraft = onClearDraft,
                    onCommitDraft = onCommitDraft,
                    banner = banner,
                    onDismissBanner = onDismissBanner,
                    onAttDeleteNow = onAttDeleteNow,
                    onPickFiles = onPickFiles,
                )
            }
        }

        // 编辑不再是「进另一个页面」，就在列表上盖一张大窗（跟桌面端那个编辑面一个意思）
        if (editor != null) {
            Dialog(
                onDismissRequest = { },
                // decorFitsSystemWindows = false：让这张窗自己吃 IME inset。
                // 之前没开，系统又把窗口高度按「可用区」缩了一次，safeDrawingPadding 再压一次，
                // 键盘和附件之间就永远留着一截黑缝（实测 ≈48dp）。现在窗口铺到屏幕底，
                // 只由 EditorPage 内部的 safeDrawingPadding 把内容顶到键盘上沿 —— 一层，不叠加。
                properties = DialogProperties(
                    usePlatformDefaultWidth = false,
                    decorFitsSystemWindows = false
                )
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 0.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        color = Bg,
                        shape = RoundedCornerShape(18.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, LineSoft),
                        shadowElevation = 18.dp
                    ) {
                        // fillMaxSize（原 0.94f）：卡片底直接贴屏幕底，键盘弹出时被 IME inset 顶上去，
                        // 附件区就贴在键盘工具条上沿，中间不再留那 40dp 的空档。
                        Box(Modifier.fillMaxSize()) {
                            editor?.let { st ->
                                EditorPage(
                                    state = st,
                                    busy = busy,
                                    onClose = onEditorClose,
                                    onSave = onSave,
                                    onEdit = { st.note?.let(onEdit) },
                                    onDelete = { n -> onDeleteRequest(n) },
                                    onOpenFile = onOpenFile,
                                    onOpenLink = onOpenLink,
                                    onOpenMedia = onOpenMedia,
                                    onPin = onPin,
                                    onDone = onDone,
                                    onColor = onColor,
                                    onStageRemove = onStageAttRemove,
                                    onRemovePending = onRemovePending,
                                    uploading = uploading,
                                    onAddPicked = onAddPicked,
                                    loadThumb = loadThumb,
                                    dlProgress = dlProgress,
                                    isAttCached = isAttCached,
                                    onDownloadAtt = onDownloadAtt,
                                    onCancelDownload = onCancelDownload,
                                )
                            }
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = trashOpen,
            enter = slideInHorizontally(animationSpec = tween(220)) { it } + fadeIn(tween(160)),
            exit = slideOutHorizontally(animationSpec = tween(200)) { it } + fadeOut(tween(140))
        ) {
            TrashPage(
                notes = trashNotes,
                atts = trashAtts,
                busy = busy,
                onClose = onCloseTrash,
                onRestore = onRestoreTrash,
                onRestoreAtt = onRestoreTrashAtt,
                onPurgeAtt = onPurgeTrashAtt,
                onPurge = onPurgeRequest,
                onEmpty = onEmptyRequest
            )
        }

        SnackbarHost(
            hostState = snackbarHost,
            modifier = Modifier.align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 24.dp)
        ) { data ->
            // 所有 showTip 共用这一处；抬离系统导航栏，再留 24dp，别贴着屏幕最底边。
            // 桌面 .hint：居中小胶囊（padding 6×14、圆角 14、11.5px），不横贯整条底边，
            // 这样卡片左右两侧的「置顶 / 标记完成」圆钮不会被压住。
            Surface(
                color = Color(0xFF1B2420),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, Color(0xFF2E3A34))
            ) {
                Row(
                    Modifier
                        .widthIn(max = 340.dp)
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        data.visuals.message,
                        color = Fg,
                        fontSize = 11.5.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    data.visuals.actionLabel?.let { label ->
                        Text(
                            label,
                            color = Accent,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(start = 12.dp)
                                .combinedClickable(onClick = { data.performAction() })
                                .padding(vertical = 4.dp, horizontal = 2.dp)
                        )
                    }
                }
            }
        }

        // 进入 App 时剪贴板里有链接：底部弱提示条，5 秒自动收；不挡输入、不弹窗。
        AnimatedVisibility(
            visible = clipboardLink != null && editor == null && !trashOpen,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, bottom = 72.dp),
            enter = slideInVertically(animationSpec = tween(200)) { it } + fadeIn(tween(160)),
            exit = slideOutVertically(animationSpec = tween(180)) { it } + fadeOut(tween(140))
        ) {
            val link = clipboardLink ?: return@AnimatedVisibility
            Surface(
                color = Color(0xF21B1B1B),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, LineSoft),
                shadowElevation = 10.dp
            ) {
                Row(
                    Modifier
                        .widthIn(max = 560.dp)
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(Accent.copy(alpha = 0.85f))
                    )
                    Spacer(Modifier.width(9.dp))
                    Text(
                        "剪贴板里有链接，要存成待办吗？",
                        color = Fg,
                        fontSize = 12.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        "存成待办",
                        color = Accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .padding(start = 10.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .combinedClickable { onClipboardLinkAdd(link) }
                            .padding(horizontal = 6.dp, vertical = 5.dp)
                    )
                    Text(
                        "先不用",
                        color = Sub,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .padding(start = 4.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .combinedClickable { onClipboardLinkDismiss() }
                            .padding(horizontal = 6.dp, vertical = 5.dp)
                    )
                }
            }
        }

        // App 内链接查看器（设置里选了「在 App 内打开」时走这里）
        LinkViewerUrl?.let { url ->
            LinkViewer(url) { LinkViewerUrl = null }
        }

        deleteTarget?.let { n ->
            ConfirmDeleteDialog(
                preview = NotesRepo.preview(n.display.ifBlank { n.text }, 60)
                    .ifBlank { n.attSummary.ifBlank { "（空笔记）" } },
                onCancel = onDeleteCancel,
                onConfirm = onDeleteConfirm
            )
        }

        purgeTarget?.let { n ->
            ConfirmPurgeDialog(
                preview = NotesRepo.preview(n.display.ifBlank { n.text }, 60)
                    .ifBlank { n.attSummary.ifBlank { "（空笔记）" } },
                onCancel = onPurgeCancel,
                onConfirm = onPurgeConfirm
            )
        }

        if (emptyConfirm) {
            ConfirmEmptyTrashDialog(
                count = trashNotes.size,
                onCancel = onEmptyCancel,
                onConfirm = onEmptyConfirm
            )
        }

        if (cleanConfirm) {
            ConfirmCleanDialog(
                count = notes.count { it.status == 1 },
                onCancel = onCleanCancel,
                onConfirm = onCleanConfirm
            )
        }

        dlConfirm?.let { (n, a) ->
            ConfirmDownloadDialog(
                name = a.name,
                size = a.size,
                onCancel = onDownloadCancel,
                onConfirm = onDownloadConfirm
            )
        }

        if (batchColorOpen) {
            ColorPickerDialog(
                current = "",
                onDismiss = { batchColorOpen = false },
                onPick = { hex -> batchColorOpen = false; onBatchColorPick(hex) }
            )
        }

        viewer?.let { (n, attId) ->
            ImageViewer(
                note = n,
                startAttId = attId,
                loadThumb = loadThumb,
                loadFull = loadFullImage,
                loadVideoFile = loadVideoFile,
                dlOf = { a -> dlProgress[a.id] },
                onNeed = { note2, a -> onPrefetchMedia(note2, a) },
                tick = attVersion,
                onClose = onCloseViewer
            )
        }
    }
}

@Composable
internal fun SuijiTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Accent,
            onPrimary = Color(0xFF06120E),
            background = Bg,
            onBackground = Fg,
            surface = Bg,
            onSurface = Fg,
            surfaceVariant = Color(0xFF141715),
            onSurfaceVariant = Sub
        ),
        content = content
    )
}

@Composable
private fun LoginView(busy: Boolean, onLogin: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 26.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier.size(56.dp).background(Color(0x1A4FBF95), RoundedCornerShape(15.dp)),
            contentAlignment = Alignment.Center
        ) { Text("随", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Accent) }
        Spacer(Modifier.height(16.dp))
        Text("随记", fontSize = 26.sp, fontWeight = FontWeight.SemiBold, color = Fg)
        Spacer(Modifier.height(4.dp))
        Text("手机端 · 直连 OneDrive", fontSize = 12.sp, color = Sub)
        Spacer(Modifier.height(22.dp))
        Text(
            "用你自己的微软账户登录，\n读写「文档/数据/随记」里的笔记。\n不需要电脑开机，也不需要服务器。",
            fontSize = 12.5.sp,
            lineHeight = 20.sp,
            color = Sub,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(26.dp))
        Button(
            onClick = onLogin,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().height(48.dp),
            shape = RoundedCornerShape(11.dp)
        ) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(16.dp), Color(0xFF06120E), strokeWidth = 2.dp)
            } else {
                Text("用 Microsoft 账户登录", fontSize = 14.sp)
            }
        }
        Spacer(Modifier.height(10.dp))
        Text("会跳到微软官方登录页，随记拿不到你的密码", fontSize = 11.sp, color = Faint)
    }
}

/* ------------------------------ 主界面 ------------------------------ */

/** 字节数按 MB 显示，过 10MB 就不再带小数，省得进度条旁边的字每秒跳长度。 */
private fun mb(bytes: Long): String {
    if (bytes <= 0L) return "0"
    val m = bytes / 1024.0 / 1024.0
    return if (m >= 10) String.format("%.0f", m) else String.format("%.1f", m)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomePane(
    email: String,
    notes: List<Note>,
    trashCount: Int,
    busy: Boolean,
    refreshing: Boolean,
    refreshNotice: String? = null,
    refreshNoticeError: Boolean = false,
    syncLoaded: Int,
    syncTotal: Int,
    /** 附件下载进度（按附件 id）：只驱动那个文件格里的圆环，不在顶部挂条。 */
    dlProgress: Map<String, AttDl>,
    isAttCached: (Note, Att) -> Boolean,
    onDownloadAtt: (Note, Att) -> Unit,
    onCancelDownload: (Note, Att) -> Unit,
    onRefresh: () -> Unit,
    onLogout: () -> Unit,
    onCreate: (String) -> Unit,
    onOpen: (Note) -> Unit,
    onEdit: (Note) -> Unit,
    onPin: (Note) -> Unit,
    onDone: (Note) -> Unit,
    onColor: (Note, String) -> Unit,
    onDeleteRequest: (Note) -> Unit,
    onOpenTrash: () -> Unit,
    onOpenMedia: (Note, String) -> Unit,
    onOpenFile: (Note, Att) -> Unit,
    onMoveAttachment: (Note, Note, Att, Int) -> Boolean = { _, _, _, _ -> false },
    onReorderAttachments: (Note, List<String>) -> Unit = { _, _ -> },
    onCopyText: (String) -> Unit,
    onOpenLink: (String) -> Unit = {},
    loadThumb: (Note, String) -> ByteArray?,
    batchMode: Boolean,
    selected: Set<String>,
    onSelect: (Note) -> Unit,
    onBatchExit: () -> Unit,
    onBatchAll: () -> Unit,
    onBatchStatus: (Int) -> Unit,
    onBatchColor: () -> Unit,
    onBatchDelete: () -> Unit,
    onBatchClean: () -> Unit,
    doneCount: Int,
    labels: NotesRepo.Labels,
    /** 分类条长按拖动后写回新的 order（和桌面共用同一份 labels.json） */
    onLabelOrder: (List<Int>) -> Unit = {},
    /** 预览里缺原图/视频时直接取，不弹大文件确认 */
    onPrefetchMedia: (Note, Att) -> Unit = { _, _ -> },
    sortMode: Boolean,
    /** 头部「批量编辑」按钮：进入多选（桌面端标题栏的 BtnBatch） */
    onBatchEnter: () -> Unit = {},
    /** 右上角头像 → 个人中心/设置 */
    onOpenProfile: () -> Unit = {},
    /** 用户头像；为空时头部显示账号首字母 */
    avatar: ImageBitmap? = null,
    avatarLetter: String = "",
    onSortEnter: () -> Unit,
    onSortDone: (List<Note>) -> Unit,
    onSortCancel: () -> Unit,
    prefill: String = "",
    prefillToken: Long = 0L,
    /** 恢复草稿时只填字、不弹键盘（系统分享才聚焦） */
    prefillFocus: Boolean = true,
    /** 分享/新建后滚到新卡并闪一下：itemId + 一次性 token */
    newNoteSignal: Pair<String, Long>? = null,
    /** 输入框草稿：还没提交的占位附件，由 Activity 持有并持久化 */
    draftPicks: List<DraftPick> = emptyList(),
    onDraftText: (String) -> Unit = {},
    onPickFiles: (List<Uri>) -> Unit = {},
    onRemovePick: (String) -> Unit = {},
    onReorderPicks: (List<DraftPick>) -> Unit = { _ -> },
    onReorderDone: () -> Unit = {},
    onClearDraft: () -> Unit = {},
    onCommitDraft: (String) -> Unit = { _ -> },
    /** 报错提示条：进主界面后落在输入框和第一条待办之间，不再压到标题栏上面 */
    banner: String? = null,
    onDismissBanner: () -> Unit = {},
    /** 卡片附件管理模式里的「确认删除」：已经内嵌确认过，直接删 */
    onAttDeleteNow: (Note, Att) -> Unit = { _, _ -> }
) {
    var input by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var limit by remember { mutableIntStateOf(60) }
    val state: LazyListState = rememberLazyListState()
    val listFling = rememberSlowerFling()
    // 缩略图缓存：key(attEpoch) 重建附件区时直接用缓存，不重新解码，避免「整区闪一下」。
    val thumbCache = remember { HashMap<String, ImageBitmap>() }
    // 落位飞行期间先藏起目标格：数据已经乐观写入，但视觉上等飞行块落地再显示，
    // 否则「占位区马上冒出图标、飞行块才飞过去」——用户明确反馈过这个顺序不对。
    var dropHiddenKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    // 跨列表附件拖拽：所有卡片共用一个状态，卡内 reorderableItem + 卡片 dropTarget。
    val dndState = rememberDragAndDropState<AttDrag>(dragAfterLongPress = false, requireFirstDownUnconsumed = false)
    // 拖拽中的指针（root 坐标）：跨卡落位要按「手指压在哪一格」算插入位置。
    // 库只在被拖那一格的祖先链上收事件，目标卡根本不在命中链里，所以列表层自己记一份。
    val dndPointer = remember { mutableStateOf<Offset?>(null) }
    var dndRootCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    // 跨重建 FLIP：重建前记下各格窗口位置，新格子第一次布局时从旧位置滑到新位置。
    var attFlipFrom by remember { mutableStateOf<Map<String, Offset>>(emptyMap()) }
    LaunchedEffect(attFlipFrom) {
        if (attFlipFrom.isNotEmpty()) {
            delay(900)
            attFlipFrom = emptyMap()
        }
    }
    // 分类条已经改成列表里的第一格：跟着 LazyColumn 一起滚，不再需要自定义折叠/露出比例。
    val composerFocus = remember { FocusRequester() }
    // 点列表/卡片时主动收掉输入框焦点：不然光标会一直在输入框里闪，而用户已经去做别的事了
    val focusManager = LocalFocusManager.current
    // 输入框在窗口里的矩形 + 列表容器在窗口里的原点：用来判断这一下点在输入框里还是别处
    var composerRect by remember { mutableStateOf(Rect.Zero) }
    var listWinOrigin by remember { mutableStateOf(Offset.Zero) }

    // 排序模式：标题栏「排序」和「长按卡片」都能进。长按进来的这一份由本地托管，
    // 目的是让「按住 → 直接拖」是同一串手势事件，中途换模式不会把手指甩掉。
    var localSort by remember { mutableStateOf(false) }
    val sorting = sortMode || localSort



    // 桌面端行为：输入框里打的字就是筛选词（110ms 防抖），Enter 新建
    LaunchedEffect(input) {
        val v = input.trim()
        if (v.isEmpty()) query = "" else {
            delay(110)
            query = v
        }
    }

    // 系统分享进来的文字：塞进输入框并聚焦；草稿恢复只填字，不弹键盘
    LaunchedEffect(prefillToken) {
        if (prefillToken == 0L || prefill.isBlank()) return@LaunchedEffect
        input = prefill
        query = ""
        if (prefillFocus) runCatching { composerFocus.requestFocus() }
    }

    // 顶部优先级筛选条（桌面 .fstrip 的手机形态，参数照 style.css）：
    // 键 = null(全部) / "__none__"(未设) / 颜色 hex。名字来自云端 随记/labels.json（与桌面同一份），
    // 所以这里画出来就是电脑上那条「全部 · 重要 · 工作 · 开发 · 日常 · 未设」。
    var colorFilter by remember { mutableStateOf<String?>(null) }
    val strip = remember(labels) {
        val rows = ArrayList<Pair<String, String>>()
        // order 可能来自云端旧数据、长度不全：把落下的色位补在后面，保证每个起了名的分类都出现，
        // 不然那个分类连 chip 都没有，更谈不上拖动排序
        val ord = labels.order + (0..9).filter { it !in labels.order }
        for (i in ord) {
            val nm = labels.names.getOrElse(i) { "" }.trim()
            if (nm.isEmpty()) continue
            val hex = NOTE_COLORS.getOrElse(i) { "" }
            if (hex.isEmpty()) continue
            rows.add(hex to nm)
        }
        rows
    }
    val hasNone = notes.any { it.color.isBlank() }
    LaunchedEffect(strip, hasNone, colorFilter) {
        val f = colorFilter ?: return@LaunchedEffect
        // 桌面 renderStrip：正在筛的名字被改名清空了就没有对应 chip —— 直接回「全部」
        if (f == "__none__") {
            if (!hasNone) colorFilter = null
        } else if (strip.none { it.first.equals(f, true) }) {
            colorFilter = null
        }
    }

    val filtered = remember(notes, query, colorFilter) {
        val byColor = when (colorFilter) {
            null -> notes
            "__none__" -> notes.filter { it.color.isBlank() }
            else -> notes.filter { it.color.trim().equals(colorFilter, true) }
        }
        val q = query.trim()
        if (q.isEmpty()) byColor else byColor.filter { n ->
            n.display.contains(q, true) ||
                n.text.contains(q, true) ||
                n.attSummary.contains(q, true) ||
                n.atts.any { it.name.contains(q, true) }
        }
    }

    LaunchedEffect(query) { limit = 60 }

    val sections = remember(filtered) {
        listOf(
            filtered.filter { it.status != 1 && it.pinned },
            filtered.filter { it.status != 1 && !it.pinned },
            filtered.filter { it.status == 1 }
        ).filter { it.isNotEmpty() }
    }

    // 平铺后的顺序（只跟分区和 limit 有关）：缓存住，别每次重组都重铺一遍 148 条的列表
    val idleRows = remember(sections, limit) { sections.flatMap { it.take(limit) } }

    // 分享/新建落点：滚到新卡那一格并闪一下。等 idleRows 里真的出现这条（分享是异步落库的）再滚。
    var flashNoteId by remember { mutableStateOf<String?>(null) }
    // 置顶后要滚到的那条：等它真的移到置顶区、idleRows 重排完成后再滚一次，
    // 避免「先滚到旧位置、停一下、再被重排带到顶上」的两段式。

    val flashTokenSeen = remember { object { var token = 0L } }
    LaunchedEffect(newNoteSignal, idleRows) {
        val sig = newNoteSignal ?: return@LaunchedEffect
        if (sig.second == flashTokenSeen.token) return@LaunchedEffect
        val idx = idleRows.indexOfFirst { it.itemId == sig.first }
        if (idx < 0) return@LaunchedEffect
        flashTokenSeen.token = sig.second
        // +1 是列表最上面的输入框；banner 存在时会差一格，但仍会把新卡滚进视口
        state.animateScrollToItem((idx + 1).coerceAtLeast(0))
        flashNoteId = sig.first
        delay(1800)
        if (flashNoteId == sig.first) flashNoteId = null
    }

    // 「已完成」区在列表里的起始下标（composer 占 1 格）。用来决定「跳到已完成」要不要出现。
    val doneStart = remember(sections) {
        var i = 1
        var found = -1
        sections.forEach { list ->
            if (found < 0 && list.firstOrNull()?.status == 1) found = i
            i += list.size
        }
        found
    }

    // 桌面端：滚动超过 140px 才露出悬浮钮
    val showTop by remember {
        derivedStateOf { state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > 140 }
    }
    // 「跳到已完成」在不在：必须用 derivedStateOf 包起来。
    // 以前是把 layoutInfo 直接读在组合里 —— layoutInfo 每帧都变（滚动偏移在变），
    // 于是整页（连同所有可见卡片）每帧重组一次，实测滑动的 50 分位耗时 29ms。
    // 现在只有「跨过 doneStart 这条线」时这个 Bool 才翻，重组次数从每帧一次降到整段滚动一两次。
    val showDoneJump by remember(doneStart, filtered) {
        derivedStateOf {
            filtered.isNotEmpty() && doneStart > 0 &&
                (state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) < doneStart
        }
    }
    val scope = rememberCoroutineScope()

    // 列表一开始滚就收键盘：输入框是 LazyColumn 的第一格，带着焦点被移出组合时，
    // Compose 的焦点矩形回调会去读已脱附的 LayoutCoordinates，抛
    // 「LayoutCoordinate operations are only valid when isAttached is true」。
    // 滚动前先清焦点，既符合「一滑就收键盘」的习惯，也绕开这条崩溃路径。
    LaunchedEffect(state.isScrollInProgress) {
        if (state.isScrollInProgress) focusManager.clearFocus()
    }

    // 拖动排序：排序模式下的展示顺序。进入时按当前排好的顺序灌一次，松手时才真正改这份。
    val dragList = remember { androidx.compose.runtime.mutableStateListOf<Note>() }
    var dragKey by remember { mutableStateOf<String?>(null) }
    /** 被拖卡片**此刻**在 dragList 里的下标。拖动中就地改顺序，它一直等于该插入的位置。 */
    var dragFrom by remember { mutableIntStateOf(-1) }
    /** 手指纵向走了多远（只用来判断算不算拖动过，以及浮动卡的落点）。 */
    var dragOffset by remember { mutableFloatStateOf(0f) }
    /** 起手时手指在卡片内的相对 y：浮动卡的 top = 手指 y - 它，卡就不会跑偏。 */
    var grabOff by remember { mutableFloatStateOf(0f) }
    /** 起手那一下，同区一段的首尾下标：跨区拖动不许越过去。 */
    var zoneLo by remember { mutableIntStateOf(0) }
    var zoneHi by remember { mutableIntStateOf(0) }
    /** 已经拖到列表头/尾还继续往外推：1 = 顶、-1 = 底、0 = 无（对应桌面端 limit-top/limit-bottom 红边） */
    var edgeHint by remember { mutableIntStateOf(0) }
    /** 手指带着的卡要落到别的区去：对应桌面 .sortable-fallback.out-zone（整卡变淡 + 红圈 +「放不了这里」） */
    var outZone by remember { mutableStateOf(false) }
    /** 松手后浮卡正从手指处滑回自己那一格（桌面 slideToSlot）。这段不许再响应手指。 */
    var settling by remember { mutableStateOf(false) }
    /** 落位动画的当前 top：settling 时用它，否则直接跟手指。 */
    val dropY = remember { Animatable(0f) }
    /** 正常落位 540ms / cubic-bezier(.16,1,.3,1)；跨区回弹 620ms / cubic-bezier(.33,.02,.2,1)（取桌面 slideToSlot） */
    val dropEase = remember { CubicBezierEasing(0.16f, 1f, 0.3f, 1f) }
    val dropEaseBack = remember { CubicBezierEasing(0.33f, 0.02f, 0.2f, 1f) }

    // 让位动画：与桌面端 Sortable 完全同一条（560ms / cubic-bezier(.25,.46,.45,.94)）。
    // 以前手机压到 420ms，看起来比桌面「抢」，用户要求两端一致。
    val reorderSpec = remember {
        tween<androidx.compose.ui.unit.IntOffset>(
            durationMillis = 560,
            easing = CubicBezierEasing(0.25f, 0.46f, 0.45f, 0.94f)
        )
    }
    /** 被拖卡片高度：其他卡片让位的距离就是它。 */
    var dragH by remember { mutableFloatStateOf(0f) }
    /** 手指在当前视口里的 y（拖动时用来判断要不要贴边自动滚）。 */
    var fingerY by remember { mutableStateOf(0f) }
    /** 这次长按有没有真的拖动过：没拖就当「松手收尾」，不弹任何东西。 */
    var dragMoved by remember { mutableStateOf(false) }
    /** 起手那一刻的顺序快照：松手后只有真的变过才提交，没变就静悄悄回原样。 */
    var orderAtGrab by remember { mutableStateOf<List<String>>(emptyList()) }

    // 浮动卡纯按手指坐标画，不读列表布局：列表因为贴边滚动、输入框收起而整体挪动时，
    // 卡片依旧黏在手指下面，也不会因为「占位在别处」而算错位置。
    val haptic = LocalHapticFeedback.current

    /** 附件管理模式开在哪张卡上：全列表只允许一张（点别的卡会把上一张的删除角标收回去） */
    var attManageId by remember { mutableStateOf<String?>(null) }

    /* ---------- 附件拖动：卡片内重排 / 跨待办移动（桌面端 MoveAttachment 同语义） ---------- */
    var attDragSource by remember { mutableStateOf<Note?>(null) }
    var attDragAtt by remember { mutableStateOf<Att?>(null) }
    var attDragPos by remember { mutableStateOf(Offset.Zero) }
    var attDropTargetId by remember { mutableStateOf<String?>(null) }
    var attDragOrder by remember { mutableStateOf<List<Att>?>(null) }
    /** 卡内拖动的目标下标（拖动中只高亮，不实时换位；松手才提交） */
    var attDropDest by remember { mutableIntStateOf(-1) }
    // 库拖拽状态：库负责卡内排序；指针跟踪负责拖出卡片后的跨卡目标
    var libDragSource by remember { mutableStateOf<Note?>(null) }
    var libDragAtt by remember { mutableStateOf<Att?>(null) }
    var libDragActive by remember { mutableStateOf(false) }
    var attDragInSource by remember { mutableStateOf(false) }
    var attGhostAtt by remember { mutableStateOf<Att?>(null) }
    var attGhostPos by remember { mutableStateOf(Offset.Zero) }
    var attGhostJob by remember { mutableStateOf<Job?>(null) }
    var attDropSlotBounds by remember { mutableStateOf<Rect?>(null) }
    /** 占位格属于哪张目标卡：格子被回收/换卡后旧矩形必须作废，否则松手会飞向旧位置。 */
    var attDropSlotFor by remember { mutableStateOf<String?>(null) }
    var attDropping by remember { mutableStateOf(false) }
    /** 强制卡片在拖放结束/取消后重读附件顺序：真机上出现过「已落位但卡片仍按旧顺序画」 */
    var attEpoch by remember { mutableIntStateOf(0) }
    // 这两张表只给手势回调/落位逻辑读，不参与组合。用普通 HashMap：
    // onGloballyPositioned 每帧写的是布局期，写 SnapshotStateMap 会触发额外的快照/重组，
    // 也是「一拖就闪」的一类来源。
    val noteBounds = remember { HashMap<String, Rect>() }
    val attBounds = remember { HashMap<String, Rect>() }
    // 起手时各格的窗口矩形：卡内重排的落点用「目标下标对应的旧槽位」算，
    // 不读拖动中/松手瞬间的实时布局（预览顺序可能还没渲染，读到的会是旧值或 0）。
    val attStartBounds = remember { HashMap<String, Rect>() }

    fun clearAttDropSlot() {
        attDropSlotFor = null
        attDropSlotBounds = null
    }

    fun setAttDropSlot(id: String, r: Rect) {
        if (attDropTargetId != id) return
        if (attDropSlotFor == id && attDropSlotBounds == r) return
        attDropSlotFor = id
        attDropSlotBounds = r
    }

    fun reorderAttDragOrder(pos: Offset) {
        val dragged = attDragAtt ?: return
        val src = attDragSource ?: return
        // 顺序以 note.atts 为准（拖动中列表不换位），每次按手指位置重算目标下标。
        val order = src.atts
        val others = order.filterNot { it.id == dragged.id }
        val card = noteBounds[src.itemId]
        fun inside(r: Rect) = card == null || card.contains(r.center)
        if (others.none { attBounds[it.id]?.let(::inside) == true }) return
        var dest = 0
        for ((i, a) in others.withIndex()) {
            val r = attBounds[a.id] ?: continue
            if (!inside(r)) continue
            // 同一行只比 x，跨行才比 y（旧代码同行也比 y，往下挪一点就跳到最后一格）。
            val sameRow = pos.y >= r.top && pos.y <= r.bottom
            val dz = 12f
            if (sameRow) {
                if (pos.x > r.center.x + dz) dest = i + 1
            } else if (pos.y > r.center.y + dz) {
                dest = i + 1
            }
        }
        val target = dest.coerceIn(0, (order.size - 1).coerceAtLeast(0))
        if (target != attDropDest) {
            attDropDest = target
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    fun updateAttTarget(pos: Offset) {
        try {
            // 松手后浮层正在飞，别让任何迟到的拖动/滚动回调把它拽回手指位置。
            if (attDropping) return
            attDragPos = pos
            attGhostPos = pos
            val src = attDragSource ?: return
            if (noteBounds[src.itemId]?.contains(pos) == true) {
                attDragInSource = true
                attDropTargetId = null
                clearAttDropSlot()
                reorderAttDragOrder(pos)
                return
            }
            attDragInSource = false
            // 先把 map 拷一份再遍历：布局回调会在拖动过程中往 noteBounds 里写，
            // 直接迭代 entries 会抛 ConcurrentModificationException。
            val snap = noteBounds.toMap()
            val hit = snap.entries.firstOrNull { (id, r) ->
                id != src.itemId && r.contains(pos) && notes.any { it.itemId == id }
            }?.key
            if (hit != attDropTargetId) clearAttDropSlot()
            attDropTargetId = hit
        } catch (t: Throwable) {
            Diag.log("附件拖动/落点", t)
        }
    }

    fun clearAttDrag() {
        attDragSource = null
        attDragAtt = null
        attDragOrder = null
        attDropDest = -1
        attDragInSource = false
        attDropTargetId = null
        clearAttDropSlot()
        attStartBounds.clear()
        attDropping = false
        attGhostAtt = null
        attGhostJob = null
        attEpoch++
    }

    fun beginAttDrag(n: Note, a: Att, pos: Offset) {
        try {
            Diag.mark("附件拖动开始 ${a.name}")
            attGhostJob?.cancel()
            attGhostAtt = a
            attGhostPos = pos
            attDropping = false
            clearAttDropSlot()
            attDragSource = n
            attDragAtt = a
            // 拖动中不做实时预览：displayAtts 保持 note.atts，格子不动，只高亮目标格。
            attDragOrder = null
            attDropDest = n.atts.indexOfFirst { it.id == a.id }.coerceAtLeast(0)
            attStartBounds.clear()
            n.atts.forEach { att -> attBounds[att.id]?.let { attStartBounds[att.id] = it } }
            attDragInSource = true
            attDragPos = pos
            attDropTargetId = null
            updateAttTarget(pos)
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        } catch (t: Throwable) {
            Diag.log("附件拖动开始", t)
            clearAttDrag()
        }
    }

    /**
     * 松手时把目标槽真正滚进视口，返回「滚动后的槽位 + 实际吃掉的滚动量」。
     * 只信滚动后的坐标：旧逻辑拿拖动中最后一帧的矩形直接 coerce 到视口，
     * 槽在屏幕外时就会落到视口边角（右上/右下），这就是「松手往右上角飞」。
     */
    suspend fun revealSlotForDrop(slot: Rect): Pair<Rect, Float> {
        val vp = state.layoutInfo
        val vTop = listWinOrigin.y + vp.viewportStartOffset
        val vBottom = listWinOrigin.y + vp.viewportEndOffset
        val pad = 14f
        val dy = when {
            slot.bottom > vBottom - pad -> slot.bottom - (vBottom - pad)
            slot.top < vTop + pad -> -((vTop + pad) - slot.top)
            else -> 0f
        }
        if (dy == 0f) return slot to 0f
        // scrollBy 是即时滚动，返回值就是列表真正吃掉的量；按它平移矩形，
        // 不用等下一帧 onGloballyPositioned，松手动画可以立刻开始。
        val consumed = state.scrollBy(dy)
        return slot.translate(0f, -consumed) to consumed
    }

    fun endAttDrag() {
        try {
            val src = attDragSource ?: return
            val a = attDragAtt ?: return
            val targetId = attDropTargetId
            val inSource = attDragInSource
            val from = src.atts.indexOfFirst { it.id == a.id }
            // 拖动中列表没有换位，attDropDest 就是最终下标。
            val dest = if (inSource) attDropDest.coerceIn(0, (src.atts.size - 1).coerceAtLeast(0)) else from
            val finalOrder = if (inSource && from >= 0) {
                val list = src.atts.toMutableList()
                val item = list.removeAt(from)
                list.add(dest.coerceIn(0, list.size), item)
                list
            } else null
            val target = targetId?.let { id -> notes.firstOrNull { it.itemId == id } }
            val start = attGhostPos
            attDropping = true
            attGhostJob?.cancel()
            attGhostJob = scope.launch {
                // 跨卡：等目标占位格真正布局出来再算落点（最多 6 帧）。
                // 只等一帧时经常还拿不到 attDropSlotBounds，会退回「目标卡底部」，
                // 浮层就飞到卡片中间而不是附件格。
                if (!inSource) {
                    var frames = 0
                    while (frames < 6) {
                        val r = attDropSlotBounds
                        if (attDropSlotFor == targetId && r != null && r.width > 1f && r.height > 1f) break
                        withFrameNanos { }
                        frames++
                    }
                }
                val card = noteBounds[src.itemId]
                val targetNow = targetId?.let { id -> notes.firstOrNull { it.itemId == id } } ?: target
                // 拖动中列表没换位，目标格就是当前 index=dest 那一格的槽位；格子稳定，直接读。
                val anchor = if (dest != from) src.atts.getOrNull(dest) else a
                val inCardSlot = anchor?.let { attBounds[it.id] } ?: attBounds[a.id] ?: card
                Diag.mark("落点源 同卡=$inSource 从=$from 到=$dest 槽=${inCardSlot?.left?.toInt() ?: -1}")
                // 卡内：只信起手槽位（仍在卡内）；跨卡：只信「当前目标卡」的占位格。
                // 空矩形/0 尺寸一律作废，绝不拿它当落点。
                val srcSlot = inCardSlot?.takeIf { r ->
                    r.width > 1f && r.height > 1f && (card == null || card.contains(r.center))
                } ?: card
                val targetCard = targetNow?.let { noteBounds[it.itemId] }
                val dropSlot = (if (attDropSlotFor == targetId) attDropSlotBounds else null)
                    ?.takeIf { it.width > 1f && it.height > 1f }
                val slot = when {
                    inSource -> srcSlot
                    else -> dropSlot ?: targetCard?.let { r ->
                        Rect(r.left, (r.bottom - 72f).coerceAtLeast(r.top), r.right, r.bottom)
                    }
                }
                if (slot == null) {
                    Diag.mark("附件松手 无落点")
                    clearAttDrag()
                    return@launch
                }
                // 先把槽滚进视口，再算落点；滚不动时贴着卡片可见区域落，不再钳到屏幕角落。
                // 滚动失败只降级成旧坐标，绝不让协程异常冒到主线程。
                val (finalSlot, consumed) = try {
                    revealSlotForDrop(slot)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Diag.log("附件落位滚动", t)
                    slot to 0f
                }
                val vp = state.layoutInfo
                val left = listWinOrigin.x + 8f
                val right = maxOf(left + 1f, listWinOrigin.x + vp.viewportSize.width - 8f)
                val top = listWinOrigin.y + vp.viewportStartOffset + 8f
                val bottom = maxOf(top + 1f, listWinOrigin.y + vp.viewportEndOffset - 8f)
                var ex = finalSlot.center.x
                var ey = finalSlot.center.y
                val fallbackCard = (if (inSource) card else targetCard)?.translate(0f, -consumed)
                if (fallbackCard != null && (ey < top || ey > bottom)) {
                    val cardTop = maxOf(fallbackCard.top, top)
                    val cardBottom = minOf(fallbackCard.bottom, bottom)
                    if (cardBottom > cardTop) ey = (cardTop + cardBottom) / 2f
                    val cardLeft = maxOf(left, fallbackCard.left + 8f)
                    val cardRight = minOf(right, fallbackCard.right - 8f)
                    if (cardRight > cardLeft) ex = ex.coerceIn(cardLeft, cardRight)
                }
                val end = Offset(ex.coerceIn(left, right), ey.coerceIn(top, bottom))
                Diag.mark("附件松手 目标=${targetId ?: "-"} 同卡=$inSource 槽=(${finalSlot.left.toInt()},${finalSlot.top.toInt()}) 滚=${consumed.toInt()} 落点=(${end.x.toInt()},${end.y.toInt()})")
                try {
                    animate(initialValue = 0f, targetValue = 1f, animationSpec = ATT_DROP_SPEC) { t, _ ->
                        attGhostPos = Offset(
                            start.x + (end.x - start.x) * t,
                            start.y + (end.y - start.y) * t
                        )
                    }
                } catch (c2: CancellationException) {
                    throw c2
                } catch (t2: Throwable) {
                    Diag.log("附件落位动画", t2)
                    clearAttDrag()
                    return@launch
                }

                // 落到位再提交。提交本身可能触发列表/卡片重组，任何异常都不能让进程退出。
                try {
                    if (inSource) {
                        if (finalOrder != null && finalOrder.map { it.id } != src.atts.map { it.id }) {
                            onReorderAttachments(src, finalOrder.map { it.id })
                        }
                    } else if (targetNow != null && targetNow.itemId != src.itemId) {
                        onMoveAttachment(src, targetNow, a, -1)
                        // 附件已经离开来源卡：把来源卡的附件管理态收掉，否则目标卡第一下只会退出。
                        attManageId = null
                    }
                } catch (t3: Throwable) {
                    Diag.log("附件落位提交", t3)
                }

                // 先把拖动态收掉，浮层留在原位做 180ms 淡出（桌面端是同样的收尾）。
                // 落位后统一重建一次附件区：真机验证过，去掉这步 FLIP 会卡在半路
                // （多个格子叠在同一位置，几秒后才恢复）。重建只重置视觉位移。
                attDragSource = null
                attDragAtt = null
                attDragOrder = null
                attDropDest = -1
                attDragInSource = false
                attDropTargetId = null
                clearAttDropSlot()
                attDragPos = end
                attGhostPos = end
                attGhostAtt = a
                attDropping = false
                // 重建前记下旧位置：新格子第一次布局时从这里滑到新槽位（跨重建 FLIP）。
                attFlipFrom = attBounds.mapValues { it.value.topLeft }
                attEpoch++
                Diag.mark("附件落位完成")
                delay(ATT_DROP_FADE_MS.toLong())
                if (attGhostAtt?.id == a.id) attGhostAtt = null
                attGhostJob = null
            }
        } catch (t: Throwable) {
            Diag.log("附件松手", t)
            clearAttDrag()
        }
    }

    fun cancelAttDrag() {
        attGhostJob?.cancel()
        clearAttDrag()
    }

    // 切后台 / 切别的 App / 回桌面再回来：管理态一律作废（角标不许跨场景残留）
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                attManageId = null
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    // 排序/多选模式下按返回就是「取消」，别把 App 直接退到桌面
    BackHandler(enabled = sorting) {
        if (localSort) {
            localSort = false
            dragList.clear()
        } else onSortCancel()
    }
    BackHandler(enabled = !sorting && batchMode) { onBatchExit() }

    LaunchedEffect(sorting, notes) {
        if (!sorting) return@LaunchedEffect
        val target = sections.flatten()
        if (dragList.map { it.itemId } != target.map { it.itemId }) {
            dragList.clear()
            dragList.addAll(target)
        }
    }

    // 同一区才能互换：置顶区、待办区、已完成区各自独立（桌面端跨区拖动会回弹）
    fun sameZone(a: Note, b: Note): Boolean {
        if ((a.status == 1) != (b.status == 1)) return false
        if (a.status == 1) return true
        return a.pinned == b.pinned
    }

    /** 拖动中**就地改顺序**：先按「手指带着的卡中心」数出该插到第几位，再原地搬。
     *  这样空档永远是被拖那张自己的格子（高度天然等于它），别人的格子各按各的高度重排，
     *  卡高不一致也不会多出第二个洞，浮动卡也不会和空档错开。
     *  下标一律按 itemId 换算：第 0 格那个空着的 composer 有没有算进 visibleItemsInfo 不确定。 */
    fun recomputeTarget() {
        if (dragKey == null || dragFrom < 0) return
        val infos = state.layoutInfo.visibleItemsInfo
        val center = fingerY - grabOff + dragH / 2f
        // 只遍历可见卡片；先把 itemId → dragList 下标做一次映射，避免每帧 150×可见数 的循环。
        val indexById = dragList.withIndex().associate { it.value.itemId to it.index }
        // 基准必须是「视口里第一张可见笔记」的位置，不能从 0 起算：
        // 列表滚到中间时把卡片拖到屏幕上边缘，原来的 t 会停在 0，
        // 表现为「一拖到顶就瞬间跳到整张列表的第一位」。
        val firstVisible = infos.asSequence()
            .mapNotNull { info -> indexById[info.key] }
            .minOrNull() ?: 0
        var t = if (firstVisible > dragFrom) firstVisible - 1 else firstVisible
        // 去掉被拖那张后的顺序里，中心在手指上方的有几张，就插在第几位
        for (info in infos) {
            val i = indexById[info.key] ?: continue
            if (i == dragFrom) continue
            val idx = if (i > dragFrom) i - 1 else i
            if (center > info.offset + info.size / 2f) t = idx + 1
        }
        // 同区范围（起手时算好的那一段；去掉被拖那张后末尾少一）
        val lo = zoneLo
        val hi = maxOf(lo, zoneHi - 1)
        val dest = t.coerceIn(lo, hi)
        // 桌面端 updateOutZoneHint：指针压到别的区上就亮「放不了这里」，判据与松手判定同一套。
        // 这里用「卡片中心数出来的目标位落在本区之外」当同一件事——落地会被 coerceIn 拦回来。
        outZone = t < lo || t > hi
        if (dest != dragFrom) {
            val n = dragList.removeAt(dragFrom)
            dragList.add(dest, n)
            dragFrom = dest
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
        // 边缘红提示：桌面端是「指针或卡片边顶到列表上/下沿，并且这个方向已经滚不动了」才亮。
        // 这里同一套判据：手指在 24px 内或卡片边顶到头，且列表该方向不能再滚。
        val vTop = state.layoutInfo.viewportStartOffset.toFloat()
        val vBottom = state.layoutInfo.viewportEndOffset.toFloat()
        val cardTop = fingerY - grabOff
        val cardBottom = cardTop + dragH
        edgeHint = when {
            (fingerY <= vTop + 24f || cardTop <= vTop + 1f) && !state.canScrollBackward -> 1
            (fingerY >= vBottom - 24f || cardBottom >= vBottom - 1f) && !state.canScrollForward -> -1
            else -> 0
        }
    }

    // 三个手势回调都过 rememberUpdatedState：pointerInput(Unit) 只建一次，
    // 里面直接读 sortMode / sections 会永远读到首帧那份旧值。
    // 浮卡至少留 56dp 可见（桌面 keepVisible = Math.min(h,56)）
    val minVisiblePx = with(LocalDensity.current) { 56.dp.toPx() }

    /** 浮卡纵向钳制（对齐桌面 app.js:993-1009）：
     *  上界 = 列表顶 - 60% 卡高 —— 允许卡片本身越出列表上沿，否则第一张永远插不进去；
     *  下界 = 列表底 - min(卡高, 56dp) —— 高卡压到最底也还留 56dp 露出来。
     *  越出去的那部分由外层 clipToBounds 硬裁（对应桌面 clip-path inset）。 */
    fun clampFloatTop(top: Float): Float {
        val vTop = state.layoutInfo.viewportStartOffset.toFloat()
        val vBottom = state.layoutInfo.viewportEndOffset.toFloat()
        val topLimit = vTop - dragH * 0.6f
        val bottomLimit = maxOf(topLimit, vBottom - minOf(dragH, minVisiblePx))
        return top.coerceIn(topLimit, bottomLimit)
    }

    val beginDrag by rememberUpdatedState { id: String, pos: Offset, visualIndex: Int ->
        // 长按/拖动任何一张卡都先退出附件管理态：不能让管理态把整张列表的长按都冻住。
        attManageId = null
        val full = sections.flatten()
        if (!sortMode) {
            if (dragList.map { it.itemId } != full.map { it.itemId }) {
                dragList.clear()
                dragList.addAll(full)
            }
            localSort = true
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
        dragKey = id
        dragMoved = false
        dragFrom = dragList.indexOfFirst { it.itemId == id }.coerceAtLeast(0)
        dragOffset = 0f
        val infos = state.layoutInfo.visibleItemsInfo
        val info = infos.firstOrNull { it.key == id } ?: infos.firstOrNull { it.index == visualIndex + 1 }
        val h = (info?.size ?: 0).toFloat()
        dragH = if (h > 0f) h else 120f
        // 手指的绝对位置（列表视口坐标）与它落在卡片里的位置：浮动卡 = 手指 - 它
        grabOff = pos.y
        fingerY = (info?.offset ?: 0) + pos.y
        // 同区那一段的首尾，拖动中不许越过
        val me = dragList.getOrNull(dragFrom)
        var lo = dragFrom
        var hi = dragFrom
        if (me != null) {
            while (lo - 1 >= 0 && sameZone(dragList[lo - 1], me)) lo--
            while (hi + 1 < dragList.size && sameZone(dragList[hi + 1], me)) hi++
        }
        zoneLo = lo
        zoneHi = hi
        orderAtGrab = dragList.map { it.itemId }
    }
    /** 手指位移 dy：只累加，不扣列表位移（浮动卡按手指画，列表怎么挪都不影响）。 */
    val moveDrag by rememberUpdatedState { dy: Float ->
        if (dragKey != null) {
            dragOffset += dy
            fingerY += dy
            if (!dragMoved && abs(dragOffset) > 2f) dragMoved = true
            recomputeTarget()
        }
    }
    /** 拖动收尾：真的换过位置才把顺序交给上层落库（上层先本地铺好、云端后台写），
     *  然后退出这份临时顺序，界面回到普通状态 —— 不切「调整顺序」、不留完成按钮。 */
    fun commitDrag() {
        val after = dragList.map { it.itemId }
        val changed = after.isNotEmpty() && after != orderAtGrab
        if (changed) onSortDone(dragList.toList())
        dragKey = null
        dragFrom = -1
        settling = false
        localSort = false
    }
    val finishDrag by rememberUpdatedState {
        val id = dragKey
        if (!dragMoved) {
            // 按住没拖就抬手：什么都不做（长按交互已按用户要求取消，不再弹动作菜单）
            edgeHint = 0
            outZone = false
            commitDrag()
        } else if (id != null) {
            // 桌面 slideToSlot：松手位置 → 真正那一格的 top 平滑滑过去，
            // 不是「啪」一下消失再让原卡冒出来。落点就是列表里那张占位行的 top。
            val targetTop = state.layoutInfo.visibleItemsInfo
                .firstOrNull { it.key == id }?.offset?.toFloat()
            val back = outZone
            // 跨区时的红圈在松手瞬间撤掉（桌面也是 onEnd 里 remove("out-zone")），只留滑回
            outZone = false
            edgeHint = 0
            dragMoved = false
            dragOffset = 0f
            val fromTop = clampFloatTop(fingerY - grabOff)
            if (targetTop == null || abs(targetTop - fromTop) < 1f) {
                commitDrag()
            } else {
                scope.launch {
                    dropY.snapTo(fromTop)
                    settling = true
                    dropY.animateTo(
                        targetValue = targetTop,
                        animationSpec = tween(
                            durationMillis = if (back) 620 else 540,
                            easing = if (back) dropEaseBack else dropEase
                        )
                    )
                    commitDrag()
                }
            }
        }
    }

    // 贴边自动滚：手指停在上下 90px 里才滚；越靠近边越快（24→44px/帧），
    // 和列表本身的惯性速度接近，不再一帧只挪 14px。
    // 滚完重算一次目标位：手指没动但列表内容挪了，卡片就落到新的空档上。
    LaunchedEffect(dragKey) {
        if (dragKey == null) return@LaunchedEffect
        while (dragKey != null && !settling) {
            val top = state.layoutInfo.viewportStartOffset
            val bottom = state.layoutInfo.viewportEndOffset
            val dy = when {
                fingerY < top + 90f -> {
                    val k = ((top + 90f - fingerY) / 90f).coerceIn(0f, 1f)
                    -(24f + 20f * k)
                }
                fingerY > bottom - 90f -> {
                    val k = ((fingerY - (bottom - 90f)) / 90f).coerceIn(0f, 1f)
                    24f + 20f * k
                }
                else -> 0f
            }
            if (dy != 0f) {
                state.scrollBy(dy)
                moveDrag(0f)
            }
            delay(16)
        }
    }

    // 附件拖动贴边自动滚：跟屏幕帧同步，速度仍按「每 16ms 多少 px」定义，
    // 再用真实帧间隔缩放，60/120Hz 手感一致。
    // 不再额外做「拖动中把占位格滚进视口」：那组 8×240px 的补偿滚动会和贴边滚动抢，
    // 真机表现就是列表一顿一顿、目标卡在手指下反复换。落点由松手时的最终 reveal 保证。
    LaunchedEffect(attDragAtt?.id, attDropping) {
        if (attDragAtt == null || attDropping) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (attDragAtt != null && !attDropping) {
            val now = withFrameNanos { it }
            val dtMs = ((now - last) / 1_000_000f).coerceIn(4f, 40f)
            last = now
            val top = listWinOrigin.y + state.layoutInfo.viewportStartOffset
            val bottom = listWinOrigin.y + state.layoutInfo.viewportEndOffset
            val v = when {
                attDragPos.y < top + 90f -> {
                    val k = ((top + 90f - attDragPos.y) / 90f).coerceIn(0f, 1f)
                    -(24f + 20f * k)
                }
                attDragPos.y > bottom - 90f -> {
                    val k = ((attDragPos.y - (bottom - 90f)) / 90f).coerceIn(0f, 1f)
                    24f + 20f * k
                }
                else -> 0f
            }
            if (v != 0f) {
                state.scrollBy(v * (dtMs / 16f))
                updateAttTarget(attDragPos)
            }
        }
    }

    LaunchedEffect(state, filtered.size) {
        snapshotFlow { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .collect { last ->
                if (filtered.size > limit && last >= state.layoutInfo.totalItemsCount - 8) limit += 60
            }
    }

    Column(Modifier.fillMaxSize()) {
        // 点顶栏空白（名字/计数那一带）也退出附件管理；按钮自己会消费点击
        Box(Modifier.pointerInput(Unit) { detectTapGestures { attManageId = null } }) {
            SlimBar(
                email = email,
                count = notes.size,
                busy = busy,
                refreshing = refreshing,
                refreshNotice = refreshNotice,
                refreshNoticeError = refreshNoticeError,
                onLogout = onLogout,
                batchMode = batchMode,
                selectedCount = selected.size,
                onToggleBatch = { attManageId = null; if (batchMode) onBatchExit() else onBatchEnter() },
                onBatchAll = onBatchAll,
                onOpenProfile = { attManageId = null; onOpenProfile() },
                avatar = avatar,
                avatarLetter = avatarLetter
            )
        }

        // 优先级筛选条不再单独占一条固定带子，改成列表里的第一格（见 LazyColumn 的 "strip" item）：
        // 往上滑它跟着内容一起滑出去，往下滑跟着一起回来 —— 不再靠压高度来收，
        // 胶囊永远是完完整整的 22dp，不会被裁成半截。

        // 首屏同步进度：147 条不再等全部回来才铺，边下边显示，这里给出「还有多少」
        if (syncTotal > 0 && syncLoaded < syncTotal) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("正在同步 $syncLoaded/$syncTotal", color = Sub, fontSize = 11.sp)
                Spacer(Modifier.width(10.dp))
                val frac = (syncLoaded.toFloat() / syncTotal.coerceAtLeast(1)).coerceIn(0f, 1f)
                Box(
                    Modifier
                        .weight(1f)
                        .height(2.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(LineSoft)
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(frac)
                            .fillMaxHeight()
                            .background(Accent)
                    )
                }
            }
        }

        // 一条笔记的卡片。列表里画一份（拖动时那一份藏成透明占位），叠加层里再画一份给手指拖。
    val renderRow: @Composable (Note) -> Unit = { n ->
        NoteRow(
            note = n,
            query = query,
            // 只要离开这张卡（进编辑、开预览、开文件、删除、置顶、完成、改色），
            // 附件管理态一律收掉：角标不能跟着人跑到别的页面还留着。
            onOpen = { attManageId = null; onOpen(n) },
            onEdit = { attManageId = null; onEdit(n) },
            onPin = { attManageId = null; onPin(n) },
            onDone = {
                attManageId = null
                // 被滑走的卡如果是当前视口第一格，LazyColumn 会按 itemId 跟着它跳到已完成区
                // （滚动锚点认的是第一格的 key）。记下位置，等重排后用同一下标拉回来：
                // 下一张卡正好顶上这一格，用户视线留在原处，不会突然跑到已完成区。
                val k = state.firstVisibleItemIndex
                val o = state.firstVisibleItemScrollOffset
                // banner 存在时卡片整体下移一格；composer 永远占第 0 格。
                val leading = if (banner != null) 2 else 1
                val wasFirst = k >= leading && idleRows.getOrNull(k - leading)?.itemId == n.itemId
                onDone(n)
                if (wasFirst) {
                    scope.launch {
                        // 等两帧：第一帧跑重组/布局（锚点被带到已完成区），第二帧再校正。
                        withFrameNanos { }
                        withFrameNanos { }
                        if (state.firstVisibleItemIndex != k) {
                            val last = (state.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                            state.scrollToItem(k.coerceIn(0, last), o)
                        }
                    }
                }
            },
            onColor = { hex -> attManageId = null; onColor(n, hex) },
            onDelete = { attManageId = null; onDeleteRequest(n) },
            onOpenMedia = { aId ->
                if (attManageId != null) attManageId = null else onOpenMedia(n, aId)
            },
            onOpenFile = { a ->
                if (attManageId != null) attManageId = null else onOpenFile(n, a)
            },
            onDownloadAtt = { a -> onDownloadAtt(n, a) },
            onCancelDownload = { a -> onCancelDownload(n, a) },
            dlProgress = dlProgress,
            isAttCached = { a -> isAttCached(n, a) },
            onCopied = { onCopyText(n.text.ifBlank { noteBody(n) }) },
            onOpenLink = onOpenLink,
            loadThumb = loadThumb,
            // 附件管理态全列表只允许开一张：点别的卡片，上一张的删除角标自动收回去
            attManageOpen = attManageId == n.itemId,
            onSetAttManage = { open ->
                attManageId = when {
                    !open -> null
                    attManageId == null && n.atts.isNotEmpty() -> n.itemId
                    else -> null   // 别的卡开着 / 这张没附件：这一下只退出
                }
            },
            batchMode = batchMode,
            picked = n.itemId in selected,
            onSelect = { onSelect(n) },
            // 拖动不再改卡片外观：勾选框还是勾选框，置顶/编辑/删除照常，不做任何「排序模式」变样
            dragMode = false,
            dragActive = dragKey == n.itemId,
            flash = flashNoteId == n.itemId,
            onAttDeleteNow = onAttDeleteNow,
            onAttDragStart = { a, pos -> beginAttDrag(n, a, pos) },
            onAttDrag = { pos -> updateAttTarget(pos) },
            onAttDragEnd = { endAttDrag() },
            onAttDragCancel = { cancelAttDrag() },
            attDragOrder = if (attDragSource?.itemId == n.itemId) attDragOrder else null,
            onReorderAttachments = onReorderAttachments,
            onLibAttDragStart = { srcNote, att ->
                libDragSource = srcNote
                libDragAtt = att
                libDragActive = true
                attDragInSource = true
                attDropTargetId = null
                attDragSource = null
                attDragAtt = null
                attGhostAtt = null
                clearAttDropSlot()
            },
            dndState = dndState,
            dndPointer = dndPointer,
            onDropAttachment = { target, data, at, slot ->
                val src = notes.firstOrNull { it.itemId == data.noteId }
                val att = src?.atts?.firstOrNull { it.id.ifBlank { it.stored } == data.attKey }
                Diag.mark(
                    "移动提交 目标=${target.itemId.take(10)} 下标=$at 附件=${data.name.take(12)} " +
                        "找到=${att != null} 槽=${slot?.let { "(${it.x.toInt()},${it.y.toInt()})" } ?: "-"}"
                )
                if (src != null && att != null && src.itemId != target.itemId) {
                    // 同一次松手可能同时命中卡片落点和格子落点；第一次已经接了就不再接第二次，
                    // 否则会连发两段飞行，看起来就是「先往右下、再往左、再往上」的折线。
                    val key = target.itemId + "|" + data.attKey
                    if (key !in dropHiddenKeys) {
                        // at = -1 表示「落在卡片空白处/按钮上」：按追加处理。
                        // 飞行终点和真正插入的下标必须用同一个值，不能再退回卡片左上角。
                        val base = target.atts.filterNot { it.id.ifBlank { it.stored } == data.attKey }
                        val idx = if (at in 0..base.size) at else base.size
                        // 数据层是同步乐观更新：moveAttachment 当帧就 applyNote 两张卡。
                        // 先提交，被拒绝（同名附件/未登录）时就不播飞行、也不藏目标格。
                        val moved = onMoveAttachment(src, target, att, idx)
                        if (moved) {
                            val start = dndPointer?.value ?: slot
                            if (start != null && slot != null) {
                                // 飞的就是附件本身：图片用缓存里的缩略图，文件用类型标签+文件名。
                                val thumb = thumbCache[src.itemId + "|" + att.id + "|" + src.eTag]
                                    ?: thumbCache[target.itemId + "|" + att.id + "|" + target.eTag]
                                // 旧坐标是附件还在源卡时的位置：不清掉的话飞行第一帧会先朝旧位置飞，
                                // 等目标格布出来再拐回来——这就是偶发的折线。
                                attBounds.remove(att.id)
                                DropFlightBus.launch(start, slot, att.name, att.kind, thumb, attId = att.id)
                                Diag.mark(
                                    "落位飞行 起=(${start.x.toInt()},${start.y.toInt()}) " +
                                        "终=(${slot.x.toInt()},${slot.y.toInt()}) 下标=$idx 图片=${thumb != null}"
                                )
                                // 目标格在 240ms 内保持 alpha=0，飞行块落地后它才出现。
                                dropHiddenKeys = dropHiddenKeys + key
                                scope.launch {
                                    // 比飞行 200ms 多留一帧，确保飞行块先消失、目标格再出现。
                                    delay(240)
                                    dropHiddenKeys = dropHiddenKeys - key
                                }
                            }
                        }
                    }
                }
            },
            libCrossOut = dndState?.draggedItem?.data?.noteId == n.itemId && (
                // 手指已经离开源卡矩形：库自己的拖影/源格都该收掉，
                // 只留列表层那一个飞行块（否则两个东西各走一条路 = 折线）。
                dndPointer?.value?.let { p -> noteBounds[n.itemId]?.contains(p) == false } == true ||
                    dndState.hoveredDropTargetKey?.toString()?.let { !it.contains(n.itemId) } == true
            ),
            onLibAttDragStop = { srcNote, att, ids ->
                libDragActive = false
                val src = libDragSource
                val targetId = attDropTargetId
                val cross = src != null && !attDragInSource && targetId != null && targetId != srcNote.itemId
                if (cross) {
                    // 指针跟踪已准备好 attDragSource/attDragAtt/attGhostPos/attDropTargetId，
                    // 复用旧跨卡落位：浮层飞到目标占位格，再 moveAttachment。
                    endAttDrag()
                } else {
                    if (ids != srcNote.atts.map { it.id }) onReorderAttachments(srcNote, ids)
                    attGhostJob?.cancel()
                    attDragSource = null
                    attDragAtt = null
                    attGhostAtt = null
                    attDropTargetId = null
                    attDragInSource = true
                    clearAttDropSlot()
                }
                libDragSource = null
                libDragAtt = null
            },
            attDraggingId = if (attDragSource?.itemId == n.itemId) attDragAtt?.id else null,
            attDropAtEnd = attDragAtt != null && !attDragInSource && attDropTargetId == n.itemId,
            attDropDest = if (attDragSource?.itemId == n.itemId) attDropDest else -1,
            attEpoch = attEpoch,
            thumbCache = thumbCache,
            dropHiddenKeys = dropHiddenKeys,
            attFlipFrom = attFlipFrom,
            onDropSlotBounds = if (attDragAtt != null && !attDragInSource && attDropTargetId == n.itemId) {
                { r: Rect -> setAttDropSlot(n.itemId, r) }
            } else null,
            onDropSlotGone = if (attDropTargetId == n.itemId) {
                { if (attDropTargetId == n.itemId) clearAttDropSlot() }
            } else null,
            onAttBounds = { a, r ->
                val old = attBounds[a.id]
                if (old != r) attBounds[a.id] = r
            },
            onSort = { if (query.isBlank()) onSortEnter() }
        )
    }

    // 下载进度不再挂在顶部：改成文件格里那圈进度环（见 AttTile）

    // 下拉刷新手势重新自己做：只处理「列表已经在最顶上、还继续往下拉」这一段。
    // 之前用 PullToRefreshBox + 自己 translationY：容器在松手后会保留一段内部下拉距离，
    // 下一次上滑先被它吃掉，表现就是「上滑只动一点点然后卡住」。
    // 这里用嵌套滚动自己记距离：向下拉才增加，向上滑永远不消费，列表滚动不再被刷新手势抢走。
    val density = LocalDensity.current
    val pullThresholdPx = with(density) { 72.dp.toPx() }
    val pullMaxPx = with(density) { 132.dp.toPx() }
    // 刷新中的停留高度：只够露出「刷新中 + 三点动画」这一行
    val pullHoldPx = with(density) { 52.dp.toPx() }
    var pullPx by remember { mutableFloatStateOf(0f) }
    var pullRefreshing by remember { mutableStateOf(false) }
    var pullAnimJob by remember { mutableStateOf<Job?>(null) }
    val pullScope = rememberCoroutineScope()
    val pullConnection = remember(state, pullThresholdPx, pullMaxPx) {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                // available.y > 0 = 手指往下拉；只有列表已经在最上面时才接管
                if (source != NestedScrollSource.UserInput || available.y <= 0f) return Offset.Zero
                if (state.canScrollBackward) return Offset.Zero
                pullAnimJob?.cancel()
                pullAnimJob = null
                pullRefreshing = false
                val next = pullPx + available.y * 0.55f
                pullPx = if (next <= pullThresholdPx) next
                else (pullThresholdPx + (next - pullThresholdPx) * 0.32f).coerceAtMost(pullMaxPx)
                // 这一段全部由刷新层吃掉，列表本体不再跟着位移
                return Offset(0f, available.y)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (pullPx <= 0f) return Velocity.Zero
                val trigger = pullPx >= pullThresholdPx
                val start = pullPx
                pullAnimJob?.cancel()
                pullRefreshing = trigger
                if (trigger) onRefresh()
                pullAnimJob = pullScope.launch {
                    if (trigger) {
                        // 松手后先慢慢收一段，停在「刷新中 + 三点动画」刚好露出来的高度
                        animate(
                            initialValue = start,
                            targetValue = pullHoldPx,
                            animationSpec = tween(
                                durationMillis = 600,
                                easing = CubicBezierEasing(0.30f, 0f, 0.22f, 1f)
                            )
                        ) { value, _ -> pullPx = value }
                        // 停一小会：让用户看清正在刷新，而不是一闪而过
                        delay(800)
                        // 再缓慢上移回最终位置
                        animate(
                            initialValue = pullHoldPx,
                            targetValue = 0f,
                            animationSpec = tween(
                                durationMillis = 700,
                                easing = CubicBezierEasing(0.32f, 0f, 0.22f, 1f)
                            )
                        ) { value, _ -> pullPx = value }
                    } else {
                        // 没过线：一样给一段可见的回弹，不要瞬间弹回去
                        animate(
                            initialValue = start,
                            targetValue = 0f,
                            animationSpec = tween(
                                durationMillis = 360,
                                easing = FastOutSlowInEasing
                            )
                        ) { value, _ -> pullPx = value }
                    }
                    pullRefreshing = false
                }
                // 下拉的回弹速度留在刷新层里吃；上滑的惯性原样交给列表
                return if (available.y > 0f) available else Velocity.Zero
            }
        }
    }
    Box(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .nestedScroll(pullConnection)
    ) {
        // 拉开的缝里只放一行手势文字：下拉刷新 → 松手刷新；每次下拉都会出现。
        val gapDp = with(density) { pullPx.toDp() }
        if (gapDp >= 24.dp) {
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(gapDp),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Text(
                        when {
                            pullRefreshing -> "刷新中"
                            pullPx >= pullThresholdPx -> "松手刷新"
                            else -> "下拉刷新"
                        },
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (pullRefreshing) Accent else Sub,
                        maxLines = 1
                    )
                    if (pullRefreshing) PullRefreshDots()
                }
            }
        }
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { translationY = pullPx }
                    .onGloballyPositioned { listWinOrigin = it.positionInWindow() }
                    .pointerInput(Unit) {
                    detectTapGestures(
                        // 按下就收键盘（光标立刻停）
                        onPress = { off ->
                            val win = listWinOrigin + off
                            if (!composerRect.contains(win)) focusManager.clearFocus()
                        },
                        // 抬手且这一下没被卡片/胶囊吃掉（=点在列表空白处）→ 附件角标一并收回。
                        // 用 onTap 而不是 onPress：卡片自己会把 up 消费掉，父层不会收到，
                        // 这样「再点一次同一张卡」仍然是切换，而不是先被清掉再重新打开。
                        onTap = { off ->
                            val win = listWinOrigin + off
                            if (!composerRect.contains(win)) attManageId = null
                        }
                    )
                }
        ) {
        Box(
            Modifier
                .fillMaxSize()
                .onGloballyPositioned { dndRootCoords = it }
                // 拖动期间只做一件事：把手指位置换成 root 坐标记下来（Final 阶段只观察、不消费）。
                // 目标卡不在命中链里，收不到事件，跨卡「手指在第几格」只能靠这份镜像。
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val ev = awaitPointerEvent(PointerEventPass.Final)
                            if (dndState.draggedItem == null) {
                                // 不要清空：库会在 onDrop 之前把 draggedItem 收掉，
                                // 这里一清，落位飞行就拿不到「手指最后在哪」，只能从目标格原地起飞。
                                continue
                            }
                            val ch = ev.changes.firstOrNull { it.pressed } ?: ev.changes.firstOrNull()
                            if (ch == null) continue
                            val root = dndRootCoords
                            if (root != null && root.isAttached) {
                                dndPointer.value = root.localToRoot(ch.position)
                            }
                        }
                    }
                }
        ) {
            DragAndDropContainer(state = dndState, modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize()) {
            LazyColumn(
                state = state,
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        // 拖附件到屏幕边缘时触发外层列表滚动，才能放到屏外的卡片
                        if (dndState != null) Modifier.dragAutoScroll(state = dndState, lazyListState = state)
                        else Modifier
                    ),
                contentPadding = PaddingValues(bottom = 28.dp),
                flingBehavior = listFling
            ) {
                // 输入区跟列表一起滚，和桌面端一样就在最上面，不悬浮。
                // 这一格永远留着（排序模式下只是空着），这样卡片下标恒为 i+1，
                // 拖到一半切进排序模式也不会整体跳位置。
                item(key = "composer") {
                    Composer(
                        value = input,
                        focus = composerFocus,
                        onChange = {
                            input = it
                            if (it.isBlank()) query = ""
                            onDraftText(it)
                        },
                        onCreate = {
                            val v = input.trim()
                            if (v.isNotEmpty() || draftPicks.isNotEmpty()) {
                                onCommitDraft(v)
                                input = ""
                                query = ""
                            }
                        },
                        onClear = {
                            input = ""
                            query = ""
                            onDraftText("")
                            onClearDraft()
                            composerFocus.requestFocus()
                        },
                        count = if (query.isBlank()) -1 else filtered.size,
                        pending = draftPicks,
                        onPickFiles = onPickFiles,
                        onRemovePick = onRemovePick,
                        onReorderPicks = onReorderPicks,
                        onReorderDone = onReorderDone,
                        onWinRect = { composerRect = it },
                        onFocusEnter = { attManageId = null }
                    )
                }
                // 分类条：列表第一格，跟着内容滚。上滑就整条滑出去，下滑就整条回来，
                // 全程保持完整高度，不压扁、不裁半截。
                if (strip.isNotEmpty()) {
                    item(key = "strip") {
                        LabelStrip(
                            strip = strip,
                            notes = notes,
                            hasNone = hasNone,
                            colorFilter = colorFilter,
                            onPick = { attManageId = null; colorFilter = it },
                            order = labels.order,
                            onLabelOrder = onLabelOrder
                        )
                    }
                }
                // 报错就贴在这：输入框下面、第一条待办上面。顶部那行永远只放图标/名字/设置
                if (banner != null) {
                    item(key = "banner") { Banner(banner, onDismissBanner, inline = true) }
                }
                when {
                    notes.isEmpty() && busy -> item(key = "sk") { SkeletonList() }
                    filtered.isEmpty() && notes.isEmpty() -> item(key = "e1") {
                        EmptyHint("还没有笔记", "上面输入框打点字，点 ＋ 就有了。")
                    }
                    filtered.isEmpty() && colorFilter != null -> item(key = "e3") {
                        EmptyHint("这个分类下没有笔记", "点筛选条最前面的「全部」退出筛选。")
                    }
                    filtered.isEmpty() -> item(key = "e2") {
                        EmptyHint("没有匹配「$query」的笔记", "换个词，或点输入框右边的「清除」。")
                    }
                    else -> {
                        // 排序模式下用 dragList 的顺序铺（三个区在视觉上本来就是连续的，
                        // 没有标题头，所以铺成一条和平时看不出差别）
                        // 平时这份顺序只跟 sections/limit 有关，缓存住别每次重组都重铺一遍（148 条要分配一次新表）；
                        // 拖动中必须直接读 dragList，顺序是就地改的。
                        val rows: List<Note> = if (sorting) dragList else idleRows
                        // 排序模式用 itemId 当 key：拖动中顺序就地改，靠 key 让每行连同它的
                        // 手势节点一起被搬走（不会重建），LazyColumn 也不会跳屏。
                        itemsIndexed(
                            items = rows,
                            // 一律用 itemId 当 key：换模式时若换成位置 key，Compose 会重建所有行，
                            // 正在拖的手势节点随之被销毁 → 拖一下就 cancel。
                            key = { _, n -> n.itemId }
                        ) { i, n ->
                            val dragging = dragKey != null && dragKey == n.itemId
                            val curId by rememberUpdatedState(n.itemId)
                            // 卡片滑出视口就删掉它的窗口矩形，避免拖动附件时命中一个已经不在屏上的旧位置
                            DisposableEffect(n.itemId) { onDispose { noteBounds.remove(n.itemId) } }
                            // 被拖的那一张在列表里占着它自己要落的那一格：高度天然等于它，
                            // 别人各按各的高度重排，不用任何位移补偿，因此不会多出空档，
                            // 也不存在「各卡让位距离不等」的错位。
                            // 手势常驻不随模式重建：长按一下就开始拖，模式在这个回调里切，
                            // 这样「长按 → 直接拖」是一串连续事件，手指不会在中途被掐断。
                            // 回调包一层 rememberUpdatedState：pointerInput(Unit) 只建一次，
                            // 里面直接读 sortMode / sections 会永远读到首帧那份旧值。
                            Box(
                                Modifier
                                    // 用户只要求取消「长按弹动作菜单」，长按拖动换位是核心手势，必须常驻。
                                    // 这里不按 sorting 建 key：长按后由 beginDrag 自己把模式切进排序，
                                    // 「按住 → 直接拖」始终是一串连续事件，模式切换不会把手指掐断。
                                    .then(
                                        // 附件管理态下把整卡长按拖动关掉，长按留给附件格子做跨待办移动
                                        if (attManageId == null || attManageId != curId) Modifier.pointerInput(Unit) {
                                            detectDragGesturesAfterLongPress(
                                                onDragStart = { pos -> beginDrag(curId, pos, i) },
                                                onDragEnd = { finishDrag() },
                                                onDragCancel = { finishDrag() },
                                                onDrag = { change, amount -> change.consume(); moveDrag(amount.y) }
                                            )
                                        } else Modifier
                                    )
                                    .then(
                                        // 只有附件管理态才需要卡片矩形；平时滚动不注册回调，避免每帧白跑
                                        if (attManageId != null) Modifier.onGloballyPositioned {
                                            // 只在矩形真变化时写 state：每帧无条件写会触发额外的重组/布局。
                                            val r = it.boundsInWindow()
                                            val old = noteBounds[n.itemId]
                                            if (old != r) noteBounds[n.itemId] = r
                                        } else Modifier
                                    )
                                    // 长按提起后，占位格必须钉在被拖卡片「原来的高度」上。
                                    // LazyColumn 的 item 高度是无界的，占位格里的卡片带 matchParentSize /
                                    // fillMaxHeight 这类层，一旦拿到「屏幕高」的约束就会量成一整屏 ——
                                    // 这就是「长按后卡片变得特别高」的根因。起手时记下的 dragH 直接锁死。
                                    .then(
                                        if (dragging && dragH > 0f)
                                            Modifier.height(with(LocalDensity.current) { dragH.toDp() })
                                        else Modifier
                                    )
                                    // 被拖那张的格子同时是「落点占位」：和桌面端 Sortable 的 .ghost 一个样 ——
                                    // accent 9% 底 + 1.5dp 虚线框（42%），让空档看得见在哪儿，而不是一个纯黑洞。
                                    .then(
                                        if (dragging) Modifier.drawBehind {
                                            val r = CornerRadius(13.dp.toPx())
                                            drawRoundRect(Accent.copy(alpha = 0.09f), cornerRadius = r)
                                            drawRoundRect(
                                                color = Accent.copy(alpha = 0.42f),
                                                cornerRadius = r,
                                                style = Stroke(
                                                    width = 1.5.dp.toPx(),
                                                    pathEffect = PathEffect.dashPathEffect(
                                                        floatArrayOf(6.dp.toPx(), 5.dp.toPx())
                                                    )
                                                )
                                            )
                                        } else Modifier
                                    )
                                    // 让位动画：和桌面端 Sortable 同一套参数（animation:560 +
                                    // cubic-bezier(.25,.46,.45,.94)）。别人滑到新位置，而不是瞬移。
                                    .animateItem(placementSpec = reorderSpec)
                            ) {
                                // 内容透掉，只留上面那层虚线占位；跟手的那份画在外层叠加层里
                                Box(Modifier.alpha(if (dragging) 0f else 1f)) { renderRow(n) }
                            }
                        }
                        if (!sorting && filtered.size > limit) {
                            item(key = "more") {
                                Box(Modifier.fillMaxWidth().height(44.dp), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator(Modifier.size(16.dp), Sub, strokeWidth = 2.dp)
                                }
                            }
                        }
                    }
                }
            }
            }
            DragOverlay(dndState, dndPointer, thumbCache, attBounds, Modifier.fillMaxSize().zIndex(10f))
        }

            } // DragAndDropContainer
            // 跟着手指走的那一份：画在列表之上，不受 LazyColumn 视口裁切。
            // 位置只由「手指在哪」决定（手指 y - 起手时手指在卡内的偏移），不读列表布局，
            // 所以列表贴边滚动、输入框收起、别人重排都不会让它漂。整卡实底 + 阴影，
            // 跨在两张卡中间就是一张浮起来的卡，不存在「压出半条边」。
            val floatNote = dragKey?.let { k -> dragList.firstOrNull { it.itemId == k } }
            val floatLift by animateFloatAsState(
                // 落位（settling）时把「浮起」收回去：缩放和阴影归零，滑到格子上正好和真卡对齐，
                // 交接那一下不会看到突然变小/阴影消失。
                targetValue = if (floatNote != null && !settling) 1f else 0f,
                animationSpec = tween(durationMillis = 140),
                label = "floatLift"
            )
            if (floatNote != null) {
                // 桌面 .sortable-fallback.out-zone 的过渡：opacity .18s
                val outFade by animateFloatAsState(
                    targetValue = if (outZone) 0.42f else 1f,
                    animationSpec = tween(durationMillis = 180),
                    label = "outZoneFade"
                )
                Box(
                    Modifier
                        // 手指位置在 layout 阶段读：拖动时只重排浮卡，不重组整张卡片内容
                        .offset {
                            val top = clampFloatTop(if (settling) dropY.value else fingerY - grabOff)
                            androidx.compose.ui.unit.IntOffset(0, top.roundToInt())
                        }
                        .fillMaxWidth()
                        .zIndex(2f)
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .graphicsLayer {
                                val s = 1f + 0.015f * floatLift
                                scaleX = s
                                scaleY = s
                                shadowElevation = 22.dp.toPx() * floatLift
                                shape = RoundedCornerShape(13.dp)
                                clip = false
                                alpha = outFade
                            }
                            // 卡片底色只有 11% 白，底下那张卡的正文会透上来；压一层等效实底 #111
                            .background(Color(0xFF111111), RoundedCornerShape(13.dp))
                    ) {
                        renderRow(floatNote)
                    }
                    // 跨区：外圈 1.5dp 红细线（桌面 box-shadow 0 0 0 1.5px rgb(214,96,96) .9）
                    // + 正中一颗「放不了这里」红胶囊（rgba(198,74,74,.94)、12sp、圆角 9、内距 5×13）。
                    // 圈和字都放在变淡那层之外，否则会跟着掉到 42% 看不清。
                    if (outZone) {
                        Box(
                            Modifier
                                .matchParentSize()
                                .border(1.5.dp, Color(0xE6D66060), RoundedCornerShape(13.dp))
                        )
                        Box(
                            Modifier
                                .align(Alignment.Center)
                                .shadow(6.dp, RoundedCornerShape(9.dp))
                                .background(Color(0xF0C64A4A), RoundedCornerShape(9.dp))
                                .padding(horizontal = 13.dp, vertical = 5.dp)
                        ) {
                            Text(
                                "放不了这里",
                                color = Color.White,
                                fontSize = 12.sp,
                                letterSpacing = 0.5.sp
                            )
                        }
                    }
                }
            }

            // 边缘红提示（对应桌面端 limit-top / limit-bottom + .edge-glow）：
            // 已到头还继续往外推时，贴列表上/下沿画一条 96dp 高的暖红渐变 + 2dp 亮线，
            // 明暗 1↔0.6 呼吸（桌面 edgePulse 1.6s），提示「这个方向没有更多了」。
            if (edgeHint != 0) {
                val pulse by rememberInfiniteTransition(label = "edgeHint").animateFloat(
                    initialValue = 1f,
                    targetValue = 0.6f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(800, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Reverse
                    ),
                    label = "edgeHintAlpha"
                )
                val atTop = edgeHint > 0
                val stops = listOf(0.46f, 0.28f, 0.13f, 0.045f, 0f).map { EdgeWarn.copy(alpha = it) }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(96.dp)
                        .align(if (atTop) Alignment.TopCenter else Alignment.BottomCenter)
                        .zIndex(3f)
                        .alpha(pulse)
                ) {
                    Box(
                        Modifier
                            .matchParentSize()
                            .background(
                                Brush.verticalGradient(if (atTop) stops else stops.reversed())
                            )
                    )
                    // 顶到的那条边压一根 2dp 实线，比纯渐变「有棱」
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                            .align(if (atTop) Alignment.TopCenter else Alignment.BottomCenter)
                            .background(EdgeWarn.copy(alpha = 0.95f))
                    )
                }
            }

            // 桌面端那两颗玻璃圆钮：回到顶部 / 跳到已完成（滚动后出现）
            // 手机上放大到 56dp、右边距 44dp、两颗之间 12dp：更靠中间、更靠上，也不再贴屏幕角。
            // 出现/消失都走渐变 + 轻微缩放：直接 if 开关会「啪」地冒出来或消失。
            androidx.compose.animation.AnimatedVisibility(
                visible = showDoneJump && !batchMode && !sorting,
                enter = fadeIn(tween(520, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f))) +
                    androidx.compose.animation.scaleIn(
                        tween(520, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)), initialScale = 0.90f
                    ) +
                    androidx.compose.animation.slideInVertically(
                        tween(520, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)),
                        initialOffsetY = { (it * 0.21f).toInt() }
                    ),
                exit = fadeOut(tween(260)) + androidx.compose.animation.scaleOut(
                    tween(260, easing = FastOutSlowInEasing), targetScale = 0.90f
                ) + androidx.compose.animation.slideOutVertically(
                    tween(260, easing = FastOutSlowInEasing),
                    targetOffsetY = { (it * 0.21f).toInt() }
                ),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 44.dp, bottom = 94.dp)
            ) {
                GlassRoundButton("跳到已完成", done = false) {
                    attManageId = null
                    focusManager.clearFocus()
                    scope.launch { scrollToItemSmooth(state, doneStart) }
                }
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = showTop && !batchMode && !sorting,
                enter = fadeIn(tween(520, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f))) +
                    androidx.compose.animation.scaleIn(
                        tween(520, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)), initialScale = 0.90f
                    ) +
                    androidx.compose.animation.slideInVertically(
                        tween(520, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)),
                        initialOffsetY = { (it * 0.21f).toInt() }
                    ),
                exit = fadeOut(tween(260)) + androidx.compose.animation.scaleOut(
                    tween(260, easing = FastOutSlowInEasing), targetScale = 0.90f
                ) + androidx.compose.animation.slideOutVertically(
                    tween(260, easing = FastOutSlowInEasing),
                    targetOffsetY = { (it * 0.21f).toInt() }
                ),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 44.dp, bottom = 26.dp)
            ) {
                GlassRoundButton("回到顶部", up = true) {
                    attManageId = null
                    // 一条连续运动：加速 → 巡航 → 按剩余距离自动减速，不分段、不瞬移。
                    scope.launch { scrollToItemSmooth(state, 0) }
                }
            }

            // 底部批量条（桌面 batchbar 的移动端形态）：固定在底部，不随列表滚。
            // 用滑入/淡出过渡进入选择模式，和普通列表形成明确的状态切换。
            androidx.compose.animation.AnimatedVisibility(
                visible = batchMode,
                enter = fadeIn(tween(220)) + slideInVertically(
                    animationSpec = tween(280, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)),
                    initialOffsetY = { it / 2 }
                ),
                exit = fadeOut(tween(160)) + slideOutVertically(
                    animationSpec = tween(200, easing = FastOutSlowInEasing),
                    targetOffsetY = { it / 2 }
                ),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                BatchBar(
                    picked = selected.size,
                    doneCount = doneCount,
                    busy = busy,
                    onClean = onBatchClean,
                    onTodo = { onBatchStatus(0) },
                    onDone = { onBatchStatus(1) },
                    onColor = onBatchColor,
                    onDelete = onBatchDelete
                )
            }
        }
    }
    }

}

/**
 * 下拉刷新停留时的小动画：三颗 4dp 圆点依次亮起，和标题栏的三点呼吸是同一套语言。
 * 不用圆环/箭头，免得又变回 Material3 默认那颗「丑刷新图标」。
 */
@Composable
private fun PullRefreshDots() {
    val t by rememberInfiniteTransition(label = "pullRefreshDots").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pullRefreshDotsPhase"
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        repeat(3) { index ->
            val phase = (t + index * 0.22f) % 1f
            val wave = if (phase <= 0.5f) phase * 2f else (1f - phase) * 2f
            Box(
                Modifier
                    .size(4.dp)
                    .background(Accent.copy(alpha = 0.28f + 0.72f * wave), CircleShape)
            )
        }
    }
}

/**
 * 桌面端筛选条 chip（style.css `.fstrip .chip`）：
 * 高 22dp、左右 9dp、全圆角、1dp 描边、11sp 文字，色点 7dp，条数 10sp 透明 .7；
 * 0 条时留在原位变暗（.45），选中态用该色 24% 底 + 56% 边 + 本色字（「全部」用中性白）。
 */
/**
 * 把「拖动之后的视觉顺序」翻译成 labels.json 的 order：
 * 命名色按看到的先后排前面，没起名的色位按 0..9 补在后面，永远给出一个完整的 0..9 排列。
 * 旧实现要求每个 hex 都能在旧 order 里找到槽位，order 一旦缺项就原样返回 → 拖了也白拖。
 */
private fun labelOrderOf(rows: List<Pair<String, String>>): List<Int> {
    val named = rows.mapNotNull { (hex, _) ->
        NOTE_COLORS.indexOfFirst { it.equals(hex, true) }.takeIf { it >= 0 }
    }.distinct()
    return named + (0..9).filter { it !in named }
}

/**
 * 优先级筛选条（桌面 .fstrip 的触屏版）：全部 / 各命名色 / 未设。
 * 长按拖动排序：按住约 400ms 提起 → 左右拖，越过邻居中线就换位 → 松手写回 labels.json 的 order（桌面共用同一份）。
 * 「全部」固定最前、「未设」固定最后，只有起了名的分类参与排序。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LabelStrip(
    strip: List<Pair<String, String>>,
    notes: List<Note>,
    hasNone: Boolean,
    colorFilter: String?,
    onPick: (String?) -> Unit,
    order: List<Int>,
    onLabelOrder: (List<Int>) -> Unit
) {
    // 官方 reorderableItem + LazyRow：长按约 500ms 才提起，横向滑动优先滚动；
    // 边缘自动滚、让位/落位动画都由 compose-dnd 负责。手写拖动已经全部删掉。
    val dnd = rememberDragAndDropState<Pair<String, String>>(dragAfterLongPress = true)
    val listState = rememberLazyListState()
    var rows by remember(strip) { mutableStateOf(strip) }
    val haptic = LocalHapticFeedback.current

    fun move(dragged: Pair<String, String>, target: Pair<String, String>): List<Pair<String, String>> {
        val from = rows.indexOfFirst { it.first == dragged.first }
        val to = rows.indexOfFirst { it.first == target.first }
        if (from < 0 || to < 0 || from == to) return rows
        return rows.toMutableList().apply {
            val item = removeAt(from)
            add(to, item)
        }
    }

    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                label = "全部",
                count = -1,
                on = colorFilter == null,
                accent = Accent,
                onClick = { onPick(null) }
            )
            DragAndDropContainer(
                state = dnd,
                modifier = Modifier.weight(1f)
            ) {
                LazyRow(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .dragAutoScroll(state = dnd, lazyListState = listState),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(rows, key = { it.first }) { row ->
                        val hex = row.first
                        val name = row.second
                        val c = colorOf(hex) ?: Accent
                        val n = notes.count { it.color.trim().equals(hex, true) }
                        Box(
                            Modifier
                                // 让位 480ms；落位 360ms。库负责长按/自动滚/阴影。
                                .animateItem(
                                    placementSpec = tween(
                                        durationMillis = 480,
                                        easing = CubicBezierEasing(0.25f, 0.46f, 0.45f, 0.94f)
                                    )
                                )
                                .reorderableItem(
                                    key = hex,
                                    data = row,
                                    state = dnd,
                                    onDragEnter = { dragged ->
                                        val moved = move(dragged.data, row)
                                        if (moved !== rows) {
                                            rows = moved
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                    },
                                    onDragEnd = { onLabelOrder(labelOrderOf(rows)) },
                                    dropAnimationSpec = tween(
                                        durationMillis = 360,
                                        easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
                                    ),
                                    draggableContent = {
                                        Box(
                                            Modifier
                                                .shadow(12.dp, RoundedCornerShape(999.dp))
                                                .graphicsLayer {
                                                    scaleX = 1.06f
                                                    scaleY = 1.06f
                                                }
                                        ) {
                                            FilterChip(
                                                label = name,
                                                count = n,
                                                dot = c,
                                                on = colorFilter.equals(hex, true),
                                                accent = c,
                                                onClick = {}
                                            )
                                        }
                                    }
                                )
                        ) {
                            FilterChip(
                                label = name,
                                count = n,
                                dot = c,
                                on = colorFilter.equals(hex, true),
                                accent = c,
                                onClick = { onPick(if (colorFilter.equals(hex, true)) null else hex) }
                            )
                        }
                    }
                }
            }
            if (hasNone) {
                FilterChip(
                    label = "未设",
                    count = notes.count { it.color.isBlank() },
                    dot = null,
                    on = colorFilter == "__none__",
                    accent = Accent,
                    onClick = { onPick(if (colorFilter == "__none__") null else "__none__") }
                )
            }
        }
    }
}

@Composable
private fun FilterChip(
    label: String,
    count: Int,
    dot: Color? = null,
    on: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    val isNone = dot == null && count >= 0             // 「未设」：虚线空心点
    val isAll = dot == null && count < 0               // 「全部」：无点无数，中性白选中态
    val neutral = isNone || isAll
    val fg = if (!on) Sub else if (neutral) Fg else accent
    Row(
        Modifier
            .height(22.dp)
            // 圆角从「全圆（999dp 胶囊）」收到 8dp：卡片 13、缩略图 10，胶囊原来太圆，
            // 跟整体这套方形圆角不搭。8dp 是小圆角胶囊，和桌面端也一致。
            .clip(RoundedCornerShape(8.dp))
            .background(
                when {
                    !on -> Color.Transparent
                    neutral -> Color.White.copy(alpha = 0.10f)
                    else -> accent.copy(alpha = 0.24f)
                }
            )
            .border(
                1.dp,
                when {
                    !on -> LineSoft
                    neutral -> Color.White.copy(alpha = 0.28f)
                    else -> accent.copy(alpha = 0.56f)
                },
                RoundedCornerShape(8.dp)
            )
            .alpha(if (count == 0 && !on) 0.45f else 1f)
            // 点击由外层行的手势统一处理（chip 各自挂 clickable 会消费 down，把行的长按拖挤掉）
            .padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        when {
            dot != null -> Box(Modifier.size(7.dp).clip(RoundedCornerShape(4.dp)).background(dot))
            else -> if (isNone) Canvas(Modifier.size(7.dp)) {
                drawCircle(
                    color = Color(0xFF57665F),
                    radius = size.minDimension / 2f - 0.5.dp.toPx(),
                    style = Stroke(
                        width = 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(
                            floatArrayOf(1.3.dp.toPx(), 1.1.dp.toPx())
                        )
                    )
                )
            }
        }
        if (dot != null || isNone) Spacer(Modifier.width(5.dp))
        Text(label, fontSize = 11.sp, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (count >= 0) {
            Spacer(Modifier.width(1.dp))
            Text("$count", fontSize = 10.sp, color = fg.copy(alpha = 0.7f), maxLines = 1)
        }
    }
}

/**
 * 底部批量操作条（桌面 batchbar 的移动端形态）。
 * 角色和顶部上下文栏分开：顶部负责退出/全选，底部只放对已选笔记的批量动作。
 * 手机上宽度有限，收成：已选计数 + 清理 + 待办 + 已办 + 颜色 + 删除，横向可滚。
 */
@Composable
private fun BatchBar(
    picked: Int,
    doneCount: Int,
    busy: Boolean,
    onClean: () -> Unit,
    onTodo: () -> Unit,
    onDone: () -> Unit,
    onColor: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val none = picked == 0 || busy
    Surface(
        color = Color(0xFF0E1713),
        shape = RoundedCornerShape(14.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, Accent.copy(alpha = 0.26f)),
        modifier = modifier.padding(start = 12.dp, end = 12.dp, bottom = 14.dp)
    ) {
        Row(
            Modifier
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 一根很短的强调条 + 计数：这是「操作条」，不是普通页面里的另一排按钮。
            Box(
                Modifier
                    .width(3.dp)
                    .height(18.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Accent.copy(alpha = if (picked > 0) 0.95f else 0.30f))
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "已选 $picked",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = if (picked > 0) Accent else Faint,
                maxLines = 1,
                modifier = Modifier.padding(end = 12.dp)
            )
            // 桌面 batchbar 的「清理」：不用勾选，把已完成的全搬进回收站
            BatchAction("清理", enabled = doneCount > 0) { if (!busy && doneCount > 0) onClean() }
            BatchAction("待办") { if (!none) onTodo() }
            BatchAction("已办") { if (!none) onDone() }
            BatchAction("颜色") { if (!none) onColor() }
            BatchAction("删除", danger = true) { if (!none) onDelete() }
        }
    }
}

@Composable
private fun BatchAction(label: String, danger: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Text(
        label,
        fontSize = 12.sp,
        color = when {
            !enabled -> Faint.copy(alpha = 0.45f)
            danger -> Danger
            else -> Fg.copy(alpha = 0.86f)
        },
        modifier = Modifier
            .combinedClickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 8.dp)
    )
}

/**
 * 桌面端 .totop 的放大版：56dp 玻璃圆钮、图标 22dp；右下角按 44dp 外边距摆放，
 * 上钮底 26dp、下钮底 94dp（两颗之间留 12dp），比原来更靠中间、更靠上，也更好点。
 * 按下缩到 0.92，对应桌面端 :active；出现/消失由外层 AnimatedVisibility 负责。
 */
@Composable
private fun GlassRoundButton(desc: String, up: Boolean = false, done: Boolean = false, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = tween(durationMillis = 120, easing = FastOutSlowInEasing),
        label = "glassPress"
    )
    val tint = if (done) Color(0xFF5FD3A6) else Fg.copy(alpha = 0.76f)
    // 桌面端正常态是 card(#2E3C37) 76% 透明度，不是现在这种接近纯黑的底；
    // 完成态保留深绿底，保证在浅色卡片上也看得清绿色勾。
    val fill = if (done) Color(0xFF1A3028).copy(alpha = 0.88f)
    else Color(0xFF2E3C37).copy(alpha = 0.76f)
    val edge = if (done) Color(0xFF5FD3A6).copy(alpha = 0.55f) else Color.White.copy(alpha = 0.12f)
    Box(
        Modifier
            .size(56.dp)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .drawBehind {
                // 桌面端「跳到已完成」外圈那层 4px 绿色光晕
                if (done) {
                    drawCircle(
                        color = Color(0xFF5FD3A6).copy(alpha = 0.16f),
                        radius = size.minDimension / 2f + 4.dp.toPx()
                    )
                }
                // 桌面 .totop 的 inset 0 1px 0 rgba(255,255,255,.10)：给圆钮上沿补一道玻璃高光
                drawArc(
                    color = Color.White.copy(alpha = 0.10f),
                    startAngle = 205f,
                    sweepAngle = 130f,
                    useCenter = false,
                    topLeft = Offset(1.dp.toPx(), 1.dp.toPx()),
                    size = Size(size.width - 2.dp.toPx(), size.height - 2.dp.toPx()),
                    style = Stroke(width = 1.dp.toPx())
                )
            }
            .shadow(
                elevation = 10.dp,
                shape = CircleShape,
                clip = false,
                ambientColor = Color.Black.copy(alpha = 0.36f),
                spotColor = Color.Black.copy(alpha = 0.36f)
            )
            .clip(CircleShape)
            .background(fill)
            .border(1.dp, edge, CircleShape)
            .semantics { contentDescription = desc }
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.size(22.dp)) {
            val s = size.width / 16f
            val stroke = Stroke(width = 1.7f * s, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val p = Path()
            if (up) {
                p.moveTo(8f * s, 12.5f * s)
                p.lineTo(8f * s, 3.8f * s)
                p.moveTo(3.8f * s, 8f * s)
                p.lineTo(8f * s, 3.8f * s)
                p.lineTo(12.2f * s, 8f * s)
            } else {
                p.moveTo(3.4f * s, 8.5f * s)
                p.lineTo(6.5f * s, 11.5f * s)
                p.lineTo(12.6f * s, 4.7f * s)
            }
            drawPath(p, color = tint, style = stroke)
        }
    }
}

/** 顶部只有一行：图标 + 名字 + 批量编辑 + 头像。回收站和刷新都不再放在这里。 */
@Composable
private fun SlimBar(
    email: String,
    count: Int,
    busy: Boolean,
    refreshing: Boolean = false,
    refreshNotice: String? = null,
    refreshNoticeError: Boolean = false,
    onLogout: () -> Unit,
    sortMode: Boolean = false,
    onSortDone: () -> Unit = {},
    onSortCancel: () -> Unit = {},
    /** 批量编辑入口（桌面标题栏 BtnBatch）；激活时按钮高亮 */
    batchMode: Boolean = false,
    /** 批量模式已选条数：标题栏直接显示，不再只靠底部多出来的按钮暗示 */
    selectedCount: Int = 0,
    onToggleBatch: () -> Unit = {},
    /** 批量模式标题栏右侧「全选」 */
    onBatchAll: () -> Unit = {},
    /** 右上角头像 → 个人中心 / 设置（桌面端点设置图标是同一个地方） */
    onOpenProfile: () -> Unit = {},
    /** 用户头像（自己选的那张）；为空时用账号首字母占位 */
    avatar: ImageBitmap? = null,
    avatarLetter: String = ""
) {
    // 排序模式：标题栏换成「取消 / 完成」，跟桌面端进入拖动后禁用其它按钮一个意思
    if (sortMode) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onSortCancel, contentPadding = PaddingValues(horizontal = 10.dp)) {
                Text("取消", fontSize = 12.5.sp, color = Sub)
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("调整顺序", fontSize = 13.sp, color = Fg, fontWeight = FontWeight.Medium)
                Text("长按任意卡片拖动，同区内换位置", fontSize = 9.5.sp, color = Faint)
            }
            TextButton(
                onClick = onSortDone,
                enabled = !busy,
                contentPadding = PaddingValues(horizontal = 10.dp)
            ) {
                Text(if (busy) "保存中" else "完成", fontSize = 12.5.sp, color = Accent, fontWeight = FontWeight.Medium)
            }
        }
        return
    }
    // 批量模式：整条标题栏换成「选择模式」的上下文栏，而不是在普通标题栏上多挂两个按钮。
    // 成熟多选（相册/邮件/文件管理器）都是这个结构：左上退出、中间实时选中数、右上全选；
    // 普通模式的头像、刷新、批量入口全部让位，避免看起来还像平常的列表。
    if (batchMode) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(Accent.copy(alpha = 0.07f))
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BatchExitButton(onClick = onToggleBatch)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "已选 $selectedCount 项",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Fg,
                        maxLines = 1
                    )
                    Text(
                        if (count > 0) "共 $count 条 · 轻点卡片选择" else "还没有笔记可选",
                        fontSize = 10.sp,
                        color = Sub,
                        maxLines = 1
                    )
                }
                TextButton(
                    onClick = onBatchAll,
                    enabled = selectedCount < count && count > 0,
                    contentPadding = PaddingValues(horizontal = 10.dp)
                ) {
                    Text(
                        if (selectedCount >= count && count > 0) "已全选" else "全选",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (selectedCount < count && count > 0) Accent else Faint
                    )
                }
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(Accent.copy(alpha = 0.30f))
            )
        }
        return
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 左边跟桌面端同一个标：深色圆角方块 + 一个绿勾，字号放到 21sp
        Box(modifier = Modifier.size(26.dp), contentAlignment = Alignment.Center) {
            AppMark(26.dp)
        }
        Spacer(Modifier.width(9.dp))
        Text("随记", fontSize = 21.sp, fontWeight = FontWeight.SemiBold, color = Fg)
        // 批量编辑紧跟「随记」——桌面端 BtnBatch 就在标题右边 10px，不是甩到最右侧
        Spacer(Modifier.width(10.dp))
        BatchIconButton(active = false, onClick = onToggleBatch)
        Spacer(Modifier.weight(1f))
        // 下拉刷新结果只在这里停一小会；刷新进行中仍用三点呼吸，不再往底部塞 toast。
        androidx.compose.animation.AnimatedVisibility(
            visible = refreshNotice != null && !refreshing,
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(180))
        ) {
            Text(
                refreshNotice.orEmpty(),
                fontSize = 10.5.sp,
                color = if (refreshNoticeError) Danger else Sub,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier
                    .widthIn(max = 124.dp)
                    .padding(end = 8.dp)
            )
        }
        // 刷新状态只用标题栏的三点呼吸动画表达，不再放「同步中…」这类文字。
        // 固定 24dp 槽位，动画出现/消失时头像不会左右跳。
        Box(
            Modifier.width(24.dp).height(16.dp),
            contentAlignment = Alignment.CenterEnd
        ) {
            androidx.compose.animation.AnimatedVisibility(
                visible = refreshing,
                enter = fadeIn(tween(200)),
                exit = fadeOut(tween(200))
            ) {
                HeaderSyncDots(Modifier.padding(end = 8.dp))
            }
        }
        // 回收站入口收进「设置 → 数据」；顶部不再放回收站和刷新按钮。
        // 刷新只由列表整体下拉触发，避免同一功能出现第二个入口。
        AvatarButton(avatar = avatar, letter = avatarLetter, onClick = onOpenProfile)
    }
}

/**
 * 标题栏刷新动画：三点错峰呼吸。
 * 用正弦波驱动位移、缩放和透明度，循环首尾同相位，不会有跳帧；
 * 只有 16dp 宽，不抢标题，也不再画圆形箭头那一套。
 */
@Composable
private fun HeaderSyncDots(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "headerSync")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "headerSyncPhase"
    )
    val liftPx = with(LocalDensity.current) { 2.2.dp.toPx() }
    Row(
        modifier.height(16.dp),
        horizontalArrangement = Arrangement.spacedBy(3.2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(3) { i ->
            val p = (phase + i * 0.22f) % 1f
            val wave = kotlin.math.sin((p * 2f * kotlin.math.PI).toDouble()).toFloat()
            val lift = (wave + 1f) / 2f
            Box(
                Modifier
                    .size(3.2.dp)
                    .graphicsLayer {
                        translationY = -liftPx * lift
                        val s = 0.72f + 0.42f * lift
                        scaleX = s
                        scaleY = s
                        alpha = 0.32f + 0.68f * lift
                    }
                    .background(Accent, CircleShape)
            )
        }
    }
}

/**
 * 「随记」那枚标：深色圆角方块 + 一笔绿勾。头部标题和左右滑的「松手完成」共用同一套画法，
 * alpha / scale 可调，方便做「滑到位才亮起来」。
 */
@Composable
private fun AppMark(sizeDp: Dp, alpha: Float = 1f, scale: Float = 1f, checkTint: Color = Accent) {
    Canvas(
        Modifier
            .size(sizeDp)
            .graphicsLayer {
                this.alpha = alpha
                scaleX = scale
                scaleY = scale
            }
    ) {
        val w = size.width
        val h = size.height
        val r = CornerRadius(w * 0.307f, w * 0.307f)
        drawRoundRect(color = Color(0xFF14201B), cornerRadius = r)
        drawRoundRect(
            color = Color.White.copy(alpha = 0.07f),
            cornerRadius = r,
            style = Stroke(width = w * 0.038f)
        )
        // 勾：跟图标里那一笔同角度
        val p = Path().apply {
            moveTo(w * 0.26f, h * 0.52f)
            lineTo(w * 0.44f, h * 0.70f)
            lineTo(w * 0.76f, h * 0.32f)
        }
        drawPath(
            p, checkTint,
            style = Stroke(width = w * 0.10f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

/** 右上角个人中心：有自定义头像就贴图，没有就用账号首字母（不再画那个小人剪影）。 */
@Composable
private fun AvatarButton(avatar: ImageBitmap?, letter: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(if (avatar == null) Accent.copy(alpha = 0.16f) else Color(0x0FFFFFFF))
            .border(1.dp, if (avatar == null) Accent.copy(alpha = 0.30f) else LineSoft, CircleShape)
            .semantics { contentDescription = "个人中心" }
            .combinedClickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (avatar != null) {
            Image(
                bitmap = avatar,
                contentDescription = "头像",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else {
            Text(
                letter.ifBlank { "我" },
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = Accent
            )
        }
    }
}

/** 批量编辑入口：桌面端标题栏那颗「三个勾 + 三条线」的清单图标，1:1 搬过来。 */
/** 批量模式左上角的退出键：一个明确的 X，和普通模式的「批量」图标区分开。 */
@Composable
private fun BatchExitButton(onClick: () -> Unit) {
    Box(
        Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.07f))
            .border(1.dp, Accent.copy(alpha = 0.42f), CircleShape)
            .semantics { contentDescription = "退出批量编辑" }
            .combinedClickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.size(13.dp)) {
            val c = Fg.copy(alpha = 0.88f)
            val sw = 1.7.dp.toPx()
            drawLine(
                c,
                Offset(size.width * 0.18f, size.height * 0.18f),
                Offset(size.width * 0.82f, size.height * 0.82f),
                sw,
                StrokeCap.Round
            )
            drawLine(
                c,
                Offset(size.width * 0.82f, size.height * 0.18f),
                Offset(size.width * 0.18f, size.height * 0.82f),
                sw,
                StrokeCap.Round
            )
        }
    }
}

@Composable
private fun BatchIconButton(active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(26.dp)
            .clip(CircleShape)
            .background(if (active) Accent.copy(alpha = 0.18f) else Color(0x14FFFFFF))
            .border(1.dp, if (active) Accent.copy(alpha = 0.45f) else LineFaint, CircleShape)
            .semantics { contentDescription = if (active) "退出批量" else "批量编辑" }
            .combinedClickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.size(15.dp)) {
            val c = if (active) Accent else Fg.copy(alpha = 0.74f)
            val sw = 1.5.dp.toPx()
            val w = size.width
            val h = size.height
            repeat(3) { i ->
                val y = h * (0.24f + 0.28f * i)
                // 左边一个勾
                drawLine(c, Offset(w * 0.08f, y), Offset(w * 0.17f, y + h * 0.10f), sw, StrokeCap.Round)
                drawLine(c, Offset(w * 0.17f, y + h * 0.10f), Offset(w * 0.32f, y - h * 0.08f), sw, StrokeCap.Round)
                // 右边一条线
                drawLine(c, Offset(w * 0.50f, y), Offset(w * 0.94f, y), sw, StrokeCap.Round)
            }
        }
    }
}

/** 批量模式下多出来的「删已完成」：垃圾桶 + 勾，右下角带条数。 */
@Composable
private fun CleanDoneButton(enabled: Boolean, count: Int, onClick: () -> Unit) {
    val tint = if (enabled) Color(0xFFE0796F) else Fg.copy(alpha = 0.32f)
    Row(
        Modifier
            .height(30.dp)
            .clip(RoundedCornerShape(15.dp))
            .background(if (enabled) Color(0x1FE0796F) else Color(0x0FFFFFFF))
            .border(1.dp, if (enabled) Color(0x4DE0796F) else LineFaint, RoundedCornerShape(15.dp))
            .semantics { contentDescription = "把已完成全部移入回收站" }
            .combinedClickable(enabled = enabled, onClick = onClick)
            .padding(start = 8.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Canvas(Modifier.size(13.dp)) {
            val sw = 1.4.dp.toPx()
            val w = size.width
            val h = size.height
            drawLine(tint, Offset(w * 0.10f, h * 0.22f), Offset(w * 0.90f, h * 0.22f), sw, StrokeCap.Round)
            drawLine(tint, Offset(w * 0.32f, h * 0.22f), Offset(w * 0.32f, h * 0.08f), sw, StrokeCap.Round)
            drawLine(tint, Offset(w * 0.68f, h * 0.08f), Offset(w * 0.68f, h * 0.22f), sw, StrokeCap.Round)
            drawLine(tint, Offset(w * 0.32f, h * 0.08f), Offset(w * 0.68f, h * 0.08f), sw, StrokeCap.Round)
            drawLine(tint, Offset(w * 0.20f, h * 0.22f), Offset(w * 0.30f, h * 0.92f), sw, StrokeCap.Round)
            drawLine(tint, Offset(w * 0.80f, h * 0.22f), Offset(w * 0.70f, h * 0.92f), sw, StrokeCap.Round)
            drawLine(tint, Offset(w * 0.30f, h * 0.92f), Offset(w * 0.70f, h * 0.92f), sw, StrokeCap.Round)
        }
        Spacer(Modifier.width(5.dp))
        Text(
            if (count > 0) "删已完成 $count" else "删已完成",
            fontSize = 11.sp,
            color = tint,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

/* ------------------------------ 设置 / 个人中心 ------------------------------ */

/**
 * 个人中心 = 桌面端「设置」面板的移动端形态。
 * 桌面有 5 组（外观 / 分类名称 / 操作习惯 / 截图识别 / 数据），手机上：
 *  · 截图识别不搬（手机端加号已改成「加本地文件」）
 *  · 开机自启、右键设完成、关闭收托盘三条也没有对应语义，换成手机上真正有用的两条开关
 *  · 数据目录固定为 OneDrive 文档/数据/随记（只读展示），另补附件缓存与回收站
 */
@Composable
internal fun SettingsSheet(
    email: String,
    version: String,
    themeId: Int,
    onTheme: (Int) -> Unit,
    swipeToDone: Boolean,
    onSwipeToDone: (Boolean) -> Unit,
    autoDl: Boolean,
    onAutoDl: (Boolean) -> Unit,
    /** 链接默认打开方式：false = 系统浏览器，true = App 内 WebView */
    linkInApp: Boolean,
    onLinkInApp: (Boolean) -> Unit,
    clipboardLinkPrompt: Boolean,
    onClipboardLinkPrompt: (Boolean) -> Unit,
    labels: NotesRepo.Labels,
    onSaveLabels: (List<String>) -> Unit,
    cacheText: String,
    onClearCache: () -> Unit,
    trashCount: Int,
    onOpenTrash: () -> Unit,
    onLogout: () -> Unit,
    onClose: () -> Unit,
    /** 头像：为空显示首字母；点一下从相册选（应用只申请了 Files.ReadWrite，拿不到微软账号照片） */
    avatar: ImageBitmap? = null,
    avatarLetter: String = "",
    onPickAvatar: () -> Unit = {},
    onResetAvatar: () -> Unit = {}
) {
    var names by remember(labels) { mutableStateOf(labels.names) }
    val dirty = names != labels.names
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Bg
        ) {
            Column(Modifier.fillMaxSize().statusBarsPadding()) {
                // 顶栏：关闭 + 标题（跟桌面 .panel .hd 一个语气）
                Row(
                    Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 6.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onClose, contentPadding = PaddingValues(horizontal = 10.dp)) {
                        Text("关闭", fontSize = 12.5.sp, color = Sub)
                    }
                    Text(
                        "设置",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = Fg,
                        modifier = Modifier.weight(1f),
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.width(52.dp))
                }

                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                ) {
                    // ── 账号 ──
                    SGroup("账号") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // 头像：点一下就从相册换一张
                            Box(
                                Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(if (avatar == null) Accent.copy(alpha = 0.16f) else Color(0x0FFFFFFF))
                                    .border(1.dp, if (avatar == null) Accent.copy(alpha = 0.30f) else LineSoft, CircleShape)
                                    .semantics { contentDescription = "更换头像" }
                                    .combinedClickable(onClick = onPickAvatar),
                                contentAlignment = Alignment.Center
                            ) {
                                if (avatar != null) {
                                    Image(
                                        bitmap = avatar,
                                        contentDescription = "头像",
                                        modifier = Modifier.fillMaxSize(),
                                        contentScale = ContentScale.Crop
                                    )
                                } else {
                                    Text(
                                        avatarLetter.ifBlank { "我" },
                                        fontSize = 17.sp,
                                        color = Accent,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    email.ifBlank { "未登录" },
                                    fontSize = 13.sp,
                                    color = Fg,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text("版本 $version · OneDrive 同步", fontSize = 10.5.sp, color = Faint)
                                Text(
                                    if (avatar == null) "点头像，从相册选一张" else "点头像可换一张",
                                    fontSize = 10.sp,
                                    color = Accent.copy(alpha = 0.80f),
                                    modifier = Modifier
                                        .padding(top = 2.dp)
                                        .combinedClickable(onClick = onPickAvatar)
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (avatar != null) SmallGhost("恢复默认头像") { onResetAvatar() }
                            SmallGhost("退出登录", danger = true) { onLogout() }
                        }
                    }

                    // ── 外观（桌面「外观」组：色板）──
                    SGroup("外观") {
                        Text("主题", fontSize = 11.5.sp, color = Sub)
                        Spacer(Modifier.height(8.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            THEME_PRESETS.forEach { p ->
                                val on = p.id == themeId
                                Row(
                                    Modifier
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(if (on) Accent.copy(alpha = 0.16f) else Color(0x0FFFFFFF))
                                        .border(
                                            1.dp,
                                            if (on) Accent.copy(alpha = 0.55f) else LineFaint,
                                            RoundedCornerShape(9.dp)
                                        )
                                        .combinedClickable { onTheme(p.id) }
                                        .padding(horizontal = 9.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        Modifier.size(10.dp).clip(CircleShape)
                                            .background(Color(p.accent))
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        p.name,
                                        fontSize = 11.sp,
                                        color = if (on) Fg else Sub
                                    )
                                }
                            }
                        }
                    }

                    // ── 分类名称（写回 labels.json，桌面共用）──
                    SGroup("分类名称") {
                        Text(
                            "给每个色位起个名字（最多 5 个字），两端共用同一份 labels.json",
                            fontSize = 10.5.sp, color = Faint
                        )
                        Spacer(Modifier.height(8.dp))
                        NotesRepo.NOTE_COLORS.forEachIndexed { i, hex ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    Modifier.size(12.dp).clip(CircleShape).background(colorOf(hex) ?: Accent)
                                )
                                Spacer(Modifier.width(10.dp))
                                BasicTextField(
                                    value = names.getOrElse(i) { "" },
                                    onValueChange = { v ->
                                        if (v.length <= 5) {
                                            names = names.toMutableList().also { it[i] = v }
                                        }
                                    },
                                    singleLine = true,
                                    textStyle = TextStyle(fontSize = 12.5.sp, color = Fg),
                                    cursorBrush = SolidColor(Accent),
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color(0x0DFFFFFF))
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    decorationBox = { inner ->
                                        if (names.getOrElse(i) { "" }.isBlank()) {
                                            Text("未命名", fontSize = 12.5.sp, color = Faint.copy(alpha = 0.65f))
                                        }
                                        inner()
                                    }
                                )
                                if (names.getOrElse(i) { "" }.isNotBlank()) {
                                    Spacer(Modifier.width(4.dp))
                                    Box(
                                        Modifier.size(24.dp).clip(CircleShape)
                                            .combinedClickable {
                                                names = names.toMutableList().also { it[i] = "" }
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Canvas(Modifier.size(9.dp)) {
                                            val c = Faint
                                            drawLine(c, Offset.Zero, Offset(size.width, size.height), 1.3.dp.toPx(), StrokeCap.Round)
                                            drawLine(c, Offset(size.width, 0f), Offset(0f, size.height), 1.3.dp.toPx(), StrokeCap.Round)
                                        }
                                    }
                                }
                            }
                        }
                        if (dirty) {
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SmallGhost("保存") { onSaveLabels(names) }
                                SmallGhost("还原") { names = labels.names }
                            }
                        }
                    }

                    // ── 操作习惯 ──
                    SGroup("操作习惯") {
                        SSwitchRow("左右滑切换完成 / 待办", "关掉后只能点左边的勾或长按菜单改状态", swipeToDone, onSwipeToDone)
                        SSwitchRow("10MB 以下的附件自动下载", "关掉后所有文件都要点一下才下", autoDl, onAutoDl)
                        SSwitchRow(
                            "剪贴板链接提醒",
                            "进入 App 时，剪贴板里是链接就在底部提示存成待办",
                            clipboardLinkPrompt,
                            onClipboardLinkPrompt
                        )

                        // 链接打开方式：两枚小胶囊，当前选中的那枚带主色底。
                        // 桌面端没有这一项 —— 桌面上点了就是交给系统浏览器，手机才需要「留在 App 里」。
                        Row(
                            Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("卡片里的链接", fontSize = 12.5.sp, color = Fg)
                                Text(
                                    if (linkInApp) "在随记内打开，返回键回到列表"
                                    else "交给系统默认浏览器",
                                    fontSize = 10.5.sp, color = Faint
                                )
                            }
                            listOf("浏览器" to false, "App 内" to true).forEach { (label, inApp) ->
                                val sel = linkInApp == inApp
                                Text(
                                    label,
                                    fontSize = 11.sp,
                                    color = if (sel) Accent else Sub,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(if (sel) Accent.copy(alpha = 0.12f) else Color.Transparent)
                                        .border(
                                            1.dp,
                                            if (sel) Accent.copy(alpha = 0.45f) else LineSoft,
                                            RoundedCornerShape(7.dp)
                                        )
                                        .combinedClickable { if (!sel) onLinkInApp(inApp) }
                                        .padding(horizontal = 9.dp, vertical = 5.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                            }
                        }
                    }

                    // ── 数据 ──
                    SGroup("数据") {
                        SInfoRow("同步目录", "OneDrive / 文档 / 数据 / 随记")
                        SInfoRow("附件缓存", cacheText)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SmallGhost("清空缓存") { onClearCache() }
                            SmallGhost("回收站 ${if (trashCount > 0) trashCount else ""}".trim()) { onOpenTrash() }
                        }
                        Text(
                            "只清本机附件和未下完的残片；云端原件、笔记数据不动。",
                            fontSize = 10.sp,
                            color = Faint,
                            lineHeight = 14.sp,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }

                    Spacer(Modifier.height(26.dp))
                }
            }
        }
    }
}

@Composable
private fun SGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(CardSoft)
            .border(1.dp, LineFaint, RoundedCornerShape(14.dp))
            .padding(14.dp)
    ) {
        Text(title, fontSize = 11.sp, color = Faint, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(10.dp))
        content()
    }
}

@Composable
private fun SInfoRow(k: String, v: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(k, fontSize = 12.5.sp, color = Sub, modifier = Modifier.weight(1f))
        Text(v, fontSize = 11.5.sp, color = Fg.copy(alpha = 0.82f), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SSwitchRow(k: String, hint: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(k, fontSize = 12.5.sp, color = Fg)
            Text(hint, fontSize = 10.sp, color = Faint, lineHeight = 13.sp)
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = on,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color(0xFF06120E),
                checkedTrackColor = Accent,
                uncheckedThumbColor = Color(0xFF8A9A93),
                uncheckedTrackColor = Color(0x1FFFFFFF),
                uncheckedBorderColor = LineSoft
            )
        )
    }
}

@Composable
private fun SmallGhost(label: String, danger: Boolean = false, onClick: () -> Unit) {
    val c = if (danger) Color(0xFFE0796F) else Sub
    Box(
        Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(if (danger) Color(0x1FE0796F) else Color(0x12FFFFFF))
            .border(1.dp, if (danger) Color(0x4DE0796F) else LineFaint, RoundedCornerShape(9.dp))
            .combinedClickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp)
    ) {
        Text(label, fontSize = 11.5.sp, color = c)
    }
}

/* ------------------------------ 输入区 ------------------------------ */
@OptIn(ExperimentalLayoutApi::class)
/** 加号菜单的一行：跟随当前主题 Accent/CardSoft/Fg/Sub，不写死绿色。 */
@Composable
private fun AddMenuRow(
    title: String,
    subtitle: String,
    accent: Color,
    onClick: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(9.dp))
            .combinedClickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(accent.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Canvas(Modifier.size(14.dp)) {
                val c = accent
                if (title.startsWith("图片")) {
                    drawRoundRect(
                        color = c.copy(alpha = 0.85f),
                        cornerRadius = CornerRadius(1.5.dp.toPx()),
                        style = Stroke(1.3.dp.toPx())
                    )
                    drawPath(
                        Path().apply {
                            moveTo(size.width * 0.18f, size.height * 0.78f)
                            lineTo(size.width * 0.42f, size.height * 0.50f)
                            lineTo(size.width * 0.62f, size.height * 0.70f)
                            lineTo(size.width * 0.80f, size.height * 0.48f)
                            lineTo(size.width * 0.90f, size.height * 0.78f)
                            close()
                        },
                        color = c.copy(alpha = 0.75f)
                    )
                } else {
                    drawPath(
                        Path().apply {
                            moveTo(size.width * 0.18f, size.height * 0.08f)
                            lineTo(size.width * 0.62f, size.height * 0.08f)
                            lineTo(size.width * 0.84f, size.height * 0.30f)
                            lineTo(size.width * 0.84f, size.height * 0.92f)
                            lineTo(size.width * 0.18f, size.height * 0.92f)
                            close()
                        },
                        color = c.copy(alpha = 0.85f),
                        style = Stroke(1.3.dp.toPx())
                    )
                    drawLine(c.copy(alpha = 0.60f), Offset(size.width * 0.32f, size.height * 0.55f), Offset(size.width * 0.70f, size.height * 0.55f), 1.2.dp.toPx())
                    drawLine(c.copy(alpha = 0.45f), Offset(size.width * 0.32f, size.height * 0.70f), Offset(size.width * 0.60f, size.height * 0.70f), 1.2.dp.toPx())
                }
            }
        }
        Spacer(Modifier.width(10.dp))
        Column {
            Text(title, fontSize = 13.sp, color = Fg, fontWeight = FontWeight.Medium)
            Text(subtitle, fontSize = 10.5.sp, color = Sub, maxLines = 1)
        }
    }
}

@Composable
private fun Composer(
    value: String,
    focus: FocusRequester,
    onChange: (String) -> Unit,
    onCreate: () -> Unit,
    onClear: () -> Unit,
    count: Int = -1,
    /** 输入框里的占位附件（草稿，外部状态：进程被杀也不会丢） */
    pending: List<DraftPick> = emptyList(),
    /** 加号选完文件：交给 Activity 复制进草稿目录并持久化 */
    onPickFiles: (List<Uri>) -> Unit = {},
    onRemovePick: (String) -> Unit = {},
    /** 拖动排序过程中的预览顺序（高频，不落盘） */
    onReorderPicks: (List<DraftPick>) -> Unit = { _ -> },
    /** 松手：把当前顺序落盘 */
    onReorderDone: () -> Unit = {},
    /** 把输入框在窗口里的位置报给外层：外层用它判断「这一下点在输入框里还是别处」，
     *  只有点别处才收焦点，不然点输入框会被自己清掉、键盘永远起不来。 */
    onWinRect: (Rect) -> Unit = {},
    /** 光标进输入框（点进来、或外部 requestFocus）时通知外层：附件角标该收了 */
    onFocusEnter: () -> Unit = {}
) {
    // 加号 = 添加手机本地文件（任意类型，可多选）。桌面端的截图识别手机上不需要。
    val ctx = LocalContext.current
    var addMenu by remember { mutableStateOf(false) }
    // 拖动排序：boxes 是各格的窗口矩形，dragCenter 是被拖格中心的窗口坐标
    var dragId by remember { mutableStateOf<String?>(null) }
    var dragOff by remember { mutableStateOf(Offset.Zero) }
    var dragCenter by remember { mutableStateOf(Offset.Zero) }
    var boxes by remember { mutableStateOf<Map<String, Rect>>(emptyMap()) }
    val pickAnimSpec = remember {
        tween<IntOffset>(durationMillis = 360, easing = CubicBezierEasing(0.25f, 0.46f, 0.45f, 0.94f))
    }

    val mediaPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(9)
    ) { uris -> if (uris.isNotEmpty()) onPickFiles(uris) }
    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> if (uris.isNotEmpty()) onPickFiles(uris) }

    // 有占位文件时「新建」= 文字 + 附件一起建；只按类型分流由调用方决定
    val submit = {
        if (value.trim().isNotEmpty() || pending.isNotEmpty()) onCreate()
    }

    /* 拖动排序：按「阅读顺序」决定插到哪一格前面/后面，顺序一变就让其它格走 FLIP 让位 */
    fun reorderTo(pointer: Offset) {
        val id = dragId ?: return
        val others = pending.filter { it.id != id }
        if (others.isEmpty()) return
        var best = -1
        var bestD = Float.MAX_VALUE
        var before = true
        others.forEachIndexed { i, p ->
            val r = boxes[p.id] ?: return@forEachIndexed
            val cx = r.left + r.width / 2
            val cy = r.top + r.height / 2
            val d = abs(pointer.x - cx) + abs(pointer.y - cy) * 1.7f
            if (d < bestD) {
                bestD = d
                best = i
                before = pointer.y < r.top + r.height * 0.5f ||
                        (pointer.y <= r.bottom && pointer.x < cx)
            }
        }
        if (best < 0) return
        val from = pending.indexOfFirst { it.id == id }
        var to = pending.indexOfFirst { it.id == others[best].id }
        if (from < 0 || to < 0) return
        if (!before) to += 1
        if (to == from || to == from + 1) return
        val list = pending.toMutableList()
        val item = list.removeAt(from)
        val insertAt = if (from < to) to - 1 else to
        list.add(insertAt.coerceIn(0, list.size), item)
        if (list.map { it.id } != pending.map { it.id }) onReorderPicks(list)
    }
    // 用 TextFieldValue 而不是 String：分享灌进来的文字要把光标停在末尾。
    // String 版在外部改值时 Compose 会把选择区重置到 0，光标就落在开头。
    var field by remember { mutableStateOf(TextFieldValue(value)) }
    LaunchedEffect(value) {
        if (value != field.text) {
            field = TextFieldValue(value, TextRange(value.length))
        }
    }
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 6.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .onGloballyPositioned { onWinRect(it.boundsInWindow()) }
                .background(CardSoft, RoundedCornerShape(13.dp))
                .border(
                    1.dp,
                    if (value.isNotBlank()) Accent.copy(alpha = 0.34f) else LineSoft,
                    RoundedCornerShape(13.dp)
                )
                .padding(start = 13.dp, end = 6.dp)
        ) {
          Column {
            Row(verticalAlignment = Alignment.Bottom) {
                TextField(
                    value = field,
                    onValueChange = {
                        field = it
                        onChange(it.text)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 46.dp, max = 170.dp)
                        .focusRequester(focus)
                        .onFocusChanged { if (it.isFocused) onFocusEnter() }
                        .onPreviewKeyEvent { e ->
                            // 外接键盘：Enter 新建（带占位附件就一起建）；软键盘上的换行仍然是换行
                            if (e.type == KeyEventType.KeyDown && e.key == Key.Enter) {
                                submit(); true
                            } else false
                        },
                    textStyle = TextStyle(color = Fg, fontSize = 14.sp, lineHeight = 21.sp),
                    placeholder = { Text("记点什么…", color = Faint, fontSize = 14.sp) },
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        cursorColor = Accent
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default)
                )
                // 加号：图片/视频和文件两个入口，跟编辑页的「＋图片视频 / ＋文件」对齐
                Box(
                    Modifier
                        .padding(start = 6.dp, end = 2.dp, bottom = 9.dp)
                ) {
                    Box(
                        Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(Color(0x14FFFFFF))
                            .semantics { contentDescription = "添加图片视频或文件" }
                            .combinedClickable(onClick = { addMenu = true }),
                        contentAlignment = Alignment.Center
                    ) {
                        Canvas(Modifier.size(15.dp)) {
                            val c = Fg.copy(alpha = 0.72f)
                            val sw = 1.7.dp.toPx()
                            drawLine(c, Offset(size.width * 0.5f, size.height * 0.16f),
                                Offset(size.width * 0.5f, size.height * 0.84f), sw, StrokeCap.Round)
                            drawLine(c, Offset(size.width * 0.16f, size.height * 0.5f),
                                Offset(size.width * 0.84f, size.height * 0.5f), sw, StrokeCap.Round)
                        }
                    }
                    // 和 App 同一套深色/强调色：容器 CardSoft、描边 LineSoft、
                    // 图标和主色用当前 Accent，设置里换红色主题这里也跟着变。
                    DropdownMenu(
                        expanded = addMenu,
                        onDismissRequest = { addMenu = false },
                        modifier = Modifier.width(216.dp),
                        shape = RoundedCornerShape(13.dp),
                        // CardSoft 是半透明玻璃，做菜单底会透出后面的卡片；
                        // 菜单用不透明的 Bg，跟着主题底色走（深酒红等主题也自动适配）。
                        containerColor = Bg,
                        tonalElevation = 0.dp,
                        shadowElevation = 14.dp,
                        border = androidx.compose.foundation.BorderStroke(1.dp, LineSoft)
                    ) {
                        Column(Modifier.padding(6.dp)) {
                            AddMenuRow(
                                title = "图片 / 视频",
                                subtitle = "从相册选，最多 9 个",
                                accent = Accent,
                                onClick = {
                                    addMenu = false
                                    mediaPicker.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                                    )
                                }
                            )
                            AddMenuRow(
                                title = "文件",
                                subtitle = "任意类型，从手机存储选",
                                accent = Accent,
                                onClick = {
                                    addMenu = false
                                    filePicker.launch(arrayOf("*/*"))
                                }
                            )
                        }
                    }
                }
            }
            // 占位附件摆在输入框里（正文下面）：和卡片同一套 72dp 缩略图 + 贴角删除键。
            // 长按可拖动排序（和卡片附件管理态同一套手感），顺序一变就叫 onReorderPicks。
            if (pending.isNotEmpty()) {
                // 文件多时自动换行：和卡片附件区同一套 LazyVerticalGrid + animateItem，
                // 删除中间一格后由 Compose 播补位动画；不再手写 FLIP / 高度动画。
                BoxWithConstraints(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 13.dp, end = 6.dp, bottom = 9.dp, top = 2.dp)
                ) {
                    val gap = 9.dp
                    val tileW = 72.dp
                    val cols = (((maxWidth + gap) / (tileW + gap)).toInt()).coerceAtLeast(1)
                    val px = LocalDensity.current
                    // 行高全局只增不减：第一次量到真实高度后，后续重组直接用，输入框不会跳。
                    val rowHDp = if (DraftTileMetrics.heightPx > 0f) {
                        with(px) { DraftTileMetrics.heightPx.toDp() }
                    } else 96.dp
                    val rows = (pending.size + cols - 1) / cols
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(cols),
                        state = rememberLazyGridState(),
                        userScrollEnabled = false,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(rowHDp * rows + gap * (rows - 1)),
                        horizontalArrangement = Arrangement.spacedBy(gap),
                        verticalArrangement = Arrangement.spacedBy(gap)
                    ) {
                        gridItems(pending, key = { it.id }) { pick ->
                            val dragging = dragId == pick.id
                            Box(
                                Modifier
                                    .animateItem(placementSpec = pickAnimSpec)
                                    .onGloballyPositioned { c ->
                                        // 行高只增不减：测量值来回变会导致网格高度抖动。
                                        val h = c.size.height.toFloat()
                                        if (h > DraftTileMetrics.heightPx) {
                                            DraftTileMetrics.heightPx = h
                                            TileMetricsStore.put("draft", h, px.fontScale)
                                        }
                                        // 只在矩形真的变化时才写 state：每帧无条件写会触发
                                        // 「布局→重组→再布局」的死循环，表现为拖动时卡死/崩。
                                        val r = c.boundsInWindow()
                                        val old = boxes[pick.id]
                                        if (old == null || old.left != r.left || old.top != r.top ||
                                            old.width != r.width || old.height != r.height) {
                                            boxes = boxes + (pick.id to r)
                                        }
                                    }
                                    .zIndex(if (dragging) 2f else 0f)
                                    .graphicsLayer {
                                        if (dragging) {
                                            translationX = dragOff.x
                                            translationY = dragOff.y
                                            scaleX = 1.06f
                                            scaleY = 1.06f
                                        }
                                    }
                                    .pointerInput(pick.id) {
                                        detectDragGesturesAfterLongPress(
                                            onDragStart = { off ->
                                                val r = boxes[pick.id]
                                                if (r != null) {
                                                    dragId = pick.id
                                                    dragCenter = Offset(r.left + off.x, r.top + off.y)
                                                    dragOff = Offset.Zero
                                                }
                                            },
                                            onDrag = { change, delta ->
                                                change.consume()
                                                dragOff += delta
                                                dragCenter += delta
                                                reorderTo(dragCenter)
                                            },
                                            onDragEnd = {
                                                dragId = null
                                                dragOff = Offset.Zero
                                                onReorderDone()
                                            },
                                            onDragCancel = {
                                                dragId = null
                                                dragOff = Offset.Zero
                                            }
                                        )
                                    }
                            ) {
                                // 新建框里的草稿还没提交过，删错了重新选一张就行：不弹二次确认。
                                PendingTile(
                                    pick = pick,
                                    confirming = false,
                                    onAskRemove = { onRemovePick(pick.id) },
                                    onCancelRemove = {},
                                    onConfirmRemove = {}
                                )
                            }
                        }
                    }
                }
            }
          }
        }
        if (value.isNotBlank() || pending.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 4.dp, top = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    buildString {
                        if (count >= 0) append("匹配 $count 条 · ")
                        if (pending.isNotEmpty()) append("${pending.size} 个文件 · ")
                        append("＋ 新建这条")
                    },
                    fontSize = 10.5.sp, color = Faint,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { contentDescription = "新建这条" }
                        .combinedClickable(onClick = submit)
                        .padding(vertical = 3.dp)
                )
                Text(
                    "清除",
                    fontSize = 11.sp,
                    color = Sub,
                    modifier = Modifier
                        .semantics { contentDescription = "清除输入" }
                        .combinedClickable(onClick = {
                            onClear()
                        })
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
    }
}

/* ------------------------------ 卡片 ------------------------------ */

/**
 * 与桌面端 .note 同构：圆环在卡片外，卡片是半透明玻璃层；
 * 左上角颜色条；右上角置顶角标；正文最多 15 行；
 * 底部一行「更新时间 …… 建 xx · 编辑 · 删除」。
 */
/**
 * 只读链接块：标题、作者、URL。站点名不显示（用户能从 URL 看出来）。
 * 字号比正文降一档，和桌面端 .linkcard 对齐。
 */
@Composable
private fun LinkBlock(
    link: LinkInfo,
    query: String,
    done: Boolean,
    onClick: () -> Unit
) {
    val author = trimLinkAuthor(link.author)
    val title = if (isUrlLike(link.title)) "" else link.title.trim()
    val head = remember(title, author, query, ThemeEpoch, done) {
        buildAnnotatedString {
            if (author.isNotBlank()) {
                withStyle(SpanStyle(color = if (done) Fg.copy(alpha = 0.38f) else Fg.copy(alpha = 0.56f))) {
                    append("【")
                    append(mdCached(author, query))
                    append("】")
                }
            }
            if (title.isNotBlank()) append(mdCached(title, query))
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (done) Fg.copy(alpha = 0.025f) else Accent.copy(alpha = 0.045f))
            .clickable(onClick = onClick)
            .padding(start = 11.dp, end = 10.dp, top = 8.dp, bottom = 8.dp)
    ) {
        if (title.isNotBlank() || author.isNotBlank()) {
            // 作者和标题同一行：作者在前、用【】括起来。
            Text(
                text = head,
                fontSize = 12.5.sp,
                lineHeight = 17.5.sp,
                color = if (done) Fg.copy(alpha = 0.42f) else Fg.copy(alpha = 0.78f),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(4.dp))
        }
        Text(
            text = link.url,
            fontSize = 10.5.sp,
            lineHeight = 14.sp,
            color = if (done) Fg.copy(alpha = 0.3f) else Fg.copy(alpha = 0.46f),
            maxLines = 1,
            overflow = TextOverflow.MiddleEllipsis,
            fontFamily = FontFamily.SansSerif,
            letterSpacing = (-0.25).sp
        )
    }
}

/** 编辑态的链接块：URL 可改，标题/作者只读预览；不显示站点。 */
@Composable
private fun LinkEditBlock(
    value: String,
    onValueChange: (String) -> Unit,
    link: LinkInfo?,
    onRemove: () -> Unit
) {
    val same = link != null && value.trim() == link.url
    val safeTitle = if (link != null && !isUrlLike(link.title)) link.title else ""
    val author = if (link != null) trimLinkAuthor(link.author) else ""
    val preview = remember(safeTitle, author, ThemeEpoch) {
        buildAnnotatedString {
            if (author.isNotBlank()) {
                withStyle(SpanStyle(color = Fg.copy(alpha = 0.5f))) { append("【$author】") }
            }
            if (safeTitle.isNotBlank()) append(mdCached(safeTitle, ""))
        }
    }
    val linkStyle = TextStyle(
        color = Fg.copy(alpha = 0.82f),
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontFamily = FontFamily.SansSerif,
        letterSpacing = (-0.2).sp
    )
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 18.dp, bottom = 3.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(CardSoft)
            .padding(start = 10.dp, end = 8.dp, top = 3.dp, bottom = 3.dp)
    ) {
        if (same && (safeTitle.isNotBlank() || author.isNotBlank())) {
            // 预览只占一行；URL 输入和「链接/移除」合并到同一行，给正文省高度
            Text(
                preview,
                fontSize = 10.5.sp,
                lineHeight = 13.sp,
                color = Fg.copy(alpha = 0.68f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("链接", fontSize = 10.5.sp, color = Faint)
            Spacer(Modifier.width(6.dp))
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = linkStyle,
                cursorBrush = SolidColor(Accent),
                decorationBox = { inner ->
                    // 光标和占位文字用同一套 lineHeight，并在同一 Box 里 CenterStart 对齐
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                        if (value.isBlank()) {
                            Text(
                                "粘贴链接 URL…",
                                style = linkStyle.copy(color = Faint.copy(alpha = 0.6f))
                            )
                        }
                        inner()
                    }
                },
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "移除",
                fontSize = 10.5.sp,
                color = Sub,
                modifier = Modifier
                    .clickable(onClick = onRemove)
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }
        if (!same && value.isNotBlank()) {
            Text(
                "保存后自动解析标题和作者，解析结果只读",
                fontSize = 9.5.sp,
                color = Faint.copy(alpha = 0.7f),
                modifier = Modifier.padding(top = 1.dp)
            )
        }
    }
}

private fun isSocialHost(url: String): Boolean = runCatching {
    val h = Uri.parse(url).host?.lowercase().orEmpty()
    h == "x.com" || h.endsWith("twitter.com") || h == "t.co" ||
        h == "b23.tv" || h.contains("bilibili.com") ||
        h == "v.douyin.com" || h.contains("douyin.com") || h.contains("iesdouyin.com") ||
        h.contains("weibo.com") || h.contains("weibo.cn") ||
        h.contains("youtube.com") || h == "youtu.be"
}.getOrDefault(false)

private fun isUrlLike(v: String): Boolean {
    val t = v.trim()
    return t.startsWith("http://", true) || t.startsWith("https://", true) || t.startsWith("www.", true)
}

private fun trimLinkAuthor(s: String): String {
    val t = s.trim().trimStart('@', '＠')
    return if (t.length > 26) t.take(25) + "…" else t
}

/** 正文只取用户写的 text；链接笔记不再把 display 当正文。 */
private fun noteBody(note: Note): String {
    val lk = note.link
    if (lk == null) return note.display.ifBlank { note.text }
    var t = note.text
    if (lk.url.isNotBlank()) t = t.replace(lk.url, "")
    t = t.replace('\u00a0', ' ').trim()
    // 早期微信导入会在正文前留「[链接]」，那不是用户正文。
    t = Regex("^\\[(链接|Link)\\]\\s*", RegexOption.IGNORE_CASE).replace(t, "").trim()
    val title = if (isUrlLike(lk.title)) "" else lk.title.replace(Regex("\\s+"), " ").trim()
    // 老数据可能把已经进 Link.Title 的原文还留在 text 里：只显示一次。
    if (title.isNotBlank() && t.replace(Regex("\\s+"), " ").trim() == title) return ""
    // 老分享卡片把平台导购文案写进了正文，解析标题又是同一段：按平台文案处理，不占正文。
    if (title.isNotBlank() && isSocialHost(lk.url)) {
        if (Regex("复制打开(抖音|快手|小红书)").containsMatchIn(t)) return ""
        val probe = t.take(16)
        if (probe.length >= 8 && title.contains(probe)) return ""
    }
    return t
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun NoteRow(
    note: Note,
    query: String,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    onPin: () -> Unit,
    onDone: () -> Unit,
    onColor: (String) -> Unit,
    onDelete: () -> Unit,
    /** 点图片 / 视频：进全屏预览（视频也在同一个预览器里，能左右翻） */
    onOpenMedia: (String) -> Unit,
    onOpenFile: (Att) -> Unit,
    /** 文件格里点「下载」：开始下载这个附件 */
    onDownloadAtt: (Att) -> Unit = {},
    /** 文件格里点「×」：取消这个附件的下载 */
    onCancelDownload: (Att) -> Unit = {},
    /** 附件下载进度（按附件 id）；不在表里就是没在下 */
    dlProgress: Map<String, AttDl> = emptyMap(),
    /** 这个附件是否已经完整落在本地缓存里 */
    isAttCached: (Att) -> Boolean = { false },
    /** 双击卡片（正文/空白都行）复制整篇文字，由外层弹一条「已复制」 */
    onCopied: () -> Unit = {},
    onOpenLink: (String) -> Unit = {},
    loadThumb: (Note, String) -> ByteArray?,
    batchMode: Boolean = false,
    picked: Boolean = false,
    onSelect: () -> Unit = {},
    /** 附件管理模式开在哪张卡上由列表层统一持有：同时只允许一张卡开，点别的卡自动收回去 */
    attManageOpen: Boolean = false,
    onSetAttManage: (Boolean) -> Unit = {},
    /** 卡片附件管理模式里确认删除：直接删 */
    onAttDeleteNow: (Note, Att) -> Unit = { _, _ -> },
    /** 附件管理态长按拖动到别的卡片：把附件移过去 */
    onAttDragStart: (Att, Offset) -> Unit = { _, _ -> },
    onAttDrag: (Offset) -> Unit = {},
    onAttDragEnd: () -> Unit = {},
    onAttDragCancel: () -> Unit = {},
    /** 卡内拖动结束：提交新顺序 */
    onReorderAttachments: (Note, List<String>) -> Unit = { _, _ -> },
    /** 库拖拽开始：库负责卡内，拖出卡片后由指针跟踪切跨卡 */
    onLibAttDragStart: (Note, Att) -> Unit = { _, _ -> },
    /** 库拖拽结束：交给列表层决定卡内提交还是跨卡移动 */
    onLibAttDragStop: (Note, Att, List<String>) -> Unit = { _, _, _ -> },
    /** compose-dnd 跨列表状态（卡内 reorderableItem + 卡片 dropTarget 共用） */
    dndState: DragAndDropState<AttDrag>? = null,
    /** 拖动中的手指位置（root 坐标）：跨卡落位按它算「手指压在第几格」 */
    dndPointer: State<Offset?>? = null,
    /** 拖到本卡的附件区松手：跨卡移动；index = 插到第几位，slot = 目标格左上角（root 坐标） */
    onDropAttachment: (Note, AttDrag, Int, Offset?) -> Unit = { _, _, _, _ -> },
    /** 指针已拖出源卡：隐藏源卡里被裁切的附件副本，只留跟手浮层 */
    libCrossOut: Boolean = false,
    /** 拖动中的本地附件顺序（只给来源卡） */
    attDragOrder: List<Att>? = null,
    /** 正在被拖动的附件 id（只给来源卡） */
    attDraggingId: String? = null,
    /** 跨待办拖到这张卡：末尾显示一个占位格 */
    attDropAtEnd: Boolean = false,
    /** 卡内拖动：目标下标（只高亮，不实时换位） */
    attDropDest: Int = -1,
    /** 跨卡占位格的窗口矩形，松手飞入动画要用 */
    onDropSlotBounds: ((Rect) -> Unit)? = null,
    /** 强制重读附件顺序的变更令牌 */
    attEpoch: Int = 0,
    /** 占位格离开组合（滚出视口/换卡）时通知外层作废旧坐标 */
    onDropSlotGone: (() -> Unit)? = null,
    /** 管理态把每格矩形报给列表层 */
    onAttBounds: (Att, Rect) -> Unit = { _, _ -> },
    /** 缩略图缓存：重建附件区时不重新解码 */
    thumbCache: MutableMap<String, ImageBitmap> = HashMap(),
    /** 落位飞行期间要隐藏的目标格（noteId|attKey）：数据已写入，视觉上等飞行块落地 */
    dropHiddenKeys: Set<String> = emptySet(),
    /** 跨重建 FLIP：att.id -> 旧窗口位置 */
    attFlipFrom: Map<String, Offset> = emptyMap(),
    dragMode: Boolean = false,
    dragActive: Boolean = false,
    /** 分享/新建后的落点提示：卡片刻度闪一下 */
    flash: Boolean = false,
    onSort: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val done = note.status == 1
    LaunchedEffect(note.itemId, note.updated, note.atts) {
        Diag.mark("卡片 ${note.itemId.take(8)} updated=${note.updated} atts=${note.atts.map { it.id.take(4) }}")
    }
    val flashA = remember { Animatable(0f) }
    LaunchedEffect(flash) {
        if (!flash) return@LaunchedEffect
        flashA.snapTo(0f)
        flashA.animateTo(1f, tween(160, easing = FastOutSlowInEasing))
        flashA.animateTo(0f, tween(1100, easing = FastOutSlowInEasing))
    }
    val fm = LocalFocusManager.current
    var colorOpen by remember { mutableStateOf(false) }
    /** 点一下卡片：附件进入管理模式（右上角出删除键），再点一下退出 */
    val attManage = attManageOpen
    /** 任一附件正在拖：附件拖动期间卡片不画边框，避免出现和缩略图不重合的绿框。 */
    val attDragging = dndState?.draggedItem != null
    /** 正在问「这个删不删」的那一格；确认层画在缩略图里，不弹窗 */
    var attConfirm by remember(note.itemId) { mutableStateOf<String?>(null) }
    val clipboard = LocalClipboardManager.current

    Row(modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 4.5.dp, bottom = 4.5.dp)) {
        // ── 左右滑切换待办 / 已完成 ─────────────────────────────
        // 交互口径改成成熟实现的标准：
        //  · 横向过了系统 touch slop 就立刻跟手（不再要求先攒 13% 行宽，之前那正是「滑不动」的根因）
        //  · 卡片 1:1 跟手到 34%，之后加阻尼，最多露 62%
        //  · 松手过 34% 或快速轻扫过 22%（速度 ≥2000dp/s）才切换；没过线弹回
        //  · 滑动不改变卡片底色/边框/透明度，只做位移；提示画在卡片后面的缝里
        var rowW by remember { mutableIntStateOf(0) }
        var swipeRaw by remember(note.itemId) { mutableFloatStateOf(0f) }
        var swiping by remember(note.itemId) { mutableStateOf(false) }
        /** 提交换区后强制把横向位移 snap 回 0，避免卡片在新位置从屏幕外再滑进来 */
        var swipeResetToken by remember(note.itemId) { mutableIntStateOf(0) }
        var passed by remember(note.itemId) { mutableStateOf(false) }
        var gestureStartMs by remember(note.itemId) { mutableLongStateOf(0L) }
        val widthPx = if (rowW > 0) rowW.toFloat() else with(LocalDensity.current) { 360.dp.toPx() }
        val commitPx = widthPx * 0.34f
        val flingPx = widthPx * 0.22f
        val capPx = widthPx * 0.62f
        val flingV = with(LocalDensity.current) { 2000.dp.toPx() }
        val haptic = LocalHapticFeedback.current
        val swipeOffset by animateFloatAsState(
            targetValue = if (swiping) swipeRaw else 0f,
            animationSpec = if (swiping || swipeResetToken > 0) snap()
            else spring(dampingRatio = 1f, stiffness = Spring.StiffnessMedium),
            label = "swipeX"
        )
        LaunchedEffect(swipeResetToken) {
            if (swipeResetToken > 0) {
                delay(24)
                swipeResetToken = 0
            }
        }
        val dragAbs = kotlin.math.abs(swipeOffset)
        val visualAbs = if (dragAbs <= commitPx) dragAbs else commitPx + (dragAbs - commitPx) * 0.35f
        val translateX = kotlin.math.sign(swipeOffset) * kotlin.math.min(visualAbs, capPx)
        val swipeFrac = (dragAbs / commitPx).coerceIn(0f, 1f)

        // 触发之后的退场：卡片顺着滑动方向飞出去 + 淡出，飞完才真正提交。
        // 旧版是「先弹回原位 → 再整条消失」，看起来就是卡片凭空没了、也不知道去了哪。
        val scope = rememberCoroutineScope()
        // 卡片从「待办」移到「已完成」时 LazyColumn 用 itemId 做 key，会复用同一个手势节点；
        // pointerInput 里直接捕获 onDone 会一直记住切换前那份 Note(status=0)，在已完成区再滑
        // 仍然执行「标记完成」，写回 status=1，看起来就是切不动。这里始终读最新回调。
        val onDoneNow by rememberUpdatedState(onDone)
        var leaving by remember(note.itemId) { mutableStateOf(false) }
        var leaveDir by remember(note.itemId) { mutableIntStateOf(0) }
        val leaveX by animateFloatAsState(
            targetValue = if (leaving) leaveDir * rowW.toFloat().coerceAtLeast(1f) else 0f,
            // 退场用动画；提交换区后直接 snap 回 0，不能让卡片在新位置再滑一次
            animationSpec = if (leaving) tween(durationMillis = 200, easing = FastOutSlowInEasing) else snap(),
            label = "leaveX"
        )
        val leaveAlpha by animateFloatAsState(
            targetValue = if (leaving) 0f else 1f,
            animationSpec = if (leaving) tween(durationMillis = 180, easing = FastOutSlowInEasing) else snap(),
            label = "leaveA"
        )

        Box(
            Modifier
                .weight(1f)
                .clip(RoundedCornerShape(13.dp))
                .onSizeChanged { rowW = it.width }
                .pointerInput(note.itemId, batchMode, dragMode, SwipeToDone) {
                    if (batchMode || dragMode || !SwipeToDone) return@pointerInput
                    // 不再用 detectHorizontalDragGestures：它只看横向分量，手指明明是往上滚列表，
                    // 只要带一点横向抖动也会被它抢走。这里先同时累计横向/纵向位移，方向定了再决定：
                    //  · 纵向明显占优 → 这一手完全让给 LazyColumn，不消费、不进入左右滑
                    //  · 横向超过 1.5 倍系统 slop 且明显大于纵向 → 才接管为左右滑
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val slop = viewConfiguration.touchSlop
                        var totalX = 0f
                        var totalY = 0f
                        var started = false
                        gestureStartMs = System.currentTimeMillis()
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            val dx = change.positionChange().x
                            val dy = change.positionChange().y
                            totalX += dx
                            totalY += dy
                            if (!started) {
                                val ax = kotlin.math.abs(totalX)
                                val ay = kotlin.math.abs(totalY)
                                // 先判纵向：往上/往下滚的意图一旦明确，就绝不抢成横滑。
                                if (ay > slop && ay > ax * 1.35f) break
                                if (ax > slop * 1.5f && ax > ay * 1.5f) {
                                    started = true
                                    swiping = true
                                    // totalX 已包含当前这一小段 dx，先减掉，下面统一再加一次
                                    swipeRaw = totalX - dx
                                    passed = false
                                    gestureStartMs = System.currentTimeMillis()
                                }
                            }
                            if (started) {
                                change.consume()
                                swipeRaw += dx
                                val nowPassed = kotlin.math.abs(swipeRaw) >= commitPx
                                if (nowPassed != passed) {
                                    passed = nowPassed
                                    if (nowPassed) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                }
                            }
                            if (change.changedToUpIgnoreConsumed()) break
                        }
                        if (started) {
                            val dx = swipeRaw
                            val dur = (System.currentTimeMillis() - gestureStartMs).coerceAtLeast(1L)
                            val v = dx / dur * 1000f
                            val hit = kotlin.math.abs(dx) >= commitPx ||
                                (kotlin.math.abs(v) >= flingV &&
                                    kotlin.math.abs(dx) >= flingPx && dur <= 260L)
                            if (hit) {
                                // 保持当前位移不要先弹回：leaveX 在这上面继续往外飞，飞完再提交
                                leaveDir = if (dx > 0) 1 else -1
                                leaving = true
                                scope.launch {
                                    delay(210)
                                    onDoneNow()
                                    // 提交后把退场态收回：同一条笔记换区后 key 不变，
                                    // 不收就会一直 alpha=0，像凭空消失。这里要 snap，不能播回场动画，
                                    // 否则卡片在新位置会从屏幕外再滑一次（用户看到的「又跳一下」）。
                                    swipeResetToken++
                                    leaving = false
                                    leaveDir = 0
                                    swiping = false
                                    passed = false
                                    swipeRaw = 0f
                                }
                            } else {
                                swiping = false
                                passed = false
                                swipeRaw = 0f
                            }
                        }
                    }
                }
        ) {
            val revealDpForHint = with(LocalDensity.current) { kotlin.math.abs(translateX).toDp() }
            val commitDpForHint = with(LocalDensity.current) { commitPx.toDp() }
            // 提示只画在卡片让出来的那条缝里，并且画在卡片后面。
            // 只有两段文字：未过线「滑动标记 / 回到待办」，过线「松手完成 / 松手待办」。
            // 字号从文字刚出现时的 8sp 连续长到触发时的 18sp；到触发线才是最大号并加粗。
            // 整层按缝宽裁切，内容始终居中在缝内，绝不会伸到卡片底下被盖住。
            if (revealDpForHint >= 30.dp && !batchMode && !dragMode) {
                val toDone = !done
                // 「标记完成」这条提示跟已完成区的正文同一档灰；不再用强调绿，
                // 免得左滑看起来像在「新建/确认」而不是一个中性的状态切换。
                val doneTint = Fg.copy(alpha = 0.48f)
                val textStart = 56.dp
                val textProgress = ((revealDpForHint.value - textStart.value) /
                    (commitDpForHint.value - textStart.value)).coerceIn(0f, 1f)
                val hintText: String? = when {
                    revealDpForHint < textStart -> null
                    passed && toDone -> "松手完成"
                    passed -> "松手待办"
                    toDone -> "滑动标记"
                    else -> "回到待办"
                }
                val hintSize = if (passed) 18.sp else (8f + 10f * textProgress).sp
                val iconSize = if (passed) 18.dp else (9f + 9f * textProgress).dp
                Box(Modifier.matchParentSize()) {
                    Box(
                        Modifier
                            .align(if (swipeOffset > 0) Alignment.CenterStart else Alignment.CenterEnd)
                            .width(revealDpForHint)
                            .fillMaxHeight()
                            .clipToBounds(),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (toDone) {
                                AppMark(
                                    sizeDp = iconSize,
                                    alpha = 0.65f + 0.35f * textProgress,
                                    scale = 0.82f + 0.18f * textProgress,
                                    checkTint = if (passed) Accent else doneTint
                                )
                            } else {
                                Text(
                                    "↺",
                                    fontSize = if (passed) 18.sp else (9f + 9f * textProgress).sp,
                                    color = if (passed) Accent else Sub,
                                    modifier = Modifier.alpha(0.65f + 0.35f * textProgress)
                                )
                            }
                            if (hintText != null) {
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    hintText,
                                    fontSize = hintSize,
                                    fontWeight = if (passed) FontWeight.Bold else FontWeight.Medium,
                                    color = if (passed) Accent else if (toDone) doneTint else Sub,
                                    maxLines = 1,
                                    softWrap = false,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.alpha(0.55f + 0.45f * textProgress)
                                )
                            }
                        }
                    }
                }
            }

            // 本卡在 root 里的矩形（指针命中判定用）+ 跨卡落位下标（卡片级兜底落点用）
            var cardRect by remember(note.itemId) { mutableStateOf(Rect.Zero) }
            // 指针压着附件格/占位格时，整卡落点让位：只由那一个格子决定插入位置，
            // 避免同一次松手被卡片和格子各接一次。
            val cellOrInsertHovered = dndState?.let { st ->
                st.isDropTargetHovered("insert:${note.itemId}") ||
                    (0..note.atts.size).any { st.isDropTargetHovered("cell:${note.itemId}:$it") }
            } == true
            var crossDropIdx by remember(note.itemId) { mutableIntStateOf(-1) }
            // 占位格相对本卡左上角的偏移：卡片级落点用它，幽灵才会直线飞到占位格上
            var cardDropOffset by remember(note.itemId) { mutableStateOf(Offset.Zero) }

            Box(
                Modifier
                    .onGloballyPositioned { cardRect = it.boundsInRoot() }
                    // 手一碰卡片就收掉输入框焦点。卡片自己有滑动手势会吃掉事件，
                    // 外层统一挂的「点空白收焦点」到不了这里，所以卡片单独挂一份（只观察不消费）。
                    .pointerInput(note.itemId) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            fm.clearFocus()
                        }
                    }
                    .graphicsLayer {
                        translationX = translateX + leaveX
                        alpha = leaveAlpha
                    }
                    .clip(RoundedCornerShape(13.dp))
                    .background(
                        when {
                            batchMode && picked -> Accent.copy(alpha = 0.13f)
                            dragActive -> Accent.copy(alpha = 0.06f)
                            done -> CardDone
                            else -> CardSoft
                        }
                    )
                    .border(
                        if (batchMode && picked) 1.4.dp else 1.dp,
                        when {
                            attDragging -> Color.Transparent
                            (batchMode && picked) || dragActive -> Accent.copy(alpha = 0.70f)
                            else -> LineSoft
                        },
                        RoundedCornerShape(13.dp)
                    )
                    // compose-dnd 卡片级落点：整张卡都能接（没有附件的空白卡也能收）
                    .then(
                        if (dndState != null &&
                            (dndState.draggedItem?.data?.noteId?.let { it != note.itemId } ?: true)
                        ) Modifier.dropTarget(
                            key = "card:${note.itemId}",
                            state = dndState,
                            // 压着具体附件格时让给格子落点；只有卡片正文/空白处才走这里
                            canDrop = !cellOrInsertHovered,
                            // 落点就设在占位格上：卡片任何位置松手都直线飞到预览那一格
                            dropAlignment = Alignment.TopStart,
                            dropOffset = cardDropOffset,
                            // 不做落位飞行：附件只能落在格子里，而松手点常常在卡片空白处（比如右下角），
                            // 从松手点飞到格子要走一千多像素，看着像绕路；库的弹簧动画还会过冲。
                            // 所以关掉动画，落位就地出现。
                            dropAnimationEnabled = false,
                            // 落在卡片空白处（不是网格）：用和占位格同一个下标，落点和预览一致。
                            // 飞行由列表层统一画，这里只把「真实落点」传上去。
                            onDrop = { drag ->
                                // 指针已经压在某个附件格/占位格上时，交给格子落点处理；
                                // 卡片落点只负责「卡片正文/按钮/空白处」的追加。两边都接会连发两段飞行。
                                val hoveredKey = dndState?.hoveredDropTargetKey?.toString()
                                val cellHit = hoveredKey != null &&
                                    (hoveredKey.startsWith("cell:${note.itemId}:") ||
                                        hoveredKey == "insert:${note.itemId}")
                                if (!cellHit) {
                                    val slot = if (cardDropOffset != Offset.Zero) {
                                        Offset(cardRect.left + cardDropOffset.x, cardRect.top + cardDropOffset.y)
                                    } else null
                                    Diag.mark(
                                        "落位·卡片松手 idx=$crossDropIdx " +
                                            "动画偏移=(${cardDropOffset.x.toInt()},${cardDropOffset.y.toInt()}) " +
                                            "卡根=(${cardRect.left.toInt()},${cardRect.top.toInt()})"
                                    )
                                    onDropAttachment(note, drag.data, if (crossDropIdx >= 0) crossDropIdx else -1, slot)
                                }
                            }
                        ) else Modifier
                    )
                    // 分享/新建落点：强调色描边 + 淡底，160ms 亮起、1.1s 退掉
                    .drawBehind {
                        val a = flashA.value
                        if (a > 0.01f) {
                            val r = CornerRadius(13.dp.toPx())
                            drawRoundRect(Accent.copy(alpha = 0.12f * a), cornerRadius = r)
                            drawRoundRect(
                                color = Accent.copy(alpha = 0.90f * a),
                                cornerRadius = r,
                                style = Stroke(width = 2.dp.toPx())
                            )
                        }
                    }
                    // 左侧色条用 drawBehind 画：卡片高度在 LazyColumn 里是不定的，
                    // 用 fillMaxHeight 的子 Box 会被压成 0，色条就永远看不见。
                    .drawBehind {
                        // 只留上白下黑这一层竖向渐变（横向完全均匀），卡片整体一个底色。
                        drawRect(
                            Brush.verticalGradient(
                                listOf(Color(0x05FFFFFF), Color(0x1A000000))
                            )
                        )
                        val bar = colorOf(note.color) ?: Color(0xFF1B2521)
                        val barW = 4.dp.toPx()
                        val barX = 21.dp.toPx() - barW / 2f
                        // 顶边从待办圈（17..35dp）下方再让出 9dp，落到 44dp；底边离卡片底 28dp。
                        // 和桌面端 .note .bar 的底部口径保持一致。
                        val barTop = 44.dp.toPx()
                        val barBottom = 28.dp.toPx()
                        val barH = (size.height - barTop - barBottom).coerceAtLeast(0f)
                        if (barH > 0f) {
                            drawRoundRect(
                                color = bar,
                                topLeft = Offset(barX, barTop),
                                size = Size(barW, barH),
                                cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                            )
                        }
                    }
            ) {

            Column(
                Modifier
                    .fillMaxWidth()
                    // 长按交给外层的手势：按住不动仍是「动作菜单」，按住一拖就是调整顺序。
                    // 这里不能同时挂 onLongClick，否则长按会被点击识别先吃掉，拖不起来。
                    .combinedClickable(
                        // 单击卡片：开/关附件管理；已有别的卡开着时，这一下只退出，不切到这张
                        onClick = {
                            when {
                                batchMode -> onSelect()
                                attManage -> { onSetAttManage(false); attConfirm = null }
                                else -> { onSetAttManage(true); attConfirm = null }
                            }
                        },
                        onLongClick = null,
                        // 双击正文或空白：整篇文字进剪贴板（桌面端也有这一下）
                        onDoubleClick = { if (!batchMode && !dragMode) onCopied() }
                    )
                    .padding(start = 40.dp, end = 13.dp, top = 11.dp, bottom = 11.dp)
            ) {
                val bodyText = noteBody(note)
                if (bodyText.isNotBlank()) {
                    val body = remember(note.itemId, note.text, note.display, note.link, query, ThemeEpoch) {
                        mdCached(bodyText, query)
                    }
                    Text(
                        text = body,
                        fontSize = 14.5.sp,
                        lineHeight = 22.9.sp,
                        color = if (done) Fg.copy(alpha = 0.48f) else Fg,
                        maxLines = 15,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(end = 20.dp) // 给右上角置顶角标让位
                    )
                }

                note.link?.let { lk ->
                    Spacer(Modifier.height(if (bodyText.isNotBlank()) 8.dp else 0.dp))
                    LinkBlock(
                        link = lk,
                        query = query,
                        done = done,
                        onClick = { if (!batchMode) onOpenLink(lk.url) }
                    )
                }

                // attEpoch 参与 remember key：落位/取消后强制重读一次顺序，
                // 让 FlowRow 的 keyed children 重排并走 FLIP；不重建整区、不重载缩略图。
                // 附件拖拽用 compose-dnd：卡内 reorderableItem，整卡 dropTarget 收跨卡附件。
                // 拖动/落点/阴影全部由库处理，不再手写 FLIP/指针/占位。
                // 初始就带 note.atts：滚动回来时卡片重建，附件区第一帧就是有内容的，
                // 不会先隐藏再靠延迟同步慢慢展开（用户反馈的「划过去再回来附件才慢慢出来」）。
                fun attKeyOf(a: Att): String = a.id.ifBlank { a.stored }
                val attLocal = remember(note.itemId) {
                    mutableStateListOf<Att>().apply { addAll(note.atts.distinctBy(::attKeyOf)) }
                }
                var libDragging by remember { mutableStateOf(false) }
                val libHaptic = LocalHapticFeedback.current
                val gridState = rememberLazyGridState()
                // 附件让位：桌面端同一条 620ms 曲线，不用库的默认弹簧（会过冲回弹）。
                val attReorderSpec = remember {
                    tween<androidx.compose.ui.unit.IntOffset>(
                        durationMillis = 620,
                        easing = CubicBezierEasing(0.25f, 0.46f, 0.45f, 0.94f)
                    )
                }
                LaunchedEffect(note.itemId, note.atts, dndState?.draggedItem) {
                    val wanted = note.atts.distinctBy(::attKeyOf)
                    val draggedKey = dndState?.draggedItem?.data?.attKey
                    // 还握着这一格、而且它没被移走 → 不同步（否则会冲掉卡内换位的结果）。
                    // 跨卡移走时 wanted 里已经没有它了，立刻同步：源卡不再和目标卡重复显示。
                    val stillDraggingIt = draggedKey != null && wanted.any { attKeyOf(it) == draggedKey }
                    if (!stillDraggingIt && attLocal.map(::attKeyOf) != wanted.map(::attKeyOf)) {
                        attLocal.clear()
                        attLocal.addAll(wanted)
                    }
                }
                // 跨卡拖进来时本卡并不在「附件管理」态，但格子也必须能接落点，所以单独算一个标志
                val dndNowTop = dndState
                val crossDrag = dndNowTop?.draggedItem?.data
                val crossInTop = crossDrag != null && crossDrag.noteId != note.itemId
                // 目标卡是否被拖动项压住：用库自己的命中状态（卡片落点），不依赖手指坐标
                val crossHoverCard = crossInTop &&
                    dndNowTop?.isDropTargetHovered("card:${note.itemId}") == true
                // 拖动项已经压在别的卡上了吗（任一落点被命中就说明不在源卡）：
                // 源卡那一格要收干净，否则同一份文件会在新旧两张卡里各留一个淡影。
                val draggingElsewhere = dndNowTop?.hoveredDropTargetKey != null
                // 有附件就直接显示，不做进入/退出展开动画：
                // 旧 AnimatedVisibility 在卡片每次滚入组合时都会播 320ms 展开，
                // 用户看到的就是「附件先隐藏、再慢慢出来」。
                // 空卡在跨卡拖进来时也要开一个格子，否则没有地方显示占位预览。
                if (attLocal.isNotEmpty() || crossHoverCard) {
                    Column {
                        Spacer(Modifier.height(10.dp))
                        BoxWithConstraints(Modifier.fillMaxWidth()) {
                            val gap = 9.dp
                            val tileW = 72.dp
                            val cols = (((maxWidth + gap) / (tileW + gap)).toInt()).coerceAtLeast(1)
                            val px = LocalDensity.current
                            val gapPx = with(px) { gap.toPx() }
                            val colStepPx = with(px) { (tileW + gap).toPx() }
                            var gridSizePx by remember { mutableStateOf(IntSize.Zero) }
                            var gridOrigin by remember { mutableStateOf(Offset.Zero) }
                            // 行高只增不减，且全卡共享：卡滚回来时不再从 96dp 估值重新量，
                            // 避免整张卡变高/变矮、把下面的卡片顶得「往下移一下」。
                            val tileHPx = AttTileMetrics.heightPx
                            // 行高按实测格子高度算：格子高度由内容决定，不能拿估值
                            val rowHDp = if (tileHPx > 0f) with(px) { tileHPx.toDp() } else 96.dp
                            val rowStepPx = with(px) { (rowHDp + gap).toPx() }
                            val dndNow = dndNowTop
                            val crossIn = crossInTop
                            // 只有「正从本卡拖出去、且这一格还在本卡数据里」时才用本地顺序（卡内换位要跟手）；
                            // 其余时候一律读 note.atts：移动在数据层是同步乐观更新的，
                            // 松手这一帧源卡已经没有那一格、目标卡已经按落点插好，不需要额外时间窗兜底。
                            val draggedHereKey = dndState?.draggedItem?.data?.attKey
                            val stillHasDragged = draggedHereKey != null && note.atts.any { attKeyOf(it) == draggedHereKey }
                            val baseAtts: List<Att> =
                                if (dndState?.draggedItem?.data?.noteId == note.itemId && stillHasDragged) attLocal
                                else note.atts.distinctBy(::attKeyOf)
                            // 落点下标：库已经算好「哪个格子被压住」，直接读它的命中状态。
                            // 固定格子层（网格上那层透明落点格）不随格子换位移动，所以下标稳定、不会抖。
                            val cellHovered = if (crossIn) {
                                var hit = -1
                                var i = 0
                                val maxI = baseAtts.size
                                while (i <= maxI) {
                                    if (dndNow?.isDropTargetHovered("cell:${note.itemId}:$i") == true) {
                                        hit = i
                                        break
                                    }
                                    i++
                                }
                                hit
                            } else -1
                            val insIdx = when {
                                !crossIn -> -1
                                cellHovered >= 0 -> cellHovered
                                // 压在卡片正文/标题上（不在格子上）：算追加到末尾
                                dndNow?.isDropTargetHovered("card:${note.itemId}") == true -> baseAtts.size
                                else -> -1
                            }
                            // 卡片级兜底落点和预览用同一个下标，避免「预览在这、落点在那」。
                            // 必须在同一帧同步写：以前用 LaunchedEffect，慢一帧 ——
                            // 快松手时落点还停在上一格（上面），数据却按新下标插到下面，
                            // 看起来就是「先跑到上面，再下来」。
                            if (crossDropIdx != insIdx) crossDropIdx = insIdx
                            val placeIdx = if (crossIn && insIdx >= 0) insIdx else -1
                            // 把占位格在 root 里的位置换算成卡片内偏移：卡片级落点直接用，
                            // 这样即使幽灵没压到占位格（抓格子下半边），也是直线飞到预览那一格。
                            // 同样同一帧同步算，理由同上。
                            // 关键：指针压在卡片正文/按钮上时 insIdx=-1，要按「追加到末尾」算，
                            // 否则偏移会退回 (0,0)，飞行块就飞到卡片左上角去了（用户反馈的「往上面跑」）。
                            val dropIdx = when {
                                placeIdx >= 0 -> placeIdx
                                crossIn -> baseAtts.size
                                else -> -1
                            }
                            val wantDropOffset =
                                if (dropIdx >= 0 && cardRect != Rect.Zero && gridOrigin != Offset.Zero) {
                                    Offset(
                                        x = gridOrigin.x - cardRect.left + (dropIdx % cols) * colStepPx,
                                        y = gridOrigin.y - cardRect.top + (dropIdx / cols) * rowStepPx
                                    )
                                } else Offset.Zero
                            if (cardDropOffset != wantDropOffset) cardDropOffset = wantDropOffset
                            val placeAtt = crossDrag?.att
                            // 目标卡里已经有同一条附件时（两台设备并发写云端会造成同一附件挂在两条笔记上），
                            // 不能再插占位预览：那样 LazyGrid 里会出现两个相同 key，
                            // 直接抛 IllegalArgumentException: Key ... was already used 闪退。
                            val placeAlreadyHere = placeAtt != null && baseAtts.any { attKeyOf(it) == attKeyOf(placeAtt) }
                            // 占位格就是把原件插进这一格：缩略图/文件名走同一份缓存，
                            // 观感和卡内被拖那一格（整格 32%）完全一致；其余格子 animateItem 让开。
                            // 目标格里插一张「预览副本」：它占住松手后会落的那一格。
                            // 不画任何边框；边框来源已在 0.9.99/0.9.101 清掉。
                            val shownRaw: List<Att> = if (placeAtt != null && !placeAlreadyHere && placeIdx in 0..baseAtts.size) {
                                ArrayList<Att>(baseAtts.size + 1).apply {
                                    addAll(baseAtts.subList(0, placeIdx))
                                    add(placeAtt)
                                    addAll(baseAtts.subList(placeIdx, baseAtts.size))
                                }
                            } else {
                                baseAtts
                            }
                            // 兜底去重：任何情况下同一 key 都只画一格，绝不让 LazyGrid 因为重复 key 崩掉
                            val shown: List<Att> = shownRaw.distinctBy(::attKeyOf)
                            val count = shown.size
                            val rows = if (count == 0) 0 else (count + cols - 1) / cols
                            val gridH = if (rows == 0) 0.dp else rowHDp * rows + gap * (rows - 1)
                            // 网格总宽按 72dp 格子 + 9dp 间隔精确算，不再 fillMaxWidth：
                            // 否则格子被摊宽，附件之间会出现一大段空白。
                            val gridW = tileW * cols + gap * (cols - 1)
                            Box {
                                // 固定落点层：和附件格一一对齐的透明格子，只做命中、不拦触摸。
                                // 它不随格子换位移动，所以「手指在第几格」由库直接算出来，稳定；
                                // 落点就是这一格，松手就地落下（关掉飞行动画，没有路径就没有折线）。
                                if (crossIn && dndNow != null) {
                                    Column(
                                        Modifier.matchParentSize(),
                                        verticalArrangement = Arrangement.spacedBy(gap)
                                    ) {
                                        for (r in 0 until rows) {
                                            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                                                for (c in 0 until cols) {
                                                    val cellIdx = r * cols + c
                                                    if (cellIdx > baseAtts.size) break
                                                    Box(
                                                        Modifier.size(tileW, rowHDp).dropTarget(
                                                            key = "cell:${note.itemId}:$cellIdx",
                                                            state = dndNow,
                                                            // 格子落点负责「插到第几格」
                                                            canDrop = true,
                                                            zIndex = 3f,
                                                            dropAlignment = Alignment.TopStart,
                                                            // 库的落位动画关掉；飞行由列表层按这个真实槽位统一画
                                                            dropAnimationEnabled = false,
                                                            onDrop = { drag ->
                                                                val slot = Offset(
                                                                    gridOrigin.x + (cellIdx % cols) * colStepPx,
                                                                    gridOrigin.y + (cellIdx / cols) * rowStepPx
                                                                )
                                                                Diag.mark("落位·格子松手 idx=$cellIdx")
                                                                onDropAttachment(
                                                                    note, drag.data,
                                                                    cellIdx.coerceIn(0, baseAtts.size),
                                                                    slot
                                                                )
                                                            }
                                                        )
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            LazyVerticalGrid(
                                state = gridState,
                                columns = GridCells.Fixed(cols),
                                modifier = Modifier.width(gridW).height(gridH)
                                    .onGloballyPositioned {
                                        gridSizePx = it.size
                                        gridOrigin = it.positionInRoot()
                                    }
                                    .pointerInput(note.itemId, cols, dndState) {
                                        val st = dndState ?: return@pointerInput
                                        awaitPointerEventScope {
                                            while (true) {
                                                val ev = awaitPointerEvent(PointerEventPass.Initial)
                                                val ch = ev.changes.firstOrNull { it.pressed } ?: continue
                                                val data = st.draggedItem?.data ?: continue
                                                if (data.noteId != note.itemId) continue
                                                val p = ch.position
                                                if (p.x < -colStepPx * 0.5f || p.y < -rowStepPx * 0.5f) continue
                                                if (p.x > gridSizePx.width + colStepPx * 0.5f) continue
                                                if (p.y > gridSizePx.height + rowStepPx * 0.5f) continue
                                                val last = attLocal.lastIndex
                                                if (last < 0) continue
                                                val col = ((p.x + gapPx * 0.5f) / colStepPx).toInt().coerceIn(0, cols - 1)
                                                // 行高按实测格子高度算：格子高度由内容决定，不能拿估值
                                                val stepY = if (tileHPx > 0f) tileHPx + gapPx else rowStepPx
                                                val row = ((p.y + gapPx * 0.5f) / stepY).toInt().coerceAtLeast(0)
                                                val target = (row * cols + col).coerceIn(0, last)
                                                val from = attLocal.indexOfFirst { attKeyOf(it) == data.attKey }
                                                if (from < 0 || target == from) continue
                                                val moved = attLocal.removeAt(from)
                                                attLocal.add(target, moved)
                                            }
                                        }
                                    },
                                horizontalArrangement = Arrangement.spacedBy(gap),
                                verticalArrangement = Arrangement.spacedBy(gap),
                                userScrollEnabled = false
                            ) {
                                gridItems(shown, key = { attKeyOf(it) }) { a ->
                                    val attKey = "att:${note.itemId}:${attKeyOf(a)}"
                                    val payload = AttDrag(note.itemId, attKeyOf(a), a.name, a, note)
                                    // 「这一格正在被拖」按 id 或文件名认：附件 id 在同步里变过一次，
                                    // 老写法（只比 key）就会认不出来，源卡那一格会以 100% 留在原地 —— 看起来就是两张卡同时有。
                                    val dragDataNow = dndState?.draggedItem?.data
                                    val draggingThis = dragDataNow != null && dragDataNow.noteId == note.itemId &&
                                        (dragDataNow.attKey == attKeyOf(a) || dragDataNow.name == a.name)
                                    // 跨卡占位格：它不在本卡真实附件里，只是「松手会落在这里」的预览，
                                    // 所以不挂 reorderableItem（会抢拖拽手势、也会把顺序写回云端），
                                    // 只挂一个落点 —— 幽灵就飞它，落点、预览、结果同一格。
                                    // 目标卡里本来就有这一条时不画成占位淡影：那一格是真实附件，
                                    // 按占位画会让它变成「拖着的样子」，看着像又多了一份。
                                    val isPlaceholder = !placeAlreadyHere && placeIdx >= 0 && attKeyOf(a) == crossDrag?.attKey
                                    if (isPlaceholder) {
                                        val st = dndNow
                                        AttTile(
                                            note = crossDrag?.src ?: note,
                                            att = a,
                                            isFileTile = !a.isImage,
                                            modifier = if (st != null) Modifier.dropTarget(
                                                key = "insert:${note.itemId}",
                                                state = st,
                                                // 占位格落点负责精确插入
                                                canDrop = true,
                                                zIndex = 1f,
                                                dropAlignment = Alignment.TopStart,
                                                // 不做落位飞行（理由同上）：落位就地出现
                                                dropAnimationEnabled = false,
                                                onDrop = { drag ->
                                                    val slot = Offset(
                                                        gridOrigin.x + (placeIdx % cols) * colStepPx,
                                                        gridOrigin.y + (placeIdx / cols) * rowStepPx
                                                    )
                                                    Diag.mark("落位·占位格松手 idx=$placeIdx")
                                                    onDropAttachment(note, drag.data, placeIdx, slot)
                                                }
                                            ) else Modifier,
                                            onClick = {},
                                            loadThumb = loadThumb,
                                            cached = true,
                                            manage = false,
                                            dragging = true,
                                            thumbCache = thumbCache
                                        )
                                    } else {
                                    AttTile(
                                            note, a, !a.isImage,
                                            modifier = Modifier
                                                // 任何时候都量真实格高：只在管理态量的话，第一次点进附件编辑时，
                                                // 格子高度会从 96dp 的估值突然变成真实值，整张卡跟着变高/变矮，
                                                // 下面的卡片就会「往上挪一点」。取最大值，文件名长短也不会抖。
                                                .onGloballyPositioned { c ->
                                                    val h = c.size.height.toFloat()
                                                    if (h > AttTileMetrics.heightPx) {
                                                        AttTileMetrics.heightPx = h
                                                        TileMetricsStore.put("att", h, px.fontScale)
                                                    }
                                                }
                                                .then(
                                                    if ((attManage || crossIn) && !batchMode && dndState != null) {
                                                Modifier
                                                    // 被拖的那格不参与位移动画：换位时它必须立刻待在目标格上。
                                                    // 否则松手时幽灵追着还在滑动的自己走，落位就成了折线；
                                                    // 显形时也会露在半路（原位置闪一下）。
                                                    // 让位动画和桌面端附件 FLIP 同一条：620ms / cubic-bezier(.25,.46,.45,.94)。
                                                    // 库默认是弹簧，会越过目标再回弹；用户说的「先上去再下来」就是它。
                                                    .then(
                                                        if (draggingThis) Modifier
                                                        else Modifier.animateItem(placementSpec = attReorderSpec)
                                                    )
                                                    // 占位格压在还在滑动的邻居上面，别被盖住
                                                    .zIndex(if (draggingThis || crossIn) 1f else 0f)
                                                    .reorderableItem(
                                                        key = attKey,
                                                        data = payload,
                                                        state = dndState,
                                                        // 落点不交给库判定：它拿「被换走的邻居」当落点，幽灵会先飞回
                                                        // 你原来的位置再折回来。这里把格子自己的接落点关掉，
                                                        // 松手时库里走的就是「飞回格子自身」这条路 —— 和桌面端一致。
                                                        canDrop = false,
                                                        // 落点层级：压过网格(0.5)和整卡(0)，指针才能判到具体某一格
                                                        zIndex = if (draggingThis || crossIn) 1f else 0f,
                                                        // 落位动画不由库做：canDrop=false 时库会把幽灵拖回自己的格子，
                                                        // 和我们画的飞行叠加就是「先往右下、再往左、再往上」的折线。
                                                        // 设为 0 让幽灵在松手瞬间收掉，只留列表层的一段直线飞行。
                                                        dropAnimationSpec = tween(durationMillis = 0),
                                                        onDrop = { drag ->
                                                            onDropAttachment(
                                                                note, drag.data,
                                                                attLocal.indexOfFirst { k -> attKeyOf(k) == attKeyOf(a) },
                                                                null
                                                            )
                                                        },
                                                        onDragEnd = {
                                                            val ids = attLocal.map { it.id }
                                                            if (ids.toSet() == note.atts.map { it.id }.toSet() &&
                                                                ids != note.atts.map { it.id }
                                                            ) {
                                                                onReorderAttachments(note, ids)
                                                            }
                                                        },
                                                        draggableContent = {
                                                            Box(
                                                                // 幽灵要和整格一样高（72×格子高），不能只做一个 72×72 的方块：
                                                                // 手抓在文件名那一带时，矮幽灵会跑到上一行，落点被判到整张卡，
                                                                // 松手就成了「先飞卡片中间再折回来」。整格高度能保证它始终压着手指那一格。
                                                                Modifier.width(72.dp)
                                                                    .height(if (tileHPx > 0f) with(px) { tileHPx.toDp() } else 100.dp)
                                                                    // 只留尺寸给库做命中/阴影，不画任何背景/边框/文字：
                                                                    // 之前那条 Accent 0.8 边框会被库的拖影层再画一次，
                                                                    // 就是截图里跟附件图标交叉的绿框。
                                                                    .alpha(0f),
                                                                contentAlignment = Alignment.Center
                                                            ) {}
                                                        }
                                                    )
                                                    } else Modifier
                                                ),
                                            onClick = {
                                                if (batchMode) onSelect()
                                                else if (!attManage) onOpenFile(a)
                                            },
                                            loadThumb = loadThumb,
                                            dl = dlProgress[a.id],
                                            cached = isAttCached(a),
                                            onDownload = { onDownloadAtt(a) },
                                            onCancelDl = { onCancelDownload(a) },
                                            onShare = { ShareAttHandler(note, a) },
                                            // 拖动期间先把角标收掉，落位后再走一遍入场动画（160ms 从角上长出来）
                                            manage = attManage && !batchMode && !draggingThis,
                                            confirming = attConfirm == a.id,
                                            onAskDelete = { attConfirm = a.id },
                                            onCancelDelete = { attConfirm = null },
                                            onConfirmDelete = { attConfirm = null; onAttDeleteNow(note, a) },
                                            // 被拖的那格画暗底虚线框 = 落点预览（换位后它就停在松手会落下的格子上）
                                            dragging = draggingThis,
                                            // 已经拖出本卡：这一格彻底收干净，别在新旧两张卡里同时留一份
                                            // （手还压在本卡上、没有命中任何落点时保持 32% 淡影，卡内手感不变）
                                            // 拖动中源格一律收起，画面上只留列表层 DragOverlay 一个块。
                                            hidden = draggingThis,
                                            invisible = (note.itemId + "|" + attKeyOf(a)) in dropHiddenKeys,
                                            thumbCache = thumbCache,
                                            onAttBounds = if (attManage || crossIn || DropFlightBus.flight != null) {
                                                { r: Rect -> onAttBounds(a, r) }
                                            } else null
                                        )
                                    }
                                }
                            }
                            }
                        }
                    }
                }

                // 页脚：左更新时间，右「建 … · 编辑 · 删除」
                Row(
                    Modifier.fillMaxWidth().padding(top = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(note.timeLabel(), fontSize = 10.5.sp, color = Faint, modifier = Modifier.weight(1f))
                    Text(
                        "建 " + stamp(note.created),
                        fontSize = 10.5.sp,
                        color = Faint.copy(alpha = 0.72f),
                        maxLines = 1,
                        modifier = Modifier.padding(end = 2.dp)
                    )
                    // 批量模式把每卡的「编辑/删除」整排收起：否则看起来还是普通列表，
                    // 而且这两个按钮在批量模式里只变成「选择」，语义更混乱。整卡点按即可选。
                    if (!dragMode && !batchMode) {
                        FootAction("编辑") { onEdit() }
                        FootAction("删除", danger = true) { onDelete() }
                    }
                }
            }

            // 批量模式不出现置顶角标：它是普通模式的动作，留着会让人误以为还能置顶，
            // 而且点它也不该变成选择。状态仍由卡片内容/排序体现。
            if (!batchMode) {
                PinBadge(
                    pinned = note.pinned,
                    visible = !done,
                    modifier = Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 4.dp),
                    onClick = if (dragMode) ({}) else onPin
                )
            }

            // 色条点击热区：画在最后（盖在正文之上）。
            // 只覆盖色条本身那段（顶 48dp 起、底留 28dp），勾选框周围不再响应取色，
            // 免得点勾选框时误触；横向仍是 30dp 宽，够手指按。
            // 注意：卡片在 LazyColumn 的 item 里高度是「无界」的，直接 fillMaxHeight() 会量出 0 高
            // （整条热区点不着）。外面套一层 matchParentSize() 先拿到父容器的已测尺寸，内层才有界。
            Box(Modifier.matchParentSize()) {
                Box(
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(top = 44.dp, bottom = 28.dp)
                        .width(30.dp)
                        .fillMaxHeight()
                        .semantics { contentDescription = "设置颜色" }
                        .combinedClickable(
                            onClick = { if (dragMode) Unit else if (batchMode) onSelect() else colorOpen = true }
                        )
                )
            }

            if (colorOpen) {
                ColorPickerDialog(
                    current = note.color,
                    onDismiss = { colorOpen = false },
                    onPick = { hex -> colorOpen = false; onColor(hex) }
                )
            }

            // 待办勾选框搬进卡片：原来是卡片外面单独一列，手机上那一列又窄又难点，
            // 卡片还得为它让出宽度。现在贴在卡片左上角，竖直方向对着正文第一行的中线，
            // 正文左侧留 40dp（12 + 18 + 10）让开它。
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    // 位置：不再按卡片的几何顶部算，而是对准正文第一行的光学中心
                    // （卡片上内边距 11dp + 22.9sp 行高 → 首行中线约 22.5dp），
                    // 再按手感往下压 3dp 落到 26dp 附近，视觉上才是「和第一行平齐」。
                    .padding(start = 12.dp, top = 17.dp)
                    .size(18.dp)
                    .semantics {
                        contentDescription = when {
                            dragMode -> "拖动排序"
                            done -> "标记为未完成"
                            else -> "标记完成"
                        }
                    }
                    .then(
                        // 排序模式只画把手，不挂点击：这一段是整卡拖动的起手区，别抢手势
                        if (dragMode) Modifier else Modifier.combinedClickable(
                            onClick = { if (batchMode) onSelect() else onDone() }
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    // 排序模式：这一格显示三道横线（拖动把手），不画勾选框
                    if (dragMode) {
                        val c = Fg.copy(alpha = 0.55f)
                        val s = 1.8f * density
                        repeat(3) { i ->
                            val y = size.height * (0.30f + 0.20f * i)
                            drawLine(
                                color = c,
                                start = Offset(size.width * 0.16f, y),
                                end = Offset(size.width * 0.84f, y),
                                strokeWidth = s,
                                cap = StrokeCap.Round
                            )
                        }
                        return@Canvas
                    }
                    val w = size.width
                    val checked = if (batchMode) picked else done
                    // 圆环代替圆角方框：圆的边只有一条连续曲线，没有四个角的斜向抗锯齿，
                    // 同样粗细看上去比方框实、清楚。描边 2.2dp、白提到 85%：
                    // 半透明的灰边压在近黑卡片上会被抗锯齿糊成一圈，只有接近实色才立得住。
                    drawCircle(
                        color = if (checked) Accent else Fg.copy(alpha = 0.85f),
                        radius = w / 2f - 1.1f * density,
                        style = Stroke(width = 2.2f * density)
                    )
                    if (checked) {
                        val p = Path().apply {
                            moveTo(w * 0.24f, w * 0.52f)
                            lineTo(w * 0.45f, w * 0.72f)
                            lineTo(w * 0.78f, w * 0.30f)
                        }
                        drawPath(p, color = Accent, style = Stroke(width = 1.9f * density))
                    }
                }
            }
            }
        }
    }
}

/** 长按卡片的动作层。桌面端这些动作分散在卡片里，移动端收进这里避免误触。 */
@Composable
private fun NoteActionsDialog(
    note: Note,
    onDismiss: () -> Unit,
    onPin: () -> Unit,
    onDone: () -> Unit,
    onColor: () -> Unit,
    onCopy: () -> Unit,
    onSelect: () -> Unit,
    onSort: () -> Unit,
    onDelete: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            color = Color(0xFF10140F),
            shape = RoundedCornerShape(14.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, LineSoft)
        ) {
            Column(Modifier.width(250.dp).padding(vertical = 10.dp)) {
                Text(
                    "笔记操作",
                    fontSize = 10.5.sp,
                    color = Faint,
                    modifier = Modifier.padding(start = 18.dp, top = 2.dp, bottom = 6.dp)
                )
                ActionRow(if (note.pinned) "取消置顶" else "置顶", onPin)
                ActionRow(if (note.status == 1) "撤销完成" else "标记完成", onDone)
                ActionRow(if (note.color.isBlank()) "设置颜色" else "改颜色", onColor)
                ActionRow("多选", onSelect)
                ActionRow("复制全文", onCopy)
                ActionRow("删除", onDelete, danger = true)
            }
        }
    }
}

@Composable
private fun ActionRow(label: String, onClick: () -> Unit, danger: Boolean = false) {
    Text(
        label,
        fontSize = 13.5.sp,
        color = if (danger) Danger else Fg,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 11.dp)
    )
}

@Composable
private fun FootAction(label: String, danger: Boolean = false, onClick: () -> Unit) {    Text(
        label,
        fontSize = 11.5.sp,
        color = if (danger) Color(0xB3E0796F) else Color(0xA8EAF3EF),
        modifier = Modifier
            .combinedClickable(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 4.dp)
    )
}

/** 桌面端 .note .pin 的 1:1 复刻：20dp 框、圆角 7、图标 12dp、默认 26% 灰、置顶变强调色 + 16% 底。 */
@Composable
private fun PinBadge(pinned: Boolean, visible: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    if (!visible) return
    Box(
        modifier
            .size(20.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(if (pinned) Accent.copy(alpha = 0.16f) else Color.Transparent)
            .semantics { contentDescription = if (pinned) "取消置顶" else "置顶" }
            .combinedClickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.size(12.dp)) {
            val s = size.width / 16f
            val c = if (pinned) Accent else Fg.copy(alpha = 0.26f)
            // 桌面端的 SVG 原样搬过来：<path d="M8 2l4 4H9.6v4H6.4V6H4z"/> + <path d="M3.2 12.2h9.6v1.4H3.2z"/>
            drawPath(
                Path().apply {
                    moveTo(8f * s, 2f * s)
                    lineTo(12f * s, 6f * s)
                    lineTo(9.6f * s, 6f * s)
                    lineTo(9.6f * s, 10f * s)
                    lineTo(6.4f * s, 10f * s)
                    lineTo(6.4f * s, 6f * s)
                    lineTo(4f * s, 6f * s)
                    close()
                },
                color = c
            )
            drawRect(
                color = c,
                topLeft = Offset(3.2f * s, 12.2f * s),
                size = Size(9.6f * s, 1.4f * s)
            )
        }
    }
}

/**
 * 桌面端 .att：78×78 的方块，文件名 9px 居中在下面。
 * 图片走 thumbnail 签名直链；非图片用扩展名当图标。
 */
/**
 * 输入框里还没落库的占位附件。壳子、尺寸、角标全部照 AttTile 复制：
 * 72dp 方块 + 10dp 圆角 + 图走真缩略图 / 文件走 FileBadge + 右上角 19dp 贴角扇形删除（30dp 热区）。
 * 差别只有一处：文件还在本机、没有「下载」概念，所以这里只出「删除」这一颗。
 */
@Composable
private fun PendingTile(
    pick: DraftPick,
    confirming: Boolean,
    onAskRemove: () -> Unit,
    onCancelRemove: () -> Unit,
    onConfirmRemove: () -> Unit
) {
    // 缩略图读本地文件（选完就复制进草稿目录了）；还没复制完时先摆类型角标。
    // 解码放 IO：草稿最多 9 张，大图在 UI 线程解码会卡顿甚至 OOM。
    // 解码结果进全局缓存：删除别的格子导致这里重组/重建时，第一帧就能拿到图，
    // 不会先闪一下「类型角标」再变回缩略图。
    val cacheKey = pick.id + "|" + pick.file.absolutePath + "|" + pick.size
    var thumb by remember(cacheKey) { mutableStateOf(DraftThumbCache.map[cacheKey]) }
    LaunchedEffect(cacheKey, pick.ready) {
        if (thumb != null || !pick.ready) return@LaunchedEffect
        val bmp = withContext(Dispatchers.IO) { decodeFileThumb(pick.file) }
        if (bmp != null) {
            if (DraftThumbCache.map.size > 36) DraftThumbCache.map.clear()
            DraftThumbCache.map[cacheKey] = bmp
            thumb = bmp
        }
    }
    PendingTileCore(
        name = pick.name, thumb = thumb, ready = pick.ready, confirming = confirming,
        onAskRemove = onAskRemove, onCancelRemove = onCancelRemove, onConfirmRemove = onConfirmRemove
    )
}

/** 草稿缩略图缓存：按「id|路径|大小」存，重组/重建时第一帧就有图，不再闪一下类型角标。 */
private object DraftThumbCache {
    val map = java.util.concurrent.ConcurrentHashMap<String, ImageBitmap>()
}

/** 编辑页的占位附件还是 content://：同一套壳子，缩略图从 Uri 解。 */
@Composable
private fun PendingUriTile(
    uri: Uri,
    name: String,
    confirming: Boolean,
    onAskRemove: () -> Unit,
    onCancelRemove: () -> Unit,
    onConfirmRemove: () -> Unit
) {
    val ctx = LocalContext.current
    val thumb by produceState<ImageBitmap?>(initialValue = null, uri) {
        value = withContext(Dispatchers.IO) { decodeUriThumb(ctx, uri) }
    }
    PendingTileCore(
        name = name,
        thumb = thumb,
        ready = true,
        confirming = confirming,
        onAskRemove = onAskRemove, onCancelRemove = onCancelRemove, onConfirmRemove = onConfirmRemove
    )
}

@Composable
private fun PendingTileCore(
    name: String,
    thumb: ImageBitmap?,
    ready: Boolean,
    confirming: Boolean,
    onAskRemove: () -> Unit,
    onCancelRemove: () -> Unit,
    onConfirmRemove: () -> Unit
) {
    val (base, ext) = remember(name) { splitAttName(name) }
    Column(
        Modifier
            .width(72.dp)
            .attachmentPlacement()
            .semantics { contentDescription = "待添加 $name" },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier
                .size(72.dp)
                .clip(RoundedCornerShape(10.dp))
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (thumb != null) {
                    Image(
                        bitmap = thumb,
                        contentDescription = name,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    FileBadge(name)
                }
            }
            // 还在从选择器复制过来：压一层暗罩 + 「准备中」，这期间不能提交也不能删
            if (!ready) {
                Box(
                    Modifier
                        .matchParentSize()
                        .background(Color(0xAA101412))
                        .semantics { contentDescription = "正在准备 $name" },
                    contentAlignment = Alignment.Center
                ) {
                    Text("准备中", fontSize = 9.5.sp, color = Sub)
                }
            }
            // 贴角扇形删除键：几何和 AttTile 的 C 完全一致（30dp 热区 / 19dp 视觉 / 外溢 1dp 被圆角裁掉）
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .size(30.dp)
                    .semantics { contentDescription = "移除 $name" }
                    .combinedClickable(onClick = onAskRemove)
            ) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 1.dp, y = (-1).dp)
                        .size(19.dp)
                        .clip(
                            RoundedCornerShape(
                                topStart = 0.dp,
                                topEnd = 9.dp,
                                bottomEnd = 0.dp,
                                bottomStart = 7.dp
                            )
                        )
                        .background(Danger.copy(alpha = 0.90f))
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        val c = Offset(size.width * 0.5f, size.height * 0.5f)
                        val a = 3.0.dp.toPx()
                        val w = 1.4.dp.toPx()
                        drawLine(Color.White, Offset(c.x - a, c.y - a), Offset(c.x + a, c.y + a), w, StrokeCap.Round)
                        drawLine(Color.White, Offset(c.x + a, c.y - a), Offset(c.x - a, c.y + a), w, StrokeCap.Round)
                    }
                }
            }
            AttachmentDeleteConfirm(
                confirming = confirming,
                onCancel = onCancelRemove,
                onConfirm = onConfirmRemove,
                modifier = Modifier.matchParentSize()
            )
        }
        Row(
            Modifier.width(72.dp).padding(top = 4.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.Top
        ) {
            Text(
                base,
                fontSize = 9.sp,
                lineHeight = 12.sp,
                color = Sub,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (ext.isNotEmpty()) Text(
                ext,
                fontSize = 9.sp,
                lineHeight = 12.sp,
                color = Faint,
                maxLines = 1
            )
        }
    }
}

/** 本地 content:// 缩略图：两趟解码，先量尺寸再按 2 的幂降采样，别把 12MP 原图整个塞进内存。 */
private fun decodeUriThumb(ctx: Context, uri: Uri, max: Int = 512): ImageBitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var s = 1
    while (bounds.outWidth / s > max * 2 || bounds.outHeight / s > max * 2) s *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = s }
    ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }?.asImageBitmap()
}.getOrNull()

/** 本地文件缩略图：和 content:// 版同一套两趟解码（先量尺寸，再按 2 的幂降采样）。 */
private fun decodeFileThumb(file: java.io.File, max: Int = 512): ImageBitmap? = runCatching {
    if (!file.exists() || file.length() <= 0) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var s = 1
    while (bounds.outWidth / s > max * 2 || bounds.outHeight / s > max * 2) s *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = s }
    BitmapFactory.decodeFile(file.absolutePath, opts)?.asImageBitmap()
}.getOrNull()

@Composable
private fun AttachmentDropPlaceholder(
    onBounds: ((Rect) -> Unit)? = null,
    onGone: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    // 格子被移除时立刻把「它是哪个落点」作废；否则松手会拿上一张卡的旧矩形去飞。
    DisposableEffect(Unit) {
        onDispose { onGone?.invoke() }
    }
    Box(
        modifier
            .width(72.dp)
            .height(72.dp)
            .onGloballyPositioned { if (onBounds != null) onBounds(it.boundsInWindow()) }
            .drawBehind {
                val r = CornerRadius(10.dp.toPx())
                drawRoundRect(Accent.copy(alpha = 0.10f), cornerRadius = r)
                drawRoundRect(
                    color = Accent.copy(alpha = 0.65f),
                    cornerRadius = r,
                    style = Stroke(
                        width = 1.5.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(
                            floatArrayOf(6.dp.toPx(), 5.dp.toPx())
                        )
                    )
                )
            }
    )
}

@Composable
private fun AttTile(
    note: Note,
    att: Att,
    isFileTile: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    loadThumb: (Note, String) -> ByteArray?,
    dl: AttDl? = null,
    cached: Boolean = false,
    onDownload: () -> Unit = {},
    onCancelDl: () -> Unit = {},
    /** 卡片进入「附件管理」后，每格右上角出现删除键 */
    manage: Boolean = false,
    /** 这一格正在问「删不删」：确认层直接盖在缩略图上，不弹窗 */
    confirming: Boolean = false,
    onAskDelete: () -> Unit = {},
    onCancelDelete: () -> Unit = {},
    onConfirmDelete: () -> Unit = {},
    /** 管理态左上角那颗分享键：调用系统分享，把原件发给别的 App */
    onShare: () -> Unit = {},
    /** 管理态右下角那颗保存键：把已下载的原件存到手机 Download/随记 */
    onSave: () -> Unit = { SaveAttHandler(note, att) },
    /** 管理态长按拖动：把附件拖到别的卡片（pos 是窗口坐标） */
    onAttDragStart: ((Offset) -> Unit)? = null,
    onAttDrag: (Offset) -> Unit = {},
    onAttDragEnd: () -> Unit = {},
    onAttDragCancel: () -> Unit = {},
    /** 正在被拖动的那一格：显示虚线占位，不再画缩略图/角标 */
    dragging: Boolean = false,
    /** 管理态把这格的窗口矩形报给列表层，卡片内重排要用 */
    onAttBounds: ((Rect) -> Unit)? = null,
    /** 缩略图缓存：重建附件区时直接用，避免整格闪一下 */
    thumbCache: MutableMap<String, ImageBitmap> = HashMap(),
    /** 跨重建 FLIP：这一格重建前的窗口位置 */
    flipFrom: Offset? = null,
    /** 跨卡拖出源卡时隐藏源卡里的副本 */
    hidden: Boolean = false,
    /** 落位飞行期间把目标格先藏起来，等飞行块落地再显示（避免图标提前出现） */
    invisible: Boolean = false,
) {
    val uploadPending = att.id in UploadBus.pending
    val uploadNow = att.id == UploadBus.uploading
    val thumbKey = note.itemId + "|" + att.id + "|" + note.eTag
    var bmp by remember(thumbKey) { mutableStateOf(thumbCache[thumbKey]) }
    var failed by remember(thumbKey) { mutableStateOf(false) }
    // 坐标只给手势回调读；不要用 mutableStateOf，否则管理态下每次布局都会触发重组。
    val tile = remember { object { var pos: Offset = Offset.Zero } }
    LaunchedEffect(note.itemId, att.name, note.eTag) {
        if (isFileTile) return@LaunchedEffect
        // 冷启动时 blobs 目录 id 可能还没就绪，失败后再试一次，别把「图片」占位钉死
        repeat(2) { attempt ->
            val decoded = withContext(Dispatchers.IO) {
                runCatching { loadThumb(note, att.name)?.let { decode(it) } }.getOrNull()
            }
            if (decoded != null) {
                if (thumbCache.size > 160) thumbCache.clear()
                thumbCache[thumbKey] = decoded
                bmp = decoded
                return@LaunchedEffect
            }
            if (attempt == 0) delay(350)
        }
        failed = true
    }
    // 和桌面端一致：拖动中整格留在原地降到 32%（连文件名一起变淡），松手 200ms 升回 100%
    val tileA by animateFloatAsState(
        targetValue = if (hidden) 0f else if (dragging) 0.32f else 1f,
        animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
        label = "tileA"
    )
    Column(
        modifier
            .width(72.dp)
            .alpha(if (invisible) 0f else tileA)
            .then(
                // 平时滚动不要每帧给每个附件写 tickOrigin；管理态、跨卡拖动和落位飞行期间才需要坐标。
                if (manage || onAttBounds != null) Modifier.onGloballyPositioned {
                    tile.pos = it.positionInWindow()
                    if (onAttBounds != null) onAttBounds(it.boundsInWindow())
                } else Modifier
            )
            .semantics { contentDescription = (if (isFileTile) "附件 " else "图片 ") + att.name }
            // 拖拽只由 compose-dnd 的 reorderableItem 负责。
            // 以前这里还挂了一套 detectDragGesturesAfterLongPress，两套手势抢同一个长按：
            // 谁先 consume 谁赢，落点/动画因此时对时错。现在只保留库这一套。
            .combinedClickable(onClick = { if (!uploadPending) onClick() }),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier
                .size(72.dp)
                .clip(RoundedCornerShape(10.dp))
                // 桌面端文件格没有底板：就是一个铺满 78×78 的图标（.att .thumbbox .ico{width/height:100%}）
                .then(
                    if (isFileTile) Modifier
                    else Modifier
                        .background(Color(0x0FFFFFFF))
                        // 管理态不画描边：1dp 的边会压在红色扇形的外沿上，看着就是「没贴住、留了条缝」
                        .then(
                            if (manage) Modifier
                            else Modifier.border(1.dp, LineFaint, RoundedCornerShape(10.dp))
                        )
                ),
            contentAlignment = Alignment.Center
        ) {
            when {
                // 下载中不再额外压暗类型图标：暗蒙版已经由 DownloadOverlay 统一盖一层，
                // 这里再乘 0.55 会叠成一片死黑。只有「没下过也没在下」才弱化。
                isFileTile -> FileBadge(att.name, dim = if (!cached && dl == null) 0.55f else 1f)
                bmp != null -> Image(
                    bitmap = bmp!!,
                    contentDescription = att.name,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
                failed -> Text("图片", fontSize = 11.sp, color = Faint)
                else -> CircularProgressIndicator(Modifier.size(14.dp), Sub, strokeWidth = 1.6.dp)
            }
            // 进度只在下的时候画。下载到 100% 但任务还没收尾（还要落盘、清状态）的那一两帧，
            // 不要把「100%」和一个已经不存在的取消键留在格子上 —— 那正是用户看到
            // 「退出来还挂着 100% 和一粒减号」的来源。
            // 新建待办：还没传完的附件显示「等待 / 上传中」，传完才走正常缩略图。
            if (uploadPending) {
                Box(
                    Modifier.matchParentSize().background(Color(0x66000000)),
                    contentAlignment = Alignment.Center
                ) {
                    if (uploadNow) {
                        CircularProgressIndicator(Modifier.size(18.dp), Accent, strokeWidth = 2.dp)
                    } else {
                        Text("等待", fontSize = 9.sp, color = Fg)
                    }
                }
            }
            val busy = dl != null && dl.percent < 100
            if (busy) {
                // 暗蒙版 + 中心细环都在 DownloadOverlay 里，别在外面再垫一层。
                // 文件格本身是深底图标，蒙版给淡一点（46%），不然 EXE/PDF 字样会被压没。
                DownloadOverlay(dl!!, dim = if (isFileTile) 0.46f else 0.55f)
            }
            // 管理态：缩略图正中间标一下附件大小（B / KB / MB / GB）。
            // 只在点开卡片的附件管理时出现，平时不遮图；字号和底片一起限死，
            // 再长的「1023.9 MB」也能单行放下。
            if (manage && !confirming && dl == null && att.size > 0L) {
                Text(
                    attSizeLabel(att.size),
                    fontSize = 9.sp,
                    lineHeight = 10.5.sp,
                    color = Color(0xFFEAF3EF),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .widthIn(max = 66.dp)
                        .background(Color(0xB3000000), RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                )
            }
            // 右下角：没下过的文件格给一个下载入口。
            // 「下载中 → 取消」不再挤在这个位置（和下载键同一个坑，容易点错），
            // 已经挪到右上角那颗贴角扇形上，和删除键共用同一套形状。
            if (isFileTile && !cached && dl == null) {
                DownloadPill(onDownload, Modifier.align(Alignment.BottomEnd).padding(3.dp))
            }
            // 已经下载好的附件：管理态右下角把「下载」那颗位置让给「存到手机」。
            // 保存键本身在下面按「贴角扇形」画，和分享/删除统一。

            // 删除键的显隐：管理态亮起时从右上角「长出来」，退出时缩回去。
            // 透明度用 160ms 缓出，缩放在右上角做原点（transformOrigin 1,0），所以看起来是
            // 从卡片角上探出来的一小块，而不是整块淡入淡出。
            // 下载中 → 右上角这颗扇形就是「取消」，和删除键同一套几何、同一套弹出动画，
            // 只是把两道交叉线换成一道横线。管理态和下载中不会同时出现（下载中优先）。
            val canceling = busy
            val delA by animateFloatAsState(
                targetValue = if (manage || canceling) 1f else 0f,
                animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing),
                label = "delA"
            )
            val delS by animateFloatAsState(
                targetValue = if (manage || canceling) 1f else 0.68f,
                animationSpec = spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow),
                label = "delS"
            )
            AttachmentDeleteConfirm(
                confirming = confirming,
                onCancel = onCancelDelete,
                onConfirm = onConfirmDelete,
                modifier = Modifier.matchParentSize()
            )
            if (!confirming && delA > 0.01f) {
                // C「贴角扇形」，视觉 19dp（只占 26%），点击热区给到 30dp —— 看得见的小，点得着的大。
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .graphicsLayer {
                            alpha = delA
                            scaleX = delS
                            scaleY = delS
                            transformOrigin = TransformOrigin(1f, 0f)
                        }
                        .size(30.dp)
                        .semantics {
                            contentDescription = if (canceling) "暂停下载 ${att.name}"
                            else "删除 ${att.name}"
                        }
                        .then(
                            when {
                                canceling -> Modifier.combinedClickable(onClick = onCancelDl)
                                manage -> Modifier.combinedClickable(onClick = onAskDelete)
                                else -> Modifier
                            }
                        )
                ) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            // 往外溢 1dp，交给外层 10dp 圆角裁掉：抗锯齿在边缘留下的那条细缝就没了，
                            // 红色是真的咬在缩略图角上，而不是「贴上去还差一点」。
                            .offset(x = 1.dp, y = (-1).dp)
                            .size(19.dp)
                            .clip(
                                RoundedCornerShape(
                                    topStart = 0.dp,
                                    topEnd = 9.dp,
                                    bottomEnd = 0.dp,
                                    bottomStart = 7.dp
                                )
                            )
                            // 形状一样，颜色分开：删除是红，取消下载是中性的灰绿，
                            // 一眼能看出「这颗不是删东西」。
                            .background(
                                if (canceling) Color(0xF29DB2AA)
                                else Danger.copy(alpha = 0.90f)
                            )
                    ) {
                        // 图标用画的、不写字：字符自带字面留白，居中永远差一两像素。
                        // 删除画两道交叉线（✕）；取消下载画一道横线（—）。
                        Canvas(Modifier.fillMaxSize()) {
                            val c = Offset(size.width * 0.5f, size.height * 0.5f)
                            val a = 3.0.dp.toPx()
                            val w = 1.4.dp.toPx()
                            val ink = if (canceling) Color(0xFF0B0F0D) else Color.White
                            if (canceling) {
                                drawLine(
                                    ink,
                                    Offset(c.x - a - 0.6f * a, c.y),
                                    Offset(c.x + a + 0.6f * a, c.y),
                                    w,
                                    StrokeCap.Round
                                )
                            } else {
                                drawLine(ink, Offset(c.x - a, c.y - a), Offset(c.x + a, c.y + a), w, StrokeCap.Round)
                                drawLine(ink, Offset(c.x + a, c.y - a), Offset(c.x - a, c.y + a), w, StrokeCap.Round)
                            }
                        }
                    }
                }
            }

            // 分享键：和右上角删除键同一套「贴角扇形」，搬到左上角、换成主色。
            // 形状一样、位置对称、颜色分开 —— 一眼能看出哪颗是删、哪颗是分享。
            val shareA by animateFloatAsState(
                targetValue = if (manage) 1f else 0f,
                animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing),
                label = "shareA"
            )
            val shareS by animateFloatAsState(
                targetValue = if (manage) 1f else 0.68f,
                animationSpec = spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow),
                label = "shareS"
            )
            if (shareA > 0.01f && !confirming && !canceling) {
                Box(
                    Modifier
                        .align(Alignment.TopStart)
                        .graphicsLayer {
                            alpha = shareA
                            scaleX = shareS
                            scaleY = shareS
                            transformOrigin = TransformOrigin(0f, 0f)
                        }
                        .size(30.dp)
                        .semantics { contentDescription = "分享 ${att.name}" }
                        .combinedClickable(onClick = onShare)
                ) {
                    Box(
                        Modifier
                            .align(Alignment.TopStart)
                            .offset(x = (-1).dp, y = (-1).dp)
                            .size(19.dp)
                            .clip(
                                RoundedCornerShape(
                                    topStart = 9.dp,
                                    topEnd = 0.dp,
                                    bottomEnd = 7.dp,
                                    bottomStart = 0.dp
                                )
                            )
                            .background(Accent.copy(alpha = 0.92f))
                    ) {
                        // 分享图标：三个点 + 两条连线（系统分享的标准形状），画的不是字符
                        Canvas(Modifier.fillMaxSize()) {
                            val w = 1.2.dp.toPx()
                            val r = 1.5.dp.toPx()
                            val ink = Color(0xFF061410)
                            val p1 = Offset(size.width * 0.30f, size.height * 0.52f)
                            val p2 = Offset(size.width * 0.70f, size.height * 0.30f)
                            val p3 = Offset(size.width * 0.70f, size.height * 0.72f)
                            drawLine(ink, p1, p2, w, StrokeCap.Round)
                            drawLine(ink, p1, p3, w, StrokeCap.Round)
                            drawCircle(ink, r, p1)
                            drawCircle(ink, r, p2)
                            drawCircle(ink, r, p3)
                        }
                    }
                }
            }

            // 保存键：和右上删除、左上分享同一套「贴角扇形」——19dp 视觉、30dp 热区、
            // 右下角向外溢 1dp 交给缩略图圆角裁切。颜色用蓝色，和删除的红、分享的绿分开。
            val saveShow = manage && cached && dl == null && !confirming
            val saveA by animateFloatAsState(
                targetValue = if (saveShow) 1f else 0f,
                animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing),
                label = "saveA"
            )
            val saveS by animateFloatAsState(
                targetValue = if (saveShow) 1f else 0.68f,
                animationSpec = spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow),
                label = "saveS"
            )
            if (saveA > 0.01f && !confirming && !canceling) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .graphicsLayer {
                            alpha = saveA
                            scaleX = saveS
                            scaleY = saveS
                            transformOrigin = TransformOrigin(1f, 1f)
                        }
                        .size(30.dp)
                        .semantics { contentDescription = "保存 ${att.name} 到手机" }
                        .combinedClickable(onClick = onSave)
                ) {
                    Box(
                        Modifier
                            .align(Alignment.BottomEnd)
                            .offset(x = 1.dp, y = 1.dp)
                            .size(19.dp)
                            .clip(
                                RoundedCornerShape(
                                    topStart = 7.dp,
                                    topEnd = 0.dp,
                                    bottomEnd = 9.dp,
                                    bottomStart = 0.dp
                                )
                            )
                            .background(Color(0xF25B9DFF))
                    ) {
                        Canvas(Modifier.align(Alignment.Center).size(9.dp)) {
                            val w = size.width
                            val h = size.height
                            val ink = Color(0xFF081120)
                            val sw = 1.25.dp.toPx()
                            drawLine(ink, Offset(w * 0.5f, h * 0.04f), Offset(w * 0.5f, h * 0.52f), sw, StrokeCap.Round)
                            drawLine(ink, Offset(w * 0.24f, h * 0.32f), Offset(w * 0.5f, h * 0.58f), sw, StrokeCap.Round)
                            drawLine(ink, Offset(w * 0.76f, h * 0.32f), Offset(w * 0.5f, h * 0.58f), sw, StrokeCap.Round)
                            val tw = 1.05.dp.toPx()
                            drawLine(ink, Offset(w * 0.14f, h * 0.52f), Offset(w * 0.14f, h * 0.88f), tw, StrokeCap.Round)
                            drawLine(ink, Offset(w * 0.14f, h * 0.88f), Offset(w * 0.86f, h * 0.88f), tw, StrokeCap.Round)
                            drawLine(ink, Offset(w * 0.86f, h * 0.52f), Offset(w * 0.86f, h * 0.88f), tw, StrokeCap.Round)
                        }
                    }
                }
            }
        }
        // 文件名：和桌面 .nm 一样拆成「主体 + 后缀」，主体省略、后缀永远留着，
        // 这样 78dp 宽也能一眼看出是 pdf 还是 exe。
        run {
            val (base, ext) = remember(att.name) { splitAttName(att.name) }
            Row(
                Modifier.width(72.dp).padding(top = 4.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.Top
            ) {
                Text(
                    base,
                    fontSize = 9.sp,
                    lineHeight = 12.sp,
                    color = Sub,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (ext.isNotEmpty()) Text(
                    ext,
                    fontSize = 9.sp,
                    lineHeight = 12.sp,
                    color = Faint,
                    maxLines = 1
                )
            }
        }
    }
}

/** 桌面端 attNameHtml 的拆分规则：最后一个点、后缀不超过 9 个字才当后缀。 */
private fun splitAttName(name: String): Pair<String, String> {
    val s = name.trim()
    val dot = s.lastIndexOf('.')
    return if (dot > 0 && s.length - dot <= 9) s.substring(0, dot) to s.substring(dot)
    else s to ""
}

/** 附件大小：只给一个单位、最多一位小数，保证 72dp 的格子里单行放得下。 */
private fun attSizeLabel(bytes: Long): String {
    if (bytes <= 0L) return ""
    return when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024 -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
        bytes < 1024L * 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
        else -> String.format(java.util.Locale.US, "%.2f GB", bytes / 1073741824.0)
    }
}

/** 文件类型色：按扩展名给一个稳定的色，别让所有文件长得一模一样。 */
private fun extTint(ext: String): Color = when (ext.lowercase()) {
    "pdf" -> Color(0xFFE2645C)
    "doc", "docx", "rtf", "pages" -> Color(0xFF5B9DFF)
    "xls", "xlsx", "csv", "numbers" -> Color(0xFF7FAF7A)
    "ppt", "pptx", "key" -> Color(0xFFE08A4B)
    "zip", "rar", "7z", "tar", "gz" -> Color(0xFFD9B94E)
    "exe", "msi", "bat", "cmd", "apk", "dmg" -> Color(0xFF8E7BE0)
    "txt", "md", "log" -> Color(0xFF8FA3AE)
    "jpg", "jpeg", "png", "gif", "webp", "heic", "bmp" -> Color(0xFF5FA8A0)
    "mp4", "mov", "mkv", "avi" -> Color(0xFFD07BA8)
    "psd", "ai", "sketch", "fig" -> Color(0xFFA9866B)
    else -> Color(0xFF8FA3AE)
}

/** 附件下载进度：哪个附件 / 已下字节 / 总字节（0 表示服务端没给长度）。 */
internal data class AttDl(val done: Long, val total: Long) {
    val frac: Float get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
    val percent: Int get() = (frac * 100).toInt()
}

/**
 * 下载中的图形语言（P4「中心细环」）。
 * 做法跟 iOS「文件」、Telegram 一致：整格先压一层 55% 暗蒙版，中央放一枚 30dp 的小环 + 百分比。
 * 环只在格子中间占 30dp，绝不贴着边缘绕一整圈 —— 缩略图的轮廓始终完整，一眼还能认出是什么文件。
 */
@Composable
private fun DownloadOverlay(dl: AttDl, dim: Float = 0.55f) {
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = dim)),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(Color(0x99080C0A)),
            contentAlignment = Alignment.Center
        ) {
            Canvas(Modifier.fillMaxSize().padding(1.dp)) {
                val stroke = 2.0.dp.toPx()
                val r = (kotlin.math.min(size.width, size.height) - stroke) / 2f
                drawCircle(
                    color = Color.White.copy(alpha = 0.18f),
                    radius = r,
                    style = Stroke(width = stroke)
                )
                if (dl.frac > 0f) {
                    drawArc(
                        color = Accent,
                        startAngle = -90f,
                        sweepAngle = 360f * dl.frac,
                        useCenter = false,
                        style = Stroke(width = stroke, cap = StrokeCap.Round),
                        topLeft = Offset(center.x - r, center.y - r),
                        size = Size(r * 2, r * 2)
                    )
                }
            }
            // 服务端没给总长时进度不可知，别硬报 0%；到 100% 之前也只显示到 99，
            // 真正的「完成」是这一格消失，而不是停在那里报 100%。
            Text(
                if (dl.total > 0) "${dl.percent.coerceAtMost(99)}%" else "…",
                fontSize = 8.5.sp,
                lineHeight = 9.sp,
                fontWeight = FontWeight.Medium,
                color = Color(0xFFF2FBF7)
            )
        }
    }
}

/** 下载中同一位置上的「取消」：跟下载按钮同尺寸同位置，只是箭头换成一道横杠。 */
@Composable
private fun CancelPill(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(Color(0xE60E1412))
            .border(1.dp, Color.White.copy(alpha = 0.20f), CircleShape)
            .semantics { contentDescription = "取消下载" }
            .combinedClickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.size(11.dp)) {
            val w = size.width
            drawLine(
                Color.White.copy(alpha = 0.85f),
                Offset(w * 0.22f, size.height * 0.5f),
                Offset(w * 0.78f, size.height * 0.5f),
                1.9.dp.toPx(),
                StrokeCap.Round
            )
        }
    }
}

/** 未下载文件格右下角的下载按钮：一枚小圆片 + 向下箭头。 */
@Composable
private fun DownloadPill(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(Accent.copy(alpha = 0.92f))
            .semantics { contentDescription = "下载" }
            .combinedClickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.size(11.dp)) {
            val w = size.width
            val h = size.height
            val stroke = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawLine(Color(0xFF06120E), Offset(w * 0.5f, h * 0.10f), Offset(w * 0.5f, h * 0.62f), 1.8.dp.toPx(), StrokeCap.Round)
            drawLine(Color(0xFF06120E), Offset(w * 0.22f, h * 0.42f), Offset(w * 0.5f, h * 0.70f), 1.8.dp.toPx(), StrokeCap.Round)
            drawLine(Color(0xFF06120E), Offset(w * 0.78f, h * 0.42f), Offset(w * 0.5f, h * 0.70f), 1.8.dp.toPx(), StrokeCap.Round)
            drawLine(Color(0xFF06120E), Offset(w * 0.20f, h * 0.92f), Offset(w * 0.80f, h * 0.92f), 1.8.dp.toPx(), StrokeCap.Round)
            if (stroke.width <= 0f) Unit
        }
    }
}

/** 文件格：铺满整格的「纸」+ 扩展名，尺寸跟缩略图一格（78dp）对齐，不再是小图标配小字。 */
@Composable
private fun FileBadge(name: String, dim: Float = 1f) {
    val ext = name.substringAfterLast('.', "").take(4).uppercase()
    val c = extTint(ext)
    Box(
        Modifier.fillMaxSize().graphicsLayer { alpha = dim },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 5.dp)) {
            val w = size.width
            val h = size.height
            val foldW = w * 0.30f
            val foldH = h * 0.22f
            val body = Path().apply {
                moveTo(w * 0.04f, h * 0.02f)
                lineTo(w * 0.70f, h * 0.02f)
                lineTo(w * 0.96f, h * 0.22f)
                lineTo(w * 0.96f, h * 0.98f)
                lineTo(w * 0.04f, h * 0.98f)
                close()
            }
            drawPath(body, color = c.copy(alpha = 0.14f))
            drawPath(
                body,
                color = c.copy(alpha = 0.80f),
                style = Stroke(width = 1.6.dp.toPx(), join = StrokeJoin.Round)
            )
            // 右上折角
            drawPath(
                Path().apply {
                    moveTo(w * 0.70f, h * 0.02f)
                    lineTo(w * 0.70f, h * 0.22f)
                    lineTo(w * 0.96f, h * 0.22f)
                },
                color = c.copy(alpha = 0.80f),
                style = Stroke(width = 1.4.dp.toPx(), join = StrokeJoin.Round)
            )
            // 底部两条正文线，暗示「这是一份文档」
            drawLine(
                c.copy(alpha = 0.26f),
                Offset(w * 0.20f, h * 0.86f),
                Offset(w * 0.80f, h * 0.86f),
                1.4.dp.toPx()
            )
            drawLine(
                c.copy(alpha = 0.20f),
                Offset(w * 0.20f, h * 0.93f),
                Offset(w * 0.62f, h * 0.93f),
                1.4.dp.toPx()
            )
            // foldW/foldH 只用于推导折角端点，避免未使用告警
            if (foldW < 0f || foldH < 0f) Unit
        }
        Text(
            ext.ifBlank { "文件" },
            fontSize = 12.sp,
            lineHeight = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = c.copy(alpha = 0.95f),
            letterSpacing = 0.4.sp,
            maxLines = 1,
            modifier = Modifier.padding(top = 4.dp)
        )
    }
}

/* ------------------------------ 编辑页 ------------------------------ */

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditorPage(
    state: EditorState,
    busy: Boolean,
    onClose: () -> Unit,
    onSave: (String, String?) -> Unit,
    onEdit: () -> Unit,
    onDelete: (Note) -> Unit,
    onOpenFile: (Note, Att) -> Unit,
    onOpenLink: (String) -> Unit = {},
    /** 编辑页里点图片/视频也进全屏预览（和卡片、输入框三处一致），不再交给外部 App */
    onOpenMedia: (Note, String) -> Unit = { _, _ -> },
    onPin: (Note) -> Unit,
    onDone: (Note) -> Unit,
    onColor: (Note, String) -> Unit,
    /** 编辑态里标记移除旧附件：只改本地草稿，点保存才写云端。 */
    onStageRemove: (Att) -> Unit,
    /** 编辑态里移除还没上传的新附件：只从草稿里拿掉。 */
    onRemovePending: (PendingPick) -> Unit,
    uploading: Boolean,
    onAddPicked: (Uri) -> Unit,
    /** 附件缩略图：和卡片列表同一个 loader，编辑页里看到的图和列表里一模一样 */
    loadThumb: (Note, String) -> ByteArray?,
    dlProgress: Map<String, AttDl> = emptyMap(),
    isAttCached: (Note, Att) -> Boolean = { _, _ -> false },
    onDownloadAtt: (Note, Att) -> Unit = { _, _ -> },
    onCancelDownload: (Note, Att) -> Unit = { _, _ -> }
) {
    val note = state.note
    val initialBody = note?.let { noteBody(it) } ?: state.text
    var value by remember(state.token) { mutableStateOf(TextFieldValue(initialBody)) }
    val text = value.text
    val editing = state.editMode

    /* 正文撤销/重做：按 500ms 合并连续输入，最多 100 步 */
    val undoStack = remember(state.token) { androidx.compose.runtime.mutableStateListOf<TextFieldValue>() }
    val redoStack = remember(state.token) { androidx.compose.runtime.mutableStateListOf<TextFieldValue>() }
    var lastPushAt by remember(state.token) { mutableLongStateOf(0L) }
    fun setEditorValue(next: TextFieldValue) {
        val prev = value
        if (next.text != prev.text) {
            val now = System.currentTimeMillis()
            if (undoStack.isEmpty() || now - lastPushAt > 500L) {
                undoStack.add(prev)
                if (undoStack.size > 100) undoStack.removeAt(0)
            }
            lastPushAt = now
            redoStack.clear()
        }
        value = next
    }
    fun undoText() {
        if (undoStack.isEmpty()) return
        redoStack.add(value)
        value = undoStack.removeAt(undoStack.lastIndex)
        lastPushAt = 0L
    }
    fun redoText() {
        if (redoStack.isEmpty()) return
        undoStack.add(value)
        value = redoStack.removeAt(redoStack.lastIndex)
        lastPushAt = 0L
    }

    var linkValue by remember(state.token) { mutableStateOf(note?.link?.url.orEmpty()) }
    var showLinkEdit by remember(state.token) { mutableStateOf(note?.link != null) }
    val hasLink = note?.link != null
    val dirty = editing && (text != initialBody || showLinkEdit != hasLink ||
        (showLinkEdit && linkValue.trim() != note?.link?.url.orEmpty()) ||
        state.pending.isNotEmpty() || state.removed.isNotEmpty())
    var confirmDiscard by remember { mutableStateOf(false) }
    var colorOpen by remember { mutableStateOf(false) }
    /** 编辑页里正在问「这个附件删不删」的那一格：和卡片里同一套贴图确认，不弹窗 */
    var attConfirm by remember(state.token) { mutableStateOf<String?>(null) }
    /** 编辑态里真正显示在网格中的旧附件：去掉已标记移除的。 */
    val visibleAtts = note?.atts.orEmpty().filterNot { a -> state.removed.any { it.id == a.id } }
    val focus = remember { FocusRequester() }
    // 编辑页在 Dialog 自己的窗口里，根界面的 clearFocus 管不到它；这里再收一次，
    // 否则编辑到一半切后台再回来，正文光标还会在闪。
    val editorFocusManager = LocalFocusManager.current
    val editorLifecycle = LocalLifecycleOwner.current
    DisposableEffect(editorLifecycle) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) editorFocusManager.clearFocus(force = true)
        }
        editorLifecycle.lifecycle.addObserver(obs)
        onDispose { editorLifecycle.lifecycle.removeObserver(obs) }
    }

    // 图片/视频同一入口；文件走系统文档选择器。选完只占位，不在这里上传。
    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(9)
    ) { uris -> uris.forEach { onAddPicked(it) } }
    val docPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { onAddPicked(it) }
    }

    BackHandler(enabled = true) {
        if (dirty) confirmDiscard = true else onClose()
    }

    LaunchedEffect(state.token, editing) {
        if (!editing) return@LaunchedEffect
        delay(80)
        runCatching { focus.requestFocus() }
    }

    // safeDrawing 本身已经包含 IME 内边距，再叠一层 imePadding 就是键盘高度翻倍 ——
    // 键盘顶上那条约有一个键盘高的空隙就是这么来的。这里只留一份。
    Column(Modifier.fillMaxSize().background(Bg).safeDrawingPadding()) {
        Row(
            Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = { if (dirty) confirmDiscard = true else onClose() }) {
                Text("‹ 返回", fontSize = 13.sp, color = Sub)
            }
            Spacer(Modifier.weight(1f))
            if (editing) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    EditorHistoryButton(undo = true, enabled = undoStack.isNotEmpty()) { undoText() }
                    EditorHistoryButton(undo = false, enabled = redoStack.isNotEmpty()) { redoText() }
                }
            }
            Spacer(Modifier.weight(1f))
            if (editing) {
                val canSave = dirty && !busy
                TextButton(onClick = {
                    val url = when {
                        showLinkEdit -> linkValue.trim()
                        note?.link != null -> ""   // 用户点了「移除」，要真的把 link 清掉
                        else -> null
                    }
                    onSave(text, url)
                }, enabled = canSave) {
                    Text(
                        "保存",
                        fontSize = 13.sp,
                        color = if (canSave) Accent else Faint,
                        fontWeight = FontWeight.Medium
                    )
                }
            } else {
                TextButton(onClick = onEdit) {
                    Text("编辑", fontSize = 13.sp, color = Accent, fontWeight = FontWeight.Medium)
                }
            }
        }
        HorizontalDivider(color = LineFaint)

        if (editing) {
            // 字数不再占底部一整行：压到正文区自己的右下角，跟着输入法起落。
            Column(Modifier.fillMaxWidth().weight(1f)) {
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    TextField(
                        value = value,
                        onValueChange = { setEditorValue(it) },
                        modifier = Modifier.fillMaxSize().focusRequester(focus),
                        textStyle = TextStyle(color = Fg, fontSize = 14.sp, lineHeight = 22.sp),
                        placeholder = { Text("写点什么…", fontSize = 14.sp, color = Faint) },
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Bg,
                            unfocusedContainerColor = Bg,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            cursorColor = Accent
                        )
                    )
                    Text(
                        "${text.length} 字",
                        fontSize = 10.sp,
                        color = Faint.copy(alpha = 0.75f),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 14.dp, bottom = 10.dp)
                    )
                }
                if (showLinkEdit) {
                    LinkEditBlock(
                        value = linkValue,
                        onValueChange = { linkValue = it },
                        link = note?.link,
                        onRemove = { linkValue = ""; showLinkEdit = false }
                    )
                } else {
                    FootAction("＋ 链接") { showLinkEdit = true }
                }
            }
            // 桌面端那套 Markdown 快捷语法：手机上收成一条可横滑的工具条，贴在键盘上方
            MarkdownBar(
                onWrap = { pre, suf ->
                    val s = value.text
                    val a = value.selection.min.coerceIn(0, s.length)
                    val b = value.selection.max.coerceIn(0, s.length)
                    val picked = s.substring(a, b)
                    val body = picked.ifEmpty { "文字" }
                    val out = s.substring(0, a) + pre + body + suf + s.substring(b)
                    val caret = a + pre.length + body.length + suf.length
                    setEditorValue(TextFieldValue(out, TextRange(caret)))
                },
                onLine = { pre ->
                    val s = value.text
                    val a = value.selection.min.coerceIn(0, s.length)
                    // 退到这一行的行首再插前缀
                    var lineStart = a
                    while (lineStart > 0 && s[lineStart - 1] != '\n') lineStart--
                    val out = s.substring(0, lineStart) + pre + s.substring(lineStart)
                    setEditorValue(TextFieldValue(out, TextRange(a + pre.length)))
                }
            )
            HorizontalDivider(color = LineFaint)
        } else {
            Box(
                Modifier.fillMaxWidth().weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 14.dp)
            ) {
                Column {
                    if (initialBody.isNotBlank()) {
                        Text(
                            mdLite(initialBody, ""),
                            fontSize = 14.sp,
                            lineHeight = 22.sp,
                            color = Fg
                        )
                    }
                    note?.link?.let { lk ->
                        if (initialBody.isNotBlank()) Spacer(Modifier.height(8.dp))
                        LinkBlock(link = lk, query = "", done = false, onClick = { onOpenLink(lk.url) })
                    }
                }
            }
        }

        // 附件：编辑态也照常显示 —— 能加新的、也能标记删旧的；点保存才真正写云端
        note?.let { n ->
            HorizontalDivider(color = LineFaint)
            Column(
                Modifier.fillMaxWidth()
                    .heightIn(max = if (editing) 132.dp else 160.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, end = 12.dp, top = 3.dp, bottom = 3.dp)
            ) {
                val totalAtts = visibleAtts.size + state.pending.size
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        buildString {
                            append(if (totalAtts == 0) "附件" else "附件 $totalAtts")
                            if (state.removed.isNotEmpty()) append(" · 待移除 ${state.removed.size}")
                        },
                        fontSize = 10.5.sp, color = Faint
                    )
                    if (uploading) {
                        Spacer(Modifier.width(8.dp))
                        CircularProgressIndicator(Modifier.size(11.dp), Accent, strokeWidth = 1.6.dp)
                        Spacer(Modifier.width(6.dp))
                        Text("正在上传…", fontSize = 10.5.sp, color = Accent)
                    }
                    Spacer(Modifier.weight(1f))
                    if (editing) {
                        FootAction("＋ 图片视频") {
                            if (!uploading && !busy) imagePicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                            )
                        }
                        FootAction("＋ 文件") {
                            if (!uploading && !busy) docPicker.launch(arrayOf("*/*"))
                        }
                    }
                }
                state.status?.let { msg ->
                    Text(
                        msg,
                        fontSize = 10.5.sp,
                        color = Danger,
                        lineHeight = 16.sp,
                        modifier = Modifier.padding(top = 3.dp, bottom = 1.dp)
                    )
                }
                if (visibleAtts.isEmpty() && state.pending.isEmpty()) {
                    Text(
                        if (state.removed.isNotEmpty()) "附件都已标记移除，点保存后生效。"
                        else "还没有附件。点上面「＋ 图片视频」可以从相册挑，也可以选文件。",
                        fontSize = 11.sp,
                        color = Faint,
                        lineHeight = 17.sp,
                        modifier = Modifier.padding(top = 4.dp, bottom = 4.dp)
                    )
                }
                // 和列表卡片同一套：72dp 缩略图 + 右上角贴角删除键（点一下在格子里二次确认）。
                // 编辑态点确认只改草稿，点保存才把「新增/移除」一起写云端。
                // 同新建框：FlowRow 对 keyed children 换序不重新布局，这里也换成按 layoutId 摆放。
                OrderedAttachmentFlow(
                    order = visibleAtts.map { it.id } + state.pending.map { it.uri.toString() },
                    modifier = Modifier.fillMaxWidth()
                        .animateContentSize(animationSpec = ATTACH_SIZE_SPEC)
                        .padding(top = 4.dp),
                    horizontalGap = 9.dp,
                    verticalGap = 8.dp
                ) {
                    visibleAtts.forEach { a ->
                        key(a.id) {
                            AttTile(
                                note = n,
                                att = a,
                                modifier = Modifier.layoutId(a.id),
                                isFileTile = !a.isImage,
                                onClick = {
                                    // 图片/视频/文件统一交给系统默认应用
                                    onOpenFile(n, a)
                                },
                                loadThumb = loadThumb,
                                dl = dlProgress[a.id],
                                cached = isAttCached(n, a),
                                onDownload = { onDownloadAtt(n, a) },
                                onCancelDl = { onCancelDownload(n, a) },
                                onShare = { ShareAttHandler(n, a) },
                                manage = editing,
                                confirming = attConfirm == "att:${a.id}",
                                onAskDelete = { if (editing) attConfirm = "att:${a.id}" },
                                onCancelDelete = { attConfirm = null },
                                onConfirmDelete = {
                                    attConfirm = null
                                    if (editing && !uploading && !busy) onStageRemove(a)
                                }
                            )
                        }
                    }
                    state.pending.forEach { p ->
                        key(p.uri.toString()) {
                            Box(Modifier.layoutId(p.uri.toString())) {
                                PendingUriTile(
                                    uri = p.uri,
                                    name = p.name,
                                    confirming = attConfirm == "pick:${p.uri}",
                                    onAskRemove = { attConfirm = "pick:${p.uri}" },
                                    onCancelRemove = { attConfirm = null },
                                    onConfirmRemove = {
                                        attConfirm = null
                                        if (!uploading && !busy) onRemovePending(p)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        // 编辑态：这一整行都不要了（置顶/完成/颜色/删除全收掉，字数已搬到编辑区右下角）。
        // 只有「只看不编辑」时还留这排操作。
        if (!editing) {
            HorizontalDivider(color = LineFaint)
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("${text.length} 字", fontSize = 10.5.sp, color = Faint)
                Spacer(Modifier.weight(1f))
                note?.let { n ->
                    val done = n.status >= 1
                    FootAction(if (n.color.isBlank()) "颜色" else "改颜色") { colorOpen = true }
                    FootAction(if (n.pinned) "取消置顶" else "置顶") { onPin(n) }
                    FootAction(if (done) "撤销完成" else "完成") { onDone(n) }
                    FootAction("删除", danger = true) { onDelete(n) }
                }
            }
        }
    }

    note?.let { n ->
        if (colorOpen) {
            ColorPickerDialog(
                current = n.color,
                onDismiss = { colorOpen = false },
                onPick = { hex -> colorOpen = false; onColor(n, hex) }
            )
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            containerColor = Color(0xFF10140F),
            title = { Text("不保存就返回？", fontSize = 15.sp, color = Fg) },
            text = { Text("刚才的修改会丢掉。", fontSize = 13.sp, color = Sub) },
            confirmButton = {
                TextButton(onClick = { confirmDiscard = false; onClose() }) { Text("丢弃修改", color = Danger) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) { Text("继续编辑", color = Sub) }
            }
        )
    }
}

/**
 * 编辑页的 Markdown 工具条：桌面端编辑器支持的那几种常用语法，这里都能一键插。
 * 外面是横向滚动，别让按钮把行挤断；每个按钮只管「插标记」，真正的渲染交给 mdLite。
 */
@Composable
private fun EditorHistoryButton(undo: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(34.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { contentDescription = if (undo) "撤销" else "重做" },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.size(20.dp)) {
            val c = if (enabled) Sub else Faint.copy(alpha = 0.28f)
            val sw = 2.2.dp.toPx()
            if (undo) {
                drawHistoryArrow(c, sw)
            } else {
                scale(-1f, 1f, center) { drawHistoryArrow(c, sw) }
            }
        }
    }
}

/** 粗一点的弯箭头：曲线 + 实心箭头，撤销/重做镜像。 */
private fun DrawScope.drawHistoryArrow(color: Color, stroke: Float) {
    val w = size.width
    val h = size.height
    val curve = Path().apply {
        moveTo(w * 0.82f, h * 0.76f)
        cubicTo(w * 0.82f, h * 0.34f, w * 0.30f, h * 0.26f, w * 0.18f, h * 0.50f)
    }
    drawPath(
        curve,
        color,
        style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
    )
    val tip = Offset(w * 0.18f, h * 0.50f)
    val head = Path().apply {
        moveTo(tip.x, tip.y)
        lineTo(tip.x + w * 0.20f, tip.y - h * 0.17f)
        lineTo(tip.x + w * 0.20f, tip.y + h * 0.07f)
        close()
    }
    drawPath(head, color)
}

@Composable
private fun MarkdownBar(
    onWrap: (String, String) -> Unit,
    onLine: (String) -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        MdKey("B", bold = true) { onWrap("**", "**") }
        MdKey("I", italic = true) { onWrap("*", "*") }
        MdKey("S", strike = true) { onWrap("~~", "~~") }
        MdKey("代码") { onWrap("`", "`") }
        MdKey("H1") { onLine("# ") }
        MdKey("H2") { onLine("## ") }
        MdKey("•") { onLine("- ") }
        MdKey("☑") { onLine("- [ ] ") }
        MdKey("❝") { onLine("> ") }
        MdKey("链接") { onWrap("[", "](https://)") }
        MdKey("分隔") { onLine("\n---\n") }
    }
}

@Composable
private fun MdKey(
    label: String,
    bold: Boolean = false,
    italic: Boolean = false,
    strike: Boolean = false,
    onClick: () -> Unit
) {
    Box(
        Modifier
            .height(26.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(Color(0x14FFFFFF))
            .border(1.dp, LineFaint, RoundedCornerShape(7.dp))
            .semantics { contentDescription = "Markdown $label" }
            .combinedClickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            fontSize = 11.5.sp,
            color = Fg.copy(alpha = 0.82f),
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
            fontStyle = if (italic) androidx.compose.ui.text.font.FontStyle.Italic
            else androidx.compose.ui.text.font.FontStyle.Normal,
            textDecoration = if (strike) TextDecoration.LineThrough else null
        )
    }
}

/* ------------------------------ 看图 ------------------------------ */
/** 按扩展名认出视频：这类附件不进外部播放器，统一进全屏预览。 */
private fun isVideoName(name: String): Boolean {
    val ext = name.substringAfterLast('.', "").lowercase()
    return ext in setOf("mp4", "mov", "m4v", "mkv", "webm", "avi", "3gp", "ts", "flv", "wmv", "m2ts")
}

/**
 * 全屏预览：图片和视频共用一套翻页。
 * 交互按主流相册（系统相册 / Google Photos / 微信）的规矩来：
 *  · 单指左右滑 = 翻页（哪怕两张图中间隔着 pdf 这类别的附件，也只按媒体顺序翻，不会翻到文件）
 *  · 单击 = 显/隐顶栏（关不掉，避免误触退出）；双击 = 在点中的位置放大，再双击还原
 *  · 放大后单指拖动 = 平移；缩小到 1x 时不再抢手势，翻页照常
 *  · 视频：点一下播放/暂停，翻走自动暂停
 * 顶栏放文件名和页码，底部只在原图/视频还没到位时显示一条提示 —— 两者不再挤在一起。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ImageViewer(
    note: Note,
    startAttId: String,
    loadThumb: (Note, String) -> ByteArray?,
    loadFull: (Note, Att) -> ImageBitmap?,
    loadVideoFile: (Note, Att) -> java.io.File?,
    dlOf: (Att) -> AttDl?,
    onNeed: (Note, Att) -> Unit,
    tick: Int,
    onClose: () -> Unit
) {
    val media = remember(note) { note.atts.filter { it.isImage || isVideoName(it.name) } }
    if (media.isEmpty()) { onClose(); return }
    val start = media.indexOfFirst { it.id == startAttId }.takeIf { it >= 0 } ?: 0
    val pager = rememberPagerState(initialPage = start, pageCount = { media.size })
    BackHandler { onClose() }

    var chrome by remember { mutableStateOf(true) }
    // 缩放状态提到 Pager 外层：放大后能左右平移看细节，而不是被 Pager 翻到下一张
    var scale by remember { mutableStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    val pageSize = remember { mutableStateOf(IntSize.Zero) }
    LaunchedEffect(pager.currentPage) { scale = 1f; pan = Offset.Zero }

    // 前后各预取一页原图：翻过去时直接命中 LruCache，不用再等一次「读盘 + 解码」。
    // 放 IO 线程，滑动手感不受影响；预取失败不影响当前页。
    LaunchedEffect(pager.currentPage, tick) {
        withContext(Dispatchers.IO) {
            listOf(pager.currentPage - 1, pager.currentPage + 1).forEach { i ->
                media.getOrNull(i)?.let { a ->
                    if (!isVideoName(a.name)) runCatching { loadFull(note, a) }
                }
            }
        }
    }

    Dialog(
        onDismissRequest = onClose,
        // decorFitsSystemWindows=false 是关键：默认 true 时对话框内容会被塞到状态栏下面，
        // 屏幕最顶部那 40~50dp 就不归预览器管，顶栏渐变只能从状态栏下沿开始 ——
        // 这就是「顶部一道硬边黑框」的来源。关掉它，内容才真正铺满整屏。
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Box(Modifier.fillMaxSize().background(Color(0xFF000000))) {
            HorizontalPager(
                state = pager,
                modifier = Modifier.fillMaxSize(),
                // 只有放大之后才让 Pager 停：1x 时左右滑必须能翻页
                userScrollEnabled = scale <= 1.01f
            ) { page ->
                val att = media[page]
                val video = isVideoName(att.name)

                // 原图优先；还没缓存就先铺缩略图，下完自动换上
                val full by produceState<ImageBitmap?>(null, note.itemId, att.id, att.name, tick) {
                    if (video) return@produceState
                    value = withContext(Dispatchers.IO) {
                        runCatching { loadFull(note, att) }.getOrNull()
                    }
                }
                val thumb by produceState<ImageBitmap?>(null, note.itemId, att.name, tick) {
                    if (video) return@produceState
                    value = withContext(Dispatchers.IO) {
                        runCatching { loadThumb(note, att.name)?.let { decode(it, 2) } }.getOrNull()
                    }
                }
                val vfile by produceState<java.io.File?>(null, note.itemId, att.name, tick) {
                    if (!video) return@produceState
                    value = withContext(Dispatchers.IO) {
                        runCatching { loadVideoFile(note, att) }.getOrNull()
                    }
                }
                val dl = dlOf(att)
                // 每张只自动要一次原图：失败时不要跟着 tick 无限重试
                var asked by remember(att.id) { mutableStateOf(false) }
                LaunchedEffect(att.id, tick) {
                    val has = if (video) vfile != null else full != null
                    if (!has && dl == null && !asked) { asked = true; onNeed(note, att) }
                }

                Box(
                    Modifier
                        .fillMaxSize()
                        .onSizeChanged { pageSize.value = it },
                    contentAlignment = Alignment.Center
                ) {
                    if (video) {
                        if (vfile != null) {
                            VideoPage(
                                file = vfile!!,
                                active = pager.currentPage == page
                            )
                        } else {
                            VideoPlaceholder(att.name, dl)
                        }
                    } else {
                        val shown = full ?: thumb
                        if (shown == null) {
                            CircularProgressIndicator(Modifier.size(20.dp), Sub, strokeWidth = 2.dp)
                        } else {
                            Image(
                                bitmap = shown,
                                contentDescription = att.name,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(8.dp)
                                    .pointerInput(att.id) {
                                        awaitEachGesture {
                                            awaitFirstDown(requireUnconsumed = false)
                                            do {
                                                val event = awaitPointerEvent()
                                                val fingers = event.changes.count { it.pressed }
                                                val zoom = event.calculateZoom()
                                                val move = event.calculatePan()
                                                // 边界在每次事件里现算：不在组合层读 scale，
                                                // 手势期间就不会顺带触发整张图的重新组合
                                                val maxX = (pageSize.value.width * (scale - 1f)) / 2f
                                                val maxY = (pageSize.value.height * (scale - 1f)) / 2f
                                                if (fingers >= 2 && zoom != 1f) {
                                                    scale = (scale * zoom).coerceIn(1f, 4f)
                                                    if (scale > 1f) {
                                                        pan = Offset(
                                                            (pan.x + move.x).coerceIn(-maxX, maxX),
                                                            (pan.y + move.y).coerceIn(-maxY, maxY)
                                                        )
                                                    }
                                                    event.changes.forEach { it.consume() }
                                                } else if (scale > 1.01f) {
                                                    // 放大后单指拖动 = 看细节，消费掉，别让 Pager 翻页
                                                    if (move != Offset.Zero) {
                                                        pan = Offset(
                                                            (pan.x + move.x).coerceIn(-maxX, maxX),
                                                            (pan.y + move.y).coerceIn(-maxY, maxY)
                                                        )
                                                        event.changes.forEach { it.consume() }
                                                    }
                                                }
                                                // scale == 1 且单指：一律不消费 → 交给 Pager 翻页
                                            } while (event.changes.any { it.pressed })
                                        }
                                    }
                                    .pointerInput(att.id) {
                                        detectTapGestures(
                                            // 单击显隐顶栏，不退出：相册里退出一律走左上角关闭 / 返回键
                                            onTap = { chrome = !chrome },
                                            onDoubleTap = { pos ->
                                                if (scale > 1.05f) {
                                                    scale = 1f; pan = Offset.Zero
                                                } else {
                                                    val s = 2.4f
                                                    scale = s
                                                    pan = Offset(
                                                        ((pageSize.value.width / 2f - pos.x) * (s - 1f)),
                                                        ((pageSize.value.height / 2f - pos.y) * (s - 1f))
                                                    )
                                                }
                                            }
                                        )
                                    }
                                    .graphicsLayer(
                                        scaleX = scale, scaleY = scale,
                                        translationX = pan.x, translationY = pan.y
                                    ),
                                contentScale = ContentScale.Fit
                            )
                        }
                    }

                    // 还没到位时的提示：放在顶栏下面，不再和底部文件名抢同一条位置。
                    val loading = if (video) vfile == null else full == null
                    if (loading) {
                        val txt = when {
                            dl != null -> (if (video) "视频准备中 " else "原图下载中 ") + "${dl.percent.coerceAtMost(99)}%"
                            else -> if (video) "视频准备中…" else "正在取原图…（缩略图预览）"
                        }
                        Text(
                            txt,
                            fontSize = 11.sp,
                            color = Fg.copy(alpha = 0.72f),
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .statusBarsPadding()
                                .padding(top = 52.dp)
                                .clip(RoundedCornerShape(9.dp))
                                .background(Color(0xB30A0D0C))
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            // 顶栏：关闭 / 文件名 / 页码。渐变从屏幕最顶端开始，一路化到全透明，
            // 浅色图上白字也压得住；不再是一条「上方照片、下方黑条」的硬边。
            AnimatedVisibility(
                visible = chrome,
                enter = fadeIn(tween(160)),
                exit = fadeOut(tween(140)),
                modifier = Modifier.align(Alignment.TopCenter)
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 132.dp)
                        .background(
                            Brush.verticalGradient(
                                0f to Color(0xB8000000),
                                0.32f to Color(0x66000000),
                                0.68f to Color(0x1F000000),
                                1f to Color.Transparent
                            )
                        )
                        .statusBarsPadding()
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .semantics { contentDescription = "关闭" }
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null, onClick = onClose
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Canvas(Modifier.size(13.dp)) {
                                val w = 1.6.dp.toPx()
                                drawLine(Color(0xFFEAF3EF), Offset(0f, 0f), Offset(size.width, size.height), w)
                                drawLine(Color(0xFFEAF3EF), Offset(size.width, 0f), Offset(0f, size.height), w)
                            }
                        }
                        Text(
                            media.getOrNull(pager.currentPage)?.name.orEmpty(),
                            fontSize = 12.sp,
                            color = Color(0xFFEAF3EF),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                        )
                        if (media.size > 1) {
                            Text(
                                "${pager.currentPage + 1} / ${media.size}",
                                fontSize = 11.sp,
                                color = Color(0xB3EAF3EF),
                                modifier = Modifier.padding(horizontal = 8.dp)
                            )
                        }
                    }
                    // 页码点：多张时给一排小点，当前位置实心
                    if (media.size in 2..8) {
                        Row(
                            Modifier.fillMaxWidth().padding(bottom = 8.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            media.indices.forEach { i ->
                                Box(
                                    Modifier
                                        .padding(horizontal = 3.dp)
                                        .size(if (i == pager.currentPage) 6.dp else 4.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (i == pager.currentPage) Color(0xFFEAF3EF)
                                            else Color(0x66EAF3EF)
                                        )
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 预览里的视频：点一下播放/暂停；翻到别的页自动暂停。 */
@Composable
private fun VideoPage(file: java.io.File, active: Boolean) {
    var paused by remember(file.absolutePath) { mutableStateOf(false) }
    val activeNow by rememberUpdatedState(active)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        key(file.absolutePath) {
            AndroidView(
                factory = { ctx ->
                    android.widget.VideoView(ctx).apply {
                        setVideoPath(file.absolutePath)
                        setOnPreparedListener { mp ->
                            mp.isLooping = true
                            // 准备好了就按当前状态决定播不播：翻回来不用再等 update 触发一次
                            if (activeNow && !paused) start()
                        }
                    }
                },
                update = { vv ->
                    if (active && !paused) {
                        if (!vv.isPlaying) vv.start()
                    } else if (vv.isPlaying) {
                        vv.pause()
                    }
                },
                // 离开预览 / 换页销毁时把 MediaPlayer 一起放掉，别让它在后台还占着解码器
                onRelease = { vv -> runCatching { vv.stopPlayback() } },
                modifier = Modifier.fillMaxSize()
            )
        }
        // 透明点击层：不挂 ripple，点一下切播放/暂停
        Box(
            Modifier
                .matchParentSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null, onClick = { paused = !paused }
                )
        )
        if (paused || !active) {
            Box(
                Modifier.size(56.dp).clip(CircleShape).background(Color(0x99000000)),
                contentAlignment = Alignment.Center
            ) {
                Canvas(Modifier.size(20.dp)) {
                    val p = Path().apply {
                        moveTo(size.width * 0.22f, 0f)
                        lineTo(size.width * 0.22f, size.height)
                        lineTo(size.width, size.height * 0.5f)
                        close()
                    }
                    drawPath(p, Color(0xFFF2FBF7))
                }
            }
        }
    }
}

@Composable
private fun VideoPlaceholder(name: String, dl: AttDl?) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        CircularProgressIndicator(Modifier.size(20.dp), Sub, strokeWidth = 2.dp)
        Spacer(Modifier.height(10.dp))
        Text(name, fontSize = 11.sp, color = Sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/* ------------------------------ 小部件 ------------------------------ */

@Composable
private fun SkeletonList() {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // 铺满视口：以前只画 4 张，长屏下面就是一大片空的。
        repeat(12) {
            Box(
                Modifier.fillMaxWidth().height(74.dp)
                    .background(CardSoft, RoundedCornerShape(13.dp))
                    .border(1.dp, LineSoft, RoundedCornerShape(13.dp))
            ) {
                Box(
                    Modifier.padding(start = 15.dp, top = 14.dp)
                        .fillMaxWidth(0.62f).height(13.dp)
                        .background(shimmer(), RoundedCornerShape(4.dp))
                )
            }
        }
    }
}

private fun shimmer(): Brush = Brush.horizontalGradient(
    listOf(Color(0x0DFFFFFF), Color(0x18FFFFFF), Color(0x0DFFFFFF))
)

@Composable
private fun EmptyHint(title: String, detail: String) {
    Box(Modifier.fillMaxWidth().padding(top = 56.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, fontSize = 13.sp, color = Sub, fontWeight = FontWeight.Medium)
            if (detail.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(detail, fontSize = 11.5.sp, color = Faint, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun Banner(message: String, onClose: () -> Unit = {}, inline: Boolean = false) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(
                if (inline) Modifier
                    .padding(horizontal = 18.dp, vertical = 3.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(Color(0xFF2A1A1A))
                else Modifier.background(Color(0xFF2A1A1A))
            )
            .padding(horizontal = if (inline) 13.dp else 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(message, Modifier.weight(1f), fontSize = 11.5.sp, lineHeight = 17.sp, color = Color(0xFFFFB4AC))
        Spacer(Modifier.width(10.dp))
        Text(
            "关闭", fontSize = 11.5.sp, color = Color(0xFFFFB4AC),
            modifier = Modifier.combinedClickable(onClick = onClose).padding(6.dp)
        )
    }
}

@Composable
private fun ConfirmDeleteDialog(preview: String, onCancel: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = Color(0xFF10140F),
        title = { Text("删除这条笔记？", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Fg) },
        text = {
            Text(
                "「$preview」\n\n会移进回收站，不会彻底删掉；桌面端「设置 → 回收站」还能恢复。",
                fontSize = 13.sp, lineHeight = 20.sp, color = Sub
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("移入回收站", fontSize = 13.sp, color = Danger) } },
        dismissButton = { TextButton(onClick = onCancel) { Text("取消", fontSize = 13.sp, color = Sub) } }
    )
}

@Composable
private fun ConfirmPurgeDialog(preview: String, onCancel: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = Color(0xFF10140F),
        title = { Text("彻底删除这条笔记？", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Fg) },
        text = {
            Text(
                "「$preview」\n\n待办和它的附件目录会从 OneDrive 里删掉，删除后无法恢复。",
                fontSize = 13.sp, lineHeight = 20.sp, color = Sub
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("彻底删除", fontSize = 13.sp, color = Danger) } },
        dismissButton = { TextButton(onClick = onCancel) { Text("取消", fontSize = 13.sp, color = Sub) } }
    )
}

/** 清空回收站：一次删掉里面所有笔记，桌面端也是二次确认后再删。 */
@Composable
private fun ConfirmEmptyTrashDialog(count: Int, onCancel: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = Color(0xFF10140F),
        title = { Text("清空回收站？", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Fg) },
        text = {
            Text(
                "里面的 $count 条笔记会从 OneDrive 里彻底删掉，无法恢复。",
                fontSize = 13.sp, lineHeight = 20.sp, color = Sub
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("清空", fontSize = 13.sp, color = Danger) } },
        dismissButton = { TextButton(onClick = onCancel) { Text("取消", fontSize = 13.sp, color = Sub) } }
    )
}

/**
 * 批量「清理」。桌面端没有二次确认（鼠标点错概率低），手机上是手指点小字，
 * 误触代价是整批已完成进回收站，所以这里补一道确认，文案讲清「能恢复」。
 */
@Composable
private fun ConfirmCleanDialog(count: Int, onCancel: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = Color(0xFF10140F),
        title = { Text("清理已完成的笔记？", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Fg) },
        text = {
            Text(
                "「已完成」里的 $count 条会一起移进回收站，之后还能一条条恢复。",
                fontSize = 13.sp, lineHeight = 20.sp, color = Sub
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("清理 $count 条", fontSize = 13.sp, color = Danger) } },
        dismissButton = { TextButton(onClick = onCancel) { Text("取消", fontSize = 13.sp, color = Sub) } }
    )
}

/* ------------------------------ 颜色 ------------------------------ */

/** 点色条弹出的色板：跟桌面端同一套 10 色 + 「不用颜色」。 */
@Composable
private fun ColorPickerDialog(current: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val cur = current.trim().uppercase()
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            color = Color(0xFF10140F),
            shape = RoundedCornerShape(16.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, LineSoft)
        ) {
            Column(Modifier.width(300.dp).padding(horizontal = 18.dp, vertical = 16.dp)) {
                Text("优先级颜色", fontSize = 13.sp, color = Fg, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(3.dp))
                Text(
                    "名字在桌面端「设置 → 优先级」里改，手机上只换颜色。",
                    fontSize = 10.5.sp, color = Faint, lineHeight = 15.sp
                )
                Spacer(Modifier.height(14.dp))

                NOTE_COLORS.chunked(5).forEach { rowColors ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        rowColors.forEach { hex ->
                            val c = colorOf(hex) ?: Faint
                            val sel = cur == hex
                            Box(
                                Modifier
                                    .size(38.dp)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(if (sel) c.copy(alpha = 0.26f) else Color.Transparent)
                                    .border(
                                        if (sel) 1.5.dp else 1.dp,
                                        if (sel) c else LineSoft,
                                        RoundedCornerShape(9.dp)
                                    )
                                    .combinedClickable(onClick = { onPick(hex) }),
                                contentAlignment = Alignment.Center
                            ) {
                                Box(Modifier.size(18.dp).background(c, RoundedCornerShape(4.dp)))
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }

                Row(
                    Modifier.fillMaxWidth().padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "不用颜色",
                        fontSize = 12.sp,
                        color = if (cur.isBlank()) Accent else Sub,
                        modifier = Modifier
                            .weight(1f)
                            .combinedClickable(onClick = { onPick("") })
                            .padding(vertical = 8.dp)
                    )
                    Text(
                        "取消",
                        fontSize = 12.sp,
                        color = Faint,
                        modifier = Modifier
                            .combinedClickable(onClick = onDismiss)
                            .padding(8.dp)
                    )
                }
            }
        }
    }
}

/* ------------------------------ 回收站 ------------------------------ */

/** 回收站里的一个附件：带上它原来挂在哪条待办上（恢复时要用）。 */
internal data class TrashAtt(val note: Note, val att: Att)

/** 回收站页：笔记按 status≥2 列，附件按各笔记的 removed 数组汇总。 */
@Composable
private fun TrashPage(
    notes: List<Note>,
    atts: List<TrashAtt>,
    busy: Boolean,
    onClose: () -> Unit,
    onRestore: (Note) -> Unit,
    onRestoreAtt: (Note, Att) -> Unit,
    onPurgeAtt: (Note, Att) -> Unit,
    onPurge: (Note) -> Unit,
    onEmpty: () -> Unit
) {
    BackHandler { onClose() }
    Box(Modifier.fillMaxSize().background(Bg).safeDrawingPadding()) {
        // 兜底吃掉空白区域的点击：否则回收站空态点到卡片位置会穿透到下面的列表（实测会误开预览/色板）
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) { awaitPointerEventScope { while (true) { awaitPointerEvent().changes.forEach { it.consume() } } } }
        )
        Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onClose, contentPadding = PaddingValues(horizontal = 10.dp)) {
                Text("‹ 返回", fontSize = 12.5.sp, color = Accent)
            }
            Text("回收站", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Fg)
            Spacer(Modifier.width(8.dp))
            Text(
                buildString {
                    append("${notes.size} 条")
                    if (atts.isNotEmpty()) append(" · ${atts.size} 个附件")
                },
                fontSize = 10.5.sp, color = Faint
            )
            Spacer(Modifier.weight(1f))
            // 桌面端回收站面板底下也有这颗「清空回收站」
            if (notes.isNotEmpty() || atts.isNotEmpty()) {
                FootAction("清空", danger = true) { if (!busy) onEmpty() }
            }
        }

        if (notes.isEmpty() && atts.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                EmptyHint("回收站是空的", "删掉的待办和附件先进这里，可以恢复或彻底删除。")
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 6.dp, bottom = 24.dp)
            ) {
                if (notes.isNotEmpty()) {
                    item(key = "hd-notes") {
                        SectionHint("待办 ${notes.size} 条")
                    }
                    items(notes, key = { it.itemId }) { n ->
                        TrashRow(n, busy, onRestore = { onRestore(n) }, onPurge = { onPurge(n) })
                    }
                }
                if (atts.isNotEmpty()) {
                    item(key = "hd-atts") {
                        SectionHint("附件 ${atts.size} 个 · 文件还在，恢复后原样挂回待办")
                    }
                    items(atts, key = { it.note.itemId + "/" + it.att.name }) { t ->
                        TrashAttRow(
                            t, busy,
                            onRestore = { onRestoreAtt(t.note, t.att) },
                            onPurge = { onPurgeAtt(t.note, t.att) }
                        )
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun SectionHint(text: String) {
    Text(
        text,
        fontSize = 10.5.sp,
        color = Faint,
        modifier = Modifier.padding(start = 2.dp, top = 12.dp, bottom = 6.dp)
    )
}

/** 回收站里的附件行：文件名 + 来自哪条待办 + 删除时间，右边恢复 / 彻底删除。 */
@Composable
private fun TrashAttRow(t: TrashAtt, busy: Boolean, onRestore: () -> Unit, onPurge: () -> Unit) {
    val host = t.note.display.ifBlank { t.note.text }.replace('\n', ' ').trim()
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(CardDone)
            .border(1.dp, LineFaint, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                t.att.name.ifBlank { "附件" },
                fontSize = 13.sp,
                color = Fg.copy(alpha = 0.9f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(3.dp))
            Text(
                (if (host.isBlank()) "来自一条只有附件的待办" else "来自「$host」") +
                    " · 删于 " + stamp(if (t.att.removedAt > 0) t.att.removedAt else t.note.updated),
                fontSize = 10.5.sp,
                color = Faint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(8.dp))
        FootAction("恢复") { if (!busy) onRestore() }
        FootAction("彻底删除", danger = true) { if (!busy) onPurge() }
    }
}

@Composable
private fun TrashRow(note: Note, busy: Boolean, onRestore: () -> Unit, onPurge: () -> Unit) {
    val body = note.display.ifBlank { note.text }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(CardDone)
            .border(1.dp, LineFaint, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 11.dp)
    ) {
        Text(
            if (body.isBlank()) "（空笔记）" else body,
            fontSize = 13.5.sp,
            lineHeight = 20.5.sp,
            color = Sub,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "删于 " + stamp(note.updated),
                fontSize = 11.sp,
                color = Faint.copy(alpha = 0.8f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            FootAction("恢复") { if (!busy) onRestore() }
            FootAction("彻底删除", danger = true) { if (!busy) onPurge() }
        }
    }
}

/**
 * App 内链接查看器（设置里选「在 App 内打开链接」时走这里）。
 * 整屏 Dialog + WebView，自带返回条；系统返回键先关它，不会直接退出 App。
 * onRelease 里 destroy()：这样来回开十几次也不会攒住 Activity。
 */
@Composable
private fun LinkViewer(url: String, onClose: () -> Unit) {
    BackHandler { onClose() }
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Box(Modifier.fillMaxSize().background(Bg).safeDrawingPadding()) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .padding(start = 4.dp, end = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "‹ 关闭",
                        fontSize = 13.5.sp,
                        color = Accent,
                        modifier = Modifier
                            .combinedClickable(onClick = onClose)
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        Uri.parse(url).host ?: "",
                        fontSize = 11.sp,
                        color = Sub,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                HorizontalDivider(color = LineFaint)
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        android.webkit.WebView(ctx).apply {
                            setBackgroundColor(android.graphics.Color.parseColor("#060606"))
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.loadWithOverviewMode = true
                            settings.useWideViewPort = true
                            webViewClient = object : android.webkit.WebViewClient() {
                                // 站内跳转留在查看器里；tel:/mailto: 这类交给系统
                                override fun shouldOverrideUrlLoading(
                                    view: android.webkit.WebView,
                                    request: android.webkit.WebResourceRequest
                                ): Boolean {
                                    val u = request.url
                                    return !(u.scheme == "http" || u.scheme == "https")
                                }
                            }
                            loadUrl(url)
                        }
                    },
                    onRelease = { it.stopLoading(); it.destroy() }
                )
            }
        }
    }
}

/* ------------------------------ 文本与图片 ------------------------------ */

/**
 * mdLite 的结果缓存（LRU 60 条）。
 * LazyColumn 在滑动/「回到顶部」这类长距离滚动里每帧都要新建一批卡片，
 * 每张卡首次组合都会走一遍 Markdown 解析（逐行正则）——这是滚动时最贵的一步。
 * 缓存后同一张卡来回滑只是取对象，不再重复解析。
 */
private val mdCache = object : LinkedHashMap<String, AnnotatedString>(32, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AnnotatedString>?): Boolean =
        size > 60
}

private fun mdCached(raw: String, query: String): AnnotatedString {
    // 主题代数进 key：切主题后旧缓存（烘着上一套强调色）自动失效
    val key = raw + "\u0000" + query + "\u0000" + ThemeEpoch
    synchronized(mdCache) {
        mdCache[key]?.let { return it }
        return mdLite(raw, query).also { mdCache[key] = it }
    }
}

/**
 * 卡片正文按桌面端 .text.md 的口径做「够用就好」的 Markdown：
 * 标题加粗放大、列表补圆点、粗体/代码去记号；搜索时改成纯文本并高亮命中词。
 */
private fun mdLite(raw: String, query: String): AnnotatedString {
    val src = raw.replace("\r\n", "\n")
    if (src.isBlank()) return AnnotatedString("（空笔记）")
    val q = query.trim()
    return buildAnnotatedString {
        val lines = src.split('\n')
        lines.forEachIndexed { index, rawLine ->
            var line = rawLine
            var heading = false
            var small = false

            val h = Regex("^(#{1,6})\\s+(.*)$").find(line)
            if (h != null) {
                line = h.groupValues[2]
                heading = true
                small = h.groupValues[1].length >= 4
            } else {
                val li = Regex("^\\s*([-*+])\\s+(.*)$").find(line)
                if (li != null) {
                    append("·  ")
                    line = li.groupValues[2]
                } else {
                    val num = Regex("^\\s*(\\d+\\.)\\s+(.*)$").find(line)
                    if (num != null) {
                        append(num.groupValues[1] + "  ")
                        line = num.groupValues[2]
                    }
                }
            }

            val text = stripInlineMarks(line)
            if (q.isEmpty() && heading) {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, fontSize = (if (small) 14.5f else 16f).sp)) {
                    appendPlain(text, q)
                }
            } else {
                appendPlain(text, q)
            }
            if (index != lines.lastIndex) append("\n")
        }
    }
}

private fun stripInlineMarks(text: String): String {
    var t = text
    // 图片丢掉；链接只留可见文字（桌面端渲染态就是「标题 + 链接」两行）
    t = Regex("!\\[(.*?)]\\(.*?\\)").replace(t, "")
    t = Regex("\\[(.*?)]\\((.*?)\\)").replace(t) { m ->
        m.groupValues[1].ifBlank { m.groupValues[2] }
    }
    t = Regex("\\*\\*(.+?)\\*\\*").replace(t, "$1")
    t = Regex("__(.+?)__").replace(t, "$1")
    t = t.replace("`", "")
    t = Regex("^>\\s?").replace(t, "")
    return t
}

/** 追加文本：搜索时给命中片段打底色；平时把 http(s) 链接染成主色（桌面端 md 链接就是 accent）。 */
private fun AnnotatedString.Builder.appendPlain(text: String, q: String) {
    if (text.isEmpty()) return
    if (q.isNotEmpty()) {
        var i = 0
        while (i < text.length) {
            val idx = text.indexOf(q, i, ignoreCase = true)
            if (idx < 0) {
                append(text.substring(i))
                break
            }
            if (idx > i) append(text.substring(i, idx))
            withStyle(SpanStyle(background = Accent.copy(alpha = 0.26f), color = Fg)) {
                append(text.substring(idx, minOf(text.length, idx + q.length)))
            }
            i = idx + q.length
        }
        return
    }
    // 链接不再是「染个色」的死文字：挂 LinkAnnotation.Clickable，点它就走宿主
    // （系统浏览器 / App 内 WebView，由设置决定）。Text 自己只吃「点在链接上」那一下，
    // 卡片其它区域的点击/双击/长按照旧落到外层手势 —— 不会因为正文可点就整块失灵。
    val url = Regex("https?://[\\x21-\\x7E]+")
    var i = 0
    url.findAll(text).forEach { m ->
        if (m.range.first > i) append(text.substring(i, m.range.first))
        val href = m.value
        withLink(
            LinkAnnotation.Clickable(
                tag = "url",
                styles = TextLinkStyles(style = SpanStyle(color = Accent.copy(alpha = 0.86f))),
                linkInteractionListener = { LinkHandler?.invoke(href) }
            )
        ) { append(href) }
        i = m.range.last + 1
    }
    if (i < text.length) append(text.substring(i))
}

private fun decode(bytes: ByteArray, sample: Int = 1): ImageBitmap? = runCatching {
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    (BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        ?: BitmapFactory.decodeByteArray(bytes, 0, bytes.size))?.asImageBitmap()
}.getOrNull()

internal fun sizeLabel(bytes: Long): String = when {
    bytes <= 0L -> ""
    bytes < 1024L -> "${bytes}B"
    bytes < 1024L * 1024L -> "${bytes / 1024L}KB"
    else -> String.format(Locale.CHINA, "%.1fMB", bytes / 1048576.0)
}

/** 超过确认线的附件：先说清多大，再决定下不下。 */
@Composable
private fun ConfirmDownloadDialog(name: String, size: Long, onCancel: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = Color(0xFF10140F),
        title = { Text("这个文件比较大，要下载吗？", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Fg) },
        text = {
            Text(
                "「" + name + "」约 " + (size / 1024 / 1024) + "MB，超过 200MB。" +
                    "下载会走流量、也会占手机空间；下到一半可以取消，取消后这部分缓存会删掉。",
                fontSize = 13.sp, lineHeight = 20.sp, color = Sub
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("下载", fontSize = 13.sp, color = Accent) } },
        dismissButton = { TextButton(onClick = onCancel) { Text("取消", fontSize = 13.sp, color = Sub) } }
    )
}








