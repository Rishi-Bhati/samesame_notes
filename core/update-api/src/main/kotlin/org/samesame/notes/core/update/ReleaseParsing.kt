package org.samesame.notes.core.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

private const val MAX_NOTES = 64 * 1024

/** Reads GitHub's releases list. Entries with an unreadable tag are dropped; a broken document yields an empty list. */
fun parseReleases(json: String): List<ReleaseEntry> {
    val array = runCatching { Json.parseToJsonElement(json) as? JsonArray }.getOrNull() ?: return emptyList()
    return array.mapNotNull { element -> (element as? JsonObject)?.let(::parseRelease) }
}

private fun parseRelease(obj: JsonObject): ReleaseEntry? {
    fun str(key: String) = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    fun flag(key: String) = (obj[key] as? JsonPrimitive)?.booleanOrNull

    val tag = str("tag_name") ?: return null
    val version = ReleaseVersion.parse(tag) ?: return null
    if (flag("draft") == true) return null
    val pageUrl = str("html_url")?.takeIf { isRepositoryUrl(it) }
    val assets = (obj["assets"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(::parseAsset) }
    return ReleaseEntry(
        tag = tag,
        version = version,
        draft = false,
        prerelease = flag("prerelease") == true,
        notes = (str("body") ?: "").take(MAX_NOTES),
        pageUrl = pageUrl,
        assets = assets,
    )
}

private fun parseAsset(obj: JsonObject): ReleaseAsset? {
    fun str(key: String) = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    val id = (obj["id"] as? JsonPrimitive)?.longOrNull ?: return null
    val name = str("name") ?: return null
    val url = str("browser_download_url")?.takeIf { isAssetUrl(it) } ?: return null
    val size = (obj["size"] as? JsonPrimitive)?.longOrNull ?: 0L
    val digest = str("digest")?.let(::parseDigest)
    return ReleaseAsset(id = id, name = name, sizeBytes = size, downloadUrl = url, sha256 = digest)
}

/** `sha256:ABC…` as GitHub publishes it, or a bare hex digest. */
fun parseDigest(raw: String): String? {
    val digest = raw.trim().removePrefix("sha256:").trim()
    return digest.takeIf(::isSha256Hex)?.lowercase()
}

/** A `.sha256` file holds a bare digest or `digest  filename`. */
fun parseSha256File(raw: String): String? {
    val first = raw.lineSequence().firstOrNull()?.trim().orEmpty().substringBefore(' ').substringBefore('\t')
    return first.takeIf(::isSha256Hex)?.lowercase()
}

fun isSha256Hex(value: String): Boolean =
    value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

/** Reads the `update.json` manifest. Null when unusable. */
fun parseUpdateManifest(json: String): UpdateManifest? {
    val obj = runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: return null
    fun str(key: String) = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    val versionCode = (obj["versionCode"] as? JsonPrimitive)?.longOrNull ?: return null
    val versionName = str("versionName") ?: return null
    if (ReleaseVersion.parse(versionName) == null) return null
    if (versionCode <= 0L) return null
    val apks = (obj["apks"] as? JsonObject) ?: return null
    val assets = apks.mapNotNull { (key, value) ->
        val entry = value as? JsonObject ?: return@mapNotNull null
        val name = (entry["name"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return@mapNotNull null
        val sha = (entry["sha256"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            ?.let(::parseDigest) ?: return@mapNotNull null
        key to ManifestAsset(name, sha)
    }.toMap()
    return UpdateManifest(versionCode = versionCode, versionName = versionName, assets = assets)
}

/** The release that should be offered, or null when nothing is newer and allowed. */
fun selectRelease(
    releases: List<ReleaseEntry>,
    installed: ReleaseVersion?,
    allowPrereleases: Boolean,
): ReleaseEntry? {
    if (installed == null) return null
    return releases
        .filter { !it.draft }
        .filter { allowPrereleases || !it.prerelease }
        .filter { it.version > installed }
        .maxByOrNull { it.version }
}

/** The APK asset named by the manifest (or, for a release without `update.json`, the flavour's own name). */
fun selectApkAsset(release: ReleaseEntry, manifest: UpdateManifest?, flavour: UpdateFlavour): ReleaseAsset? {
    val name = manifest?.assets?.get(flavour.key)?.name
    if (name != null) return release.assets.firstOrNull { it.name == name }
    return release.assets.firstOrNull { it.name.endsWith(flavour.assetSuffix, ignoreCase = true) }
}

/** The checksum for the chosen APK: manifest first, then GitHub's asset digest. */
fun expectedSha256(manifest: UpdateManifest?, flavour: UpdateFlavour, asset: ReleaseAsset): String? =
    manifest?.assets?.get(flavour.key)?.sha256 ?: asset.sha256

/** Only https URLs on the repository's own GitHub host, with no credentials, port or traversal, are followed. */
internal const val GITHUB_HOST = "github.com"
internal const val RAW_HOST = "raw.githubusercontent.com"
internal const val OBJECTS_HOST = "objects.githubusercontent.com"
internal const val REPOSITORY_PATH = "/Rishi-Bhati/samesame_notes/"

fun isRepositoryUrl(raw: String): Boolean {
    val uri = runCatching { java.net.URI(raw) }.getOrNull() ?: return false
    if (uri.scheme != "https" || uri.host != GITHUB_HOST) return false
    if (uri.rawUserInfo != null || uri.port != -1) return false
    val path = uri.rawPath ?: return false
    if (!path.startsWith(REPOSITORY_PATH) || path.contains('\\')) return false
    if (hasDotSegment(path)) return false
    return true
}

/** Release assets live on github.com and redirect to objects.githubusercontent.com. */
fun isAssetUrl(raw: String): Boolean {
    val uri = runCatching { java.net.URI(raw) }.getOrNull() ?: return false
    if (uri.scheme != "https" || uri.rawUserInfo != null || uri.port != -1) return false
    return when (uri.host) {
        GITHUB_HOST -> isRepositoryUrl(raw)
        OBJECTS_HOST, RAW_HOST -> {
            val path = uri.rawPath ?: return false
            !path.contains('\\') && !hasDotSegment(path)
        }
        else -> false
    }
}

private fun hasDotSegment(path: String): Boolean =
    path.split('/').any {
        it == "." || it == ".." || it.equals("%2e", true) || it.equals("%2e%2e", true)
    }
