package com.jedi.ytaudio

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.File

/**
 * 휴대폰에 실제로 있는 저장 파일을 찾아 '저장됨' 목록을 다시 만든다.
 * 앱을 지웠다 다시 깔면(서명 키 변경 등) 앱 내부 목록은 사라지지만 음악 폴더의 파일은 남아 있으므로,
 * 저장 폴더(Music/MyMy, 예전 Music/YTAudio, 설정한 위치)를 훑어서 되살린다.
 */
object Library {
    data class Found(
        val uri: String, val name: String, val title: String?, val artist: String?,
        val durationMs: Long, val size: Long, val addedMs: Long,
    )

    private val ID_RE = Regex("""\[([A-Za-z0-9_-]{11}(?:~\d+)?)]\s*\.[A-Za-z0-9]{2,5}$""")
    private val AUDIO_EXT = setOf("m4a", "webm", "mp3", "opus", "ogg", "aac", "flac", "wav", "weba", "mp4")

    /** "곡 제목 [dQw4w9WgXcQ].m4a" → "dQw4w9WgXcQ" (편집본은 "id~시각") */
    fun parseId(fileName: String): String? = ID_RE.find(fileName)?.groupValues?.get(1)

    /** 파일 이름에서 확장자와 [id] 꼬리표를 뗀 제목 */
    fun cleanTitle(fileName: String): String =
        fileName.substringBeforeLast('.').replace(Regex("""\s*\[[A-Za-z0-9_-]{11}(?:~\d+)?]\s*$"""), "").trim()

    /** 같은 파일을 가리키는 URI를 같은 키로(MediaStore의 external/external_primary, audio/downloads 차이 제거) */
    fun normalize(uri: String): String {
        val u = Uri.parse(uri)
        return if (u.authority == "media") "media:" + (u.lastPathSegment ?: uri) else uri
    }

    fun isAudioName(name: String) = name.substringAfterLast('.', "").lowercase() in AUDIO_EXT

    fun toSaved(f: Found): Downloads.Saved {
        val id = parseId(f.name) ?: ("file~" + (normalize(f.uri).hashCode().toLong() and 0xffffffffL))
        val raw = f.name.substringBeforeLast('.')
        val title = f.title?.takeIf { it.isNotBlank() && it != raw && it != f.name } ?: cleanTitle(f.name)
        val artist = f.artist?.takeIf { it.isNotBlank() && it != "<unknown>" } ?: ""
        return Downloads.Saved(Track(id, title, artist, f.durationMs / 1000), f.uri, f.size, f.addedMs)
    }

    /**
     * 기존 목록에 찾은 파일을 합친다. 이미 있는 파일(같은 위치)은 그대로 두고, 새 파일만 추가.
     * 같은 영상을 두 번 받은 경우 등 id가 겹치면 파일별 고유 키로 따로 둔다.
     */
    fun merge(existing: Map<String, Downloads.Saved>, found: List<Found>): LinkedHashMap<String, Downloads.Saved> {
        val out = LinkedHashMap(existing)
        val known = existing.values.mapTo(HashSet()) { normalize(it.uri) }
        for (f in found) {
            val key = normalize(f.uri)
            if (!known.add(key)) continue
            var s = toSaved(f)
            if (out.containsKey(s.track.id)) {
                s = s.copy(track = s.track.copy(id = "file~" + (key.hashCode().toLong() and 0xffffffffL)))
            }
            out[s.track.id] = s
        }
        return out
    }

    // ───── 실제 휴대폰 검색 ─────
    /** 훑어볼 폴더(MediaStore RELATIVE_PATH 접두어) */
    fun folders(): List<Pair<String, Boolean>> {
        // (경로, 전용 폴더 여부). 전용 폴더가 아니면(예: Music 바로 아래) [id] 꼬리표가 있는 파일만 가져온다
        val out = linkedMapOf("Music/MyMy/" to true, "Music/YTAudio/" to true)
        Storage.Kind.entries.forEach { k ->
            val t = Storage.get(k)
            if (t is Storage.Target.Preset) {
                val p = listOf(t.base, t.sub).filter { it.isNotEmpty() }.joinToString("/") + "/"
                out[p] = t.sub.isNotEmpty()
            }
        }
        return out.toList()
    }

    fun scan(ctx: Context): List<Found> {
        val all = ArrayList<Found>()
        runCatching { all += scanMediaStore(ctx) }
        runCatching { all += scanTrees(ctx) }
        runCatching { all += scanAppDir(ctx) }
        return all
    }

    private fun scanMediaStore(ctx: Context): List<Found> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return emptyList()
        val dirs = folders()
        val sel = dirs.joinToString(" OR ") { "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?" }
        val args = dirs.map { it.first + "%" }.toTypedArray()
        val col = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val proj = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_ADDED, MediaStore.MediaColumns.RELATIVE_PATH,
        )
        val out = ArrayList<Found>()
        ctx.contentResolver.query(col, proj, sel, args, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                val rel = c.getString(7) ?: ""
                val dedicated = dirs.any { (p, d) -> d && rel.startsWith(p) }
                if (!dedicated && parseId(name) == null) continue
                out += Found(ContentUris.withAppendedId(col, c.getLong(0)).toString(), name, c.getString(2), c.getString(3),
                    c.getLong(4), c.getLong(5), c.getLong(6) * 1000)
            }
        }
        return out
    }

    private fun scanTrees(ctx: Context): List<Found> {
        val out = ArrayList<Found>()
        Storage.Kind.entries.map { Storage.get(it) }.filterIsInstance<Storage.Target.Tree>().distinct().forEach { t ->
            if (!Storage.treeAccessible(t)) return@forEach
            val tree = Uri.parse(t.uri)
            val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val proj = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            ctx.contentResolver.query(kids, proj, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: continue
                    if (!isAudioName(name)) continue
                    val doc = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
                    out += Found(doc.toString(), name, null, null, 0, c.getLong(2), c.getLong(3))
                }
            }
        }
        return out
    }

    private fun scanAppDir(ctx: Context): List<Found> {
        val root = ctx.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: return emptyList()
        return root.walkTopDown().filter { it.isFile && isAudioName(it.name) }
            .map { Found(Uri.fromFile(it).toString(), it.name, null, null, 0, it.length(), it.lastModified()) }.toList()
    }
}
