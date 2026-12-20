package com.jedi.ytaudio

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.compose.runtime.mutableStateMapOf
import org.json.JSONObject
import java.io.File

/**
 * 저장 위치 설정. 다운로드 원본과 편집본을 각각 따로 지정한다.
 *  - Preset: 표준 폴더(Music, Download …) + 하위 폴더. 권한이 필요 없고 다른 음악 앱에 바로 보인다.
 *  - Tree  : 폴더 선택 창으로 고른 임의의 폴더(SD카드 포함). 접근 권한을 영구 보관한다.
 */
object Storage {
    enum class Kind(val key: String, val label: String) {
        DOWNLOAD("download", "다운로드"),
        EDIT("edit", "편집본"),
    }

    sealed class Target {
        data class Preset(val base: String, val sub: String) : Target()
        data class Tree(val uri: String) : Target()
    }

    /** MediaStore가 오디오 저장을 허용하는 최상위 폴더 */
    val BASES = listOf(
        Environment.DIRECTORY_MUSIC,          // Music
        Environment.DIRECTORY_DOWNLOADS,      // Download
        Environment.DIRECTORY_PODCASTS,       // Podcasts
        Environment.DIRECTORY_RINGTONES,      // Ringtones
        Environment.DIRECTORY_ALARMS,         // Alarms
        Environment.DIRECTORY_NOTIFICATIONS,  // Notifications
    )
    val DEFAULT = Target.Preset(Environment.DIRECTORY_MUSIC, "MyMy")

    private lateinit var ctx: Context
    private val prefs get() = ctx.getSharedPreferences("ytaudio_storage", Context.MODE_PRIVATE)
    private val targets = mutableStateMapOf<Kind, Target>()

    fun init(c: Context) {
        ctx = c.applicationContext
        Kind.entries.forEach { k -> targets[k] = parse(prefs.getString(k.key, null)) ?: DEFAULT }
    }

    fun get(kind: Kind): Target = targets[kind] ?: DEFAULT

    fun set(kind: Kind, t: Target) {
        val old = targets[kind]
        targets[kind] = t
        prefs.edit().putString(kind.key, toJson(t)).apply()
        // 더 이상 어디에서도 쓰지 않는 폴더 권한은 반납
        if (old is Target.Tree && targets.values.none { it == old }) {
            runCatching {
                ctx.contentResolver.releasePersistableUriPermission(
                    Uri.parse(old.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
        }
    }

    /** 폴더 선택 창 결과를 영구 권한으로 보관 */
    fun takeTree(uri: Uri): Target.Tree {
        ctx.contentResolver.takePersistableUriPermission(
            uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        return Target.Tree(uri.toString())
    }

    /** 선택만 하고 저장하지 않은 폴더 권한 반납 */
    fun releaseIfUnused(t: Target.Tree) {
        if (targets.values.none { it == t }) runCatching {
            ctx.contentResolver.releasePersistableUriPermission(
                Uri.parse(t.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
    }

    fun treeAccessible(t: Target.Tree): Boolean =
        ctx.contentResolver.persistedUriPermissions.any { it.uri.toString() == t.uri && it.isWritePermission }

    // ───── 표시용 ─────
    fun describe(t: Target): String = when (t) {
        is Target.Preset ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) listOf(t.base, t.sub).filter { it.isNotEmpty() }.joinToString("/")
            else "앱 전용 폴더/" + t.sub.ifEmpty { "MyMy" }
        is Target.Tree -> {
            val uri = Uri.parse(t.uri)
            val label = runCatching { labelForTreeDocId(DocumentsContract.getTreeDocumentId(uri)) }.getOrNull()
            (label ?: queryName(uri) ?: "선택한 폴더") + if (treeAccessible(t)) "" else " (권한 없음 — 다시 선택 필요)"
        }
    }

    private fun queryName(tree: Uri): String? = runCatching {
        val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        ctx.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull()

    // ───── 파일 쓰기 ─────
    /** tmp 파일을 지정 위치에 저장하고 재생/삭제용 URI를 돌려준다 */
    fun write(kind: Kind, name: String, mime: String, title: String, artist: String, tmp: File): Uri {
        return when (val t = get(kind)) {
            is Target.Tree -> {
                if (!treeAccessible(t)) error("저장 폴더 접근 권한이 없습니다. 설정에서 ${kind.label} 저장 위치를 다시 선택해 주세요")
                writeTree(Uri.parse(t.uri), name, tmp)
            }
            is Target.Preset ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) writeMediaStore(t, name, mime, title, artist, tmp)
                else writeAppDir(t.sub, name, tmp)
        }
    }

    private fun writeMediaStore(t: Target.Preset, name: String, mime: String, title: String, artist: String, tmp: File): Uri {
        val resolver = ctx.contentResolver
        val isDownload = t.base == Environment.DIRECTORY_DOWNLOADS
        val col = if (isDownload) MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, listOf(t.base, t.sub).filter { it.isNotEmpty() }.joinToString("/"))
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            if (!isDownload) {
                put(MediaStore.Audio.Media.TITLE, title)
                put(MediaStore.Audio.Media.ARTIST, artist)
                put(MediaStore.Audio.Media.ALBUM, "MyMy")
            }
        }
        val uri = resolver.insert(col, values) ?: error("저장 위치를 만들 수 없습니다")
        try {
            resolver.openOutputStream(uri)!!.use { os -> tmp.inputStream().use { it.copyTo(os) } }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return uri
    }

    private fun writeTree(tree: Uri, name: String, tmp: File): Uri {
        val resolver = ctx.contentResolver
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        // MIME을 octet-stream으로 주면 파일 이름의 확장자(.m4a/.webm)가 그대로 유지된다
        val doc = DocumentsContract.createDocument(resolver, parent, "application/octet-stream", name)
            ?: error("선택한 폴더에 파일을 만들 수 없습니다")
        try {
            resolver.openOutputStream(doc)!!.use { os -> tmp.inputStream().use { it.copyTo(os) } }
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, doc) }
            throw e
        }
        return doc
    }

    private fun writeAppDir(sub: String, name: String, tmp: File): Uri {
        val dir = File(ctx.getExternalFilesDir(Environment.DIRECTORY_MUSIC), sub.ifEmpty { "MyMy" }).apply { mkdirs() }
        val ext = name.substringAfterLast('.', "")
        var f = File(dir, name)
        var i = 1
        while (f.exists()) f = File(dir, name.substringBeforeLast('.') + " ($i)." + ext).also { i++ }
        tmp.copyTo(f)
        return Uri.fromFile(f)
    }

    /**
     * 가사·자막 같은 글 파일 저장. 다운로드 저장 위치로 '폴더 직접 선택'을 했으면 그 폴더에,
     * 아니면 기기의 Download/MyMy/가사 폴더(파일 앱에서 바로 보임)에 저장한다.
     * @return (파일 주소, 사람이 읽는 위치)
     */
    fun writeText(name: String, mime: String, text: String): Pair<Uri, String> {
        val tmp = File.createTempFile("lyrics", ".txt", ctx.cacheDir)
        try {
            tmp.writeText(text, Charsets.UTF_8)
            val t = get(Kind.DOWNLOAD)
            if (t is Target.Tree && treeAccessible(t)) return writeTree(Uri.parse(t.uri), name, tmp) to (describe(t) + "/" + name)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = ctx.contentResolver
                val rel = Environment.DIRECTORY_DOWNLOADS + "/MyMy/가사"
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                    ?: error("저장 위치를 만들 수 없습니다")
                try {
                    resolver.openOutputStream(uri)!!.use { os -> tmp.inputStream().use { it.copyTo(os) } }
                    values.clear(); values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                } catch (e: Exception) { resolver.delete(uri, null, null); throw e }
                return uri to "$rel/$name"
            }
            val dir = File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "MyMy/가사").apply { mkdirs() }
            val f = File(dir, name); tmp.copyTo(f, overwrite = true)
            return Uri.fromFile(f) to f.absolutePath
        } finally { tmp.delete() }
    }

    /** 저장된 파일 삭제(MediaStore·폴더 선택·앱 폴더 모두 처리) */
    fun delete(uri: Uri) {
        runCatching {
            when {
                uri.scheme == "file" -> File(uri.path!!).delete()
                DocumentsContract.isDocumentUri(ctx, uri) -> DocumentsContract.deleteDocument(ctx.contentResolver, uri)
                else -> ctx.contentResolver.delete(uri, null, null)
            }
        }
    }

    // ───── 직렬화 / 순수 함수(테스트 대상) ─────
    private fun toJson(t: Target): String = when (t) {
        is Target.Preset -> JSONObject().put("type", "preset").put("base", t.base).put("sub", t.sub).toString()
        is Target.Tree -> JSONObject().put("type", "tree").put("uri", t.uri).toString()
    }

    fun parse(s: String?): Target? = runCatching {
        val o = JSONObject(s ?: return null)
        when (o.getString("type")) {
            "preset" -> Target.Preset(o.getString("base").takeIf { it in BASES } ?: DEFAULT.base, sanitizeSub(o.optString("sub")))
            "tree" -> Target.Tree(o.getString("uri"))
            else -> null
        }
    }.getOrNull()

    /** 하위 폴더 이름 정리: 금지 문자 제거, 빈 칸/'.'/'..' 제거, 최대 5단계 */
    fun sanitizeSub(s: String): String =
        s.replace('\\', '/').split('/')
            .map { it.replace(Regex("""[:*?"<>|\n\r\t]"""), "_").trim().trim('.') }
            .filter { it.isNotEmpty() }
            .take(5)
            .joinToString("/")

    /** "primary:Music/Car" → "내장 저장공간/Music/Car", "1A2B-3C4D:Songs" → "SD카드/Songs" */
    fun labelForTreeDocId(docId: String): String? {
        val i = docId.indexOf(':')
        if (i < 0) return null
        val vol = docId.substring(0, i)
        val path = docId.substring(i + 1)
        val root = when {
            vol == "primary" -> "내장 저장공간"
            Regex("[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}").matches(vol) -> "SD카드"
            else -> return null
        }
        return if (path.isEmpty()) root else "$root/$path"
    }
}
