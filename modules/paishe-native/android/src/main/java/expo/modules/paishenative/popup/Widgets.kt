package expo.modules.paishenative.popup

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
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

/** "Passbook" colours for light / dark. Same values as src/lib/theme.tsx. */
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
      card = Color.parseColor("#FBFCFE"), text = Color.parseColor("#14213D"), sub = Color.parseColor("#4F5C75"),
      accent = Color.parseColor("#1D3FA8"), onAccent = Color.WHITE, chip = Color.parseColor("#E3E8F2"),
      border = Color.parseColor("#C9D2E3"), danger = Color.parseColor("#B3261E"), debit = Color.parseColor("#B3261E"),
      credit = Color.parseColor("#1E6B45"), refund = Color.parseColor("#1D3FA8"), field = Color.parseColor("#FBFCFE"),
    )
    val DARK = Pal(
      card = Color.parseColor("#171F31"), text = Color.parseColor("#E8ECF6"), sub = Color.parseColor("#9FAAC4"),
      accent = Color.parseColor("#8FA8FF"), onAccent = Color.parseColor("#0B1020"), chip = Color.parseColor("#222C44"),
      border = Color.parseColor("#2E3A55"), danger = Color.parseColor("#FF9A90"), debit = Color.parseColor("#FF9A90"),
      credit = Color.parseColor("#7FD8A4"), refund = Color.parseColor("#8FA8FF"), field = Color.parseColor("#171F31"),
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

/** A ripple on top of the view, so every tap in the popup is seen to land. */
fun TextView.showPress() {
  val ink = (currentTextColor and 0x00FFFFFF) or 0x33000000
  foreground = RippleDrawable(ColorStateList.valueOf(ink), null, ColorDrawable(Color.WHITE))
}

/** The same font files the screens use (assets/fonts). */
object Fonts {
  private val cache = HashMap<String, Typeface>()

  private fun load(ctx: Context, name: String, fallback: Typeface): Typeface = cache.getOrPut(name) {
    try {
      Typeface.createFromAsset(ctx.assets, "fonts/$name.ttf")
    } catch (e: RuntimeException) {
      fallback
    }
  }

  fun regular(ctx: Context) = load(ctx, "PlexSans-Regular", Typeface.DEFAULT)
  fun semi(ctx: Context) = load(ctx, "PlexSans-SemiBold", Typeface.DEFAULT_BOLD)
  fun bold(ctx: Context) = load(ctx, "PlexSans-Bold", Typeface.DEFAULT_BOLD)
  fun mono(ctx: Context) = load(ctx, "PlexMono-SemiBold", Typeface.MONOSPACE)
}

fun Context.label(text: CharSequence, pal: Pal, sizeSp: Float = 14f, bold: Boolean = false, color: Int? = null): TextView =
  TextView(this).apply {
    this.text = text
    setTextColor(color ?: pal.text)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    typeface = if (bold) Fonts.bold(context) else Fonts.regular(context)
  }

fun Context.chip(text: String, pal: Pal, selected: Boolean, onClick: () -> Unit): TextView =
  TextView(this).apply {
    this.text = text
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
    typeface = Fonts.semi(context)
    setPadding(dp(12), dp(8), dp(12), dp(8))
    setTextColor(if (selected) pal.onAccent else pal.text)
    background = rounded(if (selected) pal.accent else pal.chip, dp(4).toFloat())
    isClickable = true
    showPress()
    setOnClickListener { onClick() }
  }

fun Context.button(text: String, pal: Pal, primary: Boolean, onClick: () -> Unit): TextView =
  TextView(this).apply {
    this.text = text
    gravity = Gravity.CENTER
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
    typeface = Fonts.bold(context)
    minHeight = dp(48)
    setPadding(dp(16), dp(11), dp(16), dp(11))
    setTextColor(if (primary) pal.onAccent else pal.text)
    background = rounded(if (primary) pal.accent else pal.chip, dp(4).toFloat())
    isClickable = true
    showPress()
    setOnClickListener { onClick() }
  }

/** NEED / WANT: inked when chosen, dashed when not (red dashes when Save still needs it). */
fun Context.stamp(text: String, pal: Pal, selected: Boolean, missing: Boolean, onClick: () -> Unit): TextView =
  TextView(this).apply {
    this.text = text
    isAllCaps = true
    letterSpacing = 0.08f
    gravity = Gravity.CENTER
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
    typeface = Fonts.bold(context)
    minHeight = dp(48)
    isSelected = selected
    setTextColor(if (selected) pal.onAccent else pal.text)
    background = GradientDrawable().apply {
      cornerRadius = dp(4).toFloat()
      setColor(if (selected) pal.accent else Color.TRANSPARENT)
      if (selected) setStroke(dp(2), pal.accent)
      else setStroke(dp(2), if (missing) pal.danger else pal.sub, dp(6).toFloat(), dp(4).toFloat())
    }
    isClickable = true
    showPress()
    setOnClickListener { onClick() }
  }

/** One square of the category grid: inked when chosen. */
fun Context.cell(text: String, pal: Pal, selected: Boolean, onClick: () -> Unit): TextView =
  TextView(this).apply {
    this.text = text
    gravity = Gravity.CENTER
    maxLines = 2
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
    typeface = if (selected) Fonts.bold(context) else Fonts.regular(context)
    minimumHeight = dp(40)
    setPadding(dp(4), dp(4), dp(4), dp(4))
    isSelected = selected
    setTextColor(if (selected) pal.card else pal.text)
    setBackgroundColor(if (selected) pal.text else pal.card)
    isClickable = true
    showPress()
    setOnClickListener { onClick() }
  }

/** A tappable text link ("Split with friends", "Add note"). */
fun Context.link(text: String, pal: Pal, onClick: () -> Unit): TextView =
  TextView(this).apply {
    this.text = text
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
    typeface = Fonts.bold(context)
    setTextColor(pal.accent)
    gravity = Gravity.CENTER_VERTICAL
    minHeight = dp(44)
    setPadding(dp(4), dp(8), dp(4), dp(8))
    isClickable = true
    showPress()
    setOnClickListener { onClick() }
  }

/** The torn edge of a passbook slip, drawn above the card. */
class TornEdge(context: Context, color: Int) : View(context) {
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
  private val path = Path()

  override fun onDraw(canvas: Canvas) {
    val tooth = context.dp(12).toFloat()
    val h = height.toFloat()
    path.reset()
    path.moveTo(0f, h)
    var x = 0f
    while (x < width) {
      path.lineTo(x + tooth / 2, 0f)
      path.lineTo(x + tooth, h)
      x += tooth
    }
    path.close()
    canvas.drawPath(path, paint)
  }
}

fun Context.field(hint: String, pal: Pal, number: Boolean): EditText =
  EditText(this).apply {
    this.hint = hint
    setSingleLine(true)
    setTextColor(pal.text)
    setHintTextColor(pal.sub)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
    typeface = Fonts.regular(context)
    setPadding(dp(10), dp(8), dp(10), dp(8))
    background = rounded(pal.field, dp(4).toFloat(), pal.border, dp(1))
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

/** ScrollView that never grows taller than [maxHeightPx], nor taller than the room it is given. */
class MaxHeightScrollView(context: Context, maxHeightPx: Int) : ScrollView(context) {
  var maxHeightPx: Int = maxHeightPx
    set(value) {
      if (field == value) return
      field = value
      requestLayout()
    }

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    val room = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) maxHeightPx else MeasureSpec.getSize(heightMeasureSpec)
    super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(minOf(room, maxHeightPx), MeasureSpec.AT_MOST))
  }
}

/** Root of the overlay window: notices touches (stops auto-hide), the back key (closes keyboard) and turning the phone. */
class OverlayRoot(
  context: Context,
  private val onTouch: () -> Unit,
  private val onBack: () -> Boolean,
  private val onScreenChanged: () -> Unit,
) : FrameLayout(context) {
  override fun onConfigurationChanged(newConfig: Configuration?) {
    super.onConfigurationChanged(newConfig)
    post { onScreenChanged() } // after the new size is known
  }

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
