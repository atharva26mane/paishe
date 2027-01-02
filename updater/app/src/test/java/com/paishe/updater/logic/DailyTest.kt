package com.paishe.updater.logic

import com.paishe.updater.logic.TestFeeds.entry
import com.paishe.updater.logic.TestFeeds.feed
import com.paishe.updater.logic.TestFeeds.updaterEntry
import org.junit.Assert.assertEquals
import org.junit.Test

class DailyTest {
    private val f = Feed.parse(feed(entry(), updaterEntry(2)))

    @Test fun notifiesOncePerNewVersion() {
        val installed = mapOf(Feed.PAISHE to 901L, Feed.UPDATER to 1L)
        assertEquals(listOf(Feed.PAISHE, Feed.UPDATER), Daily.toNotify(f, installed, emptyMap()).map { it.pkg })
        // Told already about these exact versions: nothing.
        assertEquals(emptyList<String>(), Daily.toNotify(f, installed, mapOf(Feed.PAISHE to 1000L, Feed.UPDATER to 2L)).map { it.pkg })
        // Told about Paishe only.
        assertEquals(listOf(Feed.UPDATER), Daily.toNotify(f, installed, mapOf(Feed.PAISHE to 1000L)).map { it.pkg })
        assertEquals("Paishe 0.10.0, Paishe Updater 1.0.2", Daily.notificationText(Daily.toNotify(f, installed, emptyMap())))
    }

    @Test fun nothingWhenUpToDateOrNotInstalled() {
        assertEquals(emptyList<String>(), Daily.toNotify(f, mapOf(Feed.PAISHE to 1000L, Feed.UPDATER to 2L), emptyMap()).map { it.pkg })
        assertEquals(listOf(Feed.UPDATER), Daily.toNotify(f, mapOf(Feed.PAISHE to null, Feed.UPDATER to 1L), emptyMap()).map { it.pkg })
    }
}
