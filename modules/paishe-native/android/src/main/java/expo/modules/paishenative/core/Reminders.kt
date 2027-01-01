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
  private const val BLOCKED_RETRY_MS = 60 * 60_000L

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
    // notifications switched off: nothing is used up, look again now and then
    val soonest = if (Notifier.canRemind(ctx)) 30_000L else BLOCKED_RETRY_MS
    val at = maxOf(oldest + minutes * 60_000L, System.currentTimeMillis() + soonest)
    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(ctx))
  }

  fun onAlarm(context: Context) {
    val ctx = context.applicationContext
    val repo = Repo(ctx)
    val minutes = repo.reminderMinutes()
    if (minutes > 0) {
      val cutoff = System.currentTimeMillis() - minutes * 60_000L + 60_000L
      // marked only when the reminder really went out
      if (repo.dueForReminder(cutoff) > 0 && Notifier.postReminder(ctx, repo.pendingCount())) repo.markRemindedUpTo(cutoff)
    }
    reschedule(ctx)
  }
}
