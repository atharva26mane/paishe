package expo.modules.paishenative.core

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import expo.modules.paishenative.logic.Banks
import expo.modules.paishenative.logic.Dedupe
import expo.modules.paishenative.logic.Formats
import expo.modules.paishenative.logic.History
import expo.modules.paishenative.logic.OwnNames
import expo.modules.paishenative.logic.ParseResult
import expo.modules.paishenative.logic.Roles
import expo.modules.paishenative.logic.Sources
import expo.modules.paishenative.logic.TxParser
import expo.modules.paishenative.logic.TxType
import expo.modules.paishenative.popup.PopupController
import java.util.concurrent.Executors

/**
 * One pipeline for real SMS, real notifications and the "Simulate" test buttons:
 * parse -> repeat check -> dedupe -> save -> notification -> popup -> reminder.
 * Runs fully native, so it works when the JS app is closed.
 */
object Pipeline {
  private const val TAG = "PaishePipeline"
  val executor = Executors.newSingleThreadExecutor()
  private val main = Handler(Looper.getMainLooper())
  private val PAYMENT_WORDS = Regex("\\b(?:paid|sent|received|debited|credited|payment|transferred|refund)", RegexOption.IGNORE_CASE)

  data class Outcome(val kind: String, val txId: Long? = null, val detail: String? = null) {
    fun describe(): String = when (kind) {
      "saved" -> "Saved as new payment #$txId" + (detail?.let { " ($it)" } ?: "")
      "merged" -> "Same payment as #$txId, merged into it (no second popup)"
      "seen" -> "Exact same message was already seen, ignored"
      "ignored" -> "Ignored: ${detail ?: ""}"
      "unrecognized" -> "Looks like money but unclear, saved to Unrecognized list"
      "notmoney" -> "Not a money message, ignored"
      else -> kind
    }
  }

  fun process(
    context: Context,
    text: String,
    sender: String?,
    source: String,
    time: Long,
    skipRepeatCheck: Boolean = false,
  ): Outcome {
    val ctx = context.applicationContext
    val repo = Repo(ctx)
    val now = System.currentTimeMillis()
    // Personal chats (SMS from a phone number) are never read, live or in a scan (his choice, Dec 22).
    if (source == Sources.SMS && History.isPersonal(sender)) {
      Log.i(TAG, "SMS: Ignored: personal chat (sent from a phone number)")
      return Outcome("ignored", detail = "personal chat (sent from a phone number)")
    }
    val hash = Dedupe.messageHash(source, sender, text)
    if (!skipRepeatCheck && repo.isSeen(hash, now)) return Outcome("seen")

    var result = TxParser.classify(text, sender, source, time)
    // A format the user fixed on the Unrecognized screen: read it the way they showed.
    if (result == ParseResult.Unrecognized) {
      val rule = repo.history.formatRule(Formats.key(Banks.fromSender(source, sender), text))
      if (rule?.action == "IGNORE") result = ParseResult.Ignored("format")
      if (rule?.action == "TX") repo.history.txFromFormat(text, sender, source, time, rule)?.let { result = ParseResult.Tx(it) }
    }
    val outcome: Outcome = when (val r = result) {
      is ParseResult.Ignored -> Outcome("ignored", detail = reasonText(r.reason))
      ParseResult.NotMoney -> Outcome("notmoney")
      ParseResult.Unrecognized -> {
        // App notifications: only keep unclear ones that talk about a payment (skip app adverts).
        if (source == Sources.NOTIFICATION && !PAYMENT_WORDS.containsMatchIn(text)) {
          Outcome("notmoney")
        } else {
          repo.insertUnrecognized(text, sender, source, time)
          Outcome("unrecognized")
        }
      }
      is ParseResult.Tx -> {
        val p = r.tx
        var mergedId: Long? = null
        var newId: Long? = null
        repo.db.beginTransaction()
        try {
          val dup = Dedupe.findDuplicate(p, repo.dedupeCandidates(p))
          if (dup != null) {
            repo.mergeInto(dup, p, now)
            mergedId = dup
          } else {
            var role = p.suggestedRole
            if (role == null && OwnNames.matches(p.merchantOrPerson, repo.ownNames())) role = Roles.SELF_TRANSFER
            newId = repo.insertParsed(p, role, now)
          }
          repo.db.setTransactionSuccessful()
        } finally {
          repo.db.endTransaction()
        }
        if (mergedId != null) Outcome("merged", mergedId) else Outcome("saved", newId, p.type.name.lowercase())
      }
    }
    repo.markSeen(hash, now)

    when (outcome.kind) {
      "saved" -> {
        val id = outcome.txId!!
        repo.getTx(id)?.let { Notifier.postPayment(ctx, it) }
        showPopup(ctx, id)
        Reminders.reschedule(ctx)
      }
      "merged" -> {
        val id = outcome.txId!!
        main.post { PopupController.refreshIfShowing(ctx, id) }
        repo.getTx(id)?.let { if (it.status == "PENDING") Notifier.postPayment(ctx, it) }
      }
    }
    if (outcome.kind in setOf("saved", "merged", "unrecognized")) DataBus.changed(outcome.kind)
    Log.i(TAG, "${source}: ${outcome.describe()}")
    return outcome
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

  private fun reasonText(r: String) = when (r) {
    "otp" -> "OTP / verification code"
    "request" -> "money request (not a payment)"
    "failed" -> "failed / declined payment"
    "future" -> "future or due payment, not done yet"
    "promo" -> "offer / promo / loan message"
    "balance" -> "balance only"
    "format" -> "a message format you marked as not a payment"
    else -> r
  }

  @Suppress("unused")
  fun typeLabel(t: TxType) = t.name
}
