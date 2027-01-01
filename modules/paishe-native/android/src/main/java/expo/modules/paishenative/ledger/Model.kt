package expo.modules.paishenative.ledger

import expo.modules.paishenative.logic.ParsedTx
import expo.modules.paishenative.logic.TxType

/** One alert as it arrived, before anything is decided about it. */
data class Alert(
  /** Sources.SMS, Sources.NOTIFICATION or Ledger.STATEMENT. */
  val source: String,
  /** SMS header, app package, or statement app name. */
  val sender: String?,
  val text: String,
  val receivedAt: Long,
  /** SMS service-centre time, the notification's own "when", or the statement row's time. */
  val sentAt: Long? = null,
  /** Android's notification key. Tells an update or re-post apart from a new notification. */
  val postKey: String? = null,
  /** Set for the SMS history scan: saved as Imported, never pop up. */
  val importId: Long? = null,
  /** Set for statement import. */
  val stmtImportId: Long? = null,
  /** The words as the previous version would have joined them, to recognise what it saved. */
  val legacyText: String? = null,
  /** Statement rows are already read; other alerts are read from [text]. */
  val parsed: ParsedTx? = null,
)

enum class Kind {
  /** A new payment. */
  NEW,
  /** A new payment that might be one already saved: ask him. It isn't counted until he answers. */
  ASK,
  /** Proven to be a saved payment (same ref number, amount and type). */
  JOINED,
  /** The very same alert again. */
  REPEAT,
  IGNORED,
  UNRECOGNIZED,
  NOT_MONEY,
  ERROR,
}

data class Outcome(
  val kind: Kind,
  val txId: Long? = null,
  val evidenceId: Long? = null,
  /** For ASK: the saved payments it might be. */
  val candidates: List<Long> = emptyList(),
  val reason: String? = null,
  /** The match is a payment he deleted. */
  val deletedMatch: Boolean = false,
)

data class Split(val friend: String, val amountPaise: Long)

/** What the user answered in the popup (or the edit screen). */
data class Answer(
  val type: TxType,
  val amountPaise: Long,
  val categoryId: Long?,
  val needWant: String?,
  val note: String?,
  val splits: List<Split>,
  /** For "Friend paid back" (credit) or "Sent to friend" paying back (debit): friend to settle. */
  val settleFriend: String?,
  val merchant: String? = null,
  val occurredAt: Long? = null,
  /** True when caller wants merchant/occurredAt updated (edit screen). */
  val updateDetails: Boolean = false,
)

/** "Same payment?" answers. */
sealed class Decided {
  data class Joined(val keepId: Long, val dropId: Long, val joinId: Long) : Decided()
  /** Both have details that disagree: he picks which payment's details to keep. */
  data class Conflict(val fields: List<String>) : Decided()
  /** Payments that count again now. */
  data class Different(val released: List<Long>) : Decided()
  object Gone : Decided()
}
