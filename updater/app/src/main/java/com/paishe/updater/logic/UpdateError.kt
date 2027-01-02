package com.paishe.updater.logic

/**
 * Every way an update can go wrong, each with a stable [code] (read by CI from the screen) and the plain English
 * [message] he sees. Thrown as an exception so any step can stop the whole update at once.
 */
sealed class UpdateError(val code: String, override val message: String) : Exception(message) {
    object NoInternet : UpdateError("no_internet", "No internet")
    object TooSlow : UpdateError("too_slow", "The connection is too slow or stopped answering. Try again.")
    object NoSpace : UpdateError("no_space", "Not enough space")
    object Cancelled : UpdateError("cancelled", "Cancelled")
    object DownloadCut : UpdateError("download_cut", "The download was cut off. Nothing was installed. Try again.")
    object BadFile : UpdateError("bad_file", "The downloaded file is not right, nothing was installed")
    object WrongKey : UpdateError("wrong_key", "Signed with a different key, refused")
    object NotNewer : UpdateError("not_newer", "This version is not newer")
    object BadInfo : UpdateError("bad_info", "GitHub could not be reached or sent something unexpected (bad update info)")
    object Site : UpdateError("site", "GitHub could not be reached or sent something unexpected")
    object NotAllowed : UpdateError("not_allowed", "GitHub could not be reached or sent something unexpected (address not allowed)")
    object OldAndroid : UpdateError("old_android", "This phone's Android is too old for a safe update check (Android 9 or newer is needed)")
    object NoPermission : UpdateError("no_install_permission", "Paishe Updater is not allowed to install apps yet")
    class Busy(reason: String?) : UpdateError("busy", "Paishe is busy (${busyText(reason)}). Try again when it finishes.")
    class InstallFailed(detail: String?) :
        UpdateError("install_failed", "Android could not install it" + (detail?.takeIf { it.isNotBlank() }?.let { ": ${it.take(200)}" } ?: ""))

    companion object {
        /** The reasons Paishe's status provider may give (contract), in words. */
        fun busyText(reason: String?): String = when (reason) {
            "popup" -> "a payment popup is open"
            "scan" -> "an SMS scan is running"
            "import" -> "a statement import is running"
            "restore" -> "a backup restore is running"
            else -> "working"
        }
    }
}
