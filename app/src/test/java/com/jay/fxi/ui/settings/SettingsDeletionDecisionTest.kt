package com.jay.fxi.ui.settings

import com.jay.fxi.data.auth.AuthIdentityFence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S10-7 (design record `s10_7_design.agreed.record.r1.md` §4, §5 JVM), the `/ordered` activation: the free and the paid
 * settings reach deletion only through the coordinator. Without one bound the row and its divider are not there; with one,
 * the second confirmation reaches the coordinator start once, for the opened owner, and only while that owner still holds.
 */
class SettingsDeletionDecisionTest {
    private val owner = AuthIdentityFence("uid-a", 1)
    private val coordinated = mutableListOf<AuthIdentityFence>()
    private var invalid = 0

    private fun opened(valid: Boolean) = SettingsDeletion.Coordinated(owner, stillValid = { valid }, onInvalid = { invalid++ })

    private fun confirm(deletion: SettingsDeletion) = confirmDeletion(deletion, startCoordinated = { coordinated += it; true })

    @Test fun `the free settings never show the permission row, even when the action is owed`() {
        assertFalse("free, owed", notificationRowShown(showNotificationRow = false, needsAction = true))
        assertFalse("free, not owed", notificationRowShown(showNotificationRow = false, needsAction = false))
        assertTrue("premium, owed", notificationRowShown(showNotificationRow = true, needsAction = true))
        assertFalse("premium, not owed", notificationRowShown(showNotificationRow = true, needsAction = false))
    }

    @Test fun `the deletion row shows only where the coordinator is bound`() {
        assertFalse("no coordinator", deletionRowShown(opened(true), hasDeletionCoordinator = false))
        assertTrue("coordinator bound", deletionRowShown(opened(true), hasDeletionCoordinator = true))
    }

    @Test fun `the second confirmation starts the coordinator once for the opened owner`() {
        confirm(opened(valid = true))
        assertEquals(listOf(owner), coordinated)
        assertEquals(0, invalid)
    }

    @Test fun `a second confirmation whose owner is no longer valid starts nothing and closes`() {
        confirm(opened(valid = false))
        assertEquals(emptyList<AuthIdentityFence>(), coordinated)
        assertEquals(1, invalid)
    }
}
