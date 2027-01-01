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
        .setOnlyAlertOnce(true)
        .setCategory(Notification.CATEGORY_REMINDER)
        .addAction(Notification.Action.Builder(null, "Answer", answer).build())
        .build()
      nm.notify(notifId(tx.id), n)
    } catch (_: SecurityException) {
      // Notifications not allowed yet; the popup and Pending list still work.
    }
  }

  /** A filled-in detail: same notification, no second ring. Only if it is still there. */
  fun updatePayment(ctx: Context, tx: TxRow) {
    val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
    if (nm.activeNotifications.any { it.id == notifId(tx.id) }) postPayment(ctx, tx)
  }

  /** "Same payment?" for an alert that might be one already saved. */
  fun postSamePayment(ctx: Context, tx: TxRow, candidates: List<TxRow>) {
    val first = candidates.firstOrNull() ?: return
    try {
      ensureChannels(ctx)
      val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
      val time = SimpleDateFormat("h:mm a", Locale.ENGLISH)
      fun line(t: TxRow) = "${Money.headline(t.type, t.amountPaise, t.merchant)} · ${time.format(Date(t.occurredAt))}"
      val text = when {
        first.deleted -> "Looks like one you deleted. Not counted until you answer."
        candidates.size > 1 -> "It could be one of ${candidates.size} payments. Counted once until you pick."
        else -> "Saved: ${line(first)}. Counted once until you answer."
      }
      val open = openAppIntent(ctx, "review", notifId(tx.id))
      val b = Notification.Builder(ctx, CH_PAYMENTS)
        .setSmallIcon(R.drawable.paishe_notif)
        .setContentTitle("Same payment? ${line(tx)}")
        .setContentText(text)
        .setStyle(Notification.BigTextStyle().bigText(text))
        .setContentIntent(open)
        .setAutoCancel(true)
        .setOnlyAlertOnce(true)
      if (candidates.size == 1) {
        for ((label, same) in listOf("Same" to true, "Different" to false)) {
          val i = Intent(ctx, ActionReceiver::class.java).apply {
            action = if (same) ActionReceiver.ACTION_SAME else ActionReceiver.ACTION_DIFFERENT
            putExtra(ActionReceiver.EXTRA_TX_ID, tx.id)
            putExtra(ActionReceiver.EXTRA_OTHER_ID, first.id)
          }
          val pi = PendingIntent.getBroadcast(ctx, notifId(tx.id), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
          b.addAction(Notification.Action.Builder(null, label, pi).build())
        }
      }
      nm.notify(notifId(tx.id), b.build())
    } catch (_: SecurityException) {
    }
  }

  /** Money in from a sender that is not a known bank: counted only after he says it is real. */
  fun postCheck(ctx: Context, tx: TxRow) {
    try {
      ensureChannels(ctx)
      val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
      val n = Notification.Builder(ctx, CH_PAYMENTS)
        .setSmallIcon(R.drawable.paishe_notif)
        .setContentTitle("Is this real? ${Money.headline(tx.type, tx.amountPaise, tx.merchant)}")
        .setContentText("From a sender Paishe doesn't know. Not counted until you check.")
        .setContentIntent(openAppIntent(ctx, "review", notifId(tx.id)))
        .setAutoCancel(true)
        .setOnlyAlertOnce(true)
        .build()
      nm.notify(notifId(tx.id), n)
    } catch (_: SecurityException) {
    }
  }

  /** Takes away notifications that no longer apply. */
  fun tidy(ctx: Context) {
    try {
      val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
      val repo = Repo(ctx)
      for (n in nm.activeNotifications) {
        if (n.id == REMINDER_ID) {
          if (repo.pendingCount() == 0) nm.cancel(REMINDER_ID)
          continue
        }
        if (n.id < 1000) continue
        val tx = repo.getTx((n.id - 1000).toLong()) ?: run { nm.cancel(n.id); null } ?: continue
        val waiting = tx.live && (tx.held || tx.status == "PENDING")
        if (!waiting) nm.cancel(n.id)
      }
    } catch (_: Throwable) {
    }
  }

  /** Opens Needs review. Android may refuse from the background; the notification stays then. */
  fun openReview(ctx: Context) {
    try {
      ctx.startActivity(
        Intent(Intent.ACTION_VIEW, Uri.parse("paishe://review")).setPackage(ctx.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
      )
    } catch (_: Throwable) {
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
