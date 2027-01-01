package expo.modules.paishenative.core

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import expo.modules.paishenative.ledger.Alert
import expo.modules.paishenative.ledger.Decided
import expo.modules.paishenative.ledger.Kind
import expo.modules.paishenative.ledger.Outcome
import expo.modules.paishenative.popup.PopupController
import java.util.concurrent.Executors

/**
 * One pipeline for real SMS, real notifications and the "Simulate" test buttons:
 * ledger (keep the alert, match, save) -> notification -> popup -> reminder.
 * Runs fully native, so it works when the JS app is closed. Everything that changes payments runs on
 * [executor], one at a time.
 */
object Pipeline {
  private const val TAG = "PaishePipeline"
  val executor = Executors.newSingleThreadExecutor()
  private val main = Handler(Looper.getMainLooper())

  data class Result(val kind: String, val txId: Long? = null, val message: String)

  private fun describe(o: Outcome): Result {
    val (kind, message) = when (o.kind) {
      Kind.NEW -> "saved" to "Saved as new payment #${o.txId}"
      Kind.ASK -> "ask" to "Saved as payment #${o.txId}, might be one already saved: asking (not counted twice)"
      Kind.JOINED -> "merged" to "Same payment as #${o.txId} (${o.reason}), no second popup"
      Kind.REPEAT -> "seen" to "Exact same message again, ignored"
      Kind.IGNORED -> "ignored" to "Ignored: ${reasonText(o.reason)}"
      Kind.UNRECOGNIZED -> "unrecognized" to "Looks like money but unclear, saved to Needs review"
      Kind.NOT_MONEY -> "notmoney" to "Not a money message, ignored"
      Kind.ERROR -> "error" to "Could not read this one yet (${o.reason}); it is kept and tried again"
    }
    return Result(kind, o.txId, message)
  }

  /** [quiet]: no popup (an old notification found in the shade). */
  fun process(context: Context, alert: Alert, quiet: Boolean = false): Result {
    val ctx = context.applicationContext
    val out = Repo(ctx).ledger.ingest(alert)
    show(ctx, out, quiet)
    val result = describe(out)
    Log.i(TAG, "${alert.source}: ${result.message}")
    return result
  }

  /** Alerts stored but not yet decided (the app was killed half way, or something failed). */
  fun retryUnfinished(context: Context) {
    val ctx = context.applicationContext
    val ledger = Repo(ctx).ledger
    for (id in ledger.unfinished()) show(ctx, ledger.process(id), quiet = true)
  }

  private fun show(ctx: Context, out: Outcome, quiet: Boolean) {
    val repo = Repo(ctx)
    val tx = out.txId?.let { repo.getTx(it) }
    when (out.kind) {
      Kind.NEW -> if (tx != null) {
        if (tx.held) {
          Notifier.postCheck(ctx, tx)
        } else if (tx.status == "PENDING") {
          Notifier.postPayment(ctx, tx)
          if (!quiet) showPopup(ctx, tx.id)
        }
        Reminders.reschedule(ctx)
      }
      // a possible match never gets a second full popup: a small question instead
      Kind.ASK -> if (tx != null) {
        Notifier.postSamePayment(ctx, tx, out.candidates.mapNotNull { repo.getTx(it) })
        main.post { PopupController.askSame(ctx, tx.id, out.candidates) }
        Reminders.reschedule(ctx)
      }
      Kind.JOINED, Kind.REPEAT -> if (tx != null && tx.live) {
        main.post { PopupController.joined(ctx, tx.id) }
        if (tx.status == "PENDING" && !tx.held && out.kind == Kind.JOINED) Notifier.updatePayment(ctx, tx)
      }
      else -> {}
    }
    if (out.kind in setOf(Kind.NEW, Kind.ASK, Kind.JOINED, Kind.UNRECOGNIZED)) DataBus.changed(out.kind.name.lowercase())
  }

  /**
   * Call after anything the user changes (answer, delete, join, restore, rule, AI reply): popups,
   * notifications and reminders that no longer apply go away.
   */
  fun afterChange(context: Context, what: String) {
    val ctx = context.applicationContext
    main.post { PopupController.sync(ctx) }
    Notifier.tidy(ctx)
    Reminders.reschedule(ctx)
    DataBus.changed(what)
  }

  /**
   * "Same payment?" answered, from a notification, the popup or the app. If the two have details
   * that disagree and [keepId] is null, nothing changes and the app opens to ask which to keep.
   */
  fun decide(context: Context, a: Long, b: Long, same: Boolean, keepId: Long?): Decided {
    val ctx = context.applicationContext
    val repo = Repo(ctx)
    val result = repo.ledger.decidePair(a, b, same, keepId)
    Log.i(TAG, "same payment answer: ${result.javaClass.simpleName}")
    when (result) {
      is Decided.Joined -> {
        Notifier.cancelPayment(ctx, result.dropId)
        repo.getTx(result.keepId)?.let { if (it.live && it.status == "PENDING") Notifier.updatePayment(ctx, it) else Notifier.cancelPayment(ctx, it.id) }
      }
      is Decided.Different -> for (id in result.released) {
        repo.getTx(id)?.let { if (it.live && it.status == "PENDING") Notifier.postPayment(ctx, it) else Notifier.cancelPayment(ctx, it.id) }
      }
      is Decided.Conflict -> Notifier.openReview(ctx)
      Decided.Gone -> {}
    }
    afterChange(ctx, "review")
    return result
  }

  fun showPopup(context: Context, txId: Long) {
    val ctx = context.applicationContext
    if (!Settings.canDrawOverlays(ctx)) return
    main.post {
      try {
        PopupController.enqueue(ctx, txId)
      } catch (t: Throwable) {
        Log.e(TAG, "popup failed", t)
      }
    }
  }

  private fun reasonText(r: String?) = when (r) {
    "otp" -> "OTP / verification code"
    "request" -> "money request (not a payment)"
    "failed" -> "failed / declined payment"
    "future" -> "future or due payment, not done yet"
    "promo" -> "offer / promo / loan message"
    "balance" -> "balance only"
    "pending" -> "payment still processing"
    "blocked" -> "blocked transaction (no money moved)"
    "mandate" -> "autopay setup (no money moved)"
    "limit" -> "limit change (not a payment)"
    "format" -> "a message format you marked as not a payment"
    else -> r ?: ""
  }
}
