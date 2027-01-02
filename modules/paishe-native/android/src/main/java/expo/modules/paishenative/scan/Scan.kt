package expo.modules.paishenative.scan

import android.Manifest
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Telephony
import android.util.Log
import expo.modules.paishenative.core.AndroidSqlDb
import expo.modules.paishenative.core.Busy
import expo.modules.paishenative.core.DataBus
import expo.modules.paishenative.core.PaisheDb
import expo.modules.paishenative.history.HistoryScanner
import expo.modules.paishenative.history.HistoryStore
import expo.modules.paishenative.history.SmsMsg
import expo.modules.paishenative.history.SmsSource
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** The phone's SMS inbox (READ_SMS), read in batches, oldest first. Only sender, text and time are read. */
class SmsInbox(private val context: Context) : SmsSource {
  private val uri = Telephony.Sms.Inbox.CONTENT_URI

  override fun count(): Long =
    context.contentResolver.query(uri, arrayOf(Telephony.Sms._ID), null, null, null)?.use { it.count.toLong() } ?: 0L

  override fun after(date: Long, id: Long, limit: Int): List<SmsMsg> {
    val out = ArrayList<SmsMsg>(limit)
    context.contentResolver.query(
      uri,
      arrayOf(Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.DATE_SENT),
      "${Telephony.Sms.DATE} > ? OR (${Telephony.Sms.DATE} = ? AND ${Telephony.Sms._ID} > ?)",
      arrayOf(date.toString(), date.toString(), id.toString()),
      "${Telephony.Sms.DATE} ASC, ${Telephony.Sms._ID} ASC",
    )?.use { c ->
      while (out.size < limit && c.moveToNext()) {
        val body = c.getString(2) ?: continue
        out.add(SmsMsg(c.getLong(0), c.getString(1), body, c.getLong(3), c.getLong(4)))
      }
    }
    return out
  }
}

/** Runs the scan on its own thread. One scan at a time; callers may ask again any time (resume). */
object ScanRunner {
  private const val TAG = "PaisheScan"
  private val running = AtomicBoolean(false)
  private val executor = Executors.newSingleThreadExecutor()
  private val waiting = mutableListOf<() -> Unit>()

  fun canRead(ctx: Context) = ctx.checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

  fun store(ctx: Context) = HistoryStore(AndroidSqlDb(PaisheDb.get(ctx.applicationContext)))

  /** Starts (or resumes) the scan if one is in progress. [done] runs when the thread stops. Returns true if running. */
  fun ensureRunning(context: Context, done: (() -> Unit)? = null): Boolean {
    val app = context.applicationContext
    val imp = try {
      store(app).activeImport()
    } catch (t: Throwable) {
      null
    }
    if (imp == null || imp.status != "SCANNING" || !canRead(app)) {
      done?.invoke()
      return false
    }
    synchronized(waiting) { if (done != null) waiting.add(done) }
    if (!running.compareAndSet(false, true)) return true
    executor.execute {
      try {
        val s = store(app)
        Busy.during(Busy.SCAN) { HistoryScanner(s, SmsInbox(app)).run(imp.id, onProgress = { DataBus.changed("scan") }) }
      } catch (t: Throwable) {
        Log.e(TAG, "scan failed", t)
        try {
          store(app).db.exec("UPDATE imports SET error=? WHERE id=?", t.message ?: t.javaClass.simpleName, imp.id)
        } catch (_: Throwable) {
        }
      } finally {
        running.set(false)
        val list = synchronized(waiting) { waiting.toList().also { waiting.clear() } }
        list.forEach {
          try {
            it()
          } catch (_: Throwable) {
          }
        }
        DataBus.changed("scan")
      }
    }
    return true
  }

  /** New scan: count the inbox, make the import row, start the thread, and a job that resumes it if the app is killed. */
  fun start(context: Context): Long {
    val app = context.applicationContext
    val total = try {
      SmsInbox(app).count()
    } catch (t: Throwable) {
      0L
    }
    val id = store(app).startImport(total)
    ScanJobService.schedule(app)
    ensureRunning(app)
    return id
  }

  fun resume(context: Context) {
    val app = context.applicationContext
    val imp = try {
      store(app).activeImport()
    } catch (t: Throwable) {
      null
    }
    if (imp?.status == "SCANNING") {
      ScanJobService.schedule(app)
      ensureRunning(app)
    }
  }

  fun isRunning() = running.get()

  /**
   * After an app update: SMS from [since] on, through the normal scan + import ([HistoryStore.catchUp]).
   * Runs on the scan thread, so never beside another scan. Null: Paishe may not read SMS.
   */
  fun catchUp(context: Context, since: Long): HistoryStore.CatchUp? {
    val app = context.applicationContext
    if (!canRead(app)) return null
    // a scan that is open (running or waiting for review) is his: leave it alone
    val open = try {
      store(app).activeImport()
    } catch (t: Throwable) {
      null
    }
    if (open != null) return HistoryStore.CatchUp(HistoryStore.CatchUp.SCAN_OPEN)
    val r = try {
      executor.submit(Callable { Busy.during(Busy.SCAN) { store(app).catchUp(since, SmsInbox(app)) } }).get()
    } catch (e: ExecutionException) {
      throw e.cause ?: e
    }
    DataBus.changed("scan")
    return r
  }
}

/**
 * Keeps the scan going when the app is closed: Android restarts this job (also after a phone restart)
 * until the scan is finished. It shows nothing: no notification.
 */
class ScanJobService : JobService() {
  override fun onStartJob(params: JobParameters): Boolean {
    return ScanRunner.ensureRunning(this) {
      try {
        jobFinished(params, false)
      } catch (_: Throwable) {
      }
    }
  }

  /** Stopped by Android: ask to be run again; the scan continues from its last saved batch. */
  override fun onStopJob(params: JobParameters): Boolean = true

  companion object {
    const val JOB_ID = 51_101

    fun schedule(context: Context) {
      try {
        val js = context.getSystemService(JobScheduler::class.java) ?: return
        val b = JobInfo.Builder(JOB_ID, ComponentName(context, ScanJobService::class.java))
          .setPersisted(true)
          .setMinimumLatency(2_000)
          .setOverrideDeadline(10_000)
          .setBackoffCriteria(10_000, JobInfo.BACKOFF_POLICY_LINEAR)
        js.schedule(b.build())
      } catch (t: Throwable) {
        Log.e("PaisheScan", "could not schedule scan job", t)
      }
    }
  }
}

/** Automatic local copy of the database made just before an import. Keeps the last 3. Never leaves the phone. */
object LocalBackup {
  fun make(context: Context, importId: Long): String? {
    val app = context.applicationContext
    val dir = File(app.filesDir, "backups").apply { mkdirs() }
    val stamp = SimpleDateFormat("yyyy-MM-dd-HHmmss", Locale.US).format(Date())
    val file = File(dir, "before-import-$importId-$stamp.db")
    if (file.exists()) file.delete()
    val db = PaisheDb.get(app)
    try {
      if (Build.VERSION.SDK_INT >= 30) {
        db.execSQL("VACUUM INTO ?", arrayOf<Any?>(file.absolutePath))
      } else {
        db.rawQuery("PRAGMA wal_checkpoint(FULL)", null).use { it.moveToFirst() }
        File(PaisheDb.path(app)).copyTo(file, overwrite = true)
      }
    } catch (t: Throwable) {
      Log.e("PaisheScan", "VACUUM INTO failed, copying the file", t)
      try {
        db.rawQuery("PRAGMA wal_checkpoint(FULL)", null).use { it.moveToFirst() }
        File(PaisheDb.path(app)).copyTo(file, overwrite = true)
      } catch (t2: Throwable) {
        Log.e("PaisheScan", "backup failed", t2)
        return null
      }
    }
    dir.listFiles { f -> f.name.startsWith("before-import-") }
      ?.sortedByDescending { it.lastModified() }
      ?.drop(3)
      ?.forEach { it.delete() }
    return file.absolutePath
  }
}
