# 随记 Android 0.8.3 代码审查

审查范围：`app/src/main/java/com/weiai/suiji/` 全部 Kotlin 源码、Manifest、Gradle 配置，以及与桌面端 `src2/web`、`src2/Core/Store.cs` 的数据契约。
维度：架构、数据契约、并发、错误与边界、UI 交互、可维护性。
结论：**0.4.0 时那 6 个会丢数据的问题都已闭环**；0.6.x 五轮改版之后，手机端与桌面端在「界面结构 / 交互语义 / 数据格式」三层已基本对齐，`sort` 与「分享进来」两条链路补齐；剩下三类：少数功能没搬、几处只能靠约定维持的兼容点、debug 签名。

---

## 一、架构（现状）

```
MainActivity（状态机 + 所有写操作的编排）
├── NotesRepo（数据层：解析/缓存/写入，纯同步，调用方负责切 IO）
│   └── GraphClient（极简 Graph：只做 OneDrive 文件读写）
├── OAuthManager + RedirectActivity（自研 OAuth2 + PKCE）
└── Ui.kt（全部 Compose 界面，单栏）
```

- 状态全在 `MainActivity` 的 `mutableStateOf` 里，Compose 直接读，没有 ViewModel。单人自用、单 Activity，这个规模下是合理的：没有跨页面共享状态的需求，引 ViewModel 只会多一层间接。
- 所有网络写操作都走 `scope.launch { busy = true … }`，UI 侧统一按 `busy` 置灰，不会出现「点了没反应也不知道在跑」。
- `NotesRepo` 每个写方法都是「读一条 note 的 rawJson → 改一两个字段 → 整份 PUT → 写回缓存」。字段级改动集中在一个文件，桌面端字段增删时只需改 `parseNote` / `mutate`。

## 二、数据契约（与桌面端共用一份 json）

`id / text / color / status / created / updated / atts / sort / pinned / display`，手机端只碰其中必要的字段：

- 编辑：只改 `text / updated / display`，其余原样回写（`update()`）。
- 置顶：只改 `pinned`，不动 `updated`（对齐桌面「置顶不是编辑」）。
- 完成 / 设状态：改 `status / updated`，`status != 0` 时清 `pinned`（对齐 `Store.SetStatus`）。
- 颜色：只改 `color`（`#RRGGBB`，空串=不用颜色）。
- 删除：`status = 2`（进回收站，文件仍在 notes 里）；彻底删除才 `DELETE` + 往 `deleted/{id}.json` 写墓碑。
- 附件：`atts[]` 的 `id/kind/orig/stored/size/linked`，实体在 `blobs/{noteId}/{原文件名}`；`stored` 存绝对路径，手机端读时取末段作文件名。
- 排序：只写 `sort`，不动 `updated`、不改 `display`（对齐 `Store.ApplyOrder`：`Sort = now + count + 10 - i`，桌面只在拖动后重排一轮）。手机端不照抄这个公式，而是优先在邻居 `sort` 之间插值，省掉整区重写。

**唯一靠约定维持的地方**：手机端不知道电脑端数据目录的绝对路径，新增附件时按默认根
`C:\Users\weiai\OneDrive\文档\数据\随记` 拼 `stored`。桌面端启动时的 `RepointBlobs`
会按「`blobs\{noteId}\文件名`」校正，所以换目录/换机器也不会永久失效；
但如果哪天桌面端删掉了这个兜底逻辑，手机上传的附件在桌面端会显示成「缺失」。

## 三、并发与一致性

| 场景 | 处理 |
| --- | --- |
| 列表加载与写操作互相覆盖 | `loadJob` 互斥；保存前先 `cancel` 在飞的加载，避免旧快照把新内容盖回去 |
| 多设备同时改一条 | 写入带 `If-Match`，412 → 提示并重新拉取；撤销/恢复类写入 `force` 覆盖（`PUT /content` 偶尔回空体，eTag 回退会导致撤销静默失败） |
| 批量操作 | 逐条写，一条失败不影响其余，最后按成功/失败分别提示 |
| 多张图片同时上传 | `uploadLock`（Mutex）串行：「读 json → 改 atts → 整份 PUT」并发会互相覆盖、丢附件 |
| 拖动排序落库 | 先本地重排（界面即时正确），再按「最长相同前缀/后缀」算移位窗口，只写真正动过的那几条；每批 6 条并发，失败给横幅并保留本地顺序 |
| 分享进来（文字） | 本地状态，不等网络：`composerPrefill + composerPrefillToken` 一对状态，`LaunchedEffect(token)` 消费一次，重复分享同一段文字也会重新落一次 |
| 分享进来（文件） | 等 `graph`/目录 id 齐了才落地（`maybeApplyShare` 在 `refresh` 收尾补一次重试）；落地后 `sharedPayload` 立刻清空，避免重复建笔记 |
| 附件写入顺序 | 先传实体、再写 json。反序会让桌面端看到指向空文件的附件 |
| 长列表分页 | 每 60 条递增 `limit`，滚到倒数第 8 条时提前加载 |

## 四、错误与边界（逐条都有实测或明确取舍）

- 401 → 强刷 token 重试一次，仍失败回登录页；403 → 提示补 `Files.ReadWrite`；429/503 → 按 `Retry-After` 退避两次。
- 目录 id 失效（404）→ 清缓存自愈一次，`folderIdReloaded` 防死循环。
- 附件下载 > 200MB 拦截（0.8.0）；下载是流式的（`.part` + 64KB 缓冲 + 长度校验后改名），内存不随文件变大。上传仍是 30MB：`readPicked` 把整份读进 `ByteArray`，那是真内存限制，不是文案保守。
- 附件读不到 / 空文件 / 云端 blobs 目录没解析出来：分别给不同文案，不吞成「未知错误」。
- 文件名含 `\ / : * ? " < > |` 或控制字符 → 换成 `_`；超长 → 截断并保留扩展名；同名 → 加 `(2)`。
- 删除附件时实体已不在（404）→ 照样摘 json 引用，不留「缺失」状态。
- 回收站清空：逐条 purge，失败的留在回收站可重试。
- 空笔记（有 77 条 `display` 是 null）、超长正文（卡片 15 行截断）、极窄屏（393dp）、横屏都过了一遍。
- 分享：`EXTRA_TEXT` 空则读 `EXTRA_HTML_TEXT`；正文截断 20000 字；流数组 `take(9)`；`content://` 与 `file://` 两种 scheme 分别用 ContentResolver / FileInputStream；分发名取不到就退回 uri 末段、再退回「随记-时间戳.扩展名」；读不到 / 空文件 / blobs 目录没解析出来各有独立文案；分享时正停在编辑页则不打断、不丢草稿。
- 拖动排序（0.7.0 重写后）：拖中禁用整卡点击、页脚动作、色条与图钉热区；跨区拖动回原位；**列表 key 统一 `itemId`**（同一列表里混用位置 key 会整表重建、把手势节点销毁）；手势 `pointerInput(Unit)` 常驻，三个回调都过 `rememberUpdatedState`（`sortMode`/`sections` 是参数不是 State，否则读到首帧旧值）；`recomputeTarget` 找相邻格按 key 不按下标（第 0 格是 composer，`visibleItemsInfo` 是否含它不确定）。

## 五、UI 与交互（对齐桌面端的部分）

单栏 `SlimBar + Composer + LazyColumn`；卡片外 18dp 方圈、卡内 3.5dp 色条、右上图钉、页脚「建 … · 编辑 · 删除」；
右下两颗玻璃圆钮（回到顶部 / 跳到已完成，位置 18dp / 78dp，滚动 140px 后出现，多选时隐藏）；
底部批量条（已选 / 全选 / 清理 / 待办 / 已办 / 颜色 / 删除 / 退出）；回收站页与清空确认；色板 10 色；附件上传与删除；
排序模式（顶部「取消 / 完成」+ 提示语，长按即拎起，动作层收起）；系统分享入口（文字进输入框 / 文件建笔记带附件）。

**刻意保留的差异**（都有理由，不是「另做一套」）：

1. **点正文 = 只读预览，「编辑」才进编辑态**。桌面是卡片内 contenteditable；手机上让键盘在 LazyColumn 里弹出来会把卡片挤变形、滚动位置乱跳。这是目前与桌面端**最大的交互差异**，要求完全一致需要重做这一块。
2. **长按两种语义**：0.7.0 起「长按 + 拖」= 直接进排序拎起，长按不动抬手 = 动作层。动作层里仍保留「调整顺序」，给习惯旧路径的人。
3. **批量「清理」加二次确认**：桌面没有（鼠标点错概率低），手机上一颗小字点错就是整批进回收站。
4. **附件上传入口在预览页底部**（桌面是拖拽进卡片），另外补了一条桌面端没有的入口：系统「分享 → 随记」（0.6.5）。
5. **分享进来的纯文字不自动保存**：桌面端没有对应场景；手机上直接落库会造出一堆「只有一条链接」的笔记，所以落进输入框等确认。

### 双端参数对照表（改任一端前先查这里）

同一个交互在两端各写了一遍（桌面 WebView2 + JS、手机 Compose），参数靠人工对齐。
下表是 2026-12-09 从源码实测 grep 出来的值，改之前先对一眼，别凭感觉调：

| 参数 | 桌面（`src2/web/`） | Android（`Ui.kt`） | 关系 |
|---|---|---|---|
| 卡片圆角 | `border-radius:13px`（`style.css` 的 `.note`） | `RoundedCornerShape(13.dp)` | 一致 |
| 让位动画 | Sortable `animation:560`（`app.js:3135`）；超高卡（>320px）用 760 | `tween(420)`（`Ui.kt:1274`） | **有意不同**：手机上跟手优先，压到 420 |
| 边缘提示色 | `#FF6F61`（`style.css:10`、`app.js:1582` 的 `EDGE_COLORS[0]`） | `EdgeWarn = Color(0xFFFF6F61)`（`Ui.kt:243`） | 一致 |
| 贴边启动延迟 | `EDGE_HOLD_MS = 120`（`app.js:725`）：指针在触发区待够 120ms 才滚 | 手指停在上下 90px 内即滚（`Ui.kt:1621`） | 判据不同 |
| 贴边滚动速度 | **px/秒**：`_scrollVel`（`app.js:657`），带 `_scrollVel += (target - _scrollVel) * k` 平滑 | **px/帧**：24→44（`Ui.kt:1621`） | ⚠️ **单位不同，数字不能照抄** |
| 跨区禁止提示 | `box-shadow 0 0 0 1.5px rgb(214,96,96) .9` | `1.5dp Color(0xE6D66060)`（`Ui.kt:2156`） | 一致（#D66060） |
| 卡片左侧色条 | `top:clamp(38px, …)` / `bottom:min(28px, …)`，宽 4px（`.note .bar`） | 不跟随（v2851.13 只改桌面） | 桌面单独调过 |

**最危险的是贴边滚动速度**：桌面写的是「每秒多少像素」，Android 写的是「每帧多少像素」。
60fps 下 44px/帧 ≈ 2640px/s，和桌面同一个数字完全不是一回事 —— 照抄数字等于手机端飞出去。

**验证手法**（两端都不能只靠肉眼）：

- 桌面：`bridge.log` 里的 `dbg` 行带拖动落点和边界数字，一次拖动 3~4 行。
- Android：`adb shell screenrecord` 在设备端单条 shell 里同步录屏 + 手势，再 `ffmpeg fps=20` 抽帧、按列扫亮度跳变量动画；`screencap` 单帧延迟 200~600ms，量不出中间态。

## 六、仍未闭环（按优先级）

1. **按优先级筛选的 chip 条**：桌面 chip 文案来自本地 `labels.json`，手机读不到；要做需桌面端先把 labels 同步到 `文档/数据/随记/labels.json`（属于桌面端改动）。
2. **离线编辑队列**：现在离线只能看缓存，不能改。
3. **分片上传**：>30MB 附件只能去桌面端拖。
4. **分享出去**：只做了「分享进来」；把笔记/附件分享到别的 App 还没做。
5. **`SEND_MULTIPLE` 多选分享**：代码按 uri 数组处理（最多 9 个），但 adb 的 `am` 传不了数组，只做了单发实测。
6. **debug 签名**：自用够，上架需正式签名并重登 SHA1。
7. **只验证过平板**（24018RPACC），手机（小米 15 Pro）从未真机跑过；窄屏是在平板上用 `wm size/density` 模拟的。

## 七、可维护性备注

- `Ui.kt` 约 2200 行、`MainActivity.kt` 约 1250 行，是「整份重写 UI」的代价。卡片/行/对话框的样式各写一遍，拆成 `theme / components / pages` 会更好，但当前规模还读得动，暂不动。
- 拖动排序那套（itemId key + 拖动中就地改顺序 + 叠加层 + 独立自动滚协程）是 Compose 里最脆的一段：任何「给 LazyColumn 排序/加动画」的改动都要先回平板拖一遍（矮卡跨高卡、高卡跨矮卡各一次），`_h0/_h3/_h7`（矮卡上跨）与 `_k4/_k6`（高卡下跨）是 0.8.0 的对照基准，`_v064-14/_v064-24` 是老基准。
- `SuijiApp` 的参数已经 40 多个（回调全从 MainActivity 传下来）。再往上加就该收成一个 `Actions` 数据类，或引入轻量事件总线。
- 桌面端 `src2/web/app.js` 是只读参照，任何「手机端怎么显示」的问题以它为准；改桌面端前先确认不会影响手机端读 json。

## 八、0.7.x 改动复核（2026-12-07）

- 首屏：`NotesRepo.load()` 改成「先缓存后网络 + Channel 分片回吐」，回调回主线程写状态；`$batch` 该租户串行（20 条约 20s），已弃用但保留 `downloadTexts` 备案。
- 拖动（0.8.0 二次重写）：拖动中**就地改 `dragList` 顺序**——按手指带着的卡片中心数出插入位（`recomputeTarget` 幂等，不依赖上一帧状态），`removeAt/add` 搬过去；被拖那张 `alpha(0)` 占着自己要落的那一格，这一格就是空档，高度天然等于它，别人按各自高度重排，**没有任何位移补偿**（`shift`/`animateFloatAsState`/`dragResidual`/`dragTopAbs` 这些历史包袱全部删掉了）。
- 跟手的那一份画在外层 `Box` 的叠加层：`offset { IntOffset(0, (fingerY - grabOff).roundToInt()) }`，`fingerY` 只累加手指 dy，**不读列表布局**（所以列表贴边滚动、重排、输入框收起都不漂）；实底 `#111` + 圆角 13dp + 22dp 阴影 + 放大 1.5%。
- 同区限制在 `beginDrag` 里一次算成 `zoneLo/zoneHi`，`recomputeTarget` 把插入位 `coerceIn` 进去，跨区越不过去。
- 已知边界（已接受）：跟手卡与相邻卡必然有重叠（一张浮在另一张上面），靠阴影和实底读作「浮起」，不再当作对齐缺陷。
- 保存链路实测：拖动后点「完成」→ 云端 `sort` 写入（`49d1eff9` 与 `c9c127dd` 互换再换回，顺序回到 `_order-before.json`）；「取消」不动云端。注意：松手后第一次点「完成」偶尔会吞掉（疑似落位/重组期间吃点击），再点一次即生效，暂未深挖。
- 仍需注意：`applyOrder` 里「`ordered` 与 `notes` 三区数量不等时 `continue`」的边界（并发增删）只做过代码阅读，未构造用例。
## 九、0.8.1 改动复核（2026-12-07）

- 让位动画：每行统一 `Modifier.animateItem(placementSpec = tween(560, CubicBezierEasing(.25,.46,.45,.94)))`，与桌面 SortableJS 的 `animation:560` 同曲线；旧的「排序中不加动画」分支已删，所以无需再为排序态单独分支。
- 幽灵占位：被拖那张用 `drawBehind` 画 accent 9% 实底 + 1.5dp 42% 虚线（6dp/5dp）+ 13dp 圆角，内容包 `Box(Modifier.alpha(0))`；对应桌面 `.note.ghost`。
- 边缘红提示：`edgeHint` 三态，判据同桌面 `updateLimitHint`（进 24px 带 **或** 卡边顶到边界，**且** 该方向滚到头）；96dp 垂直渐变 + 贴边 2dp 实线 + 1.6s 呼吸，`EdgeWarn #FF6F61`。
- 验证手法（可复现）：`adb shell 'screenrecord ... & sleep 1.6; input motionevent DOWN/MOVE...'` 在设备端单条 shell 里同步录屏与手势，再用 ffmpeg `fps=20` 抽帧、按 `x=130` 列扫亮度跳变读卡片上沿——本次读到 630→610 跨 9 帧的缓动过程。单靠 `screencap` 抓帧太慢（约 200–400ms 延迟）会在动画结束后才成帧，量不出中间态，别用它判动画真假。
- 图标：Manifest 与 5 档 mipmap 均改名 `ic_suiji*`，`aapt2 dump badging` 已指向新资源，系统设置页/ dock 图标正确；**首页文件夹里的快捷方式仍是机器人占位**，属启动器数据库旧位图，改名与重装都不刷新，需用户删掉该快捷方式重拖或重启平板。这与 APK 无关，不要再往资源上改。
- 未实现（下一步）：桌面 `updateOutZoneHint` 的「跨区时跟手卡变淡 + 禁止标记」，安卓端目前只是越不过去、没有视觉提示；用户原话是「比如说」，说明后面还会点名更多细节，改之前先回 `src2/web` 查真实参数，别凭感觉调。

## 十、0.8.2（2026-12-07）

- 跨区提示 `outZone` 用的是「目标位落在本区外」这一判据，与 `coerceIn` 落地判定同源，因此不会出现「提示说放不了、结果却放进去了」。不要为了对齐桌面再改成按 zone 矩形相交判断——那需要把三区的上下沿算出来，卡高不一致时会和落地判定分叉。
- 红圈与「放不了这里」刻意画在变淡层之外（全不透明）。桌面是 `opacity:.42` 父层里放 `::after`，触摸屏上 42% 的红字基本看不见，这里属于有意偏离。
- 验证位置：待办区末尾 / 已完成区头（`from-tablet-002-edited` 是第一张已完成卡）。改拖动相关代码后，除了矮卡跨高卡（`_h3/_h7`）与高卡跨矮卡（`_k4/_k6`），还要在这处交界各拖一次向上/向下，确认红圈出现且抬手后落回本区。
- 图标闭环记录：`install -r` 与改资源名都无法刷新启动器旧位图，**卸载后重装**才行；卸载虽清应用数据，但 HyperOS 会从云备份恢复 token 与数据，实测重装即已登录。

## 十一、0.8.3（2026-12-07）

- 落位动画（`settling` + `Animatable dropY`）期间必须保持 `dragKey` 非空，否则那一帧浮卡会被回收、原卡直接冒出来；清理 `dragKey/dragFrom` 一律放在动画结束之后。若以后要在落位途中响应「取消」，得先 `dropY.stop()` 再清状态，不能只清 `dragKey`。
- `floatLift` 与 `settling` 绑在一起（落位时归零），这样交接时缩放和阴影已经收回，不会看到「变小一下」。
- 乐观更新只动了 `toggleDone` / `togglePin` 两处；`trash` / `restore` / 批量操作仍是「写完再改」，因为它们的失败语义更重（删错、批量混合状态），暂不乐观。要扩的时候注意：回滚用的是操作前的 `notes` 整份快照，若期间有并发 `refresh` 完成，回滚会覆盖新数据——现在靠「单用户 + 手动触发刷新」避开，不是真正安全。
- 提示条不要再退回 `SnackbarDuration.Long`：那是 10 秒，且 Material Snackbar 默认撑满底边，会压住卡片左右两侧的置顶/完成圆钮。要改时长只能走 `Indefinite + delay`。
- 验证手法补充：完成/置顶这类「点了就换区」的时序，用 `input tap` + 连续 `screencap` 记录两帧间隔时间即可判定是否等网络（screencap 本身 300–600ms，够区分「立刻」和「等一次往返」）。
