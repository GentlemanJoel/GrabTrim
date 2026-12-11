package com.gentlemanjoel.xapp

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class QItem(val path: String, val startMs: Long, val endMs: Long) {
    val durationMs get() = endMs - startMs
}

object Queue {
    @Volatile var onChange: (() -> Unit)? = null
    private fun file(c: Context) = File(c.filesDir, "queue.json")

    fun load(c: Context): List<QItem> {
        val f = file(c)
        if (!f.exists()) return emptyList()
        return try {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                QItem(o.getString("p"), o.getLong("s"), o.getLong("e"))
            }.filter { File(it.path).exists() }
        } catch (e: Exception) { emptyList() }
    }

    fun save(c: Context, items: List<QItem>) {
        val arr = JSONArray()
        items.forEach { arr.put(JSONObject().put("p", it.path).put("s", it.startMs).put("e", it.endMs)) }
        file(c).writeText(arr.toString())
        onChange?.invoke()
    }

    fun add(c: Context, item: QItem) = save(c, load(c) + item)
    fun clear(c: Context) = save(c, emptyList())
}
