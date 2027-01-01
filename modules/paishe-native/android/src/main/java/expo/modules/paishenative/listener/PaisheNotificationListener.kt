package expo.modules.paishenative.listener

import android.app.Notification
import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import expo.modules.paishenative.core.Pipeline
import expo.modules.paishenative.core.Repo
import expo.modules.paishenative.ledger.Alert
import expo.modules.paishenative.logic.NotifFilter
import expo.modules.paishenative.logic.Sources

/** Reads notifications from the watched UPI / bank apps (GPay, PhonePe, WhatsApp payments, ...). */
class PaisheNotificationListener : NotificationListenerService() {
  private var watched: Set<String> = emptySet()
  private var watchedLoadedAt = 0L

  private fun watchedPackages(): Set<String> {
    val now = System.currentTimeMillis()
    if (now - watchedLoadedAt > 15_000) {
      watched = try { Repo(applicationContext).watchedPackages() } catch (t: Throwable) { watched }
      watchedLoadedAt = now
    }
    return watched
  }

  /**
   * Android connects the listener after a restart, an update or a kill. Payments that arrived
   * meanwhile are still in the notification shade: read them. The ledger knows the ones it has.
   */
  override fun onListenerConnected() {
    connected = true
    try {
      val shade = activeNotifications ?: return
      Pipeline.executor.execute { Pipeline.retryUnfinished(applicationContext) }
      for (sbn in shade.sortedBy { it.postTime }) read(sbn, fromShade = true)
    } catch (t: Throwable) {
      Log.e(TAG, "catch-up failed", t)
    }
  }

  override fun onListenerDisconnected() {
    connected = false
    try {
      requestRebind(ComponentName(this, PaisheNotificationListener::class.java))
    } catch (t: Throwable) {
      Log.e(TAG, "rebind failed", t)
    }
  }

  override fun onNotificationPosted(sbn: StatusBarNotification?) {
    sbn ?: return
    read(sbn, fromShade = false)
  }

  private fun read(sbn: StatusBarNotification, fromShade: Boolean) {
    try {
      val pkg = sbn.packageName ?: return
      if (pkg == packageName) return
      val n = sbn.notification ?: return
      if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
      if (sbn.isOngoing) return
      val extras = n.extras ?: return
      val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
      val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
      val big = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
      val body = big?.takeIf { it.isNotBlank() } ?: text
      if (title.isNullOrBlank() && body.isNullOrBlank()) return
      val isMessaging = extras.containsKey(Notification.EXTRA_MESSAGES) ||
        extras.getString(Notification.EXTRA_TEMPLATE)?.contains("MessagingStyle") == true
      val app = applicationContext
      val time = if (sbn.postTime > 0) sbn.postTime else System.currentTimeMillis()
      val alert = Alert(
        source = Sources.NOTIFICATION,
        sender = pkg,
        text = NotifFilter.combine(title, body),
        receivedAt = time,
        sentAt = if (n.`when` > 0) n.`when` else time,
        postKey = sbn.key,
        legacyText = listOfNotNull(title?.trim(), body?.trim()).filter { it.isNotEmpty() }.joinToString(". "),
      )

      Pipeline.executor.execute {
        try {
          if (pkg !in watchedPackages()) return@execute
          // Chat messages are never payments.
          if (isMessaging) return@execute
          if (pkg == "com.whatsapp" || pkg == "com.whatsapp.w4b") {
            if (!NotifFilter.isWhatsAppPayment(title, body, isMessaging)) return@execute
          }
          // an old notification found later gets a notification of ours, not a popup
          Pipeline.process(app, alert, quiet = fromShade && System.currentTimeMillis() - time > 10 * 60_000L)
        } catch (t: Throwable) {
          Log.e(TAG, "process failed", t)
        }
      }
    } catch (t: Throwable) {
      Log.e(TAG, "read failed", t)
    }
  }

  companion object {
    private const val TAG = "PaisheListener"

    /** False when Android has dropped the listener even though access is switched on. */
    @Volatile var connected = false
  }
}
