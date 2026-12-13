package com.weiai.suiji

import java.security.MessageDigest

/**
 * 进入 App 时的剪贴板链接识别。
 *
 * 除了 URL，还会从平台分享文案里拆出标题/作者（抖音/小红书等的「看看【作者的作品】标题」）。
 * 不保存剪贴板全文，也不在这里发任何网络请求；真正的建卡走 NotesRepo.createLink。
 */
object ClipboardLink {

    const val PREF_ENABLED = "clipboard_link_prompt"
    const val PREF_LAST_HASH = "clipboard_link_last_hash"

    /** 识别结果：链接 + 分享文案里的标题/作者（没有就为空）。 */
    data class Hit(val url: String, val title: String, val author: String)

    /** 非链接文字最多允许多少字。超过就当成「文章里夹了个链接」，不打扰。 */
    private const val MAX_EXTRA_TEXT = 40

    /** 平台分享文案的总长度上限：再长多半是整篇文章，仍然不提示。 */
    private const val MAX_SHARE_TEXT = 300

    /** 平台分享模板：抖音/小红书/微博等复制出来的整段文案。 */
    private val SHARE_MARKERS = listOf(
        "复制打开", "复制本条", "看看【", "的作品】", "打开【",
        "分享自", "点击链接", "下载客户端", "App查看", "app查看", "查看精彩内容"
    )

    /** 短链域名：几乎只出现在分享结果里，前后带文案也应该提示。 */
    private val SHARE_HOSTS = setOf("v.douyin.com", "b23.tv", "xhslink.com", "t.cn")

    private val URL_RX = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)

    /**
     * 一段文字是否是「以分享链接为主体」：只有一个链接，且带平台分享模板或落在短链域名上。
     * 用来放行抖音/小红书这类「一段文案 + 链接 + 口令」的复制结果；
     * 普通长文里夹一个链接仍然不提示（有 300 字上限，且必须有分享特征）。
     */
    private fun looksLikeShareText(text: String): Boolean {
        if (text.length > MAX_SHARE_TEXT) return false
        val urls = URL_RX.findAll(text).toList()
        if (urls.size != 1) return false
        if (SHARE_MARKERS.any { text.contains(it, ignoreCase = true) }) return true
        val host = runCatching {
            android.net.Uri.parse(urls[0].value).host?.lowercase()
        }.getOrNull()
        return host != null && host in SHARE_HOSTS
    }

    /**
     * 返回可入库的链接和分享文案里的标题/作者；不是「以链接为主体」的内容返回 null。
     * 长文里的链接、纯文本、空剪贴板都不会触发提示。
     */
    fun detect(raw: String?): Hit? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        if (!text.contains("http://", ignoreCase = true) &&
            !text.contains("https://", ignoreCase = true)
        ) return null

        // fromShare=true：社交平台的链接前文案进 seed，正好拿来当标题种子。
        val parts = LinkPreview.split(text, fromShare = true)
        val url = parts.url.trim()
        if (url.isEmpty()) return null
        if (!url.startsWith("http://", ignoreCase = true) &&
            !url.startsWith("https://", ignoreCase = true)
        ) return null

        val extra = (text.length - url.length).coerceAtLeast(0)
        if (extra > MAX_EXTRA_TEXT && !looksLikeShareText(text)) return null

        val (title, author) = parseShare(parts.seed)
        return Hit(LinkPreview.cleanUrl(url), title, author)
    }

    /** 兼容旧调用：只要 URL。 */
    fun extract(raw: String?): String? = detect(raw)?.url

    /**
     * 把「4.82 复制打开抖音，看看【作者的作品】标题…」拆成标题 + 作者。
     * 解析不出来就返回空，绝不把整段分享文案当正文塞进卡片。
     */
    private fun parseShare(raw: String): Pair<String, String> {
        var s = raw.replace(Regex("\\s+"), " ").trim()
        if (s.isEmpty()) return "" to ""
        // 开头的时长/序号：4.82 / 3.30
        s = Regex("^\\d+(?:\\.\\d+)?\\s*").replace(s, "").trim()

        // 抖音/快手/小红书：复制打开抖音，看看【作者的作品】标题
        Regex("^(?:复制打开|打开)(?:抖音|快手|小红书|B站|哔哩哔哩)[，,]\\s*看看")
            .find(s)?.let { s = s.substring(it.range.last + 1).trim() }

        // 小红书：复制本条信息，打开【小红书】App查看精彩内容！
        Regex("^复制本条信息.*?App查看精彩内容[！!]?", RegexOption.IGNORE_CASE)
            .find(s)?.let { s = s.substring(it.range.last + 1).trim() }

        // 抖音的另一种：…复制此链接，打开Dou音搜索，直接观看视频！
        Regex("复制此链接.*$")
            .find(s)?.let { s = s.substring(0, it.range.first).trim() }

        val bracket = Regex("【([^】]+?)的作品】").find(s)
        if (bracket != null) {
            val author = bracket.groupValues[1].trim()
            val title = s.substring(bracket.range.last + 1).trim().ifBlank {
                s.substring(0, bracket.range.first).trim()
            }
            return cleanTitle(title) to author
        }
        return cleanTitle(s) to ""
    }

    /** 标题去掉首尾标点、压成一行；本身就是链接时不要当标题。 */
    private fun cleanTitle(raw: String): String {
        var t = raw.replace(Regex("\\s+"), " ").trim()
        t = t.trim('…', '.', '。', ' ', ' ')
        if (t.startsWith("http://", ignoreCase = true) ||
            t.startsWith("https://", ignoreCase = true)
        ) return ""
        if (t.length > 140) t = t.take(139) + "…"
        return t
    }

    /** 同一链接在本地只提示一次。链接规范化后再算，避免 http 大小写/尾标点造成重复。 */
    fun hash(url: String): String {
        val bytes = MessageDigest.getInstance("SHA-256")
            .digest(url.trim().lowercase().toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** 给「从随记复制正文」用：自己写进剪贴板的链接不要再弹回自己。 */
    fun isLink(raw: String?): Boolean = extract(raw) != null
}
