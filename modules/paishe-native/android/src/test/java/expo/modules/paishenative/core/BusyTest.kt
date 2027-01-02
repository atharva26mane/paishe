package expo.modules.paishenative.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BusyTest {
  @Before @After
  fun clean() = Busy.reset()

  @Test
  fun `nothing running is not busy`() {
    assertEquals(Busy.Status(false, null), Busy.status())
  }

  @Test
  fun `work counts from begin to end, also when it fails`() {
    Busy.during(Busy.SCAN) { assertEquals(Busy.Status(true, "scan"), Busy.status()) }
    assertFalse(Busy.status().busy)
    try {
      Busy.during(Busy.RESTORE) { throw IllegalStateException("boom") }
    } catch (_: IllegalStateException) {
    }
    assertFalse("a failed restore must not stay busy", Busy.status().busy)
  }

  @Test
  fun `two at once of the same kind stay busy until both end`() {
    Busy.begin(Busy.IMPORT)
    Busy.begin(Busy.IMPORT)
    Busy.end(Busy.IMPORT)
    assertEquals("import", Busy.status().reason)
    Busy.end(Busy.IMPORT)
    assertNull(Busy.status().reason)
  }

  @Test
  fun `an extra end never hides a later begin`() {
    Busy.end(Busy.SCAN)
    Busy.end(Busy.SCAN)
    Busy.begin(Busy.SCAN)
    assertTrue(Busy.status().busy)
  }

  @Test
  fun `popup is on or off, and comes first`() {
    Busy.begin(Busy.SCAN)
    Busy.setPopup(true)
    Busy.setPopup(true)
    assertEquals("popup", Busy.status().reason)
    Busy.setPopup(false)
    assertEquals("scan", Busy.status().reason)
    Busy.end(Busy.SCAN)
    assertFalse(Busy.status().busy)
  }

  @Test
  fun `only the four known reasons`() {
    assertEquals(setOf("popup", "scan", "import", "restore"), Busy.REASONS.toSet())
    try {
      Busy.begin("other")
      throw AssertionError("should refuse")
    } catch (_: IllegalArgumentException) {
    }
  }
}
