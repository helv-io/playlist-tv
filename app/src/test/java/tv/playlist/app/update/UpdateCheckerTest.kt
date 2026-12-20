package tv.playlist.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {
    private fun release(tag: String, assets: List<Pair<String, String>>, prerelease: Boolean = false): String {
        val list = assets.joinToString(",") { (name, url) ->
            """{"name":"$name","browser_download_url":"$url","size":123}"""
        }
        return """{"tag_name":"$tag","draft":false,"prerelease":$prerelease,"assets":[$list]}"""
    }

    private val base = "https://github.com/helv-io/playlist-tv/releases/download/v1.3.0/"

    @Test fun findsNewerReleaseAndPrefersPlaylistApk() {
        val body = release(
            "v1.3.0",
            listOf(
                "playlist-tv-v1.3.0.ipk" to base + "playlist-tv-v1.3.0.ipk",
                "other.apk" to base + "other.apk",
                "playlist-tv-v1.3.0.apk" to base + "playlist-tv-v1.3.0.apk",
            ),
        )
        val r = UpdateChecker.parseLatest(body, "1.2.2") as UpdateResult.Available
        assertEquals("1.3.0", r.release.version)
        assertTrue(r.release.apkUrl.endsWith("/playlist-tv-v1.3.0.apk"))
    }

    @Test fun sameOrOlderIsUpToDate() {
        val body = release("v1.3.0", listOf("playlist-tv-v1.3.0.apk" to base + "playlist-tv-v1.3.0.apk"))
        assertEquals(UpdateResult.UpToDate, UpdateChecker.parseLatest(body, "1.3.0"))
        assertEquals(UpdateResult.UpToDate, UpdateChecker.parseLatest(body, "1.10.0"))
    }

    @Test fun ignoresPreReleaseAndForeignHosts() {
        val pre = release("v1.4.0", listOf("playlist-tv-v1.4.0.apk" to base + "playlist-tv-v1.4.0.apk"), prerelease = true)
        assertEquals(UpdateResult.UpToDate, UpdateChecker.parseLatest(pre, "1.3.0"))
        val foreign = release("v1.4.0", listOf("playlist-tv-v1.4.0.apk" to "https://evil.example.com/y.apk"))
        assertTrue(UpdateChecker.parseLatest(foreign, "1.3.0") is UpdateResult.Failed)
        assertFalse(UpdateChecker.isAllowedApkUrl("http://github.com/x.apk"))
    }
}
