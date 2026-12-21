package expo.modules.paishenative.core

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import expo.modules.paishenative.receivers.ReminderReceiver

/**
 * "N payments waiting for details" reminder, using AlarmManager so it fires even if the app is
 * killed. BootReceiver reschedules it after a phone restart. Each pending payment is reminded once.
 */
object Reminders {
  private fun pi(ctx: Context): PendingIntent {
    val i = Intent(ctx, ReminderReceiver::class.java).apply { action = ReminderReceiver.ACTION }
    return PendingIntent.getBroadcast(ctx, 77, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
  }

  fun reschedule(context: Context) {
    val ctx = context.applicationContext
    val am = ctx.getSystemService(AlarmManager::class.java) ?: return
    val repo = Repo(ctx)
    val minutes = repo.reminderMinutes()
    val oldest = repo.oldestUnremindedPending()
    if (minutes <= 0 || oldest == null) {
      am.cancel(pi(ctx))
      return
    }
    val at = maxOf(oldest + minutes * 60_000L, System.currentTimeMillis() + 30_000L)
    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(ctx))
  }

  fun onAlarm(context: Context) {
    val ctx = context.applicationContext
    val repo = Repo(ctx)
    val minutes = repo.reminderMinutes()
    if (minutes > 0) {
      val cutoff = System.currentTimeMillis() - minutes * 60_000L + 60_000L
      val n = repo.markRemindedUpTo(cutoff)
      if (n > 0) {
        val pending = repo.pendingCount()
        if (pending > 0) Notifier.postReminder(ctx, pending)
      }
    }
    reschedule(ctx)
  }
}
