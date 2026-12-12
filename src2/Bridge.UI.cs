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
        /// 拖动 / 热区 / 窗口状态 / 诊断 —— 只和 UI 状态机有关，不碰数据。
        /// 命中本组的命令返回 true，由 Handle() 收工；不是本组的返回 false 交给下一组。
        /// </summary>
        private bool HandleUiCommand(string cmd, string[] p, string raw)
        {
            if (cmd == "paste")
            {
                // paste —— 输入框右键菜单的「粘贴」。
                // 页面读不到剪贴板的 HTML（拿不到链接标题），也读不到系统剪贴板，
                // 所以由这里读完整格式（CF_UNICODETEXT + CF_HTML）再回传页面，
                // 页面据此走和 Ctrl+V 完全同一套判定（裸链接转 Markdown）。
                PushClipboardToComposer();
                return true;
            }

            if (cmd == "draggrip")
            {
                int g0 = 0, h0 = 80, lt0 = 0, lb0 = 660;
                if (p.Length > 1) int.TryParse(p[1], out g0);
                if (p.Length > 2) int.TryParse(p[2], out h0);
                if (p.Length > 3) int.TryParse(p[3], out lt0);
                if (p.Length > 4) int.TryParse(p[4], out lb0);
                if (OnDragGrip != null) OnDragGrip(g0, h0, lt0, lb0);
                return true;
            }

            if (cmd == "dragbegin")
            {
                // 拖动期间必须挡住「磁盘回读 → 重绘」：列表一重建，被拖的那个节点就从 DOM 里消失，
                // Sortable 的落点随即算废 —— 表现是「拖到最顶上，最上面几条不让位，
                // 松手落在第 2、3 位」，而且只在后台刚好有落盘事件时命中，所以是偶发。
                // dragend 那侧原本就在收 OnBusy(false)，这里补上对称的置位。
                if (OnBusy != null) OnBusy(true);
                if (OnDragBegin != null) OnDragBegin();
                return true;
            }

            if (cmd == "dragend")
            {
                if (OnDragEnd != null) OnDragEnd();
                if (OnBusy != null) OnBusy(false);
                return true;
            }

            if (cmd == "busy")
            {
                // busy|1 用户开始编辑/拖拽  busy|0 结束（v2812）
                if (p.Length > 1 && OnBusy != null) OnBusy(p[1] == "1");
                return true;
            }

            if (cmd == "extdrag")
            {
                // extdrag|1 外部文件开始拖入（收起附件热区）/ 0 结束或取消
                if (OnExtDrag != null) OnExtDrag(p.Length > 1 && p[1] == "1");
                return true;
            }

            if (cmd == "topmost")
            {
                    if (p.Length > 1) OnTopmost(p[1] == "1");
                return true;
            }

            if (cmd == "autostart")
            {
                    if (p.Length > 1) OnAutoStart(p[1] == "1");
                return true;
            }

            if (cmd == "closetotray")
            {
                    if (p.Length > 1)
                    {
                        _store.Settings.CloseToTray = p[1] == "1";
                        _store.SaveSettings();
                        PushState();
                    }
                return true;
            }

            if (cmd == "rightdone")
            {
                    if (p.Length > 1)
                    {
                        _store.Settings.RightDone = p[1] == "1";
                        _store.SaveSettings();
                        PushState();
                    }
                return true;
            }

            if (cmd == "__setbg")
            {
                    // 前端切配色时同步窗口背景（否则窗口边框区域还是旧色）
                    if (p.Length > 1 && OnSetBackground != null) OnSetBackground(p[1]);
                return true;
            }

            if (cmd == "__setaccent")
            {
                    // 前端切配色时同步主色（标题栏图钉的悬浮/按压/置顶底色）
                    if (p.Length > 1 && OnSetAccent != null) OnSetAccent(p[1]);
                return true;
            }

            if (cmd == "attrects")
            {
                    // attrects|id,x,y,w,h;…   空串=全部收起
                    if (OnAttRects != null) OnAttRects(p.Length > 1 ? p[1] : "");
                return true;
            }

            if (cmd == "atthide")
            {
                    // 滚动开始：只收起指针正下方的热区（不写日志，也不打断正在按下的那个）
                    if (OnAttHide != null) OnAttHide();
                return true;
            }

            if (cmd == "hotzones")
            {
                    if (OnHotzones != null) OnHotzones(p.Length > 1 && p[1] == "1");
                return true;
            }

            if (cmd == "batchmode")
            {
                    // batchmode|1 / 0 —— 批量模式：撤掉全部附件热区，
                    // 否则点缩略图会被原生热区吃掉（打开文件），选不中这一条。
                    if (OnBatchMode != null) OnBatchMode(p.Length > 1 && p[1] == "1");
                return true;
            }

            if (cmd == "dbg")
            {
                    if (p.Length > 1) _log("JS " + p[1]);
                return true;
            }

                // 只推设置（设置面板打开时刷新“数据占用”，不重渲染整个列表）
            if (cmd == "state")
            {
                    PushState();
                return true;
            }

            return false;
        }
    }
}
