package expo.modules.paishenative.core

import java.util.concurrent.atomic.AtomicInteger

/**
 * What Paishe is in the middle of, so an update is never installed then (Settings → Check for update,
 * and the Paishe Updater asks through UpdateStatusProvider). Lives in this process only: when Paishe
 * isn't running, nothing is busy. Plain Kotlin (no Android), so it is unit tested.
 *
 * Counters for work that starts and ends ([during]), and a plain on/off for the popup window ([set]).
 * Shows only that something runs and which kind, never any data.
 */
object Busy {
  const val POPUP = "popup"
  const val SCAN = "scan"
  const val IMPORT = "import"
  const val RESTORE = "restore"

  /** Also the order in which a reason is reported when several run at once. */
  val REASONS = listOf(POPUP, RESTORE, IMPORT, SCAN)

  data class Status(val busy: Boolean, val reason: String?)

  private val counts: Map<String, AtomicInteger> = REASONS.associateWith { AtomicInteger(0) }

  @Volatile private var popupShown = false

  private fun counter(reason: String) = counts[reason] ?: throw IllegalArgumentException("unknown reason $reason")

  fun begin(reason: String) {
    counter(reason).incrementAndGet()
  }

  /** Never goes below 0, so an extra end can't hide a later begin. */
  fun end(reason: String) {
    counter(reason).updateAndGet { if (it > 0) it - 1 else 0 }
  }

  inline fun <T> during(reason: String, block: () -> T): T {
    begin(reason)
    try {
      return block()
    } finally {
      end(reason)
    }
  }

  /** The popup window is on screen (true) or gone (false). Setting it twice is fine. */
  fun setPopup(shown: Boolean) {
    popupShown = shown
  }

  fun isBusy(reason: String): Boolean = if (reason == POPUP) popupShown || counter(POPUP).get() > 0 else counter(reason).get() > 0

  fun status(): Status {
    val reason = REASONS.firstOrNull { isBusy(it) }
    return Status(reason != null, reason)
  }

  /** Tests only. */
  internal fun reset() {
    counts.values.forEach { it.set(0) }
    popupShown = false
  }
}
