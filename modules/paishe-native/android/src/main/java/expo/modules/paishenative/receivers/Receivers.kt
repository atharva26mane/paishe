package expo.modules.paishenative.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log
import expo.modules.paishenative.core.Notifier
import expo.modules.paishenative.core.Pipeline
import expo.modules.paishenative.core.Reminders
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
    var time = System.currentTimeMillis()
    for (p in parts) {
      if (p == null) continue
      val from = p.displayOriginatingAddress ?: p.originatingAddress ?: "unknown"
      bySender.getOrPut(from) { StringBuilder() }.append(p.displayMessageBody ?: p.messageBody ?: "")
      if (p.timestampMillis > 0) time = p.timestampMillis
    }
    val pending = goAsync()
    val app = context.applicationContext
    Pipeline.executor.execute {
      try {
        for ((from, body) in bySender) Pipeline.process(app, body.toString(), from, Sources.SMS, time)
        ScanRunner.resume(app) // an unfinished old-messages scan continues
      } catch (t: Throwable) {
        Log.e("PaisheSms", "process failed", t)
      } finally {
        pending.finish()
      }
    }
  }
}

/** Notification "Answer" button: show the popup for that payment. */
class ActionReceiver : BroadcastReceiver() {
  companion object {
    const val ACTION_ANSWER = "expo.modules.paishenative.ANSWER"
    const val EXTRA_TX_ID = "tx_id"
  }

  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != ACTION_ANSWER) return
    val id = intent.getLongExtra(EXTRA_TX_ID, -1)
    if (id > 0) Pipeline.showPopup(context, id)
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
    val pending = goAsync()
    val app = context.applicationContext
    Pipeline.executor.execute {
      try {
        Notifier.ensureChannels(app)
        Reminders.reschedule(app)
        ScanRunner.resume(app)
      } catch (t: Throwable) {
        Log.e("PaisheBoot", "failed", t)
      } finally {
        pending.finish()
      }
    }
  }
}
