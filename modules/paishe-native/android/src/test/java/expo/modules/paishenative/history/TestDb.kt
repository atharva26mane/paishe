package expo.modules.paishenative.history

import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement

/** [SqlDb] on sqlite-jdbc (in memory), so JVM tests run the real schema and the real SQL. */
class JdbcSqlDb : SqlDb {
  val conn: Connection = DriverManager.getConnection("jdbc:sqlite::memory:")
  private var depth = 0

  private fun prep(sql: String, args: Array<out Any?>): PreparedStatement {
    val st = conn.prepareStatement(sql)
    args.forEachIndexed { i, a ->
      when (a) {
        null -> st.setObject(i + 1, null)
        is Long -> st.setLong(i + 1, a)
        is Int -> st.setLong(i + 1, a.toLong())
        is Double -> st.setDouble(i + 1, a)
        is Boolean -> st.setLong(i + 1, if (a) 1 else 0)
        else -> st.setString(i + 1, a.toString())
      }
    }
    return st
  }

  override fun exec(sql: String, vararg args: Any?) {
    prep(sql, args).use { it.execute() }
  }

  override fun update(sql: String, vararg args: Any?): Int = prep(sql, args).use { it.executeUpdate() }

  override fun insert(sql: String, vararg args: Any?): Long {
    prep(sql, args).use { it.executeUpdate() }
    return conn.createStatement().use { s -> s.executeQuery("SELECT last_insert_rowid()").use { it.next(); it.getLong(1) } }
  }

  override fun query(sql: String, vararg args: Any?): List<Map<String, Any?>> = prep(sql, args).use { st ->
    st.executeQuery().use { rs ->
      val md = rs.metaData
      val out = ArrayList<Map<String, Any?>>()
      while (rs.next()) {
        val row = HashMap<String, Any?>()
        for (i in 1..md.columnCount) {
          row[md.getColumnLabel(i)] = when (val v = rs.getObject(i)) {
            is Int -> v.toLong()
            is Short -> v.toLong()
            is Float -> v.toDouble()
            else -> v
          }
        }
        out.add(row)
      }
      out
    }
  }

  override fun <T> tx(block: () -> T): T {
    if (depth > 0) {
      depth++
      try {
        return block()
      } finally {
        depth--
      }
    }
    conn.autoCommit = false
    depth = 1
    try {
      val r = block()
      conn.commit()
      return r
    } catch (t: Throwable) {
      conn.rollback()
      throw t
    } finally {
      depth = 0
      conn.autoCommit = true
    }
  }

  companion object {
    /** A fresh database at the current schema, or at [version] (1 = before this feature). */
    fun fresh(version: Int = Schema.VERSION): JdbcSqlDb {
      val db = JdbcSqlDb()
      Schema.migrate(db, 0, version)
      return db
    }
  }
}

/** A fake phone inbox in memory. */
class FakeInbox(val msgs: MutableList<SmsMsg>) : SmsSource {
  var reads = 0

  override fun count(): Long = msgs.size.toLong()

  override fun after(date: Long, id: Long, limit: Int): List<SmsMsg> {
    reads++
    return msgs.asSequence()
      .filter { it.date > date || (it.date == date && it.id > id) }
      .sortedWith(compareBy({ it.date }, { it.id }))
      .take(limit)
      .toList()
  }

  companion object {
    const val DAY = 24 * 3600_000L
    const val START = 1_735_689_600_000L // 1 Jan 2025

    private val SHOPS = listOf("SWIGGY", "Swiggy Ltd", "ZOMATO", "HungerBox", "RAPIDO", "DMART", "BIG BAZAAR", "Big Bazaar Retail")
    private val PEOPLE = listOf("RAHUL SHARMA", "PRIYA NAIR", "AMIT KUMAR")

    /**
     * 5,000 fake messages over about two years. Everything is made up: names, accounts, refs.
     * Mix: SBI / ICICI / Axis payments, credits, salary, reversals, OTPs, promos, future debits, failed,
     * money requests, personal chats, and one unknown money format.
     */
    fun build(n: Int = 5000, seed: Long = 42): FakeInbox {
      val r = java.util.Random(seed)
      val out = ArrayList<SmsMsg>(n)
      var ref = 600_000_000_000L
      var t = START
      var i = 0
      fun add(addr: String, body: String) {
        i++
        t += 60_000L + r.nextInt(4 * 3600) * 1000L
        out.add(SmsMsg(i.toLong(), addr, body, t))
      }
      while (out.size < n) {
        val amt = "${10 + r.nextInt(2000)}.${listOf("00", "50")[r.nextInt(2)]}"
        val shop = SHOPS[r.nextInt(SHOPS.size)]
        val person = PEOPLE[r.nextInt(PEOPLE.size)]
        ref++
        when (r.nextInt(20)) {
          0, 1, 2, 3 -> add("VM-SBIUPI", "Dear UPI user A/C X6337 debited by $amt on date 21Dec26 trf to $shop Refno $ref If not u? call-1800111109 for other services-18001234-SBI.")
          4, 5 -> add("AD-ICICIB", "ICICI Bank Acct XX497 debited for Rs $amt on 21-Dec-26; $shop credited. UPI:$ref. Call 18002662 for dispute. SMS BLOCK 497 to 9215676766.")
          6 -> add("VM-SBIUPI", "Dear UPI user A/C X6337 credited by $amt on date 20Dec26 trf from $person Refno $ref If not u? call-1800111109 for other services-18001234-SBI.")
          7 -> add("JD-AXISBK", "INR $amt debited A/c no. XX8899 20-12-26 14:22:11 UPI/P2M/$ref/RAPIDO Not you? SMS BLOCKUPI Cust ID to 919951860002 Axis Bank")
          8 -> add("VM-SBIUPI", "Dear UPI user A/C X6337 debited by $amt on date 19Dec26 trf to $person Refno $ref If not u? call-1800111109 for other services-18001234-SBI.")
          9 -> add("AD-SBIOTP", "${100000 + r.nextInt(899999)} is your OTP for SBI UPI registration. Do not share it with anyone -SBI")
          10 -> add("VM-ICICIT", "Your ICICI Bank Credit Card XX1234 limit has been increased to INR 1,00,000. Enjoy more shopping!")
          11 -> add("AD-ICICIB", "ICICI Bank Acct XX497 will be debited for Rs $amt on 25-Dec-26 towards JIOHOTSTAR. Call 18002662 for dispute.")
          12 -> add("AD-ICICIB", "Dear Customer, transaction of Rs $amt from Acct XX497 to $person on 20-Dec-26 has failed. UPI:$ref. -ICICI Bank")
          13 -> add("AD-ICICIB", "$person has requested money of Rs $amt from you via UPI. Pay in iMobile.")
          14 -> add("+919876543210", "Bro I paid Rs $amt for dinner, send me your half. debited from my account")
          15 -> add("9123456789", "Happy birthday! Party at 8, I received the cake for Rs 500.")
          16 -> add("VK-AIRTEL", "Recharge now and get 2GB extra data. Visit airtel.in")
          17 -> {
            // reversal: payment, then the money comes back with the same ref
            add("AD-ICICIB", "ICICI Bank Acct XX497 debited for Rs $amt on 21-Dec-26; $shop credited. UPI:$ref. Call 18002662 for dispute. SMS BLOCK 497 to 9215676766.")
            add("AD-ICICIB", "Dear Customer, Acct XX497 is credited with Rs $amt on 21-Dec-26 as reversal of transaction with UPI:$ref.-ICICI Bank.")
          }
          18 -> if (r.nextBoolean()) {
            add("VM-HDFCBK", "Refund of Rs.$amt from MYNTRA has been credited to your HDFC Bank Card XX5678 on 19-12-26.")
          } else add("VM-HDFCBK", "Update! INR 35,000.00 deposited in HDFC Bank A/c XX1234 on 01-DEC-26 for NEFT Cr-CITI0000001-ACME CORP-XXXX XXXX-CITIN52026120100001.Avl bal INR 52,340.20. Cheque deposits in A/C are subject to clearing")
          // a format the parser can't read: goes to Unrecognized
          else -> add("VM-XYZBNK", "XYZ Wallet XX88: INR $amt at $shop on 21Dec. Bal INR ${1000 + r.nextInt(5000)}.00")
        }
      }
      return FakeInbox(out.take(n).toMutableList())
    }
  }
}
