package com.paishe.updater.logic

import com.paishe.updater.e2e.FolderSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

/** The e2e-only source (src/e2e) that CI uses on the emulator. */
class FolderSourceTest {
    @get:Rule val tmp = TemporaryFolder()

    private val data = Random(3).nextBytes(200_000)
    private val apkUrl = "https://github.com/atharva26mane/paishe/releases/download/v0.10.0/p.apk"
    private fun app() = AppRelease(Feed.PAISHE, 1000, "0.10.0", apkUrl, data.size.toLong(), Download.sha256Hex(data), emptyList())

    private fun setup(): Pair<File, FolderSource> {
        val dir = tmp.newFolder("e2e-feed")
        File(dir, "latest.json").writeText(TestFeeds.feed(TestFeeds.entry()))
        File(dir, "p.apk").writeBytes(data)
        return dir to FolderSource(dir)
    }

    @Test fun readsFeedAndApk() {
        val (_, src) = setup()
        assertEquals(1000L, src.feed().app(Feed.PAISHE)!!.versionCode)
        val out = File(tmp.root, "out.apk")
        src.download(app(), out, Cancel()) { _, _ -> }
        assertArrayEquals(data, out.readBytes())
    }

    @Test fun offlineSwitch() {
        val (dir, src) = setup()
        File(dir, "offline").writeText("")
        assertThrows(UpdateError.NoInternet::class.java) { src.feedText() }
        assertThrows(UpdateError.NoInternet::class.java) { src.download(app(), File(tmp.root, "o.apk"), Cancel()) { _, _ -> } }
    }

    @Test fun cutSwitch() {
        val (dir, src) = setup()
        File(dir, "cut").writeText("")
        val out = File(tmp.root, "out.apk")
        assertThrows(UpdateError.DownloadCut::class.java) { src.download(app(), out, Cancel()) { _, _ -> } }
        assertFalse(out.exists())
    }

    @Test fun onlyContractAddressesMap() {
        val (dir, src) = setup()
        assertEquals(File(dir, "p.apk"), src.localFile(apkUrl))
        assertNull(src.localFile("https://github.com/atharva26mane/paishe/releases/download/v0.10.0/../../x.apk"))
        assertNull(src.localFile("file:///etc/passwd.apk"))
    }

    @Test fun missingFeedIsSite() {
        val src = FolderSource(tmp.newFolder("empty"))
        assertThrows(UpdateError.Site::class.java) { src.feedText() }
    }
}
