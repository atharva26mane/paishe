package com.paishe.updater.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ChecksTest {
    private val oldKey = "old debug cert".toByteArray()
    private val newKey = "new private cert".toByteArray()
    private val otherKey = "someone else".toByteArray()
    private val app = AppRelease(Feed.PAISHE, 1000, "0.10.0", "https://x", 200_000, TestFeeds.SHA, emptyList())

    private fun facts(pkg: String? = Feed.PAISHE, code: Long = 1000, signers: List<ByteArray> = listOf(newKey), history: List<ByteArray> = emptyList()) =
        ApkFacts(pkg, code, signers, history)

    @Test fun rotatedPaisheOverOldDebugKeyIsAccepted() {
        Checks.verifyApk(app, facts(history = listOf(oldKey, newKey)), Installed(901, listOf(oldKey)), listOf(newKey))
    }

    @Test fun sameKeyUpdateIsAccepted() {
        Checks.verifyApk(app, facts(), Installed(999, listOf(newKey)), listOf(newKey))
        Checks.verifyApk(app, facts(), null, listOf(newKey)) // fresh install
    }

    @Test fun oldKeyOnlyApkIsRefused() {
        // An APK signed only with the public debug key: anyone could make one.
        assertThrows(UpdateError.WrongKey::class.java) {
            Checks.verifyApk(app, facts(signers = listOf(oldKey)), Installed(901, listOf(oldKey)), listOf(newKey))
        }
    }

    @Test fun otherKeysAreRefused() {
        assertThrows(UpdateError.WrongKey::class.java) { Checks.verifyApk(app, facts(signers = listOf(otherKey)), null, listOf(newKey)) }
        // Right key, but the phone has a third key that is not in the lineage.
        assertThrows(UpdateError.WrongKey::class.java) {
            Checks.verifyApk(app, facts(history = listOf(oldKey, newKey)), Installed(901, listOf(otherKey)), listOf(newKey))
        }
        assertThrows(UpdateError.WrongKey::class.java) { Checks.verifyApk(app, facts(signers = emptyList()), null, listOf(newKey)) }
        assertThrows(UpdateError.WrongKey::class.java) { Checks.verifyApk(app, facts(), null, emptyList()) }
        assertThrows(UpdateError.WrongKey::class.java) { Checks.verifyApk(app, facts(), Installed(1, emptyList()), listOf(newKey)) }
    }

    @Test fun packageAndVersionMustMatch() {
        assertThrows(UpdateError.BadFile::class.java) { Checks.verifyApk(app, null, null, listOf(newKey)) }
        assertThrows(UpdateError.BadFile::class.java) { Checks.verifyApk(app, facts(pkg = "com.evil"), null, listOf(newKey)) }
        assertThrows(UpdateError.BadFile::class.java) { Checks.verifyApk(app, facts(code = 1001), null, listOf(newKey)) }
    }

    @Test fun olderOrSameVersionIsRefused() {
        assertThrows(UpdateError.NotNewer::class.java) { Checks.verifyApk(app, facts(), Installed(1000, listOf(newKey)), listOf(newKey)) }
        assertThrows(UpdateError.NotNewer::class.java) { Checks.verifyApk(app, facts(), Installed(2000, listOf(newKey)), listOf(newKey)) }
        assertEquals(true, Checks.isNewer(app, null))
        assertEquals(true, Checks.isNewer(app, 901))
        assertEquals(false, Checks.isNewer(app, 1000))
    }

    @Test fun spaceNeedsAMargin() {
        assertEquals(true, Download.hasSpace(100L + Download.SPACE_MARGIN, 100))
        assertEquals(false, Download.hasSpace(99L + Download.SPACE_MARGIN, 100))
    }

    @Test fun busyMessages() {
        assertEquals("Paishe is busy (a payment popup is open). Try again when it finishes.", UpdateError.Busy("popup").message)
        assertEquals("Paishe is busy (working). Try again when it finishes.", UpdateError.Busy(null).message)
    }
}

class InstallResultTest {
    @Test fun mapsAndroidAnswers() {
        assertEquals(null, InstallResult.error(InstallOutcome.SUCCESS, null))
        assertEquals(UpdateError.Cancelled, InstallResult.error(InstallOutcome.ABORTED, null))
        assertEquals(UpdateError.WrongKey, InstallResult.error(InstallOutcome.CONFLICT, "INSTALL_FAILED_UPDATE_INCOMPATIBLE"))
        assertEquals(UpdateError.NoSpace, InstallResult.error(InstallOutcome.STORAGE, null))
        assertEquals(UpdateError.BadFile, InstallResult.error(InstallOutcome.INVALID, null))
        assertEquals(UpdateError.NotNewer, InstallResult.error(InstallOutcome.INCOMPATIBLE, "INSTALL_FAILED_VERSION_DOWNGRADE"))
        assertEquals("install_failed", InstallResult.error(InstallOutcome.INCOMPATIBLE, "INSTALL_FAILED_NO_MATCHING_ABIS")!!.code)
        assertEquals("Android could not install it: blocked", InstallResult.error(InstallOutcome.BLOCKED, "blocked")!!.message)
    }
}
