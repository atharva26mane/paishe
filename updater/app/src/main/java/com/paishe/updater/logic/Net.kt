package com.paishe.updater.logic

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URISyntaxException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lets the screen stop a running download from another thread. Cancelling also closes the open connection, so a read
 * that is waiting for the network ends at once instead of after the read timeout.
 */
class Cancel {
    private val flag = AtomicBoolean(false)
    @Volatile var connection: HttpURLConnection? = null

    val isCancelled: Boolean get() = flag.get()

    fun cancel() {
        flag.set(true)
        try {
            connection?.disconnect()
        } catch (e: RuntimeException) {
            // Closing from another thread can throw on some network stacks. The flag is what counts.
        }
    }
}

/**
 * Plain GET requests under the contract's network rules: only allowed addresses, redirects followed by hand (at most
 * five, each one checked again), no cookies, no log-in, no compression (so byte counts are the real file size).
 *
 * The checks ([startAllowed], [redirectAllowed]) and [open] can be swapped only so the unit tests can use a local
 * plain-HTTP server. The app always uses the defaults.
 */
class SafeHttp(
    private val userAgent: String,
    private val startAllowed: (URI) -> Boolean = Rules::isAllowedStart,
    private val redirectAllowed: (URI) -> Boolean = Rules::isAllowedRedirect,
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 30_000,
    private val open: (URI) -> HttpURLConnection = { it.toURL().openConnection() as HttpURLConnection },
) {
    /**
     * Opens [url], follows allowed redirects, and hands the final 200 answer to [use]. Every network problem before
     * [use] runs becomes an [UpdateError]; [use] maps its own problems.
     */
    fun <T> get(url: String, accept: String, cancel: Cancel?, use: (HttpURLConnection, InputStream) -> T): T {
        var address = parse(url)?.takeIf(startAllowed) ?: throw UpdateError.NotAllowed
        repeat(MAX_REDIRECTS + 1) {
            if (cancel?.isCancelled == true) throw UpdateError.Cancelled
            val connection = try {
                open(address)
            } catch (e: IOException) {
                throw networkError(e, cancel)
            }
            cancel?.connection = connection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = connectTimeoutMs
                connection.readTimeout = readTimeoutMs
                connection.useCaches = false
                connection.requestMethod = "GET"
                connection.setRequestProperty("User-Agent", userAgent)
                connection.setRequestProperty("Accept", accept)
                connection.setRequestProperty("Accept-Encoding", "identity")
                val status = try {
                    connection.responseCode
                } catch (e: IOException) {
                    throw networkError(e, cancel)
                }
                if (status in REDIRECTS) {
                    val target = connection.getHeaderField("Location") ?: throw UpdateError.Site
                    address = resolve(address, target)?.takeIf(redirectAllowed) ?: throw UpdateError.NotAllowed
                } else {
                    if (status != 200) throw UpdateError.Site
                    val body = try {
                        connection.inputStream
                    } catch (e: IOException) {
                        throw networkError(e, cancel)
                    }
                    try {
                        return body.use { use(connection, it) }
                    } catch (e: IOException) {
                        throw networkError(e, cancel)
                    }
                }
            } finally {
                cancel?.connection = null
                connection.disconnect()
            }
        }
        // Sent around more than five times: GitHub never does that.
        throw UpdateError.Site
    }

    /** A small text answer (latest.json), at most [maxBytes]. */
    fun text(url: String, maxBytes: Long, cancel: Cancel? = null): String = get(url, "application/json", cancel) { connection, body ->
        if (connection.contentLengthLong > maxBytes) throw UpdateError.BadInfo
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        try {
            while (true) {
                val n = body.read(buf)
                if (n < 0) break
                if (out.size() + n > maxBytes) throw UpdateError.BadInfo
                out.write(buf, 0, n)
            }
        } catch (e: IOException) {
            throw networkError(e, cancel)
        }
        String(out.toByteArray(), Charsets.UTF_8)
    }

    /** Downloads an APK into [file] and checks size and SHA-256 on the way (see [Download.copyVerified]). */
    fun download(app: AppRelease, file: java.io.File, cancel: Cancel, progress: (done: Long, total: Long) -> Unit) {
        get(app.apk, "application/vnd.android.package-archive, */*", cancel) { connection, body ->
            // The server says up front that it is bigger than latest.json announced: not our file.
            if (connection.contentLengthLong > app.size) throw UpdateError.BadFile
            Download.copyVerified(body, file, app.size, app.sha256, cancel, progress)
        }
    }

    private fun parse(url: String): URI? = try {
        URI(url)
    } catch (e: URISyntaxException) {
        null
    }

    private fun resolve(from: URI, target: String): URI? = try {
        from.resolve(URI(target))
    } catch (e: URISyntaxException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    companion object {
        const val MAX_REDIRECTS = 5
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)

        /** What a failed connection means for him. */
        fun networkError(e: IOException, cancel: Cancel?): UpdateError = when {
            cancel?.isCancelled == true -> UpdateError.Cancelled
            e is UnknownHostException || e is ConnectException || e is NoRouteToHostException -> UpdateError.NoInternet
            e is SocketTimeoutException -> UpdateError.TooSlow
            else -> UpdateError.Site
        }
    }
}
