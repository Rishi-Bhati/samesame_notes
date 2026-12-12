package org.samesame.notes.core.update

/** Which APK of a release this install follows: the release build or the debug build. */
enum class UpdateFlavour(val key: String, val assetSuffix: String) {
    Release("release", "-release.apk"),
    Debug("debug", "-debug.apk"),
    ;

    companion object {
        /** The debug package (`org.samesame.notes.debug`) updates from the debug APK asset; a release install from the release one. */
        fun forInstall(debuggable: Boolean, packageName: String): UpdateFlavour =
            if (debuggable || packageName.endsWith(".debug")) Debug else Release
    }
}

/**
 * What the updater knows about the running install. Filled in by the composition root; the update code itself never
 * reads Android APIs, so it can be unit tested with fakes.
 */
data class UpdateConfig(
    val enabled: Boolean,
    val packageName: String,
    val versionCode: Long,
    val versionName: String,
    val flavour: UpdateFlavour,
    /** Alpha/beta installs may update to prereleases; a stable install only takes stable releases. */
    val allowPrereleases: Boolean = ReleaseVersion.parse(versionName)?.isPrerelease ?: false,
    /** Automatic checks run at most this often. A manual check in Settings > About always goes out. */
    val minCheckIntervalMs: Long = 12L * 60L * 60L * 1000L,
    val releasesUrl: String = DEFAULT_RELEASES_URL,
) {
    companion object {
        const val REPOSITORY = "Rishi-Bhati/samesame_notes"
        const val DEFAULT_RELEASES_URL = "https://api.github.com/repos/$REPOSITORY/releases?per_page=10"
        const val MANIFEST_ASSET = "update.json"
    }
}

/** A version such as `0.5.0-alpha`; compares by core, then pre-release label (alpha < beta < rc < stable), then its number. */
class ReleaseVersion private constructor(
    private val major: Int,
    private val minor: Int,
    private val patch: Int,
    private val rank: Int,
    private val number: Int,
) : Comparable<ReleaseVersion> {

    val isPrerelease: Boolean get() = rank < STABLE_RANK

    override fun compareTo(other: ReleaseVersion): Int =
        compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch }, { it.rank }, { it.number })

    override fun equals(other: Any?) = other is ReleaseVersion && compareTo(other) == 0
    override fun hashCode() = listOf(major, minor, patch, rank, number).hashCode()

    override fun toString(): String {
        val suffix = when (rank) {
            0 -> "-alpha$number"
            1 -> "-beta$number"
            2 -> "-rc$number"
            else -> ""
        }
        return "$major.$minor.$patch$suffix"
    }

    companion object {
        private const val STABLE_RANK = 3
        private val pattern = Regex("""^(\d+)\.(\d+)\.(\d+)(?:-([A-Za-z]+)[.-]?(\d*))?$""")

        fun parse(raw: String): ReleaseVersion? {
            var s = raw.trim()
            if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1)
            s = s.substringBefore('+')
            val m = pattern.matchEntire(s) ?: return null
            val (ma, mi, pa, label, num) = m.destructured
            val rank = when (label.lowercase()) {
                "" -> STABLE_RANK
                "alpha" -> 0
                "beta" -> 1
                "rc" -> 2
                else -> return null
            }
            return runCatching {
                ReleaseVersion(ma.toInt(), mi.toInt(), pa.toInt(), rank, if (num.isEmpty()) 0 else num.toInt())
            }.getOrNull()
        }
    }
}

/** One downloadable file of a GitHub release. [sha256] is the asset digest when GitHub supplies one. */
data class ReleaseAsset(
    val id: Long,
    val name: String,
    val sizeBytes: Long,
    val downloadUrl: String,
    val sha256: String?,
)

/** One entry of the releases list. [notes] is the release body ("What's new"). */
data class ReleaseEntry(
    val tag: String,
    val version: ReleaseVersion,
    val draft: Boolean,
    val prerelease: Boolean,
    val notes: String,
    val pageUrl: String?,
    val assets: List<ReleaseAsset>,
)

/** One APK entry of `update.json`. */
data class ManifestAsset(val name: String, val sha256: String)

/**
 * `update.json`, published with every release: the authoritative versionCode/versionName plus the APK names and
 * checksums. Version names in tags compare fine, but only a versionCode tells us Android would accept the upgrade.
 */
data class UpdateManifest(
    val versionCode: Long,
    val versionName: String,
    val assets: Map<String, ManifestAsset>,
)

/** Everything needed to download and install one update. */
data class UpdateInfo(
    val versionCode: Long,
    val versionName: String,
    val notes: String,
    val pageUrl: String?,
    val asset: ReleaseAsset,
    val sha256: String,
)

/** The state the screens observe. */
sealed interface UpdateStatus {
    data object Idle : UpdateStatus
    data object Checking : UpdateStatus
    data object UpToDate : UpdateStatus
    data class Available(val update: UpdateInfo) : UpdateStatus
    data class Downloading(val versionName: String, val downloadedBytes: Long, val totalBytes: Long?) : UpdateStatus
    data class Verifying(val versionName: String) : UpdateStatus
    data class Installing(val versionName: String?) : UpdateStatus
    data class Installed(val versionName: String) : UpdateStatus
    data class PermissionRequired(val versionName: String?) : UpdateStatus
    data class Failed(val reason: UpdateFailure, val versionName: String? = null) : UpdateStatus
    data object RateLimited : UpdateStatus
    data object Disabled : UpdateStatus
}

/** Why an update could not be prepared or installed. The UI turns each into one sentence. */
enum class UpdateFailure {
    Network,
    Checksum,
    Signature,
    WrongPackage,
    Storage,
    Install,
    Unknown,
}
