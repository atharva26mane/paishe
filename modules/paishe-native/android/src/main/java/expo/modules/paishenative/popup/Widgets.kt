package expo.modules.paishenative.popup

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView

/** Plain colours for light / dark. */
data class Pal(
  val card: Int,
  val text: Int,
  val sub: Int,
  val accent: Int,
  val onAccent: Int,
  val chip: Int,
  val border: Int,
  val danger: Int,
  val debit: Int,
  val credit: Int,
  val refund: Int,
  val field: Int,
) {
  companion object {
    val LIGHT = Pal(
      card = Color.WHITE, text = Color.parseColor("#111111"), sub = Color.parseColor("#555555"),
      accent = Color.parseColor("#1565C0"), onAccent = Color.WHITE, chip = Color.parseColor("#ECECEC"),
      border = Color.parseColor("#CCCCCC"), danger = Color.parseColor("#C62828"), debit = Color.parseColor("#C62828"),
      credit = Color.parseColor("#2E7D32"), refund = Color.parseColor("#1565C0"), field = Color.parseColor("#F5F5F5"),
    )
    val DARK = Pal(
      card = Color.parseColor("#1E1E1E"), text = Color.parseColor("#EEEEEE"), sub = Color.parseColor("#AAAAAA"),
      accent = Color.parseColor("#64B5F6"), onAccent = Color.BLACK, chip = Color.parseColor("#333333"),
      border = Color.parseColor("#555555"), danger = Color.parseColor("#EF9A9A"), debit = Color.parseColor("#EF9A9A"),
      credit = Color.parseColor("#A5D6A7"), refund = Color.parseColor("#90CAF9"), field = Color.parseColor("#2A2A2A"),
    )

    fun forTheme(ctx: Context, theme: String): Pal = when (theme) {
      "dark" -> DARK
      "light" -> LIGHT
      else -> {
        val night = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        if (night) DARK else LIGHT
      }
    }
  }
}

fun Context.dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

fun rounded(color: Int, radius: Float, stroke: Int? = null, strokeW: Int = 0): GradientDrawable =
  GradientDrawable().apply {
    setColor(color)
    cornerRadius = radius
    if (stroke != null) setStroke(strokeW, stroke)
  }

fun Context.label(text: String, pal: Pal, sizeSp: Float = 14f, bold: Boolean = false, color: Int? = null): TextView =
  TextView(this).apply {
    this.text = text
    setTextColor(color ?: pal.text)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    if (bold) setTypeface(typeface, Typeface.BOLD)
  }

fun Context.chip(text: String, pal: Pal, selected: Boolean, onClick: () -> Unit): TextView =
  TextView(this).apply {
    this.text = text
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
    setPadding(dp(12), dp(7), dp(12), dp(7))
    setTextColor(if (selected) pal.onAccent else pal.text)
    background = rounded(if (selected) pal.accent else pal.chip, dp(16).toFloat())
    isClickable = true
    setOnClickListener { onClick() }
  }

fun Context.button(text: String, pal: Pal, primary: Boolean, onClick: () -> Unit): TextView =
  TextView(this).apply {
    this.text = text
    gravity = Gravity.CENTER
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
    setTypeface(typeface, Typeface.BOLD)
    setPadding(dp(16), dp(11), dp(16), dp(11))
    setTextColor(if (primary) pal.onAccent else pal.text)
    background = if (primary) rounded(pal.accent, dp(8).toFloat()) else rounded(pal.chip, dp(8).toFloat())
    isClickable = true
    setOnClickListener { onClick() }
  }

fun Context.field(hint: String, pal: Pal, number: Boolean): EditText =
  EditText(this).apply {
    this.hint = hint
    setSingleLine(true)
    setTextColor(pal.text)
    setHintTextColor(pal.sub)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
    setPadding(dp(10), dp(8), dp(10), dp(8))
    background = rounded(pal.field, dp(6).toFloat(), pal.border, dp(1))
    inputType = if (number) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
    else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    // No copy/paste toolbar inside the overlay window (it can't attach to an overlay and may crash).
    isLongClickable = false
    val noMenu = object : android.view.ActionMode.Callback {
      override fun onCreateActionMode(mode: android.view.ActionMode?, menu: android.view.Menu?) = false
      override fun onPrepareActionMode(mode: android.view.ActionMode?, menu: android.view.Menu?) = false
      override fun onActionItemClicked(mode: android.view.ActionMode?, item: android.view.MenuItem?) = false
      override fun onDestroyActionMode(mode: android.view.ActionMode?) {}
    }
    customSelectionActionModeCallback = noMenu
    customInsertionActionModeCallback = noMenu
  }

/** Lays children left to right and wraps to the next line (for chips). */
class FlowLayout(context: Context) : ViewGroup(context) {
  private val gap = context.dp(6)

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    val maxW = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
    var x = 0
    var y = 0
    var rowH = 0
    for (i in 0 until childCount) {
      val c = getChildAt(i)
      if (c.visibility == GONE) continue
      c.measure(MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
      if (x > 0 && x + c.measuredWidth > maxW) {
        x = 0
        y += rowH + gap
        rowH = 0
      }
      x += c.measuredWidth + gap
      rowH = maxOf(rowH, c.measuredHeight)
    }
    setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), y + rowH + paddingTop + paddingBottom)
  }

  override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
    val maxW = r - l - paddingLeft - paddingRight
    var x = 0
    var y = 0
    var rowH = 0
    for (i in 0 until childCount) {
      val c = getChildAt(i)
      if (c.visibility == GONE) continue
      if (x > 0 && x + c.measuredWidth > maxW) {
        x = 0
        y += rowH + gap
        rowH = 0
      }
      c.layout(paddingLeft + x, paddingTop + y, paddingLeft + x + c.measuredWidth, paddingTop + y + c.measuredHeight)
      x += c.measuredWidth + gap
      rowH = maxOf(rowH, c.measuredHeight)
    }
  }
}

/** ScrollView that never grows taller than [maxHeightPx]. */
class MaxHeightScrollView(context: Context, private val maxHeightPx: Int) : ScrollView(context) {
  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST))
  }
}

/** Root of the overlay window: notices touches (stops auto-hide) and the back key (closes keyboard). */
class OverlayRoot(context: Context, private val onTouch: () -> Unit, private val onBack: () -> Boolean) : FrameLayout(context) {
  override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
    if (ev.actionMasked == MotionEvent.ACTION_DOWN) onTouch()
    return super.dispatchTouchEvent(ev)
  }

  override fun dispatchKeyEvent(event: KeyEvent): Boolean {
    if (event.keyCode == KeyEvent.KEYCODE_BACK) {
      if (event.action == KeyEvent.ACTION_UP && onBack()) return true
      if (event.action == KeyEvent.ACTION_DOWN) return true
    }
    return super.dispatchKeyEvent(event)
  }
}

fun View.lp(w: Int, h: Int, weight: Float = 0f, top: Int = 0): android.widget.LinearLayout.LayoutParams =
  android.widget.LinearLayout.LayoutParams(w, h, weight).also { it.topMargin = top }.also { layoutParams = it }
