using System;
using System.IO;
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

        Console.WriteLine(fail == 0 ? "ALL PASS" : ("FAILED=" + fail));
        return fail == 0 ? 0 : 1;
    }
}
