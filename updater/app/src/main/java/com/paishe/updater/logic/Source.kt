package com.paishe.updater.logic

import java.io.File

/** Where the feed and APKs come from: the network in real builds, a test folder in the e2e build only. */
interface Source {
    /** The raw latest.json text. Throws [UpdateError]. */
    fun feedText(): String

    /** Downloads [app]'s APK into [file], size and SHA-256 checked. Throws [UpdateError]; the file is gone then. */
    fun download(app: AppRelease, file: File, cancel: Cancel, progress: (done: Long, total: Long) -> Unit)

    fun feed(): Feed = Feed.parse(feedText())
}

class NetworkSource(private val http: SafeHttp) : Source {
    override fun feedText(): String = http.text(Feed.FEED_URL, Feed.MAX_FEED_BYTES)

    override fun download(app: AppRelease, file: File, cancel: Cancel, progress: (Long, Long) -> Unit) =
        http.download(app, file, cancel, progress)
}
