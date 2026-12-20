package tv.playlist.app.home

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

object TileAccess {
    fun grant(context: Context, uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
        for (pkg in readers(context)) {
            try {
                context.grantUriPermission(pkg, uri, flags)
            } catch (_: Exception) {
            }
        }
    }

    fun readers(context: Context): Set<String> {
        val manager = context.packageManager
        val names = LinkedHashSet<String>()
        fun collect(category: String) {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(category)
            val matches = try {
                manager.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            } catch (_: Exception) {
                emptyList()
            }
            for (match in matches) {
                val name = match.activityInfo?.packageName ?: continue
                if (name != context.packageName) names += name
            }
        }
        collect(Intent.CATEGORY_HOME)
        collect(Intent.CATEGORY_LEANBACK_LAUNCHER)
        names += "com.android.providers.tv"
        names.remove(context.packageName)
        return names
    }
}
