package expo.modules.paishenative.popup

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import expo.modules.paishenative.core.Repo

/**
 * The overlay popup shown over any app (TYPE_APPLICATION_OVERLAY). Main thread only.
 *
 * - Several payments queue up; the card shows "1 of 3".
 * - Untouched for 60 s -> hides, payment stays Pending.
 * - The window is not focusable (so it doesn't steal keys from the app below) until the user taps a
 *   text field; then it becomes focusable, moves to the top of the screen, gets shorter so it fits
 *   above the keyboard, and takes keyboard focus. Done / Back / Save / Later make it non-focusable again.
 */
object PopupController {
  private const val TAG = "PaishePopup"
  const val AUTO_HIDE_MS = 60_000L

  private val queue = ArrayList<Long>()
  private val handler = Handler(Looper.getMainLooper())
  private var wm: WindowManager? = null
  private var root: OverlayRoot? = null
  private var params: WindowManager.LayoutParams? = null
  private var appCtx: Context? = null
  private var card: PopupCard? = null
  private var touched = false
  private var typingIn: View? = null
  var focusable = false
    private set

  private val autoHide = Runnable { if (!touched) later() }

  fun isShowing() = root != null

  fun enqueue(ctx: Context, txId: Long) {
    val app = ctx.applicationContext
    appCtx = app
    if (!Settings.canDrawOverlays(app)) {
      Log.w(TAG, "no 'display over other apps' permission, popup skipped for #$txId")
      return
    }
    if (!queue.contains(txId)) queue.add(txId)
    if (root == null) {
      showWindow(app)
    } else if (queue.firstOrNull() == txId) {
      render()
    } else {
      card?.setCounter(queue.indexOf(card?.txId ?: -1) + 1, queue.size)
    }
  }

  /** Another alert was joined to this payment. */
  fun joined(ctx: Context, txId: Long) {
    if (card?.txId == txId && !touched) render()
  }

  /** A later alert might be this payment. */
  fun askSame(ctx: Context, newId: Long, candidates: List<Long>) {}

  /** Payments changed in the app: drop the ones that no longer need an answer. */
  fun sync(ctx: Context) {}

  private fun showWindow(app: Context) {
    val w = app.getSystemService(WindowManager::class.java) ?: return
    wm = w
    val r = OverlayRoot(app, onTouch = { onTouched() }, onBack = { if (focusable) { setFocusable(false); true } else false })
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
    if (!render()) {
      root = null
      params = null
      return
    }
    try {
      w.addView(r, p)
      Log.i(TAG, "popup shown for #${queue.firstOrNull()}")
    } catch (t: Throwable) {
      Log.e(TAG, "addView failed", t)
      root = null
      params = null
      card = null
    }
  }

  /** Shows the first payment in the queue that still needs an answer. False if none. */
  private fun render(): Boolean {
    val app = appCtx ?: return false
    val r = root ?: return false
    val repo = Repo(app)
    while (queue.isNotEmpty()) {
      val tx = repo.getTx(queue.first())
      if (tx != null) break
      queue.removeAt(0)
    }
    if (queue.isEmpty()) {
      closeWindow()
      return false
    }
    val id = queue.first()
    setFocusable(false) // a new card starts at the bottom, with no keyboard
    val c = PopupCard(app, repo, id, this)
    card = c
    c.setCounter(1, queue.size)
    r.removeAllViews()
    r.addView(c.view, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.WRAP_CONTENT))
    touched = false
    handler.removeCallbacks(autoHide)
    handler.postDelayed(autoHide, AUTO_HIDE_MS)
    return true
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
    queue.remove(txId)
    next()
  }

  /** Later / close X / auto-hide: payment stays Pending. */
  fun later() {
    card?.txId?.let { queue.remove(it) }
    next()
  }

  private fun next() {
    setFocusable(false)
    if (queue.isEmpty()) closeWindow() else render()
  }

  private fun closeWindow() {
    handler.removeCallbacks(autoHide)
    val r = root
    root = null
    params = null
    card = null
    focusable = false
    if (r != null) {
      try {
        wm?.removeView(r)
      } catch (t: Throwable) {
        Log.e(TAG, "removeView failed", t)
      }
    }
  }
}
