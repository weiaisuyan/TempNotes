using System;
using System.Collections.Generic;
using System.Text.RegularExpressions;

namespace TempNotes
{
    /// <summary>一次「链接成卡」判断的结果：成卡的 URL 列表 + 首屏标题种子。</summary>
    public class LinkScan
    {
        public List<string> Urls = new List<string>();
        public string Seed = "";
    }

    /// <summary>
    /// 链接成卡规则（2860 / 2026-12 多卡版）。桌面、网页、Android（CoreLinks.kt）三处同一套判据。
    ///
    /// 核心：只看「这次新加进来的那段内容」，链接必须是这段内容的主体：
    ///   ① 纯链接（去掉 URL 后什么都不剩）→ 成卡；
    ///   ② 分享文案（抖音/小红书/B站/X/微博/YouTube/微信…）且含有平台话术/多行/【…】/短标题+末尾链接 → 成卡；
    ///   ③ 普通正文里顺带一条链接（链接只是正文一小部分）→ 不成卡，留在正文里。
    /// </summary>
    public static class LinkCore
    {
        /// <summary>这些站点的分享文案是平台生成的，专属于分享场景。</summary>
        public static readonly string[] ShareHosts = new[]
        {
            "x.com", "twitter.com", "t.co",
            "b23.tv", "bilibili.com", "bili2233.cn",
            "v.douyin.com", "douyin.com", "iesdouyin.com",
            "xhslink.com", "xiaohongshu.com",
            "weibo.com", "weibo.cn",
            "youtube.com", "youtu.be",
            "kuaishou.com", "v.kuaishou.com",
            "mp.weixin.qq.com", "weixin.qq.com"
        };

        private static readonly Regex UrlRx = new Regex("https?://[^\\s<>\"']+", RegexOptions.IgnoreCase | RegexOptions.Compiled);
        private static readonly Regex BoilerplateRx = new Regex(
            "复制打开|复制本条信息|复制此链接|复制链接|长按复制|打开抖音|打开小红书|打开哔哩哔哩|打开bilibili|打开快手|打开微博|打开App|打开APP|App查看|app查看|查看精彩内容|点击链接|来自小红书|哔哩哔哩分享|抖音极速版|小红书笔记",
            RegexOptions.IgnoreCase | RegexOptions.Compiled);
        private static readonly char[] TrimTail = new[] { '.', ',', ';', ':', '!', '?', ')', ']', '}', '>', '"', '\'', '。', '，', '；', '：', '！', '？', '）', '】', '」', '』', '、', '…' };

        public static bool IsShareHost(string url)
        {
            try
            {
                string host = new Uri(url, UriKind.Absolute).Host.ToLowerInvariant();
                for (int i = 0; i < ShareHosts.Length; i++)
                {
                    string h = ShareHosts[i];
                    if (host == h || host.EndsWith("." + h, StringComparison.OrdinalIgnoreCase)) return true;
                }
                return false;
            }
            catch { return false; }
        }

        /// <summary>取出一段文本里的所有 http(s) 链接（去掉尾部的中英文标点）。</summary>
        public static List<string> FindUrls(string text)
        {
            var outp = new List<string>();
            if (string.IsNullOrEmpty(text)) return outp;
            foreach (Match m in UrlRx.Matches(text))
            {
                string u = m.Value.Trim().TrimEnd(TrimTail);
                if (u.Length > 8) outp.Add(u);
            }
            return outp;
        }

        /// <summary>去掉文本里这些 URL 后的剩余部分。</summary>
        private static string StripUrls(string text, List<string> urls)
        {
            string s = text ?? "";
            for (int i = 0; i < urls.Count; i++) s = s.Replace(urls[i], "");
            return s;
        }

        /// <summary>剩下的是不是「只剩标点/空白」（纯链接判定）。</summary>
        private static bool OnlyPunctuation(string s)
        {
            if (string.IsNullOrEmpty(s)) return true;
            foreach (char c in s) if (char.IsLetterOrDigit(c)) return false;
            return true;
        }

        /// <summary>
        /// 判断「新加的这段内容」该不该转成链接卡片。不成卡返回 null。
        /// </summary>
        public static LinkScan Analyze(string added)
        {
            string text = (added ?? "").Replace("\r\n", "\n").Replace('\r', '\n').Trim();
            if (text.Length == 0) return null;
            if (text.IndexOf("](http", StringComparison.OrdinalIgnoreCase) >= 0) return null;   // 用户自己写的 md 链接：别抢
            if (text.Length > 4000) return null;                                               // 超长正文里的链接：不自动拆

            List<string> urls = FindUrls(text);
            if (urls.Count == 0) return null;

            string rest = StripUrls(text, urls).Trim();
            if (OnlyPunctuation(rest))
            {
                // ① 纯链接
                var all = new LinkScan();
                AddUnique(all.Urls, urls);
                return all;
            }

            // ② 分享文案：每个链接都得是分享站点
            for (int i = 0; i < urls.Count; i++)
                if (!IsShareHost(urls[i])) return null;

            string flat = Regex.Replace(rest, "\\s+", " ").Trim();
            if (flat.Length > 180) return null;

            bool boiler = BoilerplateRx.IsMatch(rest);
            bool multiline = rest.IndexOf('\n') >= 0;
            bool bracket = rest.IndexOf('【') >= 0 && rest.IndexOf('】') >= 0;
            string tail = text.TrimEnd();
            string lastUrl = urls[urls.Count - 1];
            bool linkAtEnd = tail.EndsWith(lastUrl, StringComparison.OrdinalIgnoreCase) && flat.Length <= 80;
            if (!(boiler || multiline || bracket || linkAtEnd)) return null;

            var scan = new LinkScan();
            AddUnique(scan.Urls, urls);
            // 标题种子：链接前那段文字先按分享标题清洗；不成再退回整段去话术
            int at = text.IndexOf(urls[0], StringComparison.Ordinal);
            string before = at > 0 ? text.Substring(0, at).Trim() : "";
            string seed = "";
            if (before.Length > 0 && before.Length <= 600)
            {
                try { seed = WeChatRecord.CleanShareTitle(before, urls[0]) ?? ""; } catch { seed = ""; }
            }
            if (string.IsNullOrEmpty(seed))
            {
                seed = flat;
                if (seed.Length > 80) seed = seed.Substring(0, 80) + "…";
            }
            scan.Seed = seed.Trim();
            return scan;
        }

        private static void AddUnique(List<string> outp, List<string> src)
        {
            for (int i = 0; i < src.Count; i++)
            {
                string u = src[i];
                bool has = false;
                for (int j = 0; j < outp.Count; j++)
                    if (string.Equals(outp[j], u, StringComparison.OrdinalIgnoreCase)) { has = true; break; }
                if (!has) outp.Add(u);
            }
        }

        /// <summary>比较改前 / 改后的文本，抽出用户这一次新加的那一段（最长公共前缀 + 最长公共后缀夹出来）。</summary>
        public static string AddedPart(string oldText, string newText)
        {
            string a = oldText ?? "";
            string b = newText ?? "";
            if (b.Length == 0) return "";
            if (a.Length == 0) return b;
            int pre = 0;
            int lim = Math.Min(a.Length, b.Length);
            while (pre < lim && a[pre] == b[pre]) pre++;
            int suf = 0;
            while (suf < lim - pre && a[a.Length - 1 - suf] == b[b.Length - 1 - suf]) suf++;
            int len = b.Length - pre - suf;
            if (len <= 0) return "";
            return b.Substring(pre, len);
        }

        /// <summary>从 newText 里摘掉这次成卡用的那段（就是 oldText 和 newText 的公共前后缀拼回去），并收拾空行。</summary>
        public static string RemoveAdded(string oldText, string newText)
        {
            string a = oldText ?? "";
            string b = newText ?? "";
            if (b.Length == 0) return "";
            if (a.Length == 0) return "";
            int pre = 0;
            int lim = Math.Min(a.Length, b.Length);
            while (pre < lim && a[pre] == b[pre]) pre++;
            int suf = 0;
            while (suf < lim - pre && a[a.Length - 1 - suf] == b[b.Length - 1 - suf]) suf++;
            string outp = b.Substring(0, pre) + (suf > 0 ? b.Substring(b.Length - suf) : "");
            outp = outp.Replace("\r\n", "\n").Trim();
            while (outp.Contains("\n\n\n")) outp = outp.Replace("\n\n\n", "\n\n");
            return outp.Trim();
        }
    }
}