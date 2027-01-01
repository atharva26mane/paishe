package expo.modules.paishenative.popup

import android.content.Context
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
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
import expo.modules.paishenative.ledger.Answer
import expo.modules.paishenative.core.Cat
import expo.modules.paishenative.core.Notifier
import expo.modules.paishenative.core.Pipeline
import expo.modules.paishenative.core.Question
import expo.modules.paishenative.core.Repo
import expo.modules.paishenative.core.TxRow
import expo.modules.paishenative.ledger.Decided
import expo.modules.paishenative.ledger.Split
import expo.modules.paishenative.logic.Banks
import expo.modules.paishenative.logic.Money
import expo.modules.paishenative.logic.Roles
import expo.modules.paishenative.logic.Sources
import expo.modules.paishenative.logic.TxType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val NOTE_TAG = "paishe-note"
private const val SPLIT_END_TAG = "paishe-split-end"

/** Share of the screen height the scrolling part may take, and the whole popup while the keyboard is up. */
private const val SCROLL_SHARE = 0.58
private const val TYPING_SHARE = 0.47

/**
 * One payment card inside the overlay. Holds the answer state; rebuilds its body when a chip is tapped.
 *
 * [base] is the payment as it was read. Save checks it is still like that, so an open popup can never
 * overwrite something changed meanwhile; [refresh] brings changes in without touching what he entered.
 */
class PopupCard(
  private val ctx: Context,
  private val repo: Repo,
  val txId: Long,
  private val controller: PopupController,
) {
  private val pal = Pal.forTheme(ctx, repo.theme())

  private data class Saved(val tx: TxRow, val splits: List<Pair<String, Long>>)

  /** [TxRow.held] is worked out from other payments, so it is not part of what he edits. */
  private fun read(): Saved? = repo.getTx(txId)?.let { Saved(it.copy(held = false), repo.splitsOf(txId)) }

  private var base: Saved = read()!!
  private val tx: TxRow get() = base.tx
  private var categories = repo.categories("CATEGORY")
  private var sources = repo.categories("SOURCE")
  private val theyOwe = repo.openDues("THEY_OWE")
  private val iOwe = repo.openDues("I_OWE")
  private val recentFriends = repo.recentFriendNames()

  // ----- answer state -----
  private var type: TxType = tx.type
  private var amountText: String = plain(tx.amountPaise)
  private var categoryId: Long? = null
  private var needWant: String? = tx.needWant
  private var note: String = tx.note ?: ""
  private var splitOn = false
  private val splits = mutableListOf<SplitRow>()
  private var settleFriend: String? = null
  private var errorText: String? = null

  private class SplitRow(var name: String, var amount: String, var manual: Boolean)

  private fun plain(paise: Long) = Money.format(paise, symbol = false).replace(",", "")

  private val errorView = ctx.label("", pal, 15f, bold = true, color = pal.danger).apply {
    setPadding(0, ctx.dp(8), 0, 0)
    visibility = View.GONE
  }
  private var showMissing = false
  private var typeOpen = false
  private var noteOpen = false
  private val counter: TextView
  private val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
  private val questionBox = LinearLayout(ctx).apply {
    orientation = LinearLayout.VERTICAL
    visibility = View.GONE
  }
  private val screenHeight get() = ctx.resources.displayMetrics.heightPixels // changes when the phone is turned
  private val scroll = MaxHeightScrollView(ctx, (screenHeight * SCROLL_SHARE).toInt())
  private lateinit var saveButton: TextView
  var saving = false
    private set
  private var typing = false
  private var who: TextView? = null
  private var shareLabel: TextView? = null
  private val splitFields = mutableListOf<Pair<SplitRow, EditText>>()
  private var position = 1 to 1
  /** The boxes show something older than what stands here (they are not rebuilt while he types). */
  private var outdated = false

  // ----- "Same payment?" (above [init], which fills it in) -----
  private var asked: Asked? = null
  private var picked: Long? = null
  private var deciding = false
  private var questionError: String? = null
  private var askedAt = 0L

  val view: View

  init {
    // Start from what is already saved, else from the parser's suggestion.
    categoryId = startCategory(tx)
    loadSplits()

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

    val content = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    content.addView(questionBox)
    content.addView(body)
    scroll.addView(content)
    // with a weight, the scrolling part is the one that gives way when the screen is too low (phone on its side)
    scroll.lp(MATCH_PARENT, WRAP_CONTENT, 1f)
    cardBox.addView(scroll)

    val buttons = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
    val later = ctx.button("Later", pal, primary = false) { controller.later() }
    later.lp(0, WRAP_CONTENT, 1f)
    val save = ctx.button("Save", pal, primary = true) { save() }
    saveButton = save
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
    loadQuestion()
  }

  fun setCounter(pos: Int, total: Int) {
    position = pos to total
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
    typing = on
    val chrome = view.height - scroll.height // header, buttons and edges: they keep their size
    val least = if (screenHeight < ctx.dp(480)) 72 else 120
    scroll.maxHeightPx = if (on) {
      ((screenHeight * TYPING_SHARE).toInt() - chrome).coerceAtLeast(ctx.dp(least))
    } else {
      (screenHeight * SCROLL_SHARE).toInt()
    }
    buildQuestion()
    if (!on && outdated) rebuild()
  }

  /** The phone was turned. */
  fun screenChanged() = setTyping(typing)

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

  private fun startCategory(t: TxRow): Long? = t.categoryId ?: suggestedCategory(t.type)

  private fun loadSplits() {
    splits.clear()
    for ((friend, paise) in base.splits) splits.add(SplitRow(friend, plain(paise), true))
    splitOn = splits.isNotEmpty()
  }

  private fun enteredSplits(): List<Pair<String, Long?>> =
    if (!splitOn) emptyList() else splits.filter { it.name.isNotBlank() || it.amount.isNotBlank() }.map { it.name.trim() to Money.parseInput(it.amount) }

  private fun splitsTouched() = enteredSplits() != base.splits

  /** He entered something that is not saved yet. */
  fun hasInput(): Boolean =
    saving || type != tx.type || currentAmount() != tx.amountPaise || categoryId != startCategory(tx) || needWant != tx.needWant ||
      note.trim() != (tx.note ?: "") || splitsTouched() || settleFriend != null

  /**
   * The payment changed while this card is open. What he entered stays; fields he left alone follow the
   * payment. Only a later edit of the same field in the app wins over what stands here.
   */
  fun refresh() {
    if (saving) return // the save compares with what is stored, and refreshes if it has to
    val now = read() ?: return
    if (now != base) {
      val old = base
      val edited = now.tx.updatedAt != old.tx.updatedAt // joins only fill empty fields and don't count as an edit
      fun <T> follow(mine: T, was: T, new: T): T = if (new != was && (edited || mine == was)) new else mine
      val splitsFollow = now.splits != old.splits && (edited || !splitsTouched())
      type = follow(type, old.tx.type, now.tx.type)
      val amount = follow(amountText, plain(old.tx.amountPaise), plain(now.tx.amountPaise))
      val text = follow(note, old.tx.note ?: "", now.tx.note ?: "")
      val boxes = amount != amountText || text != note || splitsFollow // a box he can type in shows something else now
      amountText = amount
      note = text
      needWant = follow(needWant, old.tx.needWant, now.tx.needWant)
      val category = follow(categoryId, startCategory(old.tx), startCategory(now.tx))
      base = now
      categoryId = category
      if (splitsFollow) loadSplits() else rebalanceSplits()
      setCounter(position.first, position.second)
      // never take away the box he is typing in, unless its own content changed
      if (typing && !boxes) {
        who?.text = whoLine()
        outdated = true
      } else {
        rebuild()
      }
    }
    loadQuestion()
  }

  /** This card takes over from one whose payment was joined into this one. */
  fun takeInputFrom(o: PopupCard) {
    if (!o.hasInput()) return
    if (o.type != o.tx.type) type = o.type
    if (o.currentAmount() != o.tx.amountPaise) amountText = o.amountText
    if (o.categoryId != o.startCategory(o.tx)) categoryId = o.categoryId
    if (o.needWant != o.tx.needWant) needWant = o.needWant
    if (o.note.trim() != (o.tx.note ?: "")) note = o.note
    if (o.splitsTouched()) {
      splits.clear()
      splits.addAll(o.splits)
      splitOn = o.splitOn
    }
    settleFriend = o.settleFriend
    rebuild()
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
    outdated = false
    body.removeAllViews()
    splitFields.clear()
    shareLabel = null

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
      rebalanceSplits()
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

    who = ctx.label(whoLine(), pal, 14f).also { body.addView(it) }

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
        rebalanceSplits()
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
    shareLabel = ctx.label(shareText(), pal, 13f, color = pal.sub).apply { setPadding(0, ctx.dp(8), 0, ctx.dp(4)) }.also { body.addView(it) }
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
          shareLabel?.text = shareText()
        }
      }
      splitFields.add(row to amt)
      val remove = ctx.label("✕", pal, 18f, color = pal.sub).apply {
        gravity = Gravity.CENTER
        minWidth = ctx.dp(44)
        minHeight = ctx.dp(44)
        contentDescription = "Remove friend"
        showPress()
        setOnClickListener {
          splits.removeAt(i)
          if (splits.isEmpty()) splitOn = false
          rebalanceSplits()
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
      rebalanceSplits()
      rebuild()
    })
    val used = splits.map { it.name.lowercase() }.toSet()
    for (f in recentFriends.filter { it.lowercase() !in used }.take(8)) {
      actions.addView(ctx.chip(f, pal, false) {
        val empty = splits.firstOrNull { it.name.isBlank() }
        if (empty != null) empty.name = f else splits.add(SplitRow(f, "", false))
        rebalanceSplits()
        rebuild()
      })
    }
    body.addView(actions)
  }

  private fun shareText() = "Each friend owes you (you: ${Money.format(myShare(currentAmount() ?: tx.amountPaise))})"

  private fun myShare(total: Long): Long {
    val others = splits.sumOf { Money.parseInput(it.amount) ?: 0L }
    return (total - others).coerceAtLeast(0)
  }

  /**
   * Equal split by default (you + each friend), friend amounts you typed yourself are kept. The boxes
   * on screen follow at once, also while the amount is being typed: they show what will be saved.
   */
  private fun rebalanceSplits() {
    val total = currentAmount() ?: return
    if (!splitOn || splits.isEmpty()) return
    val manualSum = splits.filter { it.manual }.sumOf { Money.parseInput(it.amount) ?: 0L }
    val auto = splits.filter { !it.manual }
    if (auto.isNotEmpty()) {
      val people = auto.size + 1 // + me
      val each = ((total - manualSum).coerceAtLeast(0)) / people
      for (r in auto) r.amount = plain(each)
    }
    for ((row, field) in splitFields) if (field.text.toString() != row.amount) field.setText(row.amount)
    shareLabel?.text = shareText()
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
    android.util.Log.i("PaishePopup", "save blocked for #$txId") // never the message: it can name a friend
    controller.setFocusable(false)
    rebuild()
  }

  private fun setSaving(on: Boolean) {
    saving = on
    saveButton.text = if (on) "Saving…" else "Save"
  }

  private fun save() {
    if (saving || !controller.settled()) return
    val amount = currentAmount() ?: return fail("Enter a valid amount")
    val missing = missingFields()
    if ("category" in missing && "needwant" in missing) return fail("Pick Need or Want, and a category")
    if ("category" in missing) return fail(if (type == TxType.DEBIT) "Pick a category" else "Pick a source")
    if ("needwant" in missing) return fail("Pick Need or Want")
    val cat = selectedCat()!!
    if (repo.category(cat.id) == null) {
      reloadCategories()
      return fail("\"${cat.name}\" was deleted. Pick another one")
    }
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
    val seen = base
    errorText = null
    errorView.visibility = View.GONE
    setSaving(true)
    controller.setFocusable(false)
    Pipeline.executor.execute {
      // the popup closes only once the answer is really stored
      val problem: String? = try {
        repo.ledger.db.tx {
          if (read() != seen) CHANGED
          else if (!repo.ledger.answers.save(txId, answer, System.currentTimeMillis())) "This payment was deleted"
          else null
        }
      } catch (t: Throwable) {
        android.util.Log.e("PaishePopup", "save failed", t)
        "Could not save, nothing was changed. Try again"
      }
      if (problem == null) {
        try {
          android.util.Log.i("PaishePopup", "saved #$txId as ${repo.getTx(txId)?.status}")
          Notifier.cancelPayment(app, txId)
          Pipeline.afterChange(app, "saved")
        } catch (t: Throwable) {
          android.util.Log.e("PaishePopup", "saved, but the clean-up failed", t)
        }
        Pipeline.onMain { controller.done(txId) }
      } else {
        Pipeline.onMain { saveFailed(problem) }
      }
    }
  }

  private fun saveFailed(problem: String) {
    setSaving(false)
    reloadCategories()
    controller.sync(ctx) // closes this card if the payment is finished or gone, else shows what it is now
    if (controller.isCurrent(this)) fail(problem)
  }

  private fun reloadCategories() {
    categories = repo.categories("CATEGORY")
    sources = repo.categories("SOURCE")
    if (selectedCat() == null) categoryId = null
  }

  // ------------------------------------------------------------ "Same payment?"

  /** One payment as the question shows it. */
  private data class Side(val id: Long, val title: String, val amount: String, val name: String, val source: String, val time: String)

  private data class Asked(val newId: Long, val new: Side, val old: List<Side>)

  private fun side(id: Long, isNew: Boolean): Side? {
    val t = repo.getTx(id) ?: return null
    val from = repo.alertSenders(id).ifEmpty { listOf(t.source to t.sender) }.map { (source, sender) ->
      when (source) {
        Sources.SMS -> Banks.fromSender(source, sender) + " SMS"
        Sources.NOTIFICATION -> Banks.fromSender(source, sender) + " app"
        Sources.MANUAL -> "Added by you"
        else -> sender ?: "Statement"
      }
    }.distinct()
    return Side(
      id = id,
      title = if (id == txId) "This payment" else if (t.deleted) "You deleted this" else if (isNew) "New alert" else "Already saved",
      amount = Money.format(t.amountPaise),
      name = t.merchant?.trim()?.ifEmpty { null } ?: "No name",
      source = from.joinToString(" + "),
      time = SimpleDateFormat("d MMM, h:mm a", Locale.ENGLISH).format(Date(t.occurredAt)),
    )
  }

  private fun nextQuestion(): Asked? {
    val q: Question = repo.questionsFor(txId).firstOrNull { repo.getTx(it.newId)?.let(controller::isPostponed) == false } ?: return null
    val new = side(q.newId, isNew = true) ?: return null
    val old = q.candidates.mapNotNull { side(it, isNew = false) }
    return if (old.isEmpty()) null else Asked(q.newId, new, old)
  }

  /** Shows, changes or removes the question. Never touches what he entered below it. */
  private fun loadQuestion() {
    val next = nextQuestion()
    if (next == asked) return
    val another = next?.newId != asked?.newId
    asked = next
    if (another || next?.old?.none { it.id == picked } == true) picked = null
    questionError = null
    buildQuestion()
    if (next != null && another) {
      askedAt = SystemClock.uptimeMillis()
      android.util.Log.i("PaishePopup", "asking in popup #$txId: same payment as #${next.newId}?")
      if (!typing) scroll.scrollTo(0, 0)
    }
  }

  private fun buildQuestion() {
    questionBox.removeAllViews()
    val q = asked
    questionBox.visibility = if (q == null) View.GONE else View.VISIBLE
    if (q == null) return
    if (typing) {
      // one line while the keyboard is up, so the box he types in stays in view
      questionBox.addView(ctx.link("Same payment? Tap to answer", pal) { controller.setFocusable(false) })
      return
    }
    val several = q.old.size > 1
    val box = LinearLayout(ctx).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(ctx.dp(10), ctx.dp(8), ctx.dp(10), ctx.dp(8))
      background = rounded(pal.chip, ctx.dp(4).toFloat(), pal.accent, ctx.dp(1))
    }
    box.addView(ctx.label("Same payment?", pal, 15f, bold = true))
    box.addView(ctx.label(if (several) "It could be one of these. Tap the one it is." else "Counted once until you answer.", pal, 12f, color = pal.sub))
    val columns = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
    val right = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    q.old.forEachIndexed { i, s ->
      val cell = sideView(s, chosen = several && s.id == picked)
      if (several) {
        cell.contentDescription = "Saved payment ${i + 1} of ${q.old.size}: ${s.amount}, ${s.name}, ${s.source}, ${s.time}"
        cell.isSelected = s.id == picked
        cell.setOnClickListener {
          picked = s.id
          questionError = null
          buildQuestion()
        }
      }
      right.addView(cell, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).also { if (i > 0) it.topMargin = ctx.dp(6) })
    }
    columns.addView(sideView(q.new, chosen = false), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    columns.addView(right, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).also { it.leftMargin = ctx.dp(8) })
    columns.lp(MATCH_PARENT, WRAP_CONTENT, top = ctx.dp(6))
    box.addView(columns)
    questionError?.let { box.addView(ctx.label(it, pal, 13f, bold = true, color = pal.danger).apply { setPadding(0, ctx.dp(6), 0, 0) }) }

    val buttons = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
    val same = ctx.button("Same payment", pal, primary = true) { answer(true) }.apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f) }
    val different = ctx.button("Different payments", pal, primary = false) { answer(false) }.apply {
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
      background = rounded(pal.card, ctx.dp(4).toFloat(), pal.border, ctx.dp(1))
    }
    for ((i, b) in listOf(same, different).withIndex()) {
      b.setPadding(ctx.dp(6), ctx.dp(6), ctx.dp(6), ctx.dp(6))
      b.lp(0, MATCH_PARENT, 1f).also { if (i > 0) it.leftMargin = ctx.dp(8) }
      buttons.addView(b)
    }
    buttons.lp(MATCH_PARENT, WRAP_CONTENT, top = ctx.dp(8))
    box.addView(buttons)
    box.addView(
      ctx.link("Decide later", pal) {
        if (!deciding && questionSettled()) {
          repo.getTx(q.newId)?.let(controller::postpone) // stays in Needs review, counted once
          loadQuestion()
        }
      }.apply { gravity = Gravity.CENTER },
    )
    questionBox.addView(box, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).also { it.bottomMargin = ctx.dp(8) })
  }

  private fun sideView(s: Side, chosen: Boolean): View = LinearLayout(ctx).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(ctx.dp(8), ctx.dp(6), ctx.dp(8), ctx.dp(6))
    background = rounded(pal.card, ctx.dp(4).toFloat(), if (chosen) pal.accent else pal.border, ctx.dp(if (chosen) 3 else 1))
    addView(ctx.label(if (chosen) "✓ ${s.title}" else s.title, pal, 11f, bold = true, color = if (chosen) pal.accent else pal.sub))
    addView(ctx.label(s.amount, pal, 17f).apply { typeface = Fonts.mono(ctx) })
    addView(ctx.label(s.name, pal, 13f, bold = true).apply { maxLines = 2 })
    addView(ctx.label(s.source, pal, 12f, color = pal.sub))
    addView(ctx.label(s.time, pal, 12f, color = pal.sub))
  }

  /** The question pushes the rest of the card down: a tap just then was meant for what stood there before. */
  private fun questionSettled() = SystemClock.uptimeMillis() - askedAt >= PopupController.SETTLE_MS

  private fun answer(same: Boolean) {
    val q = asked ?: return
    if (deciding || saving || !controller.settled() || !questionSettled()) return
    val one = if (q.old.size == 1) q.old[0].id else picked
    if (same && one == null) {
      questionError = "Tap the payment it is first"
      buildQuestion()
      return
    }
    deciding = true
    val app = ctx.applicationContext
    Pipeline.executor.execute {
      val result: List<Decided>? = try {
        if (same) listOf(Pipeline.decide(app, q.newId, one!!, true, null))
        else q.old.map { Pipeline.decide(app, q.newId, it.id, false, null) }
      } catch (t: Throwable) {
        android.util.Log.e("PaishePopup", "answer failed", t)
        null
      }
      Pipeline.onMain { answered(app, q, same, result) }
    }
  }

  private fun answered(app: Context, q: Asked, same: Boolean, result: List<Decided>?) {
    deciding = false
    if (result == null) {
      questionError = "Could not save that. Try again"
      buildQuestion()
      return
    }
    if (result.any { it is Decided.Conflict }) {
      // the app opens on Needs review to ask which details to keep; don't cover it, unless he typed here
      repo.getTx(q.newId)?.let(controller::postpone)
      loadQuestion()
      if (!hasInput()) controller.done(txId)
      return
    }
    loadQuestion()
    // it turned out to be a payment of its own, so it needs its own answers
    if (!same && q.newId != txId) {
      val t = repo.getTx(q.newId)
      if (t != null && t.live && !t.held && t.status == "PENDING" && repo.openCandidates(t.id).isEmpty()) controller.enqueue(app, t.id)
    }
  }
}

private const val CHANGED = "This payment was changed in the app. Check it and save again"
