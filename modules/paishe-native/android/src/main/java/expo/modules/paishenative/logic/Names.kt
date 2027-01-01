package expo.modules.paishenative.logic

/**
 * Payee / payer names. Pure, JVM tested.
 *  - [clean]: what we show ("SWIGGY LTD" from "SWIGGY LTD UPI 123456789012", "swiggy" from "swiggy@ybl").
 *  - [key]: the grouping key for one name (case and punctuation don't matter, nothing else is merged).
 *  - [suggestJoins]: names that look like the same shop. Only SUGGESTED: the user confirms every join.
 */
object Names {
  private val VPA_JUNK = setOf(
    "paytmqr", "bharatpe", "ybl", "okaxis", "okhdfcbank", "oksbi", "okicici", "upi", "paytm", "q", "qr",
    "gpay", "phonepe", "mab", "bhim", "pay", "merchant", "store",
  )
  private val CODE_WORDS = setOf(
    "upi", "imps", "neft", "rtgs", "p2m", "p2a", "vpa", "ref", "refno", "rrn", "utr", "txn", "id", "no", "dr", "cr",
  )
  /** Words that don't make two shops different ("Swiggy" vs "Swiggy Ltd"). Used for suggestions only. */
  private val SUFFIXES = setOf(
    "ltd", "limited", "pvt", "private", "llp", "inc", "co", "corp", "company", "india", "in", "technologies", "technology",
    "tech", "services", "service", "payments", "payment", "retail", "store", "stores", "online", "the", "and", "&",
  )

  fun clean(raw: String?): String? {
    if (raw.isNullOrBlank()) return null
    val out = mutableListOf<String>()
    for (tok0 in raw.trim().split(Regex("\\s+"))) {
      var tok = tok0
      if (tok.contains('@')) {
        // UPI ID: keep only a readable local part ("swiggy@ybl" -> "swiggy", "98765@ybl" -> nothing)
        val local = tok.substringBefore('@').replace(Regex("[^A-Za-z]+"), " ").trim()
        val words = local.split(' ').filter { it.length >= 3 && it.lowercase() !in VPA_JUNK }
        if (words.isEmpty()) continue
        tok = words.joinToString(" ")
      }
      tok = tok.replace(Regex("[^A-Za-z0-9&.'\\- ]"), " ").trim().trim('.', '-', '\'')
      if (tok.isEmpty()) continue
      for (part in tok.split(Regex("\\s+"))) {
        val p = part.trim('.', '-', '\'')
        if (p.isEmpty()) continue
        val digits = p.count { it.isDigit() }
        val letters = p.count { it.isLetter() }
        if (digits >= 3) continue // refs, phone numbers, account numbers
        if (Regex("^[Xx*]{2,}\\d*$").matches(p)) continue // XXXX1234 masks
        if (p.lowercase() in CODE_WORDS) continue
        if (letters == 0) continue
        out.add(p)
      }
    }
    val s = out.joinToString(" ").replace(Regex("\\s{2,}"), " ").trim()
    if (s.count { it.isLetter() } < 2) return null
    return if (s.length > 40) s.take(40).trim() else s
  }

  /** One key per name: lower case, only letters/digits/&, single spaces. */
  fun key(name: String?): String? {
    if (name.isNullOrBlank()) return null
    val k = name.lowercase().replace(Regex("[^a-z0-9&]+"), " ").trim().replace(Regex("\\s+"), " ")
    return k.ifEmpty { null }
  }

  /** "swiggy ltd" -> "swiggy", "big bazaar retail" -> "bigbazaar". For suggestions only. */
  fun similarityKey(key: String): String {
    val words = key.split(' ').filter { it.isNotEmpty() }
    val kept = words.filter { it !in SUFFIXES }
    return (kept.ifEmpty { words }).joinToString("")
  }

  /** The name shown when no name was found: "Unknown SBI". */
  fun unknown(bank: String?): String = if (bank.isNullOrBlank()) "Unknown" else "Unknown $bank"

  data class NameInfo(val key: String, val name: String, val count: Int)

  /** Dismissed suggestions are stored by this id. */
  fun suggestionId(keys: Collection<String>): String = keys.sorted().joinToString("|")

  /**
   * Groups of names that look like the same shop. [joined] maps member key -> group key (already joined
   * names count as one). Each returned list has 2+ entries, one per (effective) name, biggest first.
   */
  fun suggestJoins(names: List<NameInfo>, joined: Map<String, String>, dismissed: Set<String>): List<List<NameInfo>> {
    // collapse already-joined names into their group
    val eff = LinkedHashMap<String, NameInfo>()
    for (n in names) {
      val g = joined[n.key] ?: n.key
      val cur = eff[g]
      eff[g] = if (cur == null) NameInfo(g, n.name, n.count) else cur.copy(count = cur.count + n.count)
    }
    val list = eff.values.filter { !it.key.startsWith("unknown") }.toList()
    val parent = IntArray(list.size) { it }
    fun find(x: Int): Int {
      var a = x
      while (parent[a] != a) a = parent[a]
      return a
    }
    val sims = list.map { similarityKey(it.key) }
    for (i in list.indices) for (j in i + 1 until list.size) {
      val a = sims[i]
      val b = sims[j]
      val same = a == b || (minOf(a.length, b.length) >= 5 && (a.startsWith(b) || b.startsWith(a)))
      if (same) parent[find(i)] = find(j)
    }
    val groups = list.indices.groupBy { find(it) }.values
      .filter { it.size >= 2 }
      .map { idx -> idx.map { list[it] }.sortedByDescending { it.count } }
      .filter { g -> suggestionId(g.map { it.key }) !in dismissed }
    return groups.sortedByDescending { g -> g.sumOf { it.count } }
  }
}

/** Bank (or app) a message came from, from its sender. "VM-SBIUPI" -> "SBI". */
object Banks {
  private val APPS = mapOf(
    "com.google.android.apps.nbu.paisa.user" to "GPay",
    "com.phonepe.app" to "PhonePe",
    "com.whatsapp" to "WhatsApp",
    "net.one97.paytm" to "Paytm",
    "in.org.npci.upiapp" to "BHIM",
    "in.amazon.mShop.android.shopping" to "Amazon Pay",
  )
  private val CODES = listOf(
    "SBICRD" to "SBI Card", "SBI" to "SBI", "ICICI" to "ICICI", "HDFC" to "HDFC", "AXIS" to "Axis", "KOTAK" to "Kotak",
    "PNB" to "PNB", "BOBTXN" to "Bank of Baroda", "BOBSMS" to "Bank of Baroda", "BARODA" to "Bank of Baroda",
    "CANBNK" to "Canara", "CANARA" to "Canara", "UNIONB" to "Union Bank", "UBOI" to "Union Bank", "IDFC" to "IDFC FIRST",
    "YESBNK" to "Yes Bank", "YESBK" to "Yes Bank", "INDUS" to "IndusInd", "PAYTM" to "Paytm", "AIRBNK" to "Airtel Payments",
    "FEDBNK" to "Federal", "FEDERAL" to "Federal", "BOIIND" to "Bank of India", "IOBCHN" to "IOB", "CENTBK" to "Central Bank",
    "AUBANK" to "AU Bank", "RBLBNK" to "RBL", "IDBI" to "IDBI", "SCBANK" to "Standard Chartered", "AMEX" to "Amex",
  )

  /** SMS headers of banks, cards, wallets and UPI apps (start of the name after "VM-"). */
  private val KNOWN_SENDERS = CODES.map { it.first }.filter { it != "INDUS" } + listOf(
    "ICIOTP", "INDUSB", "INDUSL", "PYTM", "PHONPE", "PHNEPE", "PHONEPE", "GPAY", "GOOGPAY", "AMZPAY", "AMAZONPAY", "NPCI", "BHIM",
    "MOBIKW", "JUPITR", "SLICEI", "CREDIN", "JIOPBS", "EQUTAS", "DBSBNK", "HSBC", "CITIBK", "CITIBA", "BANDHN", "UCOBNK", "INDBNK",
    "KVBANK", "KVBLTD", "SIBSMS", "MAHABK", "PSBANK", "DCBANK", "AIRTELPAY", "SBYONO", "ATMSBI", "CBSSBI", "WHATSAPP",
  )

  /** False for an SMS from a sender that isn't a known bank / wallet / payment header. */
  fun isKnownSender(sender: String?): Boolean {
    val up = sender?.trim()?.uppercase().orEmpty()
    if (up.none { it.isLetter() }) return false
    val core = up.replace(Regex("^[A-Z]{2}-"), "").replace(Regex("-[A-Z]$"), "")
    return KNOWN_SENDERS.any { core.startsWith(it) }
  }

  fun fromSender(source: String, sender: String?): String {
    if (source == Sources.MANUAL) return "Cash"
    val s = sender?.trim().orEmpty()
    if (source == Sources.NOTIFICATION) return APPS[s] ?: s.substringAfterLast('.').ifEmpty { "App" }
    if (s.isEmpty()) return "Unknown"
    val up = s.uppercase()
    if (Regex("^\\+?[\\d\\s-]{10,}$").matches(up)) return "Unknown"
    val core = up.replace(Regex("^[A-Z]{2}-"), "").replace(Regex("-[A-Z]$"), "")
    for ((code, name) in CODES) if (core.contains(code)) return name
    return core.ifEmpty { "Unknown" }
  }
}
