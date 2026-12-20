package tv.playlist.app.update

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * Read-only provider that hands the downloaded update APK to the system package installer.
 * Only github builds declare it (src/github/AndroidManifest.xml). It serves exactly one file:
 * cacheDir/updates/playlist-tv-update.apk at content://tv.playlist.app.updates/playlist-tv-update.apk
 */
class UpdateFileProvider : ContentProvider() {
    private fun apk(uri: Uri): File {
        val ctx = context ?: throw FileNotFoundException("No context")
        if (uri.lastPathSegment != FILE_NAME) throw FileNotFoundException("Unknown file")
        val file = File(File(ctx.cacheDir, DIR_NAME), FILE_NAME)
        if (!file.isFile) throw FileNotFoundException("No update downloaded")
        return file
    }

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Read only")
        return ParcelFileDescriptor.open(apk(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = "application/vnd.android.package-archive"

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val file = apk(uri)
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(cols, 1)
        cursor.addRow(cols.map { col ->
            when (col) {
                OpenableColumns.DISPLAY_NAME -> FILE_NAME
                OpenableColumns.SIZE -> file.length()
                else -> null
            }
        }.toTypedArray())
        return cursor
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        const val DIR_NAME = "updates"
        const val FILE_NAME = "playlist-tv-update.apk"

        fun updateFile(cacheDir: File): File = File(File(cacheDir, DIR_NAME), FILE_NAME)

        fun contentUri(packageName: String): Uri = Uri.parse("content://$packageName.updates/$FILE_NAME")
    }
}
