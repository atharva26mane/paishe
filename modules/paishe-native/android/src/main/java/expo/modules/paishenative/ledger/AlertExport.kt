package expo.modules.paishenative.ledger

import expo.modules.paishenative.history.SqlDb
import expo.modules.paishenative.history.l
import expo.modules.paishenative.history.s
import expo.modules.paishenative.logic.Formats
import expo.modules.paishenative.logic.Refs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The alert log as text he can share: names, account digits and ref numbers are replaced by labels
 * (the same label for the same value, so repeats are still visible). Message words that aren't
 * common bank words are blanked, as are all numbers.
 */
object AlertExport {
  fun text(db: SqlDb, limit: Int = 50_000): String {
    val labels = HashMap<String, String>()
    val counts = HashMap<String, Int>()
    fun label(kind: String, value: String?): String {
      if (value.isNullOrBlank()) return "-"
      return labels.getOrPut("$kind:${value.lowercase()}") {
        val n = (counts[kind] ?: 0) + 1
        counts[kind] = n
        "$kind$n"
      }
    }
    val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    val out = StringBuilder("Paishe alert log (names, account digits and ref numbers hidden)\n")
    for (r in db.query("SELECT * FROM evidence ORDER BY received_at DESC, id DESC LIMIT ?", limit)) {
      val source = r.s("source") ?: ""
      // the bank header or app package says where it came from; a person's number never gets here
      val from = r.s("source_key")?.substringAfter(':') ?: source
      out.append('\n').append(time.format(Date(r.l("received_at")!!))).append("  ").append(source).append(' ').append(from).append('\n')
      out.append("  read: ")
      if (r.l("amount_paise") == null) out.append("nothing")
      else {
        out.append(r.s("type")).append(" ").append(r.l("amount_paise")!! / 100.0)
        out.append(", name ").append(label("name", r.s("name")))
        out.append(", account ").append(label("account", r.s("account_last4")))
        out.append(", ref ").append(label("ref", Refs.key(r.s("upi_ref"))))
        if (r.s("app_txn_id") != null) out.append(", app id ").append(label("appid", Refs.key(r.s("app_txn_id"))))
      }
      out.append('\n')
      out.append("  decision: ").append(r.s("decision"))
      r.l("tx_id")?.let { out.append(" (payment #").append(it).append(')') }
      r.s("reason")?.let { out.append(", ").append(it.replace(Regex("#\\d+"), "#…")) }
      out.append('\n')
      val raw = r.s("raw_text")
      if (!raw.isNullOrBlank()) out.append("  words: ").append(Formats.template(raw)).append('\n')
    }
    return out.toString()
  }
}
