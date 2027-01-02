package expo.modules.paishenative.update

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import expo.modules.paishenative.core.Busy

/**
 * Tells the Paishe Updater whether Paishe is in the middle of something (popup, SMS scan, statement
 * import, restore), so it never installs an update then. Only apps signed with Paishe's own key may
 * ask (signature permission). It answers only busy + reason: no Paishe data ever leaves.
 * Authority com.paishe.app.updatestatus, method "status". Everything else returns nothing.
 */
class UpdateStatusProvider : ContentProvider() {
  override fun onCreate(): Boolean = true

  override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
    val ctx = context ?: return null
    // call() is not covered by the manifest's android:permission, so check it here too
    if (ctx.checkCallingPermission(PERMISSION) != PackageManager.PERMISSION_GRANTED) {
      throw SecurityException("Not allowed")
    }
    if (method != METHOD_STATUS) return null
    val s = Busy.status()
    return Bundle().apply {
      putBoolean("busy", s.busy)
      putString("reason", s.reason)
    }
  }

  override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null

  override fun getType(uri: Uri): String? = null

  override fun insert(uri: Uri, values: ContentValues?): Uri? = null

  override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

  override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

  companion object {
    const val PERMISSION = "com.paishe.app.permission.UPDATE_STATUS"
    const val METHOD_STATUS = "status"
  }
}
