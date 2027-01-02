package com.paishe.updater

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import com.paishe.updater.logic.ApkFacts
import com.paishe.updater.logic.Installed
import com.paishe.updater.logic.UpdateError
import java.io.File

/** What Android knows about installed apps and downloaded APKs, turned into the plain logic types. */
object Packages {
    /** An installed app with its version name, for the screen. */
    class OnPhone(val versionCode: Long, val versionName: String?, val signers: List<ByteArray>) {
        fun toInstalled() = Installed(versionCode, signers)
    }

    /** Signing certificates and longVersionCode need Android 9 (API 28). Older phones get a clear refusal. */
    val canCheckKeys: Boolean get() = Build.VERSION.SDK_INT >= 28

    fun onPhone(context: Context, pkg: String): OnPhone? {
        val pm = context.packageManager
        val info = try {
            if (canCheckKeys) packageInfo(pm, pkg, PackageManager.GET_SIGNING_CERTIFICATES) else packageInfo(pm, pkg, 0)
        } catch (e: PackageManager.NameNotFoundException) {
            return null
        }
        return OnPhone(versionCode(info), info.versionName, currentSigners(info))
    }

    /** Reads the downloaded APK itself. Null when Android cannot read it as an app at all. */
    @Suppress("DEPRECATION")
    fun apkFacts(context: Context, file: File): ApkFacts? {
        if (!canCheckKeys) throw UpdateError.OldAndroid
        val info = context.packageManager.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES) ?: return null
        val signing = info.signingInfo
        val history = if (signing == null || signing.hasMultipleSigners()) emptyList()
        else signing.signingCertificateHistory.orEmpty().map { it.toByteArray() }
        return ApkFacts(info.packageName, versionCode(info), currentSigners(info), history)
    }

    @Suppress("DEPRECATION")
    private fun packageInfo(pm: PackageManager, pkg: String, flags: Int): PackageInfo =
        if (Build.VERSION.SDK_INT >= 33) pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(flags.toLong()))
        else pm.getPackageInfo(pkg, flags)

    @Suppress("DEPRECATION")
    private fun versionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()

    /** The key(s) the app is signed with now; with key rotation only the newest one. */
    private fun currentSigners(info: PackageInfo): List<ByteArray> {
        if (Build.VERSION.SDK_INT < 28) return emptyList()
        val signing = info.signingInfo ?: return emptyList()
        return signing.apkContentsSigners.orEmpty().map { it.toByteArray() }
    }

    /** Android's own view: is there a network that can reach the internet at all? */
    fun online(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private val STATUS_URI: Uri = Uri.parse("content://com.paishe.app.updatestatus")

    /**
     * Asks Paishe whether it is in the middle of something (popup, SMS scan, import, restore) and throws
     * [UpdateError.Busy] if so. An older Paishe without the provider, or a refusal, means "cannot know": go on.
     */
    fun checkPaisheNotBusy(context: Context) {
        val answer = try {
            context.contentResolver.call(STATUS_URI, "status", null, null)
        } catch (e: SecurityException) {
            null
        } catch (e: IllegalArgumentException) {
            null // "Unknown URI": Paishe 0.9.1 and older have no status provider.
        } catch (e: RuntimeException) {
            null
        } ?: return
        if (answer.getBoolean("busy", false)) throw UpdateError.Busy(answer.getString("reason"))
    }
}
