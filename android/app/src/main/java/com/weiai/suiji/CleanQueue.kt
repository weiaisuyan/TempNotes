package com.weiai.suiji

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 「批量清理」的持久队列（v2852）。
 *
 * 为什么需要它：清理一条就是一次 Graph PUT。以前的串行循环一旦进程被杀，
 * 队列和进度全在内存里 —— 云端清了一半，本地却没有任何记录，重启后既补不齐、
 * 也说不清哪些还在半路。
 *
 * 规则：
 *  1. 点「清理」先把这批 id 落盘（[add] 内部 commit 同步写），落盘成功才改界面；
 *  2. 后台每成功一条删一条（[remove]），失败记一次尝试（[bump]）留在队列里；
 *  3. 冷启动时用 [ids] 把这几条先从列表里藏起来，再接着清 —— 否则会「复活」。
 *
 * 故意不用 Room：这只是一串 id，SharedPreferences 一个 key 就够，
 * 而且 commit() 是同步写盘，能满足「返回后随时可被杀」的要求。
 */
class CleanQueue(context: Context) {

    private val prefs = context.getSharedPreferences("suiji_cleanq", Context.MODE_PRIVATE)

    data class Item(val id: String, val at: Long, val tries: Int)

    @Synchronized
    fun all(): List<Item> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = ArrayList<Item>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isBlank()) continue
            out.add(Item(id, o.optLong("at"), o.optInt("tries")))
        }
        return out
    }

    @Synchronized
    fun ids(): Set<String> = all().mapTo(HashSet()) { it.id }

    /** 追加一批（按 id 去重）。返回即已同步落盘。 */
    @Synchronized
    fun add(ids: Collection<String>, now: Long = System.currentTimeMillis()) {
        if (ids.isEmpty()) return
        val cur = LinkedHashMap<String, Item>()
        all().forEach { cur[it.id] = it }
        ids.forEach { id -> if (id.isNotBlank() && !cur.containsKey(id)) cur[id] = Item(id, now, 0) }
        write(cur.values.toList())
    }

    @Synchronized
    fun remove(id: String) {
        write(all().filter { it.id != id })
    }

    @Synchronized
    fun bump(id: String) {
        write(all().map { if (it.id == id) it.copy(tries = it.tries + 1) else it })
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
            arr.put(JSONObject().put("id", it.id).put("at", it.at).put("tries", it.tries))
        }
        prefs.edit().putString(KEY, arr.toString()).commit()
    }

    private companion object {
        const val KEY = "q"
    }
}
