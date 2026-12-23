using System;
using System.IO;
using System.Runtime.Serialization.Json;
using System.Text;
using TempNotes;
using TempNotes2;

/// <summary>
/// 数据层回归。必须在临时目录里跑：Store() 的根目录是「exe 所在目录\data」，
/// 所以这套测试不会碰到用户的真实笔记。
/// 覆盖：空笔记不复活、写盘失败可见、旧档不丢、解锁后能补写。
/// </summary>
class H
{
    static int fail = 0;

    static void Check(string name, bool ok, string detail)
    {
        Console.WriteLine((ok ? "PASS  " : "FAIL  ") + name + (ok ? "" : "  -> " + detail));
        if (!ok) fail++;
    }

    static string Read(string p)
    {
        using (var fs = new FileStream(p, FileMode.Open, FileAccess.Read, FileShare.ReadWrite))
        using (var sr = new StreamReader(fs, Encoding.UTF8))
            return sr.ReadToEnd();
    }

    static int Main()
    {
        string lastErr = null;
        Store.ErrorSink = m => { lastErr = m; };

        Console.WriteLine("ROOT=" + Store.DefaultRoot);

        // ---------- P0-4：空笔记要写墓碑 + 删文件，重启不能复活 ----------
        var s1 = new Store();
        var n1 = s1.AddNote("x", "");
        string p1 = Path.Combine(s1.Root, "notes", n1.Id + ".json");
        n1.Text = "";
        s1.Save(true);
        Check("空笔记先落盘", File.Exists(p1), p1);

        int removed = s1.PruneEmptyNotes();
        s1.Save(true);
        Check("PruneEmptyNotes 删掉 1 条", removed == 1, "removed=" + removed);
        Check("空笔记文件已删除", !File.Exists(p1), p1);

        string tomb = Path.Combine(s1.Root, "deleted", n1.Id + ".json");
        Check("空笔记写了墓碑", File.Exists(tomb), tomb);

        var s2 = new Store();
        bool resurrected = false;
        foreach (var x in s2.Db.Notes) if (x.Id == n1.Id) resurrected = true;
        Check("重启后不复活", !resurrected, "notes=" + s2.Db.Notes.Count);

        // ---------- P0-2 / P0-3：写失败要报出来，旧档不能丢 ----------
        var s3 = new Store();
        var n3 = s3.AddNote("hello", "");
        s3.Save(true);
        string p3 = Path.Combine(s3.Root, "notes", n3.Id + ".json");
        Check("初始内容写入", Read(p3).Contains("hello"), p3);

        lastErr = null;
        bool ok;
        using (var lockFs = new FileStream(p3, FileMode.Open, FileAccess.Read, FileShare.Read))
        {
            n3.Text = "world";
            ok = s3.Save(true);
        }
        Check("文件被占用时 Save 返回 false", !ok, "ok=" + ok);
        Check("失败会通知界面", !string.IsNullOrEmpty(lastErr), "ErrorSink 没被调用");
        string after = Read(p3);
        Check("旧档仍在且内容未变", after.Contains("hello") && !after.Contains("world"),
              after.Length > 120 ? after.Substring(0, 120) : after);
        Check("没有留下 .tmp", !File.Exists(p3 + ".tmp"), p3 + ".tmp");

        ok = s3.Save(true);
        Check("解锁后重试成功", ok, "ok=" + ok);
        Check("新内容已落盘", Read(p3).Contains("world"), "还是旧内容");

        // ================= 迁移 / 冲突归一 / 路径修复 =================
        // 这三条都是「出错就是数据损坏或笔记丢失」的路径，此前零覆盖。
        // 每个场景写一次 root.txt 把数据根切到独立临时目录，互不干扰，也不碰真实笔记。
        TestMigrateLegacy();
        TestConflictSweep();
        TestRepairAttachmentPaths();
        TestDraftStore();
        TestDiskStamp();
        TestTombstoneCache();
        TestLinkCore();
        TestMultiLinks();

        Console.WriteLine(fail == 0 ? "ALL PASS" : ("FAILED=" + fail));
        return fail == 0 ? 0 : 1;
    }

    // ---------------- 测试环境辅助 ----------------

    /// <summary>切到独立的临时数据根。Store 构造时经 root.txt 读根目录。</summary>
    static string CaseDir(string name)
    {
        string baseDir = AppDomain.CurrentDomain.BaseDirectory;
        string d = Path.Combine(baseDir, "case-" + name);
        // 删不掉就抛：宁可测试失败，也不要带着上一轮的脏数据跑
        if (Directory.Exists(d)) Directory.Delete(d, true);
        Directory.CreateDirectory(d);
        File.WriteAllText(Path.Combine(baseDir, "root.txt"), d);
        return d;
    }

    static readonly DataContractJsonSerializer DbSer = new DataContractJsonSerializer(typeof(Database));
    static readonly DataContractJsonSerializer NoteSer = new DataContractJsonSerializer(typeof(Note));

    static void WriteDb(string p, Database db)
    {
        using (var fs = File.Create(p)) DbSer.WriteObject(fs, db);
    }
    static Note ReadNoteFile(string p)
    {
        using (var fs = File.OpenRead(p)) return (Note)NoteSer.ReadObject(fs);
    }
    static void WriteNoteFile(string p, Note n)
    {
        using (var fs = File.Create(p)) NoteSer.WriteObject(fs, n);
    }
    static Note FindIn(Store s, string id)
    {
        foreach (var x in s.Db.Notes) if (x.Id == id) return x;
        return null;
    }

    // ---------------- 1. 老单文件 notes.json -> 一注一文件 ----------------

    static void TestMigrateLegacy()
    {
        string dir = CaseDir("migrate");

        // 造 v2810 之前的老格式：所有笔记挤在一个 notes.json 里
        var db = new Database();
        var a = new Note { Id = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa1", Text = "老笔记A", CreatedAt = 1000, UpdatedAt = 1000, Sort = 1000 };
        var b = new Note { Id = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa2", Text = "老笔记B", CreatedAt = 2000, UpdatedAt = 2000, Sort = 2000 };
        db.Notes.Add(a);
        db.Notes.Add(b);
        WriteDb(Path.Combine(dir, "notes.json"), db);

        var s = new Store();          // 构造里 Load -> MigrateLegacyDb

        string na = Path.Combine(dir, "notes", a.Id + ".json");
        string nb = Path.Combine(dir, "notes", b.Id + ".json");
        Check("迁移: A 拆成单文件", File.Exists(na), na);
        Check("迁移: B 拆成单文件", File.Exists(nb), nb);
        Check("迁移: 旧 notes.json 不再占原名", !File.Exists(Path.Combine(dir, "notes.json")),
              "原名还在，下次启动会重复迁移");
        string[] kept = Directory.GetFiles(dir, "notes.json.migrated-*");
        Check("迁移: 旧档留了一份做回滚", kept.Length == 1, "kept=" + kept.Length);
        Check("迁移: 内存读到 2 条", s.Db.Notes.Count == 2, "notes=" + s.Db.Notes.Count);

        var s2 = new Store();         // 二次启动：不能重复迁移、不能丢
        Check("迁移: 二次启动仍是 2 条", s2.Db.Notes.Count == 2, "notes=" + s2.Db.Notes.Count);
    }

    // ---------------- 2. OneDrive 同步冲突副本 ----------------

    static void TestConflictSweep()
    {
        // ① 纯冗余：副本与正名内容完全一致 -> 副本进 notes\_conflicts，正名不动
        string dir = CaseDir("conflict-redundant");
        var s0 = new Store();
        var n = s0.AddNote("冲突测试", "");
        s0.Save(true);
        string canon = Path.Combine(dir, "notes", n.Id + ".json");
        string copy = Path.Combine(dir, "notes", n.Id + "-xixiaoda.json");
        File.Copy(canon, copy, true);

        var s1 = new Store();
        Check("冗余副本: 已移出 notes\\", !File.Exists(copy), copy);
        Check("冗余副本: 正名保留", File.Exists(canon), canon);
        Check("冗余副本: 留档进 _conflicts",
              File.Exists(Path.Combine(dir, "notes", "_conflicts", n.Id + "-xixiaoda.json")), "没留档，无法人工还原");
        Check("冗余副本: 内存仍是 1 条", s1.Db.Notes.Count == 1, "notes=" + s1.Db.Notes.Count);

        // ② 两台各改一版、副本更新 -> 副本顶成正名，旧版整份留档（谁都不能丢）
        string dir2 = CaseDir("conflict-promote");
        var s2 = new Store();
        var n2 = s2.AddNote("旧内容", "");
        s2.Save(true);
        string canon2 = Path.Combine(dir2, "notes", n2.Id + ".json");
        var fresh = ReadNoteFile(canon2);
        fresh.Text = "新内容（另一台改的）";
        fresh.UpdatedAt = fresh.UpdatedAt + 10000;
        string copy2 = Path.Combine(dir2, "notes", n2.Id + "-LAPTOP-4OH5F76B.json");
        WriteNoteFile(copy2, fresh);

        new Store();
        Check("副本更新: 副本已消失", !File.Exists(copy2), copy2);
        var now = ReadNoteFile(canon2);
        Check("副本更新: 正名换成更新的那份", now.Text == "新内容（另一台改的）", "text=" + now.Text);
        string[] sup = Directory.GetFiles(Path.Combine(dir2, "notes", "_conflicts"), n2.Id + "-superseded-*");
        Check("副本更新: 旧版整份留档", sup.Length == 1, "superseded=" + sup.Length);

        // ③ 已删笔记的孤儿副本 -> 移走，不能让已删笔记复活
        string dir3 = CaseDir("conflict-tombstone");
        var s4 = new Store();
        var n3 = s4.AddNote("将被彻底删除", "");
        s4.Save(true);
        string canon3 = Path.Combine(dir3, "notes", n3.Id + ".json");
        string copy3 = Path.Combine(dir3, "notes", n3.Id + "-xixiaoda-2.json");
        File.Copy(canon3, copy3, true);
        s4.Purge(FindIn(s4, n3.Id));      // 真实删除：写墓碑 + 删正名

        var s5 = new Store();
        Check("墓碑孤儿: 副本已移出", !File.Exists(copy3), copy3);
        Check("墓碑孤儿: 已删笔记没有复活", FindIn(s5, n3.Id) == null, "笔记复活了");

        // ④ 只剩副本（无墓碑、无正名）-> 必须正名，绝不能当孤儿移走
        string dir4 = CaseDir("conflict-rename");
        var s6 = new Store();
        var n4 = s6.AddNote("只剩这一份副本", "");
        s6.Save(true);
        string canon4 = Path.Combine(dir4, "notes", n4.Id + ".json");
        string copy4 = Path.Combine(dir4, "notes", n4.Id + "-xixiaoda.json");
        File.Move(canon4, copy4);          // 模拟正名被同步覆盖掉，只剩副本

        var s7 = new Store();
        Check("只剩副本: 已正名成 <id>.json", File.Exists(canon4), canon4);
        Check("只剩副本: 没被当孤儿移走",
              !File.Exists(Path.Combine(dir4, "notes", "_conflicts", n4.Id + "-xixiaoda.json")),
              "被移走了 = 这条笔记从列表里消失");
        Check("只剩副本: 内存 1 条", s7.Db.Notes.Count == 1, "notes=" + s7.Db.Notes.Count);

        // ⑤ 用户自己起的普通文件名，不能被误认成冲突副本
        string dir5 = CaseDir("conflict-ordinary");
        var s8 = new Store();
        s8.AddNote("正常笔记", "");
        string weird = Path.Combine(dir5, "notes", "我的备份.json");
        File.WriteAllText(weird, "{}");

        new Store();
        Check("普通文件名: 原地不动", File.Exists(weird), "被当成冲突副本移走了");
    }

    // ---------------- 3. 数据目录搬家后修附件绝对路径 ----------------

    static void TestRepairAttachmentPaths()
    {
        string dir = CaseDir("repair-paths");
        var s = new Store();
        var n = s.AddNote("带附件", "");

        // 模拟「数据目录搬过家」：记录里的绝对路径指向一台已经不存在的机器
        var a = new Attachment();
        a.Id = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb1";
        a.Kind = "file";
        a.OrigName = "报告.txt";
        a.StoredPath = Path.Combine(dir, "旧机器", "blobs", n.Id, "报告.txt");
        a.Linked = false;
        n.Attachments.Add(a);
        s.Save(true);

        // 实体文件实际在本笔记的 blobs 目录里
        string blobDir = Path.Combine(dir, "blobs", n.Id);
        Directory.CreateDirectory(blobDir);
        string real = Path.Combine(blobDir, "报告.txt");
        File.WriteAllText(real, "内容");

        var s2 = new Store();          // 构造里自动 RepairAttachmentPaths
        var got = FindIn(s2, n.Id);
        Check("路径修复: 笔记和附件都还在", got != null && got.Attachments.Count == 1,
              got == null ? "note 丢了" : ("atts=" + got.Attachments.Count));
        if (got != null && got.Attachments.Count == 1)
        {
            string fixedPath = got.Attachments[0].StoredPath;
            Check("路径修复: StoredPath 改到可达位置", fixedPath == real, "实际=" + fixedPath);
            Check("路径修复: 文件确实可读", File.Exists(fixedPath), "读不到，缩略图/打开都会失效");
        }
    }

    // ---------------- 4. 输入框草稿（占位附件 + 文字） ----------------

    /// <summary>
    /// 草稿是本机状态的唯一副本：丢了就是用户拖进来的文件没了。
    /// 这里覆盖「落盘 / 重排 / 重启恢复 / 删除 / 上限 / 实体丢失自修复」。
    /// </summary>
    /// <summary>
    /// 目录指纹必须是「所有文件 mtime 的摘要」，不能只看最新的一条：
    /// 远端写入的时间戳比本机最新文件旧时，只看 max 会认为目录没变，合并永远不触发。
    /// </summary>
    static void TestDiskStamp()
    {
        var s = new Store();
        var na = s.AddNote("stamp-a", "");
        var nb = s.AddNote("stamp-b", "");
        s.Save(true);
        string pa = Path.Combine(s.Root, "notes", na.Id + ".json");
        string pb = Path.Combine(s.Root, "notes", nb.Id + ".json");
        if (!File.Exists(pa) || !File.Exists(pb))
        {
            Check("指纹: 测试文件已落盘", false, pa + " / " + pb);
            return;
        }
        File.SetLastWriteTimeUtc(pb, DateTime.UtcNow);
        File.SetLastWriteTimeUtc(pa, DateTime.UtcNow.AddDays(-1));
        string s1 = s.ProbeDiskStamp();
        // 把 A 改到更早：最新 mtime 仍是 B，旧实现（只看 max）会认为没变
        File.SetLastWriteTimeUtc(pa, DateTime.UtcNow.AddDays(-2));
        string s2 = s.ProbeDiskStamp();
        Check("指纹: 非最新文件的 mtime 变化也能发现", s1 != s2, s1 + " vs " + s2);
    }

    static readonly DataContractJsonSerializer TombSer = new DataContractJsonSerializer(typeof(Tombstone));

    static void WriteTombFile(string root, string id, long at)
    {
        var t = new Tombstone { Id = id, At = at };
        string dir = Path.Combine(root, "deleted");
        Directory.CreateDirectory(dir);
        using (var fs = File.Create(Path.Combine(dir, id + ".json"))) TombSer.WriteObject(fs, t);
    }

    // ---------------- 6. 墓碑缓存：deleted\ 没变时 Save 不重读 ----------------
    // v2853.4：每次存盘前的回读以前无条件重读全部墓碑文件（实测 75~90ms/次）。
    // 现在按 deleted\ 目录指纹判断：没变就沿用内存里的 Db.Deleted，变了才重读。
    // 这里既要证明「没变时真的没重读」，也要证明「另一台删了笔记时照样能发现、不会复活」。
    static void TestTombstoneCache()
    {
        string dir = CaseDir("tombstone-cache");
        var s = new Store();
        var a = s.AddNote("留着", "");
        var b = s.AddNote("另一台要删它", "");
        s.Save(true);
        string pb = Path.Combine(dir, "notes", b.Id + ".json");

        int c0 = s.TombstoneScans;
        a.Text = "改一下";
        s.Save();
        Check("墓碑缓存: deleted\\ 没变时 Save 不重读墓碑", s.TombstoneScans == c0,
              "scans=" + s.TombstoneScans + " 基线=" + c0);

        // 模拟另一台永久删除 b：墓碑落进 deleted\，笔记文件被同步删掉（都不经本 Store）
        WriteTombFile(dir, b.Id, Note.NowMs() + 60000);
        File.Delete(pb);
        a.Text = "再改一下";
        s.Save();
        Check("墓碑缓存: deleted\\ 变了 → Save 重读到墓碑并删掉已删笔记", FindIn(s, b.Id) == null,
              "b 还在内存里（会被写回复活）");
        Check("墓碑缓存: 这次确实重读了一遍", s.TombstoneScans == c0 + 1,
              "scans=" + s.TombstoneScans + " 期望=" + (c0 + 1));
        Check("墓碑缓存: 已删笔记文件没被写回", !File.Exists(pb), pb);

        int c1 = s.TombstoneScans;
        a.Text = "第三次改";
        s.Save();
        Check("墓碑缓存: 对齐后再 Save 不再重读", s.TombstoneScans == c1, "scans=" + s.TombstoneScans);

        // 本机自己写墓碑（剪掉一条空笔记）后指纹随即对齐：下一次 Save 不该因为它变过又重读
        var empty = s.AddNote("", "");
        s.PruneEmptyNotes();
        s.Save(true);                      // 同 SaveAfterPrune：剪过就跳过合并
        int c2 = s.TombstoneScans;
        a.Text = "第四次改";
        s.Save();
        Check("墓碑缓存: 本机写墓碑后下一次 Save 不白重读", s.TombstoneScans == c2,
              "scans=" + s.TombstoneScans + " 期望=" + c2);
        Check("墓碑缓存: 空笔记墓碑已写、笔记已消失", FindIn(s, empty.Id) == null, "空笔记还在");
    }

    static void TestDraftStore()
    {
        string dir = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "case-draft");
        if (Directory.Exists(dir)) Directory.Delete(dir, true);

        var d0 = new DraftStore(dir);
        Check("草稿: 初始为空", d0.IsEmpty && d0.Count == 0, "count=" + d0.Count);

        string t1 = Path.Combine(dir, "tmp-src1.bin");
        File.WriteAllText(t1, "AAAA");
        var a1 = d0.AddFile("报告.zip", "file", 4, t1);
        string t2 = Path.Combine(dir, "tmp-src2.bin");
        File.WriteAllText(t2, "BBBBBB");
        var a2 = d0.AddFile("图.png", "image", 6, t2);
        Check("草稿: 加两个占位", a1 != null && a2 != null && d0.Count == 2, "count=" + d0.Count);
        Check("草稿: 实体已落草稿目录", a1 != null && File.Exists(a1.StoredPath), a1 == null ? "null" : a1.StoredPath);
        Check("草稿: 原临时文件已移走", a1 != null && !File.Exists(t1), "还留在 tmp");

        d0.SetText("买牛奶");
        var d1 = new DraftStore(dir);          // 重启
        Check("草稿: 重启后文字还在", d1.SnapshotText() == "买牛奶", "text=" + d1.SnapshotText());
        Check("草稿: 重启后占位还在", d1.Count == 2, "count=" + d1.Count);

        // 顺序：把第二个挪到前面，重启后保持
        d1.Reorder(new string[] { a2.Id, a1.Id });
        var d2 = new DraftStore(dir);
        var order = d2.Snapshot();
        Check("草稿: 拖动排序落盘", order.Count == 2 && order[0].Id == a2.Id && order[1].Id == a1.Id,
              order.Count < 2 ? "count=" + order.Count : ("first=" + order[0].Id));

        // 删一个：记录 + 目录都要没
        d2.Remove(a2.Id);
        Check("草稿: 删除后记录减少", d2.Count == 1, "count=" + d2.Count);
        Check("草稿: 删除后实体目录已清",
              !Directory.Exists(Path.Combine(d2.FilesDir, a2.Id)), "目录还在");

        // 实体被手工删掉：重启时自动剔除，不留打不开的格子
        if (File.Exists(a1.StoredPath)) File.Delete(a1.StoredPath);
        var d3 = new DraftStore(dir);
        Check("草稿: 实体丢失自动剔除", d3.Count == 0, "count=" + d3.Count);

        // 不再限制附件个数：一次加 15 个都要成功
        var d4 = new DraftStore(dir);
        int added = 0;
        for (int i = 0; i < 15; i++)
        {
            string tp = Path.Combine(dir, "t" + i + ".bin");
            File.WriteAllText(tp, "x");
            if (d4.AddFile("f" + i + ".txt", "file", 1, tp) != null) added++;
        }
        Check("草稿: 附件不设上限（15 个都能加）", added == 15 && d4.Count == 15,
              "added=" + added + " count=" + d4.Count);

        // 文件名清洗：路径分隔符不能穿透草稿目录
        string tp2 = Path.Combine(dir, "t9.bin");
        File.WriteAllText(tp2, "x");
        var bad = d4.AddFile("../../怪名.txt", "file", 1, tp2);
        Check("草稿: 非法文件名被清洗",
              bad == null || (bad.Name.IndexOf('/') < 0 && bad.Name.IndexOf('\\') < 0 && bad.Name != ".."),
              bad == null ? "null" : bad.Name);

        // 提交：占位实体搬进 blobs，id 原样保留；重名自动加序号
        string cdir = Path.Combine(dir, "commit");
        var d6 = new DraftStore(cdir);
        string c1 = Path.Combine(cdir, "src1.bin");
        File.WriteAllText(c1, "1234567");
        var ca1 = d6.AddFile("同名.txt", "file", 7, c1);
        string c2 = Path.Combine(cdir, "src2.bin");
        File.WriteAllText(c2, "abcdefg");
        var ca2 = d6.AddFile("同名.txt", "file", 7, c2);

        string blobRoot = Path.Combine(cdir, "blobs");
        System.Collections.Generic.List<string> movedIds;
        string cErr;
        var made = d6.CommitTo("note1", blobRoot, out movedIds, out cErr);
        Check("草稿提交: 两个附件都搬走", made.Count == 2 && movedIds.Count == 2,
              "made=" + made.Count + " ids=" + movedIds.Count);
        Check("草稿提交: id 原样保留（缩略图不用重生成）",
              made.Count == 2 && made[0].Id == ca1.Id, made.Count > 0 ? made[0].Id : "null");
        Check("草稿提交: 落在 blobs\\<noteId>\\",
              made.Count > 0 && made[0].StoredPath.StartsWith(Path.Combine(blobRoot, "note1")),
              made.Count > 0 ? made[0].StoredPath : "null");
        Check("草稿提交: 重名自动加序号",
              made.Count == 2 && made[0].OrigName != made[1].OrigName,
              made.Count > 1 ? made[0].OrigName + "/" + made[1].OrigName : "少文件");
        Check("草稿提交: 草稿目录里的实体已移走",
              Directory.GetFiles(Path.Combine(d6.FilesDir, ca1.Id)).Length == 0, "还在");

        // 提交失败：实体被删 → 返回空 + 错因，记录仍留在草稿（不能静默丢）
        string cdir2 = Path.Combine(dir, "commit2");
        var d7 = new DraftStore(cdir2);
        string c3 = Path.Combine(cdir2, "s3.bin");
        File.WriteAllText(c3, "x");
        var ca3 = d7.AddFile("会失败.txt", "file", 1, c3);
        File.Delete(ca3.StoredPath);
        System.Collections.Generic.List<string> movedIds2;
        string err2;
        var made2 = d7.CommitTo("note2", Path.Combine(cdir2, "blobs"), out movedIds2, out err2);
        Check("草稿提交: 搬失败给出错因", made2.Count == 0 && !string.IsNullOrEmpty(err2), "err=" + err2);
        Check("草稿提交: 失败项仍留在草稿里", d7.Count == 1, "count=" + d7.Count);

        // 清空
        d4.Clear();
        var d5 = new DraftStore(dir);
        Check("草稿: 清空后重启仍为空", d5.IsEmpty && d5.Count == 0,
              "text=" + d5.SnapshotText() + " count=" + d5.Count);
        Check("草稿: 清空后 files 目录已空",
              Directory.GetDirectories(d5.FilesDir).Length == 0,
              "dirs=" + Directory.GetDirectories(d5.FilesDir).Length);
    }

    // ---------------- 链接判据 LinkCore（2026-12 多链接卡） ----------------
    static void TestLinkCore()
    {
        var r1 = LinkCore.Analyze("https://www.douyin.com/video/12345");
        Check("链接判据: 纯链接成卡", r1 != null && r1.Urls.Count == 1, r1 == null ? "null" : "urls=" + r1.Urls.Count);

        var r2 = LinkCore.Analyze("6.10 复制打开抖音，看看【某作者】的作品 https://v.douyin.com/iAbCdEf/ 复制此链接，打开Dou音搜索");
        Check("链接判据: 抖音分享文案成卡", r2 != null && r2.Urls.Count == 1 && r2.Urls[0].Contains("v.douyin.com"), r2 == null ? "null" : string.Join(",", r2.Urls.ToArray()));
        Check("链接判据: 抖音分享 seed 取【作者】作品", r2 != null && r2.Seed == "【某作者】的作品", r2 == null ? "null" : "seed=" + r2.Seed);

        var r3 = LinkCore.Analyze("92 【标题】 😆 http://xhslink.com/a/bcd 复制本条信息，打开【小红书】App查看精彩内容！");
        Check("链接判据: 小红书分享文案成卡", r3 != null && r3.Urls.Count == 1 && r3.Urls[0].Contains("xhslink.com"), r3 == null ? "null" : string.Join(",", r3.Urls.ToArray()));

        var r4 = LinkCore.Analyze("明天看这个文档 https://docs.qq.com/doc/abc 有问题问我");
        Check("链接判据: 正文夹普通链接不成卡", r4 == null, r4 == null ? "" : "urls=" + r4.Urls.Count);

        var r5 = LinkCore.Analyze("今天聊的 https://b23.tv/xyz 挺好");
        Check("链接判据: 正文夹分享站链接不成卡", r5 == null, r5 == null ? "" : "urls=" + r5.Urls.Count);

        var r6 = LinkCore.Analyze("https://b23.tv/aaa\nhttps://v.douyin.com/bbb/");
        Check("链接判据: 多行两个分享链接出 2 张卡", r6 != null && r6.Urls.Count == 2, r6 == null ? "null" : "urls=" + r6.Urls.Count);

        var r7 = LinkCore.Analyze("[标题](https://www.douyin.com/video/1)");
        Check("链接判据: Markdown 链接不成卡", r7 == null, r7 == null ? "" : "urls=" + r7.Urls.Count);

        string oldT = "买菜";
        string newT = "买菜\n6.10 复制打开抖音，看看【某作者】的作品 https://v.douyin.com/iAbCdEf/ 复制此链接";
        string added = LinkCore.AddedPart(oldT, newT);
        Check("链接判据: AddedPart 夹出新增段", added.Contains("v.douyin.com") && !added.Contains("买菜"), added);
        string left = LinkCore.RemoveAdded(oldT, newT);
        Check("链接判据: RemoveAdded 去新增段留原文", left == "买菜", "left=" + left);
    }

    // ---------------- 一条待办多张链接卡（NoteLinks + 落盘） ----------------
    static void TestMultiLinks()
    {
        var n = new Note();
        NoteLinks.Set(n, new System.Collections.Generic.List<NoteLink> {
            new NoteLink { Url = "https://www.douyin.com/video/111" },
            new NoteLink { Url = "https://v.douyin.com/abc/" },
            new NoteLink { Url = "https://www.douyin.com/video/111" }
        });
        var g = NoteLinks.Get(n);
        Check("多卡: 去重后 2 张", g.Count == 2, "count=" + g.Count);
        Check("多卡: link 镜像第一张", n.Link != null && n.Link.Url == g[0].Url, n.Link == null ? "null" : n.Link.Url);

        NoteLinks.Set(n, new System.Collections.Generic.List<NoteLink> {
            new NoteLink { Url = "https://v.douyin.com/abc/", Title = "已解析标题", Author = "作者甲" }
        });
        Check("多卡: 同 URL 重设保留旧标题", n.Links != null && n.Links.Count == 1 && n.Links[0].Title == "已解析标题" && n.Links[0].Author == "作者甲",
              n.Links == null || n.Links.Count == 0 ? "empty" : n.Links[0].Title);

        // 旧数据只有 link 单卡 → Get 回退能读到、Normalize 提成 links
        var legacy = new Note { Link = new NoteLink { Url = "https://b23.tv/legacy", Title = "旧卡" } };
        Check("多卡: 旧单卡数据 Get 回退可读", NoteLinks.Get(legacy).Count == 1, "count=" + NoteLinks.Get(legacy).Count);
        NoteLinks.Normalize(legacy);
        Check("多卡: Normalize 把旧 link 提到 links", legacy.Links != null && legacy.Links.Count == 1 && legacy.Link == legacy.Links[0], "links=" + (legacy.Links == null ? "null" : legacy.Links.Count.ToString()));

        // 落盘再重读：links 数组 + link 镜像都在
        string dir = CaseDir("multilinks");
        var s = new Store();
        var note = s.AddNote("带两张卡", "");
        NoteLinks.Set(note, new System.Collections.Generic.List<NoteLink> {
            new NoteLink { Url = "https://v.douyin.com/aaa/", Title = "视频一", Author = "甲" },
            new NoteLink { Url = "https://b23.tv/bbb", Title = "视频二", Author = "乙" }
        });
        s.Save(true);
        string np = Path.Combine(s.Root, "notes", note.Id + ".json");
        string raw = Read(np);
        Check("多卡: 落盘文件含 links 数组", raw.Contains("\"links\""), raw.Length > 200 ? raw.Substring(0, 200) : raw);

        var s2 = new Store();
        var back = FindIn(s2, note.Id);
        var bg = NoteLinks.Get(back);
        Check("多卡: 重读仍有 2 张卡且顺序保持", bg.Count == 2 && bg[0].Url.Contains("v.douyin.com") && bg[1].Url.Contains("b23.tv"), "count=" + bg.Count);
        Check("多卡: 重读后 link 镜像=第一张", back.Link != null && back.Link.Url == bg[0].Url, back.Link == null ? "null" : back.Link.Url);
    }
}
