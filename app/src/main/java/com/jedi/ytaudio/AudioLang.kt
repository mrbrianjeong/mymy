package com.jedi.ytaudio

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** 영상의 오디오 스트림 하나(언어 트랙 × 형식) */
data class AudioOption(
    val url: String, val ext: String, val mime: String, val bitrate: Int,
    val trackId: String?,   // 여러 언어 트랙이 있는 영상만 값이 있음
    val lang: String?,      // "ko", "en-US" …
    val type: String?,      // ORIGINAL / DUBBED / DESCRIPTIVE …
    val name: String?,      // 유튜브가 붙인 트랙 이름(예: "English (United States) dubbed-auto")
)

/**
 * 유튜브 '자동 더빙'·다국어 오디오 트랙 선택.
 * 일부 영상은 원본(예: 한국어) 외에 AI 자동 더빙(영어 등) 트랙이 있어, 언어를 고르지 않으면 엉뚱한 언어가 나온다.
 * 기본: 한국어(없으면 원본). 설정에서 기본 언어를, 재생 화면에서 곡마다 언어를 바꿀 수 있다.
 */
object AudioLang {
    enum class Pref(val code: String, val label: String) {
        KOREAN("ko", "한국어"), ORIGINAL("orig", "원본 언어"), ENGLISH("en", "영어");
        companion object { fun of(c: String?) = entries.firstOrNull { it.code == c } ?: KOREAN }
    }

    data class Choice(val trackId: String, val label: String)

    var pref by mutableStateOf(Pref.KOREAN)
        private set
    /** 곡별로 직접 고른 트랙(영상 id → trackId) */
    val overrides = ConcurrentHashMap<String, String>()
    /** 화면 표시용: 언어 트랙이 2개 이상인 영상의 선택지 / 지금 재생 중인 트랙 */
    val choices = mutableStateMapOf<String, List<Choice>>()
    val chosen = mutableStateMapOf<String, String>()

    private var ctx: Context? = null
    private val prefs get() = ctx?.getSharedPreferences("ytaudio_lang", Context.MODE_PRIVATE)

    fun init(c: Context) {
        ctx = c.applicationContext
        pref = Pref.of(prefs?.getString("pref", null))
    }

    fun changePref(p: Pref) {
        pref = p
        overrides.clear()
        prefs?.edit()?.putString("pref", p.code)?.apply()
    }

    /** 언어 선호에 맞는 스트림 고르기(같은 트랙 안에서는 m4a 우선, 높은 음질 우선) */
    fun pick(options: List<AudioOption>, pref: Pref, override: String? = null): AudioOption {
        require(options.isNotEmpty()) { "재생 가능한 오디오 스트림이 없습니다" }
        val best = { l: List<AudioOption> -> l.sortedWith(compareByDescending<AudioOption> { it.ext == "m4a" }.thenByDescending { it.bitrate }).first() }
        val groups = options.groupBy { it.trackId }
        if (groups.size <= 1) return best(options)
        override?.let { groups[it]?.let { g -> return best(g) } }
        val tracks = groups.values.toList()
        val original = tracks.firstOrNull { it.first().type == "ORIGINAL" }
        fun byLang(code: String): List<AudioOption>? {
            val l = tracks.filter { it.first().lang?.lowercase()?.startsWith(code) == true }
            return l.firstOrNull { it.first().type == "ORIGINAL" } ?: l.firstOrNull { it.first().type != "DESCRIPTIVE" } ?: l.firstOrNull()
        }
        val chosen = when (pref) {
            Pref.KOREAN -> byLang("ko") ?: original
            Pref.ENGLISH -> byLang("en") ?: original
            Pref.ORIGINAL -> original
        } ?: original ?: tracks.firstOrNull { it.first().type != "DUBBED" && it.first().type != "DESCRIPTIVE" } ?: tracks.first()
        return best(chosen)
    }

    /** "한국어 (원본)", "영어 (자동 더빙)" 같은 표시 이름 */
    fun label(lang: String?, type: String?, name: String?): String {
        val language = lang?.let { Locale.forLanguageTag(it).getDisplayLanguage(Locale.KOREAN) }?.takeIf { it.isNotBlank() }
            ?: name ?: "알 수 없음"
        val kind = when (type) {
            "ORIGINAL" -> "원본"
            "DUBBED" -> if (name?.contains("auto", true) == true || name?.contains("자동") == true) "자동 더빙" else "더빙"
            "DESCRIPTIVE" -> "화면 해설"
            else -> null
        }
        return if (kind != null) "$language ($kind)" else language
    }

    fun choicesOf(options: List<AudioOption>): List<Choice> =
        options.filter { it.trackId != null }.distinctBy { it.trackId }
            .map { Choice(it.trackId!!, label(it.lang, it.type, it.name)) }
            .sortedWith(compareBy({ !it.label.contains("원본") }, { it.label }))

    /** 재생 스레드에서 고른 결과를 화면에 알린다 */
    fun publish(videoId: String, options: List<AudioOption>, picked: AudioOption) {
        val c = choicesOf(options)
        if (c.size <= 1) return
        val post = Runnable {
            choices[videoId] = c
            picked.trackId?.let { chosen[videoId] = it }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) post.run() else Handler(Looper.getMainLooper()).post(post)
    }

    /** 곡별 언어 변경 → 재생 중이면 같은 위치에서 다시 불러온다 */
    var reloadHook: ((String) -> Unit)? = null
    fun choose(videoId: String, trackId: String) {
        overrides[videoId] = trackId
        chosen[videoId] = trackId
        reloadHook?.invoke(videoId)
    }
}
