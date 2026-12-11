using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Runtime.Serialization;
using System.Runtime.Serialization.Json;
using System.Text;
using TempNotes;

namespace TempNotes2
{
    /// <summary>草稿里的一个占位附件（还没挂到任何待办上）。</summary>
    [DataContract]
    public class DraftAtt
    {
        [DataMember(Name = "id", Order = 0)] public string Id { get; set; }
        [DataMember(Name = "name", Order = 1)] public string Name { get; set; }
        [DataMember(Name = "kind", Order = 2)] public string Kind { get; set; }
        [DataMember(Name = "size", Order = 3)] public long Size { get; set; }
        [DataMember(Name = "stored", Order = 4)] public string StoredPath { get; set; }
    }

    [DataContract]
    public class DraftState
    {
        [DataMember(Name = "text", Order = 0)] public string Text { get; set; }
        [DataMember(Name = "atts", Order = 1)] public List<DraftAtt> Atts { get; set; }
    }

    /// <summary>
    /// 输入框草稿：还没提交的文字 + 占位附件，程序关掉也不丢。
    ///
    /// 存本机私有目录（%LOCALAPPDATA%\TempNotes\draft），**不进数据目录**：
    /// 草稿是「未提交状态」，放 OneDrive 里既白白上传大文件，两台桌面机同时写
    /// 还会互相覆盖（一台的草稿把另一台的吃掉）。正式数据才需要跨端同步。
    ///
    /// 结构：
    ///   draft.json            { text, atts:[{id,name,kind,size,stored}] }
    ///   files\&lt;attId&gt;\&lt;原名&gt;   占位附件的实体（拖进来那一刻就落盘，源文件删了也不影响）
    ///   tmp\&lt;token&gt;.part      分片接收中的临时文件，启动时整目录清空
    /// </summary>
    public class DraftStore
    {
        /// <summary>占位附件上限。和 Android 输入框的 9 格保持一致。</summary>
        public const int MaxAtts = 9;

        private readonly object _lock = new object();

        public string Dir { get; private set; }
        public string FilesDir { get { return Path.Combine(Dir, "files"); } }
        public string TmpDir { get { return Path.Combine(Dir, "tmp"); } }
        public string JsonPath { get { return Path.Combine(Dir, "draft.json"); } }

        public DraftState State { get; private set; }

        private static readonly DataContractJsonSerializer Ser =
            new DataContractJsonSerializer(typeof(DraftState));

        public DraftStore()
            : this(null)
        {
        }

        /// <summary>dir 为空 = 用户真实草稿目录；测试传临时目录进来，绝不碰线上草稿。</summary>
        public DraftStore(string dir)
        {
            if (string.IsNullOrEmpty(dir))
            {
                string baseDir = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
                Dir = Path.Combine(baseDir, "TempNotes", "draft");
            }
            else
            {
                Dir = dir;
            }
            State = new DraftState { Text = "", Atts = new List<DraftAtt>() };
            EnsureDirs();
            Load();
        }

        private void EnsureDirs()
        {
            try
            {
                Directory.CreateDirectory(Dir);
                Directory.CreateDirectory(FilesDir);
                Directory.CreateDirectory(TmpDir);
            }
            catch { }
        }

        public bool IsEmpty
        {
            get
            {
                lock (_lock)
                    return string.IsNullOrEmpty(State.Text) && (State.Atts == null || State.Atts.Count == 0);
            }
        }

        public int Count
        {
            get { lock (_lock) return State.Atts == null ? 0 : State.Atts.Count; }
        }

        /// <summary>读盘 + 自修复：文件被手工删掉的占位、以及对不上的孤儿目录一并清掉。</summary>
        public void Load()
        {
            lock (_lock)
            {
                State = new DraftState { Text = "", Atts = new List<DraftAtt>() };
                // tmp 里一定是没接收完的分片（进程在传输中途被杀），留着只会占空间
                try { if (Directory.Exists(TmpDir)) Directory.Delete(TmpDir, true); } catch { }
                try { Directory.CreateDirectory(TmpDir); } catch { }

                try
                {
                    if (File.Exists(JsonPath))
                    {
                        using (var fs = new FileStream(JsonPath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite))
                        {
                            var st = (DraftState)Ser.ReadObject(fs);
                            if (st != null)
                            {
                                State.Text = st.Text ?? "";
                                State.Atts = st.Atts ?? new List<DraftAtt>();
                            }
                        }
                    }
                }
                catch { State = new DraftState { Text = "", Atts = new List<DraftAtt>() }; }

                // 实体不在的占位直接剔除（别在界面上留一个打不开的格子）
                int before = State.Atts.Count;
                State.Atts = State.Atts.Where(a =>
                    a != null && !string.IsNullOrEmpty(a.Id) &&
                    !string.IsNullOrEmpty(a.StoredPath) && File.Exists(a.StoredPath)).ToList();
                if (State.Atts.Count != before) SaveNoLock();

                // 孤儿目录：files 下没有对应记录的
                try
                {
                    var alive = new HashSet<string>(State.Atts.Select(a => a.Id), StringComparer.OrdinalIgnoreCase);
                    foreach (var d in Directory.GetDirectories(FilesDir))
                    {
                        if (!alive.Contains(Path.GetFileName(d)))
                        {
                            try { Directory.Delete(d, true); } catch { }
                        }
                    }
                }
                catch { }
            }
        }

        public void SetText(string text)
        {
            lock (_lock)
            {
                text = text ?? "";
                if (string.Equals(State.Text, text, StringComparison.Ordinal)) return;
                State.Text = text;
                SaveNoLock();
            }
        }

        /// <summary>拖进来的文件先落到草稿目录。返回 null 表示被上限挡住或搬运失败。</summary>
        public DraftAtt AddFile(string name, string kind, long size, string tempPath)
        {
            lock (_lock)
            {
                if (State.Atts.Count >= MaxAtts) return null;
                string id = Guid.NewGuid().ToString("N");
                string dir = Path.Combine(FilesDir, id);
                try
                {
                    Directory.CreateDirectory(dir);
                    string safe = MakeSafeName(name);
                    string target = Path.Combine(dir, safe);
                    int n = 1;
                    while (File.Exists(target))
                        target = Path.Combine(dir, Path.GetFileNameWithoutExtension(safe) + " (" + (++n) + ")" + Path.GetExtension(safe));
                    File.Move(tempPath, target);
                    var a = new DraftAtt
                    {
                        Id = id,
                        Name = Path.GetFileName(target),
                        Kind = string.IsNullOrEmpty(kind) ? "file" : kind,
                        Size = size,
                        StoredPath = target
                    };
                    State.Atts.Add(a);
                    SaveNoLock();
                    return a;
                }
                catch
                {
                    try { if (Directory.Exists(dir)) Directory.Delete(dir, true); } catch { }
                    return null;
                }
            }
        }

        /// <summary>按前端给的 id 顺序重排（越界/未知 id 由这里理掉）。</summary>
        public void Reorder(IList<string> ids)
        {
            lock (_lock)
            {
                if (ids == null || ids.Count == 0 || State.Atts.Count < 2) return;
                var byId = State.Atts.ToDictionary(a => a.Id, a => a, StringComparer.OrdinalIgnoreCase);
                var next = new List<DraftAtt>();
                foreach (var id in ids)
                {
                    DraftAtt a;
                    if (!string.IsNullOrEmpty(id) && byId.TryGetValue(id, out a) && !next.Contains(a)) next.Add(a);
                }
                foreach (var a in State.Atts) if (!next.Contains(a)) next.Add(a);
                State.Atts = next;
                SaveNoLock();
            }
        }

        /// <summary>删一个占位（连同实体目录）。返回被删的记录，调用方负责删缩略图缓存。</summary>
        public DraftAtt Remove(string attId)
        {
            lock (_lock)
            {
                var a = State.Atts.FirstOrDefault(x => string.Equals(x.Id, attId, StringComparison.OrdinalIgnoreCase));
                if (a == null) return null;
                State.Atts.Remove(a);
                try { Directory.Delete(Path.Combine(FilesDir, a.Id), true); } catch { }
                SaveNoLock();
                return a;
            }
        }

        /// <summary>清空草稿（提交成功 / 用户点清除）。返回被清掉的记录，调用方删缩略图。</summary>
        public List<DraftAtt> Clear()
        {
            lock (_lock)
            {
                var all = State.Atts == null ? new List<DraftAtt>() : new List<DraftAtt>(State.Atts);
                State.Text = "";
                State.Atts = new List<DraftAtt>();
                foreach (var a in all)
                {
                    try { Directory.Delete(Path.Combine(FilesDir, a.Id), true); } catch { }
                }
                SaveNoLock();
                return all;
            }
        }

        /// <summary>提交用的快照（顺序即界面上的顺序）。</summary>
        public List<DraftAtt> Snapshot()
        {
            lock (_lock) return State.Atts == null ? new List<DraftAtt>() : new List<DraftAtt>(State.Atts);
        }

        /// <summary>
        /// 把占位实体搬进 blobs\&lt;noteId&gt;\，返回新建的 Attachment（id 原样保留，缩略图缓存直接复用）。
        /// 单个文件搬失败只记录，不中断其它文件；失败的留在草稿里继续可见。
        /// 调用方负责：加进 Note、Save、按 movedIds 清草稿记录。
        /// </summary>
        public List<Attachment> CommitTo(string noteId, string blobRoot, out List<string> movedIds, out string lastErr)
        {
            lock (_lock)
            {
                var result = new List<Attachment>();
                movedIds = new List<string>();
                lastErr = "";
                if (State.Atts == null || State.Atts.Count == 0) return result;

                string dir = Path.Combine(blobRoot, noteId);
                try { Directory.CreateDirectory(dir); }
                catch (Exception ex) { lastErr = ex.Message; return result; }

                foreach (var d in State.Atts)
                {
                    try
                    {
                        string safe = MakeSafeName(d.Name);
                        string target = Path.Combine(dir, safe);
                        int n = 1;
                        while (File.Exists(target))
                            target = Path.Combine(dir, Path.GetFileNameWithoutExtension(safe) +
                                " (" + (++n) + ")" + Path.GetExtension(safe));
                        File.Move(d.StoredPath, target);
                        result.Add(new Attachment
                        {
                            Id = d.Id,
                            Kind = d.Kind,
                            OrigName = Path.GetFileName(target),
                            StoredPath = target,
                            Size = d.Size,
                            Linked = false
                        });
                        movedIds.Add(d.Id);
                    }
                    catch (Exception ex) { lastErr = ex.Message; }
                }
                return result;
            }
        }

        public string SnapshotText()
        {
            lock (_lock) return State.Text ?? "";
        }

        /// <summary>只从草稿记录里摘掉，不动实体、也不动缩略图缓存。
        /// 提交成功后搬走的附件已经挂在待办上，它的 ico_v3_/v2 缓存必须留着，
        /// 误删就会让卡片上的附件变成一格空白。</summary>
        public void Forget(string attId)
        {
            lock (_lock)
            {
                var a = State.Atts.FirstOrDefault(x => string.Equals(x.Id, attId, StringComparison.OrdinalIgnoreCase));
                if (a == null) return;
                State.Atts.Remove(a);
                SaveNoLock();
            }
        }

        /// <summary>提交时把实体从草稿目录挪走之后，只清记录、不再删文件。</summary>
        public void ClearAfterCommit()
        {
            lock (_lock)
            {
                State.Text = "";
                State.Atts = new List<DraftAtt>();
                SaveNoLock();
            }
        }

        private void SaveNoLock()
        {
            try
            {
                using (var ms = new MemoryStream())
                {
                    Ser.WriteObject(ms, State);
                    string tmp = JsonPath + ".tmp";
                    File.WriteAllBytes(tmp, ms.ToArray());
                    if (File.Exists(JsonPath)) File.Delete(JsonPath);
                    File.Move(tmp, JsonPath);
                }
            }
            catch { }
        }

        /// <summary>文件名去掉路径分隔符和控制字符（原名只当显示/落盘名用）。</summary>
        public static string MakeSafeName(string name)
        {
            string s = Path.GetFileName((name ?? "").Replace('\\', '/').Trim());
            if (string.IsNullOrWhiteSpace(s)) s = "file";
            var sb = new StringBuilder(s.Length);
            foreach (char c in s)
                sb.Append(char.IsControl(c) || c == ':' || c == '*' || c == '?' || c == '"' || c == '<' || c == '>' || c == '|' ? '_' : c);
            string r = sb.ToString().Trim();
            return r.Length == 0 ? "file" : r;
        }
    }
}
