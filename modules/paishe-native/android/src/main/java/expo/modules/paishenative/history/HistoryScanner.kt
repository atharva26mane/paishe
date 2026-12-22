package expo.modules.paishenative.history

/** The phone's SMS inbox, oldest first. Android: scan/SmsInbox.kt. Tests: a fake 5,000-message inbox. */
interface SmsSource {
  fun count(): Long

  /** Up to [limit] messages after (date, id), ordered by date then id. */
  fun after(date: Long, id: Long, limit: Int): List<SmsMsg>
}

/**
 * Reads the inbox in batches. Each batch is saved together with the cursor, so if the app is closed or
 * killed half way, the next run continues from the last finished batch: nothing is read twice, nothing
 * is skipped. Never calls the live pipeline (no popup, no notification, no reminder).
 */
class HistoryScanner(private val store: HistoryStore, private val source: SmsSource, private val batchSize: Int = 200) {
  /** Returns true when the whole inbox was read (scan is then READY for review). */
  fun run(importId: Long, shouldStop: () -> Boolean = { false }, onProgress: () -> Unit = {}): Boolean {
    while (true) {
      val imp = store.getImport(importId) ?: return false
      if (imp.status != "SCANNING") return imp.status == "READY"
      val msgs = source.after(imp.cursorDate, imp.cursorId, batchSize)
      if (msgs.isEmpty()) {
        store.finishScan(importId)
        onProgress()
        return true
      }
      if (!store.processBatch(importId, msgs)) return false
      onProgress()
      if (shouldStop()) return false
    }
  }
}
