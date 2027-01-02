package com.paishe.updater.e2e

import com.paishe.updater.logic.AppRelease
import com.paishe.updater.logic.Cancel
import com.paishe.updater.logic.Download
import com.paishe.updater.logic.Feed
import com.paishe.updater.logic.Source
import com.paishe.updater.logic.UpdateError
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream

/**
 * ONLY in the "e2e" build type (this file is in src/e2e, so release APKs do not contain it).
 *
 * Reads latest.json and APKs from a folder instead of GitHub, so CI can put a wrong file, a file with another key,
 * an older version and so on in front of the Updater on an emulator (adb shell run-as com.paishe.updater ...).
 * The apk address https://github.com/atharva26mane/paishe/releases/download/vX/name.apk maps to [dir]/name.apk.
 *
 * Switch files in [dir]: "offline" = every fetch fails as No internet; "cut" = the copy stops halfway;
 * "slow" = the copy takes about 20 seconds (so CI can open Paishe's popup while a download is running).
 * Every other check (size, SHA-256, package, version, signer, Paishe busy) runs exactly as in release.
 */
class FolderSource(private val dir: File) : Source {
    override fun feedText(): String {
        if (File(dir, "offline").exists()) throw UpdateError.NoInternet
        val file = File(dir, "latest.json")
        if (!file.isFile) throw UpdateError.Site
        if (file.length() > Feed.MAX_FEED_BYTES) throw UpdateError.BadInfo
        return file.readText(Charsets.UTF_8)
    }

    override fun download(app: AppRelease, file: File, cancel: Cancel, progress: (Long, Long) -> Unit) {
        if (File(dir, "offline").exists()) throw UpdateError.NoInternet
        val local = localFile(app.apk) ?: throw UpdateError.NotAllowed
        if (!local.isFile) throw UpdateError.Site
        val raw: InputStream = local.inputStream()
        val cut: InputStream = if (File(dir, "cut").exists()) CutHalfway(raw, local.length() / 2) else raw
        val input = if (File(dir, "slow").exists()) Slow(cut, local.length()) else cut
        input.use { Download.copyVerified(it, file, app.size, app.sha256, cancel, progress) }
    }

    /** Only addresses that already pass the contract's apk rule; the last part is the file name in [dir]. */
    fun localFile(apk: String): File? {
        if (!Feed.isApkAddress(apk)) return null
        val name = apk.substringAfterLast('/')
        return File(dir, name)
    }

    /** Behaves like a slow connection: the whole file takes about 20 seconds. */
    private class Slow(inner: InputStream, private val total: Long) : FilterInputStream(inner) {
        private var count = 0L
        private val start = System.nanoTime()

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, minOf(len, 64 * 1024))
            if (n > 0) {
                count += n
                val due = (20_000L * count / maxOf(total, 1L)) - (System.nanoTime() - start) / 1_000_000L
                if (due > 0) Thread.sleep(due)
            }
            return n
        }
    }

    /** Behaves like a connection that breaks after [limit] bytes. */
    private class CutHalfway(inner: InputStream, private val limit: Long) : FilterInputStream(inner) {
        private var count = 0L

        override fun read(): Int {
            if (count >= limit) throw IOException("e2e: connection cut")
            return super.read().also { if (it >= 0) count++ }
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (count >= limit) throw IOException("e2e: connection cut")
            val n = super.read(b, off, minOf(len.toLong(), limit - count).toInt())
            if (n > 0) count += n
            return n
        }
    }
}
