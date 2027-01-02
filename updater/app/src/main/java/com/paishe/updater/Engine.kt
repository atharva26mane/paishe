package com.paishe.updater

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.paishe.updater.logic.Cancel
import com.paishe.updater.logic.Checks
import com.paishe.updater.logic.Download
import com.paishe.updater.logic.Feed
import com.paishe.updater.logic.UpdateError
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

/** What the screen shows. One object, replaced as a whole, so the screen never sees half an update. */
data class ViewState(
    val feed: Feed? = null,
    val checking: Boolean = false,
    /** Package being downloaded or installed, or null. */
    val working: String? = null,
    val phase: Phase = Phase.IDLE,
    val done: Long = 0,
    val total: Long = 0,
    val error: UpdateError? = null,
    val info: String? = null,
    /** Android's "Do you want to install?" screen, waiting until our screen is in front to show it. */
    val confirm: Intent? = null,
) {
    enum class Phase { IDLE, DOWNLOADING, CHECKING_FILE, INSTALLING }
}

/**
 * The Updater's work: check the feed, and (only when he taps) download, check and hand over one APK.
 * Everything slow runs on one background thread, so two updates can never run at once.
 */
object Engine {
    private const val TAG = "PaisheUpdater"
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableListOf<(ViewState) -> Unit>()

    @Volatile var state = ViewState()
        private set

    @Volatile private var cancel: Cancel? = null

    /** The screen listens while it is visible. Always called on the main thread. */
    fun listen(l: (ViewState) -> Unit) {
        listeners.add(l)
        l(state)
    }

    fun stopListening(l: (ViewState) -> Unit) {
        listeners.remove(l)
    }

    @Synchronized
    private fun set(change: (ViewState) -> ViewState) {
        state = change(state)
        val now = state
        main.post { listeners.toList().forEach { it(now) } }
    }

    fun clearConfirm() = set { it.copy(confirm = null) }

    /** Reads latest.json again. Ignored while an update is running (the feed it uses must not change under it). */
    fun check(context: Context) {
        val app = context.applicationContext
        if (state.working != null || state.checking) return
        set { it.copy(checking = true, error = null, info = null) }
        worker.execute {
            try {
                if (Sources.CHECKS_NETWORK && !Packages.online(app)) throw UpdateError.NoInternet
                val feed = Sources.make(app).feed()
                set { it.copy(feed = feed, checking = false) }
            } catch (e: UpdateError) {
                set { it.copy(checking = false, error = e) }
            } catch (e: RuntimeException) {
                Log.e(TAG, "check", e)
                set { it.copy(checking = false, error = UpdateError.Site) }
            }
        }
    }

    fun cancel() {
        cancel?.cancel()
    }

    /** He tapped Update (or Install) for [pkg]. */
    fun update(context: Context, pkg: String) {
        val app = context.applicationContext
        if (state.working != null) return
        val token = Cancel()
        cancel = token
        set { it.copy(working = pkg, phase = ViewState.Phase.DOWNLOADING, done = 0, total = 0, error = null, info = null) }
        worker.execute {
            val folder = File(app.cacheDir, "update")
            try {
                downloadCheckInstall(app, pkg, folder, token)
                // Handed over: Android answers through InstallReceiver.
                set { it.copy(phase = ViewState.Phase.INSTALLING) }
            } catch (e: UpdateError) {
                folder.deleteRecursively()
                set { it.copy(working = null, phase = ViewState.Phase.IDLE, error = e) }
            } catch (e: Exception) {
                Log.e(TAG, "update", e)
                folder.deleteRecursively()
                set { it.copy(working = null, phase = ViewState.Phase.IDLE, error = UpdateError.InstallFailed(e.message)) }
            } finally {
                cancel = null
            }
        }
    }

    private fun downloadCheckInstall(app: Context, pkg: String, folder: File, token: Cancel) {
        if (!Packages.canCheckKeys) throw UpdateError.OldAndroid
        if (!app.packageManager.canRequestPackageInstalls()) throw UpdateError.NoPermission
        val feed = state.feed ?: Sources.make(app).feed().also { f -> set { it.copy(feed = f) } }
        val release = feed.app(pkg) ?: throw UpdateError.NotNewer
        val before = Packages.onPhone(app, pkg)
        // The Updater itself is always installed; only Paishe may be installed fresh.
        if (before == null && pkg != Feed.PAISHE) throw UpdateError.NotNewer
        if (!Checks.isNewer(release, before?.versionCode)) throw UpdateError.NotNewer
        // No point downloading 35 MB while Paishe is busy; asked again right before installing.
        if (pkg == Feed.PAISHE && before != null) Packages.checkPaisheNotBusy(app)

        folder.deleteRecursively()
        folder.mkdirs()
        if (!Download.hasSpace(folder.usableSpace, release.size)) throw UpdateError.NoSpace
        if (Sources.CHECKS_NETWORK && !Packages.online(app)) throw UpdateError.NoInternet

        val file = File(folder, "$pkg.apk")
        Sources.make(app).download(release, file, token) { done, total ->
            set { it.copy(done = done, total = total) }
        }
        set { it.copy(phase = ViewState.Phase.CHECKING_FILE) }
        if (token.isCancelled) throw UpdateError.Cancelled

        // Contract checks 3-5, against the phone as it is now.
        val own = Packages.onPhone(app, app.packageName)?.signers.orEmpty()
        val now = Packages.onPhone(app, pkg)
        Checks.verifyApk(release, Packages.apkFacts(app, file), now?.toInstalled(), own)
        if (token.isCancelled) throw UpdateError.Cancelled

        handOver(app, pkg, file, checkBusy = pkg == Feed.PAISHE && now != null, token = token)
        folder.deleteRecursively()
    }

    /** Gives the checked APK to Android's installer. Android checks the key and version again itself. */
    private fun handOver(app: Context, pkg: String, file: File, checkBusy: Boolean, token: Cancel) {
        val installer = app.packageManager.packageInstaller
        // A session left from an earlier try (app killed meanwhile) would only be in the way.
        for (old in installer.mySessions) {
            try {
                installer.abandonSession(old.sessionId)
            } catch (e: SecurityException) {
                Log.w(TAG, "old session", e)
            }
        }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(pkg)
        params.setSize(file.length())
        if (Build.VERSION.SDK_INT >= 31) {
            // Android still asks him whenever it must (first install, or when we did not install it before).
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = try {
            installer.createSession(params)
        } catch (e: IOException) {
            throw UpdateError.InstallFailed(e.message)
        }
        val session = installer.openSession(id)
        var committed = false
        try {
            try {
                session.openWrite("update.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
            } catch (e: IOException) {
                val text = e.message.orEmpty()
                throw if (text.contains("ENOSPC") || text.contains("space", ignoreCase = true)) UpdateError.NoSpace
                else UpdateError.InstallFailed(e.message)
            }
            // Contract: ask Paishe right before committing, so a popup that opened during the download still stops it.
            if (checkBusy) Packages.checkPaisheNotBusy(app)
            if (token.isCancelled) throw UpdateError.Cancelled
            session.commit(resultSender(app, id, pkg))
            committed = true
        } finally {
            if (!committed) {
                try {
                    session.abandon()
                } catch (e: RuntimeException) {
                    Log.w(TAG, "abandon", e)
                }
            }
            session.close()
        }
    }

    /** Android fills in the result, so the PendingIntent must be mutable; it is explicit, so only our receiver gets it. */
    private fun resultSender(app: Context, id: Int, pkg: String): android.content.IntentSender {
        val intent = Intent(app, InstallReceiver::class.java)
            .setAction(InstallReceiver.ACTION)
            .putExtra(InstallReceiver.EXTRA_PKG, pkg)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(app, id, intent, flags).intentSender
    }

    // ---- Answers from Android's installer (InstallReceiver) ----

    fun askUser(confirm: Intent) = set { it.copy(confirm = confirm) }

    fun installed(pkg: String) = set {
        val name = if (pkg == Feed.PAISHE) "Paishe" else "Paishe Updater"
        it.copy(working = null, phase = ViewState.Phase.IDLE, confirm = null, error = null, info = "$name is updated.")
    }

    fun installFailed(error: UpdateError) =
        set { it.copy(working = null, phase = ViewState.Phase.IDLE, confirm = null, error = error) }

    /**
     * The screen came back. If we think Android is installing but no session of ours is left, the answer was lost
     * (for example the app was killed): stop showing "Installing".
     */
    fun resync(context: Context) {
        val s = state
        if (s.phase == ViewState.Phase.INSTALLING && s.confirm == null &&
            context.packageManager.packageInstaller.mySessions.isEmpty()
        ) {
            set { it.copy(working = null, phase = ViewState.Phase.IDLE) }
        }
    }
}
