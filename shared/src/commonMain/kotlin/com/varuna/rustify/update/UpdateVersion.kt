// shared/src/commonMain/kotlin/com/varuna/rustify/update/UpdateVersion.kt
package com.varuna.rustify.update

/**
 * Semantic version parser and comparator shared by the desktop and Android updaters.
 *
 * Understands tags like `v6.1.1`, `6.1.1b`, `v6.1.1-beta`, `v6.1.1-beta.2`, `v6.1.1-rc.1`, `6.2`,
 * correctly orders stable releases above prereleases of the same core version (`6.1.1 > 6.1.1-beta`),
 * and rejects unparseable tags such as `nightly`.
 */
object UpdateVersion {
    /** Official Rustify release repository. */
    const val DEFAULT_OWNER = "PabloSoage"
    const val DEFAULT_REPO = "Rustify"
    const val DEFAULT_FULL_REPO = "$DEFAULT_OWNER/$DEFAULT_REPO"

    data class Parsed(
        val major: Int,
        val minor: Int,
        val patch: Int,
        /** `null` for a stable release; lower-case label (`alpha`, `beta`, `rc`, …) for prereleases. */
        val prereleaseLabel: String? = null,
        val prereleaseNumber: Int = 0,
    ) : Comparable<Parsed> {
        val isPrerelease: Boolean get() = prereleaseLabel != null

        val coreString: String get() = "$major.$minor.$patch"

        private fun prereleaseRank(): Int = when (prereleaseLabel) {
            null -> 100
            "rc" -> 50
            "beta" -> 30
            "alpha" -> 10
            else -> 20
        }

        override fun compareTo(other: Parsed): Int {
            if (major != other.major) return major.compareTo(other.major)
            if (minor != other.minor) return minor.compareTo(other.minor)
            if (patch != other.patch) return patch.compareTo(other.patch)
            val rankCmp = prereleaseRank().compareTo(other.prereleaseRank())
            if (rankCmp != 0) return rankCmp
            if (prereleaseLabel != null && other.prereleaseLabel != null && prereleaseLabel != other.prereleaseLabel) {
                val labelCmp = prereleaseLabel.compareTo(other.prereleaseLabel)
                if (labelCmp != 0) return labelCmp
            }
            return prereleaseNumber.compareTo(other.prereleaseNumber)
        }
    }

    private val SHORT = mapOf("a" to "alpha", "b" to "beta")

    private val PATTERN = Regex(
        """^\s*v?(\d+)\.(\d+)(?:\.(\d+))?(?:[-_.]?([a-zA-Z]+)(?:[-_.]?(\d+))?)?(?:\+.*)?\s*$"""
    )

    fun parse(raw: String): Parsed? {
        val match = PATTERN.matchEntire(raw.trim()) ?: return null
        val major = match.groupValues[1].toIntOrNull() ?: return null
        val minor = match.groupValues[2].toIntOrNull() ?: return null
        val patch = match.groupValues[3].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
        // The app says "6.1.2b" of the release tagged "v6.1.2-beta": one version, not two.
        val label = match.groupValues[4].takeIf { it.isNotEmpty() }?.lowercase()?.let { SHORT[it] ?: it }
        val preNum = match.groupValues[5].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
        return Parsed(major, minor, patch, label, preNum)
    }

    /** True strictly when [candidate] parses as a higher version than [installed]. Never allows downgrades. */
    fun isNewer(candidate: String, installed: String): Boolean {
        val a = parse(candidate) ?: return false
        val b = parse(installed) ?: return false
        return a > b
    }

    /** Monotonic Android `versionCode` derived from a semantic version (`major*10000 + minor*100 + patch`). */
    fun versionCodeOf(versionName: String): Int {
        val v = parse(versionName) ?: return 1
        return (v.major * 10_000 + v.minor * 100 + v.patch).coerceAtLeast(1)
    }
}
