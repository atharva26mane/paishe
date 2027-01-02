package expo.modules.paishenative.update

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log

/**
 * Paishe's side of updates. Paishe has no INTERNET permission and never downloads anything: the
 * separate Paishe Updater app does. Paishe only opens it (or, without it, the release page in the
 * browser) and remembers which version ran last, for "What's new" after an update.
 */
object Updates {
  private const val TAG = "PaisheUpdates"
  const val UPDATER_PACKAGE = "com.paishe.updater"
  const val ACTION_CHECK_NOW = "com.paishe.updater.action.CHECK_NOW"
  const val RELEASES_URL = "https://github.com/atharva26mane/paishe/releases/latest"

  private const val PREFS = "paishe_updates"
  private const val KEY_LAST_RUN = "last_run_version_code"

  @Suppress("DEPRECATION")
  private fun info(ctx: Context, pkg: String): PackageInfo = ctx.packageManager.getPackageInfo(pkg, 0)

  @Suppress("DEPRECATION")
  private fun code(p: PackageInfo): Long = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()

  /** This app's own version, read from Android (what is really installed). */
  fun appVersion(ctx: Context): Map<String, Any?> {
    val p = info(ctx, ctx.packageName)
    return mapOf(
      "versionName" to (p.versionName ?: ""),
      "versionCode" to code(p).toDouble(),
      "firstInstallTime" to p.firstInstallTime.toDouble(),
      "lastUpdateTime" to p.lastUpdateTime.toDouble(),
    )
  }

  fun isUpdaterInstalled(ctx: Context): Boolean = try {
    info(ctx, UPDATER_PACKAGE)
    true
  } catch (_: PackageManager.NameNotFoundException) {
    false
  }

  /**
   * Opens the Paishe Updater ("check now"). Without it, the latest release page in the browser.
   * No extras, no data: nothing of Paishe's goes to either. Returns "updater", "browser" or "none".
   */
  fun openUpdater(ctx: Context, activity: Activity?): String {
    val updater = Intent(ACTION_CHECK_NOW).setPackage(UPDATER_PACKAGE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (updater.resolveActivity(ctx.packageManager) != null && start(ctx, activity, updater)) return "updater"
    val browser = Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES_URL))
      .addCategory(Intent.CATEGORY_BROWSABLE)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return if (start(ctx, activity, browser)) "browser" else "none"
  }

  private fun start(ctx: Context, activity: Activity?, i: Intent): Boolean = try {
    if (activity != null) activity.startActivity(i) else ctx.startActivity(i)
    true
  } catch (e: ActivityNotFoundException) {
    false
  } catch (e: SecurityException) {
    Log.w(TAG, "could not open ${i.action}", e)
    false
  }

  /** The versionCode that ran last time, or null if none was stored yet (fresh install, or Paishe 0.9.1 and older). */
  fun lastRunVersionCode(ctx: Context): Long? {
    val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    return if (prefs.contains(KEY_LAST_RUN)) prefs.getLong(KEY_LAST_RUN, 0L) else null
  }

  fun setLastRunVersionCode(ctx: Context, code: Long) {
    ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_LAST_RUN, code).commit()
  }
}
