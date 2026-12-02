package com.jay.fxi.ui.settings

import com.jay.fxi.data.auth.AuthIdentityFence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S10-7 (design record `s10_7_design.agreed.record.r1.md` §4, §5 JVM): the free settings reach deletion only through the
 * coordinator. Without one bound (release until P3-i) the row, its divider and the Firebase retry are not there; with one,
 * the second confirmation reaches the coordinator start once, for the opened owner, and never the in-process path. The premium
 * settings are unchanged.
 */
class SettingsDeletionDecisionTest {
    private val owner = AuthIdentityFence("uid-a", 1)
    private val legacy = mutableListOf<Any?>()
    private val coordinated = mutableListOf<AuthIdentityFence>()
    private var invalid = 0

    private fun free(valid: Boolean) = SettingsDeletion.Coordinated(owner, stillValid = { valid }, onInvalid = { invalid++ })

    private fun confirm(deletion: SettingsDeletion, activity: android.app.Activity? = null) =
        confirmDeletion(deletion, activity, deleteLegacy = { legacy += it }, startCoordinated = { coordinated += it; true })

    @Test fun `the free settings never show the permission row, even when the action is owed`() {
        assertFalse("free, owed", notificationRowShown(showNotificationRow = false, needsAction = true))
        assertFalse("free, not owed", notificationRowShown(showNotificationRow = false, needsAction = false))
        assertTrue("premium, owed", notificationRowShown(showNotificationRow = true, needsAction = true))
        assertFalse("premium, not owed", notificationRowShown(showNotificationRow = true, needsAction = false))
    }

    @Test fun `the free deletion row shows only where the coordinator is bound`() {
        assertFalse("release free settings", deletionRowShown(free(true), hasDeletionCoordinator = false))
        assertTrue("journey free settings", deletionRowShown(free(true), hasDeletionCoordinator = true))
    }

    @Test fun `the premium deletion row is unchanged with or without a coordinator`() {
        assertTrue(deletionRowShown(SettingsDeletion.Legacy, hasDeletionCoordinator = false))
        assertTrue(deletionRowShown(SettingsDeletion.Legacy, hasDeletionCoordinator = true))
    }

    @Test fun `the Firebase retry never shows for the free settings`() {
        assertFalse(legacyRetryShown(free(true), serverDeletedButFirebaseFailed = true))
        assertFalse(legacyRetryShown(free(true), serverDeletedButFirebaseFailed = false))
        assertTrue("premium keeps it", legacyRetryShown(SettingsDeletion.Legacy, serverDeletedButFirebaseFailed = true))
        assertFalse(legacyRetryShown(SettingsDeletion.Legacy, serverDeletedButFirebaseFailed = false))
    }

    @Test fun `the free second confirmation starts the coordinator once for the opened owner and never the in-process path`() {
        confirm(free(valid = true))
        assertEquals(listOf(owner), coordinated)
        assertEquals(emptyList<Any?>(), legacy)
        assertEquals(0, invalid)
    }

    @Test fun `a free second confirmation whose owner is no longer valid starts nothing and closes`() {
        confirm(free(valid = false))
        assertEquals(emptyList<AuthIdentityFence>(), coordinated)
        assertEquals(emptyList<Any?>(), legacy)
        assertEquals(1, invalid)
    }

    @Test fun `the premium second confirmation keeps the in-process path and never the free entry`() {
        confirm(SettingsDeletion.Legacy, activity = null)
        assertEquals("no activity, no call, as before", emptyList<Any?>(), legacy)
        assertEquals(emptyList<AuthIdentityFence>(), coordinated)
    }
}
