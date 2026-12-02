package air.drop.app

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/** Сохраняет принятые файлы в Загрузки/AirDrop (с подпапками для переданных папок). */
class Saver(private val ctx: Context) {
    class Out(val stream: OutputStream, val finish: (Boolean) -> Uri?)

    fun create(relPath: String): Out {
        val parts = sanitize(relPath)
        val name = parts.last()
        val dir = parts.dropLast(1).joinToString("/")
        return if (Build.VERSION.SDK_INT >= 29) createMediaStore(name, dir) else createLegacy(name, dir)
    }

    private fun createMediaStore(name: String, dir: String): Out {
        val rel = "Download/AirDrop" + if (dir.isNotEmpty()) "/$dir" else ""
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime(name))
            put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val res = ctx.contentResolver
        val uri = res.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: throw IOException("cannot create file")
        val out = res.openOutputStream(uri) ?: throw IOException("cannot open file")
        return Out(BufferedOutputStream(out, 128 * 1024)) { ok ->
            if (ok) {
                val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                res.update(uri, done, null, null)
                uri
            } else {
                try { res.delete(uri, null, null) } catch (_: Exception) { }
                null
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun createLegacy(name: String, dir: String): Out {
        val base = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "AirDrop" + if (dir.isNotEmpty()) "/$dir" else "")
        base.mkdirs()
        var f = File(base, name)
        val stem = name.substringBeforeLast('.', name)
        val ext = if (name.contains('.')) "." + name.substringAfterLast('.') else ""
        var i = 1
        while (f.exists()) { f = File(base, "$stem ($i)$ext"); i++ }
        val target = f
        return Out(BufferedOutputStream(FileOutputStream(target), 128 * 1024)) { ok ->
            if (ok) MediaScannerConnection.scanFile(ctx, arrayOf(target.path), null, null) else target.delete()
            null
        }
    }

    private fun sanitize(path: String): List<String> {
        val bad = Regex("[\\\\:*?\"<>|\\p{Cntrl}]")
        val parts = path.split('/', '\\')
            .map { bad.replace(it, "_").trim() }
            .filter { it.isNotEmpty() && it != "." && it != ".." }
            .map { it.take(120) }
        return parts.ifEmpty { listOf("file") }
    }

    private fun mime(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }
}
