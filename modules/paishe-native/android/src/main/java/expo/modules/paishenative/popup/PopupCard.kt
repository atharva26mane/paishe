package expo.modules.paishenative.popup

import android.content.Context
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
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

private const val NOTE_TAG = "paishe-note"
private const val SPLIT_END_TAG = "paishe-split-end"

/** Share of the screen height the scrolling part may take, and the whole popup while the keyboard is up. */
private const val SCROLL_SHARE = 0.58
private const val TYPING_SHARE = 0.47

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
  private var typeOpen = false
  private var noteOpen = false
  private val counter: TextView
  private val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
  private val screenHeight = ctx.resources.displayMetrics.heightPixels
  private val scroll = MaxHeightScrollView(ctx, (screenHeight * SCROLL_SHARE).toInt())
  val view: View

  init {
    // Start from what is already saved, else from the parser's suggestion.
    categoryId = tx.categoryId ?: suggestedCategory(type)
    loadExistingSplits()

    val cardBox = LinearLayout(ctx).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(ctx.dp(14), ctx.dp(6), ctx.dp(14), ctx.dp(12))
      background = GradientDrawable().apply {
        setColor(pal.card)
        val r = ctx.dp(8).toFloat()
        cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r)
      }
      elevation = ctx.dp(8).toFloat()
    }
    val header = LinearLayout(ctx).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
    }
    counter = ctx.label("", pal, 12f, color = pal.sub)
    counter.lp(0, WRAP_CONTENT, 1f)
    header.addView(counter)
    val close = ctx.label("✕", pal, 18f, color = pal.text).apply {
      gravity = Gravity.CENTER
      minWidth = ctx.dp(44)
      minHeight = ctx.dp(40)
      contentDescription = "Close"
      showPress()
      setOnClickListener { controller.later() }
    }
    header.addView(close)
    cardBox.addView(header)

    scroll.addView(body)
    scroll.lp(MATCH_PARENT, WRAP_CONTENT)
    cardBox.addView(scroll)

    val buttons = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
    val later = ctx.button("Later", pal, primary = false) { controller.later() }
    later.lp(0, WRAP_CONTENT, 1f)
    val save = ctx.button("Save", pal, primary = true) { save() }
    save.lp(0, WRAP_CONTENT, 2f).also { it.leftMargin = ctx.dp(8) }
    buttons.addView(later)
    buttons.addView(save)
    buttons.lp(MATCH_PARENT, WRAP_CONTENT, top = ctx.dp(6))
    cardBox.addView(errorView)
    cardBox.addView(buttons)

    view = LinearLayout(ctx).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(ctx.dp(10), ctx.dp(4), ctx.dp(10), ctx.dp(4))
      addView(TornEdge(ctx, pal.card).apply { elevation = ctx.dp(8).toFloat() }, LinearLayout.LayoutParams(MATCH_PARENT, ctx.dp(7)))
      addView(cardBox)
    }
    rebuild()
  }

  fun setCounter(pos: Int, total: Int) {
    val time = SimpleDateFormat("d MMM, h:mm a", Locale.ENGLISH).format(Date(tx.occurredAt))
    val parts = mutableListOf<String>()
    if (total > 1) parts.add("Payment $pos of $total")
    parts.add(if (tx.source == "NOTIFICATION") "UPI app" else tx.source)
    parts.add(time)
    counter.text = parts.joinToString(" · ")
  }

  /**
   * While the keyboard is up, shrink the scrolling part so the whole popup, Save and Later included,
   * stays above the keyboard. The overlay window is never resized by Android, so we do it here.
   */
  fun setTyping(on: Boolean) {
    val chrome = view.height - scroll.height // header, buttons and edges: they keep their size
    scroll.maxHeightPx = if (on) {
      ((screenHeight * TYPING_SHARE).toInt() - chrome).coerceAtLeast(ctx.dp(120))
    } else {
      (screenHeight * SCROLL_SHARE).toInt()
    }
  }

  /** Scroll so this view can be seen. */
  fun reveal(v: View) {
    if (v.isAttachedToWindow) v.requestRectangleOnScreen(Rect(0, 0, v.width, v.height), false)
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

  private fun typeColour(): Int = when (type) {
    TxType.DEBIT -> pal.debit
    TxType.CREDIT -> pal.credit
    TxType.REFUND -> pal.refund
  }

  private fun typeName(t: TxType) = when (t) {
    TxType.DEBIT -> "Debit"
    TxType.CREDIT -> "Credit"
    TxType.REFUND -> "Refund"
  }

  /** "Paid to QuickCab · A/c 4821" with the name in bold. */
  private fun whoLine(): CharSequence {
    val who = tx.merchant?.trim()?.ifEmpty { null }
    val out = SpannableStringBuilder()
    out.append(
      when (type) {
        TxType.DEBIT -> if (who == null) "Paid" else "Paid to "
        TxType.CREDIT -> if (who == null) "Money in" else "Received from "
        TxType.REFUND -> if (who == null) "Refund" else "Refund from "
      },
    )
    if (who != null) {
      val from = out.length
      out.append(who)
      out.setSpan(StyleSpan(Typeface.BOLD), from, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    tx.accountLast4?.let { out.append(" · A/c $it") }
    return out
  }

  private fun setType(t: TxType) {
    typeOpen = false
    if (type != t) {
      val wasDebit = type == TxType.DEBIT
      type = t
      if (wasDebit != (t == TxType.DEBIT)) {
        categoryId = suggestedCategory(t)
        settleFriend = null
      }
      if (t == TxType.REFUND && categoryId == null) categoryId = repo.categoryByRole("SOURCE", Roles.REFUND)?.id
    }
    rebuild()
  }

  /** Category / source squares, three to a row, with ruled lines between them. */
  private fun grid(cats: List<Cat>, missing: Boolean): View {
    val line = ctx.dp(1)
    val box = LinearLayout(ctx).apply {
      orientation = LinearLayout.VERTICAL
      setBackgroundColor(if (missing) pal.danger else pal.border)
      setPadding(line, line, 0, 0)
    }
    for (row in cats.chunked(3)) {
      val r = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
      for (i in 0 until 3) {
        val c = row.getOrNull(i)
        val cell: View = if (c == null) {
          View(ctx).apply { setBackgroundColor(pal.card) }
        } else {
          ctx.cell(c.name, pal, c.id == categoryId) {
            categoryId = if (categoryId == c.id) null else c.id
            settleFriend = null
            errorText = null
            rebuild()
          }
        }
        val lp = LinearLayout.LayoutParams(0, MATCH_PARENT, 1f)
        lp.rightMargin = line
        lp.bottomMargin = line
        r.addView(cell, lp)
      }
      box.addView(r, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    return box
  }

  private fun rebuild() {
    // a tap on a choice while typing ends the typing: the box it was in is about to be replaced
    if (controller.focusable && body.findFocus() != null) controller.setFocusable(false)
    body.removeAllViews()

    // Amount (editable) and type (in case the parser got it wrong)
    val amountRow = LinearLayout(ctx).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
    }
    amountRow.addView(ctx.label("₹", pal, 30f, color = typeColour()).apply { typeface = Fonts.mono(ctx) })
    val amountField = ctx.field("0", pal, number = true).apply {
      typeface = Fonts.mono(ctx)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 32f)
      setTextColor(typeColour())
      background = null
      setPadding(ctx.dp(2), 0, ctx.dp(2), 0)
      minWidth = ctx.dp(44)
      contentDescription = "Amount"
    }
    amountField.setText(amountText)
    watch(amountField) {
      amountText = it
      if (currentAmount() != null) rebalanceSplits(updateFields = true)
    }
    amountRow.addView(amountField, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    amountRow.addView(ctx.label("✎", pal, 18f, color = pal.sub).apply {
      gravity = Gravity.CENTER
      minWidth = ctx.dp(40)
      minHeight = ctx.dp(44)
      contentDescription = "Edit amount"
      showPress()
      setOnClickListener {
        amountField.setSelection(amountField.text.length)
        controller.focusField(amountField)
      }
    })
    amountRow.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
    amountRow.addView(ctx.label("${typeName(type)} ▾", pal, 13f, bold = true).apply {
      gravity = Gravity.CENTER
      minHeight = ctx.dp(40)
      setPadding(ctx.dp(12), ctx.dp(6), ctx.dp(12), ctx.dp(6))
      background = rounded(pal.card, ctx.dp(4).toFloat(), pal.border, ctx.dp(1))
      showPress()
      setOnClickListener { typeOpen = !typeOpen; rebuild() }
    })
    amountRow.lp(MATCH_PARENT, WRAP_CONTENT)
    body.addView(amountRow)

    if (typeOpen) {
      val typeRow = FlowLayout(ctx)
      for (t in listOf(TxType.DEBIT, TxType.CREDIT, TxType.REFUND)) {
        typeRow.addView(ctx.chip(typeName(t), pal, type == t) { setType(t) })
      }
      typeRow.setPadding(0, ctx.dp(4), 0, ctx.dp(4))
      body.addView(typeRow)
    }

    body.addView(ctx.label(whoLine(), pal, 14f))

    if (tx.suggestedRole == Roles.SELF_TRANSFER) {
      body.addView(ctx.label("Looks like your own account. Self transfer?", pal, 13f, color = pal.accent).apply { setPadding(0, ctx.dp(4), 0, 0) })
    }

    val isDebit = type == TxType.DEBIT
    val missing = missingFields()

    // Need / Want first (short, always visible without scrolling)
    if (isDebit && selectedCat()?.skipTotals != true) {
      val red = showMissing && "needwant" in missing
      val nw = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
      for ((value, name) in listOf("NEED" to "Need", "WANT" to "Want")) {
        val b = ctx.stamp(name, pal, needWant == value, red) {
          needWant = if (needWant == value) null else value
          errorText = null
          rebuild()
        }
        b.lp(0, WRAP_CONTENT, 1f).also { if (value == "WANT") it.leftMargin = ctx.dp(8) }
        nw.addView(b)
      }
      nw.lp(MATCH_PARENT, WRAP_CONTENT, top = ctx.dp(8))
      body.addView(nw)
    }

    // Category / source grid
    val red = showMissing && "category" in missing
    body.addView(ctx.label(if (isDebit) "Category" else "Source", pal, 12f, color = if (red) pal.danger else pal.sub).apply { setPadding(0, ctx.dp(8), 0, ctx.dp(4)) })
    body.addView(grid(labelsFor(type), red).apply { lp(MATCH_PARENT, WRAP_CONTENT) })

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

    // Links: split (debits) and note
    val showNote = noteOpen || note.isNotEmpty()
    val links = LinearLayout(ctx).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
    }
    if (isDebit) {
      links.addView(ctx.link(if (splitOn) "Split: ON" else "Split with friends", pal) {
        splitOn = !splitOn
        if (splitOn && splits.isEmpty()) splits.add(SplitRow("", "", false))
        rebalanceSplits(updateFields = false)
        errorText = null
        rebuild()
        // the friend boxes open below the fold: bring them into view
        if (splitOn) body.postDelayed({ body.findViewWithTag<View>(SPLIT_END_TAG)?.let { reveal(it) } }, 60)
      })
    }
    links.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
    if (!showNote) {
      links.addView(ctx.link("Add note", pal) {
        noteOpen = true
        rebuild()
        body.post { (body.findViewWithTag<View>(NOTE_TAG))?.let { controller.focusField(it) } }
      })
    }
    links.lp(MATCH_PARENT, WRAP_CONTENT, top = ctx.dp(2))
    body.addView(links)
    if (isDebit && splitOn) buildSplits()

    if (showNote) {
      val noteField = ctx.field("Note (optional)", pal, number = false)
      noteField.tag = NOTE_TAG
      noteField.setText(note)
      noteField.lp(MATCH_PARENT, WRAP_CONTENT, top = ctx.dp(8))
      watch(noteField) { note = it }
      body.addView(noteField)
    }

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
        gravity = Gravity.CENTER
        minWidth = ctx.dp(44)
        minHeight = ctx.dp(44)
        contentDescription = "Remove friend"
        showPress()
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
    actions.tag = SPLIT_END_TAG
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
    // Ask for the keyboard when the finger lifts. Doing it on touch-down moved the popup to the top
    // while the finger was still on the box, so the tap was lost (and so was a scroll that began there).
    e.setOnTouchListener { v, ev ->
      if (ev.actionMasked == MotionEvent.ACTION_UP) controller.focusField(v)
      false
    }
    e.imeOptions = EditorInfo.IME_ACTION_DONE
    e.setOnEditorActionListener { _, action, _ ->
      if (action == EditorInfo.IME_ACTION_DONE) controller.setFocusable(false)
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
