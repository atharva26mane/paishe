package com.paishe.updater.logic

import com.paishe.updater.logic.TestFeeds.entry
import com.paishe.updater.logic.TestFeeds.feed
import com.paishe.updater.logic.TestFeeds.updaterEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class FeedTest {
    @Test fun readsAGoodFeed() {
        val f = Feed.parse(feed(entry(), updaterEntry()))
        assertEquals("v0.10.0", f.tag)
        val p = f.app(Feed.PAISHE)!!
        assertEquals(1000L, p.versionCode)
        assertEquals("0.10.0", p.versionName)
        assertEquals(36_123_456L, p.size)
        assertEquals(listOf("Updates", "Fixes"), p.notes)
        assertEquals(1L, f.app(Feed.UPDATER)!!.versionCode)
        assertEquals("34.5 MB", p.sizeMb)
    }

    @Test fun onlyOneAppIsFine() {
        val f = Feed.parse(feed(updaterEntry()))
        assertNull(f.app(Feed.PAISHE))
    }

    @Test fun notesAreCutAndMissingNotesAreEmpty() {
        val long = "n".repeat(400)
        val f = Feed.parse(feed(entry(notes = "[\"$long\", \"   \"]")))
        assertEquals(listOf("n".repeat(300)), f.app(Feed.PAISHE)!!.notes)
        val noNotes = feed(entry()).replace(",\"notes\":[\"Updates\", \"  Fixes  \"]", "")
        assertEquals(emptyList<String>(), Feed.parse(noNotes).app(Feed.PAISHE)!!.notes)
    }

    private fun bad(text: String) {
        assertThrows(text, UpdateError.BadInfo::class.java) { Feed.parse(text) }
    }

    @Test fun refusesAnythingWrong() {
        bad("not json")
        bad("[]")
        bad(feed(entry(), schema = 2))
        bad(feed(entry(), schema = "\"1\""))
        bad(feed())
        bad(feed(entry(), entry()))
        bad(feed(entry(pkg = "com.evil.app")))
        bad(feed(entry(code = 0)))
        bad(feed(entry(code = "\"1000\"")))
        bad(feed(entry(code = 1.5)))
        bad(feed(entry(code = 99_999_999_999L)))
        bad(feed(entry(name = "\"\"")))
        bad(feed(entry(name = "\"" + "x".repeat(41) + "\"")))
        bad(feed(entry(name = "5")))
        bad(feed(entry(sha = "ABCDEF" + TestFeeds.SHA.drop(6))))
        bad(feed(entry(sha = TestFeeds.SHA.drop(1))))
        bad(feed(entry(size = 99_999)))
        bad(feed(entry(size = 150L * 1024 * 1024 + 1)))
        bad(feed(updaterEntry().replace("1234567", (30L * 1024 * 1024 + 1).toString())))
        bad(feed(entry(notes = "[1]")))
        bad(feed(entry(notes = "\"text\"")))
        bad(feed(entry(notes = (1..21).joinToString(",", "[", "]") { "\"n$it\"" })))
        bad("{\"schema\":1,\"apps\":[" + entry() + "],\"pad\":\"" + "x".repeat(70_000) + "\"}")
    }

    @Test fun apkAddressRule() {
        val good = "https://github.com/atharva26mane/paishe/releases/download/v0.10.0/paishe-v0.10.0-arm64.apk"
        assertEquals(true, Feed.isApkAddress(good))
        for (a in listOf(
            "http://github.com/atharva26mane/paishe/releases/download/v0.10.0/a.apk",
            "https://github.com:8443/atharva26mane/paishe/releases/download/v0.10.0/a.apk",
            "https://evil.com/atharva26mane/paishe/releases/download/v0.10.0/a.apk",
            "https://github.com/atharva26mane/other/releases/download/v0.10.0/a.apk",
            "https://github.com/atharva26mane/paishe/releases/download/latest/a.apk",
            "https://github.com/atharva26mane/paishe/releases/download/v0.10.0/a.zip",
            "https://github.com/atharva26mane/paishe/releases/download/v0.10.0/x/a.apk",
            "https://github.com/atharva26mane/paishe/releases/download/v0.10.0/a.apk?x=1",
            "https://user@github.com/atharva26mane/paishe/releases/download/v0.10.0/a.apk",
        )) {
            assertEquals(a, false, Feed.isApkAddress(a))
            bad(feed(entry(apk = a)))
        }
    }
}
