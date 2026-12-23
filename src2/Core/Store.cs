using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Runtime.Serialization.Json;
using System.Text;

namespace TempNotes
{
    /// <summary>
    /// 数据层：notes.json 单文件存全部笔记；附件实体在 blobs\&lt;noteId&gt;\&lt;原始文件名&gt;。
    /// 附件保持原始文件名是硬要求——拖到微信时对方看到的文件名就是磁盘名。
    /// </summary>
    public class Store
    {
        public string Root { get; private set; }
        public string BlobDir { get { return Path.Combine(Root, "blobs"); } }
        public string ThumbDir { get { return Path.Combine(Root, "thumbs"); } }
        public string BackupDir { get { return Path.Combine(Root, "backup"); } }
        public string DbPath { get { return Path.Combine(Root, "notes.json"); } }

        public Database Db { get; private set; }
        public Settings Settings { get; private set; }

        // —— v2813：优先级名称 —— 一个颜色一个名字，索引与前端 NOTE_COLORS 一一对应 ——
        public const int LabelCount = 10;
        public List<string> Labels { get; private set; }
        private List<int> _labelOrder;                        // chip 顺序：0..9 的一个排列（v2816）
        public List<int> LabelOrder
        {
            get { if (_labelOrder == null) _labelOrder = DefaultOrder(); return _labelOrder; }
            private set { _labelOrder = value; }
        }
        public string LabelsPath { get { return Path.Combine(Root, "labels.json"); } }
        private DateTime _labelsMtime = DateTime.MinValue;   // 已读盘的那份 labels.json 的 mtime（跨端热同步用）
        // v2830：只有"确实从盘上读到过一份可信的名字"才允许写回。
        // 2026-11-10 曾因为「读的时候被占用 → 拿到一份空默认值 → 用户一改名就整份覆盖」把名字抹掉一次，
        // 所以这里把「没读到」和「读到的是空的」彻底分开：没读到就一个字节都不许写。
        private bool _labelsLoaded = false;
        private bool _labelsWarned = false;

        // —— v2810：数据改成「一条笔记一个文件」——
        // 单文件 notes.json 在两台机器同时写时是整个文件级的竞态：谁后写谁把对方的改动整份吃掉，
        // 而且删除无法表达（合并只会「加回来」）。拆分后每个笔记各占一个文件，OneDrive 逐文件同步，
        // 冲突范围从「整库」缩小到「同一条笔记」，删除用 deleted\<id>.json 墓碑表达。
        public string NotesDir { get { return Path.Combine(Root, "notes"); } }
        public string DeletedDir { get { return Path.Combine(Root, "deleted"); } }

        private readonly Dictionary<string, string> _written = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase); // id → 上次写入时的内容指纹
        private readonly Dictionary<string, DateTime> _seen = new Dictionary<string, DateTime>(StringComparer.OrdinalIgnoreCase); // 文件全路径 → 已读 mtime

        private long _loadedRev;                // 兼容旧字段（已不再用于判断）
        private DateTime _loadedWriteUtc;       // 兼容旧字段（已不再用于判断）
        private bool _saving;                   // 防止 Save ↔ Merge 互相递归
        private bool _cloudSkipPending;         // 本次 Load/合并碰到过云端占位文件（等它落地后要补一次合并）
        private static readonly HashSet<string> _cloudSkipLogged = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        // —— v2853.4：墓碑缓存 ——
        // _tombStamp = 与内存 Db.Deleted 对齐时 deleted\ 的目录指纹（与 ProbeDiskStamp 的 deleted 段同一算法）。
        // 每次 Save 的回读先比它：没变就沿用内存里的 Db.Deleted，不再重开那 355 个墓碑文件逐个反序列化（实测 75~90ms）；
        // 变了（另一台删过东西）才重读。指纹在「读之前」取，读期间又落地的改动下次一定不一致、不会漏。
        private string _tombStamp;
        private int _tombScans;                 // 全量读墓碑文件的次数（诊断 / 回归测试断言用）
        /// <summary>本 Store 实例累计全量读墓碑文件的次数（回归测试用来确认「没变就不重读」）。</summary>
        public int TombstoneScans { get { return _tombScans; } }

        private static readonly DataContractJsonSerializer DbSer =
            new DataContractJsonSerializer(typeof(Database));
        private static readonly DataContractJsonSerializer SetSer =
            new DataContractJsonSerializer(typeof(Settings));
        private static readonly DataContractJsonSerializer NoteSer =
            new DataContractJsonSerializer(typeof(Note));
        private static readonly DataContractJsonSerializer TombSer =
            new DataContractJsonSerializer(typeof(Tombstone));
        private static readonly DataContractJsonSerializer LabSer =
            new DataContractJsonSerializer(typeof(LabelFile));

        /// <summary>日志回调（由 MainWindow 注入，写进 bridge.log）。</summary>
        public static Action<string> LogSink;
        private static void Log(string msg)
        {
            try { var s = LogSink; if (s != null) s("Store " + msg); } catch { }
        }

        /// <summary>数据目录的引导文件，放在 exe 同目录。不能写进 settings.json ——
        /// settings.json 本身就在数据目录里，改目录时等于自己搬自己。</summary>
        private static string RootFile { get { return Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "root.txt"); } }
        public static string DefaultRoot { get { return Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "data"); } }

        private static string ReadRoot()
        {
            try
            {
                if (File.Exists(RootFile))
                {
                    string s = File.ReadAllText(RootFile).Trim().Trim('"');
                    if (s.Length > 0) return s;
                }
            }
            catch { }
            return DefaultRoot;
        }

        public Store()
        {
            Root = ReadRoot();
            EnsureDirs();
            Load();
            // 启动时修一次失效路径（数据目录搬过家、或从另一台机器同步过来的 notes.json），
            // 否则附件一律显示「文件已被移动或删除」，清空回收站也删不掉实体。
            try { RepairAttachmentPaths(); } catch { }
            // v2844：清掉 OneDrive 同步冲突副本（<id>-<机器名>.json）。
            // 必须在 Load 之后：要拿 Load 时建立的墓碑表来判断哪些是已删笔记的孤儿。
            // 重复副本以前会「读得进内存、永远删不掉」，导致每次启动都重算一遍。
            try { SweepConflictCopies(); } catch { }
        }

        private void EnsureDirs()
        {
            Directory.CreateDirectory(Root);
            Directory.CreateDirectory(NotesDir);
            Directory.CreateDirectory(DeletedDir);
            Directory.CreateDirectory(BlobDir);
            Directory.CreateDirectory(ThumbDir);
            Directory.CreateDirectory(BackupDir);
        }

        /// <summary>
        /// 切换数据目录（移动 + 合并 + 去重）：
        ///   1) 读目标目录里已有的 notes.json（比如 OneDrive 上别的机器同步过去的）；
        ///   2) 和本机现有数据合并：按 Note.Id 去重，同一条取 updated 更新的那份，附件取并集；
        ///   3) 复制 blobs / thumbs 里目标没有的文件（同名跳过）；
        ///   4) 原子写入目标 notes.json 并校验条数；
        ///   5) 切到新目录、写 root.txt、重新载入；
        ///   6) 移动语义：确认合并落盘后，删掉源目录里的数据文件（root.txt 在 exe 目录，不参与）。
        /// </summary>
        /// <summary>读某个数据目录里的全部笔记（兼容旧版单文件 notes.json 与新版 notes\ 目录）。</summary>
        private List<Note> ReadNotesFromRoot(string root)
        {
            var list = new List<Note>();
            try
            {
                string nd = Path.Combine(root, "notes");
                var files = SafeFiles(nd, "*.json");
                if (files.Count > 0)
                {
                    foreach (var f in files) { var n = TryReadNote(f); if (n != null) list.Add(n); }
                    return list;
                }
                string legacy = Path.Combine(root, "notes.json");
                if (File.Exists(legacy))
                {
                    var db = LoadJson<Database>(legacy, DbSer);
                    if (db != null && db.Notes != null)
                        foreach (var n in db.Notes) { if (n == null) continue; Normalize(n); list.Add(n); }
                }
            }
            catch { }
            return list;
        }

        public bool SwitchRoot(string newRoot, out string msg)
        {
            msg = "";
            try
            {
                if (string.IsNullOrWhiteSpace(newRoot)) { msg = "目录为空"; return false; }
                newRoot = Path.GetFullPath(newRoot.Trim().Trim('"')).TrimEnd('\\');
                string old = Root.TrimEnd('\\');
                if (string.Equals(newRoot, old, StringComparison.OrdinalIgnoreCase)) { msg = "和当前目录相同"; return false; }
                if (newRoot.StartsWith(old + "\\", StringComparison.OrdinalIgnoreCase))
                { msg = "新目录不能在当前数据目录里面"; return false; }
                if (old.StartsWith(newRoot + "\\", StringComparison.OrdinalIgnoreCase))
                { msg = "当前目录在新目录里面，不能这样合并"; return false; }

                Directory.CreateDirectory(newRoot);
                Directory.CreateDirectory(Path.Combine(newRoot, "notes"));
                Directory.CreateDirectory(Path.Combine(newRoot, "deleted"));

                // ---- 1) 目标目录已有数据（旧版单文件 / 新版按笔记分文件都认）----
                var targetNotes = ReadNotesFromRoot(newRoot);
                var tomb = new Dictionary<string, long>(StringComparer.OrdinalIgnoreCase);
                foreach (var t in ReadTombstoneFiles(Path.Combine(newRoot, "deleted")))
                    if (t != null && !string.IsNullOrEmpty(t.Id)) tomb[t.Id] = t.At;
                if (Db.Deleted != null)
                    foreach (var t in Db.Deleted)
                        if (t != null && !string.IsNullOrEmpty(t.Id))
                        { long o; if (!tomb.TryGetValue(t.Id, out o) || t.At > o) tomb[t.Id] = t.At; }

                // ---- 2) 合并去重 ----
                var byId = new Dictionary<string, Note>(StringComparer.OrdinalIgnoreCase);
                foreach (var n in targetNotes) if (n != null && !string.IsNullOrEmpty(n.Id)) byId[n.Id] = n;

                int added = 0, dup = 0, mergedAtt = 0;
                foreach (var src in Db.Notes)
                {
                    if (src == null || string.IsNullOrEmpty(src.Id)) continue;
                    if (src.Attachments == null) src.Attachments = new List<Attachment>();

                    Note exist;
                    if (!byId.TryGetValue(src.Id, out exist))
                    {
                        byId[src.Id] = src; added++;
                        continue;
                    }
                    dup++;
                    Note newer = (src.UpdatedAt > exist.UpdatedAt) ? src : exist;
                    Note older = ReferenceEquals(newer, src) ? exist : src;
                    if (newer.Attachments == null) newer.Attachments = new List<Attachment>();
                    var ids = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
                    foreach (var a in newer.Attachments) if (a != null && !string.IsNullOrEmpty(a.Id)) ids.Add(a.Id);
                    foreach (var a in (older.Attachments ?? new List<Attachment>()))
                    {
                        if (a == null || string.IsNullOrEmpty(a.Id) || ids.Contains(a.Id)) continue;
                        newer.Attachments.Add(a); ids.Add(a.Id); mergedAtt++;
                    }
                    byId[src.Id] = newer;
                }

                // 墓碑说话：删过的条目不再写回目标目录
                foreach (var t in tomb)
                {
                    Note n;
                    if (byId.TryGetValue(t.Key, out n) && t.Value >= n.UpdatedAt) byId.Remove(t.Key);
                }

                // ---- 3) 附件实体 / 缩略图 ----
                // 先看目标盘放不放得下：放不下就当场拒绝，绝不进入「复制一半」的状态。
                try
                {
                    long need = DirSize(BlobDir) + DirSize(ThumbDir);
                    string rootPath = Path.GetPathRoot(newRoot);
                    if (!string.IsNullOrEmpty(rootPath) && rootPath.Length >= 2 && rootPath[1] == ':')
                    {
                        var di = new DriveInfo(rootPath);
                        if (di.AvailableFreeSpace < need + (64L << 20))
                        {
                            msg = "目标盘空间不足：需要约 " + SizeText(need) + "，可用 " +
                                  SizeText(di.AvailableFreeSpace) + "（源目录未动）";
                            return false;
                        }
                    }
                }
                catch { }

                int copied = 0, skipped = 0;
                var copyFailures = new List<string>();
                CopyTreeInto(BlobDir, Path.Combine(newRoot, "blobs"), ref copied, ref skipped, copyFailures);
                CopyTreeInto(ThumbDir, Path.Combine(newRoot, "thumbs"), ref copied, ref skipped, copyFailures);
                if (copyFailures.Count > 0)
                {
                    msg = "迁移中止：" + copyFailures.Count + " 个文件没复制成功，源目录未删除（首个：" +
                          copyFailures[0] + "）";
                    return false;
                }

                string targetSet = Path.Combine(newRoot, "settings.json");
                try
                {
                    if (!File.Exists(targetSet) && File.Exists(Path.Combine(old, "settings.json")))
                        File.Copy(Path.Combine(old, "settings.json"), targetSet, false);
                    // 优先级名称跟着数据目录一起搬（它是数据，不是本机偏好）
                    string targetLbl = Path.Combine(newRoot, "labels.json");
                    if (!File.Exists(targetLbl) && File.Exists(LabelsPath))
                        File.Copy(LabelsPath, targetLbl, false);
                }
                catch { }

                // ---- 4) 落盘并校验 ----
                var merged = new Database { Notes = new List<Note>(byId.Values), Deleted = new List<Tombstone>() };
                foreach (var t in tomb) merged.Deleted.Add(new Tombstone { Id = t.Key, At = t.Value });
                RepathAttachments(merged, newRoot);

                foreach (var n in merged.Notes) WriteAtomic(Path.Combine(newRoot, "notes", n.Id + ".json"), NoteSer, n);
                foreach (var t in merged.Deleted) WriteAtomic(Path.Combine(newRoot, "deleted", t.Id + ".json"), TombSer, t);
                // 旧版单文件留着会和 notes\ 打架，迁移完就改名留档
                string legacyTarget = Path.Combine(newRoot, "notes.json");
                try { if (File.Exists(legacyTarget)) File.Move(legacyTarget, legacyTarget + ".migrated-" + DateTime.Now.ToString("yyyyMMdd-HHmmss")); } catch { }

                // 校验不能只看条数：id 集合、附件实体、文件长度都要对上，
                // 否则「笔记在、附件没了」也会被当成迁移成功，然后源目录被删。
                var check = ReadNotesFromRoot(newRoot);
                var wantIds = new HashSet<string>(merged.Notes.Select(x => x.Id), StringComparer.OrdinalIgnoreCase);
                var gotIds = new HashSet<string>(check.Select(x => x.Id), StringComparer.OrdinalIgnoreCase);
                if (!wantIds.SetEquals(gotIds))
                {
                    msg = "校验失败：应写 " + wantIds.Count + " 条，实际读回 " + gotIds.Count +
                          " 条（id 集合不一致，源目录未删除）";
                    return false;
                }

                var attProblems = new List<string>();
                foreach (var n in merged.Notes)
                {
                    if (n == null || n.Attachments == null) continue;
                    foreach (var a in n.Attachments)
                    {
                        if (a == null || a.Linked || string.IsNullOrEmpty(a.StoredPath)) continue;
                        if (!a.StoredPath.StartsWith(newRoot, StringComparison.OrdinalIgnoreCase)) continue;
                        if (!LocalFileExists(a.StoredPath)) { attProblems.Add((a.OrigName ?? a.Id) + " 缺失/云端未落地"); continue; }
                        if (a.Size > 0)
                        {
                            try
                            {
                                long len = new FileInfo(a.StoredPath).Length;
                                if (len != a.Size) attProblems.Add((a.OrigName ?? a.Id) + " 长度 " + len + "≠" + a.Size);
                            }
                            catch { }
                        }
                    }
                }
                if (attProblems.Count > 0)
                {
                    msg = "迁移中止：" + attProblems.Count + " 个附件校验不通过，源目录未删除（首个：" +
                          attProblems[0] + "）";
                    return false;
                }

                // ---- 5) 切换 ----
                // root.txt 先写：写不进去就整个中止，避免「这次切过去了、重启又回旧的」。
                try { File.WriteAllText(RootFile, newRoot); }
                catch (Exception ex) { msg = "写入 root.txt 失败：" + ex.Message + "（源目录未删除）"; return false; }

                string oldRoot = Root;
                Root = newRoot;
                EnsureDirs();
                Load();

                // ---- 6) 移动语义：源目录清空（只删数据，不删目录本身）----
                // 走到这里代表：复制 0 失败、笔记 id 集合一致、附件实体与长度全部通过。
                try { DeleteDataFiles(oldRoot); } catch { }

                msg = "合并完成：新增 " + added + " 条，重复合并 " + dup + " 条（补进附件 " + mergedAtt +
                      " 个），复制文件 " + copied + " 个" + (skipped > 0 ? "，同名跳过 " + skipped + " 个" : "") +
                      "；源目录数据已清空";
                return true;
            }
            catch (Exception ex) { msg = ex.Message; return false; }
        }

        /// <summary>
        /// 复制目录树，只补目标缺失的文件（同名不覆盖）。
        /// 失败不再吞掉：每个失败都记进 failures，调用方据此决定能不能删源目录。
        /// </summary>
        private static void CopyTreeInto(string from, string to, ref int copied, ref int skipped, List<string> failures)
        {
            if (!Directory.Exists(from)) return;
            try { Directory.CreateDirectory(to); }
            catch (Exception ex) { failures.Add("建目录失败 " + to + "：" + ex.Message); return; }

            foreach (var f in Directory.GetFiles(from))
            {
                string dst = Path.Combine(to, Path.GetFileName(f));
                if (File.Exists(dst)) { skipped++; continue; }
                try { File.Copy(f, dst, false); copied++; }
                catch (Exception ex) { failures.Add(Path.GetFileName(f) + "：" + ex.Message); }
            }
            foreach (var d in Directory.GetDirectories(from))
                CopyTreeInto(d, Path.Combine(to, Path.GetFileName(d)), ref copied, ref skipped, failures);
        }

        /// <summary>目录树总字节数；算不出来返回 0（不做空间判断，保持原行为）。</summary>
        private static long DirSize(string dir)
        {
            long total = 0;
            try
            {
                if (!Directory.Exists(dir)) return 0;
                foreach (var f in Directory.GetFiles(dir, "*", SearchOption.AllDirectories))
                { try { total += new FileInfo(f).Length; } catch { } }
            }
            catch { }
            return total;
        }

        private static string SizeText(long b)
        {
            if (b >= 1024L * 1024 * 1024) return (b / 1024.0 / 1024 / 1024).ToString("0.00") + " GB";
            if (b >= 1024 * 1024) return (b / 1024.0 / 1024).ToString("0.0") + " MB";
            if (b >= 1024) return (b / 1024.0).ToString("0") + " KB";
            return b + " B";
        }

        /// <summary>删掉某个数据目录里的数据文件（移动成功后清理源目录）。</summary>
        private static void DeleteDataFiles(string root)
        {
            if (string.IsNullOrEmpty(root) || !Directory.Exists(root)) return;
            foreach (var dir in new[] { "notes", "deleted", "blobs", "thumbs", "backup" })
            {
                try { var d = Path.Combine(root, dir); if (Directory.Exists(d)) Directory.Delete(d, true); } catch { }
            }
            foreach (var f in new[] { "notes.json", "settings.json" })
            {
                try { var x = Path.Combine(root, f); if (File.Exists(x)) File.Delete(x); } catch { }
            }
        }

        /// <summary>当前数据目录占用的空间（给设置面板显示）。</summary>
        public string DataSizeText
        {
            get
            {
                try
                {
                    long total = 0;
                    foreach (var f in Directory.GetFiles(Root, "*", SearchOption.AllDirectories))
                    { try { total += new FileInfo(f).Length; } catch { } }
                    if (total >= 1024L * 1024 * 1024) return (total / 1024.0 / 1024 / 1024).ToString("0.00") + " GB";
                    if (total >= 1024 * 1024) return (total / 1024.0 / 1024).ToString("0.0") + " MB";
                    if (total >= 1024) return (total / 1024.0).ToString("0") + " KB";
                    return total + " B";
                }
                catch { return "未知"; }
            }
        }

        // ---------------- 读写 ----------------

        public void Load()
        {
            EnsureDirs();
            MigrateLegacyDb();                       // 老的单文件 notes.json → notes\<id>.json（只做一次，原文件改名留档）

            Db = new Database();
            Settings = LoadJson<Settings>(Path.Combine(Root, "settings.json"), SetSer) ?? new Settings();
            var ll = LoadLabels();
            // v2830：读不到就先用一份空表占位（前端要有东西可回推），但 _labelsLoaded 仍是 false，
            // 谁都不许拿这份占位去覆盖盘上的真名字。
            Labels = ll ?? new List<string>(new string[LabelCount]);

            _written.Clear();
            _seen.Clear();

            var byId = new Dictionary<string, Note>(StringComparer.OrdinalIgnoreCase);
            // v2851.10：先读墓碑，再扫笔记文件。已删笔记的文件不再打开 —— 12:33 卡死就卡在这里。
            // v2853.4：读之前先取 deleted\ 指纹（和 ProbeDiskStamp 同一套算法），作为之后 Save 判断
            // 「墓碑变没变」的基准：没变就直接沿用内存里的 Db.Deleted，不必每次存盘重读几百个墓碑。
            string tombStampBeforeRead = StampOfDir(DeletedDir);
            var tombstones = ReadTombstoneFiles();
            Db.Deleted = tombstones;
            _tombStamp = tombStampBeforeRead;
            var tombIds = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            foreach (var t in tombstones)
                if (t != null && !string.IsNullOrEmpty(t.Id)) tombIds.Add(t.Id);

            foreach (var f in SafeFiles(NotesDir, "*.json"))
            {
                string fid = IdFromFileName(f);
                if (fid != null && tombIds.Contains(fid))
                {
                    LogSkipOnce("读取已删笔记", f, "跳过读取已删笔记文件（墓碑已存在，不打开 OneDrive 文件）");
                    continue;
                }
                var n = TryReadNote(f);
                if (n == null) continue;
                if (tombIds.Contains(n.Id))
                {
                    LogSkipOnce("读取已删笔记", f, "跳过读取已删笔记文件（内容 id 命中墓碑，不合并进内存）");
                    continue;
                }
                _seen[f] = LastWriteUtc(f);
                Note exist;
                if (!byId.TryGetValue(n.Id, out exist)) byId[n.Id] = n;
                else if (n.UpdatedAt > exist.UpdatedAt) byId[n.Id] = n;   // 同 id 多份 = 同步冲突副本，取新的
                else if (n.UpdatedAt == exist.UpdatedAt)
                {
                    // v2844：同一时刻的两份（典型是 OneDrive 把正名和副本都同步下来了），
                    // 以前谁先被枚举谁赢 —— 目录枚举顺序不稳定，于是「同一份数据每次启动显示不一样」。
                    // 现在定死：正名文件（<id>.json）优先，副本只在正名缺失时才有资格代表这条笔记。
                    string existFile = NotePath(exist.Id);
                    bool mineCanonical = IsCanonicalNoteFile(f, n.Id);
                    bool existCanonical = LocalFileExists(existFile) && IsCanonicalNoteFile(existFile, exist.Id);
                    if (mineCanonical && !existCanonical) byId[n.Id] = n;
                }
            }
            Db.Notes = byId.Values.ToList();

            ApplyTombstones();                        // 别的机器删掉的，这里不要复活
            PruneTombstones();

            // 假置顶清洗：已完成 / 回收站里的笔记不该带 pinned。老版本或同步写入会留下
            // status!=0 && pinned=true，平时看不出来，一旦「取消完成」就会自己跳进置顶区。
            int fakePins = 0;
            foreach (var n in Db.Notes)
            {
                if (n == null || n.Status == 0 || !n.Pinned) continue;
                n.Pinned = false;
                n.UpdatedAt = Note.NowMs();
                fakePins++;
                try { WriteAtomic(NotePath(n.Id), NoteSer, n); } catch { }
            }
            if (fakePins > 0) Log("已清理 " + fakePins + " 条假置顶（非待办却带 pinned）");

            foreach (var n in Db.Notes) _written[n.Id] = Signature(n);

            int prunedOnLoad = PruneEmptyNotes();     // 启动即清掉历史遗留的空卡片
            _loadedRev = Db.Rev;
            _loadedWriteUtc = DateTime.UtcNow;
            if (prunedOnLoad > 0) WriteChanged();
            TryBackupOnStart();
        }

        /// <summary>老版本把全部笔记放在 notes.json 里。首次升级到 v2810 时拆成一注一文件。</summary>
        private void MigrateLegacyDb()
        {
            try
            {
                if (SafeFiles(NotesDir, "*.json").Count > 0) return;      // 已经拆过了
                if (!File.Exists(DbPath)) return;
                var db = LoadJson<Database>(DbPath, DbSer);
                if (db == null || db.Notes == null) return;

                int wrote = 0;
                foreach (var n in db.Notes)
                {
                    if (n == null || string.IsNullOrEmpty(n.Id)) continue;
                    Normalize(n);
                    WriteAtomic(NotePath(n.Id), NoteSer, n);
                    wrote++;
                }
                if (db.Deleted != null)
                    foreach (var t in db.Deleted) if (t != null && !string.IsNullOrEmpty(t.Id)) WriteTombstoneFile(t.Id, t.At);

                // 原文件改名留档，不删 —— 出问题时还能人工翻回旧档
                string keep = DbPath + ".migrated-" + DateTime.Now.ToString("yyyyMMdd-HHmmss");
                try { File.Move(DbPath, keep); } catch { }
                Log("数据已升级为按笔记分文件：" + wrote + " 条（旧档留档 " + Path.GetFileName(keep) + "）");
            }
            catch (Exception ex) { Log("升级数据结构失败：" + ex.Message); }
        }

        private static void Normalize(Note n)
        {
            if (n.Attachments == null) n.Attachments = new List<Attachment>();
            if (n.Text == null) n.Text = "";
            if (n.Sort == 0) n.Sort = n.CreatedAt;
            NoteLinks.Normalize(n);
        }

        private Note TryReadNote(string path)
        {
            try
            {
                if (IsCloudOnlyFile(path))
                {
                    _cloudSkipPending = true;
                    LogCloudSkip("读取", path);
                    return null;
                }
                if (!File.Exists(path)) return null;
                Note n;
                using (var fs = File.OpenRead(path)) n = (Note)NoteSer.ReadObject(fs);
                if (n == null || string.IsNullOrEmpty(n.Id)) return null;
                Normalize(n);
                return n;
            }
            catch { return null; }   // 正在被同步/半写状态：下次扫描再读
        }

        private string NotePath(string id) { return Path.Combine(NotesDir, id + ".json"); }
        private string TombstonePath(string id) { return Path.Combine(DeletedDir, id + ".json"); }

        /// <summary>
        /// v2844：从「任意文件名」里认出笔记 id。
        ///
        /// 正常文件名是 <id>.json。但 OneDrive 在两端同时改同一个文件时，会把其中一份
        /// 改名成 <id>-&lt;机器名&gt;.json / <id>-&lt;机器名&gt;-2.json（实测本机出现过
        /// -xixiaoda、-LAPTOP-4OH5F76B、-3 三种），这些副本以前**读得进内存、却永远删不掉**：
        /// DeleteNoteFile 只按 <id>.json 删正名，副本留在 notes\ 里成了孤儿，
        /// 下次启动又被读回来 → 每次都要重新合并/迁移一遍（用户看到的「每次启动都重算一次」）。
        ///
        /// 判据必须严格：前 32 位是十六进制、后面要么结束、要么以 - 开头再接任意后缀。
        /// 这样用户自己起的普通文件名（不是 32 位 hex 开头）一个都不会被误认。
        /// </summary>
        private static string IdFromFileName(string path)
        {
            try
            {
                string name = Path.GetFileNameWithoutExtension(path);
                if (string.IsNullOrEmpty(name) || name.Length < 32) return null;
                for (int i = 0; i < 32; i++)
                {
                    char c = name[i];
                    bool hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
                    if (!hex) return null;
                }
                if (name.Length == 32) return name;
                if (name[32] != '-') return null;      // 32 位 hex 之后必须是 - 或结束
                return name.Substring(0, 32);
            }
            catch { return null; }
        }

        /// <summary>正名文件（<id>.json）才算「这条笔记的家」。副本一律不是。</summary>
        private static bool IsCanonicalNoteFile(string path, string id)
        {
            try { return string.Equals(Path.GetFileName(path), id + ".json", StringComparison.OrdinalIgnoreCase); }
            catch { return false; }
        }

        /// <summary>
        /// 清掉 notes\ 里的同步冲突副本，返回处理掉的个数。
        ///
        /// 处理三类：
        ///   ① 该 id 已有墓碑（另一台已删除）→ 副本是孤儿，移进 notes\_conflicts\；
        ///   ② 该 id 有正名文件、内容也完全一样 → 纯冗余，移进 notes\_conflicts\；
        ///   ③ 该 id 有正名文件、内容不一样（= 两台真的各改了一版）→ v2845 起按 UpdatedAt 归一：
        ///      新的那份成为正名，旧的那份整份留档进 notes\_conflicts\（不删，随时能翻回来）。
        ///      以前这里是「保留待人工判断」，结果同 id 两份长期并存：内存里按 updated 谁新谁赢、
        ///      磁盘上却两份都在，两台各自显示不同的那一版 —— 就是用户看到的「两端数据不一样」。
        ///
        /// 移走而不是删除：放进 notes\_conflicts\，随时可以手工还原。
        /// </summary>
        public int SweepConflictCopies()
        {
            int moved = 0;
            try
            {
                var files = SafeFiles(NotesDir, "*.json");
                if (files.Count == 0) return 0;

                // 快路径：一条冲突副本都没有就直接返回，不要每轮都去读两百多个墓碑文件。
                // v2845 起 PullFromDisk() 每秒都会调一次这里，这一步必须是纯字符串判断。
                bool anyCopy = false;
                foreach (string f in files)
                {
                    string fid = IdFromFileName(f);
                    if (fid != null && !IsCanonicalNoteFile(f, fid)) { anyCopy = true; break; }
                }
                if (!anyCopy) return 0;

                string keepDir = Path.Combine(NotesDir, "_conflicts");
                var tombstones = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
                foreach (var t in ReadTombstoneFiles())
                    if (t != null && !string.IsNullOrEmpty(t.Id)) tombstones.Add(t.Id);

                foreach (string f in files)
                {
                    string id = IdFromFileName(f);
                    if (id == null) continue;
                    if (IsCanonicalNoteFile(f, id)) continue;      // 正名，不动
                    if (IsCloudOnlyFile(f)) { LogCloudSkip("整理冲突副本", f); continue; }

                    string canon = NotePath(id);
                    bool hasTomb = tombstones.Contains(id);
                    bool hasCanon = LocalFileExists(canon);
                    if (IsCloudOnlyFile(canon)) { LogCloudSkip("整理冲突副本", canon); continue; }

                    if (!hasTomb && !hasCanon)
                    {
                        // 既没墓碑也没正名 = 这条笔记只剩这一份副本。
                        // 把它正名（改名成 <id>.json），不能移走 —— 移走等于删掉用户的笔记。
                        try
                        {
                            if (!File.Exists(canon)) File.Move(f, canon);
                            moved++;
                            Log("冲突副本已正名 " + Path.GetFileName(f) + " → " + id + ".json");
                        }
                        catch (Exception ex) { Log("冲突副本正名失败 " + Path.GetFileName(f) + " " + ex.Message); }
                        continue;
                    }

                    bool redundant = false;
                    bool promote = false;
                    string why = hasTomb ? "（已删笔记的孤儿）" : "（正名更新，旧版留档）";

                    if (hasTomb) redundant = true;                  // 已删笔记的孤儿
                    else if (hasCanon)
                    {
                        var a = TryReadNote(f);       // 副本
                        var b = TryReadNote(canon);   // 正名
                        if (a == null || b == null)
                        {
                            // 有一份读不出来（正在同步 / 半写状态），这轮别动，下次再来
                            Log("冲突副本暂不可读，跳过 " + Path.GetFileName(f));
                            continue;
                        }
                        if (a.UpdatedAt == b.UpdatedAt && Signature(a) == Signature(b))
                        {
                            redundant = true;                         // 内容完全一致 = 纯冗余
                            why = "（与正名完全一致）";
                        }
                        else if (a.UpdatedAt > b.UpdatedAt)
                            promote = true;                           // 副本更新 → 归一：副本顶成正名
                        else
                            redundant = true;                         // 正名更新 → 副本留档
                    }

                    if (promote)
                    {
                        // v2845：旧正名先整份复制进 _conflicts\ 并校验，再用副本覆盖正名。
                        // 顺序不能反 —— 先动正名再失败，就等于把用户最新的那份弄丢了。
                        try
                        {
                            Directory.CreateDirectory(keepDir);
                            string keepPath = Path.Combine(keepDir,
                                id + "-superseded-" + DateTime.Now.ToString("yyyyMMdd-HHmmss") + "-" + ReadMachineTag(f) + ".json");
                            File.Copy(canon, keepPath, true);
                            if (!File.Exists(keepPath) || new FileInfo(keepPath).Length == 0)
                            {
                                Log("冲突副本归一放弃（旧版留档失败） " + Path.GetFileName(f));
                                continue;
                            }
                            File.Copy(f, canon, true);
                            File.Delete(f);
                            _seen.Remove(canon);       // 正名内容换了，强制下一轮重读
                            _seen.Remove(f);
                            moved++;
                            Log("冲突副本更新，已顶成正名并留档旧版 " + Path.GetFileName(f) + " → " + Path.GetFileName(keepPath));
                        }
                        catch (Exception ex) { Log("冲突副本归一失败 " + Path.GetFileName(f) + " " + ex.Message); }
                        continue;
                    }

                    if (!redundant) continue;
                    try
                    {
                        Directory.CreateDirectory(keepDir);
                        string dest = Path.Combine(keepDir, Path.GetFileName(f));
                        if (File.Exists(dest)) dest = Path.Combine(keepDir, Path.GetFileNameWithoutExtension(f) + "-" + DateTime.Now.ToString("HHmmss") + ".json");
                        File.Move(f, dest);
                        _seen.Remove(f);
                        moved++;
                        Log("冲突副本移出 notes\\ " + Path.GetFileName(f) + why);
                    }
                    catch (Exception ex) { Log("冲突副本移出失败 " + Path.GetFileName(f) + " " + ex.Message); }
                }
            }
            catch (Exception ex) { Log("SweepConflictCopies 失败 " + ex.Message); }
            return moved;
        }

        /// <summary>副本文件名里 &lt;id&gt;- 后面那截（机器名 / 序号），只用来给留档文件起个能对照的名字。</summary>
        private static string ReadMachineTag(string path)
        {
            try
            {
                string name = Path.GetFileNameWithoutExtension(path);
                if (name == null || name.Length <= 33) return "copy";
                string tag = name.Substring(33);
                if (tag.Length > 24) tag = tag.Substring(0, 24);
                var sb = new StringBuilder(tag.Length);
                foreach (char c in tag)
                    sb.Append(char.IsLetterOrDigit(c) || c == '-' || c == '_' ? c : '_');
                return sb.Length == 0 ? "copy" : sb.ToString();
            }
            catch { return "copy"; }
        }

        private void WriteNoteFile(Note n)
        {
            NoteLinks.Normalize(n);   // 写盘前把 link 镜像 = links[0]，旧版也能看到第一张卡
            WriteAtomic(NotePath(n.Id), NoteSer, n);
            _seen[NotePath(n.Id)] = LastWriteUtc(NotePath(n.Id));
            _written[n.Id] = Signature(n);
        }

        /// <summary>
        /// 删掉某条笔记的文件。v2844 起连**同步冲突副本**一起删。
        ///
        /// 旧实现只 File.Delete(<id>.json)，OneDrive 生成的 <id>-&lt;机器名&gt;.json
        /// 会永远留在 notes\ 里：启动时被读回内存（内存里 id 相同取 updated 新的），
        /// 但 DeleteNoteFile 又永远找不到它 → 每次启动都要重新走一遍合并/迁移。
        /// 本机实测就是这样留下 11 个已删笔记的孤儿副本。
        /// </summary>
        private void DeleteNoteFile(string id)
        {
            var p = NotePath(id);
            if (IsCloudOnlyFile(p))
            {
                LogCloudSkip("删除", p);
                _seen.Remove(p);
            }
            else
            {
                try { if (File.Exists(p)) File.Delete(p); } catch { }
                _seen.Remove(p);
            }
            // 同 id 的副本一起清（只匹配 <id>-*.json，不会碰到别的笔记）
            try
            {
                foreach (string f in SafeFiles(NotesDir, id + "-*.json"))
                {
                    if (IdFromFileName(f) == null) continue;
                    if (!string.Equals(IdFromFileName(f), id, StringComparison.OrdinalIgnoreCase)) continue;
                    if (IsCloudOnlyFile(f)) { LogCloudSkip("删除", f); _seen.Remove(f); continue; }
                    try { File.Delete(f); } catch { }
                    _seen.Remove(f);
                }
            }
            catch { }
            _written.Remove(id);
        }

        private void WriteTombstoneFile(string id, long at)
        {
            var t = new Tombstone { Id = id, At = at };
            WriteAtomic(TombstonePath(id), TombSer, t);
        }

        private static List<Tombstone> ReadTombstoneFiles(string dir)
        {
            var list = new List<Tombstone>();
            try
            {
                if (!Directory.Exists(dir)) return list;
                foreach (var f in Directory.GetFiles(dir, "*.json"))
                {
                    try
                    {
                        if (IsCloudOnlyFile(f)) { LogCloudSkip("读取墓碑", f); continue; }
                        using (var fs = File.OpenRead(f)) { var t = (Tombstone)TombSer.ReadObject(fs); if (t != null && !string.IsNullOrEmpty(t.Id)) list.Add(t); }
                    }
                    catch { }
                }
            }
            catch { }
            return list;
        }

        private List<Tombstone> ReadTombstoneFiles() { _tombScans++; return ReadTombstoneFiles(DeletedDir); }

        /// <summary>内存里的墓碑落到笔记列表上：更新时间早于删除时间的条目直接消失。</summary>
        private void ApplyTombstones()
        {
            if (Db.Deleted == null || Db.Deleted.Count == 0) return;
            var tomb = new Dictionary<string, long>(StringComparer.OrdinalIgnoreCase);
            foreach (var t in Db.Deleted)
            {
                if (t == null || string.IsNullOrEmpty(t.Id)) continue;
                long old;
                if (!tomb.TryGetValue(t.Id, out old) || t.At > old) tomb[t.Id] = t.At;
            }
            for (int i = Db.Notes.Count - 1; i >= 0; i--)
            {
                var n = Db.Notes[i];
                long at;
                if (n != null && tomb.TryGetValue(n.Id, out at) && at >= n.UpdatedAt)
                {
                    Db.Notes.RemoveAt(i);
                    DeleteNoteFile(n.Id);
                }
            }
        }

        private bool IsDeleted(string id, long updatedAt)
        {
            if (Db.Deleted == null) return false;
            foreach (var t in Db.Deleted)
                if (t != null && string.Equals(t.Id, id, StringComparison.OrdinalIgnoreCase) && t.At >= updatedAt) return true;
            return false;
        }

        private void MarkDeleted(string id, long at)
        {
            if (string.IsNullOrEmpty(id)) return;
            if (Db.Deleted == null) Db.Deleted = new List<Tombstone>();
            bool found = false;
            foreach (var t in Db.Deleted)
                if (t != null && string.Equals(t.Id, id, StringComparison.OrdinalIgnoreCase)) { t.At = Math.Max(t.At, at); found = true; break; }
            if (!found) Db.Deleted.Add(new Tombstone { Id = id, At = at });
            // v2853.4：自己刚写的墓碑已经在内存里（上一行），把指纹对齐到写完后的磁盘状态，
            // 免得下一次 Save 因为「指纹变了」又全量重读一遍。
            try { WriteTombstoneFile(id, at); _tombStamp = StampOfDir(DeletedDir); } catch { }
        }

        /// <summary>
        /// 墓碑保留 180 天。原来的 30 天建立在「所有机器都会在 30 天内同步」这个假设上，
        /// 但双机 + OneDrive 时，一台超过 30 天没开机，旧笔记文件随后同步回来、墓碑已经没了，
        /// 已删除的内容就会复活。墓碑每条不到 100 字节，留久一点比丢删除状态便宜。
        /// </summary>
        private void PruneTombstones()
        {
            try
            {
                if (Db.Deleted == null) { Db.Deleted = new List<Tombstone>(); return; }
                long cutoff = Note.NowMs() - 180L * 24 * 3600 * 1000;
                Db.Deleted.RemoveAll(t => t == null || t.At < cutoff);
                if (!Directory.Exists(DeletedDir)) return;
                int filesDeleted = 0;
                foreach (var f in Directory.GetFiles(DeletedDir, "*.json"))
                {
                    try { if (File.GetLastWriteTimeUtc(f) < DateTime.UtcNow.AddDays(-180)) { File.Delete(f); filesDeleted++; } } catch { }
                }
                // v2853.4：删过过期墓碑，目录指纹跟着变 —— 对齐一下，免得下一次 Save 白重读一遍
                if (filesDeleted > 0) _tombStamp = StampOfDir(DeletedDir);
            }
            catch { }
        }

        private static string Signature(Note n)
        {
            if (n == null) return "";
            var sb = new StringBuilder(64);
            sb.Append(n.UpdatedAt).Append('|').Append(n.Status).Append('|').Append(n.Sort).Append('|')
              .Append(n.Pinned ? 1 : 0).Append('|').Append(n.Color ?? "").Append('|')
              .Append(n.Attachments == null ? 0 : n.Attachments.Count).Append('|')
              .Append(n.Text == null ? "" : n.Text).Append('|').Append(n.DisplayText ?? "")
              // 链接块的 url/title/author 也是笔记内容；不算进来，
              // 后台补标题时 Save() 会误判“没变化”，界面看着好了、磁盘上还是旧空值。
              .Append("|L").Append(NoteLinks.Get(n).Count);
            foreach (var lk in NoteLinks.Get(n))
              sb.Append('|').Append(lk.Url ?? "").Append('\u0001').Append(lk.Title ?? "").Append('\u0001').Append(lk.Author ?? "");
            return sb.ToString();
        }

        private static List<string> SafeFiles(string dir, string pattern)
        {
            try { return Directory.Exists(dir) ? new List<string>(Directory.GetFiles(dir, pattern)) : new List<string>(); }
            catch { return new List<string>(); }
        }

        // —— v2851.10：OneDrive 云端占位文件的硬保护 ——
        // 本机 2026-12-08 12:33 卡死，dump 的 UI 线程停在 CreateFileW，
        // 路径是 notes\1ef58576d38f4a77aecf54105ec70049.json —— 一条 12:33:07 已删的笔记。
        // PullFromDiskCore 仍然先 File.OpenRead 再判断墓碑，OneDrive 没落地的文件把主线程挂死。
        // 这里只认真正会触发回源的三个标志；普通 pinned + reparse 的本地笔记不跳过
        // （本机 114 条笔记属性都是 0x80420，不能把 0x400 当成云端）。
        private const int FileAttributeRecallOnOpen = 0x00040000;
        private const int FileAttributeRecallOnDataAccess = 0x00400000;
        private const int FileAttributeOffline = 0x00001000;

        private static bool IsCloudOnlyFile(string path)
        {
            try
            {
                if (string.IsNullOrEmpty(path)) return false;
                int attr = (int)File.GetAttributes(path);
                return (attr & (FileAttributeRecallOnOpen | FileAttributeRecallOnDataAccess | FileAttributeOffline)) != 0;
            }
            catch { return false; }
        }

        /// <summary>
        /// 取走「本次读取/合并碰到过云端占位文件」的标记（读后清零）。
        /// 占位文件被跳过时 mtime 不会更新、目录指纹也不会变，必须由调用方在它落地后补一次合并，
        /// 否则内存里会一直留着旧内容（2026-12-14：另一台把笔记改成已完成，桌面端一直显示未完成）。
        /// </summary>
        public bool TakeCloudSkipPending()
        {
            bool v = _cloudSkipPending;
            _cloudSkipPending = false;
            return v;
        }

        /// <summary>只把本地已有实体当文件；云端占位不碰，避免 CreateFileW 回源卡住 UI。</summary>
        private static bool LocalFileExists(string path)
        {
            if (IsCloudOnlyFile(path)) return false;
            try { return File.Exists(path); } catch { return false; }
        }

        private static void LogCloudSkip(string action, string path)
        {
            LogSkipOnce(action, path, "跳过" + action + "云端占位文件（不阻塞 UI）");
        }

        private static void LogSkipOnce(string action, string path, string message)
        {
            try
            {
                string key = action + "|" + path;
                bool log;
                lock (_cloudSkipLogged) log = _cloudSkipLogged.Add(key);
                if (log) Log(message + " " + Path.GetFileName(path));
            }
            catch { }
        }

        private static DateTime LastWriteUtc(string path)
        {
            try
            {
                if (IsCloudOnlyFile(path)) return DateTime.MinValue;
                return File.Exists(path) ? File.GetLastWriteTimeUtc(path) : DateTime.MinValue;
            }
            catch { return DateTime.MinValue; }
        }

        /// <summary>启动时留一份快照（单文件、旧格式，方便人工回滚），只留最近 7 份。</summary>
        private void TryBackupOnStart()
        {
            try
            {
                if (Db == null || Db.Notes == null || Db.Notes.Count == 0) return;
                var snap = new Database { Rev = Db.Rev, Notes = Db.Notes, Deleted = Db.Deleted };
                string name = "notes-" + DateTime.Now.ToString("yyyyMMdd-HHmmss") + ".json";
                WriteAtomic(Path.Combine(BackupDir, name), DbSer, snap);
                var old = new DirectoryInfo(BackupDir).GetFiles("notes-*.json")
                    .OrderByDescending(f => f.CreationTimeUtc).Skip(7).ToList();
                foreach (var f in old) { try { f.Delete(); } catch { } }
            }
            catch { }
        }

        private static T LoadJson<T>(string path, DataContractJsonSerializer ser) where T : class
        {
            if (IsCloudOnlyFile(path))
            {
                LogCloudSkip("读取", path);
                return null;
            }
            if (!File.Exists(path)) return null;
            try
            {
                using (var fs = File.OpenRead(path)) return (T)ser.ReadObject(fs);
            }
            catch
            {
                // 坏档：改名留证，不静默丢数据
                try { File.Move(path, path + ".corrupt-" + DateTime.Now.ToString("yyyyMMddHHmmss")); } catch { }
                return null;
            }
        }

        /// <summary>写盘失败时的回调（Bridge 挂上去弹提示）。</summary>
        public static Action<string> ErrorSink { get; set; }

        /// <summary>保存成功返回 true；false 表示有条目没写进磁盘（下一次 Save 会自动重试）。</summary>
        public bool Save()
        {
            return Save(false);
        }

        /// <summary>
        /// skipMerge=true 时不先做磁盘合并 —— 只有「删除类」操作才这么用：
        /// 合并会把「内存里已经删掉、但磁盘上还在」的条目按 id 加回来，删除等于白删。
        /// </summary>
        public bool Save(bool skipMerge)
        {
            // v2810 起 Save 只写「内容变了的那几条」，不再整份重写 notes.json。
            // 写前仍先收一眼磁盘（另一台刚改过的条目），避免把对方的新内容覆盖掉。
            if (!skipMerge && !_saving)
            {
                _saving = true;
                // 回读失败不能静默：说明磁盘上有读不动的文件，继续用内存数据写盘有可能把对方的改动盖掉。
                // 这里不阻断保存（否则一个坏文件就让整次保存失败），但必须在日志里留痕。
                // v2853.4：墓碑只在 deleted\ 指纹变了（另一台删过东西）时才重读；没变就沿用内存里的
                // Db.Deleted 做「已删不复活」判断 —— 判据和每秒探针同一套指纹，不留一致性空窗。
                bool tombChanged = true;
                try { tombChanged = TombstonesChanged(); } catch { }
                try { PullFromDiskCore(false, false, tombChanged); }
                catch (Exception ex) { try { Log("保存前回读失败（仍按内存数据写盘）：" + ex.Message); } catch { } }
                finally { _saving = false; }
            }
            return WriteChanged() == 0;
        }

        /// <summary>
        /// 只为内容有变化的笔记写文件；没变的文件一个都不碰（减少与 OneDrive 同步撞车）。
        /// 返回失败条数。失败的那几条不更新 _written，下次 Save 会自动重试；
        /// 同时通过 ErrorSink 让界面知道「这次没存上」，不再假装成功。
        /// </summary>
        private int WriteChanged()
        {
            int failed = 0;
            string first = null;
            foreach (var n in Db.Notes.ToList())
            {
                if (n == null || string.IsNullOrEmpty(n.Id)) continue;
                string sig = Signature(n);
                string old;
                string target = NotePath(n.Id);
                if (_written.TryGetValue(n.Id, out old) && old == sig && LocalFileExists(target)) continue;
                if (IsCloudOnlyFile(target))
                {
                    LogCloudSkip("写入", target);
                    failed++;
                    if (first == null) first = "OneDrive 云端占位尚未落地";
                    continue;
                }
                try { WriteNoteFile(n); }
                catch (Exception ex)
                {
                    failed++;
                    if (first == null) first = ex.Message;
                    try { Log("写盘失败 " + n.Id + "：" + ex.Message); } catch { }
                }
            }
            if (failed > 0)
            {
                var sink = ErrorSink;
                if (sink != null)
                {
                    try { sink("保存失败：" + failed + " 条没写进磁盘（" + first + "），下次操作会自动重试"); }
                    catch { }
                }
            }
            _loadedWriteUtc = DateTime.UtcNow;
            return failed;
        }

        /// <summary>
        /// 删掉「既没有文字、也没有附件」的笔记。回收站（status=2）里的不动。
        /// 只改内存，返回删了几条；要不要落盘由调用方决定。
        /// 这个清理以前只在「编辑清空 / 删掉最后一个附件」时跑，所以 add、切完成、置顶
        /// 这几条路径能留下永久空卡片（用户 2026-11-09 发现置顶区有一条空的）。
        /// </summary>
        public int PruneEmptyNotes()
        {
            int removed = 0;
            try
            {
                for (int i = Db.Notes.Count - 1; i >= 0; i--)
                {
                    var n = Db.Notes[i];
                    if (n == null) { Db.Notes.RemoveAt(i); removed++; continue; }
                    if (n.Status == 2) continue;                                  // 回收站保留
                    if (NoteLinks.HasAny(n)) continue;                            // 只有链接（一张或多张）也算有内容
                    if (!string.IsNullOrWhiteSpace(n.Text)) continue;              // 有文字
                    if (n.Attachments != null && n.Attachments.Count > 0) continue; // 有附件
                    MarkDeleted(n.Id, Math.Max(Note.NowMs(), n.UpdatedAt));   // 空卡片也别让它从别的机器"复活"
                    DeleteNoteFile(n.Id);
                    Db.Notes.RemoveAt(i);
                    removed++;
                }
            }
            catch { }
            return removed;
        }

        /// <summary>先清空笔记再落盘：删掉了就跳过合并（否则会被磁盘份合并回来）。</summary>
        public bool SaveAfterPrune()
        {
            int n = PruneEmptyNotes();
            return Save(n > 0);
        }

        /// <summary>
        /// 把磁盘上「新出现 / 被改过」的笔记文件并进内存（同 id 取 UpdatedAt 新的），
        /// 并按 deleted\ 里的墓碑删掉本机还留着的条目。返回是否有变化。
        /// v2810 起逐文件比对 mtime，只有变过的那几条才读盘。
        /// </summary>
        public bool MergeFromDisk(bool force = false)
        {
            return PullFromDiskCore(false, force);
        }

        private bool PullFromDiskCore(bool writeBack, bool force = false, bool includeTombstones = true)
        {
            bool changed = false;
            try
            {
                // 1) 墓碑：另一台永久删除的，本机也要消失（这是旧版做不到的）。
                //    deleted\ 没变时（includeTombstones=false）不重开那几百个墓碑文件，
                //    直接用内存里已应用的墓碑做「已删不复活」的判断。
                // v2853.4：要重读时指纹在「读之前」取，读完记成新的对齐基准；读期间又落地的改动
                // 会让下次比对不一致 → 下次再读一遍，不会漏。
                string tombStampBeforeRead = includeTombstones ? StampOfDir(DeletedDir) : null;
                var diskTomb = includeTombstones ? ReadTombstoneFiles() : new List<Tombstone>();
                if (includeTombstones && !string.Equals(tombStampBeforeRead, "err", StringComparison.Ordinal))
                    _tombStamp = tombStampBeforeRead;
                var tombIds = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
                if (!includeTombstones && Db.Deleted != null)
                    foreach (var t in Db.Deleted)
                        if (t != null && !string.IsNullOrEmpty(t.Id)) tombIds.Add(t.Id);
                foreach (var t in diskTomb)
                    if (t != null && !string.IsNullOrEmpty(t.Id)) tombIds.Add(t.Id);
                if (diskTomb.Count > 0)
                {
                    if (Db.Deleted == null) Db.Deleted = new List<Tombstone>();
                    foreach (var t in diskTomb)
                    {
                        bool known = false;
                        foreach (var m in Db.Deleted)
                            if (m != null && string.Equals(m.Id, t.Id, StringComparison.OrdinalIgnoreCase))
                            { m.At = Math.Max(m.At, t.At); known = true; break; }
                        if (!known) Db.Deleted.Add(new Tombstone { Id = t.Id, At = t.At });

                        for (int i = Db.Notes.Count - 1; i >= 0; i--)
                        {
                            var n = Db.Notes[i];
                            if (n != null && string.Equals(n.Id, t.Id, StringComparison.OrdinalIgnoreCase) && t.At >= n.UpdatedAt)
                            {
                                Db.Notes.RemoveAt(i);
                                _written.Remove(n.Id);
                                try { DeleteNoteFile(n.Id); } catch { }   // 墓碑到了，本机的笔记文件也一起删掉，别留孤儿
                                changed = true;
                            }
                        }
                    }
                }

                // 2) 笔记文件：只读 mtime 变过的
                foreach (var f in SafeFiles(NotesDir, "*.json"))
                {
                    string fid = IdFromFileName(f);
                    if (fid != null && tombIds.Contains(fid))
                    {
                        LogSkipOnce("读取已删笔记", f, "跳过读取已删笔记文件（墓碑已存在，不打开 OneDrive 文件）");
                        continue;
                    }
                    DateTime mtime = LastWriteUtc(f);
                    DateTime prev;
                    if (_seen.TryGetValue(f, out prev) && mtime <= prev && !force) continue;
                    var dn = TryReadNote(f);
                    if (dn == null) continue;
                    if (tombIds.Contains(dn.Id)) continue;      // 已删的不复活
                    _seen[f] = mtime;
                    if (IsDeleted(dn.Id, dn.UpdatedAt)) continue;      // 已删的不复活

                    Note mine = null;
                    for (int i = 0; i < Db.Notes.Count; i++)
                        if (string.Equals(Db.Notes[i].Id, dn.Id, StringComparison.OrdinalIgnoreCase)) { mine = Db.Notes[i]; break; }

                    // v2845：采用磁盘上的版本时，把 _written 记成「与磁盘一致」，绝不再写一遍。
                    // 旧代码在这里置 ""，于是 PullFromDisk() 末尾的 WriteChanged() 会把刚读到的那份
                    // 原样重写一次（内容和 updated 都没变，只是 mtime 变了）。两台同时开着时就成了
                    // 「A 读→写→同步→B 读→写→同步」的写放大：OneDrive 看到两边都在改同一个文件，
                    // 只能生成 <id>-<机器名>.json 冲突副本，用户看到的就是「两端数据不一样」。
                    if (mine == null) { Db.Notes.Add(dn); _written[dn.Id] = Signature(dn); changed = true; }
                    else if (dn.UpdatedAt > mine.UpdatedAt)
                    {
                        int idx = Db.Notes.IndexOf(mine);
                        Db.Notes[idx] = dn;
                        _written[dn.Id] = Signature(dn);
                        changed = true;
                    }
                    else if (dn.UpdatedAt == mine.UpdatedAt && IsCanonicalNoteFile(f, dn.Id))
                    {
                        // v2844：时间戳相同（OneDrive 把正名和副本一起同步下来的典型情况）时，
                        // 正名文件有资格覆盖内存里的那份，副本没有 —— 否则结果取决于枚举顺序。
                        int idx = Db.Notes.IndexOf(mine);
                        Db.Notes[idx] = dn;
                        _written[dn.Id] = Signature(dn);
                        changed = true;
                    }
                }

                // 3) 优先级名称：另一台改了名字，OneDrive 落到本地后 mtime 会变，这里跟上
                try
                {
                    if (File.Exists(LabelsPath))
                    {
                        DateTime lm = LastWriteUtc(LabelsPath);
                        if (lm > _labelsMtime)
                        {
                            var oldOrder = LabelOrder;
                            var nl = LoadLabels();      // 读的同时把 _labelsMtime / LabelOrder 更新掉
                            bool lch = nl != null && !SameLabelList(nl, Labels);
                            bool och = !SameIntList(LabelOrder, oldOrder);
                            if (lch) Labels = nl;
                            if (lch || och) changed = true;
                        }
                    }
                }
                catch { }
            }
            catch { return changed; }

            if (changed && writeBack) WriteChanged();
            return changed;
        }

        /// <summary>外面（窗口激活 / 文件监听）用：磁盘有新东西就并进内存并落盘，返回是否有变化。</summary>
        public bool PullFromDisk(bool includeTombstones = true)
        {
            bool changed;
            // v2845：运行期也清冲突副本。以前只在 Store 构造时扫一次，运行中同步下来的
            // <id>-<机器名>.json 要等到下次启动才处理 —— 中间这段时间两份同 id 并存。
            // 归一出来的新版会被紧随其后的 PullFromDiskCore 在同一轮里读进内存。
            try { SweepConflictCopies(); } catch { }
            try { changed = PullFromDiskCore(true, false, includeTombstones); } catch { return false; }
            return changed;
        }

        /// <summary>
        /// 只读文件系统的轻量指纹：文件数 + 全部文件名和 mtime 的顺序无关摘要，不解 JSON、不碰内存状态。
        /// 专供后台线程每秒调一次 —— 以前这一步（连同几百个墓碑全量反序列化）跑在 UI 线程上，
        /// 实测每 1.2 秒把界面冻 200~250ms，拖窗口正好撞上就掉队。
        /// 旧版只取「最新 mtime」：远端写入的时间戳如果比本机最新文件还旧（OneDrive 保留服务端修改时间），
        /// 指纹不变 → 这次合并永远不触发。改成顺序无关摘要后，任何文件的 mtime 变化都能看出来。
        /// </summary>
        public string ProbeDiskStamp()
        {
            return StampOfDir(NotesDir) + "|" + StampOfDir(DeletedDir);
        }

        private static string StampOfDir(string dir)
        {
            try
            {
                if (!Directory.Exists(dir)) return "0:0";
                var files = Directory.GetFiles(dir, "*.json");
                Array.Sort(files, StringComparer.OrdinalIgnoreCase);
                ulong h = 14695981039346656037UL;      // FNV-1a 64
                for (int i = 0; i < files.Length; i++)
                {
                    string name = Path.GetFileName(files[i]).ToLowerInvariant();
                    for (int k = 0; k < name.Length; k++)
                    {
                        h ^= (ulong)name[k];
                        h *= 1099511628211UL;
                    }
                    h ^= (ulong)File.GetLastWriteTimeUtc(files[i]).Ticks;
                    h *= 1099511628211UL;
                }
                return files.Length + ":" + h.ToString("x16");
            }
            catch { return "err"; }
        }

        /// <summary>
        /// v2853.4：deleted\ 的指纹（StampOfDir，与 ProbeDiskStamp 的 deleted 段同一算法）
        /// 和内存 Db.Deleted 对齐的那次读数不一样 = 有别的机器写了墓碑（或本机刚删过），
        /// Save 前的回读需要重读墓碑文件。指纹读不到（"err"）一律按「变了」处理，不赌。
        /// </summary>
        private bool TombstonesChanged()
        {
            string cur = StampOfDir(DeletedDir);
            if (string.Equals(cur, "err", StringComparison.Ordinal)) return true;
            return !string.Equals(cur, _tombStamp, StringComparison.Ordinal);
        }

        public void SaveSettings()
        {
            WriteAtomic(Path.Combine(Root, "settings.json"), SetSer, Settings);
        }

        // ---------------- 优先级名称（v2813） ----------------

        private List<string> LoadLabels()
        {
            var list = new List<string>();
            for (int i = 0; i < LabelCount; i++) list.Add("");
            _labelsWarned = false;
            if (!File.Exists(LabelsPath))
            {
                // 真的没有这个文件 —— 这是可信的「空」，允许之后写回
                _labelsMtime = DateTime.MinValue;
                _labelsLoaded = true;
                return list;
            }

            // v2828：labels.json 躺在 OneDrive 目录里，另一端或 OneDrive 自己随时可能在写它。
            // 以前这里复用 LoadJson —— 它把"读的时候被占用/读到半截"也当成坏档，直接改名成 .corrupt，
            // 等于一次偶发占用就把用户起的名字从界面上抹掉了（2026-11-10 实际发生过一次）。
            byte[] data = ReadSharedBytes(LabelsPath);
            if (data == null || data.Length == 0)
            {
                if (!_labelsWarned) { Log("labels.json 暂时读不到（可能正被写入），稍后重试"); _labelsWarned = true; }
                _labelsMtime = DateTime.MinValue;   // 下次轮询立刻重试
                _labelsLoaded = false;              // v2830：没读到 ≠ 空，谁都不许拿它去覆盖盘上的文件
                return null;
            }

            LabelFile f = null;
            try { using (var ms = new MemoryStream(data)) f = (LabelFile)LabSer.ReadObject(ms); }
            catch { f = null; }

            if (f == null)
            {
                // 也许是读到半截：等一下再读一次，成了就正常用
                System.Threading.Thread.Sleep(160);
                byte[] again = ReadSharedBytes(LabelsPath);
                if (again != null && again.Length > 0)
                {
                    try { using (var ms = new MemoryStream(again)) f = (LabelFile)LabSer.ReadObject(ms); }
                    catch { f = null; }
                    if (f != null) data = again;
                }
            }

            if (f == null)
            {
                try
                {
                    Directory.CreateDirectory(BackupDir);
                    File.WriteAllBytes(Path.Combine(BackupDir, "labels-broken-" + DateTime.Now.ToString("yyyyMMdd-HHmmss") + ".json"), data);
                }
                catch { }
                Log("labels.json 解析失败，已复制一份到 backup/ 留证（原名不动），本次先不改内存里的名字");
                _labelsMtime = DateTime.MinValue;
                _labelsLoaded = false;
                return null;
            }

            // 只有真的解析成功，才动内存（Labels / LabelOrder / mtime）
            if (f.Labels != null)
                for (int i = 0; i < LabelCount && i < f.Labels.Count; i++)
                    list[i] = ClipLabel(f.Labels[i]);
            if (f.Order != null && f.Order.Count > 0) LabelOrder = NormalizeOrder(f.Order);
            _labelsMtime = LastWriteUtc(LabelsPath);
            _labelsLoaded = true;
            return list;
        }

        /// <summary>共享读：允许别人同时持有写句柄；失败就短退避重试几次，最后还是不行返回 null。</summary>
        private static byte[] ReadSharedBytes(string path)
        {
            if (IsCloudOnlyFile(path))
            {
                LogCloudSkip("读取", path);
                return null;
            }
            for (int attempt = 0; attempt < 5; attempt++)
            {
                try
                {
                    using (var fs = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete))
                    using (var ms = new MemoryStream())
                    {
                        fs.CopyTo(ms);
                        return ms.ToArray();
                    }
                }
                catch (IOException) { System.Threading.Thread.Sleep(80 + attempt * 60); }
                catch (UnauthorizedAccessException) { System.Threading.Thread.Sleep(80 + attempt * 60); }
            }
            return null;
        }

        // ---------------- chip 顺序（v2816） ----------------

        private static List<int> DefaultOrder()
        {
            var list = new List<int>();
            for (int i = 0; i < LabelCount; i++) list.Add(i);
            return list;
        }

        /// <summary>把外面传来的顺序理成 0..LabelCount-1 的一个完整排列：丢掉越界/重复的，缺的按原序补到后面。</summary>
        public static List<int> NormalizeOrder(IEnumerable<int> src)
        {
            var seen = new bool[LabelCount];
            var list = new List<int>();
            if (src != null)
                foreach (int v in src)
                {
                    if (v < 0 || v >= LabelCount || seen[v]) continue;
                    seen[v] = true;
                    list.Add(v);
                }
            for (int i = 0; i < LabelCount; i++) if (!seen[i]) list.Add(i);
            return list;
        }

        /// <summary>筛选条 chip 拖完的新顺序。返回是否真的有变化。</summary>
        public bool SetLabelOrder(List<int> order)
        {
            var v = NormalizeOrder(order);
            if (SameIntList(v, LabelOrder)) return false;
            if (!EnsureLabelsLoaded()) return false;          // 读不到就别改，免得把名字一起写空
            LabelOrder = v;
            SaveLabels();
            return true;
        }

        /// <summary>名字最多 5 个字（用户定的口径）；去首尾空白，换行/制表压成空格。</summary>
        public static string ClipLabel(string s)
        {
            if (string.IsNullOrEmpty(s)) return "";
            var t = s.Replace("\r", " ").Replace("\n", " ").Replace("\t", " ").Trim();
            if (t.Length > 5)
            {
                int cut = 5;
                if (char.IsHighSurrogate(t[cut - 1])) cut--;    // 别把代理对劈成半个字
                t = t.Substring(0, cut);
            }
            return t;
        }

        /// <summary>设置某个优先级的名字。返回是否真的有变化（没变就不用回推前端）。</summary>
        public bool SetLabel(int index, string name)
        {
            if (index < 0 || index >= LabelCount) return false;
            if (!EnsureLabelsLoaded()) return false;          // v2830：没读到就不写，绝不拿空表覆盖用户的名字
            if (Labels == null) return false;
            var v = ClipLabel(name);
            if (string.Equals(Labels[index], v, StringComparison.Ordinal)) return false;
            Labels[index] = v;
            SaveLabels();
            return true;
        }

        /// <summary>内存里的名字是不是可信的一份。不可信就先再读一次盘。</summary>
        private bool EnsureLabelsLoaded()
        {
            if (_labelsLoaded && Labels != null) return true;
            var ll = LoadLabels();
            if (ll == null) return false;
            Labels = ll;
            return true;
        }

        public void SaveLabels()
        {
            if (Labels == null) return;
            if (!_labelsLoaded) { Log("labels.json 还没读到可信内容，这次改名暂不落盘"); return; }
            // 写之前先把旧文件复制一份留档（几十字节，出事能捞回来）
            try
            {
                if (File.Exists(LabelsPath) && new FileInfo(LabelsPath).Length > 0)
                {
                    Directory.CreateDirectory(BackupDir);
                    File.Copy(LabelsPath, Path.Combine(BackupDir, "labels-" + DateTime.Now.ToString("yyyyMMdd-HHmmss") + ".json"), true);
                }
            }
            catch { }
            var f = new LabelFile { Version = 1, Labels = new List<string>(Labels), Order = new List<int>(LabelOrder) };
            WriteAtomic(LabelsPath, LabSer, f);
            try { _labelsMtime = File.Exists(LabelsPath) ? LastWriteUtc(LabelsPath) : DateTime.MinValue; } catch { }
        }

        private static bool SameIntList(List<int> a, List<int> b)
        {
            if (a == null || b == null) return a == b;
            if (a.Count != b.Count) return false;
            for (int i = 0; i < a.Count; i++)
                if (a[i] != b[i]) return false;
            return true;
        }

        private static bool SameLabelList(List<string> a, List<string> b)
        {
            if (a == null || b == null) return a == b;
            if (a.Count != b.Count) return false;
            for (int i = 0; i < a.Count; i++)
                if (!string.Equals(a[i], b[i], StringComparison.Ordinal)) return false;
            return true;
        }

        private static void WriteAtomic(string path, DataContractJsonSerializer ser, object obj)
        {
            if (IsCloudOnlyFile(path))
            {
                LogCloudSkip("写入", path);
                throw new IOException("目标文件是 OneDrive 云端占位，暂不写入：" + Path.GetFileName(path));
            }
            byte[] bytes;
            using (var ms = new MemoryStream())
            {
                ser.WriteObject(ms, obj);
                bytes = ms.ToArray();
            }
            string tmp = path + ".tmp";
            // 先写进临时文件并刷到磁盘，再原子替换：断电时要么是旧档，要么是新档，不会是空文件。
            using (var fs = new FileStream(tmp, FileMode.Create, FileAccess.Write, FileShare.None))
            {
                fs.Write(bytes, 0, bytes.Length);
                fs.Flush(true);
            }
            if (!File.Exists(path)) { File.Move(tmp, path); return; }

            // 关键：绝不先删旧档。Replace 失败就退回「留底 + 改名」，任何一步失败都保住旧档。
            try { File.Replace(tmp, path, null, true); return; }
            catch { }

            string bak = path + ".bak";
            try
            {
                File.Copy(path, bak, true);
                File.Move(tmp, path);
                try { File.Delete(bak); } catch { }
            }
            catch (Exception ex)
            {
                try { if (File.Exists(tmp)) File.Move(tmp, path + ".failed-" + DateTime.Now.ToString("yyyyMMddHHmmss")); }
                catch { }
                throw new IOException("原子写入失败：" + Path.GetFileName(path), ex);
            }
        }

        /// <summary>每次启动备份一份（单文件、旧格式，方便人工回滚），只留最近 7 份。</summary>
        public void BackupOnStart()
        {
            TryBackupOnStart();
        }

        // ---------------- 笔记操作 ----------------

        public IEnumerable<Note> ActiveNotes
        {
            get
            {
                return Db.Notes.Where(n => n.Status != 2)
                    .OrderBy(n => n.Status)              // 待办在前，已完成沉底
                    .ThenByDescending(n => n.SortKey)
                    .ThenByDescending(n => n.CreatedAt);
            }
        }

        public IEnumerable<Note> TrashNotes
        {
            get { return Db.Notes.Where(n => n.Status == 2).OrderByDescending(n => n.UpdatedAt); }
        }

        public Note AddNote(string text, string color)
        {
            var n = new Note { Text = text ?? "", Color = color ?? "" };
            Db.Notes.Add(n);
            Save();
            return n;
        }

        /// <summary>只更新时间戳、不落盘。批量操作（如导入聊天记录）用它，循环外统一保存一次。</summary>
        public void TouchQuiet(Note n)
        {
            n.UpdatedAt = Note.NowMs();
        }

        public void Touch(Note n)
        {
            TouchQuiet(n);
            Save();
        }

        /// <summary>
        /// 添加附件。默认 **只引用原路径，不复制**。
        ///
        /// 之前的做法是每个附件都 File.Copy 进 blobs/，用户拖 10 个视频就凭空多出几 GB 副本，
        /// 而且删笔记时还容易和原文件搞混。用户明确说过"这不是我要的设计"。
        ///
        /// 现在：只存路径引用（Linked=true）。真正需要实体文件的场景只有一个 —— 拖出到
        /// 外部程序；那时直接把原路径交给系统拖放即可，依然不需要副本。
        /// 如果原文件被移动/删除，界面上会标为失效，而不是留一堆僵尸副本。
        /// </summary>
        public Attachment AddAttachment(Note n, string sourcePath, bool copyIntoLibrary = false, bool save = true)
        {
            string storedPath = sourcePath;
            string origName = Path.GetFileName(sourcePath);

            if (copyIntoLibrary)
            {
                // 仅用于确实需要纳管的场景（如剪贴板粘贴的临时图），默认不走这里
                string dir = Path.Combine(BlobDir, n.Id);
                Directory.CreateDirectory(dir);
                string target = Path.Combine(dir, origName);
                int i = 1;
                while (File.Exists(target))
                {
                    string baseName = Path.GetFileNameWithoutExtension(origName);
                    string ext = Path.GetExtension(origName);
                    target = Path.Combine(dir, baseName + " (" + (++i) + ")" + ext);
                }
                File.Copy(sourcePath, target, false);
                storedPath = target;
                origName = Path.GetFileName(target);
            }

            long size = 0;
            try { size = Directory.Exists(storedPath) ? 0 : new FileInfo(storedPath).Length; } catch { }

            var a = new Attachment
            {
                Id = Guid.NewGuid().ToString("N"),
                Kind = Attachment.KindOf(storedPath),
                OrigName = origName,
                StoredPath = storedPath,
                Size = size,
                Linked = !copyIntoLibrary
            };
            n.Attachments.Add(a);
            TouchQuiet(n);
            if (save) Save();
            return a;
        }

        /// <summary>附件实体移进 Windows 回收站（可从系统回收站恢复）。</summary>
        /// <summary>
        /// 把附件从待办上摘下来 —— 进「附件回收站」（Note.Removed），不删原文件。
        /// 以前删了就是直接消失，只能靠「清理未引用文件」把它当孤儿扫出来；
        /// 现在跟移动端一致：先能恢复，用户点了「彻底删除」才动磁盘。
        /// </summary>
        public void DeleteAttachment(Note n, Attachment a, bool physical = true)
        {
            n.Attachments.Remove(a);
            a.RemovedAt = Note.NowMs();
            if (n.Removed == null) n.Removed = new List<Attachment>();
            n.Removed.Add(a);
            Touch(n);
            if (physical && !a.Linked)
            {
                try
                {
                    if (System.IO.File.Exists(a.StoredPath)) Native.RecycleBin.DeleteToRecycleBin(a.StoredPath);
                }
                catch { }
            }
            DeleteThumbFiles(a);
        }

        /// <summary>回收站里恢复一个附件：挪回 Attachments 末尾，文件一直在，不用搬。</summary>
        public void RestoreAttachment(Note n, Attachment a)
        {
            if (n.Removed == null) return;
            n.Removed.Remove(a);
            a.RemovedAt = 0;
            if (n.Attachments == null) n.Attachments = new List<Attachment>();
            n.Attachments.Add(a);
            Touch(n);
            DeleteThumbFiles(a);   // 缩略图缓存作废，下一帧重新生成
        }

        /// <summary>
        /// 彻底删掉回收站里的附件：这一步才动文件。
        /// 纳管副本进 Windows 回收站（还能从系统那边捞回来）；引用模式绝不碰用户的原始文件。
        /// 注意引用模式下只是从记录里抹掉，这是有意的 —— 不是我们复制进来的东西，不该由我们删。
        /// </summary>
        public void PurgeAttachment(Note n, Attachment a)
        {
            if (n.Removed != null) n.Removed.Remove(a);
            if (!a.Linked)
            {
                try
                {
                    if (System.IO.File.Exists(a.StoredPath)) Native.RecycleBin.DeleteToRecycleBin(a.StoredPath);
                }
                catch { }
            }
            DeleteThumbFiles(a);
            Touch(n);
        }

        public void MoveAttachment(Note n, Attachment a, int newIndex)
        {
            int old = n.Attachments.IndexOf(a);
            if (old < 0 || old == newIndex) return;
            n.Attachments.RemoveAt(old);
            if (newIndex < 0) newIndex = 0;
            if (newIndex > n.Attachments.Count) newIndex = n.Attachments.Count;
            n.Attachments.Insert(newIndex, a);
            Touch(n);
        }

        /// <summary>
        /// 拍一张「所有笔记当前顺序」的快照（顺序＝按 Status 再按 Sort 降序表达）。
        /// 拖动前拍、拖错了拿来还原。只存排序键，不动任何内容字段。
        /// </summary>
        public Dictionary<string, long> SnapshotOrder()
        {
            var d = new Dictionary<string, long>();
            foreach (var n in Db.Notes) d[n.Id] = n.SortKey;
            return d;
        }

        /// <summary>把顺序还原回快照。只回写排序键有变化的条目，然后存盘。</summary>
        public void RestoreOrder(Dictionary<string, long> snap)
        {
            if (snap == null) return;
            bool changed = false;
            foreach (var n in Db.Notes)
            {
                long v;
                if (snap.TryGetValue(n.Id, out v) && n.SortKey != v)
                {
                    n.Sort = v;
                    changed = true;
                }
            }
            if (changed) Save();
        }

        /// <summary>
        /// 按给定 id 顺序重排（拖动排序提交用）。只动排序键 Sort，不碰 CreatedAt/内容。
        /// 用整序提交而不是「移到第几」——增量索引在高度不等的列表里容易算错。
        /// </summary>
        public void ApplyOrder(IList<string> orderedIds)
        {
            if (orderedIds == null || orderedIds.Count == 0) return;

            long top = Note.NowMs() + orderedIds.Count + 10;
            var map = new Dictionary<string, long>();
            for (int i = 0; i < orderedIds.Count; i++) map[orderedIds[i]] = top - i;

            bool changed = false;
            foreach (var n in Db.Notes)
            {
                long v;
                if (map.TryGetValue(n.Id, out v) && n.Sort != v)
                {
                    n.Sort = v;
                    changed = true;
                }
            }
            if (changed) Save();
        }

        public void MoveNoteTo(Note n, int newIndex)
        {
            var list = Db.Notes.OrderBy(x => x.Status)
                               .ThenByDescending(x => x.SortKey)
                               .ThenByDescending(x => x.CreatedAt).ToList();
            int old = list.IndexOf(n);
            if (old < 0) return;
            list.RemoveAt(old);
            if (newIndex < 0) newIndex = 0;
            if (newIndex > list.Count) newIndex = list.Count;
            list.Insert(newIndex, n);

            // 用独立排序键表达顺序：从新到旧逐条递减 1ms（不再改写创建时间）
            long top = Note.NowMs() + list.Count + 10;
            foreach (var item in list) item.Sort = top--;
            Save();
        }

        public void SetStatus(Note n, int status)
        {
            n.Status = status;
            // 完成 / 回收站都不保留置顶标记（用户定：已完成或回收站里不需要置顶）
            if (status != 0) n.Pinned = false;
            Touch(n);
        }

        /// <summary>
        /// 批量改状态：只改字段，不落盘，由调用方最后统一 Save 一次。
        /// 逐条 SetStatus 会走 Touch→Save，100 条就是 100 次全量存盘
        /// （每次还要扫一遍 notes 目录 + 给每条笔记算签名），实测 4 秒级卡顿。
        /// </summary>
        public void SetStatusQuiet(Note n, int status)
        {
            if (n == null) return;
            n.Status = status;
            if (status != 0) n.Pinned = false;
            n.UpdatedAt = Note.NowMs();
        }

        /// <summary>
        /// 批量改优先级：只改字段，不落盘，由调用方最后统一 Save 一次（同 SetStatusQuiet）。
        /// 逐条 Touch 会 N 次全量存盘，100 条实测 4 秒级卡顿。
        /// </summary>
        public void SetColorQuiet(Note n, string color)
        {
            if (n == null) return;
            n.Color = color ?? "";
            n.UpdatedAt = Note.NowMs();
        }

        /// <summary>
        /// 永久删除一条笔记：写墓碑（别的机器同步到之后也会删掉，不会再"复活"）、
        /// 删掉这条自己的笔记文件、回收纳管的附件实体。
        /// </summary>
        public void Purge(Note n)
        {
            if (n == null) return;
            // 还挂着的 + 摘下来没收走的，都要处理：漏了 Removed 就会在 blobs 里留一批孤儿
            var all = new List<Attachment>();
            all.AddRange(n.Attachments ?? new List<Attachment>());
            all.AddRange(n.Removed ?? new List<Attachment>());
            foreach (var a in all)
            {
                if (!a.Linked)
                {
                    try { if (File.Exists(a.StoredPath)) Native.RecycleBin.DeleteToRecycleBin(a.StoredPath); } catch { }
                }
                DeleteThumbFiles(a);
            }
            MarkDeleted(n.Id, Math.Max(Note.NowMs(), n.UpdatedAt));
            DeleteNoteFile(n.Id);
            Db.Notes.Remove(n);
            // blobs\<noteId>\ 整个目录清干净：只删「空目录」是不够的，
            // 上面按附件记录删，换了路径/历史遗留的文件会剩下，越积越多。
            try
            {
                string dir = Path.Combine(BlobDir, n.Id);
                if (Directory.Exists(dir))
                {
                    foreach (var f in Directory.GetFiles(dir))
                    {
                        try { Native.RecycleBin.DeleteToRecycleBin(f); } catch { }
                    }
                    foreach (var d in Directory.GetDirectories(dir))
                    {
                        try { Directory.Delete(d, true); } catch { }
                    }
                    if (Directory.GetFileSystemEntries(dir).Length == 0) Directory.Delete(dir);
                }
            }
            catch { }
        }

        public string ThumbPath(Attachment a)
        {
            return Path.Combine(ThumbDir, a.Id + ".png");
        }

        /// <summary>
        /// 删掉这个附件的全部缩略图缓存。命名随版本换过三次（`&lt;id&gt;.png` → `&lt;id&gt;_v2.png` →
        /// `ico_v3_&lt;id&gt;.png`），只删 `<id>.png` 会让后两种缓存永远留在 thumbs 里。
        /// </summary>
        public void DeleteThumbFiles(Attachment a)
        {
            if (a == null || string.IsNullOrEmpty(a.Id)) return;
            foreach (var name in new[]
            {
                a.Id + ".png",              // 早期
                a.Id + "_v2.png",           // v2680
                "ico_v2_" + a.Id + ".png",  // 旧图标缓存
                "ico_v3_" + a.Id + ".png"   // 现行图标缓存（见 Bridge.IconCachePath）
            })
            {
                try { string p = Path.Combine(ThumbDir, name); if (File.Exists(p)) File.Delete(p); } catch { }
            }
        }

        /// <summary>
        /// 迁移数据目录后，把纳管附件的 StoredPath 改成新根下的同名位置。
        /// 判据必须严格：路径里含 `\blobs\`、且其后第一段就是本条笔记的 Id —— 否则
        /// 用户自己的目录里恰好有 blobs 字样也会被误改。引用模式（Linked）一律不动。
        /// </summary>
        public static void RepathAttachments(Database db, string newRoot)
        {
            if (db == null || db.Notes == null) return;
            string blobNew = Path.Combine(newRoot, "blobs");
            foreach (var n in db.Notes)
            {
                if (n == null || n.Attachments == null) continue;
                foreach (var a in n.Attachments)
                {
                    if (a == null || a.Linked || string.IsNullOrEmpty(a.StoredPath)) continue;
                    int i = a.StoredPath.ToLowerInvariant().IndexOf("\\blobs\\");
                    if (i < 0) continue;
                    string rel = a.StoredPath.Substring(i + 7);
                    int sep = rel.IndexOf('\\');
                    if (sep <= 0) continue;
                    if (!string.Equals(rel.Substring(0, sep), n.Id, StringComparison.OrdinalIgnoreCase)) continue;
                    string cand = Path.Combine(blobNew, rel);
                    if (File.Exists(cand)) a.StoredPath = cand;
                }
            }
        }

        /// <summary>
        /// 按「本条笔记的 blobs 子目录 + 文件名」修掉失效的绝对路径。
        /// 数据目录搬过家、或从另一台机器同步过来的 notes.json，路径都会指向别处；
        /// 不清掉的话缩略图打不开、清空回收站也删不掉实体。
        /// </summary>
        public int RepairAttachmentPaths()
        {
            int fixedCount = 0;
            foreach (var n in Db.Notes)
            {
                if (n == null || n.Attachments == null) continue;
                foreach (var a in n.Attachments)
                {
                    if (a == null || a.Linked || string.IsNullOrEmpty(a.StoredPath)) continue;
                    if (File.Exists(a.StoredPath))
                    {
                        // 路径还在，但挂在「别的笔记」的 blob 目录下（复制/拆分笔记留下的）。
                        // 桌面端能直接打开，手机端按 noteId 拼云端路径就会 404 → 这里补一份到本笔记目录。
                        int bi = a.StoredPath.ToLowerInvariant().IndexOf("\\blobs\\");
                        if (bi >= 0)
                        {
                            string rel0 = a.StoredPath.Substring(bi + 7);
                            int sep0 = rel0.IndexOf('\\');
                            if (sep0 > 0 && !string.Equals(rel0.Substring(0, sep0), n.Id, StringComparison.OrdinalIgnoreCase))
                            {
                                string own = Path.Combine(BlobDir, n.Id, Path.GetFileName(a.StoredPath));
                                try
                                {
                                    if (!File.Exists(own))
                                    {
                                        Directory.CreateDirectory(Path.Combine(BlobDir, n.Id));
                                        File.Copy(a.StoredPath, own, false);
                                    }
                                    a.StoredPath = own; fixedCount++;
                                }
                                catch { }
                            }
                        }
                        continue;
                    }
                    string cand = Path.Combine(BlobDir, n.Id, Path.GetFileName(a.StoredPath));
                    if (File.Exists(cand)) { a.StoredPath = cand; fixedCount++; }
                }
            }
            if (fixedCount > 0) Save();
            return fixedCount;
        }

        /// <summary>
        /// 找出 blobs / thumbs 里不属于任何笔记的文件（删笔记、迁移、异常退出都会留下）。
        /// 判据：附件当前可达的 StoredPath、或按「blobs\&lt;noteId&gt;\文件名」能对上的，都算被占用。
        /// </summary>
        public List<string> FindOrphanFiles()
        {
            var list = new List<string>();
            var keep = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

            foreach (var n in Db.Notes)
            {
                if (n == null) continue;
                // Removed 里的也要算「还在用」：它们在附件回收站里，随时可能被恢复，
                // 漏了这一步「清理未引用文件」就会把回收站里的附件当孤儿删掉。
                var inUse = new List<Attachment>();
                inUse.AddRange(n.Attachments ?? new List<Attachment>());
                inUse.AddRange(n.Removed ?? new List<Attachment>());
                foreach (var a in inUse)
                {
                    if (a == null) continue;
                    if (!string.IsNullOrEmpty(a.StoredPath))
                    {
                        try { keep.Add(Path.GetFullPath(a.StoredPath)); } catch { }
                        try { keep.Add(Path.GetFullPath(Path.Combine(BlobDir, n.Id, Path.GetFileName(a.StoredPath)))); } catch { }
                    }
                    if (!string.IsNullOrEmpty(a.Id))
                    {
                        keep.Add(Path.Combine(ThumbDir, a.Id + ".png"));
                        keep.Add(Path.Combine(ThumbDir, a.Id + "_v2.png"));
                        keep.Add(Path.Combine(ThumbDir, "ico_v2_" + a.Id + ".png"));
                        keep.Add(Path.Combine(ThumbDir, "ico_v3_" + a.Id + ".png"));
                    }
                }
            }

            try
            {
                foreach (var f in Directory.GetFiles(BlobDir, "*", SearchOption.AllDirectories))
                {
                    string full;
                    try { full = Path.GetFullPath(f); } catch { continue; }
                    if (!keep.Contains(full)) list.Add(f);
                }
            }
            catch { }

            try
            {
                foreach (var f in Directory.GetFiles(ThumbDir, "*", SearchOption.TopDirectoryOnly))
                {
                    string full;
                    try { full = Path.GetFullPath(f); } catch { continue; }
                    if (!keep.Contains(full)) list.Add(f);
                }
            }
            catch { }

            return list;
        }

        /// <summary>永久删除所有无主文件，返回删掉的个数与字节数。</summary>
        public int PurgeOrphans(out long bytes)
        {
            bytes = 0;
            int n = 0;
            foreach (var f in FindOrphanFiles())
            {
                try
                {
                    long sz = new FileInfo(f).Length;
                    File.Delete(f);
                    bytes += sz;
                    n++;
                }
                catch { }
            }
            // 顺手收掉 blobs 下变空的笔记目录
            try
            {
                foreach (var d in Directory.GetDirectories(BlobDir))
                {
                    try { if (Directory.GetFileSystemEntries(d).Length == 0) Directory.Delete(d); } catch { }
                }
            }
            catch { }
            return n;
        }

    }
}
