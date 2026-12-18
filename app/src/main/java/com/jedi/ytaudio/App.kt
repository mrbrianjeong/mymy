package com.jedi.ytaudio

import android.app.Application
import android.content.Context
import org.json.JSONObject

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        YouTube.init()
        Store.init(this)
        Storage.init(this)
        Downloads.init(this)
        AudioFx.init(this)
        AudioLang.init(this)
        Skins.init(this)
        LyricsRepo.init(this)
        Feeds.init(this)
    }
}

/** 플레이리스트·대기열을 기기에 저장 */
object Store {
    const val FAVORITES = "즐겨찾기"
    private lateinit var ctx: Context
    private val prefs get() = ctx.getSharedPreferences("ytaudio", Context.MODE_PRIVATE)

    fun init(c: Context) { ctx = c.applicationContext }

    fun loadLists(): LinkedHashMap<String, List<Track>> {
        val out = LinkedHashMap<String, List<Track>>()
        out[FAVORITES] = emptyList()
        val raw = prefs.getString("lists", null) ?: return out
        runCatching {
            val o = JSONObject(raw)
            o.keys().forEach { k -> out[k] = Track.listFromJson(o.getJSONArray(k)) }
        }
        return out
    }

    fun saveLists(lists: Map<String, List<Track>>) {
        val o = JSONObject()
        lists.forEach { (k, v) -> o.put(k, Track.listToJson(v)) }
        prefs.edit().putString("lists", o.toString()).apply()
    }

    fun saveQueue(tracks: List<Track>, index: Int, position: Long) {
        prefs.edit()
            .putString("queue", Track.listToJson(tracks).toString())
            .putInt("index", index)
            .putLong("position", position)
            .apply()
    }

    data class SavedQueue(val tracks: List<Track>, val index: Int, val position: Long)

    fun loadQueue(): SavedQueue? {
        val raw = prefs.getString("queue", null) ?: return null
        val tracks = runCatching { Track.listFromJson(org.json.JSONArray(raw)) }.getOrNull() ?: return null
        if (tracks.isEmpty()) return null
        val idx = prefs.getInt("index", 0).coerceIn(0, tracks.size - 1)
        return SavedQueue(tracks, idx, prefs.getLong("position", 0))
    }
}
