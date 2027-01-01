package expo.modules.paishenative.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import expo.modules.paishenative.R
import expo.modules.paishenative.logic.Money
import expo.modules.paishenative.receivers.ActionReceiver
import expo.modules.paishenative.receivers.AnswerActivity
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

  /** Opens a screen of the app. */
  fun appIntent(ctx: Context, path: String): Intent = Intent(Intent.ACTION_VIEW, Uri.parse("paishe://$path")).apply {
    setPackage(ctx.packageName)
    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
  }

  fun openAppIntent(ctx: Context, path: String, requestCode: Int): PendingIntent =
    PendingIntent.getActivity(ctx, requestCode, appIntent(ctx, path), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

  // What a notification of ours is about, kept inside it, so [tidy] can tell when it no longer applies.
  private const val X_KIND = "paishe.kind"
  private const val X_CREATED = "paishe.created"
  private const val X_SHOWS = "paishe.shows"
  private const val KIND_PAYMENT = "payment"
  private const val KIND_ASK = "ask"
  private const val KIND_CHECK = "check"

  private fun builder(ctx: Context, tx: TxRow, kind: String, shows: String) = Notification.Builder(ctx, CH_PAYMENTS)
    .setSmallIcon(R.drawable.paishe_notif)
    .setAutoCancel(true)
    .setOnlyAlertOnce(true)
    .addExtras(
      Bundle().apply {
        putString(X_KIND, kind)
        putLong(X_CREATED, tx.createdAt)
        putString(X_SHOWS, shows)
      },
    )

  private fun time(t: TxRow) = SimpleDateFormat("h:mm a", Locale.ENGLISH).format(Date(t.occurredAt))

  private fun line(t: TxRow) = "${Money.headline(t.type, t.amountPaise, t.merchant)} · ${time(t)}"

  private fun paymentText(tx: TxRow) = listOfNotNull(tx.accountLast4?.let { "A/c $it" }, time(tx), "Tap Answer to add details").joinToString(" · ")

  private fun paymentShows(tx: TxRow) = Money.headline(tx.type, tx.amountPaise, tx.merchant) + "|" + paymentText(tx)

  private fun askShows(tx: TxRow, candidates: List<TxRow>) = (listOf(tx) + candidates).joinToString("|") { "${it.id} ${line(it)}" }

  fun postPayment(ctx: Context, tx: TxRow) {
    try {
      ensureChannels(ctx)
      val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
      val answer = Intent(ctx, AnswerActivity::class.java).apply {
        putExtra(ActionReceiver.EXTRA_TX_ID, tx.id)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      val answerIntent = PendingIntent.getActivity(ctx, notifId(tx.id), answer, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
      val n = builder(ctx, tx, KIND_PAYMENT, paymentShows(tx))
        .setContentTitle(Money.headline(tx.type, tx.amountPaise, tx.merchant))
        .setContentText(paymentText(tx))
        .setContentIntent(openAppIntent(ctx, "tx/${tx.id}", notifId(tx.id)))
        .setCategory(Notification.CATEGORY_REMINDER)
        .addAction(Notification.Action.Builder(null, "Answer", answerIntent).build())
        .build()
      nm.notify(notifId(tx.id), n)
    } catch (_: SecurityException) {
      // Notifications not allowed yet; the popup and Pending list still work.
    }
  }

  private fun kindOf(n: Notification): String = n.extras?.getString(X_KIND) ?: KIND_PAYMENT

  /** A filled-in detail: same notification, no second ring. Only if it is still there, and never over an open question. */
  fun updatePayment(ctx: Context, tx: TxRow) {
    val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
    if (nm.activeNotifications.any { it.id == notifId(tx.id) && kindOf(it.notification) == KIND_PAYMENT }) postPayment(ctx, tx)
  }

  /** "Same payment?" for an alert that might be one already saved. */
  fun postSamePayment(ctx: Context, tx: TxRow, candidates: List<TxRow>) = ask(ctx, tx, candidates, pickDetails = false)

  /** He said "Same payment", but both have details that disagree: the app has to ask which to keep. */
  fun postPickDetails(ctx: Context, tx: TxRow, candidates: List<TxRow>) = ask(ctx, tx, candidates, pickDetails = true)

  private fun ask(ctx: Context, tx: TxRow, candidates: List<TxRow>, pickDetails: Boolean) {
    val first = candidates.firstOrNull() ?: return
    try {
      ensureChannels(ctx)
      val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
      val text = when {
        pickDetails -> "You gave them different details. Tap to pick which to keep."
        candidates.size > 1 -> "It could be one of ${candidates.size} payments. Counted once until you pick."
        first.deleted -> "Looks like one you deleted. Not counted until you answer."
        else -> "Saved: ${line(first)}. Counted once until you answer."
      }
      val b = builder(ctx, tx, KIND_ASK, askShows(tx, candidates))
        .setContentTitle("Same payment? ${line(tx)}")
        .setContentText(text)
        .setStyle(Notification.BigTextStyle().bigText(text))
        .setContentIntent(openAppIntent(ctx, "review", notifId(tx.id)))
      if (candidates.size == 1 && !pickDetails) {
        for ((label, same) in listOf("Same payment" to true, "Different payments" to false)) {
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
      val n = builder(ctx, tx, KIND_CHECK, "")
        .setContentTitle("Is this real? ${Money.headline(tx.type, tx.amountPaise, tx.merchant)}")
        .setContentText("From a sender Paishe doesn't know. Not counted until you check.")
        .setContentIntent(openAppIntent(ctx, "review", notifId(tx.id)))
        .build()
      nm.notify(notifId(tx.id), n)
    } catch (_: SecurityException) {
    }
  }

  /** Takes away notifications that no longer apply, and corrects the ones that say something old. Never rings. */
  fun tidy(ctx: Context) {
    try {
      val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
      val repo = Repo(ctx)
      for (n in nm.activeNotifications) {
        if (n.id == REMINDER_ID) {
          val pending = repo.pendingCount()
          if (pending == 0) nm.cancel(REMINDER_ID)
          else if (n.notification.extras?.getString(X_SHOWS) != pending.toString()) postReminder(ctx, pending, ring = false)
          continue
        }
        if (n.id < 1000) continue
        val x = n.notification.extras
        val tx = repo.getTx((n.id - 1000).toLong())
        val created = x?.getLong(X_CREATED, 0L) ?: 0L
        // after a restore the same number can be another payment
        if (tx == null || !tx.live || (created != 0L && created != tx.createdAt)) {
          nm.cancel(n.id)
          continue
        }
        val shows = x?.getString(X_SHOWS)
        when (kindOf(n.notification)) {
          KIND_ASK -> {
            val candidates = repo.openCandidates(tx.id).mapNotNull { repo.getTx(it) }
            if (candidates.isNotEmpty()) {
              if (shows != askShows(tx, candidates)) postSamePayment(ctx, tx, candidates)
            } else if (tx.held) {
              postCheck(ctx, tx)
            } else if (tx.status == "PENDING") {
              postPayment(ctx, tx)
            } else {
              nm.cancel(n.id)
            }
          }
          KIND_CHECK -> if (!tx.held) { if (tx.status == "PENDING") postPayment(ctx, tx) else nm.cancel(n.id) }
          else -> if (tx.status != "PENDING") nm.cancel(n.id) else if (shows != paymentShows(tx)) postPayment(ctx, tx)
        }
      }
    } catch (t: Throwable) {
      Log.e("PaisheNotifier", "tidy failed", t)
    }
  }

  /** Opens Needs review. Android may refuse from the background; the notification stays then. */
  fun openReview(ctx: Context) {
    try {
      ctx.startActivity(appIntent(ctx, "review"))
    } catch (_: Throwable) {
    }
  }

  fun cancelPayment(ctx: Context, txId: Long) {
    ctx.getSystemService(NotificationManager::class.java)?.cancel(notifId(txId))
  }

  /** False while notifications (or only the reminders) are switched off in Android's settings. */
  fun canRemind(ctx: Context): Boolean = try {
    ensureChannels(ctx)
    val nm = ctx.getSystemService(NotificationManager::class.java)
    nm != null && nm.areNotificationsEnabled() && nm.getNotificationChannel(CH_REMINDERS)?.importance != NotificationManager.IMPORTANCE_NONE
  } catch (_: Throwable) {
    false
  }

  /** Returns whether it could be shown. */
  fun postReminder(ctx: Context, pending: Int, ring: Boolean = true): Boolean {
    if (!canRemind(ctx)) return false
    try {
      val nm = ctx.getSystemService(NotificationManager::class.java) ?: return false
      val text = if (pending == 1) "1 payment waiting for details" else "$pending payments waiting for details"
      val n = Notification.Builder(ctx, CH_REMINDERS)
        .setSmallIcon(R.drawable.paishe_notif)
        .setContentTitle("Paishe")
        .setContentText(text)
        .setContentIntent(openAppIntent(ctx, "pending", REMINDER_ID))
        .setAutoCancel(true)
        .setOnlyAlertOnce(!ring)
        .addExtras(Bundle().apply { putString(X_SHOWS, pending.toString()) })
        .build()
      nm.notify(REMINDER_ID, n)
      return true
    } catch (_: SecurityException) {
      return false
    }
  }
}
