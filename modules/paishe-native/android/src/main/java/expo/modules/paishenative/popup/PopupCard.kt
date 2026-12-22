package expo.modules.paishenative.popup

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import expo.modules.paishenative.core.Answer
import expo.modules.paishenative.core.Cat
import expo.modules.paishenative.core.DataBus
import expo.modules.paishenative.core.Notifier
import expo.modules.paishenative.core.Pipeline
import expo.modules.paishenative.core.Repo
import expo.modules.paishenative.core.Split
import expo.modules.paishenative.core.TxRow
import expo.modules.paishenative.logic.Money
import expo.modules.paishenative.logic.Roles
import expo.modules.paishenative.logic.TxType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One payment card inside the overlay. Holds the answer state; rebuilds its body when a chip is tapped. */
class PopupCard(
  private val ctx: Context,
  private val repo: Repo,
  val txId: Long,
  private val controller: PopupController,
) {
  private val pal = Pal.forTheme(ctx, repo.theme())
  private val tx: TxRow = repo.getTx(txId)!!
  private val categories = repo.categories("CATEGORY")
  private val sources = repo.categories("SOURCE")
  private val theyOwe = repo.openDues("THEY_OWE")
  private val iOwe = repo.openDues("I_OWE")
  private val recentFriends = repo.recentFriendNames()

  // ----- answer state -----
  private var type: TxType = tx.type
  private var amountText: String = Money.format(tx.amountPaise, symbol = false).replace(",", "")
  private var categoryId: Long? = null
  private var needWant: String? = tx.needWant
  private var note: String = tx.note ?: ""
  private var splitOn = false
  private val splits = mutableListOf<SplitRow>()
  private var settleFriend: String? = null
  private var errorText: String? = null

  private class SplitRow(var name: String, var amount: String, var manual: Boolean)

  private val errorView = ctx.label("", pal, 15f, bold = true, color = pal.danger).apply {
    setPadding(0, ctx.dp(8), 0, 0)
    visibility = View.GONE
  }
  private var showMissing = false
  private val counter: TextView
  private val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
  private val title: TextView
  val view: View

  init {
    // Start from what is already saved, else from the parser's suggestion.
    categoryId = tx.categoryId ?: suggestedCategory(type)
    loadExistingSplits()

    val cardBox = LinearLayout(ctx).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(ctx.dp(14), ctx.dp(10), ctx.dp(14), ctx.dp(12))
      background = rounded(pal.card, ctx.dp(14).toFloat(), pal.border, ctx.dp(1))
      elevation = ctx.dp(8).toFloat()
    }
    val header = LinearLayout(ctx).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
    }
    title = ctx.label("", pal, 18f, bold = true)
    title.lp(0, WRAP_CONTENT, 1f)
    header.addView(title)
    val close = ctx.label("✕", pal, 20f, color = pal.sub).apply {
      setPadding(ctx.dp(12), ctx.dp(4), ctx.dp(4), ctx.dp(4))
      contentDescription = "Close"
      setOnClickListener { controller.later() }
    }
    header.addView(close)
    cardBox.addView(header)

    counter = ctx.label("", pal, 13f, color = pal.sub)
    cardBox.addView(counter)

    val scroll = MaxHeightScrollView(ctx, (ctx.resources.displayMetrics.heightPixels * 0.5).toInt())
    scroll.addView(body)
    scroll.lp(MATCH_PARENT, WRAP_CONTENT, top = ctx.dp(6))
    cardBox.addView(scroll)

    val buttons = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
    val later = ctx.button("Later", pal, primary = false) { controller.later() }
    later.lp(0, WRAP_CONTENT, 1f)
    val save = ctx.button("Save", pal, primary = true) { save() }
    save.lp(0, WRAP_CONTENT, 1f).also { it.leftMargin = ctx.dp(10) }
    buttons.addView(later)
    buttons.addView(save)
    buttons.lp(MATCH_PARENT, WRAP_CONTENT, top = ctx.dp(8))
    cardBox.addView(errorView)
    cardBox.addView(buttons)

    view = LinearLayout(ctx).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(ctx.dp(10), ctx.dp(4), ctx.dp(10), ctx.dp(4))
      addView(cardBox)
    }
    rebuild()
  }

  fun setCounter(pos: Int, total: Int) {
    val time = SimpleDateFormat("d MMM, h:mm a", Locale.ENGLISH).format(Date(tx.occurredAt))
    val parts = mutableListOf<String>()
    if (total > 1) parts.add("$pos of $total")
    tx.accountLast4?.let { parts.add("A/c $it") }
    parts.add(time)
    parts.add(if (tx.source == "NOTIFICATION") "UPI app" else tx.source)
    counter.text = parts.joinToString(" · ")
  }

  private fun suggestedCategory(t: TxType): Long? {
    val kind = if (t == TxType.DEBIT) "CATEGORY" else "SOURCE"
    val role = tx.suggestedRole ?: return if (t == TxType.REFUND) repo.categoryByRole("SOURCE", Roles.REFUND)?.id else null
    return repo.categoryByRole(kind, role)?.id
      ?: if (t == TxType.REFUND) repo.categoryByRole("SOURCE", Roles.REFUND)?.id else null
  }

  private fun loadExistingSplits() {
    repo.db.rawQuery("SELECT friend, amount_paise FROM owed WHERE origin_tx_id=? AND direction='THEY_OWE'", arrayOf(txId.toString())).use { c ->
      while (c.moveToNext()) splits.add(SplitRow(c.getString(0), Money.format(c.getLong(1), symbol = false).replace(",", ""), true))
    }
    splitOn = splits.isNotEmpty()
  }

  private fun currentAmount(): Long? = Money.parseInput(amountText)

  private fun labelsFor(t: TxType): List<Cat> = if (t == TxType.DEBIT) categories else sources

  private fun selectedCat(): Cat? = labelsFor(type).firstOrNull { it.id == categoryId }

  private fun rebuild() {
    val amt = currentAmount() ?: tx.amountPaise
    title.text = Money.headline(type, amt, tx.merchant)
    title.setTextColor(
      when (type) {
        TxType.DEBIT -> pal.debit
        TxType.CREDIT -> pal.credit
        TxType.REFUND -> pal.refund
      },
    )
    body.removeAllViews()

    // Type (editable in case the parser got it wrong)
    body.addView(ctx.label("Type", pal, 13f, color = pal.sub))
    val typeRow = FlowLayout(ctx)
    for ((t, name) in listOf(TxType.DEBIT to "Debit", TxType.CREDIT to "Credit", TxType.REFUND to "Refund")) {
      typeRow.addView(
        ctx.chip(name, pal, type == t) {
          if (type != t) {
            val wasDebit = type == TxType.DEBIT
            type = t
            if (wasDebit != (t == TxType.DEBIT)) {
              categoryId = suggestedCategory(t)
              settleFriend = null
            }
            if (t == TxType.REFUND && categoryId == null) categoryId = repo.categoryByRole("SOURCE", Roles.REFUND)?.id
            rebuild()
          }
        },
      )
    }
    body.addView(typeRow)

    // Amount (editable)
    val amountRow = LinearLayout(ctx).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
    }
    amountRow.addView(ctx.label("Amount ₹", pal, 15f))
    val amountField = ctx.field("0", pal, number = true)
    amountField.setText(amountText)
    amountField.lp(0, WRAP_CONTENT, 1f).also { it.leftMargin = ctx.dp(8) }
    watch(amountField) {
      amountText = it
      val a = currentAmount()
      if (a != null) {
        title.text = Money.headline(type, a, tx.merchant)
        rebalanceSplits(updateFields = true)
      }
    }
    amountRow.addView(amountField)
    amountRow.lp(MATCH_PARENT, WRAP_CONTENT, top = ctx.dp(8))
    body.addView(amountRow)

    if (tx.suggestedRole == Roles.SELF_TRANSFER) {
      body.addView(ctx.label("Looks like your own account. Self transfer?", pal, 13f, color = pal.accent).apply { setPadding(0, ctx.dp(6), 0, 0) })
    }

    val isDebit = type == TxType.DEBIT
    val missing = missingFields()

    // Need / Want first (short, always visible without scrolling)
    if (isDebit && selectedCat()?.skipTotals != true) {
      body.addView(ctx.label("Need or want?", pal, 13f, color = if (showMissing && "needwant" in missing) pal.danger else pal.sub).apply { setPadding(0, ctx.dp(10), 0, ctx.dp(4)) })
      val nw = FlowLayout(ctx)
      nw.addView(ctx.chip("Need", pal, needWant == "NEED") { needWant = if (needWant == "NEED") null else "NEED"; errorText = null; rebuild() })
      nw.addView(ctx.chip("Want", pal, needWant == "WANT") { needWant = if (needWant == "WANT") null else "WANT"; errorText = null; rebuild() })
      body.addView(nw)
    }

    // Category / source chips
    body.addView(ctx.label(if (isDebit) "Category" else "Source", pal, 13f, color = if (showMissing && "category" in missing) pal.danger else pal.sub).apply { setPadding(0, ctx.dp(10), 0, ctx.dp(4)) })
    val chips = FlowLayout(ctx)
    for (c in labelsFor(type)) {
      chips.addView(
        ctx.chip(c.name, pal, c.id == categoryId) {
          categoryId = if (categoryId == c.id) null else c.id
          settleFriend = null
          errorText = null
          rebuild()
        },
      )
    }
    body.addView(chips)

    val cat = selectedCat()
    if (isDebit) {

      if (cat?.role == Roles.SENT_TO_FRIEND && iOwe.isNotEmpty()) {
        body.addView(ctx.label("Paying back a friend you owe?", pal, 13f, color = pal.sub).apply { setPadding(0, ctx.dp(10), 0, ctx.dp(4)) })
        val f = FlowLayout(ctx)
        for (d in iOwe) {
          f.addView(ctx.chip("${d.friend} (${Money.format(d.duePaise)})", pal, settleFriend.equals(d.friend, true)) {
            settleFriend = if (settleFriend.equals(d.friend, true)) null else d.friend
            rebuild()
          })
        }
        body.addView(f)
      }

      // Split
      val splitChip = FlowLayout(ctx)
      splitChip.addView(
        ctx.chip(if (splitOn) "Split: ON" else "Split with friends", pal, splitOn) {
          splitOn = !splitOn
          if (splitOn && splits.isEmpty()) splits.add(SplitRow("", "", false))
          rebalanceSplits(updateFields = false)
          errorText = null
          rebuild()
        },
      )
      splitChip.setPadding(0, ctx.dp(10), 0, 0)
      body.addView(splitChip)
      if (splitOn) buildSplits()
    } else if (cat?.role == Roles.FRIEND_PAID_BACK) {
      body.addView(ctx.label(if (theyOwe.isEmpty()) "Nobody owes you right now." else "Who paid you back?", pal, 13f, color = pal.sub).apply { setPadding(0, ctx.dp(10), 0, ctx.dp(4)) })
      val f = FlowLayout(ctx)
      for (d in theyOwe) {
        f.addView(ctx.chip("${d.friend} (${Money.format(d.duePaise)})", pal, settleFriend.equals(d.friend, true)) {
          settleFriend = if (settleFriend.equals(d.friend, true)) null else d.friend
          rebuild()
        })
      }
      body.addView(f)
    }

    // Note
    val noteField = ctx.field("Note (optional)", pal, number = false)
    noteField.setText(note)
    noteField.lp(MATCH_PARENT, WRAP_CONTENT, top = ctx.dp(10))
    watch(noteField) { note = it }
    body.addView(noteField)

    errorView.text = errorText ?: ""
    errorView.visibility = if (errorText == null) View.GONE else View.VISIBLE
  }

  private fun buildSplits() {
    val total = currentAmount() ?: tx.amountPaise
    body.addView(ctx.label("Each friend owes you (you: ${Money.format(myShare(total))})", pal, 13f, color = pal.sub).apply { setPadding(0, ctx.dp(8), 0, ctx.dp(4)) })
    splits.forEachIndexed { i, row ->
      val line = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
      }
      val name = ctx.field("Friend name", pal, number = false)
      name.setText(row.name)
      name.lp(0, WRAP_CONTENT, 1.4f)
      watch(name) { row.name = it }
      val amt = ctx.field("₹", pal, number = true)
      amt.setText(row.amount)
      amt.lp(0, WRAP_CONTENT, 1f).also { it.leftMargin = ctx.dp(6) }
      watch(amt) {
        if (it != row.amount) {
          row.amount = it
          row.manual = true
        }
      }
      val remove = ctx.label("✕", pal, 18f, color = pal.sub).apply {
        setPadding(ctx.dp(10), ctx.dp(6), ctx.dp(4), ctx.dp(6))
        setOnClickListener {
          splits.removeAt(i)
          if (splits.isEmpty()) splitOn = false
          rebalanceSplits(updateFields = false)
          rebuild()
        }
      }
      line.addView(name)
      line.addView(amt)
      line.addView(remove)
      line.lp(MATCH_PARENT, WRAP_CONTENT, top = ctx.dp(4))
      body.addView(line)
    }
    val actions = FlowLayout(ctx)
    actions.setPadding(0, ctx.dp(6), 0, 0)
    actions.addView(ctx.chip("+ Add friend", pal, false) {
      splits.add(SplitRow("", "", false))
      rebalanceSplits(updateFields = false)
      rebuild()
    })
    val used = splits.map { it.name.lowercase() }.toSet()
    for (f in recentFriends.filter { it.lowercase() !in used }.take(8)) {
      actions.addView(ctx.chip(f, pal, false) {
        val empty = splits.firstOrNull { it.name.isBlank() }
        if (empty != null) empty.name = f else splits.add(SplitRow(f, "", false))
        rebalanceSplits(updateFields = false)
        rebuild()
      })
    }
    body.addView(actions)
  }

  private fun myShare(total: Long): Long {
    val others = splits.sumOf { Money.parseInput(it.amount) ?: 0L }
    return (total - others).coerceAtLeast(0)
  }

  /** Equal split by default (you + each friend), friend amounts you typed yourself are kept. */
  private fun rebalanceSplits(updateFields: Boolean) {
    val total = currentAmount() ?: return
    if (!splitOn || splits.isEmpty()) return
    val manualSum = splits.filter { it.manual }.sumOf { Money.parseInput(it.amount) ?: 0L }
    val auto = splits.filter { !it.manual }
    if (auto.isEmpty()) return
    val people = auto.size + 1 // + me
    val each = ((total - manualSum).coerceAtLeast(0)) / people
    for (r in auto) r.amount = Money.format(each, symbol = false).replace(",", "")
    if (updateFields) rebuildLater()
  }

  private var rebuildPosted = false
  private fun rebuildLater() {
    // Don't rebuild while typing in the amount field (would drop focus); refresh split text only.
    if (rebuildPosted) return
    rebuildPosted = true
    body.post {
      rebuildPosted = false
      if (splitOn) {
        val focused = body.findFocus()
        if (focused == null) rebuild()
      }
    }
  }

  private fun watch(e: EditText, onChange: (String) -> Unit) {
    e.addTextChangedListener(object : TextWatcher {
      override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
      override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
      override fun afterTextChanged(s: Editable?) = onChange(s?.toString() ?: "")
    })
    e.setOnTouchListener { v, ev ->
      if (ev.actionMasked == MotionEvent.ACTION_DOWN && !controller.focusable) controller.focusField(v)
      false
    }
  }

  /** What still stops Save: "category" and/or "needwant". */
  private fun missingFields(): Set<String> {
    val out = mutableSetOf<String>()
    val cat = selectedCat()
    if (cat == null) out.add("category")
    if (type == TxType.DEBIT && cat?.skipTotals != true && needWant == null) out.add("needwant")
    return out
  }

  private fun fail(msg: String) {
    errorText = msg
    showMissing = true
    android.util.Log.i("PaishePopup", "save blocked for #$txId: $msg")
    controller.setFocusable(false)
    rebuild()
  }

  private fun save() {
    val amount = currentAmount() ?: return fail("Enter a valid amount")
    val missing = missingFields()
    if ("category" in missing && "needwant" in missing) return fail("Pick Need or Want, and a category")
    if ("category" in missing) return fail(if (type == TxType.DEBIT) "Pick a category" else "Pick a source")
    if ("needwant" in missing) return fail("Pick Need or Want")
    val cat = selectedCat()!!
    val splitList = mutableListOf<Split>()
    if (type == TxType.DEBIT && splitOn) {
      for (r in splits) {
        if (r.name.isBlank() && r.amount.isBlank()) continue
        if (r.name.isBlank()) return fail("Type the friend's name")
        val a = Money.parseInput(r.amount) ?: return fail("Enter what ${r.name} owes you")
        splitList.add(Split(r.name.trim(), a))
      }
      if (splitList.sumOf { it.amountPaise } > amount) return fail("Friends owe more than the payment")
    }
    val answer = Answer(
      type = type,
      amountPaise = amount,
      categoryId = cat.id,
      needWant = if (type == TxType.DEBIT) needWant else null,
      note = note.trim().ifEmpty { null },
      splits = splitList,
      settleFriend = settleFriend,
    )
    val app = ctx.applicationContext
    controller.setFocusable(false)
    controller.done(txId)
    Pipeline.executor.execute {
      try {
        repo.saveAnswer(txId, answer, System.currentTimeMillis())
        android.util.Log.i("PaishePopup", "saved #$txId as ${repo.getTx(txId)?.status}")
        Notifier.cancelPayment(app, txId)
        DataBus.changed("saved")
      } catch (t: Throwable) {
        android.util.Log.e("PaishePopup", "save failed", t)
      }
    }
  }
}
