package com.weiai.suiji

import android.text.Html
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.Charset

/**
 * 链接解析：和桌面端 LinkResolver 对齐的轻量版。
 *
 * 只抓「标题 / 作者」两件事，不抓正文全文，也不碰笔记正文。
 * 失败一律返回空，由界面回退成只显示 URL 的链接块。
 */
object LinkPreview {

    data class Parts(val body: String, val url: String, val seed: String)
    data class Resolved(val title: String = "", val author: String = "")
    /** 解析尝试的结果：带上失败原因和「值不值得自动重试」，供调用方做退避重试。 */
    data class Attempt(
        val title: String = "",
        val author: String = "",
        val retryable: Boolean = true,
        val reason: String = ""
    )

    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    private const val UA_MOBILE =
        "Mozilla/5.0 (Linux; Android 13; 2211133C Build/TKQ1.221114.001; wv) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/116.0.0.0 " +
            "Mobile Safari/537.36 MicroMessenger/8.0.49.2600(0x28003133) WeChat/arm64 Weixin NetType/WIFI Language/zh_CN"
    private const val UA_IPHONE =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 16_0 like Mac OS X) AppleWebKit/605.1.15 " +
            "(KHTML, like Gecko) Version/16.0 Mobile/15E148 Safari/604.1"
    private const val MAX_HTML_BYTES = 1024 * 1024
    private const val MAX_WECHAT_BYTES = 512 * 1024

    private val urlRx = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)

    /** 这些平台的分享文案是平台生成的，链接前那段只读，不能混进用户正文。 */
    fun isSocialHost(url: String): Boolean = runCatching {
        val h = URL(url).host.lowercase()
        h == "x.com" || h.endsWith("twitter.com") || h == "t.co" ||
            h == "b23.tv" || h.endsWith("bilibili.com") ||
            h == "v.douyin.com" || h.endsWith("douyin.com") || h.endsWith("iesdouyin.com") ||
            h.endsWith("weibo.com") || h.endsWith("weibo.cn") ||
            h == "mp.weixin.qq.com" || h == "t.cn" ||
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

    fun resolve(url: String): Attempt {
        if (url.isBlank()) return Attempt(retryable = false, reason = "blank-url")
        val host = runCatching { URL(url).host.lowercase() }.getOrDefault("")
        val p = Probe()
        return try {
            val r = when {
                host == "x.com" || host.endsWith("twitter.com") || host == "t.co" -> resolveX(url, p)
                host == "b23.tv" || host.endsWith("bilibili.com") -> resolveBilibili(url, p)
                host.endsWith("youtube.com") || host == "youtu.be" -> resolveYouTube(url, p)
                host.endsWith("weibo.com") || host.endsWith("weibo.cn") -> resolveWeibo(url, p)
                host == "mp.weixin.qq.com" -> resolveWechat(url, p)
                host == "v.douyin.com" || host.endsWith("douyin.com") ||
                    host.endsWith("iesdouyin.com") -> {
                    // 抖音按设计不做无意义的网络请求，标题来自分享文案；纯链接卡不重试。
                    p.note("skip-douyin", false)
                    Resolved()
                }
                else -> fetchGenericTitle(url, p)
            }
            if (r.title.isNotBlank() || r.author.isNotBlank()) {
                Attempt(title = r.title, author = r.author, retryable = false, reason = "")
            } else {
                // 所有请求都正常返回但没拿到内容：对社交平台按临时空结果处理，留重试机会。
                if (p.parts.isEmpty()) p.note("empty", true)
                Attempt(retryable = !p.allPermanent, reason = p.reason())
            }
        } catch (t: Throwable) {
            Attempt(retryable = true, reason = "err:" + t.javaClass.simpleName)
        }
    }

    /** 一次尝试里各请求的失败记录。allPermanent 保持 true 表示全是永久性失败（404/无标题）。 */
    private class Probe {
        val parts = ArrayList<String>(3)
        var allPermanent = true
        fun note(msg: String, retryable: Boolean) {
            if (parts.size < 4) parts.add(msg)
            if (retryable) allPermanent = false
        }
        fun reason(): String = parts.joinToString(";")
    }

    private fun resolveX(url: String, p: Probe): Resolved {
        // 手机网络经常连不上 X 自己的 oEmbed；先走第三方只读镜像，失败再回退官方。
        val id = Regex("""/status(?:es)?/(\d+)""").find(url)?.groupValues?.get(1)
        if (!id.isNullOrBlank()) {
            val fx = httpGet("https://api.fxtwitter.com/status/$id", 4500, probe = p)
            val tweet = runCatching { JSONObject(fx.orEmpty()).optJSONObject("tweet") }.getOrNull()
            if (tweet != null) {
                val title = tweetText(tweet.optString("text"))
                val author = prefixAt(tweet.optJSONObject("author")?.optString("screen_name").orEmpty())
                if (title.isNotBlank() || author.isNotBlank()) return Resolved(title, author)
            }
        }

        val api = "https://publish.twitter.com/oembed?url=" + URLEncoder.encode(url, "UTF-8")
        val json = httpGet(api, 5000, probe = p) ?: return Resolved()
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

    private fun resolveBilibili(url: String, p: Probe): Resolved {
        val bv = Regex("""BV[0-9A-Za-z]{10}""").find(url)?.value ?: return fetchGenericTitle(url, p)
        val json = httpGet("https://api.bilibili.com/x/web-interface/view?bvid=$bv", 4500, probe = p)
            ?: return Resolved()
        val data = JSONObject(json).optJSONObject("data") ?: return Resolved()
        return Resolved(
            title = cleanTitle(data.optString("title")),
            author = cleanTitle(data.optJSONObject("owner")?.optString("name").orEmpty())
        )
    }

    private fun resolveYouTube(url: String, p: Probe): Resolved {
        val api = "https://www.youtube.com/oembed?format=json&url=" + URLEncoder.encode(url, "UTF-8")
        val json = httpGet(api, 4500, probe = p) ?: return Resolved()
        val obj = JSONObject(json)
        return Resolved(
            title = cleanTitle(obj.optString("title")),
            author = cleanTitle(obj.optString("author_name"))
        )
    }

    private fun resolveWeibo(url: String, p: Probe): Resolved {
        val id = weiboStatusId(url) ?: return fetchGenericTitle(url, p)
        val json = httpGet(
            "https://m.weibo.cn/statuses/show?id=$id",
            5000,
            headers = mapOf(
                "User-Agent" to UA_IPHONE,
                "Accept" to "application/json, text/plain, */*",
                "Referer" to "https://m.weibo.cn/",
                "X-Requested-With" to "XMLHttpRequest",
                "MWeibo-Pwa" to "1"
            ),
            probe = p
        ) ?: return fetchGenericTitle(url, p)
        val o = runCatching { JSONObject(json) }.getOrNull()
        if (o == null || o.optInt("ok", 0) != 1) return fetchGenericTitle(url, p)
        val data = o.optJSONObject("data") ?: return fetchGenericTitle(url, p)
        val text = oneLine(htmlToText(data.optString("text")))
        val user = data.optJSONObject("user")?.optString("screen_name").orEmpty()
        if (text.isBlank()) return Resolved(author = prefixAt(user))
        return Resolved(
            title = if (text.length > 110) text.take(110) + "…" else text,
            author = prefixAt(user)
        )
    }

    /** 微博 URL 里有两段长数字：用户 ID 和正文 ID。只认最后一段数字，别拿用户 ID 查正文。 */
    private fun weiboStatusId(url: String): String? {
        val segs = runCatching { android.net.Uri.parse(url).pathSegments }.getOrNull() ?: return null
        for (i in segs.indices) {
            val s = segs[i]
            if ((s == "status" || s == "detail") && i + 1 < segs.size) {
                val id = segs[i + 1].trim()
                if (id.matches(Regex("[0-9A-Za-z]+"))) return id
            }
        }
        val last = segs.lastOrNull()?.trim().orEmpty()
        if (segs.size >= 2 && last.length >= 10 && last.all(Char::isDigit)) return last
        return null
    }

    /** 微信公众号：页面约 4MB，但标题在开头 20KB 左右，只读前 512KB 就够。 */
    /**
     * 抖音没有可匿名访问的标题接口：
     *  - 短链跳到 iesdouyin 分享页，SSR 的 `_ROUTER_DATA` 里没有 desc/nickname；
     *  - 再跳到 www.douyin.com 是 404；
     *  - aweme detail 接口被 ArgusSecurityPlugin 挡住（403 Uifid Not Found）。
     * 所以 resolve() 里对抖音不做无意义的网络请求，标题/作者由分享文案在 ClipboardLink 里带进来，
     * 作为 fallback 写进链接卡；纯链接没有文案时卡片就只显示 URL。
     */
    private fun resolveWechat(url: String, p: Probe): Resolved {
        val html = httpGet(
            url,
            7000,
            headers = mapOf(
                "User-Agent" to UA_MOBILE,
                "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                "Referer" to "https://mp.weixin.qq.com/"
            ),
            maxBytes = MAX_WECHAT_BYTES,
            probe = p
        ) ?: return Resolved()
        if (looksBlocked(html)) return Resolved()
        val title = firstNonBlank(
            metaContent(html, "og:title"),
            metaContent(html, "twitter:title"),
            jsVar(html, "msg_title"),
            htmlTitle(html)
        )
        val author = firstNonBlank(
            metaContent(html, "author"),
            attrValue(html, "data-nickname"),
            jsVar(html, "nickname")
        )
        if (title.isBlank()) return fetchGenericTitle(url, p)
        return Resolved(
            title = truncate(cleanTitle(title), 140),
            author = cleanTitle(author)
        )
    }

    private fun fetchGenericTitle(url: String, p: Probe): Resolved {
        val html = httpGet(url, 4500, probe = p) ?: return Resolved()
        val title = firstNonBlank(
            metaContent(html, "og:title"),
            metaContent(html, "twitter:title"),
            htmlTitle(html),
            metaContent(html, "og:description")
        )
        if (title.isBlank()) {
            // 页面正常打开但确实没有标题：重试也不会变，标成永久性失败。
            p.note("no-title", false)
            return Resolved()
        }
        return Resolved(title = truncate(cleanTitle(title), 140))
    }

    private fun metaContent(html: String, key: String): String {
        val k = Regex.escape(key)
        val a = Regex(
            """<meta[^>]+(?:property|name)\s*=\s*["']$k["'][^>]+content\s*=\s*["']([^"']*)["']""",
            RegexOption.IGNORE_CASE
        ).find(html)?.groupValues?.get(1)
        if (!a.isNullOrBlank()) return a
        return Regex(
            """<meta[^>]+content\s*=\s*["']([^"']*)["'][^>]+(?:property|name)\s*=\s*["']$k["']""",
            RegexOption.IGNORE_CASE
        ).find(html)?.groupValues?.get(1).orEmpty()
    }

    private fun jsVar(html: String, name: String): String =
        Regex(
            """(?:var\s+|window\.)?${Regex.escape(name)}\s*=\s*['"]([^'"]*)['"]""",
            RegexOption.IGNORE_CASE
        ).find(html)?.groupValues?.get(1).orEmpty()

    private fun attrValue(html: String, name: String): String =
        Regex(
            """\b${Regex.escape(name)}\s*=\s*["']([^"']*)["']""",
            RegexOption.IGNORE_CASE
        ).find(html)?.groupValues?.get(1).orEmpty()

    private fun htmlTitle(html: String): String =
        Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(html)?.groupValues?.get(1).orEmpty()

    private fun firstNonBlank(vararg values: String): String = values.firstOrNull { it.isNotBlank() } ?: ""

    private fun truncate(s: String, max: Int): String =
        if (s.length > max) s.take(max) + "…" else s

    private fun looksBlocked(html: String): Boolean =
        listOf("环境异常", "访问过于频繁", "请输入验证码").any {
            html.contains(it, ignoreCase = true)
        }

    private fun httpGet(
        url: String,
        timeoutMs: Int,
        headers: Map<String, String> = emptyMap(),
        maxBytes: Int = MAX_HTML_BYTES,
        probe: Probe? = null
    ): String? {
        var conn: HttpURLConnection? = null
        return try {
            val c = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept", "text/html,application/json;q=0.9,*/*;q=0.8")
                setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            conn = c
            val code = c.responseCode
            if (code !in 200..299) {
                // 404/410/400/405 是内容层面的永久失败，其余（429/5xx/403 风控等）还有重试价值。
                val permanent = code == 400 || code == 404 || code == 405 || code == 410
                probe?.note("http$code", !permanent)
                null
            } else {
                val bytes = c.inputStream.use { readAtMost(it, maxBytes) }
                decodeBody(bytes, c.contentType)
            }
        } catch (t: Throwable) {
            probe?.note("io:" + t.javaClass.simpleName, true)
            null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun readAtMost(input: InputStream, maxBytes: Int): ByteArray {
        val limit = maxBytes.coerceAtLeast(4096)
        val out = ByteArrayOutputStream(minOf(limit, 64 * 1024))
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (total < limit) {
            val n = input.read(buf, 0, minOf(buf.size, limit - total))
            if (n <= 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    /** 页面声明的 charset 优先；微信文章实测 UTF-8 字段在开头，读前 512KB 即可。 */
    private fun decodeBody(bytes: ByteArray, contentType: String?): String {
        val head = bytes.copyOfRange(0, minOf(bytes.size, 2048)).toString(Charsets.ISO_8859_1)
        val charsetName =
            Regex("""charset\s*=\s*["']?([A-Za-z0-9._-]+)""", RegexOption.IGNORE_CASE)
                .find(contentType.orEmpty())?.groupValues?.get(1)
                ?: Regex("""<meta[^>]+charset\s*=\s*["']?([A-Za-z0-9._-]+)""", RegexOption.IGNORE_CASE)
                    .find(head)?.groupValues?.get(1)
        val charset = runCatching { Charset.forName(charsetName ?: "UTF-8") }
            .getOrDefault(Charsets.UTF_8)
        return bytes.toString(charset)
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
