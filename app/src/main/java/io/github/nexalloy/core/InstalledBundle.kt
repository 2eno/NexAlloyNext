package io.github.nexalloy.core

import android.content.SharedPreferences
import io.github.nexalloy.AppTarget
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

/**
 * A patch bundle installed through the manager.
 *
 * The registry of installed bundles lives in the remote preferences, so hooked apps know which
 * bundles target them without loading every bundle. The bundle APK itself is a remote file.
 */
data class InstalledBundle(
    /** Package name of the bundle APK. */
    val id: String,
    val name: String,
    val version: String,
    val versionCode: Long,
    val author: String,
    val description: String,
    /** Name of the remote file holding the bundle APK. */
    val fileName: String,
    val enabled: Boolean,
    /** Id of the [PatchSource] the bundle was installed from, or null if imported from a file. */
    val sourceId: String?,
    /** Package name to display name of every app the bundle patches. */
    val apps: Map<String, String>,
    /** Package id of the bundle's resources, 0 if unknown. */
    val resourcePackageId: Int = 0,
    /** Package name to the app versions the bundle was tested with, newest first. */
    val targets: Map<String, List<AppTarget>> = emptyMap(),
    /** Package name to the brand color (0xRRGGBB) the bundle declares for the app. */
    val appIconColors: Map<String, Int> = emptyMap(),
) {
    /** The version this bundle recommends for an app, or null for any version. */
    fun recommendedVersion(packageName: String): String? =
        targets[packageName]?.let { targets -> (targets.firstOrNull { !it.experimental } ?: targets.firstOrNull())?.version }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("version", version)
        .put("versionCode", versionCode)
        .put("author", author)
        .put("description", description)
        .put("fileName", fileName)
        .put("enabled", enabled)
        .put("sourceId", sourceId)
        .put("apps", JSONObject(apps))
        .put("resourcePackageId", resourcePackageId)
        .put("appIconColors", JSONObject(appIconColors.mapValues { it.value }))
        .put("targets", JSONObject().apply {
            targets.forEach { (packageName, versions) ->
                put(packageName, JSONArray().apply {
                    versions.forEach { put(JSONObject().put("version", it.version).put("experimental", it.experimental)) }
                })
            }
        })

    companion object {
        fun fromJson(json: JSONObject) = InstalledBundle(
            id = json.getString("id"),
            name = json.getString("name"),
            version = json.getString("version"),
            versionCode = json.optLong("versionCode"),
            author = json.optString("author"),
            description = json.optString("description"),
            fileName = json.getString("fileName"),
            enabled = json.optBoolean("enabled", true),
            sourceId = json.optString("sourceId").takeIf { it.isNotEmpty() && it != "null" },
            apps = json.getJSONObject("apps").let { apps ->
                apps.keys().asSequence().associateWith { apps.getString(it) }
            },
            resourcePackageId = json.optInt("resourcePackageId"),
            appIconColors = json.optJSONObject("appIconColors")?.let { colors ->
                colors.keys().asSequence().associateWith { colors.getInt(it) }
            }.orEmpty(),
            targets = json.optJSONObject("targets")?.let { targets ->
                targets.keys().asSequence().associateWith { packageName ->
                    val array = targets.getJSONArray(packageName)
                    (0 until array.length()).map { array.getJSONObject(it) }
                        .map { AppTarget(it.getString("version"), it.optBoolean("experimental")) }
                }
            }.orEmpty(),
        )
    }
}

/** Reads and writes the installed bundles in the shared remote preferences. */
object BundleRegistry {
    /** Remote preferences group shared with hooked apps. */
    const val PREFS_GROUP = "bundles"
    private const val KEY = "installed"

    /** The installed bundles, none if the registry is corrupt. */
    fun read(prefs: SharedPreferences): List<InstalledBundle> =
        try { readOrThrow(prefs) } catch (_: JSONException) { emptyList() }

    /** Like [read], but throws a [JSONException] if the registry is corrupt. */
    fun readOrThrow(prefs: SharedPreferences): List<InstalledBundle> {
        val array = JSONArray(prefs.getString(KEY, null) ?: return emptyList())
        // A broken entry only drops itself, the other bundles keep loading.
        return (0 until array.length()).mapNotNull { i ->
            runCatching { InstalledBundle.fromJson(array.getJSONObject(i)) }.getOrNull()
        }
    }

    /** Replaces the installed bundles. Throws an [IOException] and keeps the previous ones if they cannot be stored. */
    fun write(prefs: SharedPreferences, bundles: List<InstalledBundle>) {
        val array = JSONArray()
        bundles.forEach { array.put(it.toJson()) }
        val previous = prefs.getString(KEY, null)
        var stored = false
        try {
            stored = prefs.edit().putString(KEY, array.toString()).commit()
        } finally {
            // The remote preferences keep the new value in memory even if storing it failed. Put the previous one
            // back, or the manager would show bundles that are not stored, and store them with its next change.
            if (!stored) runCatching { prefs.edit().putString(KEY, previous).commit() }
        }
        if (!stored) throw IOException("The list of installed bundles could not be saved.")
    }
}
