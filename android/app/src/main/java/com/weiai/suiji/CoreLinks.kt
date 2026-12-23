package com.weiai.suiji

/**
 * 链接成卡规则（2860 / 2026-12 多卡版）。与桌面端 Core/LinkCore.cs、网页 app.js 同一套判据。
 *
 * 核心：只看「这次新加进来的那段内容」，链接必须是这段内容的主体：
 *   ① 纯链接（去掉 URL 后什么都不剩）→ 成卡；
 *   ② 分享文案（抖音/小红书/B站/X/微博/YouTube/微信…）且含平台话术/多行/【…】/短标题+末尾链接 → 成卡；
 *   ③ 普通正文里顺带一条链接（链接只是正文一小部分）→ 不成卡，留在正文里。
 */
object CoreLinks {

    private val SHARE_HOSTS = listOf(
        "x.com", "twitter.com", "t.co",
        "b23.tv", "bilibili.com", "bili2233.cn",
        "v.douyin.com", "douyin.com", "iesdouyin.com",
        "xhslink.com", "xiaohongshu.com",
        "weibo.com", "weibo.cn",
        "youtube.com", "youtu.be",
        "kuaishou.com", "v.kuaishou.com",
        "mp.weixin.qq.com", "weixin.qq.com"
    )

    private val URL_RX = Regex("https?://[^\\s<>\"']+", RegexOption.IGNORE_CASE)
    private val BOILER_RX = Regex(
        "复制打开|复制本条信息|复制此链接|复制链接|长按复制|打开抖音|打开小红书|打开哔哩哔哩|打开bilibili|打开快手|打开微博|打开App|打开APP|App查看|app查看|查看精彩内容|点击链接|来自小红书|哔哩哔哩分享|抖音极速版|小红书笔记",
        RegexOption.IGNORE_CASE
    )
    private const val TRIM_TAIL = ".,;:!?)]}>\"'。，；：！？）】」』、…"

    /** 这些站点的分享文案是平台生成的，专属于分享场景。 */
    fun isShareHost(url: String): Boolean {
        val h = runCatching { java.net.URI(url.trim()).host?.lowercase().orEmpty() }.getOrDefault("")
            .ifBlank { runCatching { android.net.Uri.parse(url).host?.lowercase().orEmpty() }.getOrDefault("") }
        if (h.isBlank()) return false
        return SHARE_HOSTS.any { h == it || h.endsWith("." + it) }
    }

    /** 取出一段文本里的所有 http(s) 链接（去掉尾部的中英文标点）。 */
    fun findUrls(text: String): List<String> {
        val out = ArrayList<String>()
        for (m in URL_RX.findAll(text)) {
            val u = m.value.trim().trimEnd { it in TRIM_TAIL }
            if (u.length > 8 && out.none { it.equals(u, true) }) out.add(u)
        }
        return out
    }

    data class Scan(val urls: List<String>, val seed: String)

    /** 判断「新加的这段内容」该不该转成链接卡片。不成卡返回 null。 */
    fun analyze(added: String): Scan? {
        val text = added.replace("\r\n", "\n").replace('\r', '\n').trim()
        if (text.isEmpty()) return null
        if (text.contains("](http", ignoreCase = true)) return null   // 用户自己写的 md 链接：别抢
        if (text.length > 4000) return null                           // 超长正文里的链接：不自动拆

        val urls = findUrls(text)
        if (urls.isEmpty()) return null

        var rest = text
        for (u in urls) rest = rest.replace(u, "")
        rest = rest.trim()
        // ① 纯链接
        if (rest.none { it.isLetterOrDigit() }) return Scan(urls, "")

        // ② 分享文案：每个链接都得是分享站点
        if (urls.any { !isShareHost(it) }) return null
        val flat = rest.replace(Regex("\\s+"), " ").trim()
        if (flat.length > 180) return null

        val boiler = BOILER_RX.containsMatchIn(rest)
        val multiline = rest.contains('\n')
        val bracket = rest.contains('【') && rest.contains('】')
        val tail = text.trimEnd()
        val lastUrl = urls.last()
        val linkAtEnd = tail.endsWith(lastUrl, ignoreCase = true) && flat.length <= 80
        if (!(boiler || multiline || bracket || linkAtEnd)) return null

        // 标题种子：链接前那段文字（清成一行，最多 60 字）；没有就用整段去话术
        val at = text.indexOf(urls[0])
        val before = if (at > 0) text.substring(0, at).trim() else ""
        var seed = if (before.isNotEmpty() && before.length <= 600) before.replace(Regex("\\s+"), " ").trim() else ""
        if (seed.isEmpty()) seed = flat
        if (seed.length > 60) seed = seed.take(60) + "…"
        return Scan(urls, seed)
    }

    /** 比较改前 / 改后的文本，抽出用户这一次新加的那一段（最长公共前缀 + 最长公共后缀夹出来）。 */
    fun addedPart(oldText: String, newText: String): String {
        val a = oldText
        val b = newText
        if (b.isEmpty()) return ""
        if (a.isEmpty()) return b
        var pre = 0
        val lim = minOf(a.length, b.length)
        while (pre < lim && a[pre] == b[pre]) pre++
        var suf = 0
        while (suf < lim - pre && a[a.length - 1 - suf] == b[b.length - 1 - suf]) suf++
        val len = b.length - pre - suf
        if (len <= 0) return ""
        return b.substring(pre, pre + len)
    }

    /** 从 newText 里摘掉这次成卡用的那段（公共前后缀拼回去），并收拾空行。 */
    fun removeAdded(oldText: String, newText: String): String {
        val a = oldText
        val b = newText
        if (a.isEmpty() || b.isEmpty()) return ""
        var pre = 0
        val lim = minOf(a.length, b.length)
        while (pre < lim && a[pre] == b[pre]) pre++
        var suf = 0
        while (suf < lim - pre && a[a.length - 1 - suf] == b[b.length - 1 - suf]) suf++
        var outp = b.substring(0, pre) + if (suf > 0) b.substring(b.length - suf) else ""
        outp = outp.replace("\r\n", "\n").trim()
        while (outp.contains("\n\n\n")) outp = outp.replace("\n\n\n", "\n\n")
        return outp.trim()
    }

    /**
     * 编辑保存时算「这次新加的文本 + 要加进来的链接卡」。
     * 返回 null 表示这次没有成卡；否则返回 Pair(去掉成卡段后的正文, 新链接列表)。
     */
    fun fromEdit(oldText: String, newText: String): Pair<String, List<String>>? {
        val added = addedPart(oldText, newText)
        val scan = analyze(added) ?: return null
        return Pair(removeAdded(oldText, newText), scan.urls)
    }
}