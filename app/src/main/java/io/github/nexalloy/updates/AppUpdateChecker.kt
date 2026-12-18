package io.github.nexalloy.updates

import io.github.nexalloy.core.BuildConfig
import io.github.nexalloy.manager.SourceClient
import org.json.JSONArray
import org.json.JSONObject

/** A release version `major.minor.patch`, ordered component by component. */
data class AppVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<AppVersion> {
    override fun compareTo(other: AppVersion) =
        compareValuesBy(this, other, AppVersion::major, AppVersion::minor, AppVersion::patch)

    companion object {
        private val TAG = Regex("""v?(\d+)\.(\d+)\.(\d+)(-.*)?""")

        /** The version a tag `X.Y.Z` or `X.Y.Z-suffix` stands for; null for other tags (e.g. nightly builds) or numbers that do not fit an Int. */
        fun parse(tag: String): AppVersion? {
            val g = TAG.matchEntire(tag)?.groupValues ?: return null
            return AppVersion(
                g[1].toIntOrNull() ?: return null,
                g[2].toIntOrNull() ?: return null,
                g[3].toIntOrNull() ?: return null,
            )
        }
    }
}

/** A release of NexAlloy itself. */
class AppRelease(
    val tag: String,
    val version: AppVersion,
    val notes: String,
    val pageUrl: String,
    /** Download URL of the APK asset, if the release has one. */
    val apkUrl: String?,
) {
    val isNewer get() = isNewerThan(AppUpdateChecker.currentVersion)

    fun isNewerThan(current: AppVersion?) = current == null || version > current
}

/** Checks the GitHub releases of NexAlloy for updates. Blocking; call off the main thread. */
object AppUpdateChecker {
    /** The running app's version; null if VERSION_NAME is not `X.Y.Z`. */
    val currentVersion: AppVersion? get() = AppVersion.parse(BuildConfig.VERSION_NAME)

    /** The latest release, preferring stable ones; pre-releases count while there is no stable release. */
    fun latest(): AppRelease? =
        selectLatest(SourceClient.get("https://api.github.com/repos/${BuildConfig.UPDATE_REPOSITORY}/releases?per_page=20"))

    /** Picks the latest release from a GitHub releases JSON array. Malformed entries are skipped individually. */
    fun selectLatest(json: String): AppRelease? {
        val releases = JSONArray(json)
        val parsed = (0 until releases.length()).mapNotNull { parseRelease(releases.optJSONObject(it)) }
        val stable = parsed.filter { !it.second }
        return (stable.ifEmpty { parsed }).maxByOrNull { it.first.version }?.first
    }

    /** The release and whether it is a pre-release, or null for drafts, non-version tags and entries missing required fields. */
    private fun parseRelease(o: JSONObject?): Pair<AppRelease, Boolean>? {
        o ?: return null
        if (o.optBoolean("draft")) return null
        val tag = o.optString("tag_name").takeIf { it.isNotEmpty() } ?: return null
        val version = AppVersion.parse(tag) ?: return null
        val pageUrl = o.optString("html_url").takeIf { it.isNotEmpty() } ?: return null
        val assets = o.optJSONArray("assets")
        val apk = assets?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
            ?.firstOrNull { it.optString("name").endsWith(".apk") }
            ?.optString("browser_download_url")?.takeIf { it.isNotEmpty() }
        return AppRelease(tag, version, o.optString("body"), pageUrl, apk) to o.optBoolean("prerelease")
    }
}
