package com.jedi.ytaudio

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance

/** 스킨(색 테마) */
data class Skin(
    val name: String,
    val bg: Color,       // 배경
    val panel: Color,    // 카드·막대
    val line: Color,     // 구분선·비활성 트랙
    val sub: Color,      // 보조 글씨
    val text: Color,     // 본문 글씨
    val accent: Color,   // 강조색
    val light: Boolean = false,
) {
    val player get() = panel.copy(alpha = 1f)
    val highlight get() = accent.copy(alpha = if (light) 0.14f else 0.16f).compositeOver(bg)
    val selected get() = accent.copy(alpha = if (light) 0.18f else 0.24f).compositeOver(panel)
    /** 강조색 버튼 위 글씨: 흰색/검정 중 더 잘 읽히는 쪽 */
    val onAccent get() = if (Skins.contrast(Color.White, accent) >= Skins.contrast(Color(0xFF111111), accent)) Color.White else Color(0xFF111111)
}

object Skins {
    val ALL = listOf(
        Skin("레드 (기본)", Color(0xFF111317), Color(0xFF1A1D23), Color(0xFF2A2E36), Color(0xFF9AA0A6), Color(0xFFE8EAED), Color(0xFFFF5C5C)),
        Skin("미드나잇 블루", Color(0xFF0E1320), Color(0xFF172036), Color(0xFF26314D), Color(0xFF9DA8C2), Color(0xFFE6EBF5), Color(0xFF5B9BFF)),
        Skin("포레스트 그린", Color(0xFF0F1512), Color(0xFF18221C), Color(0xFF273329), Color(0xFF9DB0A3), Color(0xFFE4EEE7), Color(0xFF3DDC84)),
        Skin("퍼플 나이트", Color(0xFF14101C), Color(0xFF1F182B), Color(0xFF30263F), Color(0xFFA99BBF), Color(0xFFEDE7F6), Color(0xFFB388FF)),
        Skin("선셋 오렌지", Color(0xFF16110D), Color(0xFF221A14), Color(0xFF352920), Color(0xFFB3A194), Color(0xFFF3EAE3), Color(0xFFFF9F43)),
        Skin("OLED 블랙", Color(0xFF000000), Color(0xFF0D0D0D), Color(0xFF222222), Color(0xFF9E9E9E), Color(0xFFF2F2F2), Color(0xFFFF4F6D)),
        Skin("라이트", Color(0xFFF6F7F9), Color(0xFFFFFFFF), Color(0xFFDDE1E6), Color(0xFF5F6670), Color(0xFF15181D), Color(0xFFE53950), light = true),
        Skin("라이트 민트", Color(0xFFF2F8F6), Color(0xFFFFFFFF), Color(0xFFD6E5E0), Color(0xFF55645F), Color(0xFF13201C), Color(0xFF00897B), light = true),
    )

    var current by mutableStateOf(ALL.first())
        private set
    /** 전체 재생 화면 배경을 앨범 아트 색으로 */
    var albumTint by mutableStateOf(true)
        private set

    private var ctx: Context? = null
    private val prefs get() = ctx?.getSharedPreferences("ytaudio_skin", Context.MODE_PRIVATE)

    fun init(c: Context) {
        ctx = c.applicationContext
        val p = prefs ?: return
        current = ALL.firstOrNull { it.name == p.getString("skin", null) } ?: ALL.first()
        albumTint = p.getBoolean("albumTint", true)
    }

    fun select(s: Skin) { current = s; prefs?.edit()?.putString("skin", s.name)?.apply() }
    fun changeAlbumTint(v: Boolean) { albumTint = v; prefs?.edit()?.putBoolean("albumTint", v)?.apply() }

    /** 글씨-배경 명암비(WCAG). 4.5 이상이면 읽기 쉬움 */
    fun contrast(a: Color, b: Color): Double {
        val la = a.luminance() + 0.05; val lb = b.luminance() + 0.05
        return (maxOf(la, lb) / minOf(la, lb)).toDouble()
    }
}
