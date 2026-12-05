package com.redtv.app.ui

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Saved multiview setups ("NFL Sunday" = these 4 channels in this layout). Stored per device. */
object MultiviewPresets {
    data class Preset(val name: String, val ids: List<String>, val layout: String)

    private fun store(context: Context) = context.getSharedPreferences("multiview", Context.MODE_PRIVATE)

    fun all(context: Context): List<Preset> = runCatching {
        val arr = JSONArray(store(context).getString("presets", "[]"))
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val ids = o.getJSONArray("ids")
            Preset(o.getString("name"), (0 until ids.length()).map { ids.getString(it) }, o.optString("layout"))
        }
    }.getOrDefault(emptyList())

    fun save(context: Context, preset: Preset) =
        write(context, all(context).filterNot { it.name.equals(preset.name, true) } + preset)

    fun delete(context: Context, name: String) =
        write(context, all(context).filterNot { it.name.equals(name, true) })

    private fun write(context: Context, presets: List<Preset>) {
        val arr = JSONArray()
        presets.forEach { arr.put(JSONObject().put("name", it.name).put("ids", JSONArray(it.ids)).put("layout", it.layout)) }
        store(context).edit().putString("presets", arr.toString()).apply()
    }
}
