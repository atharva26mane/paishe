package com.paishe.updater.logic

import java.net.URI

/**
 * Which web addresses the Updater may open (contract, "Network rules"). Everything else is refused, whatever
 * latest.json or a redirect says.
 */
object Rules {
    private const val REPO_PATH = "/atharva26mane/paishe/releases/"
    /** GitHub's own download storage, where release files are really served from. */
    private val STORAGE = setOf("objects.githubusercontent.com", "release-assets.githubusercontent.com")

    private fun isPlainHttps(u: URI): Boolean =
        u.scheme == "https" && u.rawUserInfo == null && (u.port == -1 || u.port == 443) && u.host != null

    /** GitHub itself, this repo's releases only. Host compared exactly (lower case), so "github.com.evil" fails. */
    private fun isRepoReleases(u: URI): Boolean {
        val path = u.rawPath ?: return false
        // No "..": otherwise ".../releases/../../other" would start with the right text but mean another place.
        return u.host == "github.com" && path.startsWith(REPO_PATH) && !path.contains("..") && !path.contains("%2e", ignoreCase = true)
    }

    fun isAllowedStart(u: URI): Boolean = isPlainHttps(u) && isRepoReleases(u)

    fun isAllowedRedirect(u: URI): Boolean = isPlainHttps(u) && (isRepoReleases(u) || u.host in STORAGE)
}
