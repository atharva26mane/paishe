package com.paishe.updater

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import com.paishe.updater.logic.Daily
import com.paishe.updater.logic.Feed
import java.util.concurrent.TimeUnit

/**
 * Once a day, with any network: reads latest.json only. If there is a version he was not told about yet, one quiet
 * notification. It never downloads or installs anything: that happens only when he taps Update.
 */
class DailyJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val app = applicationContext
        Thread {
            try {
                checkAndNotify(app)
            } catch (e: Exception) {
                // No internet, GitHub down, bad feed: simply try again tomorrow.
                Log.w("PaisheUpdater", "daily check: ${e.message}")
            }
            jobFinished(params, false)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = false

    companion object {
        private const val JOB_ID = 1

        /** Schedules the job if it is not there yet (scheduling again would restart its 24 hours). */
        fun schedule(context: Context) {
            val jobs = context.getSystemService(JobScheduler::class.java) ?: return
            if (jobs.getPendingJob(JOB_ID) != null) return
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, DailyJob::class.java))
                .setPeriodic(TimeUnit.HOURS.toMillis(24))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build()
            jobs.schedule(job)
        }

        fun checkAndNotify(context: Context) {
            val feed = Sources.make(context).feed()
            val installed = mapOf(
                Feed.PAISHE to Packages.onPhone(context, Feed.PAISHE)?.versionCode,
                Feed.UPDATER to Packages.onPhone(context, context.packageName)?.versionCode,
            )
            val prefs = context.getSharedPreferences(Notifier.PREFS, Context.MODE_PRIVATE)
            val notified = feed.apps.associate { it.pkg to prefs.getLong("notified_${it.pkg}", 0L) }
            val fresh = Daily.toNotify(feed, installed, notified)
            if (fresh.isEmpty()) return
            // Only remember it as told when it could really be shown; otherwise try again tomorrow.
            if (!Notifier.show(context, Daily.notificationText(fresh))) return
            val edit = prefs.edit()
            fresh.forEach { edit.putLong("notified_${it.pkg}", it.versionCode) }
            edit.apply()
        }
    }
}

/** The one quiet notification: low importance, no sound, a fixed id (a newer one replaces the older). */
object Notifier {
    const val PREFS = "updater"
    private const val CHANNEL = "new_versions"
    private const val ID = 1

    fun show(context: Context, text: String): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        if (!nm.areNotificationsEnabled()) return false
        val channel = NotificationChannel(CHANNEL, "New versions", NotificationManager.IMPORTANCE_LOW)
        channel.setSound(null, null)
        channel.enableVibration(false)
        nm.createNotificationChannel(channel)
        val open = Intent(context, MainActivity::class.java)
            .setAction(MainActivity.ACTION_CHECK_NOW)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val tap = PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_update)
            .setContentTitle("New version available")
            .setContentText("$text. Tap to see it.")
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
        nm.notify(ID, n)
        return true
    }

    fun clear(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(ID)
    }
}

/** After a phone restart or an Updater update: make sure the daily check is still scheduled. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> DailyJob.schedule(context)
        }
    }
}
