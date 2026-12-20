package tv.playlist.app.home

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

class TileProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String =
        if (uri.lastPathSegment?.endsWith(".jpg") == true) "image/jpeg" else "image/png"

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int = 0

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode.indexOf('w') >= 0 || mode.indexOf('t') >= 0) throw FileNotFoundException()
        val name = uri.lastPathSegment ?: throw FileNotFoundException()
        val appContext = context ?: throw FileNotFoundException()
        val dir = when (uri.pathSegments.firstOrNull()) {
            "frames" -> {
                if (!FRAME_NAME.matches(name)) throw FileNotFoundException()
                frameDir(appContext)
            }
            "posters" -> {
                if (!POSTER_NAME.matches(name)) throw FileNotFoundException()
                posterDir(appContext)
            }
            else -> throw FileNotFoundException()
        }
        val file = File(dir, name)
        if (!file.isFile) throw FileNotFoundException()
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    companion object {
        const val AUTHORITY = "tv.playlist.app.tiles"
        private val POSTER_NAME = Regex("""[a-f0-9]{32}\.png""")
        private val FRAME_NAME = Regex("""[a-f0-9]{32}(?:-[0-9]{1,16})?\.jpg""")

        fun posterDir(context: android.content.Context): File = File(context.filesDir, "posters")

        fun frameDir(context: android.content.Context): File = File(context.filesDir, "frames")

        fun uriFor(fileName: String): Uri = Uri.parse("content://$AUTHORITY/posters/$fileName")
    }
}
