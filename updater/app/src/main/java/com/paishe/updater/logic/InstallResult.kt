package com.paishe.updater.logic

/** What Android's PackageInstaller answered, in our own words (the Android receiver maps its constants to these). */
enum class InstallOutcome { SUCCESS, ABORTED, BLOCKED, INVALID, CONFLICT, STORAGE, INCOMPATIBLE, TIMEOUT, OTHER }

object InstallResult {
    /** Null for success; otherwise the error to show. [message] is Android's own status text (may be null). */
    fun error(outcome: InstallOutcome, message: String?): UpdateError? = when (outcome) {
        InstallOutcome.SUCCESS -> null
        // He pressed Cancel (or Back) on Android's question.
        InstallOutcome.ABORTED -> UpdateError.Cancelled
        // Android's "update incompatible": the installed app has another key.
        InstallOutcome.CONFLICT -> UpdateError.WrongKey
        InstallOutcome.STORAGE -> UpdateError.NoSpace
        InstallOutcome.INVALID -> UpdateError.BadFile
        // Covers "version downgrade" and "wrong CPU type / too new Android"; only the first is ours to name.
        InstallOutcome.INCOMPATIBLE ->
            if (message?.contains("DOWNGRADE", ignoreCase = true) == true) UpdateError.NotNewer
            else UpdateError.InstallFailed("not compatible with this phone" + (message?.let { " ($it)" } ?: ""))
        InstallOutcome.BLOCKED, InstallOutcome.TIMEOUT, InstallOutcome.OTHER -> UpdateError.InstallFailed(message)
    }
}
