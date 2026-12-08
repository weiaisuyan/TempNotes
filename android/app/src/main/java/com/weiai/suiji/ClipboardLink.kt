package com.weiai.suiji

import java.security.MessageDigest

/**
 * 进入 App 时的剪贴板链接识别。
 *
 * 只做三件事：判断是不是一条链接、把 URL 规范化、算一个稳定的短指纹。
 * 不保存剪贴板全文，也不在这里发任何网络请求；真正的建卡走 NotesRepo.createLink。
 */
object ClipboardLink {

    const val PREF_ENABLED = "clipboard_link_prompt"
    const val PREF_LAST_HASH = "clipboard_link_last_hash"

    /** 非链接文字最多允许多少字。超过就当成「文章里夹了个链接」，不打扰。 */
    private const val MAX_EXTRA_TEXT = 40

    /**
     * 返回可入库的链接；不是「以链接为主体」的内容返回 null。
     * 长文里的链接、纯文本、空剪贴板都不会触发提示。
     */
    fun extract(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        if (!text.contains("http://", ignoreCase = true) &&
            !text.contains("https://", ignoreCase = true)
        ) return null

        val parts = LinkPreview.split(text, fromShare = false)
        val url = parts.url.trim()
        if (url.isEmpty()) return null
        if (!url.startsWith("http://", ignoreCase = true) &&
            !url.startsWith("https://", ignoreCase = true)
        ) return null

        val extra = (text.length - url.length).coerceAtLeast(0)
        if (extra > MAX_EXTRA_TEXT) return null

        return LinkPreview.cleanUrl(url)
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
