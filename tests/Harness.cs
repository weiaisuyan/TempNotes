using System;
using System.IO;
using System.Runtime.Serialization.Json;
using System.Text;
using TempNotes;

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
}
