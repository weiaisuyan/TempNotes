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
    public partial class Bridge
    {
        /// <summary>
        /// 回收站与孤儿文件。
        /// 命中本组的命令返回 true，由 Handle() 收工；不是本组的返回 false 交给下一组。
        /// </summary>
        private bool HandleTrashCommand(string cmd, string[] p, string raw)
        {
            if (cmd == "trash")
            {
                    PushTrash();
                return true;
            }

            if (cmd == "restore")
            {
                    if (p.Length > 1)
                    {
                        var n = Find(p[1]);
                        if (n != null)
                        {
                            _store.SetStatus(n, 0);
                            SortToTop(n, false);   // 恢复到未完成 → 待办区第一位
                            _store.Save();
                            // 关键：以前只推了回收站（PushTrash），主列表还是删除前的旧快照，
                            // 于是「恢复成功但界面上看不见」，要重启/整页刷新才冒出来。
                            PushAll();
                            PushTrash();
                        }
                    }
                return true;
            }

            if (cmd == "purge")
            {
                    if (p.Length > 1)
                    {
                        var n = Find(p[1]);
                        if (n != null) { _store.Purge(n); PushTrash(); }
                    }
                return true;
            }

            if (cmd == "empttrash")
            {
                    PurgeAllTrash();
                return true;
            }

            if (cmd == "orphanscan")
            {
                    ScanOrphans();
                return true;
            }

            if (cmd == "orphanpurge")
            {
                    CleanOrphans();
                return true;
            }

            return false;
        }
    }
}
