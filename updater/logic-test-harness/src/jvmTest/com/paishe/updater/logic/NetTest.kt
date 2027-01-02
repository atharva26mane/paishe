package com.paishe.updater.logic

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.URI
import java.util.concurrent.Executors
import kotlin.random.Random

/**
 * The real network code against a local server. Plain HTTP on 127.0.0.1 is allowed here only through the swapped
 * checks; the app's own checks (RulesTest) allow HTTPS to GitHub only.
 */
class NetTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var server: HttpServer
    private var port = 0
    private val data = Random(7).nextBytes(300_000)
    private val sha = Download.sha256Hex(data)
    private val local: (URI) -> Boolean = { it.scheme == "http" && it.host == "127.0.0.1" }

    private fun http(read: Int = 5_000) = SafeHttp(
        "test", startAllowed = local, redirectAllowed = local, connectTimeoutMs = 2_000, readTimeoutMs = read,
        open = { it.toURL().openConnection(Proxy.NO_PROXY) as HttpURLConnection },
    )

    private fun url(path: String) = "http://127.0.0.1:$port$path"

    private fun app(path: String = "/file.apk", size: Long = data.size.toLong(), sum: String = sha) =
        AppRelease(Feed.PAISHE, 1000, "0.10.0", url(path), size, sum, emptyList())

    private fun send(x: HttpExchange, body: ByteArray, status: Int = 200) {
        x.sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
        if (body.isNotEmpty()) x.responseBody.use { it.write(body) } else x.close()
    }

    private fun redirect(x: HttpExchange, to: String) {
        x.responseHeaders.add("Location", to)
        x.sendResponseHeaders(302, -1)
        x.close()
    }

    @Before fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        port = server.address.port
        server.createContext("/file.apk") { send(it, data) }
        server.createContext("/feed.json") { send(it, "{\"schema\":1}".toByteArray()) }
        server.createContext("/big.json") { send(it, ByteArray(70_000) { 'x'.code.toByte() }) }
        server.createContext("/hop1") { redirect(it, "/hop2") }
        server.createContext("/hop2") { redirect(it, url("/file.apk")) }
        server.createContext("/loop") { redirect(it, "/loop") }
        server.createContext("/away") { redirect(it, "http://localhost:$port/file.apk") }
        server.createContext("/https-away") { redirect(it, "https://example.com/file.apk") }
        server.createContext("/missing") { send(it, ByteArray(0), 404) }
        server.createContext("/more") { send(it, data + ByteArray(10)) }
        server.createContext("/slow") {
            Thread.sleep(3_000)
            send(it, data)
        }
        server.createContext("/chunked-more") { x ->
            // No length announced up front: the Updater must stop by counting.
            x.sendResponseHeaders(200, 0)
            x.responseBody.use { it.write(data); it.write(ByteArray(100_000)) }
        }
        server.createContext("/check-headers") { x ->
            val ok = x.requestMethod == "GET" && x.requestHeaders.getFirst("Cookie") == null &&
                x.requestHeaders.getFirst("Authorization") == null && x.requestHeaders.getFirst("User-Agent") == "test"
            send(x, if (ok) "ok".toByteArray() else ByteArray(0), if (ok) 200 else 400)
        }
        server.start()
    }

    @After fun stop() {
        server.stop(0)
    }

    private fun target(): File = File(tmp.root, "update/x.apk")

    @Test fun normalDownload() {
        val file = target()
        var last = 0L
        http().download(app(), file, Cancel()) { done, total -> last = done; assertEquals(data.size.toLong(), total) }
        assertArrayEquals(data, file.readBytes())
        assertEquals(data.size.toLong(), last)
    }

    @Test fun followsAllowedRedirects() {
        val file = target()
        http().download(app("/hop1"), file, Cancel()) { _, _ -> }
        assertArrayEquals(data, file.readBytes())
    }

    @Test fun readsSmallText() {
        assertEquals("{\"schema\":1}", http().text(url("/feed.json"), Feed.MAX_FEED_BYTES))
        assertEquals("ok", http().text(url("/check-headers"), 100))
    }

    @Test fun tooBigTextIsBadInfo() {
        assertThrows(UpdateError.BadInfo::class.java) { http().text(url("/big.json"), Feed.MAX_FEED_BYTES) }
    }

    private fun fails(expected: Class<out UpdateError>, a: AppRelease, h: SafeHttp = http(), cancel: Cancel = Cancel()) {
        val file = target()
        assertThrows(expected) { h.download(a, file, cancel) { _, _ -> } }
        assertFalse("file must be deleted", file.exists())
    }

    @Test fun wrongSha() = fails(UpdateError.BadFile::class.java, app(sum = "0".repeat(64)))

    @Test fun biggerThanAnnounced() {
        fails(UpdateError.BadFile::class.java, app("/more")) // length header says more
        fails(UpdateError.BadFile::class.java, app("/chunked-more")) // counted while reading
    }

    @Test fun smallerThanAnnouncedIsCut() = fails(UpdateError.DownloadCut::class.java, app(size = data.size + 5L, sum = sha))

    @Test fun redirectToOtherHostIsRefused() {
        fails(UpdateError.NotAllowed::class.java, app("/away"))
        fails(UpdateError.NotAllowed::class.java, app("/https-away"))
    }

    @Test fun startAddressMustBeAllowed() {
        val h = SafeHttp("test") // real rules: plain HTTP to 127.0.0.1 is not GitHub
        fails(UpdateError.NotAllowed::class.java, app(), h)
    }

    @Test fun tooManyRedirects() = fails(UpdateError.Site::class.java, app("/loop"))

    @Test fun notFoundIsSite() = fails(UpdateError.Site::class.java, app("/missing"))

    @Test fun timeout() = fails(UpdateError.TooSlow::class.java, app("/slow"), http(read = 300))

    @Test fun noInternet() {
        val free = ServerSocket(0).use { it.localPort }
        val a = AppRelease(Feed.PAISHE, 1000, "x", "http://127.0.0.1:$free/file.apk", data.size.toLong(), sha, emptyList())
        fails(UpdateError.NoInternet::class.java, a)
        assertThrows(UpdateError.NoInternet::class.java) { http().text("http://127.0.0.1:$free/feed.json", 100) }
    }

    @Test fun cancelledWhileDownloading() {
        val file = target()
        val cancel = Cancel()
        assertThrows(UpdateError.Cancelled::class.java) {
            http().download(app(), file, cancel) { done, _ -> if (done > 0) cancel.cancel() }
        }
        assertFalse(file.exists())
    }

    @Test fun cancelledBeforeStart() {
        val cancel = Cancel().also { it.cancel() }
        fails(UpdateError.Cancelled::class.java, app(), cancel = cancel)
    }

    /** The server sends the headers for the whole file, then half of it, then hangs up. */
    @Test fun downloadCutMidway() {
        val raw = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        val t = Thread {
            raw.accept().use { s ->
                val input = s.getInputStream().bufferedReader()
                while (input.readLine()?.isNotEmpty() == true) { /* read request headers */ }
                val out = s.getOutputStream()
                out.write("HTTP/1.1 200 OK\r\nContent-Length: ${data.size}\r\nConnection: close\r\n\r\n".toByteArray())
                out.write(data, 0, data.size / 2)
                out.flush()
            }
        }
        t.start()
        val a = AppRelease(Feed.PAISHE, 1000, "x", "http://127.0.0.1:${raw.localPort}/file.apk", data.size.toLong(), sha, emptyList())
        fails(UpdateError.DownloadCut::class.java, a)
        t.join(5_000)
        raw.close()
    }

    @Test fun copyVerifiedChecksSizeAndSum() {
        val file = target()
        Download.copyVerified(data.inputStream(), file, data.size.toLong(), sha, null) { _, _ -> }
        assertTrue(file.exists())
        assertThrows(UpdateError.BadFile::class.java) {
            Download.copyVerified(data.inputStream(), file, data.size - 1L, sha, null) { _, _ -> }
        }
        assertFalse(file.exists())
    }
}
