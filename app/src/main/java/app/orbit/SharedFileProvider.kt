package app.orbit

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/** Serves copies of files shared into Orbit (filesDir/shared) to other
 *  apps only when the user taps an attachment. Not exported; access is
 *  by explicit URI grant on the VIEW intent. */
class SharedFileProvider : ContentProvider() {
    private fun fileFor(uri: Uri): File {
        val name = uri.lastPathSegment ?: throw FileNotFoundException()
        val dir = File(context!!.filesDir, "shared").canonicalFile
        val f = File(dir, name).canonicalFile
        if (!f.path.startsWith(dir.path + File.separator))
            throw FileNotFoundException()
        return f
    }

    override fun onCreate() = true

    override fun getType(uri: Uri): String {
        val ext = uri.lastPathSegment?.substringAfterLast('.', "")
            ?.lowercase() ?: ""
        return android.webkit.MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    override fun query(uri: Uri, projection: Array<out String>?,
                       selection: String?, args: Array<out String>?,
                       sort: String?): Cursor {
        val f = fileFor(uri)
        val cols = projection?.toList() ?: listOf(
            OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cur = MatrixCursor(cols.toTypedArray())
        cur.addRow(cols.map { col ->
            when (col) {
                OpenableColumns.DISPLAY_NAME -> f.name.replace(Regex("^\\d+-[0-9a-f]+-"), "").let { if (it == "Shared_file" || it == "shared-file") "Shared file" else it }
                OpenableColumns.SIZE -> f.length()
                else -> null
            }
        })
        return cur
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val f = fileFor(uri)
        if (!f.exists()) throw FileNotFoundException(uri.toString())
        return ParcelFileDescriptor.open(
            f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?,
                        a: Array<out String>?) = 0
}
