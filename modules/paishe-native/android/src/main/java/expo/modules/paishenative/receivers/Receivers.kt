package expo.modules.paishenative.receivers

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.provider.Telephony
import android.util.Log
import expo.modules.paishenative.core.Notifier
import expo.modules.paishenative.core.Pipeline
import expo.modules.paishenative.core.Reminders
import expo.modules.paishenative.ledger.Alert
import expo.modules.paishenative.logic.Sources
import expo.modules.paishenative.scan.ScanRunner

/** Manifest receiver for SMS_RECEIVED. Works with the app closed. */
class SmsReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
    val parts = try {
      Telephony.Sms.Intents.getMessagesFromIntent(intent)
    } catch (t: Throwable) {
      null
    } ?: return
    if (parts.isEmpty()) return
    // Multi-part SMS: join the parts of the same sender into one message, in order.
    val bySender = LinkedHashMap<String, StringBuilder>()
    val received = System.currentTimeMillis()
    // the network's time stamp: the same each time this SMS is handed over, and in the inbox, where a
    // long SMS has the one of its first part (the parts can be seconds apart)
    var sent: Long? = null
    for (p in parts) {
      if (p == null) continue
      val from = p.displayOriginatingAddress ?: p.originatingAddress ?: "unknown"
      bySender.getOrPut(from) { StringBuilder() }.append(p.displayMessageBody ?: p.messageBody ?: "")
      if (sent == null && p.timestampMillis > 0) sent = p.timestampMillis
    }
    val pending = goAsync()
    val app = context.applicationContext
    Pipeline.executor.execute {
      try {
        for ((from, body) in bySender) {
          try {
            Pipeline.process(app, Alert(Sources.SMS, from, body.toString(), receivedAt = received, sentAt = sent))
          } catch (t: Throwable) {
            Log.e("PaisheSms", "one message failed", t) // the others still count
          }
        }
        Pipeline.retryUnfinished(app) // an alert the app was killed in the middle of
        ScanRunner.resume(app) // an unfinished old-messages scan continues
      } catch (t: Throwable) {
        Log.e("PaisheSms", "process failed", t)
      } finally {
        pending.finish()
      }
    }
  }
}

/**
 * "Answer" on a payment notification. An activity that shows nothing itself, because Android lets a
 * notification open the app only from an activity, and because this also closes the notification
 * shade that would cover the popup. Without "Display over other apps" it opens the payment in the app.
 */
class AnswerActivity : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    try {
      val id = intent?.getLongExtra(ActionReceiver.EXTRA_TX_ID, -1L) ?: -1L
      if (id > 0) {
        if (Settings.canDrawOverlays(this)) Pipeline.showPopup(this, id, asked = true) else startActivity(Notifier.appIntent(this, "tx/$id"))
      }
    } catch (t: Throwable) {
      Log.e("PaisheAction", "answer failed", t)
    }
    finish()
  }
}

/** Notification buttons: "Same payment" / "Different payments". */
class ActionReceiver : BroadcastReceiver() {
  companion object {
    const val ACTION_SAME = "expo.modules.paishenative.SAME"
    const val ACTION_DIFFERENT = "expo.modules.paishenative.DIFFERENT"
    const val EXTRA_TX_ID = "tx_id"
    const val EXTRA_OTHER_ID = "other_id"
  }

  override fun onReceive(context: Context, intent: Intent) {
    val id = intent.getLongExtra(EXTRA_TX_ID, -1)
    if (id <= 0) return
    val other = intent.getLongExtra(EXTRA_OTHER_ID, -1)
    if (other <= 0 || (intent.action != ACTION_SAME && intent.action != ACTION_DIFFERENT)) return
    val pending = goAsync()
    val app = context.applicationContext
    Pipeline.executor.execute {
      try {
        Pipeline.decide(app, id, other, intent.action == ACTION_SAME, null)
      } catch (t: Throwable) {
        Log.e("PaisheAction", "failed", t)
      } finally {
        pending.finish()
      }
    }
  }
}

class ReminderReceiver : BroadcastReceiver() {
  companion object {
    const val ACTION = "expo.modules.paishenative.REMINDER"
  }

  override fun onReceive(context: Context, intent: Intent) {
    val pending = goAsync()
    val app = context.applicationContext
    Pipeline.executor.execute {
      try {
        Reminders.onAlarm(app)
      } catch (t: Throwable) {
        Log.e("PaisheReminder", "failed", t)
      } finally {
        pending.finish()
      }
    }
  }
}

/** Phone restarted or app updated: put the reminder alarm back. */
class BootReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
    val pending = goAsync()
    val app = context.applicationContext
    Pipeline.executor.execute {
      try {
        Notifier.ensureChannels(app)
        Notifier.tidy(app) // notifications from before an update get today's buttons
        Reminders.reschedule(app)
        Pipeline.retryUnfinished(app)
        ScanRunner.resume(app)
      } catch (t: Throwable) {
        Log.e("PaisheBoot", "failed", t)
      } finally {
        pending.finish()
      }
    }
  }
}
