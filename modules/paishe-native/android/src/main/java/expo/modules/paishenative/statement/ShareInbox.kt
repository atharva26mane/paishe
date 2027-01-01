package expo.modules.paishenative.statement

import android.app.Activity
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import expo.modules.core.interfaces.ReactActivityLifecycleListener

/**
 * Android Share → Paishe. The app's intent filter (app.config.ts) accepts PDF / CSV / Excel files.
 * The shared file is copied into our private cache right away (the read permission only lasts
 * while the share is open), then JS is told to open the statement import screen.
 */
object ShareInbox {
  @Volatile var pendingPath: String? = null
  @Volatile var pendingError: String? = null
  @Volatile var listener: (() -> Unit)? = null

  /** JS takes the waiting file once. */
  fun take(): Map<String, Any?>? {
    val p = pendingPath
    val e = pendingError
    if (p == null && e == null) return null
    pendingPath = null
    pendingError = null
    return mapOf("path" to p, "error" to e)
  }

  fun handle(ctx: Context, intent: Intent?) {
    if (intent?.action != Intent.ACTION_SEND) return
    val uri: Uri = streamOf(intent) ?: return
    // Each share is handled once: onNewIntent fires once per share, and onCreate skips a restored activity.
    // Sharing the same file again (to import it again) must work, so the link itself is not remembered.
    intent.action = null
    val app = ctx.applicationContext
    // Another app may only hand over its own files. A file:// link or a link to one of Paishe's own
    // providers would make Paishe read its own private files for it.
    if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.orEmpty().substringAfterLast('@').startsWith(app.packageName)) {
      pendingPath = null
      pendingError = "CANT_OPEN"
      listener?.invoke()
      return
    }
    Thread {
      try {
        pendingPath = StatementFiles.copyIn(app, uri)
        pendingError = null
      } catch (e: Exception) {
        pendingPath = null
        pendingError = if (e.message == "TOO_BIG") "TOO_BIG" else "CANT_OPEN"
      }
      listener?.invoke()
    }.start()
  }

  @Suppress("DEPRECATION")
  private fun streamOf(intent: Intent): Uri? =
    if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
    else intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
}

class ShareLifecycleListener : ReactActivityLifecycleListener {
  @Volatile private var appContext: Context? = null

  override fun onCreate(activity: Activity, savedInstanceState: Bundle?) {
    appContext = activity.applicationContext
    // A restored activity still carries the old intent: handle each shared file only once.
    if (savedInstanceState == null) ShareInbox.handle(activity, activity.intent)
  }

  override fun onNewIntent(intent: Intent): Boolean {
    appContext?.let { ShareInbox.handle(it, intent) }
    return false
  }
}
