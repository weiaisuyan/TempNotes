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
    public partial class Bridge
    {
        /// <summary>
        /// 输入框草稿：文字 + 占位附件。
        /// 拖进来的文件先落草稿目录（本机私有），按 Enter 才建待办、把实体挪进 blobs\&lt;noteId&gt;\。
        /// 这样程序关掉内容不丢，也不会像旧行为那样「一松手就生成一条待办」。
        /// </summary>
        private readonly DraftStore _draft = new DraftStore();
        private string _lastDraftJson;

        /// <summary>
        /// 草稿域命令。命中返回 true，由 Handle() 收工；不是本组返回 false。
        /// </summary>
        private bool HandleDraftCommand(string cmd, string[] p, string raw)
        {
            if (cmd == "draftget")
            {
                PushDraft(true);
                return true;
            }

            if (cmd == "drafttext")
            {
                // drafttext|urlencoded 文本 —— 前端 300ms 防抖后发，打字即落盘
                _draft.SetText(p.Length > 1 ? Uri.UnescapeDataString(p[1]) : "");
                return true;
            }

            if (cmd == "draftorder")
            {
                // draftorder|id1,id2,…  —— 占位附件拖动排序后的顺序
                if (p.Length > 1 && !string.IsNullOrEmpty(p[1]))
                {
                    var ids = p[1].Split(new[] { ',' }, StringSplitOptions.RemoveEmptyEntries)
                        .Select(s => s.Trim()).Where(s => s.Length > 0).ToList();
                    _draft.Reorder(ids);
                }
                return true;
            }

            if (cmd == "draftdel")
            {
                // draftdel|附件id —— 从草稿里删掉一个占位（只动草稿目录，不碰任何待办）
                if (p.Length > 1) DraftRemove(p[1], true);
                return true;
            }

            if (cmd == "draftclear")
            {
                // draftclear —— 用户点「清除」：文字与占位一起清
                var gone = _draft.Clear();
                foreach (var a in gone) DropDraftThumb(a.Id);
                PushDraft(true);
                return true;
            }

            if (cmd == "adddraft")
            {
                // adddraft|优先级颜色(可空)|urlencoded 文本
                DraftCommit(p);
                return true;
            }

            return false;
        }

        // ---------------- 回推 ----------------

        [DataContract]
        private class DraftDto
        {
            [DataMember(Name = "text", Order = 0)] public string text { get; set; }
            [DataMember(Name = "atts", Order = 1)] public List<DraftAttDto> atts { get; set; }
        }

        [DataContract]
        private class DraftAttDto
        {
            [DataMember(Name = "id", Order = 0)] public string id { get; set; }
            [DataMember(Name = "kind", Order = 1)] public string kind { get; set; }
            [DataMember(Name = "name", Order = 2)] public string name { get; set; }
            [DataMember(Name = "size", Order = 3)] public long size { get; set; }
            [DataMember(Name = "thumb", Order = 4)] public string thumb { get; set; }
            [DataMember(Name = "fileIcon", Order = 5)] public string fileIcon { get; set; }
        }

        /// <summary>把草稿推给页面。force=false 时内容没变就不重复发（避免打断正在进行的拖动）。</summary>
        private void PushDraft(bool force)
        {
            string json = DraftJson();
            if (!force && json == _lastDraftJson) return;
            _lastDraftJson = json;
            try { _eval("window.api.setDraft&&window.api.setDraft(" + json + ");"); } catch { }
        }

        private string DraftJson()
        {
            var atts = _draft.Snapshot();
            var dto = new DraftDto
            {
                text = _draft.SnapshotText(),
                atts = new List<DraftAttDto>()
            };
            foreach (var d in atts)
            {
                // 缩略图/图标复用真附件那一套：id 相同，缓存文件名就是 <id>_v2.png / ico_v3_<id>.png，
                // 提交时附件 id 原样保留，缩略图不用重新生成。
                var probe = new Attachment
                {
                    Id = d.Id,
                    Kind = d.Kind,
                    OrigName = d.Name,
                    StoredPath = d.StoredPath,
                    Size = d.Size
                };
                bool wantsThumb = d.Kind == "image" || d.Kind == "video";
                string thumb = ThumbUrl(probe);
                if (string.IsNullOrEmpty(thumb) && wantsThumb) QueueThumb(probe);
                string icon = "";
                if (string.IsNullOrEmpty(thumb) && !wantsThumb && !ForceBadgeExt(d.Name))
                    icon = QueuedFileIcon(probe);
                dto.atts.Add(new DraftAttDto
                {
                    id = d.Id,
                    kind = d.Kind,
                    name = d.Name,
                    size = d.Size,
                    thumb = thumb,
                    fileIcon = icon
                });
            }

            var ser = new DataContractJsonSerializer(typeof(DraftDto));
            using (var ms = new MemoryStream())
            {
                ser.WriteObject(ms, dto);
                return Encoding.UTF8.GetString(ms.ToArray());
            }
        }

        // ---------------- 增删 ----------------

        /// <summary>分片收完之后挂进草稿（UpEnd 的 __draft__ 分支调这里）。</summary>
        private void DraftAttach(Upload u)
        {
            var a = _draft.AddFile(u.Name, GuessKind(u.Name), u.Got, u.TempPath);
            if (a == null)
            {
                try { if (File.Exists(u.TempPath)) File.Delete(u.TempPath); } catch { }
                string why = _draft.Count >= DraftStore.MaxAtts
                    ? ("输入框里最多放 " + DraftStore.MaxAtts + " 个附件")
                    : "加入草稿失败";
                _log("草稿附件失败 " + u.Name + " : " + why);
                try { _eval("window.api.upFail&&window.api.upFail('" + Js(u.Token) + "','" + Js(why) + "');"); } catch { }
                PushDraft(true);
                return;
            }

            // 后台生成缩略图 / 系统图标（复用真附件管线，完成后 setAttThumb 只换这一格）
            var probe = new Attachment
            {
                Id = a.Id,
                Kind = a.Kind,
                OrigName = a.Name,
                StoredPath = a.StoredPath,
                Size = a.Size
            };
            if (a.Kind == "image" || a.Kind == "video") QueueThumb(probe);
            else if (!ForceBadgeExt(a.Name)) QueueFileIcon(probe);
            _log("草稿附件 " + a.Name + " " + (a.Size / 1048576.0).ToString("0.0") + "MB");
            try { _eval("window.api.upDone&&window.api.upDone('" + Js(u.Token) + "','" + a.Id + "');"); } catch { }
            PushDraft(true);
        }

        private void DraftRemove(string attId, bool push)
        {
            var a = _draft.Remove(attId);
            if (a == null) return;
            DropDraftThumb(a.Id);
            _log("草稿移除 " + a.Name);
            if (push) PushDraft(true);
        }

        /// <summary>删草稿配套的两份缓存（缩略图 + 系统图标）。</summary>
        private void DropDraftThumb(string attId)
        {
            if (string.IsNullOrEmpty(attId)) return;
            try { string p = Path.Combine(_store.ThumbDir, attId + "_v2.png"); if (File.Exists(p)) File.Delete(p); } catch { }
            try { string p = Path.Combine(_store.ThumbDir, "ico_v3_" + attId + ".png"); if (File.Exists(p)) File.Delete(p); } catch { }
            lock (_thumbLock) { _thumbQueued.Remove(attId); }
            lock (_iconLock) { _iconQueued.Remove(attId); }
        }

        // ---------------- 提交 ----------------

        /// <summary>
        /// 按 Enter：草稿 → 一条真待办。
        /// 附件 id 原样保留（缩略图缓存直接复用），实体从草稿目录搬进 blobs\&lt;noteId&gt;\。
        /// 搬失败的文件留在草稿里，只提示，不静默丢。
        /// </summary>
        private void DraftCommit(string[] p)
        {
            string prio = p.Length > 1 ? p[1] : "";
            string text = p.Length > 2 ? Uri.UnescapeDataString(p[2]) : _draft.SnapshotText();
            var atts = _draft.Snapshot();
            if (atts.Count == 0 && string.IsNullOrWhiteSpace(text))
            {
                PushDraft(true);
                return;
            }

            Note note = _store.AddNote(text, prio);
            // 和 add 一样：单条分享文本当场拆成「正文 + 链接卡」
            TryMakeLinkCard(note);

            if (note.Attachments == null) note.Attachments = new List<Attachment>();
            List<string> movedIds;
            string lastErr;
            var moved = _draft.CommitTo(note.Id, _store.BlobDir, out movedIds, out lastErr);
            note.Attachments.AddRange(moved);
            int ok = moved.Count;

            _store.TouchQuiet(note);
            _store.Save();

            // 全部搬走才清草稿；有失败的就只清成功的那些，剩下的留在输入框里继续可见
            if (ok == atts.Count)
            {
                _draft.ClearAfterCommit();
            }
            else
            {
                // 搬成功的那些已经挂到待办上了：只清草稿记录，**不能删缩略图**，
                // 否则卡片上那格会变成空白（今天实测到的严重 bug）。
                foreach (var id in movedIds) _draft.Forget(id);
            }

            PushAll();
            PushDraft(true);
            if (ok > 0) Hint(ok > 1 ? ("已新建，带 " + ok + " 个文件") : "已新建，带 1 个文件");
            if (ok < atts.Count && !string.IsNullOrEmpty(lastErr)) Hint("有文件没搬成功，还留在输入框里");
            if (ok == 0 && atts.Count == 0 && string.IsNullOrWhiteSpace(text)) PruneIfEmpty(note.Id);
            try { _eval("window.api.draftCommitted&&window.api.draftCommitted('" + Js(note.Id) + "');"); } catch { }
        }

        /// <summary>这些扩展名在页面上走「扩展名色块」，不去抽系统白纸图标（和前端 FORCE_BADGE 对齐）。</summary>
        private static bool ForceBadgeExt(string name)
        {
            string e = (Path.GetExtension(name ?? "") ?? "").TrimStart('.').ToLowerInvariant();
            switch (e)
            {
                case "apk": case "exe": case "msi": case "zip": case "rar":
                case "7z": case "tar": case "gz": case "dmg":
                    return true;
                default:
                    return false;
            }
        }
    }
}
