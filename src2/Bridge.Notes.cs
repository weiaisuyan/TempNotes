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
        /// 笔记本体：增删改、排序、标签、优先级、批量。
        /// 命中本组的命令返回 true，由 Handle() 收工；不是本组的返回 false 交给下一组。
        /// </summary>
        private bool HandleNoteCommand(string cmd, string[] p, string raw)
        {
            if (cmd == "ready")
            {
                    // v2852：上次「批量清理」如果写到一半被杀，这里先补完，再推数据
                    ResumeCleanIfNeeded();
                    PushAll();
                    // 启动时把上次没提交的草稿（文字 + 占位附件）还给页面
                    PushDraft(true);
                return true;
            }

            if (cmd == "add")
            {
                    // add|<urlencoded 文本>[|<#RRGGBB 颜色>] —— 用 encodeURIComponent，文本里的 | 与换行都能过。
                    // 第三段是「新建时继承的颜色」：正在按某个优先级筛选时按 Enter，新卡片直接带上那个颜色，
                    // 否则刚加的一条会立刻被筛到视图外，看起来像没加上。
                    {
                        string addText = p.Length > 1 ? Uri.UnescapeDataString(p[1]) : "";
                        Note added = _store.AddNote(addText, p.Length > 2 ? p[2] : "");
                        // 单条拖入的分享文本（抖音/公众号等）：当场拆成「标题 + 可点链接卡」，
                        // 和微信批量那条路一致；网络补标题放后台，不挡拖入。
                        TryMakeLinkCard(added);
                        _store.SaveAfterPrune();      // 空文本不该留下空卡片
                        PushAll();
                    }
                return true;
            }

            if (cmd == "dropempty")
            {
                    // 微信单卡直拖等来源会在系统层给出 0 种格式：明确提示，避免像没反应。
                    _log("拖拽无数据 types=" + (p.Length > 1 ? p[1] : ""));
                    Hint("微信这次没给出拖拽数据，请用右键→多选后再拖");
                return true;
            }

            if (cmd == "label")
            {
                    // label|<优先级索引 0..9>|<urlencoded 名字>  空名字 = 这个优先级不显示标签
                    if (p.Length > 2)
                    {
                        int li;
                        if (int.TryParse(p[1], out li))
                        {
                            string nm = Uri.UnescapeDataString(p[2]);
                            if (_store.SetLabel(li, nm)) PushState();
                        }
                    }
                return true;
            }

            if (cmd == "labelorder")
            {
                    // labelorder|0,1,2,...  chip 拖完的新顺序（0..9 的一个排列；越界/重复的由 Store 理掉）
                    if (p.Length > 1 && !string.IsNullOrEmpty(p[1]))
                    {
                        var parts = p[1].Split(',');
                        var ord = new List<int>();
                        for (int oi = 0; oi < parts.Length; oi++)
                        {
                            int v;
                            if (int.TryParse(parts[oi].Trim(), out v)) ord.Add(v);
                        }
                        if (ord.Count > 0 && _store.SetLabelOrder(ord)) PushState();
                    }
                return true;
            }

            if (cmd == "update")
            {
                    // update|id|<urlencoded 新文本>
                    if (p.Length > 2)
                    {
                        var n = Find(p[1]);
                        if (n != null)
                        {
                            string newText = Uri.UnescapeDataString(p[2]);
                            // 已经成卡的 URL 又被人工打进正文（从卡片复制回来等）：先摘掉。
                            string incoming = newText;
                            foreach (var lk0 in NoteLinks.Get(n))
                                if (!string.IsNullOrEmpty(lk0.Url)) incoming = RemoveUrl(incoming, lk0.Url);
                            // 只审视「这次新加的那一段」：纯链接 / 分享文案才成卡（可多张，2860）；
                            // 普通正文里夹的链接原样留在正文里。
                            ApplyCoreLinksOnEdit(n, incoming);
                            n.DisplayText = "";   // 新版本不再用 display 拼链接卡
                            _store.TouchQuiet(n); _store.Save(); PushAll();
                            // 页面只在「编辑结束（失焦 / Ctrl+Enter）」时发一次 update，
                            // 所以这里文字为空就是真的清空了 —— 直接判空，不用定时器兜。
                            if (string.IsNullOrWhiteSpace(n.Text) && !NoteLinks.HasAny(n)) PruneIfEmpty(n.Id);
                        }
                    }
                return true;
            }

            if (cmd == "setlink")
            {
                    // 旧命令（兼容旧页面）：setlink|id|<urlencoded 新链接>，把整条待办换成这一张卡。
                    // 空 = 全部去掉。多卡请走 setlinks。
                    if (p.Length > 2)
                    {
                        var n = Find(p[1]);
                        if (n != null)
                        {
                            string rawUrl = Uri.UnescapeDataString(p[2]).Trim();
                            var urls = new List<string>();
                            if (rawUrl.Length > 0) urls.Add(rawUrl);
                            SetNoteLinksFromUrls(n, urls);
                        }
                    }
                return true;
            }

            if (cmd == "setlinks")
            {
                    // setlinks|id|<urlencoded JSON: [{"url":"..."},...]>
                    // 编辑页一次提交整份链接列表（顺序 / 增删 / 改地址都在这）。
                    // 同一个 URL 的旧卡保留解析好的 title/author；新增的排后台解析。
                    if (p.Length > 2)
                    {
                        var n = Find(p[1]);
                        if (n != null)
                        {
                            try
                            {
                                string json = Uri.UnescapeDataString(p[2]);
                                var ser = new DataContractJsonSerializer(typeof(List<NoteLink>));
                                List<NoteLink> incoming;
                                using (var ms = new MemoryStream(Encoding.UTF8.GetBytes(json)))
                                    incoming = (List<NoteLink>)ser.ReadObject(ms);
                                var urls = new List<string>();
                                if (incoming != null)
                                    foreach (var it in incoming) if (it != null) urls.Add(it.Url ?? "");
                                SetNoteLinksFromUrls(n, urls);
                            }
                            catch (Exception ex) { _log("setlinks 解析失败 " + ex.Message); }
                        }
                    }
                return true;
            }

            if (cmd == "delete")
            {
                    // delete|id  → 进回收站（status=2），不物理删除
                    if (p.Length > 1)
                    {
                        var n = Find(p[1]);
                        if (n != null) { _store.SetStatus(n, 2); _store.Save(); PushAll(); PushTrash(); }
                    }
                return true;
            }

            if (cmd == "toggle")
            {
                    // toggle|id  → 待办/完成互换
                    if (p.Length > 1)
                    {
                        var n = Find(p[1]);
                        if (n != null)
                        {
                            bool toTodo = (n.Status == 1);
                            // v2853.4：SetStatus 内部是 Touch→Save，下面 SaveAfterPrune 又存一次 ——
                            // 一次 toggle 两次全量回读+写盘（实测 277~314ms，全压在 UI 线程上）。
                            // 改用 SetStatusQuiet 只改字段（UpdatedAt / Pinned 口径与 SetStatus 完全一致），
                            // 排序也先改好，整轮只由 SaveAfterPrune 落一次盘。
                            _store.SetStatusQuiet(n, toTodo ? 0 : 1);
                            // 两边都排到这个区的第一位：刚完成的那条应该出现在已完成区最上面，
                            // 刚取消完成的回到待办区最上面（用户 2026-11-09 明确要求）。
                            if (toTodo) SortToTop(n, false);
                            else SortToTopDone(n);
                            _store.SaveAfterPrune();   // 空卡片切完成会留下幽灵，一并清掉
                            PushAll();
                        }
                    }
                return true;
            }

            if (cmd == "color")
            {
                    // color|id|#RRGGBB（空字符串=清除）
                    if (p.Length > 2)
                    {
                        var n = Find(p[1]);
                        if (n != null) { n.Color = p[2]; _store.TouchQuiet(n); _store.Save(); PushAll(); }
                    }
                return true;
            }

            if (cmd == "reorder")
            {
                    // reorder|id1,id2,id3…  → 整序写回
                    if (p.Length > 1)
                    {
                        var ids = p[1].Split(new[] { ',' }, StringSplitOptions.RemoveEmptyEntries).ToList();
                        _store.ApplyOrder(ids);
                        // 不回推：前端已是最新顺序，重建 DOM 会让刚拖完的卡片闪一下
                    }
                return true;
            }

            if (cmd == "pin")
            {
                    // pin|id —— 置顶/取消置顶（只对未完成的待办有效）
                    if (p.Length > 1)
                    {
                        var n = Find(p[1]);
                        if (n != null && n.Status == 0)
                        {
                            n.Pinned = !n.Pinned;
                            SortToTop(n, n.Pinned);   // 置顶 → 置顶区第一位；取消 → 待办区第一位
                            _store.TouchQuiet(n);     // 下面紧接着 SaveAfterPrune，别再单独存一次
                            _store.SaveAfterPrune();
                            PushAll();
                        }
                    }
                return true;
            }

            if (cmd == "getstate")
            {
                    PushAll();
                    PushState();
                return true;
            }

            // batch|op|id1,id2,…   op = done|todo|delete|clean
            if (cmd == "batch")
            {
                    // clean 不需要 id：把「已完成」里的全部移进回收站
                    // batch|pri|<#RRGGBB 或空>|id1,id2…  —— 批量设优先级（一次改完、一次存盘）
                    if (p.Length > 3 && p[1] == "pri") BatchColor(p[2], p[3]);
                    else if (p.Length > 1) BatchOp(p[1], p.Length > 2 ? p[2] : "");
                return true;
            }

            return false;
        }

        /// <summary>整份替换一条待办的链接列表（URL 去空去重，同 URL 旧卡保留 title/author），新链排后台补标题。</summary>
        private void SetNoteLinksFromUrls(Note n, List<string> urls)
        {
            if (n == null) return;
            var list = new List<NoteLink>();
            if (urls != null)
                foreach (var u in urls)
                    if (!string.IsNullOrWhiteSpace(u)) list.Add(new NoteLink { Url = u.Trim(), Title = "", Author = "" });
            NoteLinks.Set(n, list);
            foreach (var lk in NoteLinks.Get(n))
                if (string.IsNullOrEmpty(lk.Title) && string.IsNullOrEmpty(lk.Author))
                    QueueLinkEnrich(n.Id, lk.Url, "");
            n.DisplayText = "";
            _store.TouchQuiet(n); _store.Save(); PushAll();
            if (!NoteLinks.HasAny(n) && string.IsNullOrWhiteSpace(n.Text)) PruneIfEmpty(n.Id);
        }
    }
}
