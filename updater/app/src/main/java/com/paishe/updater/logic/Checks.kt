package com.paishe.updater.logic

/** What Android read from the downloaded APK (getPackageArchiveInfo). Cert lists hold the raw certificate bytes. */
class ApkFacts(
    val pkg: String?,
    val versionCode: Long,
    val signers: List<ByteArray>,
    /** Old and new keys when the APK carries a key rotation lineage (empty otherwise). */
    val history: List<ByteArray>,
)

/** The app as it is on the phone now. */
class Installed(val versionCode: Long, val signers: List<ByteArray>)

object Checks {
    /** May this entry be offered at all? Not installed counts as "newer" (Paishe can be installed fresh). */
    fun isNewer(app: AppRelease, installedVersion: Long?): Boolean = installedVersion == null || app.versionCode > installedVersion

    private fun fingerprints(certs: List<ByteArray>): Set<String> = certs.map { Download.sha256Hex(it) }.toSet()

    /**
     * Contract checks 3 to 5 on an APK whose size and SHA-256 already matched. Throws on the first failure.
     * [own] is the Updater's own current signer: it pins itself, because it is signed with the same private key.
     */
    fun verifyApk(app: AppRelease, apk: ApkFacts?, installed: Installed?, own: List<ByteArray>) {
        if (apk == null) throw UpdateError.BadFile
        if (apk.pkg != app.pkg) throw UpdateError.BadFile
        if (apk.versionCode != app.versionCode) throw UpdateError.BadFile
        if (installed != null && apk.versionCode <= installed.versionCode) throw UpdateError.NotNewer
        checkSigner(apk, installed, own)
    }

    fun checkSigner(apk: ApkFacts, installed: Installed?, own: List<ByteArray>) {
        val now = fingerprints(apk.signers)
        val mine = fingerprints(own)
        if (now.isEmpty() || mine.isEmpty() || now != mine) throw UpdateError.WrongKey
        if (installed == null) return
        val onPhone = fingerprints(installed.signers)
        if (onPhone.isEmpty()) throw UpdateError.WrongKey
        if (onPhone == now) return
        // Key rotation: the phone has the old key, and the APK's lineage proves the old key handed over to the new one.
        val history = fingerprints(apk.history)
        if (onPhone.size == 1 && history.containsAll(onPhone)) return
        throw UpdateError.WrongKey
    }
}

/** The once-a-day check: which new versions deserve the one quiet notification. */
object Daily {
    /**
     * Apps that are installed, have a newer version, and whose new versionCode was not notified before.
     * [notified] holds the last versionCode notified per package. Paishe not installed is never notified.
     */
    fun toNotify(feed: Feed, installed: Map<String, Long?>, notified: Map<String, Long>): List<AppRelease> =
        feed.apps.filter { app ->
            val have = installed[app.pkg] ?: return@filter false
            app.versionCode > have && app.versionCode > (notified[app.pkg] ?: 0L)
        }

    fun notificationText(apps: List<AppRelease>): String = apps.joinToString(", ") {
        (if (it.pkg == Feed.PAISHE) "Paishe " else "Paishe Updater ") + it.versionName
    }
}
