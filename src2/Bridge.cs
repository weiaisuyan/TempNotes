using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Runtime.Serialization;
using System.Runtime.Serialization.Json;
using System.Text;
using System.Threading;
using System.Windows;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using TempNotes;

namespace TempNotes2
{
    /// <summary>
    /// WebView2 ↔ C# 的唯一通道。
    ///
    /// 协议：JS 发纯文本 "命令|参数1|参数2…"（避免在两端各写一遍 JSON 解析），
    /// C# 回推时用 JSON（JS 侧 JSON.parse 天然支持）。
    ///
    /// 这么设计的原因：消息体都很短（id、文本、索引），纯文本分隔比 JSON 少一半出错面；
    /// 而回推的笔记列表是结构化数据，用 JSON 更省事。
    ///
    /// partial：命令分发体按功能域拆在 Bridge.UI / Notes / Files / Trash / Settings.cs，
    /// 见 Handle()。新增 partial 文件时记得同时加到 TempNotes2.csproj 和 tests\run-tests.ps1。
    /// </summary>
    public partial class Bridge
    {
        private readonly Store _store;
        private readonly Action<string> _eval;      // 执行 JS 的回调
        private readonly Action<string> _log;
        private readonly BlockingCollection<Attachment> _thumbQueue = new BlockingCollection<Attachment>();
        private readonly HashSet<string> _thumbQueued = new HashSet<string>();
        private readonly Dictionary<string, int> _thumbTries = new Dictionary<string, int>(StringComparer.OrdinalIgnoreCase);
        private readonly object _thumbLock = new object();

        // 文件类附件的系统图标不能在 UI 线程取：SHGetFileInfo/首次访问 OneDrive 占位文件
        // 可能卡在 CreateFile 上几十秒，整个窗口就不响应了。这里和缩略图一样串行排队，
        // 后台生成完再 setAttIcon 只改那一格。
        private readonly BlockingCollection<Attachment> _iconQueue = new BlockingCollection<Attachment>();
        private readonly HashSet<string> _iconQueued = new HashSet<string>();
        private readonly object _iconLock = new object();

        /// <summary>
        /// 前端分片上传中的文件。大文件（几个 GB）不能塞进一条 base64 消息，
        /// 页面按 2MB 切片传过来，这里顺序写进临时文件，收完再一次性落成附件。
        /// </summary>
        private class Upload
        {
            public string Token;
            public string Name;
            public string TargetId;
            public string TempPath;
            public long Size;
            public long Got;
            public FileStream Fs;
        }
        private readonly Dictionary<string, Upload> _uploads = new Dictionary<string, Upload>();
        /// <summary>
        /// 一批拖入里有几个文件还没收完。收完之前不 PushAll：
        /// 页面每收一个就重渲染一次的话，同批其他文件的上传卡片会被 DOM 重建冲掉。
        /// </summary>
        private int _upBatchRemain;
        // 一次拖入多个文件、目标又是「新建」时，整批共用一个新笔记
        private string _upBatchNoteId = "";
        private readonly List<Attachment> _upThumbPending = new List<Attachment>();

        /// <summary>前端上报附件矩形时回调（由 MainWindow 接到 AttDragHost）。</summary>
        public Action<string> OnAttRects;
        /// <summary>数据目录切换成功后回调（MainWindow 用它重挂缩略图虚拟主机并重新推数据）</summary>
        public Action<string> OnDataRootChanged;
        /// <summary>弹窗/批量模式下整体停用附件热区（热区是原生置顶窗，会浮在 HTML 弹窗上面）</summary>
        public Action<bool> OnHotzones;
        public Action OnAttHide;
        /// <summary>外部文件拖入开始/结束（true=开始）。期间要收起附件热区。</summary>
        public Action<bool> OnExtDrag;
        /// <summary>批量编辑开关。批量模式下整卡点击只做选中，附件热区必须全部撤掉。</summary>
        public Action<bool> OnBatchMode;

        /// <summary>置顶开关（实现由 MainWindow 提供）。</summary>
        public Action<int,int,int,int> OnDragGrip;   // grabY, cardHeight, listTop, listBottom
        public Action OnDragBegin;
        public Action OnDragEnd;
        public Action<bool> OnTopmost;

        /// <summary>开机自启开关（实现由 MainWindow 提供）。</summary>
        public Action<bool> OnAutoStart;

        /// <summary>窗口背景色跟随配色。</summary>
        public Action<string> OnSetBackground;

        /// <summary>主色（accent）跟随配色，标题栏图钉用它做按压/置顶底色。</summary>
        public Action<string> OnSetAccent;

        /// <summary>网页端是否正在编辑/拖拽（v2812）：true 时 C# 推迟磁盘刷新，别打断输入。</summary>
        public Action<bool> OnBusy;

        /// <summary>
        /// 把一段代码丢回 UI 线程执行（由 MainWindow 接到 Dispatcher）。
        /// 后台线程只做联网解析，改 Store / 推页面必须回到这里，
        /// 否则 Store 会被两个线程同时写，而且页面会收到一串密集的 PushAll 导致卡片乱跳。
        /// </summary>
        public Action<Action> OnUiThread;

        public Bridge(Store store, Action<string> eval, Action<string> log)
        {
            _store = store;
            _eval = eval;
            _log = log;

            // OCR 的 PowerShell 子进程日志也走同一条桥，方便排查
            OcrHelper.Log = log;

            // 数据层写盘失败要弹到界面上，不能只写日志就算完 —— 否则用户看到的是「已保存」。
            // 失败可能发生在链接解析等后台线程，必须回到 UI 线程再动 WebView。
            Store.ErrorSink = m =>
            {
                try
                {
                    var ui = OnUiThread;
                    if (ui != null) ui(() => { try { Hint(m); } catch { } });
                    else Hint(m);
                }
                catch { }
            };

            // Shell 缩略图提供程序是 COM，放在 STA 后台线程里最稳；
            // 单线程串行也避免多张大图同时解码把机器拖慢。
            var thumbThread = new Thread(ThumbWorker)
            {
                IsBackground = true,
                Name = "TempNotesThumbs"
            };
            thumbThread.SetApartmentState(ApartmentState.STA);
            thumbThread.Start();

            // SHGetFileInfo / IImageList 也是 Shell COM，单独一条 STA 线程，
            // 避免和缩略图 worker 互相等（也避免它落到 UI 线程上）。
            var iconThread = new Thread(IconWorker)
            {
                IsBackground = true,
                Name = "TempNotesIcons"
            };
            iconThread.SetApartmentState(ApartmentState.STA);
            iconThread.Start();
        }

        // ---------------- 接收 JS 消息 ----------------

        /// <summary>
        /// 日志里不记正文、不记密钥：add/update 只记长度，setocr 只记引擎名。
        /// 以前整条命令原文进 bridge.log，等于把全部笔记内容 + OCR 密钥明文写进安装目录，
        /// 而且这个文件没有上限、不会轮转。
        /// </summary>
        private static string SafeLogLine(string cmd, string[] p)
        {
            if (cmd == "add")
                return "add  text=" + (p.Length > 1 ? p[1].Length.ToString() : "0") + " 字符";
            if (cmd == "update")
                return "update  id=" + (p.Length > 1 ? p[1] : "") +
                       "  text=" + (p.Length > 2 ? p[2].Length.ToString() : "0") + " 字符";
            if (cmd == "setocr")
                return "setocr  engine=" + (p.Length > 1 ? p[1] : "");
            if (cmd == "setlink")
                return "setlink  id=" + (p.Length > 1 ? p[1] : "") +
                       "  url=" + (p.Length > 2 ? p[2].Length.ToString() : "0") + " 字符";
            return string.Join("|", p);
        }

        /// <summary>
        /// 唯一的命令入口。命令体按功能域拆在 Bridge.UI / Notes / Files / Trash / Settings.cs 里。
        ///
        /// 为什么这么拆：原来是 61 个 case 挤在一个 550 行的 switch 里，改一个命令要在 3000 行的
        /// 文件里翻半天。拆开后每个方法只认自己那组命令，命中返回 true、由这里立刻收工；
        /// 加新命令时改对应那个文件，Handle() 本身不用动。
        /// </summary>
        public void Handle(string raw)
        {
            if (string.IsNullOrEmpty(raw)) return;

            string[] p = raw.Split('|');
            string cmd = p[0];
            // copy / attrects 是高频命令（attrects 每次悬停和滚动都发，copy 带整段文本）。
            // 每条都 File.AppendAllText 会让快速双击明显发卡 —— 这两类不记。
            // upchunk 一条 2MB base64：写进日志会直接把文件和磁盘打爆，绝对不记。
            // dbg：拖动落点/边界的诊断数字（一次拖动只有 3~4 行，不含正文），
            // 排查「拖得快才落错位」必须看它，所以放行。
            if (cmd != "copy" && cmd != "attrects" && cmd != "atthide" && cmd != "upchunk")
                _log("JS→C#  " + SafeLogLine(cmd, p));

            try
            {
                if (HandleUiCommand(cmd, p, raw)) return;
                if (HandleNoteCommand(cmd, p, raw)) return;
                if (HandleDraftCommand(cmd, p, raw)) return;
                if (HandleFileCommand(cmd, p, raw)) return;
                if (HandleTrashCommand(cmd, p, raw)) return;
                if (HandleSettingCommand(cmd, p, raw)) return;

                // 原来的 switch 没有 default：未知命令静默丢掉、不留任何痕迹，
                // 前端发错命令名时只能靠猜。记一行，出问题能反查。
                _log("未知命令 " + cmd);
            }
            catch (Exception ex)
            {
                _log("处理失败 " + cmd + " : " + ex.Message);
            }
        }

        // ---------------- 回推数据 ----------------

        /// <summary>把全部笔记推给前端（量小，每次全量，避免增量同步的坑）。</summary>
        /// <summary>给前端弹一条提示。</summary>
        public void Hint(string text)
        {
            string t = (text ?? "").Replace("\\", "\\\\").Replace("\"", "\\\"").Replace("\n", " ");
            _eval("window.api.hint(\"" + t + "\");");
        }

        private string _lastPushJson;   // 上次推送的完整 JSON：数据没变就不重发

        public void PushAll()
        {
            string json = NotesJson();
            // 数据一个字都没变就别发：前端 setNotes 是整表重建，白重建一次不光浪费，
            // 还会把正在进行的拖动/滚动打断。
            if (json == _lastPushJson) return;
            _lastPushJson = json;
            _eval("window.api.setNotes(" + json + ");");
        }

        private string NotesJson()
        {
            var list = _store.Db.Notes
                .Where(n => n.Status != 2)                    // 回收站不出现在主列表
                .OrderBy(n => n.Status)                        // 待办在前，已完成沉底
                .ThenByDescending(n => n.SortKey)
                .ThenByDescending(n => n.CreatedAt)
                .Select(ToDto)
                .ToList();

            var ser = new DataContractJsonSerializer(typeof(List<NoteDto>));
            using (var ms = new MemoryStream())
            {
                ser.WriteObject(ms, list);
                return Encoding.UTF8.GetString(ms.ToArray());
            }
        }

        private NoteDto ToDto(Note n)
        {
            return new NoteDto
            {
                id = n.Id,
                text = n.Text ?? "",
                display = n.DisplayText ?? "",
                color = n.Color ?? "",
                status = n.Status,
                created = n.CreatedAt,
                updated = n.UpdatedAt,
                sort = n.SortKey,
                pinned = n.Pinned,
                link = NoteLinks.Get(n).Count>0 ? NoteLinks.Get(n)[0] : null,
                links = NoteLinks.Get(n),
                atts = (n.Attachments ?? new List<Attachment>()).Select(a =>
                {
                    // 老数据里 HEIC/HEIF 曾被存成 "file"（当时扩展名表里没有它们），
                    // 这里按扩展名再判一次，不然升级后那些附件还是文件图标。
                    string kind = EffectiveKind(a);
                    bool wantsThumb = kind == "image" || kind == "video";
                    string thumb = ThumbUrl(a);
                    // 缺图时先让页面显示内置类型图标，缩略图在后台串行生成；
                    // 生成完只替换对应附件，不再让 UI 线程等图片解码。
                    if (string.IsNullOrEmpty(thumb) && wantsThumb) QueueThumb(a);
                    return new AttDto
                    {
                        id = a.Id,
                        kind = kind,
                        name = a.OrigName ?? "",
                        size = a.Size,
                        thumb = thumb,
                        // 文件类图标只读本地缓存；没缓存就排队后台生成。
                        // 绝不能在 UI 线程调 SHGetFileInfo/File.Exists 真实附件：
                        // OneDrive 占位文件首次访问会卡在 CreateFile 上，窗口直接假死。
                        fileIcon = string.IsNullOrEmpty(thumb) && !wantsThumb ? QueuedFileIcon(a) : "",
                        path = a.StoredPath ?? ""
                    };
                }).ToList()
            };
        }

        [System.Runtime.InteropServices.DllImport("shell32.dll", CharSet = System.Runtime.InteropServices.CharSet.Auto)]
        private static extern IntPtr SHGetFileInfo(string pszPath, uint dwFileAttributes,
            ref SHFILEINFO psfi, uint cbFileInfo, uint uFlags);
        [System.Runtime.InteropServices.DllImport("user32.dll")]
        private static extern bool DestroyIcon(IntPtr hIcon);

        [System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Sequential, CharSet = System.Runtime.InteropServices.CharSet.Auto)]
        private struct SHFILEINFO
        {
            public IntPtr hIcon;
            public int iIcon;
            public uint dwAttributes;
            [System.Runtime.InteropServices.MarshalAs(System.Runtime.InteropServices.UnmanagedType.ByValTStr, SizeConst = 260)]
            public string szDisplayName;
            [System.Runtime.InteropServices.MarshalAs(System.Runtime.InteropServices.UnmanagedType.ByValTStr, SizeConst = 80)]
            public string szTypeName;
        }

        private const uint SHGFI_ICON = 0x100;
        private const uint SHGFI_LARGEICON = 0x0;
        private const uint SHGFI_SYSICONINDEX = 0x4000;
        private const uint SHGFI_USEFILEATTRIBUTES = 0x10;
        private const uint FILE_ATTRIBUTE_NORMAL = 0x80;
        private const int SHIL_JUMBO = 0x4;
        private const int ILD_TRANSPARENT = 0x1;

        private static Guid IID_IImageList = new Guid("46EB5926-582E-4017-9FDF-E8998DAA0950");

        /// <summary>SHGetImageList 返回的系统图标列表；只用到 GetIcon，前面几个方法的顺序必须与原生 vtable 一致。</summary>
        [System.Runtime.InteropServices.ComImport]
        [System.Runtime.InteropServices.Guid("46EB5926-582E-4017-9FDF-E8998DAA0950")]
        [System.Runtime.InteropServices.InterfaceType(System.Runtime.InteropServices.ComInterfaceType.InterfaceIsIUnknown)]
        private interface IImageList
        {
            int Add(IntPtr hbmImage, IntPtr hbmMask, out int pi);
            int ReplaceIcon(int i, IntPtr hicon, out int pi);
            int SetOverlayImage(int iImage, int iOverlay);
            int Replace(int i, IntPtr hbmImage, IntPtr hbmMask);
            int AddMasked(IntPtr hbmImage, int crMask, out int pi);
            int Draw(IntPtr pimldp);
            int Remove(int i);
            int GetIcon(int i, int flags, out IntPtr picon);
        }

        [System.Runtime.InteropServices.DllImport("shell32.dll")]
        private static extern int SHGetImageList(int iImageList, ref Guid riid, out IImageList ppv);

        /// <summary>取 256×256 的 jumbo 系统图标（SHGFI_LARGEICON 只有 32px，放大后必糊）。</summary>
        private static IntPtr JumboIcon(string path, bool useFileAttributes)
        {
            var info = new SHFILEINFO();
            uint flags = SHGFI_SYSICONINDEX | (useFileAttributes ? SHGFI_USEFILEATTRIBUTES : 0);
            IntPtr ret = SHGetFileInfo(path, FILE_ATTRIBUTE_NORMAL, ref info,
                (uint)Marshal.SizeOf(typeof(SHFILEINFO)), flags);
            if (ret == IntPtr.Zero) return IntPtr.Zero;

            IImageList list = null;
            try
            {
                Guid iid = IID_IImageList;
                if (SHGetImageList(SHIL_JUMBO, ref iid, out list) != 0 || list == null) return IntPtr.Zero;
                IntPtr hIcon;
                return list.GetIcon(info.iIcon, ILD_TRANSPARENT, out hIcon) == 0 ? hIcon : IntPtr.Zero;
            }
            catch { return IntPtr.Zero; }
            finally
            {
                if (list != null) { try { Marshal.ReleaseComObject(list); } catch { } }
            }
        }

        /// <summary>把 HICON 按原尺寸取出来、等比缩放到 targetPx 存 PNG（透明底保留）。</summary>
        private void RenderIconPng(IntPtr hIcon, string outPath, int targetPx)
        {
            // Bitmap.FromHicon 不还原 HICON 的 AND 掩码：透明像素会变成不透明纯黑，
            // 页面上就是图标后面顶着一块黑底。WPF 的 CreateBitmapSourceFromHIcon 会按
            // 掩码还原 alpha，存成带透明通道的 PNG。
            try
            {
                var src = System.Windows.Interop.Imaging.CreateBitmapSourceFromHIcon(
                    hIcon, System.Windows.Int32Rect.Empty,
                    System.Windows.Media.Imaging.BitmapSizeOptions.FromWidthAndHeight(targetPx, targetPx));
                src.Freeze();
                var enc = new System.Windows.Media.Imaging.PngBitmapEncoder();
                enc.Frames.Add(System.Windows.Media.Imaging.BitmapFrame.Create(src));
                using (var fs = File.Create(outPath)) enc.Save(fs);
                _log("图标已生成 " + targetPx + "px(透明底) → " + Path.GetFileName(outPath));
            }
            catch (Exception ex) { _log("图标渲染失败 " + ex.Message); }
        }

        private string IconCachePath(Attachment a)
        {
            // v3：旧缓存是不透明黑底，换名字让所有图标重新生成一次
            return Path.Combine(_store.ThumbDir, "ico_v3_" + a.Id + ".png");
        }

        // ---- 视频首帧缩略图 ----
        // 用 Windows Shell 的缩略图提供程序（和资源管理器里看到的那张一样），
        // 比“紫色播放图标”正确得多。只对 local 文件有效，失败就退回系统图标。
        [StructLayout(LayoutKind.Sequential)]
        private struct SIZE { public int cx; public int cy; }

        [ComImport]
        [Guid("bcc18b79-ba16-442f-80c4-8a59c30c463b")]
        [InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        private interface IShellItemImageFactory
        {
            [PreserveSig]
            int GetImage(SIZE size, int flags, out IntPtr phbm);
        }

        [DllImport("shell32.dll", CharSet = CharSet.Unicode, PreserveSig = false)]
        private static extern void SHCreateItemFromParsingName(
            [MarshalAs(UnmanagedType.LPWStr)] string pszPath, IntPtr pbc, ref Guid riid,
            [MarshalAs(UnmanagedType.Interface)] out IShellItemImageFactory ppv);

        [DllImport("gdi32.dll")]
        private static extern bool DeleteObject(IntPtr hObject);

        private const int SIIGBF_BIGGERSIZEOK = 0x1;
        private const int SIIGBF_THUMBNAILONLY = 0x8;

        private bool MakeShellThumb(Attachment a, int px, bool thumbnailOnly = true, string what = "视频")
        {
            try
            {
                if (string.IsNullOrEmpty(a.StoredPath) || !File.Exists(a.StoredPath)) return false;
                string outPath = ThumbPathV2(a);
                if (File.Exists(outPath)) return true;

                Guid iid = typeof(IShellItemImageFactory).GUID;
                IShellItemImageFactory f;
                SHCreateItemFromParsingName(a.StoredPath, IntPtr.Zero, ref iid, out f);
                IntPtr hbm = IntPtr.Zero;
                try
                {
                    int flags = SIIGBF_BIGGERSIZEOK | (thumbnailOnly ? SIIGBF_THUMBNAILONLY : 0);
                    int hr = f.GetImage(new SIZE { cx = px, cy = px },
                        flags, out hbm);
                    if (hr != 0 || hbm == IntPtr.Zero)
                    {
                        _log(what + "缩略图失败 hr=" + hr + (thumbnailOnly ? "(仅缩略图)" : "(含图标)") + " " + a.OrigName);
                        return false;
                    }
                    Directory.CreateDirectory(_store.ThumbDir);
                    using (var bmp = System.Drawing.Bitmap.FromHbitmap(hbm))
                        bmp.Save(outPath, System.Drawing.Imaging.ImageFormat.Png);
                    _log(what + "缩略图已生成 " + a.OrigName);
                    return true;
                }
                finally
                {
                    if (hbm != IntPtr.Zero) DeleteObject(hbm);
                    try { Marshal.ReleaseComObject(f); } catch { }
                }
            }
            catch (Exception ex) { _log(what + "缩略图异常 " + ex.Message); return false; }
        }

        /// <summary>
        /// 系统拿不到视频首帧时（典型是没装 HEVC 解码器的 H.265），用 ffmpeg 抽一帧。
        /// 只在这个后台线程里跑，抽不出图就安静失败。
        /// </summary>
        private bool MakeFfmpegThumb(Attachment a, int px)
        {
            try
            {
                if (string.IsNullOrEmpty(a.StoredPath) || !File.Exists(a.StoredPath)) return false;
                string outPath = ThumbPathV2(a);
                Directory.CreateDirectory(Path.GetDirectoryName(outPath));

                // 先取 1 秒（开头常是黑场/台标），再退回第 0 帧
                foreach (double ss in new[] { 1.0, 0.0 })
                {
                    try { if (File.Exists(outPath)) File.Delete(outPath); } catch { }
                    var psi = new System.Diagnostics.ProcessStartInfo("ffmpeg")
                    {
                        UseShellExecute = false,
                        CreateNoWindow = true,
                        WindowStyle = System.Diagnostics.ProcessWindowStyle.Hidden,
                        RedirectStandardOutput = true,
                        RedirectStandardError = true
                    };
                    string inv = ss.ToString("0.###", System.Globalization.CultureInfo.InvariantCulture);
                    psi.Arguments = "-hide_banner -loglevel error -y -ss " + inv +
                        " -i \"" + a.StoredPath + "\" -frames:v 1 -vf \"scale=" + px +
                        ":-2:flags=lanczos\" -f image2 \"" + outPath + "\"";
                    try
                    {
                        using (var p = System.Diagnostics.Process.Start(psi))
                        {
                            if (p == null) return false;
                            p.BeginOutputReadLine();
                            p.BeginErrorReadLine();
                            if (!p.WaitForExit(20000)) { try { p.Kill(); } catch { } }
                            else p.WaitForExit();
                        }
                    }
                    catch { return false; }

                    if (File.Exists(outPath) && new FileInfo(outPath).Length > 0)
                    {
                        _log("视频缩略图已生成(ffmpeg) " + a.OrigName);
                        return true;
                    }
                }
            }
            catch (Exception ex) { _log("视频缩略图 ffmpeg 异常 " + ex.Message); }
            return false;
        }

        /// <summary>
        /// 取系统里该文件类型的关联图标（PDF = Acrobat/WPS、docx = Word），渲染成 PNG 缓存。
        /// 只在后台 IconWorker 里调用：OneDrive 占位文件可能卡在 CreateFile 上。
        /// </summary>
        private string FileIconUrl(Attachment a)
        {
            try
            {
                string path = a.StoredPath;
                if (string.IsNullOrEmpty(path)) return "";

                string cache = IconCachePath(a);
                if (!File.Exists(cache))
                {
                    Directory.CreateDirectory(_store.ThumbDir);
                    string ext = (Path.GetExtension(path) ?? "").ToLowerInvariant();
                    bool useRealPath = false;
                    try
                    {
                        var attrs = File.GetAttributes(path);
                        // OneDrive/网盘占位文件：读真实路径会触发下载，干脆只用扩展名图标。
                        bool cloudOnly = (attrs & (FileAttributes)0x00040000) != 0   // RECALL_ON_OPEN
                                      || (attrs & (FileAttributes)0x00400000) != 0  // RECALL_ON_DATA_ACCESS
                                      || (attrs & FileAttributes.Offline) != 0;
                        useRealPath = (attrs & FileAttributes.Directory) == 0 && !cloudOnly;
                        if (cloudOnly) _log("文件图标跳过云端占位 " + Path.GetFileName(path));
                    }
                    catch { useRealPath = false; }

                    IntPtr h = useRealPath ? JumboIcon(path, false) : IntPtr.Zero;
                    if (h == IntPtr.Zero)
                    {
                        // 拿不到真实路径的就按扩展名取类型图标（不打开文件）
                        h = JumboIcon("file" + ext, true);
                    }
                    if (h == IntPtr.Zero) return "";
                    try { RenderIconPng(h, cache, 160); }
                    finally { DestroyIcon(h); }
                    _log("文件图标 " + Path.GetFileName(path) + " → 已生成(" + (useRealPath ? "高清" : "类型") + ")");
                }
                bool ok = File.Exists(cache);
                return ok
                    ? "https://thumbs.local/" + Uri.EscapeDataString(Path.GetFileName(cache))
                    : "";
            }
            catch (Exception ex) { _log("文件图标异常 " + ex.Message); return ""; }
        }

        private string ThumbUrl(Attachment a)
        {
            try
            {
                string p = ThumbPathV2(a);
                if (!string.IsNullOrEmpty(p) && File.Exists(p))
                    return "https://thumbs.local/" + Uri.EscapeDataString(Path.GetFileName(p));
            }
            catch { }
            return "";
        }

        /// <summary>高清缩略图缓存（不和旧版 180px 缓存混用）</summary>
        private string ThumbPathV2(Attachment a)
        {
            return Path.Combine(_store.ThumbDir, a.Id + "_v2.png");
        }

        // ---------------- 辅助 ----------------

        private Note Find(string id)
        {
            return _store.Db.Notes.FirstOrDefault(n => n.Id == id);
        }

        private Attachment FindAtt(string attId)
        {
            foreach (var n in _store.Db.Notes)
            {
                if (n.Attachments == null) continue;
                var a = n.Attachments.FirstOrDefault(x => x.Id == attId);
                if (a != null) return a;
            }
            return null;
        }

        /// <summary>附件 id → 本地文件路径（拖出用）。</summary>
        public string PathOfAtt(string attId)
        {
            var a = FindAtt(attId);
            return a == null ? "" : (a.StoredPath ?? "");
        }

        public string NoteIdOfAtt(string attId)
        {
            foreach (var n in _store.Db.Notes)
            {
                if (n.Attachments == null) continue;
                if (n.Attachments.Any(a => a.Id == attId)) return n.Id;
            }
            return "";
        }

        /// <summary>
        /// 系统路径拖入（WebView 之外或透明附件热区上）。targetId 为空 = 新建备注；
        /// 有值 = 追加到该备注。这里统一负责生成缩略图，避免两条拖入路径表现不一致。
        /// </summary>
        public void AddDroppedPaths(string[] files, string targetId)
        {
            var sw = Stopwatch.StartNew();
            try
            {
                if (files == null || files.Length == 0) return;
                Note note = string.IsNullOrEmpty(targetId) ? null : Find(targetId);
                int added = 0;
                int wxAdded = 0;
                int wxEmpty = 0;

                foreach (var f in files)
                {
                    int wxCount;
                    if (WeChatRecord.IsChatRecordName(Path.GetFileName(f)))
                    {
                        try
                        {
                            if (new FileInfo(f).Length == 0)
                            {
                                wxEmpty++;
                                continue;
                            }
                        }
                        catch { }

                        if (TryAddWeChatMessages(f, out wxCount))
                        {
                            added += wxCount;
                            wxAdded += wxCount;
                            continue;
                        }
                    }

                    if (Directory.Exists(f))
                    {
                        note = note ?? _store.AddNote("", "");
                        if (note.Attachments == null) note.Attachments = new List<Attachment>();
                        note.Attachments.Add(new Attachment
                        {
                            Id = Guid.NewGuid().ToString("N"),
                            Kind = "file",
                            OrigName = Path.GetFileName(f),
                            StoredPath = f,
                            Size = 0,
                            Linked = true
                        });
                        _store.TouchQuiet(note);   // 循环里只盖时间戳，循环外统一存一次
                        added++;
                    }
                    else if (File.Exists(f))
                    {
                        note = note ?? _store.AddNote("", "");
                        var att = _store.AddAttachment(note, f, false);
                        added++;
                    }
                }

                if (added > 0)
                {
                    _store.Save();
                    PushAll();
                    _log("原生拖入完成 n=" + added + " " + sw.ElapsedMilliseconds + "ms");
                    if (wxAdded > 0 && added > wxAdded)
                        Hint("已拆成 " + wxAdded + " 条待办，另加入 " + (added - wxAdded) + " 个文件");
                    else if (wxAdded > 0)
                        Hint("已拆成 " + wxAdded + " 条待办");
                    else
                        Hint(added > 1 ? ("已加入 " + added + " 个文件") : "已加入文件");
                }
                else if (wxEmpty > 0)
                {
                    Hint("微信这次没有导出内容，请重新多选后再拖");
                }
            }
            catch (Exception ex) { _log("拖入失败 " + ex.Message); }
        }

        private void BatchOp(string op, string idsCsv)
        {
            // 清理：把「已完成」里的全部移进回收站（不是永久删除，回收站里能单条恢复）
            if (op == "clean")
            {
                var cleanIds = new List<string>();
                foreach (var x in _store.Db.Notes)
                {
                    if (x == null || x.Status != 1) continue;
                    cleanIds.Add(x.Id);
                }
                int cleaned = 0;
                if (cleanIds.Count > 0)
                {
                    // v2852：先落一个「续跑标记」，再动数据。桌面是一次 Save 批量写，
                    // 但写盘途中被杀会留下「清了一半」——下次启动按标记把剩下的补完。
                    WriteCleanMarker(cleanIds);
                    foreach (var cid in cleanIds)
                    {
                        var cur = Find(cid);
                        if (cur == null || cur.Status != 1) continue;
                        _store.SetStatusQuiet(cur, 2);
                        cleaned++;
                    }
                    if (cleaned > 0) _store.Save();
                    ClearCleanMarker();
                }
                PushAll();
                PushTrash();
                Hint(cleaned > 0 ? ("已清理 " + cleaned + " 条到回收站") : "已完成里没有可清理的");
                _log("批量清理已完成 n=" + cleaned);
                return;
            }

            int target = op == "done" ? 1 : op == "todo" ? 0 : op == "delete" ? 2 : -1;
            if (target < 0) return;

            var ids = idsCsv.Split(new[] { ',' }, StringSplitOptions.RemoveEmptyEntries);
            int changed = 0;
            // 批量改状态也遵守「目标区第一条」：给这批算一个区首基准，逐条递减。
            // 以前只改 status、Sort 不动，一次完成一批会按创建时间散到已完成区各处。
            long top = 0;
            if (target == 0 || target == 1)
            {
                long max = 0;
                foreach (var x in _store.Db.Notes)
                {
                    if (x == null) continue;
                    if (target == 1) { if (x.Status != 1) continue; }
                    else { if (x.Status != 0 || x.Pinned) continue; }
                    if (x.SortKey > max) max = x.SortKey;
                }
                top = max + 1;
            }
            foreach (var id in ids)
            {
                var n = Find(id);
                if (n == null) continue;
                if (n.Status == target) continue;     // 已经是目标状态：别白改 UpdatedAt
                _store.SetStatusQuiet(n, target);
                if (target == 0 || target == 1) n.Sort = top--;
                changed++;
            }
            // 只有真的改了才落盘：一次全量存盘，而不是每条一次
            if (changed > 0) _store.Save();
            PushAll();
            // 批量删除进回收站：回收站列表也要立刻更新，否则面板还是删之前的样子
            if (target == 2) PushTrash();
        }

        // ---------------- 批量清理的续跑标记 ----------------
        // 桌面端「清理已完成」是一次 Save（原子写每个文件），但整批写到一半被杀，
        // 就会留下「清了一半」：一些已在回收站、一些还在已完成。没有记录的话，
        // 下次启动只能看到半截结果，也说不清是不是还有没清完的。
        // 所以开始清之前先写 cleaning.json（这一批的 id），整批 Save 完成后删掉；
        // 启动时若还留着，说明上次没走完 —— 按 id 把仍是「已完成」的补进回收站。

        [DataContract]
        private class CleanMarker
        {
            [DataMember(Name = "ids")] public string[] Ids;
            [DataMember(Name = "at")] public string At;
        }

        private string CleanMarkerPath
        {
            get { return Path.Combine(_store.Root, "cleaning.json"); }
        }

        private void WriteCleanMarker(List<string> ids)
        {
            try
            {
                var m = new CleanMarker
                {
                    Ids = ids.ToArray(),
                    At = DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss")
                };
                var ser = new DataContractJsonSerializer(typeof(CleanMarker));
                using (var ms = new MemoryStream())
                {
                    ser.WriteObject(ms, m);
                    File.WriteAllText(CleanMarkerPath, Encoding.UTF8.GetString(ms.ToArray()), new UTF8Encoding(false));
                }
            }
            catch (Exception ex) { _log("清理标记写入失败: " + ex.Message); }
        }

        private void ClearCleanMarker()
        {
            try { if (File.Exists(CleanMarkerPath)) File.Delete(CleanMarkerPath); }
            catch (Exception ex) { _log("清理标记删除失败: " + ex.Message); }
        }

        /// <summary>启动时补完上次没走完的批量清理。只动仍是「已完成」的那些，别的一概不碰。</summary>
        private void ResumeCleanIfNeeded()
        {
            try
            {
                if (!File.Exists(CleanMarkerPath)) return;
                CleanMarker m = null;
                try
                {
                    var ser = new DataContractJsonSerializer(typeof(CleanMarker));
                    using (var fs = File.OpenRead(CleanMarkerPath))
                        m = (CleanMarker)ser.ReadObject(fs);
                }
                catch (Exception ex) { _log("清理标记损坏，丢弃: " + ex.Message); }

                int done = 0;
                if (m != null && m.Ids != null)
                {
                    foreach (var id in m.Ids)
                    {
                        var n = Find(id);
                        if (n == null || n.Status != 1) continue;
                        _store.SetStatusQuiet(n, 2);
                        done++;
                    }
                    if (done > 0) _store.Save();
                }
                ClearCleanMarker();
                if (done > 0)
                {
                    _log("续跑上次未完成的清理 n=" + done);
                    Hint("上次清理没走完，已补完 " + done + " 条");
                    PushTrash();
                }
            }
            catch (Exception ex) { _log("清理续跑失败: " + ex.Message); }
        }

        /// <summary>
        /// 批量设优先级：逐条只改字段（SetColorQuiet），最后统一 Save 一次。
        /// 不要在这里用 Store.Touch —— 它内部就会 Save，100 条等于 100 次全量存盘。
        /// </summary>
        private void BatchColor(string color, string idsCsv)
        {
            color = color ?? "";
            var ids = idsCsv.Split(new[] { ',' }, StringSplitOptions.RemoveEmptyEntries);
            int changed = 0;
            foreach (var id in ids)
            {
                var n = Find(id);
                if (n == null) continue;
                if (string.Equals(n.Color ?? "", color, StringComparison.OrdinalIgnoreCase)) continue;
                _store.SetColorQuiet(n, color);
                changed++;
            }
            if (changed > 0) _store.Save();
            PushAll();
            _log("批量设优先级 " + (color.Length == 0 ? "清除" : color) + " n=" + changed);
        }

        private void PurgeAllTrash()
        {
            var trash = _store.Db.Notes.Where(n => n.Status == 2).ToList();
            foreach (var n in trash) _store.Purge(n);
            // 活着的待办上「摘下来还没彻底删」的附件也算回收站里的东西，一起清掉
            foreach (var n in _store.Db.Notes.ToList())
            {
                if (n.Removed == null || n.Removed.Count == 0) continue;
                foreach (var a in n.Removed.ToList()) _store.PurgeAttachment(n, a);
            }
            _store.Save();
            PushAll();
            PushTrash();
        }

        /// <summary>
        /// 扫描 blobs / thumbs 里不属于任何笔记的文件，把数量与体积回给页面。
        /// 页面弹 confirm 后再发 orphanpurge 执行 —— 删除是不可恢复的，必须先让人看见数字。
        /// </summary>
        private void ScanOrphans()
        {
            try
            {
                var files = _store.FindOrphanFiles();
                if (files.Count == 0) { Hint("没有无主附件"); PushState(); return; }
                long bytes = 0;
                foreach (var f in files) { try { bytes += new FileInfo(f).Length; } catch { } }
                _log("无主附件扫描：" + files.Count + " 个 / " + FmtSize(bytes));
                _eval("window.api.orphanInfo(" + files.Count + "," + bytes + ");");
            }
            catch (Exception ex) { Hint("扫描失败：" + ex.Message); }
        }

        private void CleanOrphans()
        {
            try
            {
                long bytes;
                int n = _store.PurgeOrphans(out bytes);
                _log("清理无主附件：" + n + " 个 / " + FmtSize(bytes));
                Hint(n > 0 ? ("已清理 " + n + " 个文件，释放 " + FmtSize(bytes)) : "没有无主附件");
                PushState();
            }
            catch (Exception ex) { Hint("清理失败：" + ex.Message); }
        }

        private static string FmtSize(long total)
        {
            if (total >= 1024L * 1024 * 1024) return (total / 1024.0 / 1024 / 1024).ToString("0.00") + " GB";
            if (total >= 1024 * 1024) return (total / 1024.0 / 1024).ToString("0.0") + " MB";
            if (total >= 1024) return (total / 1024.0).ToString("0") + " KB";
            return total + " B";
        }

        /// <summary>把回收站里的笔记推给前端。</summary>
        public void PushTrash()
        {
            var trashNotes = _store.Db.Notes.Where(n => n.Status == 2).ToList();
            var list = trashNotes.OrderByDescending(n => n.UpdatedAt).Select(ToDto).ToList();

            // 回收站占用的空间：只算还能找到的附件实体 + 缩略图（原文件可能已被移走）
            long bytes = 0;
            int files = 0;
            foreach (var n in trashNotes)
            {
                foreach (var a in (n.Attachments ?? new List<Attachment>()))
                {
                    if (a == null) continue;
                    try { if (!string.IsNullOrEmpty(a.StoredPath) && File.Exists(a.StoredPath)) { bytes += new FileInfo(a.StoredPath).Length; files++; } } catch { }
                    try { string t = ThumbPathV2(a); if (File.Exists(t)) bytes += new FileInfo(t).Length; } catch { }
                }
            }

            // 「摘下来的附件」不分宿主状态：活着的待办上摘下来的也在回收站里
            var atts = new List<TrashAttDto>();
            foreach (var n in _store.Db.Notes)
            {
                if (n.Removed == null || n.Removed.Count == 0) continue;
                string preview = (n.DisplayText ?? "").Replace("\r", " ").Replace("\n", " ").Trim();
                if (preview.Length == 0) preview = (n.Text ?? "").Replace("\r", " ").Replace("\n", " ").Trim();
                if (preview.Length > 60) preview = preview.Substring(0, 60) + "…";
                foreach (var a in n.Removed)
                {
                    if (a == null) continue;
                    atts.Add(new TrashAttDto
                    {
                        noteId = n.Id,
                        noteText = preview,
                        id = a.Id,
                        kind = a.Kind,
                        name = string.IsNullOrEmpty(a.OrigName) ? System.IO.Path.GetFileName(a.StoredPath ?? "") : a.OrigName,
                        size = a.Size,
                        removed = a.RemovedAt
                    });
                    try { if (!string.IsNullOrEmpty(a.StoredPath) && File.Exists(a.StoredPath)) bytes += new FileInfo(a.StoredPath).Length; files++; } catch { }
                }
            }
            atts = atts.OrderByDescending(x => x.removed).ToList();

            string meta = "共 " + trashNotes.Count + " 条 · " + atts.Count + " 个已删除附件 · " + files + " 个文件 · " + FmtBytes(bytes);

            var ser = new DataContractJsonSerializer(typeof(List<NoteDto>));
            var serAtt = new DataContractJsonSerializer(typeof(List<TrashAttDto>));
            string attJson;
            using (var ms2 = new MemoryStream())
            {
                serAtt.WriteObject(ms2, atts);
                attJson = Encoding.UTF8.GetString(ms2.ToArray());
            }
            using (var ms = new MemoryStream())
            {
                ser.WriteObject(ms, list);
                _eval("window.api.setTrash(" + Encoding.UTF8.GetString(ms.ToArray()) + "," + attJson + "," + JsonStr(meta) + ");");
            }
        }

        private static string FmtBytes(long b)
        {
            if (b >= 1024L * 1024 * 1024) return (b / 1024.0 / 1024 / 1024).ToString("0.00") + " GB";
            if (b >= 1024 * 1024) return (b / 1024.0 / 1024).ToString("0.0") + " MB";
            if (b >= 1024) return (b / 1024.0).ToString("0") + " KB";
            return b + " B";
        }

        /// <summary>把字符串塞进 JSON（路径里有反斜杠，必须转义）</summary>
        private static string JsonStr(string s)
        {
            if (s == null) return "\"\"";
            var sb = new System.Text.StringBuilder("\"");
            foreach (char c in s)
            {
                if (c == '\\') sb.Append("\\\\");
                else if (c == '"') sb.Append("\\\"");
                else if (c == '\n') sb.Append("\\n");
                else if (c == '\r') sb.Append("\\r");
                else if (c == '\t') sb.Append("\\t");
                else if (c < ' ') sb.Append(' ');
                else sb.Append(c);
            }
            sb.Append('"');
            return sb.ToString();
        }

        /// <summary>优先级名称数组（10 项，索引对齐前端 NOTE_COLORS）。</summary>
        private string LabelsJson()
        {
            var sb = new System.Text.StringBuilder();
            var list = _store.Labels;
            if (list != null)
            {
                for (int i = 0; i < list.Count; i++)
                {
                    if (i > 0) sb.Append(',');
                    sb.Append(JsonStr(list[i]));
                }
            }
            return sb.ToString();
        }

        /// <summary>chip 顺序（0..9 的排列）。</summary>
        private string OrderJson()
        {
            var sb = new System.Text.StringBuilder();
            var list = _store.LabelOrder;
            if (list != null)
            {
                for (int i = 0; i < list.Count; i++)
                {
                    if (i > 0) sb.Append(',');
                    sb.Append(list[i].ToString(System.Globalization.CultureInfo.InvariantCulture));
                }
            }
            return sb.ToString();
        }

        /// <summary>推设置状态（配色、置顶、自启、窗口尺寸、数据目录/占用、优先级名称、chip 顺序）。</summary>
        public void PushState()
        {
            var st = _store.Settings;
            string json = "{" +
                "\"palette\":" + st.PaletteIndex + "," +
                "\"topmost\":" + (st.Topmost ? "true" : "false") + "," +
                "\"autoStart\":" + (st.AutoStart ? "true" : "false") + "," +
                "\"rightDone\":" + (st.RightDone ? "true" : "false") + "," +
                "\"closeToTray\":" + (st.CloseToTray ? "true" : "false") + "," +
                "\"ocrEngine\":" + JsonStr(st.OcrEngine ?? "space") + "," +
                // 密钥不再回传前端：settings.json 常在 OneDrive 同步目录里，
                // 再经 WebView 传一份等于凭空多两处明文副本。前端拿到空串即「不修改」。
                "\"ocrKey\":\"\"," +
                "\"ocrSecret\":\"\"," +
                "\"ocrSpaceKey\":\"\"," +
                "\"ocrKeySet\":" + ((st.OcrApiKey ?? "").Length > 0 ? "true" : "false") + "," +
                "\"ocrSecretSet\":" + ((st.OcrSecret ?? "").Length > 0 ? "true" : "false") + "," +
                "\"ocrSpaceKeySet\":" + ((st.OcrSpaceKey ?? "").Length > 0 ? "true" : "false") + "," +
                "\"dataRoot\":" + JsonStr(_store.Root) + "," +
                "\"dataSize\":" + JsonStr(_store.DataSizeText) + "," +
                "\"labels\":[" + LabelsJson() + "]," +
                "\"order\":[" + OrderJson() + "]," +
                "\"winW\":" + (int)st.WinW + "," +
                "\"winH\":" + (int)st.WinH +
                "}";
            _eval("window.api.setState(" + json + ");");
        }

        public void PushPalette()
        {
            _eval("window.api.setPalette(" + _store.Settings.PaletteIndex + ");");
        }

        /// <summary>选一个新数据目录：先把现有数据迁移过去，再切过去（无需重启）。</summary>
        private void PickDataRoot()
        {
            try
            {
                using (var dlg = new System.Windows.Forms.FolderBrowserDialog())
                {
                    dlg.Description = "选择随记的数据目录（放到 OneDrive 里即可跨端同步）";
                    dlg.ShowNewFolderButton = true;
                    try { dlg.SelectedPath = _store.Root; } catch { }
                    if (dlg.ShowDialog() != System.Windows.Forms.DialogResult.OK) return;

                    string msg;
                    string target = dlg.SelectedPath;
                    if (!_store.SwitchRoot(target, out msg))
                    {
                        _log("切换数据目录失败：" + msg);
                        System.Windows.MessageBox.Show("切换失败：" + msg, "随记");
                        return;
                    }
                    _log("数据目录切换 → " + _store.Root + "（" + msg + "）");
                    if (OnDataRootChanged != null) OnDataRootChanged(_store.Root);
                    System.Windows.MessageBox.Show(
                        "数据目录已切换到：\n" + _store.Root + "\n\n" + msg + "\n\n不用重启，已经生效。",
                        "随记");
                }
            }
            catch (Exception ex) { _log("切换数据目录异常 " + ex.Message); }
        }

        /// <summary>打开系统文件选择框，把选中的文件挂到一条新笔记上。</summary>
        private void PickFiles()
        {
            try
            {
                var dlg = new System.Windows.Forms.OpenFileDialog
                {
                    Multiselect = true,
                    Title = "选择要加入笔记的文件"
                };
                if (dlg.ShowDialog() != System.Windows.Forms.DialogResult.OK) return;

                Note last = null;
                foreach (var f in dlg.FileNames)
                {
                    if (!File.Exists(f)) continue;
                    last = last ?? _store.AddNote("", "");
                    var att = _store.AddAttachment(last, f, false);
                }
                if (last != null)
                {
                    _store.Save();
                    PushAll();
                    Hint("已加入 " + dlg.FileNames.Length + " 个文件");
                }
            }
            catch (Exception ex) { _log("选文件失败 " + ex.Message); }
        }

        /// <summary>
        /// 网页拖入的文件：JS 只能拿到内容（浏览器安全策略不允许读本地路径），
        /// 所以把 base64 传过来，落地到 blobs 目录再建附件。
        /// </summary>
        private void AddFileFromBase64(string name, string b64)
        {
            try
            {
                if (string.IsNullOrEmpty(b64)) return;

                var note = _store.AddNote("", "");
                string dir = Path.Combine(_store.BlobDir, note.Id);
                Directory.CreateDirectory(dir);
                string target = Path.Combine(dir, name);

                byte[] bytes = Convert.FromBase64String(b64);
                File.WriteAllBytes(target, bytes);

                note.Attachments.Add(new Attachment
                {
                    Kind = GuessKind(name),
                    OrigName = name,
                    StoredPath = target,
                    Size = bytes.Length,
                    Linked = false
                });
                _store.Save();
                PushAll();
                Hint("已加入 " + name);
            }
            catch (Exception ex) { _log("拖入失败 " + ex.Message); }
        }

        /// <summary>
        /// 拖进来的多个文件：targetId 为空就新建一条笔记，否则加到那条笔记上。
        /// 顺便给图片生成缩略图（拖入路径以前完全不生成，所以只有图标没有缩略图）。
        /// </summary>
        private void AddFilesFromBase64(string targetId, string[] p, int start, int count)
        {
            try
            {
                Note note = string.IsNullOrEmpty(targetId) ? null : Find(targetId);
                if (note == null) note = _store.AddNote("", "");

                int added = 0;
                for (int i = 0; i < count; i++)
                {
                    int k = start + i * 2;
                    if (k + 1 >= p.Length) break;
                    string name = p[k];
                    string b64 = p[k + 1];
                    if (string.IsNullOrEmpty(name) || string.IsNullOrEmpty(b64)) continue;
                    // 只留文件名本体：拖拽源可能带来路径/含斜杠的名字
                    try { name = Path.GetFileName(name.Replace('\\', '/')); } catch { }
                    if (string.IsNullOrEmpty(name)) continue;

                    try
                    {
                        string dir = Path.Combine(_store.BlobDir, note.Id);
                        Directory.CreateDirectory(dir);
                        string target = Path.Combine(dir, name);
                        int n = 1;
                        while (File.Exists(target))
                        {
                            target = Path.Combine(dir,
                                Path.GetFileNameWithoutExtension(name) + " (" + (++n) + ")" + Path.GetExtension(name));
                        }

                        byte[] bytes = Convert.FromBase64String(b64);
                        File.WriteAllBytes(target, bytes);

                        if (note.Attachments == null) note.Attachments = new List<Attachment>();
                        var a = new Attachment
                        {
                            Id = Guid.NewGuid().ToString("N"),
                            Kind = GuessKind(name),
                            OrigName = name,
                            StoredPath = target,
                            Size = bytes.Length,
                            Linked = false
                        };
                        note.Attachments.Add(a);
                        added++;
                    }
                    catch (Exception ex) { _log("拖入失败 " + name + "： " + ex.Message); }
                }

                if (added > 0)
                {
                    _store.TouchQuiet(note);
                    _store.Save();
                    PushAll();
                    Hint(added > 1 ? ("已加入 " + added + " 个文件") : "已加入文件");
                }
            }
            catch (Exception ex) { _log("批量拖入失败 " + ex.Message); }
        }

        /* ---------------- 大文件分片上传（无大小上限） ----------------
           页面拿到的是 File 对象（浏览器不给本地路径），大文件又不能整块 base64，
           所以按 2MB 切片顺序送过来：临时文件 → 收完搬进 blobs → 建附件。
           失败要把状态和原因回给页面，页面据此把占位块变成红色「失败」。 */

        private void UpBegin(string[] p)
        {
            // upbegin|token|targetId|name|size
            if (p.Length < 5) return;
            string token = p[1];
            if (string.IsNullOrEmpty(token)) return;
            Upload old;
            if (_uploads.TryGetValue(token, out old)) UpCancel(new[] { "upcancel", token });

            string name = p[3] ?? "file";
            try { name = Path.GetFileName(name.Replace('\\', '/')); } catch { }
            if (string.IsNullOrWhiteSpace(name)) name = "file";

            long size = 0;
            long.TryParse(p[4], out size);

            try
            {
                // 草稿的临时分片放草稿目录里（启动时会整目录清掉，不会和正式上传混淆）；
                // 微信聊天记录拖进输入框时仍然走「拆成多条待办」，不能挂在草稿上。
                bool isDraft = (p[2] ?? "") == "__draft__" && !WeChatRecord.IsChatRecordName(name);
                string targetId = (p[2] ?? "");
                if ((p[2] ?? "") == "__draft__" && !isDraft) targetId = "";
                string tmpDir = isDraft
                    ? _draft.TmpDir
                    : Path.Combine(Path.GetTempPath(), "TempNotes-upload");
                Directory.CreateDirectory(tmpDir);
                string tmp = Path.Combine(tmpDir, token + ".part");
                var u = new Upload
                {
                    Token = token,
                    Name = name,
                    TargetId = isDraft ? "__draft__" : targetId,
                    TempPath = tmp,
                    Size = size,
                    Fs = new FileStream(tmp, FileMode.Create, FileAccess.Write, FileShare.None, 1 << 16)
                };
                _uploads[token] = u;
                _log("上传开始 " + name + " " + (size / 1048576.0).ToString("0.0") + "MB");
                if (WeChatRecord.IsChatRecordName(name))
                    Hint("正在读取微信聊天记录，请稍候…");
            }
            catch (Exception ex)
            {
                _log("上传开始失败 " + name + " " + ex.Message);
                _eval("window.api.upFail&&window.api.upFail('" + Js(token) + "','" + Js("无法创建临时文件") + "')");
                UpBatchStep();
            }
        }

        private void UpChunk(string[] p)
        {
            // upchunk|token|base64
            if (p.Length < 3) return;
            Upload u;
            if (!_uploads.TryGetValue(p[1], out u)) return;
            try
            {
                byte[] bytes = Convert.FromBase64String(p[2]);
                u.Fs.Write(bytes, 0, bytes.Length);
                u.Got += bytes.Length;
            }
            catch (Exception ex) { UpFail(u, "写入失败：" + ex.Message); }
        }

        private void UpEnd(string[] p)
        {
            if (p.Length < 2) return;
            Upload u;
            if (!_uploads.TryGetValue(p[1], out u)) return;
            _uploads.Remove(u.Token);

            try
            {
                u.Fs.Flush();
                u.Fs.Dispose();
                u.Fs = null;

                // 分片是 2MB 一条，少一条 / 提前 upend 都不会报错 —— 这里必须自己对总字节数，
                // 否则缺片的文件会以 Got 为大小落成「完整附件」，用户以为存好了、其实打不开。
                if (u.Size > 0 && u.Got != u.Size)
                {
                    UpFail(u, "传输不完整：收到 " + u.Got + " / " + u.Size + " 字节");
                    return;
                }
                try
                {
                    var ti = new FileInfo(u.TempPath);
                    if (u.Size > 0 && ti.Length != u.Size)
                    {
                        UpFail(u, "落盘前校验失败：临时文件 " + ti.Length + " 字节，应为 " + u.Size);
                        return;
                    }
                }
                catch (Exception ex) { UpFail(u, "临时文件不可读：" + ex.Message); return; }

                // 微信偶尔会拖出一个 0 字节的聊天记录包（内容还没生成好/该卡片不支持导出）。
                // 这种绝不能落成空白附件卡，直接提示用户重拖。
                if (WeChatRecord.IsChatRecordName(u.Name) && u.Got == 0)
                {
                    try { if (File.Exists(u.TempPath)) File.Delete(u.TempPath); } catch { }
                    _eval("window.api.upDone&&window.api.upDone('" + Js(u.Token) + "','');");
                    UpBatchStep();
                    Hint("微信这次没有导出内容，请重新多选后再拖");
                    _log("微信聊天记录空包，已忽略");
                    try { _eval("window.api.progStage&&window.api.progStage(0);"); } catch { }
                    return;
                }

                // 微信「多选消息 → 拖出」会生成 聊天记录_日期_时间.zip。
                // 在它被当成普通附件落盘之前拆开，一条消息生成一条待办；
                // 解析失败则继续走下面的普通附件逻辑，不影响正常文件拖入。
                int wxCount;
                if (WeChatRecord.IsChatRecordName(u.Name) && TryAddWeChatMessages(u.TempPath, out wxCount))
                {
                    try { if (File.Exists(u.TempPath)) File.Delete(u.TempPath); } catch { }
                    _eval("window.api.upDone&&window.api.upDone('" + Js(u.Token) + "','');");
                    UpBatchStep();
                    Hint("已拆成 " + wxCount + " 条待办");
                    _log("微信聊天记录拆条 " + wxCount + " 条");
                    return;
                }

                // 输入框草稿：只落草稿目录，不建待办 —— 等用户按 Enter 才提交
                if (u.TargetId == "__draft__")
                {
                    DraftAttach(u);
                    return;
                }

                Note note = string.IsNullOrEmpty(u.TargetId) ? null : Find(u.TargetId);
                if (note == null && u.TargetId == "__ocr__")
                {
                    // 截图识别：不落附件，拿临时文件跑 OCR，识别出的每一行建一条待办。
                    string tmp = u.TempPath;
                    _eval("window.api.upDone&&window.api.upDone('" + Js(u.Token) + "','');");
                    UpBatchStep();
                    Hint("正在识别截图…");
                    _log("截图识别开始 " + u.Name);
                    var th = new Thread(() =>
                    {
                        var st0 = _store.Settings;
                        var lines = OcrHelper.Recognize(tmp, st0.OcrEngine, st0.OcrApiKey, st0.OcrSecret, st0.OcrSpaceKey);
                        var todos = OcrHelper.SplitTodos(lines);
                        try { if (File.Exists(tmp)) File.Delete(tmp); } catch { }
                        Action apply = () =>
                        {
                            if (todos.Count == 0)
                            {
                                Hint(string.IsNullOrEmpty(OcrHelper.LastError)
                                    ? "这张截图里没认出任待办文字"
                                    : ("识别失败：" + OcrHelper.LastError));
                                _log("截图识别无结果 " + (OcrHelper.LastError ?? ""));
                                _log("截图识别无结果");
                                return;
                            }
                            long mx = 0;
                            foreach (var x in _store.Db.Notes)
                            {
                                if (x == null || x.Status != 0) continue;
                                long k = x.SortKey;
                                if (k > mx) mx = k;
                            }
                            for (int i = 0; i < todos.Count; i++)
                            {
                                var nn = new Note();
                                nn.Text = todos[i];
                                nn.Sort = mx + (todos.Count - i);   // 第一行排最上面
                                _store.Db.Notes.Add(nn);
                            }
                            _store.Save();
                            PushAll();
                            Hint("识别出 " + todos.Count + " 条待办");
                            _log("截图识别完成 " + todos.Count + " 条");
                        };
                        if (OnUiThread != null) { try { OnUiThread(apply); } catch { } }
                        else { try { apply(); } catch { } }
                    })
                    { IsBackground = true, Name = "TempNotesOcr" };
                    th.Start();
                    return;
                }
                if (note == null)
                {
                    // 同一批拖入（一次多个文件到输入框/空白处）只新建一条笔记，
                    // 后面的文件都挂到它上面；否则每个文件各生成一条待办。
                    if (!string.IsNullOrEmpty(_upBatchNoteId)) note = Find(_upBatchNoteId);
                    if (note == null)
                    {
                        note = _store.AddNote("", "");
                        _upBatchNoteId = note.Id;
                    }
                }

                string dir = Path.Combine(_store.BlobDir, note.Id);
                Directory.CreateDirectory(dir);
                string target = Path.Combine(dir, u.Name);
                int n = 1;
                while (File.Exists(target))
                {
                    target = Path.Combine(dir, Path.GetFileNameWithoutExtension(u.Name) +
                        " (" + (++n) + ")" + Path.GetExtension(u.Name));
                }
                File.Move(u.TempPath, target);

                if (note.Attachments == null) note.Attachments = new List<Attachment>();
                var a = new Attachment
                {
                    Id = Guid.NewGuid().ToString("N"),
                    Kind = GuessKind(u.Name),
                    OrigName = Path.GetFileName(target),
                    StoredPath = target,
                    Size = u.Got,
                    Linked = false
                };
                note.Attachments.Add(a);
                _store.TouchQuiet(note);
                _store.Save();
                _upThumbPending.Add(a);
                UpBatchStep();
                _log("上传完成 " + u.Name + " " + (u.Got / 1048576.0).ToString("0.0") + "MB");
                _eval("window.api.upDone&&window.api.upDone('" + Js(u.Token) + "','" + Js(a.Id) + "')");
            }
            catch (Exception ex) { UpFail(u, ex.Message); }
        }

        private void UpCancel(string[] p)
        {
            if (p.Length < 2) return;
            Upload u;
            if (!_uploads.TryGetValue(p[1], out u)) return;
            _uploads.Remove(p[1]);
            try { if (u.Fs != null) u.Fs.Dispose(); } catch { }
            try { if (File.Exists(u.TempPath)) File.Delete(u.TempPath); } catch { }
            UpBatchStep();
        }

        private void UpFail(Upload u, string why)
        {
            if (u == null) return;
            if (_uploads.ContainsKey(u.Token)) _uploads.Remove(u.Token);
            try { if (u.Fs != null) u.Fs.Dispose(); } catch { }
            try { if (File.Exists(u.TempPath)) File.Delete(u.TempPath); } catch { }
            _log("上传失败 " + u.Name + " " + why);
            _eval("window.api.upFail&&window.api.upFail('" + Js(u.Token) + "','" + Js(why) + "')");
            Hint("复制失败：" + u.Name);
            UpBatchStep();
        }

        /// <summary>一批收完了才重渲染 + 排缩略图（提前渲染会把同批没传完的卡片冲掉）。</summary>
        private void UpBatchStep()
        {
            if (_upBatchRemain > 0) _upBatchRemain--;
            if (_upBatchRemain > 0) return;
            _upBatchNoteId = "";
            var done = new List<Attachment>(_upThumbPending);
            _upThumbPending.Clear();
            PushAll();
            foreach (var a in done) QueueThumb(a);
            // 这一批到此为止：把页面底部那条进度收掉。
            // 以前只有「微信聊天记录拆条」那条路会自己收，普通文件 / 拆条结束都没人收，
            // 提示就一直挂在最下面（2026-11-19 用户反馈）。
            try { _eval("window.api.progStage&&window.api.progStage(0);"); } catch { }
            if (done.Count > 0) Hint(done.Count > 1 ? ("已加入 " + done.Count + " 个文件") : "已加入文件");
        }

        /// <summary>
        /// 把微信聊天记录 zip 里的每条消息建成一条待办。
        /// 顺序按聊天记录原顺序：第一条 Sort 最大，列表里就排在最上面。
        /// </summary>
        private bool TryAddWeChatMessages(string zipPath, out int count)
        {
            count = 0;

            // 媒体实体（图片/视频/文件）要落到库里的 blobs 下，但每条消息各占一个笔记目录，
            // 而解析时还不知道哪个笔记 id。先解到库里一个临时目录，建完笔记再搬进去。
            // 放库里而不是 %TEMP%：避免跨盘复制，也避开系统临时目录被清理/被别的程序占着的情况。
            string mediaDir = Path.Combine(_store.BlobDir, "_wx-tmp", Guid.NewGuid().ToString("N"));
            List<WeChatRecord.Message> messages;
            try
            {
                if (!WeChatRecord.TryParse(zipPath, mediaDir, out messages) || messages == null || messages.Count == 0)
                    return false;
            }
            catch
            {
                try { if (Directory.Exists(mediaDir)) Directory.Delete(mediaDir, true); } catch { }
                return false;
            }

            try
            {
                // 阶段③：解压 + 逐条建待办。解压本身没有回调，先给「在处理」，
                // 之后每建几条回报一次真实条数。
                try { _eval("window.api.progStage&&window.api.progStage(3,0,0,'正在解压聊天记录…');"); } catch { }
                long maxSort = 0;
                foreach (var x in _store.Db.Notes)
                {
                    if (x == null || x.Status != 0) continue;
                    long k = x.SortKey;
                    if (k > maxSort) maxSort = k;
                }

                var pending = new List<KeyValuePair<string, WeChatRecord.Message>>();
                int mediaCount = 0;
                for (int i = 0; i < messages.Count; i++)
                {
                    bool hasMedia = !string.IsNullOrEmpty(messages[i].MediaPath) && File.Exists(messages[i].MediaPath);

                    Note note = new Note();
                    // 图片/视频/文件：用户要的是「这条待办就是那个附件」，不是文件名文字。
                    // 所以有实体时正文留空，卡片上只有附件本身；双击卡片走的也是
                    // 「复制附件」分支（Text 为空才走 copyatts）。
                    // 只有 zip 里找不到实体时才退回显示原文，免得变成一张空白卡。
                    note.Text = hasMedia ? "" : (messages[i].RawText ?? "");
                    // 链接消息：正文和链接拆开；首屏先用本地标题种子，后台只补 Link。
                    note.DisplayText = "";
                    if (!hasMedia && !string.IsNullOrEmpty(messages[i].Url))
                    {
                        string mu = messages[i].Url;
                        note.Text = RemoveUrl(note.Text, mu);
                        NoteLinks.Set(note, new List<NoteLink> { new NoteLink
                        {
                            Url = LinkResolver.CleanUrl(mu),
                            Title = messages[i].TitleSeed ?? "",
                            Author = ""
                        } });
                    }
                    else if (!hasMedia && string.IsNullOrEmpty(messages[i].Url))
                    {
                        // 只有标题、没有 URL 的卡片（B站/小程序）保留旧展示文本兜底
                        note.DisplayText = string.IsNullOrEmpty(messages[i].DisplayText)
                            ? (messages[i].RawText ?? "") : messages[i].DisplayText;
                    }
                    note.Sort = maxSort + (messages.Count - i);
                    _store.Db.Notes.Add(note);
                    pending.Add(new KeyValuePair<string, WeChatRecord.Message>(note.Id, messages[i]));

                    // 真实条数回报（每 1/40 一次，最多 40 次，避免刷爆）
                    if (messages.Count > 1)
                    {
                        int step = Math.Max(1, messages.Count / 40);
                        if (i % step == 0 || i == messages.Count - 1)
                        {
                            try
                            {
                                _eval("window.api.progStage&&window.api.progStage(3," +
                                      (i + 1) + "," + messages.Count + ");");
                            }
                            catch { }
                        }
                    }

                    // 图片/视频/文件：搬进这条笔记自己的 blobs 目录，挂成附件。
                    // 以前只把 "[图片] xxx.jpg" 当纯文本，用户看到的只有文件名，内容全丢了。
                    if (hasMedia)
                    {
                        try
                        {
                            if (note.Attachments == null) note.Attachments = new List<Attachment>();
                            // 批量导入：这里不能每条都落盘。以前 AddAttachment 内部 Touch→Save，
                            // 每张图就触发一次全量合并 + 签名 + 写盘，500 条消息就是 500 次。
                            // 传 save:false，循环外统一 Save 一次。
                            var att = _store.AddAttachment(note, messages[i].MediaPath, true, false);
                            if (att != null)
                            {
                                att.Kind = messages[i].MediaKind ?? "file";
                                mediaCount++;
                            }
                        }
                        catch (Exception ex) { _log("聊天记录媒体挂载失败 " + ex.Message); }
                    }
                }
                _store.Save();
                count = messages.Count;

                // 标题解析 / 短链要联网，绝不能在拖入线程里做（会卡住界面）。
                // 先按原文落卡，后台再逐条补展示文本。
                QueueWeChatEnrich(pending);
                if (mediaCount > 0) _log("聊天记录媒体已挂载 n=" + mediaCount);
                return true;
            }
            catch (Exception ex)
            {
                _log("微信聊天记录建待办失败 " + ex.Message);
                return false;
            }
            finally
            {
                // 临时目录里的实体已经复制进 blobs，原样删掉。
                try { if (Directory.Exists(mediaDir)) Directory.Delete(mediaDir, true); } catch { }
                // 顺手收掉空的 _wx-tmp 父目录，别在 blobs 里留一个永久空壳。
                try
                {
                    string parent = Path.Combine(_store.BlobDir, "_wx-tmp");
                    if (Directory.Exists(parent) && Directory.GetFileSystemEntries(parent).Length == 0)
                        Directory.Delete(parent, true);
                }
                catch { }
            }
        }

        /// <summary>
        /// 后台补展示文本：标题解析 + 短链都要联网，放在独立线程里串行做，
        /// 拖入路径立即返回。
        ///
        /// 关键：只在「全部解析完」之后一次性回 UI 线程写盘 + 推页面。
        /// 早期版本每解析完一条就 Save+PushAll，页面被连续重绘，
        /// 卡片位置来回跳（用户实测「待办条不断切换排序」）。
        /// </summary>
        private void QueueWeChatEnrich(List<KeyValuePair<string, WeChatRecord.Message>> pending)
        {
            if (pending == null || pending.Count == 0) return;
            var work = new List<KeyValuePair<string, WeChatRecord.Message>>(pending);
            var t = new Thread(() =>
            {
                var updates = new List<Tuple<string, string, string, string, string>>();
                // id / url / title / author / legacy display
                try
                {
                    foreach (var kv in work)
                    {
                        string id = kv.Key;
                        var msg = kv.Value;
                        if (msg == null) continue;

                        string title = "", author = "", display = "";
                        try
                        {
                            if (!string.IsNullOrEmpty(msg.Url))
                            {
                                LinkResolver.Enriched e = LinkResolver.EnrichUrl(msg.Url, msg.TitleSeed);
                                if (e != null)
                                {
                                    title = e.Title ?? "";
                                    author = e.Author ?? "";
                                }
                            }
                            else if (msg.TitleOnly)
                            {
                                LinkResolver.Enriched e = LinkResolver.EnrichTitle(msg.TitleSeed);
                                if (e != null)
                                    display = WeChatRecord.BuildCardDisplay(e.Title,
                                        string.IsNullOrEmpty(e.Url) ? e.SearchUrl : e.Url);
                            }
                        }
                        catch (Exception ex) { _log("链接解析失败 " + ex.Message); }

                        if (string.IsNullOrEmpty(title) && string.IsNullOrEmpty(author) &&
                            string.IsNullOrEmpty(display)) continue;
                        updates.Add(Tuple.Create(id, msg.Url ?? "", title, author, display));
                    }
                }
                catch (Exception ex) { _log("微信链接解析线程失败 " + ex.Message); }

                if (updates.Count == 0) return;

                Action apply = () =>
                {
                    int n = 0;
                    foreach (var u in updates)
                    {
                        Note note = Find(u.Item1);
                        if (note == null) continue;                     // 用户已经删掉了，别复活

                        if (!string.IsNullOrEmpty(u.Item2))
                        {
                            NoteLink hit = null;
                            foreach (var lk in NoteLinks.Get(note))
                                if (string.Equals(lk.Url, LinkResolver.CleanUrl(u.Item2), StringComparison.OrdinalIgnoreCase)) { hit = lk; break; }
                            if (hit == null) continue;
                            hit.Title = LooksLikeUrl(u.Item3) ? "" : u.Item3;
                            hit.Author = u.Item4;
                            note.DisplayText = "";
                            try
                            {
                                _eval("window.api.setNoteLinks&&window.api.setNoteLinks('" +
                                      Js(note.Id) + "'," + LinksJson(note) + ");");
                            }
                            catch { }
                            n++;
                            continue;
                        }

                        // 只有标题的旧卡片：仍然走 display 兜底
                        if (string.IsNullOrEmpty(u.Item5)) continue;
                        if (string.IsNullOrEmpty(note.DisplayText)) continue;
                        note.DisplayText = u.Item5;
                        try { _eval("window.api.setNoteDisplay&&window.api.setNoteDisplay('" + Js(note.Id) + "'," + JsonStr(u.Item5) + ");"); }
                        catch { }
                        n++;
                    }
                    if (n == 0) return;
                    _store.Save();      // 落盘一次，不推全量
                    _log("微信链接解析完成 n=" + n);
                };

                var ui = OnUiThread;
                if (ui != null) { try { ui(apply); } catch (Exception ex) { _log("链接解析回填失败 " + ex.Message); } }
                else { try { apply(); } catch (Exception ex) { _log("链接解析回填失败 " + ex.Message); } }
            })
            { IsBackground = true, Name = "TempNotesLink" };
            t.Start();
        }

        /// <summary>
        /// 单条拖入/输入的分享文本 → 「正文 + 只读链接卡」。
        /// 正文和链接必须拆开：Text 只留用户正文，URL 和解析结果进 Link。
        /// 只处理「文本里带 http(s) 链接」的情况；纯文字待办原样不动。
        /// </summary>
        private void TryMakeLinkCard(Note n)
        {
            if (n == null) return;
            string raw = n.Text ?? "";
            if (raw.Length == 0) return;
            // 新规则（2860）：只有「这段内容的核心就是链接」（纯链接 / 分享文案）才成卡；
            // 正文里顺带一条链接，留在正文里。
            LinkScan scan = LinkCore.Analyze(raw);
            if (scan == null) return;
            n.Text = LinkCore.RemoveAdded("", raw);
            n.DisplayText = "";
            AddCoreLinks(n, scan);
        }

        /// <summary>把一次扫描到的链接加进这条待办（已有的同 URL 跳过），新链排后台补标题。</summary>
        private void AddCoreLinks(Note n, LinkScan scan)
        {
            if (n == null || scan == null) return;
            var cur = new List<NoteLink>(NoteLinks.Get(n));
            bool first = true;
            for (int i = 0; i < scan.Urls.Count; i++)
            {
                string clean = LinkResolver.CleanUrl(scan.Urls[i]);
                if (string.IsNullOrEmpty(clean)) continue;
                bool exists = false;
                for (int j = 0; j < cur.Count; j++)
                    if (string.Equals(cur[j].Url, clean, StringComparison.OrdinalIgnoreCase)) { exists = true; break; }
                if (exists) continue;
                string seed = first ? (scan.Seed ?? "") : "";
                if (LooksLikeUrl(seed)) seed = "";
                cur.Add(new NoteLink { Url = clean, Title = seed, Author = "" });
                QueueLinkEnrich(n.Id, clean, seed);
                first = false;
            }
            NoteLinks.Set(n, cur);
        }

        /// <summary>
        /// 编辑保存（update）：只看「这次新加的那一段」，是纯链接/分享文案就摘出来成卡（可多张），
        /// 否则整段当普通正文。
        /// </summary>
        private void ApplyCoreLinksOnEdit(Note n, string newText)
        {
            if (n == null) return;
            string oldText = n.Text ?? "";
            string added = LinkCore.AddedPart(oldText, newText);
            LinkScan scan = LinkCore.Analyze(added);
            if (scan == null)
            {
                n.Text = newText;
                return;
            }
            n.Text = LinkCore.RemoveAdded(oldText, newText);
            n.DisplayText = "";
            // 新加的这段里已经成卡的 URL 别重复留在正文里
            AddCoreLinks(n, scan);
        }

        /// <summary>把正文里同一个 URL 去掉；只用于链接已经单独存进 Link 的场景。</summary>
        private static string RemoveUrl(string text, string url)
        {
            if (string.IsNullOrEmpty(text) || string.IsNullOrEmpty(url)) return text ?? "";
            string outp = text.Replace(url, "").Trim();
            // 清掉链接被删后留下的空行
            while (outp.Contains("\n\n\n")) outp = outp.Replace("\n\n\n", "\n\n");
            return outp;
        }

        /// <summary>后台把标题/作者补全，只更新这一条笔记的 Link，不碰正文。</summary>
        private void QueueLinkEnrich(string noteId, string url, string seed)
        {
            if (string.IsNullOrEmpty(noteId) || string.IsNullOrEmpty(url)) return;
            var t = new Thread(() =>
            {
                LinkResolver.Enriched e = null;
                try { e = LinkResolver.EnrichUrl(url, seed); }
                catch (Exception ex) { _log("单条链接解析失败 " + ex.Message); }
                if (e == null) return;

                string title = e.Title ?? "";
                string author = e.Author ?? "";
                if (LooksLikeUrl(title) || string.Equals(title, url, StringComparison.OrdinalIgnoreCase))
                    title = "";
                if (string.IsNullOrEmpty(title) && string.IsNullOrEmpty(author)) return;

                Action apply = () =>
                {
                    Note note = Find(noteId);
                    if (note == null) return;                       // 已经被删掉了，别复活
                    NoteLink hit = null;
                    foreach (var lk in NoteLinks.Get(note))
                        if (string.Equals(lk.Url, url, StringComparison.OrdinalIgnoreCase)) { hit = lk; break; }
                    if (hit == null) return;
                    if (hit.Title == title && hit.Author == author) return;
                    hit.Title = title;
                    hit.Author = author;
                    note.DisplayText = "";                          // 旧字段不再参与显示
                    _store.Save();
                    try
                    {
                        _eval("window.api.setNoteLinks&&window.api.setNoteLinks('" +
                              Js(note.Id) + "'," + LinksJson(note) + ");");
                    }
                    catch { }
                    _log("单条链接标题补全 " + url);
                };

                var ui = OnUiThread;
                if (ui != null) { try { ui(apply); } catch { } }
                else { try { apply(); } catch { } }
            })
            { IsBackground = true, Name = "TempNotesLink1" };
            t.Start();
        }

        /// <summary>Link 对象序列化成 JS 字面量（只含 url/title/author 三个字段）。</summary>
        private static string LinkJson(NoteLink l)
        {
            if (l == null) return "null";
            return "{\"url\":" + JsonStr(l.Url ?? "") +
                   ",\"title\":" + JsonStr(l.Title ?? "") +
                   ",\"author\":" + JsonStr(l.Author ?? "") + "}";
        }

        /// <summary>整份链接列表的 JS 字面量（给 window.api.setNoteLinks 用）。</summary>
        private static string LinksJson(Note n)
        {
            var sb = new StringBuilder("[");
            var list = NoteLinks.Get(n);
            for (int i = 0; i < list.Count; i++)
            {
                if (i > 0) sb.Append(',');
                sb.Append(LinkJson(list[i]));
            }
            return sb.Append(']').ToString();
        }

        /// <summary>标题位上一旦是 URL，就当成没解析出标题，别在卡片里把链接画两遍。</summary>
        private static bool LooksLikeUrl(string s)
        {
            string t = (s ?? "").Trim();
            return t.StartsWith("http://", StringComparison.OrdinalIgnoreCase)
                || t.StartsWith("https://", StringComparison.OrdinalIgnoreCase)
                || t.StartsWith("www.", StringComparison.OrdinalIgnoreCase);
        }

        /// <summary>
        /// 一次性迁移：把历史卡片里 TinyURL 短链换回原文里的真实地址。
        /// TinyURL 现在会把老接口生成的短链判成过期，先跳 preview/deprecated 提示页，
        /// 用户点开要多等几秒。DisplayText 形如 "标题\n[锚文本](url)"
        /// （v2843 之前是 "**标题**\n…"，两种都要认），真实地址一直在 Text 里，重建一次即可。
        /// </summary>
        public void FixDeprecatedShortLinks()
        {
            int n = 0;
            foreach (var note in _store.Db.Notes)
            {
                if (note == null) continue;
                string d = note.DisplayText;
                if (string.IsNullOrEmpty(d)) continue;
                if (d.IndexOf("](http", StringComparison.Ordinal) < 0) continue;   // 不是链接卡

                string real = WeChatRecord.FirstUrl(note.Text ?? "");
                if (string.IsNullOrEmpty(real)) continue;
                if (real.IndexOf("tinyurl.com", StringComparison.OrdinalIgnoreCase) >= 0) continue;

                // 已经是「[真实地址](真实地址)」就不用动；否则（TinyURL 短链、
                // 或者上一版改成域名锚文本的）统一重建。
                if (d.IndexOf("[" + real + "](" + real + ")", StringComparison.Ordinal) >= 0) continue;

                // v2843：标题行不再带 ** 包裹。这里两种格式都要认，
                // 否则新格式的卡片走到这条路会被抽成空标题、只剩一条光链接。
                string title = "";
                int nl = d.IndexOf('\n');
                string head = nl > 0 ? d.Substring(0, nl) : "";
                if (head.Length > 4 && head.StartsWith("**", StringComparison.Ordinal)
                    && head.EndsWith("**", StringComparison.Ordinal))
                    title = head.Substring(2, head.Length - 4);      // 旧格式
                else if (head.Length > 0 && head.IndexOf("](http", StringComparison.Ordinal) < 0)
                    title = head;                                     // 新格式：第一行就是标题

                note.DisplayText = WeChatRecord.BuildCardDisplay(title, real);
                n++;
            }
            if (n > 0)
            {
                _store.Save();
                _log("修正链接卡片 n=" + n);
            }
        }

        /// <summary>
        /// v2843 一次性迁移：链接卡标题不再加粗。
        /// 旧数据形如 "**标题**\n[url](url)"，新格式是 "标题\n[url](url)"；
        /// 标题就是链接本身时（用户只粘了一个地址）只留链接那一行，不再显示两遍。
        ///
        /// 只做「去掉包裹的 **」这一件事，**不重新解析** —— 后台补出来的真标题
        /// 在 Text 里根本没有，重建会把标题打回成一条光秃秃的 URL。
        /// 幂等：第一行没有 ** 就跳过，每次启动跑一遍没有副作用。
        /// </summary>
        public void NormalizeLinkCardDisplay()
        {
            int n = 0;
            foreach (var note in _store.Db.Notes)
            {
                if (note == null) continue;
                string d = note.DisplayText;
                if (string.IsNullOrEmpty(d)) continue;
                if (d.IndexOf("](http", StringComparison.Ordinal) < 0) continue;   // 不是链接卡

                int nl = d.IndexOf('\n');
                string head = nl > 0 ? d.Substring(0, nl) : d;
                if (head.Length < 5) continue;
                if (!head.StartsWith("**", StringComparison.Ordinal)) continue;
                if (!head.EndsWith("**", StringComparison.Ordinal)) continue;

                string title = head.Substring(2, head.Length - 4);
                string rest = nl > 0 ? d.Substring(nl) : "";   // 以 \n 开头

                string rebuilt;
                if (string.IsNullOrEmpty(title) || TitleIsLinkItself(title, d, nl))
                    rebuilt = rest.Length > 0 ? rest.Substring(1) : "";   // 纯 URL 卡：只留链接行
                else
                    rebuilt = title + rest;

                if (rebuilt.Length == 0 || rebuilt == d) continue;
                note.DisplayText = rebuilt;
                n++;
            }
            if (n > 0)
            {
                _store.Save();
                _log("链接卡标题去粗体 n=" + n);
            }
        }

        /// <summary>
        /// 旧数据迁移：把 DisplayText 里的「标题 + 链接」拆成 Link，正文里的 URL 挪进 Link.Url。
        /// 只处理没有 Link 的老笔记；Text 里除 URL 外的每个字都保留。
        /// </summary>
        public void MigrateLinkCards()
        {
            int n = 0;
            var needEnrich = new List<Note>();
            foreach (var note in _store.Db.Notes)
            {
                if (note == null) continue;
                // 已经迁过的也修一次：老 display 的第一行有时本身就是一条 URL
                // （t.co 短链、带不同参数的同一链接），不能把它当标题再显示一遍。
                var have = NoteLinks.Get(note);
                if (have.Count > 0)
                {
                    foreach (var lk in have)
                    {
                        if (LooksLikeUrl(lk.Title) ||
                            string.Equals(lk.Title, lk.Url, StringComparison.OrdinalIgnoreCase))
                        {
                            lk.Title = "";
                            n++;
                        }
                        if (string.IsNullOrEmpty(lk.Title) &&
                            string.IsNullOrEmpty(lk.Author) &&
                            LinkCore.IsShareHost(lk.Url))
                            needEnrich.Add(note);
                    }
                    NoteLinks.Normalize(note);
                    continue;
                }
                string text = note.Text ?? "";
                string url = WeChatRecord.FirstUrl(text);
                if (string.IsNullOrEmpty(url)) continue;

                string title = "";
                string author = "";
                string d = note.DisplayText ?? "";
                if (!string.IsNullOrEmpty(d))
                {
                    int nl = d.IndexOf('\n');
                    string head = (nl > 0 ? d.Substring(0, nl) : d).Trim();
                    if (head.Length > 4 && head.StartsWith("**", StringComparison.Ordinal)
                        && head.EndsWith("**", StringComparison.Ordinal))
                        head = head.Substring(2, head.Length - 4).Trim();
                    if (!string.IsNullOrEmpty(head) &&
                        !string.Equals(head, url, StringComparison.OrdinalIgnoreCase) &&
                        !LooksLikeUrl(head) &&
                        head.IndexOf("](http", StringComparison.OrdinalIgnoreCase) < 0)
                        title = head;
                }

                // X/微博旧格式是 "@作者：正文"，拆成 author + title；
                // 其它平台没有这个前缀就原样保留标题。
                if (title.StartsWith("@", StringComparison.Ordinal))
                {
                    int cut = title.IndexOf('：');
                    if (cut <= 0) cut = title.IndexOf(':');
                    if (cut > 1 && cut < 50)
                    {
                        author = title.Substring(0, cut).Trim();
                        title = title.Substring(cut + 1).Trim();
                    }
                }

                NoteLinks.Set(note, new List<NoteLink> { new NoteLink
                {
                    Url = LinkResolver.CleanUrl(url),
                    Title = title,
                    Author = author
                } });
                note.Text = RemoveUrl(text, url).Trim();
                // 微信导入会在正文前写「[链接]」，那是导入标记，不是用户正文；
                // 标题已经进了 Link.Title，这里把标记和重复的标题一起去掉。
                foreach (var mark in new[] { "[链接]", "【链接】", "[Link]" })
                {
                    if (note.Text.StartsWith(mark, StringComparison.OrdinalIgnoreCase))
                    {
                        note.Text = note.Text.Substring(mark.Length).Trim();
                        break;
                    }
                }
                if (!string.IsNullOrEmpty(title) &&
                    string.Equals(note.Text, title, StringComparison.OrdinalIgnoreCase))
                    note.Text = "";
                note.DisplayText = "";
                n++;
            }
            if (n > 0)
            {
                _store.Save();
                _log("链接数据迁移 n=" + n);
            }

            // 上次解析失败（手机网络访问不了 X）的卡片，桌面有网时顺手补一次；
            // 按更新时间从新到旧排，保证用户刚分享的那条优先；最多 12 条。
            int q = 0;
            foreach (Note note in needEnrich.OrderByDescending(x => x.UpdatedAt))
            {
                if (q >= 12) break;
                Note live = Find(note.Id);
                if (live == null) continue;
                foreach (var lk in NoteLinks.Get(live))
                {
                    if (string.IsNullOrEmpty(lk.Title) && string.IsNullOrEmpty(lk.Author))
                        QueueLinkEnrich(live.Id, lk.Url, "");
                }
                q++;
            }
            if (q > 0) _log("链接补解析排队 n=" + q);
        }

        /// <summary>标题文字是不是就是紧随其后的那条链接地址（纯 URL 卡片）。</summary>
        private static bool TitleIsLinkItself(string title, string display, int nl)
        {
            if (nl <= 0 || nl + 1 >= display.Length) return false;
            string l2 = display.Substring(nl + 1);
            int e2 = l2.IndexOf('\n');
            if (e2 >= 0) l2 = l2.Substring(0, e2);
            l2 = l2.Trim();
            int a = l2.IndexOf("](", StringComparison.Ordinal);
            if (a <= 0 || l2.Length == 0 || l2[0] != '[') return false;
            string anchor = l2.Substring(1, a - 1);
            return string.Equals(title, anchor, StringComparison.OrdinalIgnoreCase);
        }

        /// <summary>塞进单引号 JS 字符串里：转义反斜杠/引号/换行。</summary>
        private static string Js(string s)
        {
            if (string.IsNullOrEmpty(s)) return "";
            return s.Replace("\\", "\\\\").Replace("'", "\\'").Replace("\r", " ").Replace("\n", " ");
        }

        /// <summary>附件重排 / 跨笔记移动。index = -1 表示追加到末尾。</summary>
        private void MoveAttachment(string attId, string toNoteId, int index)
        {
            try
            {
                Note from = null, to = Find(toNoteId);
                Attachment found = null;
                foreach (var n in _store.Db.Notes)
                {
                    if (n.Attachments == null) continue;
                    var a = n.Attachments.FirstOrDefault(x => x.Id == attId);
                    if (a != null) { found = a; from = n; break; }
                }
                if (found == null || to == null) return;

                if (to.Attachments == null) to.Attachments = new List<Attachment>();
                int oldIndex = to.Attachments.IndexOf(found);
                if (from != null && from != to) from.Attachments.Remove(found);
                else if (oldIndex >= 0) to.Attachments.RemoveAt(oldIndex);

                // 同一个列表内移动：index 是按「移除前」的列表算的，移除后要往前挪一位
                if (from == to && oldIndex >= 0 && index > oldIndex) index--;

                if (index < 0 || index > to.Attachments.Count) to.Attachments.Add(found);
                else to.Attachments.Insert(index, found);

                if (from != null) _store.TouchQuiet(from);
                _store.TouchQuiet(to);      // 两条都只盖时间戳，下面统一存一次
                _store.Save();
                PushAll();
                // 附件被拖走的那条如果既没文字也没附件了，整条删掉
                if (from != null && from != to) PruneIfEmpty(from.Id);
            }
            catch (Exception ex) { _log("附件移动失败 " + ex.Message); }
        }

        /// <summary>
        /// 缩略图后台队列：解码大图、取视频首帧都可能上百毫秒，
        /// 不能占着 WPF UI 线程。串行执行，避免多张图同时抢 CPU。
        /// </summary>
        /// <summary>
        /// 页面报告某个附件缺缩略图（生成和全量推送撞车、或缩略图文件丢了）时补一次。
        /// 每个附件每次运行最多补 2 次，避免坏图无限重试。
        /// </summary>
        private void RequeueThumb(string attId)
        {
            if (string.IsNullOrEmpty(attId)) return;
            Attachment att = null;
            foreach (var n in _store.Db.Notes)
            {
                if (n == null || n.Attachments == null) continue;
                att = n.Attachments.FirstOrDefault(x => x != null && x.Id == attId);
                if (att != null) break;
            }
            if (att == null)
            {
                // 草稿里的占位附件不在任何待办上：这里补一条，
                // 否则「生成和渲染撞车」时草稿格会永远停在类型图标上。
                var d = _draft.Snapshot().FirstOrDefault(x => x != null &&
                        string.Equals(x.Id, attId, StringComparison.OrdinalIgnoreCase));
                if (d == null) return;
                att = new Attachment
                {
                    Id = d.Id,
                    Kind = d.Kind,
                    OrigName = d.Name,
                    StoredPath = d.StoredPath,
                    Size = d.Size
                };
            }
            if (att.Kind != "image" && att.Kind != "video") return;

            int tries;
            lock (_thumbTries) { _thumbTries.TryGetValue(attId, out tries); }
            if (tries >= 2) return;
            lock (_thumbTries) { _thumbTries[attId] = tries + 1; }

            try { string old = ThumbPathV2(att); if (File.Exists(old)) File.Delete(old); } catch { }
            lock (_thumbLock) { _thumbQueued.Remove(attId); }
            QueueThumb(att);
            _log("补缩略图 " + (att.OrigName ?? "") + " 第" + (tries + 1) + "次");
        }

        private void SendFileIcon(string attId)
        {
            try
            {
                var a = FindAtt(attId);
                if (a == null)
                {
                    _eval("window.api.iconFail&&window.api.iconFail('" + Js(attId) + "');");
                    return;
                }
                string url = CachedFileIconUrl(a);
                if (!string.IsNullOrEmpty(url))
                {
                    string bust0 = url + (url.IndexOf('?') >= 0 ? "&" : "?") + "v=" + DateTime.UtcNow.Ticks;
                    _eval("window.api.setAttIcon&&window.api.setAttIcon('" + Js(attId) + "','" + Js(bust0) + "');");
                    _log("补文件图标 " + (a.OrigName ?? attId) + " 命中缓存");
                    return;
                }
                // 后台生成完再回推；失败会由 IconWorker 发 iconFail。
                QueueFileIcon(a);
                _log("补文件图标排队 " + (a.OrigName ?? attId));
            }
            catch (Exception ex) { _log("补文件图标异常 " + ex.Message); }
        }

        /// <summary>只读本地图标缓存，绝不碰真实附件路径（UI 线程安全）。</summary>
        private string CachedFileIconUrl(Attachment a)
        {
            try
            {
                if (a == null || string.IsNullOrEmpty(a.Id)) return "";
                string cache = IconCachePath(a);
                if (File.Exists(cache))
                    return "https://thumbs.local/" + Uri.EscapeDataString(Path.GetFileName(cache));
            }
            catch { }
            return "";
        }

        /// <summary>DTO 生成时用：有缓存直接回，没有就排队，先回空。</summary>
        private string QueuedFileIcon(Attachment a)
        {
            string cached = CachedFileIconUrl(a);
            if (!string.IsNullOrEmpty(cached)) return cached;
            QueueFileIcon(a);
            return "";
        }

        /// <summary>把文件图标生成丢到后台串行线程，UI 线程只登记。</summary>
        private void QueueFileIcon(Attachment source)
        {
            if (source == null || string.IsNullOrEmpty(source.Id) || string.IsNullOrEmpty(source.StoredPath)) return;
            if (File.Exists(IconCachePath(source))) return;
            lock (_iconLock)
            {
                if (!_iconQueued.Add(source.Id)) return;
            }

            var a = new Attachment
            {
                Id = source.Id,
                Kind = source.Kind,
                OrigName = source.OrigName,
                StoredPath = source.StoredPath,
                Size = source.Size,
                Linked = source.Linked
            };
            _iconQueue.Add(a);
        }

        private void IconWorker()
        {
            foreach (var a in _iconQueue.GetConsumingEnumerable())
            {
                string url = "";
                try { url = FileIconUrl(a); }
                catch (Exception ex) { _log("文件图标后台异常 " + ex.Message); }
                finally { lock (_iconLock) { _iconQueued.Remove(a.Id); } }

                if (!string.IsNullOrEmpty(url))
                {
                    string bust = url + (url.IndexOf('?') >= 0 ? "&" : "?") + "v=" + DateTime.UtcNow.Ticks;
                    _eval("window.api.setAttIcon&&window.api.setAttIcon('" + Js(a.Id) + "','" + Js(bust) + "');");
                    _log("文件图标后台完成 " + (a.OrigName ?? a.Id));
                }
                else
                {
                    _eval("window.api.iconFail&&window.api.iconFail('" + Js(a.Id) + "');");
                    _log("文件图标后台失败 " + (a.OrigName ?? a.Id) + "（实体未到或取图标失败）");
                }
            }
        }

        private void QueueThumb(Attachment source)
        {
            if (source == null || string.IsNullOrEmpty(source.Id)) return;
            lock (_thumbLock)
            {
                // 本次运行只尝试一次；失败就保持文件图标，避免每次 PushAll 重试。
                if (!_thumbQueued.Add(source.Id)) return;
            }

            var a = new Attachment
            {
                Id = source.Id,
                Kind = source.Kind,
                OrigName = source.OrigName,
                StoredPath = source.StoredPath,
                Size = source.Size,
                Linked = source.Linked
            };
            _thumbQueue.Add(a);
        }

        private void ThumbWorker()
        {
            foreach (var a in _thumbQueue.GetConsumingEnumerable())
            {
                var sw = Stopwatch.StartNew();
                try
                {
                    MakeThumb(a);
                    string url = ThumbUrl(a);
                    // 以前这里是 return —— 一条附件没生成出图就把整个后台线程结束了，
                    // 之后所有图片/视频缩略图都不再生成（视频只剩一个大图标）。
                    if (string.IsNullOrEmpty(url)) { _log("缩略图未生成 " + (a.OrigName ?? "")); continue; }
                    string bust = url + (url.IndexOf('?') >= 0 ? "&" : "?") + "v=" + DateTime.UtcNow.Ticks;
                    _eval("window.api.setAttThumb&&window.api.setAttThumb('" + a.Id + "','" + bust + "');");
                    _log("缩略图后台完成 " + (a.OrigName ?? "") + " " + sw.ElapsedMilliseconds + "ms");
                }
                catch (Exception ex) { _log("缩略图后台失败 " + ex.Message); }
            }
        }

        /// <summary>为图片附件生成缩略图（thumbs/&lt;attId&gt;.png，由 thumbs.local 虚拟主机提供）。</summary>
        public void MakeThumb(Attachment a)
        {
            try
            {
                if (a == null) return;
                // 视频：取系统缩略图（首帧）；系统解不了（如未装 HEVC 的 H.265）就让 ffmpeg 抽帧。
                // 两者都失败才退到系统类型图标，页面至少不会只剩一个大播放按钮。
                if (a.Kind == "video")
                {
                    if (MakeShellThumb(a, 256)) return;
                    if (MakeFfmpegThumb(a, 256)) return;
                    MakeShellThumb(a, 256, false);
                    return;
                }
                if (a.Kind != "image" && EffectiveKind(a) != "image") return;
                if (string.IsNullOrEmpty(a.StoredPath) || !File.Exists(a.StoredPath)) return;

                string outPath = ThumbPathV2(a);
                Directory.CreateDirectory(Path.GetDirectoryName(outPath));

                // ① 常规图片走 GDI+：jpg/png/gif/bmp/webp 它都认，速度也最快。
                if (MakeGdiThumb(a.StoredPath, outPath, 256))
                {
                    _log("缩略图已生成 " + a.OrigName);
                    return;
                }
                // ② GDI+ 不认的（iPhone 的 .heic/.heif、.avif）走 WIC。
                //    这些格式的解码器是系统装的（HEIF 图像扩展），它注册在 WIC 上，
                //    GDI+ 那边根本没有入口——所以以前 .heic 只能落成文件图标。
                if (MakeWicThumb(a.StoredPath, outPath, 256))
                {
                    _log("缩略图已生成(WIC) " + a.OrigName);
                    return;
                }
                // ③ 最后交给系统缩略图提供程序（和资源管理器里看到的那张同一来源）。
                if (MakeShellThumb(a, 256, true, "图片"))
                {
                    _log("缩略图已生成(系统) " + a.OrigName);
                    return;
                }
                _log("缩略图未生成 " + a.OrigName);
            }
            catch (Exception ex) { _log("缩略图失败 " + ex.Message); }
        }

        /// <summary>GDI+ 缩略图：常规位图格式。失败不抛，交给上层换通路。</summary>
        private bool MakeGdiThumb(string srcPath, string outPath, int box)
        {
            try
            {
                using (var src = System.Drawing.Image.FromFile(srcPath))
                {
                    // 显示尺寸 78px，Windows 150% 缩放后需要 117 个物理像素；
                    // 留到 256 是为了高分屏和以后放大显示都不糊。
                    double scale = Math.Min((double)box / src.Width, (double)box / src.Height);
                    int w = Math.Max(1, (int)Math.Round(src.Width * scale));
                    int h = Math.Max(1, (int)Math.Round(src.Height * scale));
                    using (var bmp = new System.Drawing.Bitmap(w, h))
                    using (var g = System.Drawing.Graphics.FromImage(bmp))
                    {
                        g.InterpolationMode = System.Drawing.Drawing2D.InterpolationMode.HighQualityBicubic;
                        g.PixelOffsetMode = System.Drawing.Drawing2D.PixelOffsetMode.HighQuality;
                        g.DrawImage(src, 0, 0, w, h);
                        bmp.Save(outPath, System.Drawing.Imaging.ImageFormat.Png);
                    }
                }
                return new FileInfo(outPath).Length > 0;
            }
            catch (Exception ex)
            {
                // HEIC/AVIF 一定会走到这里（GDI+ 报“内存不足”），属正常分支，日志留一行备查。
                _log("GDI+ 缩略图跳过 " + Path.GetFileName(srcPath) + " : " + ex.Message);
                try { if (File.Exists(outPath)) File.Delete(outPath); } catch { }
                return false;
            }
        }

        /// <summary>
        /// WIC 缩略图：HEIC / HEIF / AVIF 这类 GDI+ 不认、但 Windows 自己装了解码器的格式。
        /// WPF 的 BitmapDecoder 就是 WIC 的托管包装，所以不用引任何第三方库。
        /// </summary>
        private bool MakeWicThumb(string srcPath, string outPath, int box)
        {
            try
            {
                BitmapSource src;
                using (var fs = new FileStream(srcPath, FileMode.Open, FileAccess.Read, FileShare.Read))
                {
                    var dec = BitmapDecoder.Create(fs, BitmapCreateOptions.None, BitmapCacheOption.OnLoad);
                    if (dec.Frames.Count == 0) return false;
                    src = dec.Frames[0];

                    // iPhone 拍的 HEIC 常见「像素横着存 + EXIF 方向标记」，不摆正就横躺着。
                    var tf = OrientationTransform(ReadOrientation(dec.Frames[0]));
                    if (tf != null) src = new TransformedBitmap(src, tf);
                }

                if (src.CanFreeze) src.Freeze();

                double scale = Math.Min((double)box / src.PixelWidth, (double)box / src.PixelHeight);
                if (scale > 0 && scale < 1)
                    src = new TransformedBitmap(src, new ScaleTransform(scale, scale));

                var enc = new PngBitmapEncoder();
                enc.Frames.Add(BitmapFrame.Create(src));
                using (var outFs = File.Create(outPath)) enc.Save(outFs);
                return new FileInfo(outPath).Length > 0;
            }
            catch (Exception ex)
            {
                _log("WIC 缩略图失败 " + Path.GetFileName(srcPath) + " : " + ex.Message);
                try { if (File.Exists(outPath)) File.Delete(outPath); } catch { }
                return false;
            }
        }

        /// <summary>读 EXIF 方向（1=正；3=180°；6=顺时针 90°；8=顺时针 270°）。</summary>
        private static int ReadOrientation(BitmapFrame frame)
        {
            try
            {
                var md = frame.Metadata as BitmapMetadata;
                if (md == null) return 1;
                object o = md.GetQuery("System.Photo.Orientation");
                if (o is ushort) return (ushort)o;
                if (o is byte) return (byte)o;
            }
            catch { }
            return 1;
        }

        /// <summary>方向 → 旋转变换；不支持的方向（镜像类）按原样输出，不会崩。</summary>
        private static Transform OrientationTransform(int orientation)
        {
            switch (orientation)
            {
                case 3: return new RotateTransform(180);
                case 6: return new RotateTransform(90);
                case 8: return new RotateTransform(270);
                default: return null;
            }
        }

        private static string GuessKind(string name)
        {
            string e = (Path.GetExtension(name) ?? "").ToLowerInvariant();
            if (e == ".png" || e == ".jpg" || e == ".jpeg" || e == ".gif" || e == ".bmp" || e == ".webp"
                || e == ".heic" || e == ".heif" || e == ".avif") return "image";
            if (e == ".mp4" || e == ".mov" || e == ".avi" || e == ".mkv" || e == ".webm") return "video";
            return "file";
        }

        /// <summary>
        /// 附件的「有效类型」：老数据里 HEIC/HEIF 被存成 "file"（当时的扩展名表里没有它们），
        /// 这里按扩展名补判一次。只把 file 升级成 image，其它一律保持原值，不动已有数据。
        /// </summary>
        private static string EffectiveKind(Attachment a)
        {
            if (a == null) return "file";
            string k = a.Kind ?? "file";
            if (k == "image" || k == "video") return k;
            return GuessKind(a.OrigName ?? "") == "image" ? "image" : k;
        }

        private readonly object _clipLock = new object();

        // ================= 原生剪贴板（不依赖 OLE / 消息泵） =================
        // 为什么不用 System.Windows.Forms.Clipboard：它走 OLE，要求 STA 线程**带消息泵**。
        // 放在没有消息循环的后台线程上，几次之后线程会卡死 —— 表现就是「连点几次复制后
        // 再也不弹提示」。这里直接调 Win32，任何线程都能用。
        [DllImport("user32.dll", SetLastError = true)] private static extern bool OpenClipboard(IntPtr hWndNewOwner);
        [DllImport("user32.dll", SetLastError = true)] private static extern bool CloseClipboard();
        [DllImport("user32.dll", SetLastError = true)] private static extern bool EmptyClipboard();
        [DllImport("user32.dll", SetLastError = true)] private static extern IntPtr SetClipboardData(uint uFormat, IntPtr hMem);
        [DllImport("user32.dll", SetLastError = true)] private static extern IntPtr GetClipboardData(uint uFormat);
        [DllImport("kernel32.dll", SetLastError = true)] private static extern IntPtr GlobalAlloc(uint uFlags, UIntPtr dwBytes);
        [DllImport("kernel32.dll", SetLastError = true)] private static extern IntPtr GlobalLock(IntPtr hMem);
        [DllImport("kernel32.dll", SetLastError = true)] private static extern bool GlobalUnlock(IntPtr hMem);
        [DllImport("kernel32.dll", SetLastError = true)] private static extern IntPtr GlobalFree(IntPtr hMem);
        [DllImport("shell32.dll", CharSet = CharSet.Unicode)]
        private static extern uint DragQueryFileW(IntPtr hDrop, uint iFile, System.Text.StringBuilder lpszFile, uint cch);

        [DllImport("user32.dll", SetLastError = true)] private static extern bool IsClipboardFormatAvailable(uint format);
        [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern uint RegisterClipboardFormat(string lpszFormat);
        [DllImport("kernel32.dll")] private static extern UIntPtr GlobalSize(IntPtr hMem);

        private const uint CF_TEXT = 1;
        private const uint CF_BITMAP = 2;
        private const uint CF_DIB = 8;
        private const uint CF_UNICODETEXT = 13;
        private const uint CF_HDROP = 15;
        private const uint GMEM_MOVEABLE = 0x0002;

        [StructLayout(LayoutKind.Sequential)]
        private struct DROPFILES { public uint pFiles; public int x; public int y; public int fNC; public int fWide; }

        /// <summary>把一段文本放进剪贴板（CF_UNICODETEXT），写完回读校验。失败抛异常，交给重试。</summary>
        private static void ClipWriteText(string text)
        {
            byte[] bytes = Encoding.Unicode.GetBytes(text + "\0");
            IntPtr h = GlobalAlloc(GMEM_MOVEABLE, (UIntPtr)bytes.Length);
            if (h == IntPtr.Zero) throw new InvalidOperationException("GlobalAlloc 失败");
            IntPtr p = GlobalLock(h);
            if (p == IntPtr.Zero) { GlobalFree(h); throw new InvalidOperationException("GlobalLock 失败"); }
            Marshal.Copy(bytes, 0, p, bytes.Length);
            GlobalUnlock(h);

            if (!OpenClipboard(IntPtr.Zero))
            {
                GlobalFree(h);
                throw new InvalidOperationException("OpenClipboard 失败 err=" + Marshal.GetLastWin32Error());
            }
            try
            {
                EmptyClipboard();
                if (SetClipboardData(CF_UNICODETEXT, h) == IntPtr.Zero)
                    throw new InvalidOperationException("SetClipboardData 失败 err=" + Marshal.GetLastWin32Error());
                h = IntPtr.Zero;      // 成功：所有权归系统，不能再 free
            }
            finally { CloseClipboard(); }

            // 回读校验
            if (!OpenClipboard(IntPtr.Zero)) throw new InvalidOperationException("回读 OpenClipboard 失败");
            try
            {
                IntPtr g = GetClipboardData(CF_UNICODETEXT);
                if (g == IntPtr.Zero) throw new InvalidOperationException("回读为空");
                IntPtr q = GlobalLock(g);
                if (q == IntPtr.Zero) throw new InvalidOperationException("回读 GlobalLock 失败");
                string back = Marshal.PtrToStringUni(q);
                GlobalUnlock(g);
                if (back != text) throw new InvalidOperationException("读回内容不一致");
            }
            finally { CloseClipboard(); }
        }

        /// <summary>把一组文件放进剪贴板（CF_HDROP），粘到微信/资源管理器就是这些文件。</summary>
        private static void ClipWriteFiles(string[] paths)
        {
            var sb = new StringBuilder();
            foreach (var f in paths) sb.Append(f).Append('\0');
            sb.Append('\0');
            byte[] list = Encoding.Unicode.GetBytes(sb.ToString());

            int head = Marshal.SizeOf(typeof(DROPFILES));
            int total = head + list.Length;
            IntPtr h = GlobalAlloc(GMEM_MOVEABLE, (UIntPtr)total);
            if (h == IntPtr.Zero) throw new InvalidOperationException("GlobalAlloc 失败");
            IntPtr p = GlobalLock(h);
            if (p == IntPtr.Zero) { GlobalFree(h); throw new InvalidOperationException("GlobalLock 失败"); }
            try
            {
                var df = new DROPFILES { pFiles = (uint)head, x = 0, y = 0, fNC = 0, fWide = 1 };
                Marshal.StructureToPtr(df, p, false);
                Marshal.Copy(list, 0, new IntPtr(p.ToInt64() + head), list.Length);
            }
            finally { GlobalUnlock(h); }

            if (!OpenClipboard(IntPtr.Zero))
            {
                GlobalFree(h);
                throw new InvalidOperationException("OpenClipboard 失败 err=" + Marshal.GetLastWin32Error());
            }
            try
            {
                EmptyClipboard();
                if (SetClipboardData(CF_HDROP, h) == IntPtr.Zero)
                    throw new InvalidOperationException("SetClipboardData(HDROP) 失败 err=" + Marshal.GetLastWin32Error());
                h = IntPtr.Zero;
            }
            finally { CloseClipboard(); }

            if (!OpenClipboard(IntPtr.Zero)) throw new InvalidOperationException("回读 OpenClipboard 失败");
            try
            {
                IntPtr g = GetClipboardData(CF_HDROP);
                if (g == IntPtr.Zero) throw new InvalidOperationException("回读为空");
                uint n = DragQueryFileW(g, 0xFFFFFFFF, null, 0);
                if (n != (uint)paths.Length) throw new InvalidOperationException("文件数不一致：" + n + "/" + paths.Length);
            }
            finally { CloseClipboard(); }
        }

        /// <summary>
        /// 剪贴板写操作统一走这里：**独立 STA 线程 + 退避重试**。
        ///
        /// 为什么不能直接调：`OpenClipboard` 会被别的进程短时间独占（微信、输入法、
        /// 浏览器/WebView2 的剪贴板同步都会抢），一抢不到就抛 CLIPBRD_E_CANT_OPEN
        /// (0x800401D0) —— 用户看到的就是「时而成功时而报错」。重试 5 次（15/30/60/120/200ms，
        /// 最坏约 0.4s）基本都能成功；放后台线程是为了不卡界面。
        /// op 返回成功提示文案；抛异常＝这次失败、继续重试。
        /// </summary>
        private void RunClipboardOp(Func<string> op)
        {
            var t = new System.Threading.Thread(() =>
            {
                string okMsg = null, err = null;
                int[] wait = { 15, 30, 60, 120, 200 };
                lock (_clipLock)
                {
                    for (int i = 0; i <= wait.Length; i++)
                    {
                        try { okMsg = op(); err = null; break; }
                        catch (Exception ex) { err = ex.Message; }
                        if (i < wait.Length) { try { System.Threading.Thread.Sleep(wait[i]); } catch { } }
                    }
                }
                try
                {
                    if (err == null) Hint(okMsg);
                    else
                    {
                        _log("剪贴板写入失败（已重试）：" + err);
                        Hint("复制失败：剪贴板被其他程序占用，稍后再试");
                    }
                }
                catch { }
            });
            t.IsBackground = true;
            t.Start();
        }

        /// <summary>复制文字：写完回读校验，再由执行方发提示（页面不许自己喊成功）。</summary>
        private void CopyTextToClipboard(string text)
        {
            if (string.IsNullOrEmpty(text)) { Hint("这条没有可复制的文字"); return; }
            RunClipboardOp(() => { ClipWriteText(text); return "文字已复制"; });
        }

        /// <summary>
        /// 把一条待办里的全部附件当「文件列表」放进剪贴板（粘到微信/资源管理器就是多个文件）。
        /// 附件是引用模式，原文件可能已经被删/移走 —— 这些跳过，并在提示里说清楚少了几个。
        /// </summary>
        private void CopyAttachmentsToClipboard(string noteId)
        {
            try
            {
                var n = Find(noteId);
                if (n == null || n.Attachments == null || n.Attachments.Count == 0)
                { Hint("这条没有可复制的内容"); return; }

                var paths = new List<string>();
                int miss = 0;
                foreach (var a in n.Attachments)
                {
                    if (a == null || string.IsNullOrEmpty(a.StoredPath) || !File.Exists(a.StoredPath)) { miss++; continue; }
                    paths.Add(a.StoredPath);
                }
                if (paths.Count == 0) { Hint(miss + " 个附件都已丢失，无法复制"); return; }

                string okMsg = miss > 0
                    ? ("已复制 " + paths.Count + " 个文件（" + miss + " 个已丢失）")
                    : (paths.Count == 1 ? "文件已复制" : "已复制 " + paths.Count + " 个文件");
                int expect = paths.Count;
                RunClipboardOp(() =>
                {
                    ClipWriteFiles(paths.ToArray());
                    _log("已复制附件到剪贴板 n=" + expect + " miss=" + miss);
                    return okMsg;
                });
            }
            catch (Exception ex) { Hint("复制失败：" + ex.Message); }
        }

        private void CopyFileToClipboard(string attId)
        {
            var a = FindAtt(attId);
            if (a == null || string.IsNullOrEmpty(a.StoredPath)) { Hint("文件不存在"); return; }
            if (!File.Exists(a.StoredPath)) { Hint("文件已被移动或删除"); return; }

            string one = a.StoredPath;
            RunClipboardOp(() =>
            {
                ClipWriteFiles(new[] { one });
                _log("已复制文件到剪贴板: " + one);
                return "已复制文件";
            });
        }

        /// <summary>读剪贴板纯文本：CF_UNICODETEXT 优先，退一步 CF_TEXT（老程序只给 ANSI）。</summary>
        private static string ClipReadText()
        {
            if (IsClipboardFormatAvailable(CF_UNICODETEXT))
            {
                if (!OpenClipboard(IntPtr.Zero)) throw new InvalidOperationException("OpenClipboard 失败");
                try
                {
                    IntPtr g = GetClipboardData(CF_UNICODETEXT);
                    if (g == IntPtr.Zero) return "";
                    IntPtr q = GlobalLock(g);
                    if (q == IntPtr.Zero) return "";
                    try { return Marshal.PtrToStringUni(q) ?? ""; }
                    finally { GlobalUnlock(g); }
                }
                finally { CloseClipboard(); }
            }
            if (IsClipboardFormatAvailable(CF_TEXT))
            {
                if (!OpenClipboard(IntPtr.Zero)) throw new InvalidOperationException("OpenClipboard 失败");
                try
                {
                    IntPtr g = GetClipboardData(CF_TEXT);
                    if (g == IntPtr.Zero) return "";
                    IntPtr q = GlobalLock(g);
                    if (q == IntPtr.Zero) return "";
                    try { return Marshal.PtrToStringAnsi(q) ?? ""; }
                    finally { GlobalUnlock(g); }
                }
                finally { CloseClipboard(); }
            }
            return "";
        }

        /// <summary>读剪贴板里的 HTML 片段（CF_HTML 是 UTF-8，头部带字节偏移，这里按标记取正文）。</summary>
        private static string ClipReadHtml()
        {
            uint fmt = RegisterClipboardFormat("HTML Format");
            if (fmt == 0 || !IsClipboardFormatAvailable(fmt)) return "";
            if (!OpenClipboard(IntPtr.Zero)) throw new InvalidOperationException("OpenClipboard 失败");
            try
            {
                IntPtr g = GetClipboardData(fmt);
                if (g == IntPtr.Zero) return "";
                IntPtr q = GlobalLock(g);
                if (q == IntPtr.Zero) return "";
                byte[] buf;
                try
                {
                    int n = (int)GlobalSize(g).ToUInt32();
                    if (n <= 0) return "";
                    buf = new byte[n];
                    Marshal.Copy(q, buf, 0, n);
                }
                finally { GlobalUnlock(g); }
                int z = Array.IndexOf(buf, (byte)0);
                string raw = Encoding.UTF8.GetString(buf, 0, z >= 0 ? z : buf.Length);
                return HtmlBody(raw);
            }
            finally { CloseClipboard(); }
        }

        /// <summary>从 CF_HTML 里取 <!--StartFragment-->…<!--EndFragment--> 之间的正文。</summary>
        private static string HtmlBody(string raw)
        {
            if (string.IsNullOrEmpty(raw)) return "";
            const string a1 = "<!--StartFragment-->";
            const string a2 = "<!--EndFragment-->";
            int a = raw.IndexOf(a1, StringComparison.OrdinalIgnoreCase);
            int b = raw.IndexOf(a2, StringComparison.OrdinalIgnoreCase);
            if (a >= 0 && b > a) return raw.Substring(a + a1.Length, b - a - a1.Length);
            int h = raw.IndexOf("<html", StringComparison.OrdinalIgnoreCase);
            return h >= 0 ? raw.Substring(h) : raw;
        }

        /// <summary>把字符串塞进 JS 字符串字面量（多转义 U+2028/2029：JS 里它们算换行）。</summary>
        private static string JsQuote(string s)
        {
            if (s == null) return "\"\"";
            var sb = new StringBuilder("\"");
            foreach (char c in s)
            {
                if (c == '\\') sb.Append("\\\\");
                else if (c == '"') sb.Append("\\\"");
                else if (c == '\n') sb.Append("\\n");
                else if (c == '\r') sb.Append("\\r");
                else if (c == '\t') sb.Append("\\t");
                else if (c == '\u2028') sb.Append("\\u2028");
                else if (c == '\u2029') sb.Append("\\u2029");
                else if (c < ' ') sb.Append(' ');
                else sb.Append(c);
            }
            sb.Append('"');
            return sb.ToString();
        }

        /// <summary>
        /// 输入框右键菜单的「粘贴」：读剪贴板 → 回传页面。
        /// 只回文本和 HTML；剪贴板里是图片时只回一个标记，页面提示用 Ctrl+V
        /// （整图 base64 走一次 Eval 是几 MB 的脚本调用，会把桥卡住）。
        /// </summary>
        private void PushClipboardToComposer()
        {
            string text = "", html = "";
            bool hasImage = false;
            for (int i = 0; i < 4; i++)
            {
                try
                {
                    text = ClipReadText();
                    html = ClipReadHtml();
                    hasImage = IsClipboardFormatAvailable(CF_DIB) || IsClipboardFormatAvailable(CF_BITMAP);
                    break;
                }
                catch (Exception)
                {
                    // 别的程序可能正占着剪贴板（CLIPBRD_E_CANT_OPEN）：等 40ms 再试
                    if (i == 3) { text = ""; html = ""; hasImage = false; }
                    else Thread.Sleep(40);
                }
            }
            try
            {
                _eval("window.api.composerPaste&&window.api.composerPaste(" +
                      JsQuote(text) + "," + JsQuote(html) + "," + (hasImage ? "1" : "0") + ");");
            }
            catch (Exception ex) { _log("粘贴回传失败: " + ex.Message); }
        }

        /// <summary>
        /// 一条待办既没有文字也没有附件时，整条移除（回收站里的不动）。
        /// 调用时机：①编辑结束（失焦）且文字为空；②附件被删；③附件被拖到别的笔记后检查来源那条。
        /// </summary>
        /// <summary>
        /// 把一条笔记排到「它要进去的那个区」的第一位。
        /// Sort 是「越大越靠前」，所以取同区最大 SortKey + 1。
        /// 触发点：①点角标置顶；②取消置顶回到待办区；③已完成/回收站恢复到待办区。
        /// </summary>
        private void SortToTop(Note n, bool pinned)
        {
            try
            {
                long max = 0;
                foreach (var x in _store.Db.Notes)
                {
                    if (x == null || ReferenceEquals(x, n)) continue;
                    if (x.Status != 0) continue;          // 待办区/置顶区都是 status=0
                    // 不再限定「同一区」：排序键跨全表取最大值，新置顶一定压过所有待办，
                    // 也不会掉进某条历史高 sort 的后面。
                    long k = x.SortKey;
                    if (k > max) max = k;
                }
                n.Sort = max + 1;
            }
            catch { }
        }

        /// <summary>把一条「已完成」的笔记排到已完成区第一位（列表按 Sort 降序，最大 = 最上面）。</summary>
        private void SortToTopDone(Note n)
        {
            try
            {
                long max = 0;
                foreach (var x in _store.Db.Notes)
                {
                    if (x == null || ReferenceEquals(x, n)) continue;
                    if (x.Status != 1) continue;
                    long k = x.SortKey;
                    if (k > max) max = k;
                }
                n.Sort = max + 1;
            }
            catch { }
        }

        private void PruneIfEmpty(string noteId)
        {
            try
            {
                var n = Find(noteId);
                if (n == null) return;
                if (n.Status == 2) return;                       // 回收站里不自动删
                if (NoteLinks.HasAny(n)) return;                                  // 只有链接（一张或多张）的卡片也要留
                if (!string.IsNullOrWhiteSpace(n.Text)) return;   // 还有文字
                if (n.Attachments != null && n.Attachments.Count > 0) return;  // 还有附件
                // 还有「摘下来没彻底删」的附件：不能删这条待办，否则回收站里那些附件就没了宿主，
                // 恢复时不知道挂哪儿。整条进回收站，让附件跟着它一起能被恢复。
                if (n.Removed != null && n.Removed.Count > 0)
                {
                    _store.SetStatus(n, 2);
                    _store.Save();
                    PushAll();
                    PushTrash();
                    _log("空待办连同回收站附件一起进回收站 " + noteId);
                    return;
                }
                // 必须走 Store 的实现：它会写墓碑 + 删笔记文件。
                // 以前这里只 Db.Notes.Remove + Save(true)，文件还在磁盘上，
                // 下一轮合并 / 重启扫描又把它读回来 —— 空卡片「删了又出现」就是这么来的。
                int removed = _store.PruneEmptyNotes();
                if (removed <= 0) return;
                _store.Save(true);   // 必须跳过合并，否则磁盘份会按 id 把它加回来
                _log("空待办自动移除 " + noteId);
                PushAll();
            }
            catch (Exception ex) { _log("空待办移除失败 " + noteId + "：" + ex.Message); }
        }

        private void RemoveAttachment(string attId)
        {
            foreach (var n in _store.Db.Notes)
            {
                if (n.Attachments == null) continue;
                var a = n.Attachments.FirstOrDefault(x => x.Id == attId);
                if (a == null) continue;
                string ownerId = n.Id;
                // false：不删原文件。现在这条附件挂在 n.Removed 上，回收站面板能恢复
                _store.DeleteAttachment(n, a, false);
                _store.Save();
                PushAll();
                PruneIfEmpty(ownerId);
                return;
            }
        }

        /// <summary>回收站里恢复一个附件（noteId 是宿主待办）。</summary>
        private void RestoreAttachment(string noteId, string attId)
        {
            var n = Find(noteId);
            if (n == null || n.Removed == null) { Hint("找不到这条附件了"); return; }
            var a = n.Removed.FirstOrDefault(x => x.Id == attId);
            if (a == null) { Hint("附件已经不在回收站里了"); return; }
            _store.RestoreAttachment(n, a);
            _store.Save();
            PushAll();
            PushTrash();
            Hint("已恢复附件 " + a.OrigName);
        }

        /// <summary>彻底删除回收站里的附件 —— 只有这一步才真的删文件。</summary>
        private void PurgeAttachmentItem(string noteId, string attId)
        {
            var n = Find(noteId);
            if (n == null) { Hint("找不到这条待办"); return; }
            var a = (n.Removed ?? new List<Attachment>()).FirstOrDefault(x => x.Id == attId);
            if (a == null) { Hint("附件已经不在回收站里了"); return; }
            _store.PurgeAttachment(n, a);
            _store.Save();
            PushAll();
            PushTrash();
            Hint("已彻底删除 " + a.OrigName);
        }

        private void OpenAttachment(string attId)
        {
            var a = FindAtt(attId);
            if (a == null || string.IsNullOrEmpty(a.StoredPath)) { Hint("附件记录不完整，找不到文件路径"); return; }
            if (!File.Exists(a.StoredPath) && !Directory.Exists(a.StoredPath))
            {
                Hint("打开失败：文件已被移动或删除（" + a.OrigName + "）");
                return;
            }
            try { System.Diagnostics.Process.Start(a.StoredPath); }
            catch (Exception ex) { Hint("打开失败：" + ex.Message); }
        }

        /// <summary>用默认浏览器打开笔记里的 Markdown 链接。只放行 http/https/mailto，
        /// 其它协议（file:、javascript: 等）一律忽略 —— 页面传来的内容不能当命令入口。</summary>
        private void OpenUrl(string url)
        {
            try
            {
                if (string.IsNullOrWhiteSpace(url)) return;
                var u = url.Trim();
                bool ok = u.StartsWith("http://", StringComparison.OrdinalIgnoreCase)
                       || u.StartsWith("https://", StringComparison.OrdinalIgnoreCase)
                       || u.StartsWith("mailto:", StringComparison.OrdinalIgnoreCase);
                if (!ok) { _log("拒绝打开非 http(s) 链接: " + u); return; }
                System.Diagnostics.Process.Start(u);
            }
            catch (Exception ex) { _log("打开链接失败 " + ex.Message); }
        }

        private void RevealAttachment(string attId)
        {
            var a = FindAtt(attId);
            if (a == null || string.IsNullOrEmpty(a.StoredPath)) return;
            try
            {
                System.Diagnostics.Process.Start("explorer.exe", "/select,\"" + a.StoredPath + "\"");
            }
            catch { }
        }

        // ---------------- 传输对象 ----------------

        [DataContract]
        public class NoteDto
        {
            [DataMember(Name = "id")] public string id { get; set; }
            [DataMember(Name = "text")] public string text { get; set; }
            [DataMember(Name = "display")] public string display { get; set; }
            [DataMember(Name = "color")] public string color { get; set; }
            [DataMember(Name = "status")] public int status { get; set; }
            [DataMember(Name = "created")] public long created { get; set; }
            [DataMember(Name = "updated")] public long updated { get; set; }
            [DataMember(Name = "sort")] public long sort { get; set; }
            [DataMember(Name = "pinned")] public bool pinned { get; set; }
            [DataMember(Name = "link", EmitDefaultValue = false)] public NoteLink link { get; set; }
            [DataMember(Name = "links", EmitDefaultValue = false)] public List<NoteLink> links { get; set; }
            [DataMember(Name = "atts")] public List<AttDto> atts { get; set; }
        }

        [DataContract]
        public class AttDto
        {
            [DataMember(Name = "id")] public string id { get; set; }
            [DataMember(Name = "kind")] public string kind { get; set; }
            [DataMember(Name = "name")] public string name { get; set; }
            [DataMember(Name = "size")] public long size { get; set; }
            [DataMember(Name = "thumb")] public string thumb { get; set; }
            [DataMember(Name = "fileIcon")] public string fileIcon { get; set; }
            [DataMember(Name = "path")] public string path { get; set; }
        }

        /// <summary>回收站面板里的一个附件：带宿主待办 id 和预览文字，恢复时要用。</summary>
        [DataContract]
        public class TrashAttDto
        {
            [DataMember(Name = "noteId")] public string noteId { get; set; }
            [DataMember(Name = "noteText")] public string noteText { get; set; }
            [DataMember(Name = "id")] public string id { get; set; }
            [DataMember(Name = "kind")] public string kind { get; set; }
            [DataMember(Name = "name")] public string name { get; set; }
            [DataMember(Name = "size")] public long size { get; set; }
            [DataMember(Name = "removed")] public long removed { get; set; }
        }
    }
}
