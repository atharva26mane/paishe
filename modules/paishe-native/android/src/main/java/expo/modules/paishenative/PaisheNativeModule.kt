package expo.modules.paishenative

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import expo.modules.paishenative.core.Answer
import expo.modules.paishenative.core.DataBus
import expo.modules.paishenative.core.DbBridge
import expo.modules.paishenative.core.Notifier
import expo.modules.paishenative.core.PaisheDb
import expo.modules.paishenative.core.Pipeline
import expo.modules.paishenative.core.Reminders
import expo.modules.paishenative.core.Repo
import expo.modules.paishenative.listener.PaisheNotificationListener
import expo.modules.paishenative.logic.Sources
import expo.modules.paishenative.logic.TxType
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

    Function("dbPath") { PaisheDb.path(context) }

    Function("schemaVersion") { PaisheDb.SCHEMA_VERSION }

    // ---------------- answers / edits ----------------

    AsyncFunction("saveAnswer") { id: Double, json: String ->
      val repo = Repo(context)
      repo.saveAnswer(id.toLong(), Answer.fromJson(JSONObject(json)), System.currentTimeMillis())
      Notifier.cancelPayment(context, id.toLong())
      Reminders.reschedule(context)
      DataBus.changed("saved")
      true
    }

    /** Manual (cash) add: type, amountPaise, merchant, occurredAt + the same answer fields. */
    AsyncFunction("createManual") { json: String ->
      val j = JSONObject(json)
      val repo = Repo(context)
      val now = System.currentTimeMillis()
      val merchant = if (!j.has("merchant") || j.isNull("merchant")) null else j.getString("merchant").trim().ifEmpty { null }
      val id = repo.insertManual(
        TxType.valueOf(j.getString("type")),
        j.getLong("amountPaise"),
        merchant,
        if (j.has("occurredAt") && !j.isNull("occurredAt")) j.getLong("occurredAt") else now,
        now,
      )
      repo.saveAnswer(id, Answer.fromJson(j), now)
      DataBus.changed("saved")
      id.toDouble()
    }

    AsyncFunction("deleteTx") { id: Double ->
      Repo(context).deleteTx(id.toLong())
      Notifier.cancelPayment(context, id.toLong())
      Reminders.reschedule(context)
      DataBus.changed("deleted")
      true
    }

    AsyncFunction("settle") { direction: String, friend: String, amountPaise: Double ->
      val applied = Repo(context).settle(direction, friend, amountPaise.toLong(), null, System.currentTimeMillis())
      DataBus.changed("owed")
      applied.toDouble()
    }

    AsyncFunction("convertUnrecognized") { id: Double, type: String, amountPaise: Double, merchant: String? ->
      val txId = Repo(context).convertUnrecognized(
        id.toLong(),
        TxType.valueOf(type),
        amountPaise.toLong(),
        merchant?.trim()?.ifEmpty { null },
        System.currentTimeMillis(),
      ) ?: throw IllegalArgumentException("Message not found")
      DataBus.changed("saved")
      Pipeline.showPopup(context, txId)
      txId.toDouble()
    }

    // ---------------- pipeline / popup ----------------

    /** Test tools: runs the exact same native pipeline as a real SMS / notification. */
    AsyncFunction("simulate") { text: String, kind: String, sender: String, skipRepeatCheck: Boolean ->
      val source = if (kind == "NOTIFICATION") Sources.NOTIFICATION else Sources.SMS
      val outcome = Pipeline.process(context, text, sender, source, System.currentTimeMillis(), skipRepeatCheck)
      mapOf("kind" to outcome.kind, "txId" to outcome.txId?.toDouble(), "message" to outcome.describe())
    }

    AsyncFunction("showPopup") { id: Double ->
      Pipeline.showPopup(context, id.toLong())
      true
    }

    AsyncFunction("rescheduleReminders") {
      Reminders.reschedule(context)
      true
    }

    // ---------------- permissions / setup ----------------

    Function("getStatus") {
      val ctx = context
      val pm = ctx.getSystemService(PowerManager::class.java)
      mapOf(
        "sms" to (ctx.checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED),
        "notificationAccess" to isListenerEnabled(ctx),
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

  private fun isListenerEnabled(ctx: Context): Boolean {
    val flat = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
    return flat.split(":").any { ComponentName.unflattenFromString(it)?.packageName == ctx.packageName }
  }
}
