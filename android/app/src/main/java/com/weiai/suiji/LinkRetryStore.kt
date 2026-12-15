package com.weiai.suiji

import android.content.Context
import org.json.JSONObject

/**
 * 链接标题解析的重试状态（0.9.150）。
 *
 * 为什么落盘：以前「已试过」只记在内存——进程活着永不再试、进程重启又每张卡都试，
 * 失败也完全静默。现在每条空标题链接卡记住「第几次、下次何时、上次原因」，
 * 进程重启后接着按退避走。
 *
 * 节奏：首试 + 3 次重试（共 4 次），失败后隔 2 秒 / 15 秒 / 2 分钟；4 次都失败就暂停自动重试
 * 24 小时（到期开新一轮）。成功或永久性失败（抖音 / 404 / 页面确实无标题）不再自动试；
 * 下拉刷新、重新保存链接、断网恢复、桌面端补全会提前开新一轮（见 MainActivity）。
 */
object LinkRetryStore {
    const val MAX_TRIES = 4
    const val COOLDOWN_MS = 24 * 60 * 60 * 1000L
    private const val PREF = "suiji_link_retry"
    private const val KEY = "state"

    data class Info(
        val url: String,
        val tries: Int,
        val nextAt: Long,
        val reason: String,
        val permanent: Boolean
    )

    /** 第 tries 次失败之后要等多久。（1→2 秒，2→15 秒，3→2 分钟，4→24 小时） */
    fun delayAfter(tries: Int): Long = when (tries) {
        1 -> 2_000L
        2 -> 15_000L
        3 -> 120_000L
        else -> COOLDOWN_MS
    }

    fun load(ctx: Context): MutableMap<String, Info> {
        val out = HashMap<String, Info>()
        val raw = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, null) ?: return out
        runCatching {
            val root = JSONObject(raw)
            root.keys().forEach { id ->
                val o = root.optJSONObject(id) ?: return@forEach
                val url = o.optString("u")
                if (url.isBlank()) return@forEach
                out[id] = Info(
                    url = url,
                    tries = o.optInt("n", 0),
                    nextAt = o.optLong("t", 0L),
                    reason = o.optString("r"),
                    permanent = o.optBoolean("p", false)
                )
            }
        }
        return out
    }

    fun save(ctx: Context, map: Map<String, Info>) {
        val root = JSONObject()
        map.forEach { (id, i) ->
            root.put(id, JSONObject()
                .put("u", i.url)
                .put("n", i.tries)
                .put("t", i.nextAt)
                .put("r", i.reason)
                .put("p", i.permanent))
        }
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY, root.toString()).apply()
    }

    /** 去掉已经不存在的笔记、链接已变化或已经有标题的条目。返回是否有改动。 */
    fun prune(ctx: Context, map: MutableMap<String, Info>, live: Map<String, String?>) {
        var changed = false
        val it = map.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            val noteUrl = live[e.key]
            if (noteUrl == null || noteUrl.isBlank() || noteUrl != e.value.url) {
                it.remove()
                changed = true
            }
        }
        if (changed) save(ctx, map)
    }
}
