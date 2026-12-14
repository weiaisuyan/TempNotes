package com.weiai.suiji

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 「拖动排序」的持久队列。
 *
 * 为什么只有排序需要队列：置顶、完成、删附件这些乐观改动失败都会回滚，用户看得见、能重按；
 * 排序不一样 —— 界面已经按新顺序排好，云端还是旧顺序，一刷新就跳回去，而且没有回执。
 * 这里把「哪一条要写成什么 sort」落盘（commit 同步写），刷新 / 回前台 / 联网后补写。
 *
 * 规则：
 *  1. 松手先落盘再写云端（落盘失败才不写，等于保持旧行为）；
 *  2. 写成功后按「值和入队时一致」才出队 —— 期间用户又拖了这一条，队列里已是新值，不能误删；
 *  3. 云端列表回来之前先按队列把本地 sort 盖住（连带 rawJson），卡片不会先跳回原位再跳回来；
 *  4. 超过 [MAX_AGE] 还没写成功的直接丢掉：这么久之后的顺序预期已经失效，以云端顺序为准。
 *
 * 和 CleanQueue 一样故意不用 Room：只是一串 id + 数字，SharedPreferences 够，
 * 而且 commit() 是同步写盘，能满足「松手后随时可被杀」的要求。
 */
class SortQueue(context: Context) {

    private val prefs = context.getSharedPreferences("suiji_sortq", Context.MODE_PRIVATE)

    data class Item(val id: String, val sort: Long, val at: Long, val tries: Int)

    @Synchronized
    fun all(): List<Item> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = ArrayList<Item>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isBlank()) continue
            out.add(Item(id, o.optLong("sort"), o.optLong("at"), o.optInt("tries")))
        }
        return out
    }

    @Synchronized
    fun size(): Int = all().size

    /** 追加/覆盖一批（同一 id 只留最新的目标值）。返回即已同步落盘。 */
    @Synchronized
    fun put(changes: Map<String, Long>, now: Long = System.currentTimeMillis()) {
        if (changes.isEmpty()) return
        val cur = LinkedHashMap<String, Item>()
        all().forEach { cur[it.id] = it }
        changes.forEach { (id, sort) ->
            if (id.isNotBlank()) cur[id] = Item(id, sort, now, cur[id]?.tries ?: 0)
        }
        // 只保留最近的 MAX_ITEMS 条：拖很久又一直断网时不至于无限长
        val list = if (cur.size > MAX_ITEMS) cur.values.toList().takeLast(MAX_ITEMS) else cur.values.toList()
        write(list)
    }

    /**
     * 写成功后出队。只有队列里的目标值仍是这次写进去的值才删 ——
     * 否则说明这期间用户又拖了这一条，新值必须留着。
     * @return true = 真的出队了（调用方可以拿回包覆盖这条的本地状态）
     */
    @Synchronized
    fun removeIfSame(id: String, sort: Long): Boolean {
        val cur = all()
        val hit = cur.firstOrNull { it.id == id } ?: return false
        if (hit.sort != sort) return false
        write(cur.filterNot { it.id == id })
        return true
    }

    @Synchronized
    fun bump(id: String, sort: Long) {
        write(all().map { if (it.id == id && it.sort == sort) it.copy(tries = it.tries + 1) else it })
    }

    /** 丢掉过期条目，返回丢了几条。 */
    @Synchronized
    fun prune(now: Long = System.currentTimeMillis()): Int {
        val cur = all()
        val keep = cur.filter { now - it.at <= MAX_AGE }
        if (keep.size == cur.size) return 0
        write(keep)
        return cur.size - keep.size
    }

    @Synchronized
    fun clear() {
        prefs.edit().remove(KEY).commit()
    }

    private fun write(list: List<Item>) {
        if (list.isEmpty()) {
            prefs.edit().remove(KEY).commit()
            return
        }
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("id", it.id).put("sort", it.sort).put("at", it.at).put("tries", it.tries))
        }
        prefs.edit().putString(KEY, arr.toString()).commit()
    }

    companion object {
        /** 队列里的一条最多等这么久；超过就认为用户早已没有那个顺序预期。 */
        const val MAX_AGE = 24L * 60 * 60 * 1000
        private const val MAX_ITEMS = 200
        private const val KEY = "q"
    }
}
