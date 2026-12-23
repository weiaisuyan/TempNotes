using System;
using System.Collections.Generic;
using System.Runtime.Serialization;

namespace TempNotes
{
    [DataContract]
    public class Attachment
    {
        [DataMember(Name = "id", Order = 0)] public string Id { get; set; }
        [DataMember(Name = "kind", Order = 1)] public string Kind { get; set; }      // image | video | file
        [DataMember(Name = "orig", Order = 2)] public string OrigName { get; set; }
        [DataMember(Name = "stored", Order = 3)] public string StoredPath { get; set; }
        [DataMember(Name = "size", Order = 4)] public long Size { get; set; }
        /// <summary>true = 只引用原路径（默认）；false = 已复制进库（仅剪贴板临时文件等场景）。</summary>
        [DataMember(Name = "linked", Order = 5)] public bool Linked { get; set; }

        /// <summary>
        /// 从待办上摘下来的时刻（ms）。>0 表示这条附件在回收站里（挂在 Note.Removed 上），
        /// 文件还在原处，恢复时直接挪回 Attachments。移动端读同一个字段。
        /// </summary>
        [DataMember(Name = "removed", Order = 6, EmitDefaultValue = false)] public long RemovedAt { get; set; }

        public static string KindOf(string path)
        {
            string e = (System.IO.Path.GetExtension(path) ?? "").ToLowerInvariant();
            switch (e)
            {
                case ".jpg": case ".jpeg": case ".png": case ".gif": case ".bmp":
                case ".webp": case ".ico": case ".tif": case ".tiff": case ".heic": case ".avif":
                    return "image";
                case ".mp4": case ".mkv": case ".avi": case ".mov": case ".wmv": case ".flv":
                case ".webm": case ".m4v": case ".mpg": case ".mpeg": case ".ts": case ".rmvb": case ".3gp":
                    return "video";
                default:
                    return "file";
            }
        }
    }

    [DataContract]
    public class Note
    {
        [DataMember(Name = "id", Order = 0)] public string Id { get; set; }
        [DataMember(Name = "text", Order = 1)] public string Text { get; set; }
        [DataMember(Name = "color", Order = 2)] public string Color { get; set; }
        [DataMember(Name = "status", Order = 3)] public int Status { get; set; }   // 0=待办 1=完成 2=回收站
        [DataMember(Name = "created", Order = 4)] public long CreatedAt { get; set; }
        [DataMember(Name = "updated", Order = 5)] public long UpdatedAt { get; set; }
        [DataMember(Name = "atts", Order = 6)] public List<Attachment> Attachments { get; set; }
        /// <summary>
        /// 排序键（越大越靠前）。拖动排序只写这个字段。
        /// 旧版本直接改写 CreatedAt 当排序键，结果每拖一次，「建 …」时间全变成刚刚。
        /// 旧数据没有这个字段时为 0，Load 时会用 CreatedAt 补上，顺序与旧版完全一致。
        /// </summary>
        [DataMember(Name = "sort", Order = 7)] public long Sort { get; set; }

        /// <summary>
        /// 展示用文本（可选）。仅保留给旧版本兼容：新版本不再往这里拼链接卡，
        /// 链接解析结果写到 Link。为空时页面回退显示 Text。
        /// </summary>
        [DataMember(Name = "display", Order = 9)] public string DisplayText { get; set; }

        /// <summary>
        /// 链接解析结果（可选）。Text 只放用户正文，Link 只放只读的解析内容；
        /// 两边共用同一份 JSON，Android 端读同一个 link 对象。
        /// </summary>
        [DataMember(Name = "link", Order = 11, EmitDefaultValue = false)] public NoteLink Link { get; set; }

        /// <summary>
        /// 多张链接卡（v2860）。数组里每项同 link 对象（url/title/author）。
        /// 旧版只认 link：写的时候 NoteLinks 会把 link 同步成 links[0]，老版本仍能看到第一张。
        /// 读的时候 links 为空就回退读 link。
        /// </summary>
        [DataMember(Name = "links", Order = 12, EmitDefaultValue = false)] public List<NoteLink> Links { get; set; }

        /// <summary>置顶：只有 status=0（未完成）时有效。完成/进回收站都会清掉（Store.SetStatus 统一处理）。</summary>
        [DataMember(Name = "pinned", Order = 8)] public bool Pinned { get; set; }

        /// <summary>
        /// 摘下来、还没彻底删的附件。文件仍在 blobs 里，回收站面板能挂回去。
        /// 跟移动端同一个字段名（removed），两边都写这一份，不会互相抹掉。
        /// </summary>
        [DataMember(Name = "removed", Order = 10, EmitDefaultValue = false)] public List<Attachment> Removed { get; set; }

        public Note()
        {
            Id = Guid.NewGuid().ToString("N");
            Text = "";
            Color = "";
            Status = 0;
            CreatedAt = UpdatedAt = Sort = NowMs();
            Attachments = new List<Attachment>();
            Removed = new List<Attachment>();
        }

        public static long NowMs() { return (long)(DateTime.UtcNow - new DateTime(1970, 1, 1, 0, 0, 0, DateTimeKind.Utc)).TotalMilliseconds; }

        /// <summary>排序键：新数据用 Sort，旧数据（无 sort 字段）退回 CreatedAt。</summary>
        public long SortKey { get { return Sort != 0 ? Sort : CreatedAt; } }

        public bool IsDone { get { return Status == 1; } }
        public bool IsTrash { get { return Status == 2; } }
    }

    /// <summary>
    /// 一条笔记挂的链接与解析结果。字段刻意保持最小：url 可编辑，
    /// title/author 只读；site 不存也不显示，用户从 url 就能看出站点。
    /// </summary>
    [DataContract]
    public class NoteLink
    {
        [DataMember(Name = "url", Order = 0)] public string Url { get; set; }
        [DataMember(Name = "title", Order = 1, EmitDefaultValue = false)] public string Title { get; set; }
        [DataMember(Name = "author", Order = 2, EmitDefaultValue = false)] public string Author { get; set; }

        public NoteLink() { Url = ""; Title = ""; Author = ""; }
    }

    /// <summary>
    /// 一条待办的多张链接卡的统一读写口。磁盘上 links 是数组、link 是旧的单卡镜像（= links[0]）。
    /// 读：links 有内容用 links，否则回退 link；写：只写 links + 同步 link 镜像，空数组 = 没有链接。
    /// </summary>
    public static class NoteLinks
    {
        /// <summary>现有链接卡（返回的是原对象引用，改 Title/Author 会直接落到笔记上）。</summary>
        public static List<NoteLink> Get(Note n)
        {
            var outp = new List<NoteLink>();
            if (n == null) return outp;
            if (n.Links != null)
            {
                foreach (var l in n.Links)
                    if (l != null && !string.IsNullOrEmpty((l.Url ?? "").Trim())) outp.Add(l);
            }
            if (outp.Count == 0 && n.Link != null && !string.IsNullOrEmpty((n.Link.Url ?? "").Trim()))
                outp.Add(n.Link);
            return outp;
        }

        public static bool HasAny(Note n) { return Get(n).Count > 0; }

        /// <summary>整份替换链接列表（去空 / 去重，URL 按 CleanUrl 归一），同 URL 的旧卡保留已解析的 title/author。</summary>
        public static void Set(Note n, List<NoteLink> list)
        {
            if (n == null) return;
            var old = Get(n);
            var outp = new List<NoteLink>();
            var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            if (list != null)
            {
                foreach (var l in list)
                {
                    if (l == null) continue;
                    string u = LinkResolver.CleanUrl((l.Url ?? "").Trim());
                    if (string.IsNullOrEmpty(u) || !seen.Add(u)) continue;
                    NoteLink keep = null;
                    foreach (var o in old)
                        if (string.Equals(LinkResolver.CleanUrl((o.Url ?? "").Trim()), u, StringComparison.OrdinalIgnoreCase)) { keep = o; break; }
                    // 同 URL：已解析好的旧标题/作者优先保留；旧的是空的才用这次传进来的（两处都空就空着等后台解析）。
                    string ttl = keep != null && !string.IsNullOrEmpty(keep.Title) ? keep.Title : (l.Title ?? "");
                    string aut = keep != null && !string.IsNullOrEmpty(keep.Author) ? keep.Author : (l.Author ?? "");
                    outp.Add(new NoteLink { Url = u, Title = ttl, Author = aut });
                }
            }
            n.Links = outp.Count > 0 ? outp : null;
            n.Link = outp.Count > 0 ? outp[0] : null;
        }

        /// <summary>加载磁盘数据时归一：清掉空 URL、links 为空就把旧 link 提上来、同步镜像。</summary>
        public static void Normalize(Note n)
        {
            if (n == null) return;
            List<NoteLink> list = n.Links;
            if (list != null)
            {
                list.RemoveAll(x => x == null || string.IsNullOrEmpty((x.Url ?? "").Trim()));
                if (list.Count == 0) list = null;
            }
            if (list == null && n.Link != null && !string.IsNullOrEmpty((n.Link.Url ?? "").Trim()))
                list = new List<NoteLink> { n.Link };
            n.Links = list;
            n.Link = list != null && list.Count > 0 ? list[0] : null;
        }
    }

    /// <summary>
    /// 删除墓碑（v2810 引入）。永久删除一条笔记时写一个 deleted\&lt;id&gt;.json，
    /// 另一台机器同步到之后按它把本地还留着的同 id 笔记删掉 —— 旧版只能"加回来"，删不掉。
    /// </summary>
    [DataContract]
    public class Tombstone
    {
        [DataMember(Name = "id", Order = 0)] public string Id { get; set; }
        /// <summary>删除时刻（ms）。更新时间早于它的同 id 笔记一律视为已删。</summary>
        [DataMember(Name = "at", Order = 1)] public long At { get; set; }
    }

    [DataContract]
    public class Database
    {
        [DataMember(Name = "version", Order = 0)] public int Version { get; set; }
        [DataMember(Name = "notes", Order = 1)] public List<Note> Notes { get; set; }

        /// <summary>
        /// 保存代数，每写一次 +1。两台机器共用同一个 OneDrive 目录时，靠它判断
        /// 磁盘上的那份是不是比本机内存里的新（旧档没有这个字段 = 0）。
        /// v2810 起数据拆成一注一文件，这个字段只为兼容旧档/备份保留，不再参与判断。
        /// </summary>
        [DataMember(Name = "rev", Order = 2)] public long Rev { get; set; }

        /// <summary>墓碑列表（只在旧格式备份里出现；正式存储是 deleted 目录下的每个文件）。</summary>
        [DataMember(Name = "deleted", Order = 3)] public List<Tombstone> Deleted { get; set; }

        public Database()
        {
            Version = 1;
            Notes = new List<Note>();
            Deleted = new List<Tombstone>();
        }
    }

    /// <summary>
    /// 优先级名称（v2813）。一个颜色一个名字，名字属于「颜色本身」——同色的笔记共用一个名字，
    /// 显示在待办条左上角，也拿来筛选。
    /// 单独存 labels.json，不塞进 settings.json：settings.json 是本机的窗口/主题这类偏好，
    /// 而名字属于数据，要和笔记一起随数据目录跨端同步；哪天换回旧版 exe，也不会被旧版整份覆盖掉。
    /// </summary>
    [DataContract]
    public class LabelFile
    {
        [DataMember(Name = "v", Order = 0)] public int Version { get; set; }
        [DataMember(Name = "labels", Order = 1)] public List<string> Labels { get; set; }
        // 筛选条里 chip 的先后顺序：0..9 的一个排列。空/缺失 = 按颜色本身的顺序
        [DataMember(Name = "order", Order = 2)] public List<int> Order { get; set; }

        public LabelFile()
        {
            Version = 1;
            Labels = new List<string>();
            Order = new List<int>();
        }
    }

    [DataContract]
    public class Settings
    {
        [DataMember(Name = "hotkeyMode", Order = 0)] public string HotkeyMode { get; set; }   // "combo" | "doubletap" | "none"
        [DataMember(Name = "hotkeyCombo", Order = 1)] public string HotkeyCombo { get; set; }  // e.g. "Ctrl+Alt+N"
        [DataMember(Name = "doubleTapKey", Order = 2)] public string DoubleTapKey { get; set; } // "Ctrl" | "Alt" | "Shift"
        [DataMember(Name = "autoStart", Order = 3)] public bool AutoStart { get; set; }
        [DataMember(Name = "topmost", Order = 4)] public bool Topmost { get; set; }
        [DataMember(Name = "theme", Order = 5)] public string Theme { get; set; }             // "dark" | "light"
        [DataMember(Name = "winW", Order = 6)] public double WinW { get; set; }
        [DataMember(Name = "winH", Order = 7)] public double WinH { get; set; }
        [DataMember(Name = "palette", Order = 8)] public int PaletteIndex { get; set; }
        [DataMember(Name = "glass", Order = 9)] public bool Glass { get; set; }
        [DataMember(Name = "glassAlpha", Order = 10)] public double GlassAlpha { get; set; }
        // 右键点在待办条空白处 = 切换完成（等同点左边的圈）
        [DataMember(Name = "rightDone", Order = 11)] public bool RightDone { get; set; }
        // 关闭窗口时收进托盘（默认 false = 关闭即退出程序）
        [DataMember(Name = "closeToTray", Order = 12)] public bool CloseToTray { get; set; }

        // ===== 截图识别 =====
        // 引擎三选一：
        //   "space"  = OCR.space（免费、免注册，默认 helloworld 演示 key；可填自己的 key 提高额度）
        //   "baidu"  = 百度智能云 OCR（要去百度云建应用拿 Key，免费 1000 次/月）
        //   "system" = Windows 自带 OCR（离线，质量一般）
        [DataMember(Name = "ocrEngine", Order = 13)] public string OcrEngine { get; set; }
        [DataMember(Name = "ocrApiKey", Order = 14)] public string OcrApiKey { get; set; }
        [DataMember(Name = "ocrSecret", Order = 15)] public string OcrSecret { get; set; }
        [DataMember(Name = "ocrSpaceKey", Order = 16)] public string OcrSpaceKey { get; set; }

        // DataContractJsonSerializer 反序列化不会调用构造函数，
        // 老 settings.json 里没有 rightDone 时会变成 false；这里先铺默认值再覆盖。
        [System.Runtime.Serialization.OnDeserializing]
        private void BeforeLoad(System.Runtime.Serialization.StreamingContext ctx)
        {
            RightDone = true;
            OcrEngine = "baidu";     // 老 settings.json 没这个字段时给默认值
        }

        public Settings()
        {
            HotkeyMode = "combo";
            HotkeyCombo = "Ctrl+Alt+N";
            DoubleTapKey = "Ctrl";
            AutoStart = false;
            Topmost = false;
            Theme = "dark";
            WinW = 460;
            WinH = 720;
            PaletteIndex = 9;   // 默认：深墨绿
            Glass = true;
            RightDone = true;
            GlassAlpha = 0.72;  // 窗口底色不透明度（越小越透）
            OcrEngine = "baidu";
            OcrApiKey = "";
            OcrSecret = "";
            OcrSpaceKey = "";
        }
    }
}
