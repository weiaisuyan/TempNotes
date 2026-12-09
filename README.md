# 随记 · TempNotes

Windows 桌面临时笔记工具。WPF + WebView2 外壳，界面全部用 HTML/CSS/JS。

随手记一条，拖一拖排顺序，拖完划掉。没有账户、没有云、没有同步服务器 —— 数据就是你指定的一个文件夹。

## 功能

- **待办 + 已完成双区**，拖动排序、跨区拖动（跨区松手按方向落到本区与目标区相邻的一侧）
- **附件**：图片 / 视频 / 文档，缩略图网格、彩色标记、删除角标
- **拖文件进来**：资源管理器直接拖，落到卡片或输入框
- **拖文字 / 链接进来**：从网页、记事本、Word 选中文字或链接拖进来，落卡片上追加、落空白处新建
- **粘贴链接自动转 Markdown**：整段粘贴只是一条链接时，自动落成 `[标题](链接)`
- **回收站**：软删除，可还原，清空后物理删除
- **搜索过滤**：顶部输入框，拖动排序在筛选态下也正确
- **批量编辑**：多选、批量改色 / 删除 / 移动
- **16 套配色**（深色为主），窗口置顶 / 开机自启 / 收进托盘
- **数据目录可换**：指向 OneDrive 文件夹即可双机共用；一条笔记一个文件，删除用墓碑表达，目录一变就自动重绘
- **本地优先**：所有数据都是本地 JSON + 文件，无网络请求

## 技术栈

| 层 | 技术 |
|---|---|
| 外壳 | WPF (.NET Framework 4.8, x64) |
| 界面 | HTML + CSS + 原生 JS（无框架） |
| 内嵌浏览器 | Microsoft Edge WebView2 |
| 拖动排序 | SortableJS（forceFallback 模式） |

## 编译

需要 x64 的 MSBuild。`build.ps1` 会自动按这个顺序找，找不到才报错：

1. Visual Studio 自带的（2019 / 2022 / VS 2026 的 `18\Community`）
2. `.NET Framework 4.x` 自带的 `C:\Windows\Microsoft.NET\Framework64\v4.0.30319\MSBuild.exe`

**本机实测**：VS 2026 Community 装了但没装 MSBuild 组件，实际走的是第 2 条；
产物一样正常（只有 `MSB3644` 警告，引用程序集回落到 `_refs\build\`）。
所以「没装 Visual Studio 也能编译」是真的，第 2 条兜底不能删。

```powershell
cd E:\AI\项目\随记
.\build.ps1          # 只构建 → src2\bin\Release\随记.exe
.\build.ps1 -Deploy  # 构建 + 部署到本机安装目录并重启
```

产物 `src2\bin\Release\随记.exe`。脚本自动找 MSBuild，并优先用 `_refs\build\` 当
`TargetFrameworkRootPath`（本机没装 .NET Framework 4.8 Developer Pack，缺了会报 `MSB3644`）。

**关于 `_refs\`**：仓库不含它（111MB 的 .NET Framework 4.8 引用程序集，已 gitignore）。
新机器上把 `Microsoft.NETFramework.ReferenceAssemblies.net48` 解压到 `_refs\build\`，
或者直接装 .NET Framework 4.8 Developer Pack。

**前端**：`src2\web\` 是唯一来源，编译时作为资源打进输出目录；部署目录里的 `web\` 由
`build.ps1 -Deploy` 一并覆盖。仓库根原来的 `web\` 已归档到 `_archive\web-旧副本-20261130`，
不参与构建——改前端只改 `src2\web\`。

## 数据

数据根由安装目录的 `root.txt` 决定（首次启动时指定，之后在设置里改），当前两台都指向
`C:\Users\weiai\OneDrive\文档\数据\随记`。

```
notes/<id>.json     一条笔记一个文件（v2810 起）
deleted/<id>.json   删除墓碑，记录"这条在哪一刻被删了"
backup/             启动时自动备份，保留 7 份
blobs/<id>/         附件原文件
thumbs/             缩略图
settings.json       配色、置顶、开机自启等
```

**为什么一条一个文件**：双机共用一个 OneDrive 目录时，单文件 `notes.json` 是两台机器同时写同一份，
本质上是竞态。拆成一条一个文件后，冲突范围从"整个库"缩到"同一条笔记"，写盘也只写真正改过的那几条。

**合并规则**：按 `id` 比对，取 `updated` 更新的一方；`deleted/` 里有墓碑且删除时间不早于该条 `updated` 的，
两个端都会把它删掉（旧版做不到，删除会"复活"）。

**升级**：首次用 v2810 打开旧数据目录时，会自动把 `notes.json` 拆成 `notes/<id>.json`，
原文件改名 `notes.json.migrated-<时间戳>` 留档，不删。

**实时**：程序盯着数据根目录（含 `notes/`、`deleted/` 子目录），另一台改了目录，这边立刻合并重绘，不用重启；
监听万一失聪还有 1 秒兜底轮询（窗口最小化时降到 5 秒）。你正在打字、拖卡片、输入法组词时，重绘会自动推迟到松手/失焦之后。

## 版本记录

完整版本历史见 **[CHANGELOG.md](CHANGELOG.md)**（v2795 及更早见 `versions/` 快照说明）。

发版只改 `CHANGELOG.md`，README 不随版本改动 —— 少一处要同步的地方。


## 发版清单

### 一条命令做掉确定性部分

```powershell
.\release.ps1 -Version 2851.19              # 写版本号 → 构建 → 打白名单包 → 校验
.\release.ps1 -Version 2851.19 -SkipBuild   # exe 已是新产物，只重打包
.\release.ps1 -Verify                       # 只体检版本号是否处处一致，不改文件
```

脚本按顺序做，任何一步不通过就停下，不会产出半成品包：

| 步 | 做什么 |
|---|---|
| 1 | 写 `src2\Properties\AssemblyInfo.cs` 的 `AssemblyVersion` / `AssemblyFileVersion` |
| 2 | 写 `src2\web\app.js` 的 `APPJS_VER`（`<日期>-<版本号>`） |
| 3 | 调 `build.ps1` 构建，并核对产物 `FileVersion` 真的是新版本号（防止改完没重编） |
| 4 | 按 12 项白名单打包 `_release\TempNotes-<版本号>-win-x64\` 和同名 `.zip`（不会卷进 `.pdb` / 调试截图 / `.bak-*`） |
| 5 | 校验包内 app.js 版本标记、zip 条目数、`CHANGELOG.md` 有没有本版条目 |

**为什么不让 AI 照清单手工做**：清单会漂移。这一节以前写着「改 `MainWindow.xaml.cs` 的启动 banner」，
而那个 banner 早就不存在了，真正要改的 `AssemblyInfo.cs` 反而没写进来。脚本里的规则是死的，不会忘。

### 必须人工确认的三步（不可逆）

1. **写 `CHANGELOG.md` 条目**（加在最上面）—— 这一版改了什么、影响什么，需要人判断，不代写。
2. **git + Release**（gh 在 `E:\程序\gh\bin\gh.exe`）：
   `git add -A` → `git commit -m "release: v<版本号> ..."` → `git tag v<版本号>` → `git push origin main` → `git push origin v<版本号>`，
   再 `gh release create v<版本号> <zip路径> --title "随记 v<版本号>" --notes-file _release\RELEASE-<版本号>.md --latest`。
   **只 push tag 不建 Release，网页 Releases 会一直停在旧版本**（2026-11-10 就因此停在 v2795）。
3. **两端安装**：台式机 `C:\Users\weiai\AppData\Local\Programs\TempNotes`、笔记本 `D:\程序\TempNotes`。
   `.\build.ps1 -Deploy` 会：备份 → 关进程 → 复制 exe 与 web → 重启 → 打印 SHA256。

## 已知限制

- 双机同用一个目录时，如果两边**同时**编辑同一条笔记，仍是"后写覆盖先写"（按 `updated` 取新）。
  v2845 起不会再让这种差异长期留在磁盘上：OneDrive 生成的 `<id>-<机器名>.json` 会在运行期被扫掉，
  按 `updated` 归一（新的顶成正名、旧的整份留档进 `notes\_conflicts\`），两端下一轮拉取就一致了。
  真要长期双机**并行写**，还是建议换 Syncthing（会生成 `*.sync-conflict` 副本，不互相覆盖）。
- **同步速度的下限在 OneDrive 和网速，不在程序**：程序侧检出并上屏是 20–30ms，但 OneDrive 把文件从一台传到另一台
  实测约 5 秒。要更快只能换同步方式（Syncthing / 局域网共享 / 只用一台）。
- **剪贴板被别的程序独占时，复制/剪切会失败**：典型是网易 UU 远程开着「剪贴板同步」（窗口类 `UURemoteClipboard`），
  `OpenClipboard` 会一直返回 `err=5`，随记写入剪贴板会提示"剪贴板被其他程序占用"。退出该程序或关掉它的剪贴板同步即可。
- 超高卡片（超过一屏）的拖动体验受几何限制：卡片顶部最多到列表底附近，再往下靠「拖出区外 → 落到末尾」
- **微信单张链接卡片直接拖仍不行**：微信发起单卡片拖拽时在系统层就没交出任何数据（实测 `dataTransfer` 里 0 种格式、0 个文件，
  拖到桌面或记事本同样什么都没掉下来）。绕法是右键消息 → 多选 → 只勾选这一张 → 拖入，微信会生成 `聊天记录_*.zip`，
  随记会按里面的 `聊天记录.txt` 自动拆成对应数量的待办；多选多条消息同理。单纯复制 → 粘贴也仍支持。
- **链接卡片的标题解析靠各平台公开接口，不保证 100%**：
  - X / 推特：走 `publish.twitter.com/oembed`，能拿到作者 + 正文摘要（实测可用）。
  - 微博：走 `m.weibo.cn/statuses/show`，能拿到作者 + 正文摘要（实测可用）。
  - YouTube：走 `oembed`；B站：走 `x/web-interface/view`；公众号/其它站点抓 `og:title`。
  - 抖音：分享页是 JS 混淆壳，抓不到正文，只能用微信里那段分享文案当标题（通常已经带了作品名和标题）。
  - 小红书 / 知乎：反爬或需登录，标题解析基本失败，会退化成原文标题。
  - 只有标题、没有 URL 的卡片（B站/小程序常见）：先按标题去 B站、YouTube 搜索精确匹配，匹配不到就生成 Bing 精确搜索链接。
- **长链会自动换短链**：先清掉跟踪参数（微信 `mpshare`/`sharer_shareinfo`、B站 `spm_id_from` 等），清完仍超过 90 字符
  就调 `tinyurl.com/api-create.php` 换短链；换失败就用清理后的原链。卡片上显示的就是这个可点链接本身。
- **聊天记录包是 0 字节时不会建卡**：微信偶尔导出空包（拖拽时内容还没生成），随记会提示「微信这次没有导出内容，请重新多选后再拖」，
  不会留下空白附件卡。
- 聊天记录包里附带的 `聊天记录内的图片、视频和文件/` 目录：会把实体**解出来挂成附件**（图片有缩略图、视频取首帧、
  文件可双击打开）。图片/视频/文件这类消息的正文留空、只显示附件本身，双击复制的是附件而不是文件名。
- **截图识别（输入框右侧按钮）**：输入框为空时出现，点一下进入识别模式，粘贴待办截图 → 每条文字生成一条待办。
  - 默认走**百度智能云 OCR**（在线，免费 1000 次/月）：到 `cloud.baidu.com` → 文字识别 → 创建应用，把 API Key / Secret Key 填进「设置 → 截图识别」。
  - 百度免费版 QPS 很低（标准版 2 次/秒），调用已做全局串行 + 1.2 秒最小间隔；撞到 `error_code 18`（QPS 超限）会自动退避重试 3 次。
  - 也可切到 **OCR.space**（免注册，共享演示额度有频率限制）或 **Windows 自带 OCR**（离线，质量一般）。
  - 识别完只保留文字；截图里如果有图片/视频/文件，只识别它们的文件名，不会把实体挂上来。
  - 不选这个模式时，粘贴图片 = 整张图作为一条待办的附件（老行为）。
- **完成/取消完成的动画顺序**：点待办圈或右键，先在本地把圈点亮并强制刷一帧，再隔双 rAF（约 16–32ms）提交重排；卡片同时开始 FLIP 下移，不额外停顿。列表很长时，刚切换的那一张会跳过「离视口 400px 就不动画」的优化，保证看得到下移。
- **链接解析在后台线程做**：拖入时先按原文落卡并立即返回，标题/短链在后台逐条补齐后再刷新界面，
  所以大包（几百 MB、几十条）拖进来不会卡住窗口，卡片会在几秒内逐条变成「标题 + 可点链接」。
- **补标题不会让列表重排**：解析完成后只调 `window.api.setNoteDisplay(id, text)` 改那**一张**卡的正文，
  不整页重渲染、不动 `UpdatedAt`、不动排序键。早期版本每解析一条就 `PushAll()` 全量重绘，
  页面被连续重建 + 跑 FLIP，用户看到的就是「待办条不断切换排序」。这是 v2838 修掉的。
- 第三方输入法（如豆包的语音输入）在 WebView2 里失效时，通常是 Windows TSF 会话卡死，重启 `ctfmon.exe` 即可，与本程序无关

## 许可

个人项目，未声明开源许可。默认保留所有权利。




