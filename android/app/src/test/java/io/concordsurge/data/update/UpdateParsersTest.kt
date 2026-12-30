package io.concordsurge.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateParsersTest {

    @Test
    fun comparesSemVerAndVersionCodeAccurately() {
        val stable = UpdateReleaseInfo(versionName = "1.2.0", apkUrl = "https://example.com/a.apk")
        val beta = UpdateReleaseInfo(versionName = "1.2.0-beta.1", apkUrl = "https://example.com/b.apk")
        val same = UpdateReleaseInfo(versionName = "1.1.0", apkUrl = "https://example.com/c.apk")
        val higherCode = UpdateReleaseInfo(versionName = "1.1.0", versionCode = 12, apkUrl = "https://example.com/d.apk")
        val lowerCode = UpdateReleaseInfo(versionName = "2.0.0", versionCode = 10, apkUrl = "https://example.com/e.apk")

        assertTrue(UpdateParsers.isNewer(stable, currentVersionCode = 11, currentVersionName = "1.1.0"))
        assertTrue(UpdateParsers.isNewer(beta, currentVersionCode = 11, currentVersionName = "1.1.0"))
        assertTrue(UpdateParsers.isNewer(stable, currentVersionCode = 11, currentVersionName = "1.2.0-beta.1"))
        assertFalse(UpdateParsers.isNewer(same, currentVersionCode = 11, currentVersionName = "1.1.0"))
        assertTrue(UpdateParsers.isNewer(higherCode, currentVersionCode = 11, currentVersionName = "1.1.0"))
        assertFalse(UpdateParsers.isNewer(lowerCode, currentVersionCode = 11, currentVersionName = "1.1.0"))
    }

    @Test
    fun parsesCustomManifestAndResolvesRelativeApkUrl() {
        val sha = "a".repeat(64)
        val raw = """
            {
              "versionName": "v1.3.0",
              "versionCode": 15,
              "releaseNotes": "修复风暴与支持内更新",
              "apkUrl": "concord-surge-v1.3.0-arm64.apk",
              "apkSizeBytes": 48000000,
              "sha256": "$sha"
            }
        """.trimIndent()
        val parsed = UpdateParsers.parseCustomManifest(raw, "http://100.64.0.10:8787/updates/latest.json")
        assertEquals("1.3.0", parsed.versionName)
        assertEquals(15, parsed.versionCode)
        assertEquals("http://100.64.0.10:8787/updates/concord-surge-v1.3.0-arm64.apk", parsed.apkUrl)
        assertEquals("concord-surge-v1.3.0-arm64.apk", parsed.apkFileName)
        assertEquals(sha, parsed.sha256)
    }

    @Test
    fun parsesGitHubReleasePrefersArm64ReleaseApkAndExtractsChecksum() {
        val sha = "0123456789abcdef".repeat(4)
        val raw = """
            {
              "tag_name": "v1.4.0",
              "name": "Concord Surge v1.4.0",
              "draft": false,
              "prerelease": false,
              "published_at": "2026-12-30T06:00:00Z",
              "html_url": "https://github.com/DaqiGit/concord-surge/releases/tag/v1.4.0",
              "body": "Release notes\nversionCode: 14\nSHA256: $sha",
              "assets": [
                {
                  "name": "app-debug.apk",
                  "size": 100000000,
                  "url": "https://api.github.com/repos/DaqiGit/concord-surge/releases/assets/1",
                  "browser_download_url": "https://github.com/DaqiGit/concord-surge/releases/download/v1.4.0/app-debug.apk"
                },
                {
                  "name": "concord-surge-v1.4.0-arm64-release.apk",
                  "size": 48000000,
                  "url": "https://api.github.com/repos/DaqiGit/concord-surge/releases/assets/2",
                  "browser_download_url": "https://github.com/DaqiGit/concord-surge/releases/download/v1.4.0/concord-surge-v1.4.0-arm64-release.apk"
                },
                {
                  "name": "latest.json",
                  "size": 512,
                  "url": "https://api.github.com/repos/DaqiGit/concord-surge/releases/assets/3",
                  "browser_download_url": "https://github.com/DaqiGit/concord-surge/releases/download/v1.4.0/latest.json"
                }
              ]
            }
        """.trimIndent()
        val candidate = UpdateParsers.parseGitHubReleases(raw, "DaqiGit/concord-surge", includePrerelease = false)
        assertNotNull(candidate)
        assertEquals("1.4.0", candidate!!.release.versionName)
        assertEquals(14, candidate.release.versionCode)
        assertEquals("concord-surge-v1.4.0-arm64-release.apk", candidate.release.apkFileName)
        assertEquals(sha, candidate.release.sha256)
        assertNotNull(candidate.manifestAssetUrl)
    }

    @Test
    fun extractsChecksumMatchingTargetFilenameFromSha256Sums() {
        val shaCli = "1".repeat(64)
        val shaApk = "f".repeat(64)
        val sums = """
            $shaCli  concord-cli-darwin-arm64
            $shaApk  concord-surge-v1.4.0-arm64-release.apk
        """.trimIndent()
        assertEquals(shaApk, UpdateParsers.extractSha256FromText(sums, "concord-surge-v1.4.0-arm64-release.apk"))
        assertNull(UpdateParsers.extractSha256FromText("no checksum here", "a.apk"))
    }
}
