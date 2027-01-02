package com.paishe.updater.logic

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.security.MessageDigest

object Download {
    /** Room kept free besides the APK itself, so the phone never runs completely full. */
    const val SPACE_MARGIN = 10L * 1024 * 1024

    fun hasSpace(usableBytes: Long, size: Long): Boolean = usableBytes >= size + SPACE_MARGIN

    fun sha256Hex(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    /**
     * Copies [input] into [file] while counting and hashing. Stops as soon as there are more bytes than [size]
     * (contract check 1) and compares the SHA-256 at the end (check 2). On any problem the file is deleted and an
     * [UpdateError] is thrown, so a half or wrong file is never left for the installer.
     */
    fun copyVerified(
        input: InputStream,
        file: File,
        size: Long,
        sha256: String,
        cancel: Cancel?,
        progress: (done: Long, total: Long) -> Unit,
    ) {
        val digest = MessageDigest.getInstance("SHA-256")
        var done = 0L
        var ok = false
        try {
            file.parentFile?.mkdirs()
            val out = try {
                file.outputStream()
            } catch (e: IOException) {
                throw writeError(e)
            }
            out.use {
                val buf = ByteArray(64 * 1024)
                var lastTold = -1L
                while (true) {
                    if (cancel?.isCancelled == true) throw UpdateError.Cancelled
                    val n = try {
                        input.read(buf)
                    } catch (e: IOException) {
                        throw readError(e, cancel)
                    }
                    if (n < 0) break
                    done += n
                    if (done > size) throw UpdateError.BadFile
                    digest.update(buf, 0, n)
                    try {
                        out.write(buf, 0, n)
                    } catch (e: IOException) {
                        throw writeError(e)
                    }
                    // About every 1 % is enough for the screen.
                    if (done - lastTold >= size / 100 || done == size) {
                        lastTold = done
                        progress(done, size)
                    }
                }
                try {
                    out.flush()
                } catch (e: IOException) {
                    throw writeError(e)
                }
            }
            if (cancel?.isCancelled == true) throw UpdateError.Cancelled
            // Fewer bytes than announced: the connection ended early without an error.
            if (done < size) throw UpdateError.DownloadCut
            if (hex(digest.digest()) != sha256) throw UpdateError.BadFile
            ok = true
        } finally {
            if (!ok) file.delete()
        }
    }

    private fun readError(e: IOException, cancel: Cancel?): UpdateError = when {
        cancel?.isCancelled == true -> UpdateError.Cancelled
        e is SocketTimeoutException -> UpdateError.TooSlow
        // "Premature EOF", "unexpected end of stream", a reset connection...: the file came only partly.
        else -> UpdateError.DownloadCut
    }

    /** Writing to the phone failed. Nearly always a full disk (ENOSPC). */
    private fun writeError(e: IOException): UpdateError {
        val text = (e.message ?: "") + " " + (e.cause?.message ?: "")
        return if (text.contains("ENOSPC") || text.contains("No space", ignoreCase = true)) UpdateError.NoSpace
        else UpdateError.InstallFailed("could not save the file (${e.message})")
    }
}
