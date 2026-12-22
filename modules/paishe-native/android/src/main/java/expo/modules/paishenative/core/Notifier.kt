package expo.modules.paishenative.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import expo.modules.paishenative.R
import expo.modules.paishenative.logic.Money
import expo.modules.paishenative.receivers.ActionReceiver
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Notifier {
  const val CH_PAYMENTS = "payments"
  const val CH_REMINDERS = "reminders"
  const val REMINDER_ID = 7

  fun ensureChannels(ctx: Context) {
    val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
    if (nm.getNotificationChannel(CH_PAYMENTS) == null) {
      nm.createNotificationChannel(
        NotificationChannel(CH_PAYMENTS, "Payments", NotificationManager.IMPORTANCE_HIGH).apply {
          description = "A new payment was detected"
        },
      )
    }
    if (nm.getNotificationChannel(CH_REMINDERS) == null) {
      nm.createNotificationChannel(
        NotificationChannel(CH_REMINDERS, "Reminders", NotificationManager.IMPORTANCE_DEFAULT).apply {
          description = "Payments still waiting for details"
        },
      )
    }
  }

  fun notifId(txId: Long) = (1000 + txId % 1_000_000).toInt()

  fun openAppIntent(ctx: Context, path: String, requestCode: Int): PendingIntent {
    val i = Intent(Intent.ACTION_VIEW, Uri.parse("paishe://$path")).apply {
      setPackage(ctx.packageName)
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
    return PendingIntent.getActivity(ctx, requestCode, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
  }

  fun postPayment(ctx: Context, tx: TxRow) {
    try {
      ensureChannels(ctx)
      val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
      val time = SimpleDateFormat("h:mm a", Locale.ENGLISH).format(Date(tx.occurredAt))
      val sub = listOfNotNull(tx.accountLast4?.let { "A/c $it" }, time, "Tap Answer to add details").joinToString(" · ")
      val open = openAppIntent(ctx, "tx/${tx.id}", notifId(tx.id))
      val answer = if (Settings.canDrawOverlays(ctx)) {
        val i = Intent(ctx, ActionReceiver::class.java).apply {
          action = ActionReceiver.ACTION_ANSWER
          putExtra(ActionReceiver.EXTRA_TX_ID, tx.id)
        }
        PendingIntent.getBroadcast(ctx, notifId(tx.id), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
      } else {
        open
      }
      val n = Notification.Builder(ctx, CH_PAYMENTS)
        .setSmallIcon(R.drawable.paishe_notif)
        .setContentTitle(Money.headline(tx.type, tx.amountPaise, tx.merchant))
        .setContentText(sub)
        .setContentIntent(open)
        .setAutoCancel(true)
        .setCategory(Notification.CATEGORY_REMINDER)
        .addAction(Notification.Action.Builder(null, "Answer", answer).build())
        .build()
      nm.notify(notifId(tx.id), n)
    } catch (_: SecurityException) {
      // Notifications not allowed yet; the popup and Pending list still work.
    }
  }

  fun cancelPayment(ctx: Context, txId: Long) {
    ctx.getSystemService(NotificationManager::class.java)?.cancel(notifId(txId))
  }

  fun postReminder(ctx: Context, pending: Int) {
    try {
      ensureChannels(ctx)
      val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
      val text = if (pending == 1) "1 payment waiting for details" else "$pending payments waiting for details"
      val n = Notification.Builder(ctx, CH_REMINDERS)
        .setSmallIcon(R.drawable.paishe_notif)
        .setContentTitle("Paishe")
        .setContentText(text)
        .setContentIntent(openAppIntent(ctx, "pending", REMINDER_ID))
        .setAutoCancel(true)
        .build()
      nm.notify(REMINDER_ID, n)
    } catch (_: SecurityException) {
    }
  }
}
