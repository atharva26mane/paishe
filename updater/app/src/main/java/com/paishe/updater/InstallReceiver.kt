package com.paishe.updater

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import com.paishe.updater.logic.InstallOutcome
import com.paishe.updater.logic.InstallResult
import com.paishe.updater.logic.UpdateError

/** Android's installer answers here (only through our own PendingIntent: the receiver is not exported). */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val pkg = intent.getStringExtra(EXTRA_PKG) ?: return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        Log.i("PaisheUpdater", "install $pkg: status $status $message")
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            // Android wants his yes. The screen shows Android's question as soon as it is in front.
            val confirm = confirmIntent(intent)
            if (confirm == null) Engine.installFailed(UpdateError.InstallFailed(message)) else Engine.askUser(confirm)
            return
        }
        val error = InstallResult.error(outcome(status), message)
        if (error == null) {
            Engine.installed(pkg)
            Notifier.clear(context)
        } else {
            Engine.installFailed(error)
        }
        // The downloaded copy is not needed in any case.
        java.io.File(context.cacheDir, "update").deleteRecursively()
    }

    private fun outcome(status: Int): InstallOutcome = when (status) {
        PackageInstaller.STATUS_SUCCESS -> InstallOutcome.SUCCESS
        PackageInstaller.STATUS_FAILURE_ABORTED -> InstallOutcome.ABORTED
        PackageInstaller.STATUS_FAILURE_BLOCKED -> InstallOutcome.BLOCKED
        PackageInstaller.STATUS_FAILURE_INVALID -> InstallOutcome.INVALID
        PackageInstaller.STATUS_FAILURE_CONFLICT -> InstallOutcome.CONFLICT
        PackageInstaller.STATUS_FAILURE_STORAGE -> InstallOutcome.STORAGE
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> InstallOutcome.INCOMPATIBLE
        // Constant from API 34; the number is copied in at compile time, so this is safe on older phones.
        PackageInstaller.STATUS_FAILURE_TIMEOUT -> InstallOutcome.TIMEOUT
        else -> InstallOutcome.OTHER
    }

    @Suppress("DEPRECATION")
    private fun confirmIntent(intent: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        else intent.getParcelableExtra(Intent.EXTRA_INTENT)

    companion object {
        const val ACTION = "com.paishe.updater.INSTALL_RESULT"
        const val EXTRA_PKG = "pkg"
    }
}
