package com.paishe.updater

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import com.paishe.updater.logic.Checks
import com.paishe.updater.logic.Feed
import com.paishe.updater.logic.UpdateError

/**
 * The only screen. Plain views built in code (no layouts, no libraries). Every view CI needs has a stable id
 * (res/values/ids.xml), so `uiautomator dump` can read the state.
 */
class MainActivity : Activity() {
    companion object {
        const val ACTION_CHECK_NOW = "com.paishe.updater.action.CHECK_NOW"
        private const val ASK_NOTIFICATIONS = 1
        private const val NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"
    }

    /** The views of one app's section (Paishe, or the Updater itself). */
    private class AppViews(val status: TextView, val notes: TextView, val button: Button)

    private lateinit var permissionText: TextView
    private lateinit var permissionButton: Button
    private lateinit var paishe: AppViews
    private lateinit var updater: AppViews
    private lateinit var progressText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var cancelButton: Button
    private lateinit var errorText: TextView
    private lateinit var infoText: TextView
    private lateinit var checkButton: Button
    private var resumed = false

    private val listener: (ViewState) -> Unit = { render(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(build())
        DailyJob.schedule(this)
        askNotificationsOnce()
        // Opening the screen (from the launcher, from Paishe, or from the notification) always checks.
        Engine.check(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == ACTION_CHECK_NOW || intent.action == Intent.ACTION_MAIN) Engine.check(this)
    }

    override fun onStart() {
        super.onStart()
        Engine.listen(listener)
    }

    override fun onStop() {
        Engine.stopListening(listener)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        Engine.resync(this)
        // Installed versions and the install permission may have changed while we were away.
        render(Engine.state)
    }

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    // ---------- building the screen ----------

    private fun dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun text(id: Int, sizeSp: Float = 16f, bold: Boolean = false): TextView = TextView(this).apply {
        this.id = id
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun button(id: Int, label: String, onTap: () -> Unit): Button = Button(this).apply {
        this.id = id
        text = label
        isAllCaps = false
        setOnClickListener { onTap() }
    }

    private fun card(vararg children: View): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(12), dp(16), dp(12))
        val shape = GradientDrawable()
        shape.setColor(this@MainActivity.getColor(R.color.card))
        shape.setCornerRadius(dp(12).toFloat())
        background = shape
        children.forEach { addView(it) }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        }
    }

    private fun build(): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        column.addView(text(View.NO_ID, 24f, bold = true).apply { text = getString(R.string.app_name) })
        column.addView(text(View.NO_ID, 14f).apply {
            text = "Installs new versions of Paishe from its GitHub releases, only when you tap Update."
            setTextColor(getColor(R.color.muted))
        })

        permissionText = text(R.id.permission_text, 15f).apply {
            text = "To install updates, allow \"Install unknown apps\" for Paishe Updater once."
        }
        permissionButton = button(R.id.permission_button, "Open the setting") {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            } catch (e: ActivityNotFoundException) {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }
        column.addView(card(permissionText, permissionButton))

        paishe = appSection(column, R.id.status_paishe, R.id.notes_paishe, R.id.update_paishe, Feed.PAISHE)
        updater = appSection(column, R.id.status_updater, R.id.notes_updater, R.id.update_updater, Feed.UPDATER)

        progressText = text(R.id.progress_text, 15f)
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            id = R.id.progress_bar
            max = 1000
        }
        cancelButton = button(R.id.cancel_button, "Cancel") { Engine.cancel() }
        column.addView(card(progressText, progressBar, cancelButton))

        errorText = text(R.id.error_text, 16f, bold = true).apply { setTextColor(getColor(R.color.error)) }
        infoText = text(R.id.info_text, 16f)
        checkButton = button(R.id.check_button, "Check again") { Engine.check(this) }
        column.addView(errorText)
        column.addView(infoText)
        column.addView(checkButton)
        column.addView(text(View.NO_ID, 12f).apply {
            text = "Reads only github.com/atharva26mane/paishe releases. Checks size, SHA-256, package, version and " +
                "signing key before anything is installed." + if (BuildConfig.E2E) "\nTEST BUILD (e2e): reads files/e2e-feed." else ""
            setTextColor(getColor(R.color.muted))
            setPadding(0, dp(16), 0, 0)
        })

        return ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            addView(column)
            // targetSdk 35: on Android 15+ the app draws behind the system bars, so keep the content out from under them.
            setOnApplyWindowInsetsListener { v, insets ->
                if (Build.VERSION.SDK_INT >= 30) {
                    val bars = insets.getInsets(WindowInsets.Type.systemBars())
                    v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                } else {
                    @Suppress("DEPRECATION")
                    v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
                }
                insets
            }
        }
    }

    private fun appSection(column: LinearLayout, statusId: Int, notesId: Int, buttonId: Int, pkg: String): AppViews {
        val status = text(statusId, 16f)
        val notes = text(notesId, 14f)
        val button = button(buttonId, "Update") { Engine.update(this, pkg) }
        column.addView(card(status, notes, button))
        return AppViews(status, notes, button)
    }

    // ---------- showing the state ----------

    private fun render(s: ViewState) {
        if (!::errorText.isInitialized) return
        val canInstall = packageManager.canRequestPackageInstalls()
        val showPermission = !canInstall
        (permissionText.parent as View).visibility = if (showPermission) View.VISIBLE else View.GONE

        renderApp(paishe, s, Feed.PAISHE, "Paishe", Packages.onPhone(this, Feed.PAISHE))
        renderApp(updater, s, Feed.UPDATER, "Paishe Updater", Packages.onPhone(this, packageName))

        val working = s.working
        (progressText.parent as View).visibility = if (working != null) View.VISIBLE else View.GONE
        if (working != null) {
            val name = if (working == Feed.PAISHE) "Paishe" else "Paishe Updater"
            progressText.text = when (s.phase) {
                ViewState.Phase.DOWNLOADING -> if (s.total > 0) {
                    val pct = (s.done * 100 / s.total).toInt()
                    "Downloading $name: $pct% (${mb(s.done)} of ${mb(s.total)})"
                } else "Downloading $name…"
                ViewState.Phase.CHECKING_FILE -> "Checking the downloaded file…"
                ViewState.Phase.INSTALLING -> "Installing $name… Android may ask you to confirm."
                ViewState.Phase.IDLE -> ""
            }
            progressBar.isIndeterminate = s.phase != ViewState.Phase.DOWNLOADING || s.total <= 0
            if (s.total > 0) progressBar.progress = (s.done * 1000 / s.total).toInt()
            cancelButton.visibility = if (s.phase == ViewState.Phase.DOWNLOADING || s.phase == ViewState.Phase.CHECKING_FILE) View.VISIBLE else View.GONE
        }

        val error = s.error
        errorText.visibility = if (error != null) View.VISIBLE else View.GONE
        if (error != null) {
            errorText.text = error.message
            // The stable code in brackets lets CI tell the errors apart; TalkBack still reads the sentence first.
            errorText.contentDescription = "${error.message} [${error.code}]"
            if (error is UpdateError.NoPermission) (permissionText.parent as View).visibility = View.VISIBLE
        }
        infoText.visibility = if (s.info != null) View.VISIBLE else View.GONE
        infoText.text = s.info ?: ""

        checkButton.isEnabled = !s.checking && working == null
        checkButton.text = if (s.checking) "Checking…" else "Check again"

        // Android's install question waits until we are in front (Android blocks it from the background).
        val confirm = s.confirm
        if (confirm != null && resumed) {
            Engine.clearConfirm()
            try {
                startActivity(confirm)
            } catch (e: RuntimeException) {
                Engine.installFailed(UpdateError.InstallFailed("Android's install screen could not be opened"))
            }
        }
    }

    private fun renderApp(v: AppViews, s: ViewState, pkg: String, name: String, onPhone: Packages.OnPhone?) {
        val release = s.feed?.app(pkg)
        val installedLine = if (onPhone == null) "Installed: not installed"
        else "Installed: ${onPhone.versionName ?: "?"} (${onPhone.versionCode})"
        val newestLine = when {
            release != null -> "Newest: ${release.versionName} (${release.versionCode}), ${release.sizeMb}"
            s.checking -> "Newest: checking…"
            s.feed != null -> "Newest: not in this release"
            else -> "Newest: not known yet"
        }
        val newer = release != null && Checks.isNewer(release, onPhone?.versionCode)
        val upToDate = release != null && onPhone != null && !newer
        v.status.text = buildString {
            append(name).append('\n').append(installedLine).append('\n').append(newestLine)
            if (upToDate) append("\nUp to date")
        }
        v.notes.visibility = if (newer && release!!.notes.isNotEmpty()) View.VISIBLE else View.GONE
        if (newer) v.notes.text = release!!.notes.joinToString("\n") { "• $it" }
        v.button.visibility = if (newer && s.working == null) View.VISIBLE else View.GONE
        if (newer) v.button.text = if (onPhone == null) "Install $name ${release!!.versionName}" else "Update $name to ${release!!.versionName}"
    }

    private fun mb(bytes: Long): String = String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))

    // ---------- notification permission ----------

    /** Android 13+: ask once for notifications. If he says no, the Updater still works; it just cannot remind him. */
    private fun askNotificationsOnce() {
        if (Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val prefs = getSharedPreferences(Notifier.PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean("asked_notifications", false)) return
        prefs.edit().putBoolean("asked_notifications", true).apply()
        requestPermissions(arrayOf(NOTIFICATIONS), ASK_NOTIFICATIONS)
    }
}
