package io.github.nexalloy.manager

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PatchSourceTest {
    private fun repo(url: String) = PatchSource.create("test", url).githubRepository

    @Test
    fun githubRepository() {
        assertEquals("2eno/NexAlloyNext", repo("2eno/NexAlloyNext"))
        assertEquals("2eno/NexAlloyNext", repo("https://github.com/2eno/NexAlloyNext"))
        assertEquals("2eno/NexAlloyNext", repo("https://github.com/2eno/NexAlloyNext/"))
        assertEquals("2eno/NexAlloyNext", repo(" https://github.com/2eno/NexAlloyNext.git "))
        assertEquals("some.org/patches_x", repo("some.org/patches_x"))
    }

    @Test
    fun jsonSourceIsNotARepository() {
        assertNull(repo("https://example.com/patches-bundle.json"))
        assertNull(repo("https://github.com/2eno/NexAlloyNext/releases/latest"))
    }

    @Test
    fun httpSourcesAreRejected() {
        assertFailsWith<SourceException> { PatchSource.create("t", "http://example.com/b.json") }
        assertFailsWith<SourceException> { PatchSource.create("t", "ftp://example.com/b.json") }
        assertFailsWith<SourceException> { PatchSource.create("t", "http://github.com/2eno/x") }
        PatchSource.create("t", "https://example.com/b.json")
    }

    @Test
    fun openRejectsNonHttps() {
        assertFailsWith<SourceException> { SourceClient.open("http://example.com/b.nxb") }
        assertFailsWith<SourceException> { SourceClient.get("file:///etc/passwd") }
    }

    // ── parseGitHubReleases tests ──────────────────────────────────────────

    private fun githubJson(releases: String) = releases

    @Test
    fun parseGitHubReleases_stableReleaseWithNxb() {
        val json = githubJson("""
            [
              {
                "tag_name": "v2.0.0",
                "draft": false,
                "prerelease": false,
                "body": "Stable release",
                "html_url": "https://github.com/owner/repo/releases/tag/v2.0.0",
                "assets": [
                  { "name": "bundle-2.0.nxb", "browser_download_url": "https://example.com/bundle.nxb" }
                ]
              }
            ]
        """.trimIndent()
        )
        val release = SourceClient.parseGitHubReleases(json, "owner/repo", false)
        assertEquals("v2.0.0", release.version)
        assertEquals("Stable release", release.changelog)
        assertEquals("https://github.com/owner/repo/releases/tag/v2.0.0", release.pageUrl)
        assertEquals(1, release.bundles.size)
        assertEquals("bundle-2.0.nxb", release.bundles[0].fileName)
        assertEquals("https://example.com/bundle.nxb", release.bundles[0].url)
    }

    @Test
    fun parseGitHubReleases_skipsDraft() {
        val json = githubJson("""
            [
              {
                "tag_name": "v1.0.0",
                "draft": true,
                "prerelease": false,
                "body": "Draft",
                "html_url": "https://github.com/owner/repo/releases/tag/v1.0.0",
                "assets": [
                  { "name": "bundle.nxb", "browser_download_url": "https://example.com/bundle.nxb" }
                ]
              },
              {
                "tag_name": "v0.9.0",
                "draft": false,
                "prerelease": false,
                "body": "Published",
                "html_url": "https://github.com/owner/repo/releases/tag/v0.9.0",
                "assets": [
                  { "name": "bundle-0.9.nxb", "browser_download_url": "https://example.com/bundle-0.9.nxb" }
                ]
              }
            ]
        """.trimIndent()
        )
        val release = SourceClient.parseGitHubReleases(json, "owner/repo", false)
        assertEquals("v0.9.0", release.version)
    }

    @Test
    fun parseGitHubReleases_onlyPrereleases_fallsBack() {
        val json = githubJson("""
            [
              {
                "tag_name": "v0.1.0-alpha",
                "draft": false,
                "prerelease": true,
                "body": "Alpha",
                "html_url": "https://github.com/owner/repo/releases/tag/v0.1.0-alpha",
                "assets": [
                  { "name": "alpha.nxb", "browser_download_url": "https://example.com/alpha.nxb" }
                ]
              }
            ]
        """.trimIndent()
        )
        // Without stable releases, the code falls back to prereleases automatically
        val release = SourceClient.parseGitHubReleases(json, "owner/repo", false)
        assertEquals("v0.1.0-alpha", release.version)
        // With the flag, same result
        val release2 = SourceClient.parseGitHubReleases(json, "owner/repo", true)
        assertEquals("v0.1.0-alpha", release2.version)
    }

    @Test
    fun parseGitHubReleases_noNxbAsset_throws() {
        val json = githubJson("""
            [
              {
                "tag_name": "v1.0.0",
                "draft": false,
                "prerelease": false,
                "body": "No bundles",
                "html_url": "https://github.com/owner/repo/releases/tag/v1.0.0",
                "assets": [
                  { "name": "changelog.md", "browser_download_url": "https://example.com/README.md" }
                ]
              }
            ]
        """.trimIndent()
        )
        val exc = assertFailsWith<SourceException> {
            SourceClient.parseGitHubReleases(json, "owner/repo", false)
        }
        assertTrue(exc.message!!.contains("contains a .nxb"))
    }

    @Test
    fun parseGitHubReleases_malformedAssetMissingName() {
        val json = githubJson("""
            [
              {
                "tag_name": "v1.0.0",
                "draft": false,
                "prerelease": false,
                "body": "Bad asset",
                "html_url": "https://github.com/owner/repo/releases/tag/v1.0.0",
                "assets": [
                  { "name": "valid.nxb", "browser_download_url": "https://example.com/valid.nxb" },
                  { "browser_download_url": "https://example.com/bundle.nxb" }
                ]
              }
            ]
        """.trimIndent()
        )
        val exc = assertFailsWith<SourceException> {
            SourceClient.parseGitHubReleases(json, "owner/repo", false)
        }
        // Should be SourceException, not raw JSONException
        assertTrue(exc.message!!.contains("Malformed asset entry"))
    }

    @Test
    fun parseGitHubReleases_malformedAssetMissingDownloadUrl() {
        val json = githubJson("""
            [
              {
                "tag_name": "v1.0.0",
                "draft": false,
                "prerelease": false,
                "body": "Bad asset",
                "html_url": "https://github.com/owner/repo/releases/tag/v1.0.0",
                "assets": [
                  { "name": "bundle.nxb" }
                ]
              }
            ]
        """.trimIndent()
        )
        val exc = assertFailsWith<SourceException> {
            SourceClient.parseGitHubReleases(json, "owner/repo", false)
        }
        assertTrue(exc.message!!.contains("Malformed asset entry"))
    }

    @Test
    fun parseGitHubReleases_invalidJson() {
        val exc = assertFailsWith<SourceException> {
            SourceClient.parseGitHubReleases("not json at all", "owner/repo", false)
        }
        assertTrue(exc.message!!.contains("Failed to parse releases JSON"))
    }

    @Test
    fun parseGitHubReleases_mixedAssets_skipsNonNxb() {
        val json = githubJson("""
            [
              {
                "tag_name": "v1.0.0",
                "draft": false,
                "prerelease": false,
                "body": "Mixed",
                "html_url": "https://github.com/owner/repo/releases/tag/v1.0.0",
                "assets": [
                  { "name": "changelog.txt", "browser_download_url": "https://example.com/changelog.txt" },
                  { "name": "bundle.nxb", "browser_download_url": "https://example.com/bundle.nxb" },
                  { "name": "readme.md", "browser_download_url": "https://example.com/readme.md" }
                ]
              }
            ]
        """.trimIndent()
        )
        val release = SourceClient.parseGitHubReleases(json, "owner/repo", false)
        assertEquals("v1.0.0", release.version)
        assertEquals(1, release.bundles.size)
        assertEquals("bundle.nxb", release.bundles[0].fileName)
    }

    // ── parseJsonRelease tests ─────────────────────────────────────────────

    @Test
    fun parseJsonRelease_valid() {
        val json = """
            {
              "version": "1.2.3",
              "download_url": "https://example.com/bundle.nxb",
              "description": "Fixes and improvements"
            }
        """.trimIndent()
        val release = SourceClient.parseJsonRelease(json, "https://example.com/bundle.json")
        assertEquals("1.2.3", release.version)
        assertEquals("Fixes and improvements", release.changelog)
        assertEquals(null, release.pageUrl)
        assertEquals(1, release.bundles.size)
        assertEquals("bundle.nxb", release.bundles[0].fileName)
    }

    @Test
    fun parseJsonRelease_noDownloadUrl() {
        val json = """
            {
              "version": "1.0.0",
              "description": "No download"
            }
        """.trimIndent()
        val exc = assertFailsWith<SourceException> {
            SourceClient.parseJsonRelease(json, "https://example.com/bundle.json")
        }
        assertTrue(exc.message!!.contains("no download_url"))
    }

    @Test
    fun parseJsonRelease_malformedJson() {
        val exc = assertFailsWith<SourceException> {
            SourceClient.parseJsonRelease("not json", "https://example.com/bundle.json")
        }
        assertTrue(exc.message!!.contains("Failed to parse release JSON"))
    }

    @Test
    fun parseJsonRelease_defaultsVersionToFilename() {
        val json = """
            {
              "download_url": "https://example.com/path/to/mybundle.nxb"
            }
        """.trimIndent()
        val release = SourceClient.parseJsonRelease(json, "https://example.com/source.json")
        // When no "version" field, optString returns the default = full downloadUrl
        assertEquals("https://example.com/path/to/mybundle.nxb", release.version)
    }
}
