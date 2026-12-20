package com.jedi.ytaudio

/**
 * 가사·자막을 파일로 내보내기.
 * - TXT(가사만), TXT(시간 포함), LRC(음악 앱 가사 파일), SRT(동영상 자막 파일)
 * - 사용자가 맞춘 싱크(시간 보정)를 반영한다.
 */
object LyricsExport {
    enum class Format(val label: String, val ext: String, val mime: String, val needsTime: Boolean) {
        TXT("TXT (가사만)", "txt", "text/plain", false),
        TXT_TIMED("TXT (시간 포함)", "txt", "text/plain", true),
        LRC("LRC (가사 파일)", "lrc", "application/octet-stream", true),
        SRT("SRT (자막 파일)", "srt", "application/x-subrip", true),
    }

    fun formatsFor(ly: Lyrics) = Format.entries.filter { !it.needsTime || ly.synced }

    private fun lines(ly: Lyrics, offset: Long) = ly.lines.map { l -> l.copy(timeMs = l.timeMs?.let { (it + offset).coerceAtLeast(0) }) }

    private fun mmss(ms: Long) = "%02d:%02d".format(ms / 60000, ms / 1000 % 60)
    private fun lrcTime(ms: Long) = "%02d:%02d.%02d".format(ms / 60000, ms / 1000 % 60, ms % 1000 / 10)
    private fun srtTime(ms: Long) = "%02d:%02d:%02d,%03d".format(ms / 3600000, ms / 60000 % 60, ms / 1000 % 60, ms % 1000)

    fun render(t: Track, ly: Lyrics, offset: Long, f: Format): String {
        val ls = lines(ly, offset)
        val head = buildString {
            append(t.title).append('\n')
            if (t.channel.isNotBlank()) append(t.channel).append('\n')
            append("출처: ").append(ly.label)
            ly.note?.let { append(" · ").append(it) }
            append('\n')
            if (!t.isLocalOnly) append("https://youtu.be/").append(t.videoId).append('\n')
            if (offset != 0L) append("싱크 보정 %+.1f초 반영".format(offset / 1000.0)).append('\n')
        }
        return when (f) {
            Format.TXT -> head + "\n" + ls.joinToString("\n") { it.text } + "\n"
            Format.TXT_TIMED -> head + "\n" + ls.joinToString("\n") { l -> (l.timeMs?.let { mmss(it) + "  " } ?: "") + l.text } + "\n"
            Format.LRC -> buildString {
                append("[ti:").append(t.title).append("]\n")
                if (t.channel.isNotBlank()) append("[ar:").append(t.channel).append("]\n")
                append("[re:MyMy]\n")
                ls.filter { it.timeMs != null }.forEach { append('[').append(lrcTime(it.timeMs!!)).append(']').append(it.text).append('\n') }
            }
            Format.SRT -> buildString {
                val timed = ls.filter { it.timeMs != null && it.text.isNotBlank() }
                timed.forEachIndexed { i, l ->
                    val start = l.timeMs!!
                    val next = timed.getOrNull(i + 1)?.timeMs
                    // 다음 줄 직전까지, 마지막 줄·긴 공백은 최대 7초
                    val end = minOf(next ?: (start + 4000), start + 7000).coerceAtLeast(start + 500)
                    append(i + 1).append('\n').append(srtTime(start)).append(" --> ").append(srtTime(end)).append('\n')
                        .append(l.text).append("\n\n")
                }
            }
        }
    }

    /** 파일 이름: "제목 - 가사(CC 한국어).txt" (파일 이름에 못 쓰는 글자 정리) */
    fun fileName(t: Track, ly: Lyrics, f: Format): String {
        val clean = { s: String -> s.replace(Regex("""[\\/:*?"<>|\n\r\t]"""), "_").replace(Regex("""\s+"""), " ").trim() }
        val title = clean(t.title).take(80).trimEnd('.', ' ').ifBlank { t.videoId }
        val kind = if (f == Format.SRT || ly.source.contains("자막")) "자막" else "가사"
        return "$title - $kind(${clean(ly.chip)})" + (if (f == Format.TXT_TIMED) " 시간" else "") + "." + f.ext
    }

    /** 실제 저장(테스트에서 바꿔 끼움): (파일 이름, MIME, 내용) → 저장된 위치 설명 */
    var writer: (String, String, String) -> String = { name, mime, text -> Storage.writeText(name, mime, text).second }

    fun save(t: Track, ly: Lyrics, offset: Long, f: Format): String = writer(fileName(t, ly, f), f.mime, render(t, ly, offset, f))
}
