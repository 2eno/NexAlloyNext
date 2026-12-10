package io.github.nexalloy.manager

import android.content.Context
import android.content.SharedPreferences
import io.github.nexalloy.core.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.UUID

/**
 * A place NexAlloy downloads patch bundles from, like a Morphe patch source.
 *
 * [url] is either a GitHub repository (`owner/repo` or `https://github.com/owner/repo`), whose
 * latest release provides the bundles as `.nxb` assets, or the URL of a bundle JSON file:
 * ```json
 * { "version": "1.2.0", "download_url": "https://…/bundle.nxb", "description": "changelog", "sha256": "<hex>" }
 * ```
 * `sha256` is optional. GitHub assets provide it as their `digest` or a `<name>.sha256` companion asset.
 * A bundle whose stated checksum cannot be fetched or parsed is not installed.
 */
data class PatchSource(
    val id: String,
    val name: String,
    val url: String,
    /** Also consider GitHub pre-releases. */
    val prerelease: Boolean = false,
    /** Release version whose bundles are installed, null if none are. */
    val installedVersion: String? = null,
) {
    val githubRepository: String?
        get() = GITHUB_REPO.matchEntire(url.trim().removeSuffix("/").removeSuffix(".git"))?.groupValues?.get(1)

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("url", url)
        .put("prerelease", prerelease)
        .put("installedVersion", installedVersion)

    companion object {
        private val GITHUB_REPO = Regex("""(?:https?://github\.com/)?([\w.-]+/[\w.-]+)""")

        fun fromJson(json: JSONObject) = PatchSource(
            id = json.getString("id"),
            name = json.getString("name"),
            url = json.getString("url"),
            prerelease = json.optBoolean("prerelease"),
            installedVersion = json.optString("installedVersion").takeIf { it.isNotEmpty() && it != "null" },
        )

        fun create(name: String, url: String, prerelease: Boolean = false) =
            PatchSource(UUID.randomUUID().toString(), name, url.trim().also { SourceClient.requireHttps(it) }, prerelease)

        /** The NexAlloy Patches and 2eno Patches bundles. */
        val default = PatchSource(
            id = "default",
            name = "NexAlloy Patches",
            url = "2eno/NexAlloyNext-Patches",
        )
    }
}

/** A release of a [PatchSource]. */
class SourceRelease(
    val version: String,
    val changelog: String,
    val pageUrl: String?,
    val bundles: List<SourceBundle>,
)

/**
 * A bundle file of a release; [sha256] is the hex hash the source states for it, if any.
 * If it states one that cannot be fetched or parsed, [checksumError] says why and the bundle must not be installed.
 */
data class SourceBundle(
    val fileName: String,
    val url: String,
    val sha256: String? = null,
    val checksumError: String? = null,
)

/** Persists the configured sources in the manager's own preferences. */
class SourceStore(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("sources", Context.MODE_PRIVATE))

    fun all(): List<PatchSource> {
        val raw = prefs.getString(KEY, null) ?: return listOf(PatchSource.default)
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return listOf(PatchSource.default)
        // A broken entry only drops itself, the other sources are kept.
        val sources = (0 until array.length()).mapNotNull { i ->
            runCatching { PatchSource.fromJson(array.getJSONObject(i)) }.getOrNull()
        }
        return if (sources.isEmpty() && array.length() > 0) listOf(PatchSource.default) else sources
    }

    fun get(id: String) = all().find { it.id == id }

    /** Creates a source from [name] and [url] and saves it. Returns the source, or the failure if [url] was rejected. */
    fun add(name: String, url: String, prerelease: Boolean): Result<PatchSource> = runCatching {
        PatchSource.create(name.trim().ifEmpty { url.trim().substringAfterLast('/') }, url.trim(), prerelease)
    }.onSuccess { save(it) }

    fun save(source: PatchSource) = synchronized(lock) { write(all().filter { it.id != source.id } + source) }

    fun remove(id: String) = synchronized(lock) { write(all().filter { it.id != id }) }

    /** Changes the stored source [id]; does nothing if it has been removed meanwhile. */
    fun update(id: String, transform: (PatchSource) -> PatchSource) = synchronized(lock) {
        write(all().map { if (it.id == id) transform(it) else it })
    }

    private fun write(sources: List<PatchSource>) {
        val array = JSONArray()
        sources.forEach { array.put(it.toJson()) }
        prefs.edit().putString(KEY, array.toString()).apply()
    }

    private companion object {
        const val KEY = "sources"

        /** Shared by all instances, as they read and write the same preferences. */
        val lock = Any()
    }
}

/** Fetches releases of patch sources. Blocking; call off the main thread. */
object SourceClient {
    const val BUNDLE_EXTENSION = ".nxb"

    fun latestRelease(source: PatchSource): SourceRelease {
        val repository = source.githubRepository
        return if (repository != null && !source.url.contains("raw.githubusercontent.com")) {
            latestGitHubRelease(repository, source.prerelease)
        } else {
            jsonRelease(source.url)
        }
    }

    private fun latestGitHubRelease(repository: String, prerelease: Boolean): SourceRelease =
        parseGitHubReleases(get("https://api.github.com/repos/$repository/releases?per_page=20"), repository, prerelease, ::get)

    /**
     * Parse a GitHub releases API JSON response and extract the latest release containing
     * `.nxb` patch bundles.
     *
     * Skips drafts, filters for releases that have at least one `.nxb` asset, applies the
     * prerelease fallback logic, and returns a [SourceRelease] with the bundle details.
     * [fetch] loads the `.sha256` companion assets.
     * Malformed asset entries (missing name, missing download URL, or non-object elements)
     * are silently skipped — matching the policy in [hasNxbAsset].
     *
     * @throws SourceException if the JSON is invalid or no valid release is found.
     */
    internal fun parseGitHubReleases(
        body: String,
        repository: String,
        prerelease: Boolean,
        fetch: (String) -> String = ::get,
    ): SourceRelease {
        val releases: JSONArray
        try {
            releases = JSONArray(body)
        } catch (e: Exception) {
            throw SourceException("Failed to parse releases JSON for $repository: ${e.message}")
        }

        val candidates = (0 until releases.length()).map { releases.getJSONObject(it) }
            .filter { !it.optBoolean("draft") }
            .filter { hasNxbAsset(it) }

        // Without a stable release, fall back to pre-releases, e.g. for projects still in alpha.
        val allowPrerelease = prerelease || candidates.none { !it.optBoolean("prerelease") }
        for (release in candidates) {
            if (release.optBoolean("prerelease") && !allowPrerelease) continue
            val bundles = parseNxbBundles(release, fetch)
            if (bundles.isEmpty()) continue
            return SourceRelease(
                version = release.getString("tag_name"),
                changelog = release.optString("body"),
                pageUrl = release.optString("html_url"),
                bundles = bundles,
            )
        }
        throw SourceException("No release of $repository contains a $BUNDLE_EXTENSION patch bundle")
    }

    /** Returns true if the release has at least one asset whose name ends with [BUNDLE_EXTENSION]. */
    private fun hasNxbAsset(release: JSONObject): Boolean {
        val assets = release.optJSONArray("assets") ?: return false
        var found = false
        for (i in 0 until assets.length()) {
            try {
                val name = assets.getJSONObject(i).getString("name")
                if (name.endsWith(BUNDLE_EXTENSION)) {
                    found = true
                    break
                }
            } catch (e: Exception) {
                // malformed asset — skip
            }
        }
        return found
    }

    /** Parses the `.nxb` assets of a release JSON object into bundles with their stated checksums. */
    private fun parseNxbBundles(release: JSONObject, fetch: (String) -> String): List<SourceBundle> {
        val assets = release.optJSONArray("assets") ?: return emptyList()
        val all = (0 until assets.length()).mapNotNull { assets.optJSONObject(it) }
        return all.mapNotNull { asset ->
            // Skip any asset entry that cannot be processed — same policy as hasNxbAsset
            val name = runCatching { asset.getString("name") }.getOrNull()
                ?.takeIf { it.endsWith(BUNDLE_EXTENSION) } ?: return@mapNotNull null
            val url = runCatching { asset.getString("browser_download_url") }.getOrNull()
                ?: return@mapNotNull null
            val sidecar = all.find { it.optString("name") == "$name.sha256" }
            val digest = asset.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")
            val digestHash = parseSha256(digest)
            when {
                digestHash != null -> SourceBundle(name, url, digestHash)
                // A failure is kept for the install, so it does not break the update check.
                sidecar != null -> runCatching { fetch(sidecar.getString("browser_download_url")) }.fold(
                    onSuccess = { bundleWithChecksum(name, url, it) },
                    onFailure = {
                        SourceBundle(name, url, checksumError = "The SHA-256 checksum of $name could not be fetched: ${it.message ?: it}")
                    },
                )
                digest != null -> bundleWithChecksum(name, url, digest)
                else -> SourceBundle(name, url)
            }
        }
    }

    private fun jsonRelease(url: String): SourceRelease = parseJsonRelease(get(url), url)

    /**
     * Parse a JSON release file and produce a [SourceRelease].
     *
     * @throws SourceException if [body] lacks a `download_url` field or is invalid.
     */
    internal fun parseJsonRelease(body: String, url: String): SourceRelease {
        val json: JSONObject
        try {
            json = JSONObject(body)
        } catch (e: Exception) {
            throw SourceException("Failed to parse release JSON from $url: ${e.message}")
        }
        val downloadUrl = json.optString("download_url").takeIf { it.isNotEmpty() }
            ?: throw SourceException("$url has no download_url")
        val fileName = downloadUrl.substringAfterLast('/')
        // isNull: Android's optString turns an explicit null into "null".
        val checksum = if (json.isNull("sha256")) "" else json.optString("sha256")
        return SourceRelease(
            version = json.optString("version", downloadUrl),
            changelog = json.optString("description"),
            pageUrl = null,
            bundles = listOf(
                if (checksum.isEmpty()) SourceBundle(fileName, downloadUrl) else bundleWithChecksum(fileName, downloadUrl, checksum)
            ),
        )
    }

    /** A bundle whose source states the checksum [text], which may turn out to be malformed. */
    private fun bundleWithChecksum(fileName: String, url: String, text: String): SourceBundle {
        val hash = parseSha256(text)
        return SourceBundle(
            fileName, url, hash,
            checksumError = if (hash == null) "The SHA-256 checksum stated for $fileName is not valid" else null,
        )
    }

    /** The lowercase hex SHA-256 in [text], which may be a `sha256sum` line (`<hex>  file`); null if there is none. */
    internal fun parseSha256(text: String?): String? =
        text?.trim()?.substringBefore(' ')?.lowercase()?.takeIf { SHA256.matches(it) }

    private val SHA256 = Regex("[0-9a-f]{64}")

    fun get(url: String): String =
        open(url, SizeLimits.MAX_JSON_BYTES).inputStream.use { it.readTextLimited(SizeLimits.MAX_JSON_BYTES, url) }

    /**
     * Rejects every URL with an explicit scheme other than https. Scheme-less input such as the
     * `owner/repo` shorthand is left alone, it only ever resolves to https://github.com.
     */
    fun requireHttps(url: String) {
        val trimmed = url.trim()
        if (trimmed.contains("://") || trimmed.startsWith("//")) {
            val scheme = runCatching { URI(trimmed).scheme }.getOrNull()
            if (!"https".equals(scheme, ignoreCase = true)) throw SourceException("Only https:// URLs are allowed: $url")
        }
    }

    /** Opens [url] (https only); rejects responses whose declared Content-Length exceeds [maxBytes]. */
    fun open(url: String, maxBytes: Long = SizeLimits.MAX_BUNDLE_BYTES): HttpURLConnection {
        if (!url.trim().startsWith("https://", ignoreCase = true)) throw SourceException("Only https:// URLs are allowed: $url")
        val connection = URL(url.trim()).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.setRequestProperty("User-Agent", "NexAlloy/${BuildConfig.VERSION_NAME}")
        if (url.startsWith("https://api.github.com/")) {
            connection.setRequestProperty("Accept", "application/vnd.github+json")
        }
        val code = connection.responseCode
        if (code !in 200..299) throw SourceException("HTTP $code for $url")
        val length = connection.contentLengthLong
        if (length > maxBytes) {
            connection.disconnect()
            throw SourceException("$url is $length bytes, exceeding the limit of ${formatLimit(maxBytes)}")
        }
        return connection
    }
}

class SourceException(message: String) : Exception(message)
