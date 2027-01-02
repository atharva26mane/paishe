package expo.modules.paishenative.popup

import android.app.KeyguardManager
import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import expo.modules.paishenative.core.Busy
import expo.modules.paishenative.core.Repo
import expo.modules.paishenative.core.TxRow

/**
 * The overlay popup shown over any app (TYPE_APPLICATION_OVERLAY). Main thread only.
 *
 * - Several payments queue up; the card shows "1 of 3".
 * - Untouched for 60 s on a screen he can see -> hides, payment stays Pending.
 * - A card being filled in is never rebuilt from outside: [PopupCard.refresh] brings in what changed.
 * - The window is not focusable (so it doesn't steal keys from the app below) until the user taps a
 *   text field; then it becomes focusable, moves to the top of the screen, gets shorter so it fits
 *   above the keyboard, and takes keyboard focus. Done / Back / Save / Later make it non-focusable again.
 */
object PopupController {
  private const val TAG = "PaishePopup"
  const val AUTO_HIDE_MS = 60_000L

  private const val TICK_MS = 5_000L
  /** A card that just appeared ignores its buttons this long: the tap was meant for the one before. */
  const val SETTLE_MS = 600L

  /** [createdAt] tells a payment from another one that got the same number in a restore. */
  private class Item(val id: Long, val createdAt: Long, val wasPending: Boolean, val wasHeld: Boolean)

  private val queue = ArrayList<Item>()
  private val handler = Handler(Looper.getMainLooper())
  private var wm: WindowManager? = null
  private var root: OverlayRoot? = null
  private var params: WindowManager.LayoutParams? = null
  private var appCtx: Context? = null
  private var card: PopupCard? = null
  private var touched = false
  private var seenMs = 0L
  private var shownAt = 0L
  private var typingIn: View? = null
  /** "Same payment?" questions he put off with "Decide later" (by the newer payment). They stay in Needs review. */
  private val postponed = HashSet<Pair<Long, Long>>()
  var focusable = false
    private set

  /** Counts only time he could see the popup: not while the screen is off or locked. */
  private val autoHide = object : Runnable {
    override fun run() {
      if (touched || root == null) return
      seenMs = if (visibleToHim()) seenMs + TICK_MS else 0L
      if (seenMs >= AUTO_HIDE_MS) dropCurrent() else handler.postDelayed(this, TICK_MS)
    }
  }

  private fun visibleToHim(): Boolean {
    val app = appCtx ?: return true
    val on = app.getSystemService(PowerManager::class.java)?.isInteractive ?: true
    val locked = app.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked ?: false
    return on && !locked
  }

  fun isShowing() = root != null

  fun isCurrent(c: PopupCard) = card === c

  /** False just after a card appeared, so the second half of a double tap does nothing. */
  fun settled() = SystemClock.uptimeMillis() - shownAt >= SETTLE_MS

  /** [asked]: he tapped for this payment, so it comes first (unless he is filling in another one). */
  fun enqueue(ctx: Context, txId: Long, asked: Boolean = false) {
    val app = ctx.applicationContext
    appCtx = app
    if (!Settings.canDrawOverlays(app)) {
      Log.w(TAG, "no 'display over other apps' permission, popup skipped for #$txId")
      return
    }
    val tx = Repo(app).getTx(txId)?.takeIf { it.live } ?: return
    queue.removeAll { it.id == txId && it.createdAt != tx.createdAt } // that was another payment, before a restore
    if (queue.none { it.id == txId }) queue.add(itemFor(tx))
    val at = queue.indexOfFirst { it.id == txId }
    val current = card
    if (root == null) {
      if (asked) queue.add(0, queue.removeAt(at))
      showWindow(app)
    } else if (current == null) {
      render()
    } else if (current.txId == txId) {
      current.refresh()
    } else if (asked && !current.hasInput()) {
      queue.add(0, queue.removeAt(at))
      render()
    } else {
      current.setCounter(1, queue.size)
    }
  }

  private fun itemFor(tx: TxRow) = Item(tx.id, tx.createdAt, tx.status == "PENDING", tx.held)

  /** A later alert might be this payment: the question goes inside the open card. */
  fun askSame(ctx: Context, newId: Long, candidates: List<Long>) {
    val c = card ?: return
    if (c.txId in candidates || c.txId == newId) c.refresh()
  }

  private fun key(newer: TxRow) = newer.id to newer.createdAt

  fun isPostponed(newer: TxRow) = key(newer) in postponed

  fun postpone(newer: TxRow) {
    postponed.add(key(newer))
  }

  /** Payments changed somewhere else: drop the ones that no longer need an answer, bring the card up to date. */
  fun sync(ctx: Context) {
    val current = card ?: return
    val joinedInto = tidyQueue(Repo(ctx.applicationContext), current.txId)
    if (queue.isEmpty()) {
      setFocusable(false)
      closeWindow()
    } else if (queue.first().id == current.txId) {
      current.refresh()
      current.setCounter(1, queue.size)
    } else {
      render(carry = current.takeIf { joinedInto == queue.first().id })
    }
  }

  /**
   * Removes finished, deleted and replaced payments from the queue. A payment joined into one that
   * still needs an answer is replaced by that one. Returns what [current] was joined into, if so.
   */
  private fun tidyQueue(repo: Repo, current: Long?): Long? {
    var joinedInto: Long? = null
    val keep = ArrayList<Item>()
    for (item in queue) {
      if (keep.any { it.id == item.id }) continue
      val tx = repo.getTx(item.id)
      if (tx == null || tx.createdAt != item.createdAt || tx.deleted) continue
      if (tx.mergedInto != null) {
        val into = repo.getTx(repo.ledger.current(item.id)) ?: continue
        if (!into.live || into.status != "PENDING" || keep.any { it.id == into.id }) continue
        // also when it waits further back: it comes forward, with what he entered here
        if (item.id != current && queue.any { it.id == into.id }) continue
        keep.add(itemFor(into))
        if (item.id == current) joinedInto = into.id
        continue
      }
      if (item.wasPending && tx.status != "PENDING") continue
      // became a possible match while it waited its turn: that is a question, not a second popup
      if (tx.held && !item.wasHeld && item.id != current) continue
      keep.add(item)
    }
    queue.clear()
    queue.addAll(keep)
    return joinedInto
  }

  private fun showWindow(app: Context) {
    val w = app.getSystemService(WindowManager::class.java) ?: return
    wm = w
    val r = OverlayRoot(app, onTouch = { onTouched() }, onBack = { if (focusable) { setFocusable(false); true } else false }, onScreenChanged = { card?.screenChanged() })
    val p = WindowManager.LayoutParams(
      WindowManager.LayoutParams.MATCH_PARENT,
      WindowManager.LayoutParams.WRAP_CONTENT,
      WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
      PixelFormat.TRANSLUCENT,
    ).apply {
      gravity = Gravity.BOTTOM
      y = app.dp(12)
      softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
      title = "Paishe"
    }
    root = r
    params = p
    focusable = false
    val ready = try {
      render()
    } catch (t: Throwable) {
      // [root] must not stay set, or every later popup would go into a window that isn't there
      Log.e(TAG, "could not show the popup", t)
      false
    }
    if (!ready) {
      handler.removeCallbacks(autoHide)
      root = null
      params = null
      card = null
      return
    }
    try {
      w.addView(r, p)
      Busy.setPopup(true) // no update is installed while he may be answering it
      Log.i(TAG, "popup shown for #${queue.firstOrNull()?.id}")
    } catch (t: Throwable) {
      Log.e(TAG, "addView failed", t)
      handler.removeCallbacks(autoHide)
      root = null
      params = null
      card = null
    }
  }

  /**
   * Shows the first payment in the queue that still needs an answer. False if none.
   * [carry]: the card it takes over from, when its payment was joined into this one.
   */
  private fun render(carry: PopupCard? = null): Boolean {
    val app = appCtx ?: return false
    val r = root ?: return false
    val repo = Repo(app)
    setFocusable(false) // a new card starts at the bottom, with no keyboard
    tidyQueue(repo, null)
    if (queue.isEmpty() && card == null) return false // nothing on screen yet, so nothing to close
    while (queue.isNotEmpty()) {
      val id = queue.first().id
      val c = try {
        PopupCard(app, repo, id, this)
      } catch (t: Throwable) {
        // it stays Pending, with its notification; the next one still gets its popup
        Log.e(TAG, "could not build the popup for #$id", t)
        queue.removeAt(0)
        continue
      }
      if (carry != null) c.takeInputFrom(carry)
      card = c
      c.setCounter(1, queue.size)
      r.removeAllViews()
      r.addView(c.view, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.WRAP_CONTENT))
      shownAt = SystemClock.uptimeMillis()
      touched = touched && carry != null
      seenMs = 0L
      handler.removeCallbacks(autoHide)
      if (!touched) handler.postDelayed(autoHide, TICK_MS)
      return true
    }
    closeWindow()
    return false
  }

  private fun onTouched() {
    touched = true
    handler.removeCallbacks(autoHide)
  }

  /** Make the window able to take keyboard input (true) or give focus back to the app below (false). */
  fun setFocusable(on: Boolean) {
    val r = root ?: return
    val p = params ?: return
    val app = appCtx ?: return
    if (focusable == on) return
    focusable = on
    card?.setTyping(on)
    if (on) {
      p.flags = p.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
      p.gravity = Gravity.TOP
      p.y = app.dp(4)
    } else {
      typingIn = null
      val imm = app.getSystemService(InputMethodManager::class.java)
      imm?.hideSoftInputFromWindow(r.windowToken, 0)
      r.findFocus()?.clearFocus()
      p.flags = p.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
      p.gravity = Gravity.BOTTOM
      p.y = app.dp(12)
    }
    try {
      wm?.updateViewLayout(r, p)
    } catch (t: Throwable) {
      Log.e(TAG, "updateViewLayout failed", t)
    }
  }

  /** Called by a text field when tapped. */
  fun focusField(v: View) {
    onTouched()
    typingIn = v
    setFocusable(true)
    showKeyboard(v, 0)
  }

  /**
   * The window only gets keyboard focus a moment after it is made focusable, and Android ignores the
   * request before that. So keep asking for up to a second.
   */
  private fun showKeyboard(v: View, attempt: Int) {
    handler.postDelayed({
      if (typingIn !== v || !v.isAttachedToWindow) return@postDelayed
      v.requestFocus()
      val imm = appCtx?.getSystemService(InputMethodManager::class.java)
      val asked = v.hasWindowFocus() && imm?.showSoftInput(v, 0) == true
      if (!asked && attempt < 10) {
        showKeyboard(v, attempt + 1)
      } else {
        handler.postDelayed({
          if (typingIn === v) {
            imm?.showSoftInput(v, 0) // once more: right after the popup appears the first ask can be dropped
            card?.reveal(v)
          }
        }, 300)
      }
    }, if (attempt == 0) 120L else 90L)
  }

  /** Saved: drop it from the queue and show the next one. */
  fun done(txId: Long) {
    queue.removeAll { it.id == txId }
    if (card?.txId == txId) next() else card?.setCounter(1, queue.size)
  }

  /** "Later" or close X: payment stays Pending. Not while it is being saved: a failed save has to be seen. */
  fun later() {
    if (settled() && card?.saving != true) dropCurrent()
  }

  private fun dropCurrent() {
    val id = card?.txId
    queue.removeAll { it.id == id }
    next()
  }

  private fun next() {
    setFocusable(false)
    if (queue.isEmpty()) closeWindow() else render()
  }

  private fun closeWindow() {
    handler.removeCallbacks(autoHide)
    Busy.setPopup(false)
    val r = root
    root = null
    params = null
    card = null
    focusable = false
    touched = false
    typingIn = null
    if (r != null) {
      try {
        wm?.removeView(r)
      } catch (t: Throwable) {
        Log.e(TAG, "removeView failed", t)
      }
    }
  }
}
