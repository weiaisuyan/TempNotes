package com.weiai.suiji

import android.text.Html
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 链接解析：和桌面端 LinkResolver 对齐的轻量版。
 *
 * 只抓「标题 / 作者」两件事，不抓正文全文，也不碰笔记正文。
 * 失败一律返回空，由界面回退成只显示 URL 的链接块。
 */
object LinkPreview {

    data class Parts(val body: String, val url: String, val seed: String)
    data class Resolved(val title: String = "", val author: String = "")

    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    private val urlRx = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)

    /** 这些平台的分享文案是平台生成的，链接前那段只读，不能混进用户正文。 */
    fun isSocialHost(url: String): Boolean = runCatching {
        val h = URL(url).host.lowercase()
        h == "x.com" || h.endsWith("twitter.com") || h == "t.co" ||
            h == "b23.tv" || h.endsWith("bilibili.com") ||
            h == "v.douyin.com" || h.endsWith("douyin.com") || h.endsWith("iesdouyin.com") ||
            h.endsWith("weibo.com") || h.endsWith("weibo.cn") ||
            h.endsWith("youtube.com") || h == "youtu.be"
    }.getOrDefault(false)

    fun cleanUrl(url: String): String {
        val u = url.trim()
        return runCatching {
            val uri = android.net.Uri.parse(u)
            val host = uri.host?.lowercase().orEmpty()
            if (host == "x.com" || host.endsWith("twitter.com")) {
                uri.buildUpon().clearQuery().build().toString()
            } else u
        }.getOrDefault(u)
    }

    /**
     * 把一段分享文本拆成「正文 / 链接 / 首屏标题种子」。
     * fromShare=true 时，社交平台的链接前文案一律进 seed（只读），正文留空。
     */
    fun split(text: String, fromShare: Boolean): Parts {
        val raw = text.trim()
        val m = urlRx.find(raw) ?: return Parts(raw, "", "")
        var url = m.value.trimEnd('.', ',', ';', '!', '?', '，', '。', '；', '！', '、', '）', ')', ']', '}')
        url = cleanUrl(url)
        val before = raw.substring(0, m.range.first).trim()
        val after = raw.substring(m.range.last + 1).trim()
        val social = isSocialHost(url)
        val seed = if (social && before.isNotBlank() && !isUrlText(before) &&
            (fromShare || before.length >= 12 || before.contains('\n')))
            before.replace(Regex("\\s+"), " ").trim() else ""
        val body = if (seed.isNotBlank()) after else listOf(before, after)
            .filter { it.isNotBlank() && !isUrlText(it) }.joinToString("\n")
        return Parts(body.trim(), url, seed)
    }

    /** 分享文案里经常先贴一个短链，再贴目标链；URL 本身不能当成解析标题。 */
    private fun isUrlText(s: String): Boolean {
        val t = s.trim()
        return t.startsWith("http://", true) || t.startsWith("https://", true)
    }

    fun resolve(url: String): Resolved {
        if (url.isBlank()) return Resolved()
        val host = runCatching { URL(url).host.lowercase() }.getOrDefault("")
        return runCatching {
            when {
                host == "x.com" || host.endsWith("twitter.com") || host == "t.co" -> resolveX(url)
                host == "b23.tv" || host.endsWith("bilibili.com") -> resolveBilibili(url)
                host.endsWith("youtube.com") || host == "youtu.be" -> resolveYouTube(url)
                host.endsWith("weibo.com") || host.endsWith("weibo.cn") -> resolveWeibo(url)
                else -> Resolved(title = fetchGenericTitle(url))
            }
        }.getOrDefault(Resolved())
    }

    private fun resolveX(url: String): Resolved {
        // 手机网络经常连不上 X 自己的 oEmbed；先走第三方只读镜像，失败再回退官方。
        val id = Regex("""/status(?:es)?/(\d+)""").find(url)?.groupValues?.get(1)
        if (!id.isNullOrBlank()) {
            val fx = httpGet("https://api.fxtwitter.com/status/$id", 4500)
            val tweet = runCatching { JSONObject(fx.orEmpty()).optJSONObject("tweet") }.getOrNull()
            if (tweet != null) {
                val title = tweetText(tweet.optString("text"))
                val author = prefixAt(tweet.optJSONObject("author")?.optString("screen_name").orEmpty())
                if (title.isNotBlank() || author.isNotBlank()) return Resolved(title, author)
            }
        }

        val api = "https://publish.twitter.com/oembed?url=" + URLEncoder.encode(url, "UTF-8")
        val json = httpGet(api, 5000) ?: return Resolved()
        val obj = JSONObject(json)
        val author = obj.optString("author_name").trim()
        val html = obj.optString("html")
        if (html.isBlank()) return Resolved(author = prefixAt(author))
        var text = htmlToText(html.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), " "))
        val cut = text.indexOf('—')
        if (cut > 0) text = text.substring(0, cut)
        return Resolved(tweetText(text), prefixAt(author))
    }

    private fun tweetText(raw: String): String {
        var text = oneLine(raw)
        if (text.length > 110) text = text.take(110) + "…"
        return text
    }

    private fun resolveBilibili(url: String): Resolved {
        val bv = Regex("""BV[0-9A-Za-z]{10}""").find(url)?.value ?: return Resolved(title = fetchGenericTitle(url))
        val json = httpGet("https://api.bilibili.com/x/web-interface/view?bvid=$bv", 4500)
            ?: return Resolved()
        val data = JSONObject(json).optJSONObject("data") ?: return Resolved()
        return Resolved(
            title = cleanTitle(data.optString("title")),
            author = cleanTitle(data.optJSONObject("owner")?.optString("name").orEmpty())
        )
    }

    private fun resolveYouTube(url: String): Resolved {
        val api = "https://www.youtube.com/oembed?format=json&url=" + URLEncoder.encode(url, "UTF-8")
        val json = httpGet(api, 4500) ?: return Resolved()
        val obj = JSONObject(json)
        return Resolved(
            title = cleanTitle(obj.optString("title")),
            author = cleanTitle(obj.optString("author_name"))
        )
    }

    private fun resolveWeibo(url: String): Resolved {
        val id = Regex("""/(\d{10,})""").find(url)?.groupValues?.get(1) ?: return Resolved()
        val json = httpGet("https://m.weibo.cn/statuses/show?id=$id", 5000) ?: return Resolved()
        val o = JSONObject(json)
        val data = o.optJSONObject("data") ?: return Resolved()
        val text = oneLine(htmlToText(data.optString("text")))
        val user = data.optJSONObject("user")?.optString("screen_name").orEmpty()
        return Resolved(
            title = if (text.length > 110) text.take(110) + "…" else text,
            author = prefixAt(user)
        )
    }

    private fun fetchGenericTitle(url: String): String {
        val html = httpGet(url, 4500) ?: return ""
        val patterns = listOf(
            Regex("""<meta[^>]+(?:property|name)\s*=\s*["']og:title["'][^>]+content\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""<meta[^>]+content\s*=\s*["']([^"']+)["'][^>]+(?:property|name)\s*=\s*["']og:title["']""", RegexOption.IGNORE_CASE),
            Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        )
        for (p in patterns) {
            val m = p.find(html) ?: continue
            val t = cleanTitle(htmlToText(m.groupValues[1]))
            if (t.isNotBlank()) return if (t.length > 140) t.take(140) + "…" else t
        }
        return ""
    }

    private fun httpGet(url: String, timeoutMs: Int): String? {
        var conn: HttpURLConnection? = null
        return runCatching {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            }
            val code = conn!!.responseCode
            if (code !in 200..299) return null
            conn!!.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull().also { runCatching { conn?.disconnect() } }
    }

    private fun htmlToText(s: String): String =
        runCatching { Html.fromHtml(s, Html.FROM_HTML_MODE_LEGACY).toString() }.getOrDefault(s)

    private fun cleanTitle(s: String): String = oneLine(htmlToText(s).replace("**", "＊"))

    private fun oneLine(s: String): String = Regex("\\s+").replace(s, " ").trim()

    private fun prefixAt(name: String): String {
        val n = name.trim()
        if (n.isBlank()) return ""
        return if (n.startsWith("@")) n else "@$n"
    }
}
