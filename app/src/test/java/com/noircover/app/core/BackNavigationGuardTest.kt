package com.noircover.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackNavigationGuardTest {

    @Test
    fun ignoreBusyExport_takesPriorityOverEditorAndLoading() {
        assertEquals(
            BackNavigationAction.IGNORE_BUSY_EXPORT,
            BackNavigationGuard.resolveBackAction(
                isExporting = true,
                isBatchExporting = false,
                hasLoadedImage = true,
                isBatchSession = true,
                isLoadingImage = true,
                isExitArmed = true
            )
        )
        assertEquals(
            BackNavigationAction.IGNORE_BUSY_EXPORT,
            BackNavigationGuard.resolveBackAction(
                isExporting = false,
                isBatchExporting = true,
                hasLoadedImage = true,
                isBatchSession = true,
                isLoadingImage = false,
                isExitArmed = false
            )
        )
    }

    @Test
    fun promptLeaveEditor_whenSingleImageLoaded() {
        assertEquals(
            BackNavigationAction.PROMPT_LEAVE_EDITOR,
            BackNavigationGuard.resolveBackAction(
                isExporting = false,
                isBatchExporting = false,
                hasLoadedImage = true,
                isBatchSession = false,
                isLoadingImage = false,
                isExitArmed = false
            )
        )
    }

    @Test
    fun promptLeaveEditor_whenBatchSessionActiveEvenWhileLoadingNextItem() {
        assertEquals(
            BackNavigationAction.PROMPT_LEAVE_EDITOR,
            BackNavigationGuard.resolveBackAction(
                isExporting = false,
                isBatchExporting = false,
                hasLoadedImage = false,
                isBatchSession = true,
                isLoadingImage = true,
                isExitArmed = true
            )
        )
    }

    @Test
    fun cancelLoadingToHome_whenInitialSingleImageIsDecoding() {
        assertEquals(
            BackNavigationAction.CANCEL_LOADING_TO_HOME,
            BackNavigationGuard.resolveBackAction(
                isExporting = false,
                isBatchExporting = false,
                hasLoadedImage = false,
                isBatchSession = false,
                isLoadingImage = true,
                isExitArmed = false
            )
        )
    }

    @Test
    fun welcomeScreen_armsExitThenAllowsSystemExit() {
        assertEquals(
            BackNavigationAction.ARM_EXIT_AND_NOTIFY,
            BackNavigationGuard.resolveBackAction(
                isExporting = false,
                isBatchExporting = false,
                hasLoadedImage = false,
                isBatchSession = false,
                isLoadingImage = false,
                isExitArmed = false
            )
        )
        assertEquals(
            BackNavigationAction.ALLOW_SYSTEM_EXIT,
            BackNavigationGuard.resolveBackAction(
                isExporting = false,
                isBatchExporting = false,
                hasLoadedImage = false,
                isBatchSession = false,
                isLoadingImage = false,
                isExitArmed = true
            )
        )
    }

    @Test
    fun isWithinExitWindow_respectsBoundaries() {
        val armedAt = 10_000L
        assertFalse(BackNavigationGuard.isWithinExitWindow(null, armedAt))
        assertFalse(BackNavigationGuard.isWithinExitWindow(armedAt, armedAt - 1L))
        assertTrue(BackNavigationGuard.isWithinExitWindow(armedAt, armedAt))
        assertTrue(BackNavigationGuard.isWithinExitWindow(armedAt, armedAt + 1_999L))
        assertTrue(BackNavigationGuard.isWithinExitWindow(armedAt, armedAt + 2_000L))
        assertFalse(BackNavigationGuard.isWithinExitWindow(armedAt, armedAt + 2_001L))
    }

    @Test
    fun leaveEditorMessage_matchesSingleAndBatchStates() {
        assertEquals(
            "Return to the start screen? Your current crop and rotation adjustments will be cleared.",
            BackNavigationGuard.leaveEditorMessage(
                isBatchSession = false,
                totalCount = 1,
                pendingCount = 1
            )
        )
        assertEquals(
            "Return to the start screen? Your active batch queue (5 photos, 3 pending) and unsaved edits will be cleared.",
            BackNavigationGuard.leaveEditorMessage(
                isBatchSession = true,
                totalCount = 5,
                pendingCount = 3
            )
        )
        assertEquals(
            "Return to the start screen? Your current batch session (4 photos) will be cleared.",
            BackNavigationGuard.leaveEditorMessage(
                isBatchSession = true,
                totalCount = 4,
                pendingCount = 0
            )
        )
    }
}
