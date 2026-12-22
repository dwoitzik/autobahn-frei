package de.woitzik.autobahnfrei

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/** Read-only access to drive logs for the share dialog. */
class LogProvider : ContentProvider() {
    private fun file(uri: Uri): File {
        val name = uri.lastPathSegment.orEmpty()
        if (!name.matches(Regex("[0-9-]+\\.csv"))) throw FileNotFoundException(uri.toString())
        return File(dir(context!!), name)
    }

    override fun onCreate() = true
    override fun getType(uri: Uri) = "text/csv"
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY)

    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = file(uri).let { f ->
        MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any>(f.name, f.length())) }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0

    companion object {
        fun dir(c: Context) = File(c.getExternalFilesDir(null) ?: c.cacheDir, "drives").apply { mkdirs() }
        fun latest(c: Context): File? = dir(c).listFiles()?.maxByOrNull { it.name }
        fun uri(f: File): Uri = Uri.parse("content://de.woitzik.autobahnfrei.logs/${f.name}")
    }
}
