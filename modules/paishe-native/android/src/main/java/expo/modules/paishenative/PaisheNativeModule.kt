package expo.modules.paishenative

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import expo.modules.paishenative.core.AndroidSqlDb
import expo.modules.paishenative.core.Busy
import expo.modules.paishenative.core.answerFromJson
import expo.modules.paishenative.ledger.AlertExport
import expo.modules.paishenative.ledger.Alert
import expo.modules.paishenative.ledger.Decided
import expo.modules.paishenative.core.DataBus
import expo.modules.paishenative.core.DbBridge
import expo.modules.paishenative.core.Notifier
import expo.modules.paishenative.core.PaisheDb
import expo.modules.paishenative.core.Pipeline
import expo.modules.paishenative.core.Reminders
import expo.modules.paishenative.core.Repo
import expo.modules.paishenative.backup.RestoreRunner
import expo.modules.paishenative.listener.PaisheNotificationListener
import expo.modules.paishenative.history.Preview
import expo.modules.paishenative.history.Restore
import expo.modules.paishenative.logic.Sources
import expo.modules.paishenative.scan.LocalBackup
import expo.modules.paishenative.scan.ScanRunner
import expo.modules.paishenative.logic.TxType
import expo.modules.paishenative.update.Updates
import org.json.JSONObject

class PaisheNativeModule : Module() {
  private val context: Context
    get() = appContext.reactContext?.applicationContext ?: throw IllegalStateException("No context")

  override fun definition() = ModuleDefinition {
    Name("PaisheNative")

    Events("onDataChanged")

    OnCreate {
      DataBus.listener = { what -> sendEvent("onDataChanged", mapOf("what" to what)) }
      try {
        Notifier.ensureChannels(context)
      } catch (_: Throwable) {
      }
    }

    OnDestroy {
      DataBus.listener = null
    }

    // ---------------- database (one SQLite engine for native + JS) ----------------

    AsyncFunction("dbQuery") { sql: String, args: List<Any?> ->
      DbBridge.query(PaisheDb.get(context), sql, args)
    }

    AsyncFunction("dbRun") { sql: String, args: List<Any?> ->
      val r = DbBridge.run(PaisheDb.get(context), sql, args)
      DataBus.changed("db")
      r
    }

    AsyncFunction("dbBatch") { statements: List<Map<String, Any?>> ->
      val db = PaisheDb.get(context)
      db.beginTransaction()
      try {
        for (s in statements) {
          val sql = s["sql"] as String
          @Suppress("UNCHECKED_CAST")
          val args = (s["args"] as? List<Any?>) ?: emptyList()
          DbBridge.run(db, sql, args)
        }
        db.setTransactionSuccessful()
      } finally {
        db.endTransaction()
      }
      DataBus.changed("db")
      true
    }

    /** Several reads at one moment in time (nothing can be saved in between), for a backup. */
    AsyncFunction("dbSnapshot") { queries: List<String> ->
      val db = PaisheDb.get(context)
      db.beginTransaction()
      try {
        queries.map { DbBridge.query(db, it, emptyList()) }
      } finally {
        db.endTransaction()
      }
    }

    // ---------------- restore ----------------

    /**
     * Replaces everything with a backup made by schema [version]. Makes a safety copy first. If anything
     * is wrong with the backup it throws and nothing has changed.
     */
    AsyncFunction("restoreBackup") { version: Double, statements: List<Map<String, Any?>> ->
      RestoreRunner.restore(
        context, version.toInt(),
        statements.map { s -> Restore.Statement(s["sql"] as String, (s["args"] as? List<*> ?: emptyList<Any?>()).map { whole(it) }) },
      )
      true
    }

    /** When the last restore was done, while it can still be undone. */
    Function("lastRestoreAt") { RestoreRunner.lastCopyAt(context)?.toDouble() }

    AsyncFunction("undoRestore") {
      RestoreRunner.goBack(context)
      true
    }

    Function("dbPath") { PaisheDb.path(context) }

    Function("schemaVersion") { PaisheDb.SCHEMA_VERSION }

    // ---------------- answers / edits ----------------

    AsyncFunction("saveAnswer") { id: Double, json: String ->
      val repo = Repo(context)
      val ok = repo.ledger.answers.save(id.toLong(), answerFromJson(JSONObject(json)), System.currentTimeMillis())
      if (!ok) throw IllegalStateException("This payment was deleted")
      Pipeline.afterChange(context, "saved")
      true
    }

    /** Manual (cash) add: type, amountPaise, merchant, occurredAt + the same answer fields. */
    AsyncFunction("createManual") { json: String ->
      val j = JSONObject(json)
      val now = System.currentTimeMillis()
      val merchant = if (!j.has("merchant") || j.isNull("merchant")) null else j.getString("merchant").trim().ifEmpty { null }
      val id = Repo(context).ledger.answers.addManual(
        TxType.valueOf(j.getString("type")),
        j.getLong("amountPaise"),
        merchant,
        if (j.has("occurredAt") && !j.isNull("occurredAt")) j.getLong("occurredAt") else now,
        answerFromJson(j),
        now,
      )
      Pipeline.afterChange(context, "saved")
      id.toDouble()
    }

    /** A missing name typed in Needs review. */
    AsyncFunction("setName") { id: Double, name: String ->
      val ok = Repo(context).ledger.answers.setName(id.toLong(), name.trim())
      Pipeline.afterChange(context, "saved")
      ok
    }

    AsyncFunction("deleteTx") { id: Double ->
      Repo(context).ledger.answers.delete(id.toLong())
      Notifier.cancelPayment(context, id.toLong())
      Pipeline.afterChange(context, "deleted")
      true
    }

    AsyncFunction("settle") { direction: String, friend: String, amountPaise: Double ->
      val applied = Repo(context).ledger.answers.settle(direction, friend, amountPaise.toLong(), null, System.currentTimeMillis())
      Pipeline.afterChange(context, "owed")
      applied.toDouble()
    }

    AsyncFunction("convertUnrecognized") { id: Double, type: String, amountPaise: Double, merchant: String? ->
      val out = Repo(context).ledger.convertUnrecognized(
        id.toLong(),
        TxType.valueOf(type),
        amountPaise.toLong(),
        merchant?.trim()?.ifEmpty { null },
      ) ?: throw IllegalArgumentException("Message not found")
      val txId = out.txId!!
      Pipeline.afterChange(context, "saved")
      // an old (imported) message becomes an Imported payment, and a possible repeat is asked about: no popup
      val tx = Repo(context).getTx(txId)
      if (tx != null && tx.live && !tx.held && tx.status == "PENDING") Pipeline.showPopup(context, txId)
      txId.toDouble()
    }

    // ---------------- Needs review ----------------

    /** "Same payment?": same=false keeps both. keepId only when the two have details that disagree. */
    AsyncFunction("decidePair") { a: Double, b: Double, same: Boolean, keepId: Double? ->
      when (val r = Pipeline.decide(context, a.toLong(), b.toLong(), same, keepId?.toLong())) {
        is Decided.Joined -> mapOf("result" to "joined", "joinId" to r.joinId.toDouble(), "keepId" to r.keepId.toDouble())
        is Decided.Conflict -> mapOf("result" to "conflict", "fields" to r.fields)
        is Decided.Different -> mapOf("result" to "different")
        Decided.Gone -> mapOf("result" to "gone")
      }
    }

    AsyncFunction("undoJoin") { joinId: Double ->
      val ok = Repo(context).ledger.undoJoin(joinId.toLong())
      Pipeline.afterChange(context, "review")
      ok
    }

    /** An alert joined by its number becomes a payment of its own. */
    AsyncFunction("separate") { evidenceId: Double ->
      val id = Repo(context).ledger.separate(evidenceId.toLong())
      Pipeline.afterChange(context, "review")
      id?.toDouble()
    }

    AsyncFunction("resolveFlag") { txId: Double, kind: String, keep: Boolean ->
      Repo(context).ledger.resolveFlag(txId.toLong(), kind, keep)
      Pipeline.afterChange(context, "review")
      true
    }

    /** The alert log with names, account digits and ref numbers hidden. */
    AsyncFunction("exportAlertLog") {
      AlertExport.text(AndroidSqlDb(PaisheDb.get(context)))
    }

    /** After a restore or anything else that rewrote payments. */
    AsyncFunction("refresh") {
      Repo(context).ledger.recompute()
      Pipeline.afterChange(context, "import")
      true
    }

    // ---------------- SMS history scan (old messages: never popups, notifications or reminders) ----------------

    AsyncFunction("scanStart") {
      ScanRunner.start(context).toDouble()
    }

    AsyncFunction("scanResume") {
      ScanRunner.resume(context)
      ScanRunner.isRunning()
    }

    AsyncFunction("scanCancel") { importId: Double ->
      ScanRunner.store(context).cancel(importId.toLong())
      DataBus.changed("scan")
      true
    }

    AsyncFunction("scanPreview") { importId: Double ->
      previewMap(ScanRunner.store(context).preview(importId.toLong()))
    }

    AsyncFunction("scanImport") { importId: Double ->
      Busy.during(Busy.SCAN) {
        val store = ScanRunner.store(context)
        val path = LocalBackup.make(context, importId.toLong())
        val r = store.commit(importId.toLong(), path)
        Pipeline.afterChange(context, "import")
        mapOf("imported" to r.imported.toDouble(), "already" to r.already.toDouble(), "unrecognized" to r.unrecognized.toDouble(), "backupPath" to path)
      }
    }

    AsyncFunction("scanUndo") { importId: Double ->
      Busy.during(Busy.SCAN) {
        val r = ScanRunner.store(context).undo(importId.toLong())
        Pipeline.afterChange(context, "import")
        mapOf("removed" to r.removed.toDouble(), "kept" to r.kept.toDouble(), "unrecognizedRemoved" to r.unrecognizedRemoved.toDouble())
      }
    }

    // ---------------- updates (Paishe itself never goes online: the Paishe Updater app does) ----------------

    /** Is Paishe in the middle of the popup, an SMS scan, a statement import or a restore? */
    Function("updateBusy") {
      val s = Busy.status()
      mapOf("busy" to s.busy, "reason" to s.reason)
    }

    Function("appVersion") { Updates.appVersion(context) }

    Function("isUpdaterInstalled") { Updates.isUpdaterInstalled(context) }

    /** "updater", "browser" (Updater not installed: the release page) or "none". */
    AsyncFunction("openUpdater") { Updates.openUpdater(context, appContext.currentActivity) }

    Function("lastRunVersionCode") { Updates.lastRunVersionCode(context)?.toDouble() }

    Function("setLastRunVersionCode") { code: Double ->
      Updates.setLastRunVersionCode(context, code.toLong())
      true
    }

    /**
     * After an update: bank SMS that came while Paishe was being replaced, through the normal scan and
     * import (Imported, no popups, Undo in Scan old messages). [since] is kept within the last 30 days.
     */
    AsyncFunction("catchUpScan") { since: Double ->
      val now = System.currentTimeMillis()
      val from = since.toLong().coerceIn(now - 30L * 24 * 3600_000, now)
      val r = ScanRunner.catchUp(context, from)
      if (r != null && r.added + r.unclear > 0) Pipeline.afterChange(context, "import")
      mapOf(
        "status" to (r?.status ?: "noPermission"),
        "added" to (r?.added ?: 0).toDouble(),
        "already" to (r?.already ?: 0).toDouble(),
        "unclear" to (r?.unclear ?: 0).toDouble(),
        "checked" to (r?.checked ?: 0L).toDouble(),
      )
    }

    // ---------------- names: category once per name, joins ----------------

    AsyncFunction("nameRule") { nameKey: String, kind: String, categoryId: Double?, skip: Boolean ->
      val n = ScanRunner.store(context).applyNameRule(nameKey, kind, categoryId?.toLong(), skip)
      Pipeline.afterChange(context, "saved")
      n.toDouble()
    }

    AsyncFunction("joinSuggestions") {
      ScanRunner.store(context).joinSuggestions().map { g ->
        g.map { mapOf("key" to it.key, "name" to it.name, "count" to it.count.toDouble()) }
      }
    }

    AsyncFunction("joinNames") { keys: List<String>, mainKey: String, groupName: String ->
      ScanRunner.store(context).joinNames(keys, mainKey, groupName)
      DataBus.changed("names")
      true
    }

    AsyncFunction("unjoinNames") { groupKey: String ->
      ScanRunner.store(context).unjoin(groupKey)
      DataBus.changed("names")
      true
    }

    AsyncFunction("dismissJoin") { keys: List<String> ->
      ScanRunner.store(context).dismissJoin(keys)
      DataBus.changed("names")
      true
    }

    // ---------------- Unrecognized: one fix per message format ----------------

    AsyncFunction("fixFormat") { formatKey: String, action: String, type: String?, amountIndex: Double? ->
      val n = ScanRunner.store(context).fixFormat(formatKey, action, type?.let { TxType.valueOf(it) }, amountIndex?.toInt())
      Pipeline.afterChange(context, "saved")
      n.toDouble()
    }

    // ---------------- pipeline / popup ----------------

    /** Test tools: runs the exact same native pipeline as a real SMS / notification. */
    AsyncFunction("simulate") { text: String, kind: String, sender: String, skipRepeatCheck: Boolean ->
      val source = if (kind == "NOTIFICATION") Sources.NOTIFICATION else Sources.SMS
      val now = System.currentTimeMillis()
      // "treat as new": a fresh time stamp makes it a new alert, otherwise it is the same one again
      val alert = Alert(
        source, sender, text, receivedAt = now, sentAt = if (skipRepeatCheck) now else 0L,
        postKey = if (source == Sources.NOTIFICATION) "simulate-${if (skipRepeatCheck) now else 0L}" else null,
      )
      val outcome = Pipeline.process(context, alert)
      mapOf("kind" to outcome.kind, "txId" to outcome.txId?.toDouble(), "message" to outcome.message)
    }

    AsyncFunction("showPopup") { id: Double ->
      Pipeline.showPopup(context, id.toLong())
      true
    }

    AsyncFunction("rescheduleReminders") {
      Reminders.reschedule(context)
      true
    }

    // ---------------- privacy ----------------

    /** Clipboard text marked sensitive: Android 13+ doesn't show it in its preview, and keyboards shouldn't keep it. */
    AsyncFunction("copySensitive") { text: String ->
      val cm = context.getSystemService(ClipboardManager::class.java) ?: throw IllegalStateException("No clipboard")
      val clip = ClipData.newPlainText("Paishe", text)
      clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
      cm.setPrimaryClip(clip)
      true
    }

    /** Hides the app's picture in the recent-apps list while the lock is on. His own screenshots still work (Android 13+). */
    AsyncFunction("hideInRecents") { hide: Boolean ->
      val activity = appContext.currentActivity
      activity?.runOnUiThread {
        if (Build.VERSION.SDK_INT >= 33) activity.setRecentsScreenshotEnabled(!hide)
        else if (hide) activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
      }
      activity != null
    }

    // ---------------- permissions / setup ----------------

    Function("getStatus") {
      val ctx = context
      val pm = ctx.getSystemService(PowerManager::class.java)
      mapOf(
        "sms" to (ctx.checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED),
        "readSms" to (ctx.checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED),
        "notificationAccess" to isListenerEnabled(ctx),
        // access can be on while Android has dropped the listener
        "listenerConnected" to PaisheNotificationListener.connected,
        "overlay" to Settings.canDrawOverlays(ctx),
        "postNotifications" to (
          Build.VERSION.SDK_INT < 33 ||
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
          ),
        "battery" to (pm?.isIgnoringBatteryOptimizations(ctx.packageName) == true),
        "sdkInt" to Build.VERSION.SDK_INT,
        "manufacturer" to Build.MANUFACTURER,
        "packageName" to ctx.packageName,
      )
    }

    AsyncFunction("openSettings") { which: String ->
      val ctx = context
      val pkgUri = Uri.parse("package:${ctx.packageName}")
      val intents: List<Intent> = when (which) {
        "appInfo" -> listOf(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri))
        "overlay" -> listOf(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri), Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri))
        "notificationAccess" -> {
          val list = mutableListOf<Intent>()
          if (Build.VERSION.SDK_INT >= 30) {
            list.add(
              Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                ComponentName(ctx, PaisheNotificationListener::class.java).flattenToString(),
              ),
            )
          }
          list.add(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
          list
        }
        "notifications" -> listOf(
          Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName),
          Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri),
        )
        "security" -> listOf(Intent(Settings.ACTION_SECURITY_SETTINGS))
        "battery" -> listOf(
          Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri),
          Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        )
        "samsungBattery" -> listOf(
          Intent().setComponent(ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity")),
          Intent().setComponent(ComponentName("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity")),
          Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri),
        )
        else -> listOf(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri))
      }
      var opened = false
      for (i in intents) {
        try {
          i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          val activity = appContext.currentActivity
          if (activity != null) activity.startActivity(i) else ctx.startActivity(i)
          opened = true
          break
        } catch (_: Throwable) {
        }
      }
      opened
    }

    AsyncFunction("listLaunchableApps") {
      val ctx = context
      val pm = ctx.packageManager
      val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
      pm.queryIntentActivities(i, 0)
        .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
        .distinctBy { it.first }
        .filter { it.first != ctx.packageName }
        .sortedBy { it.second.lowercase() }
        .map { mapOf("packageName" to it.first, "label" to it.second) }
    }
  }

  private fun previewMap(p: Preview): Map<String, Any?> = mapOf(
    "importId" to p.importId.toDouble(),
    "checked" to p.checked.toDouble(),
    "found" to p.found.toDouble(),
    "newCount" to p.newCount.toDouble(),
    "already" to p.already.toDouble(),
    "notUnderstood" to p.notUnderstood.toDouble(),
    "personal" to p.personal.toDouble(),
    "from" to p.from?.toDouble(),
    "to" to p.to?.toDouble(),
    "spent" to p.spent.toDouble(),
    "earned" to p.earned.toDouble(),
    "refunds" to p.refunds.toDouble(),
    "leftOut" to p.leftOut.toDouble(),
    "toReview" to p.toReview.toDouble(),
  )

  /** Numbers from JS arrive as doubles; whole ones are stored as whole numbers. */
  private fun whole(v: Any?): Any? = when (v) {
    is Double -> if (v % 1.0 == 0.0 && kotlin.math.abs(v) < 9.0e15) v.toLong() else v
    is Int -> v.toLong()
    else -> v
  }

  private fun isListenerEnabled(ctx: Context): Boolean {
    val flat = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
    return flat.split(":").any { ComponentName.unflattenFromString(it)?.packageName == ctx.packageName }
  }
}
