package org.samesame.notes.core.update

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ReleaseParsingTest {

    private val sha = "a".repeat(64)

    private fun releasesJson(
        tag: String = "v0.5.0-alpha",
        draft: Boolean = false,
        prerelease: Boolean = true,
        apkName: String = "SameSame-notes-release.apk",
        digest: String? = "sha256:$sha",
        url: String = "https://github.com/Rishi-Bhati/samesame_notes/releases/download/$tag/$apkName",
    ) = """
        [{"tag_name":"$tag","name":"$tag","draft":$draft,"prerelease":$prerelease,
          "body":"What's new\\n- Live sync","html_url":"https://github.com/Rishi-Bhati/samesame_notes/releases/tag/$tag",
          "assets":[
            {"id":1,"name":"update.json","size":120,
             "browser_download_url":"https://github.com/Rishi-Bhati/samesame_notes/releases/download/$tag/update.json"},
            {"id":2,"name":"$apkName","size":1234,"digest":${if (digest == null) "null" else "\"$digest\""},
             "browser_download_url":"$url"}
          ]}]
    """.trimIndent()

    @Test fun parsesReleaseList() {
        val release = parseReleases(releasesJson()).single()
        assertThat(release.tag).isEqualTo("v0.5.0-alpha")
        assertThat(release.version).isEqualTo(ReleaseVersion.parse("0.5.0-alpha"))
        assertThat(release.prerelease).isTrue()
        assertThat(release.notes).contains("Live sync")
        assertThat(release.assets).hasSize(2)
        assertThat(release.assets[1].sha256).isEqualTo(sha)
    }

    @Test fun draftAndBrokenEntriesAreDropped() {
        val json = """
            [{"tag_name":"v0.5.0-alpha","draft":true,"assets":[]},
             {"tag_name":"not-a-version","assets":[]},
             {"tag_name":"v0.4.0","draft":false,"assets":[]},
             "junk"]
        """.trimIndent()
        val releases = parseReleases(json)
        assertThat(releases.map { it.tag }).containsExactly("v0.4.0")
        assertThat(parseReleases("<html>")).isEmpty()
        assertThat(parseReleases("{}")).isEmpty()
    }

    @Test fun foreignAssetUrlsAreDropped() {
        val json = releasesJson(url = "https://evil.example/app.apk")
        assertThat(parseReleases(json).single().assets.map { it.name }).containsExactly("update.json")
    }

    @Test fun parsesManifest() {
        val manifest = parseUpdateManifest(
            """
            {"versionCode":12,"versionName":"0.5.0-alpha",
             "apks":{"release":{"name":"SameSame-notes-release.apk","sha256":"$sha"},
                     "debug":{"name":"SameSame-notes-debug.apk","sha256":"${"b".repeat(64)}"}}}
            """.trimIndent(),
        )!!
        assertThat(manifest.versionCode).isEqualTo(12L)
        assertThat(manifest.versionName).isEqualTo("0.5.0-alpha")
        assertThat(manifest.assets["release"]!!.name).isEqualTo("SameSame-notes-release.apk")
        assertThat(manifest.assets["release"]!!.sha256).isEqualTo(sha)
    }

    @Test fun badManifestsAreRejected() {
        assertThat(parseUpdateManifest("{}")).isNull()
        assertThat(parseUpdateManifest("""{"versionCode":0,"versionName":"1.0.0","apks":{}}""")).isNull()
        assertThat(parseUpdateManifest("""{"versionCode":12,"versionName":"nope","apks":{}}""")).isNull()
        assertThat(parseUpdateManifest("""{"versionCode":12,"versionName":"1.0.0","apks":{}}""")).isNotNull()
    }

    @Test fun selectsNewestAllowedRelease() {
        val releases = listOf(
            entry("v0.4.2-alpha", "0.4.2-alpha", prerelease = true),
            entry("v0.5.0-alpha", "0.5.0-alpha", prerelease = true),
            entry("v0.5.0", "0.5.0", prerelease = false),
        )
        assertThat(selectRelease(releases, ReleaseVersion.parse("0.4.1-alpha"), allowPrereleases = true)!!.tag)
            .isEqualTo("v0.5.0")
        assertThat(selectRelease(releases, ReleaseVersion.parse("0.4.1-alpha"), allowPrereleases = false)!!.tag)
            .isEqualTo("v0.5.0")
        assertThat(selectRelease(releases, ReleaseVersion.parse("0.5.0"), allowPrereleases = true)).isNull()
    }

    @Test fun prereleasesSkippedForStableInstalls() {
        val releases = listOf(entry("v0.6.0-beta", "0.6.0-beta", prerelease = true))
        assertThat(selectRelease(releases, ReleaseVersion.parse("0.5.0"), allowPrereleases = false)).isNull()
        assertThat(selectRelease(releases, ReleaseVersion.parse("0.5.0"), allowPrereleases = true)!!.tag)
            .isEqualTo("v0.6.0-beta")
    }

    @Test fun selectsFlavourAssetFromManifestOrName() {
        val release = parseReleases(releasesJson()).single()
        val manifest = UpdateManifest(
            12,
            "0.5.0-alpha",
            mapOf("release" to ManifestAsset("SameSame-notes-release.apk", sha)),
        )
        assertThat(selectApkAsset(release, manifest, UpdateFlavour.Release)!!.name)
            .isEqualTo("SameSame-notes-release.apk")
        assertThat(selectApkAsset(release, null, UpdateFlavour.Release)!!.name)
            .isEqualTo("SameSame-notes-release.apk")
        assertThat(selectApkAsset(release, null, UpdateFlavour.Debug)).isNull()
    }

    @Test fun digestsAndShaFiles() {
        assertThat(parseDigest("sha256:${sha.uppercase()}")).isEqualTo(sha)
        assertThat(parseDigest(sha)).isEqualTo(sha)
        assertThat(parseDigest("sha256:nope")).isNull()
        assertThat(parseSha256File("$sha  SameSame-notes-release.apk\n")).isEqualTo(sha)
        assertThat(parseSha256File("$sha  SameSame-notes-release.apk\r\n")).isEqualTo(sha)
        assertThat(parseSha256File("nope")).isNull()
    }

    @Test fun onlyOurRepositoryUrlsSurvive() {
        assertThat(isRepositoryUrl("https://github.com/Rishi-Bhati/samesame_notes/releases/tag/v1.0.0")).isTrue()
        listOf(
            "http://github.com/Rishi-Bhati/samesame_notes/releases",
            "https://github.com.evil.example/Rishi-Bhati/samesame_notes/releases",
            "https://github.com@evil.example/Rishi-Bhati/samesame_notes/releases",
            "https://user:pw@github.com/Rishi-Bhati/samesame_notes/releases",
            "https://github.com:444/Rishi-Bhati/samesame_notes/releases",
            "https://github.com/Rishi-Bhati/samesame_notes/%2e%2e/evil",
            "https://github.com/Rishi-Bhati/samesame_notes_evil/releases",
            "https://github.com/Rishi-Bhati/other/releases",
        ).forEach { assertThat(isRepositoryUrl(it)).isFalse() }

        val asset = "https://github.com/Rishi-Bhati/samesame_notes/releases/download/v1.0.0/app.apk"
        assertThat(isAssetUrl(asset)).isTrue()
        assertThat(isAssetUrl("https://objects.githubusercontent.com/x/y.apk")).isTrue()
        assertThat(isAssetUrl("https://evil.example/app.apk")).isFalse()
        assertThat(isAssetUrl("https://objects.githubusercontent.com.evil.example/x")).isFalse()
    }

    private fun entry(tag: String, version: String, prerelease: Boolean) = ReleaseEntry(
        tag = tag,
        version = ReleaseVersion.parse(version)!!,
        draft = false,
        prerelease = prerelease,
        notes = "",
        pageUrl = null,
        assets = emptyList(),
    )
}
