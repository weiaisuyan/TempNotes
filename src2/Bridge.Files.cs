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
        /// 上传与附件：分片上传、拖入、跨笔记移动、打开/定位/剪贴板、缩略图与图标。
        /// 命中本组的命令返回 true，由 Handle() 收工；不是本组的返回 false 交给下一组。
        /// </summary>
        private bool HandleFileCommand(string cmd, string[] p, string raw)
        {
            if (cmd == "upbegin")
            {
                // upbegin|token|目标笔记id|文件名|字节数
                UpBegin(p);
                return true;
            }

            if (cmd == "upbatch")
            {
                // upbatch|个数：这一批收完才重渲染
                {
                    int bn = 0;
                    int.TryParse(p.Length > 1 ? p[1] : "0", out bn);
                    _upBatchRemain += Math.Max(0, bn);
                    _upBatchNoteId = "";
                }
                return true;
            }

            if (cmd == "upchunk")
            {
                // upchunk|token|base64（2MB 切片）
                UpChunk(p);
                return true;
            }

            if (cmd == "upend")
            {
                // upend|token → 落成附件
                UpEnd(p);
                return true;
            }

            if (cmd == "upcancel")
            {
                UpCancel(p);
                return true;
            }

            if (cmd == "pick")
            {
                    PickFiles();
                return true;
            }

            if (cmd == "newfile")
            {
                    // newfile|文件名|base64   —— JS 拖入时把内容传过来（浏览器拿不到本地路径）
                    if (p.Length > 2) AddFileFromBase64(p[1], p[2]);
                return true;
            }

            if (cmd == "dropset")
            {
                    // dropset|目标笔记id(空=新建)|个数|名字|base64|名字|base64…
                    {
                        int cnt = 0;
                        int.TryParse(p.Length > 2 ? p[2] : "0", out cnt);
                        if (p.Length > 3 && cnt > 0) AddFilesFromBase64(p[1], p, 3, cnt);
                    }
                return true;
            }

            if (cmd == "attmove")
            {
                    // attmove|附件id|目标笔记id|插入位置(-1=末尾)
                    {
                        int idx = -1;
                        if (p.Length > 3) int.TryParse(p[3], out idx);
                        if (p.Length > 2) MoveAttachment(p[1], p[2], idx);
                    }
                return true;
            }

            if (cmd == "delatt")
            {
                    // delatt|附件id —— 从待办上摘下来，进「附件回收站」，不删原文件
                    if (p.Length > 1) RemoveAttachment(p[1]);
                return true;
            }

            if (cmd == "restoreatt")
            {
                    // restoreatt|noteId|附件id —— 从回收站挂回待办
                    if (p.Length > 2) RestoreAttachment(p[1], p[2]);
                return true;
            }

            if (cmd == "purgeatt")
            {
                    // purgeatt|noteId|附件id —— 彻底删除（这一步才动磁盘）
                    if (p.Length > 2) PurgeAttachmentItem(p[1], p[2]);
                return true;
            }

            if (cmd == "open")
            {
                    // open|附件id —— 用系统默认程序打开
                    if (p.Length > 1) OpenAttachment(p[1]);
                return true;
            }

            if (cmd == "openurl")
            {
                    // openurl|<urlencoded 链接> —— 笔记里的 Markdown 链接，用默认浏览器打开
                    if (p.Length > 1) OpenUrl(Uri.UnescapeDataString(p[1]));
                return true;
            }

            if (cmd == "copyfile")
            {
                    // copyfile|附件id —— 把文件本身放进剪贴板（CF_HDROP），微信 Ctrl+V 直接发
                    if (p.Length > 1) CopyFileToClipboard(p[1]);
                return true;
            }

            if (cmd == "reveal")
            {
                    // reveal|附件id —— 在资源管理器里定位
                    if (p.Length > 1) RevealAttachment(p[1]);
                return true;
            }

            if (cmd == "copy")
            {
                    // copy|文本 —— 由 C# 走原生剪贴板（UI 线程 STA）。
                    // 文本里可能含 '|'，所以取第一个 '|' 之后的全部内容，不能只用 p[1]。
                    {
                        int bar = raw.IndexOf('|');
                        CopyTextToClipboard(bar >= 0 ? raw.Substring(bar + 1) : "");
                    }
                return true;
            }

            if (cmd == "copyatts")
            {
                    // copyatts|笔记id —— 把这条待办的全部附件当文件列表放进剪贴板
                    if (p.Length > 1) CopyAttachmentsToClipboard(p[1]);
                return true;
            }

            if (cmd == "thumbneed")
            {
                    // thumbneed|id1,id2… —— 页面发现附件缺缩略图（或 img 加载失败）时补一次
                    if (p.Length > 1)
                    {
                        foreach (var tid in p[1].Split(new[] { ',' }, StringSplitOptions.RemoveEmptyEntries))
                            RequeueThumb(tid);
                    }
                return true;
            }

            if (cmd == "iconneed")
            {
                    // iconneed|attid1,attid2… —— 文件类附件缺系统图标时定向补一格。
                    // 只回 setAttIcon 改那一格，不重排列表；实体还没同步到本机就回 iconFail，
                    // 页面下次窗口聚焦会再问一次（这样「先开程序、文件后到」也能自愈）。
                    if (p.Length > 1)
                    {
                        foreach (var iid in p[1].Split(new[] { ',' }, StringSplitOptions.RemoveEmptyEntries))
                            SendFileIcon(iid.Trim());
                    }
                return true;
            }

            return false;
        }
    }
}
