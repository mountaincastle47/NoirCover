package com.noircover.app

import com.noircover.app.core.BatchItemStatus
import com.noircover.app.core.BatchQueueController
import com.noircover.app.core.ImageTransform
import com.noircover.app.core.IntCropSquare
import com.noircover.app.data.ExportFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchQueueTest {

    @Test
    fun startSession_singleVsMultipleUris() {
        val single = BatchQueueController.startSession(listOf("content://img/1"), "20261231_014500")
        assertFalse(single.isBatchSession)
        assertEquals(1, single.totalCount)
        assertEquals(0, single.currentIndex)
        assertEquals(1, single.pendingCount)

        val multi = BatchQueueController.startSession(
            listOf("content://img/1", "content://img/2", "content://img/3"),
            "20261231_014500"
        )
        assertTrue(multi.isBatchSession)
        assertEquals(3, multi.totalCount)
        assertEquals(0, multi.currentIndex)
        assertEquals(3, multi.pendingCount)
        assertFalse(multi.hasPrevious)
        assertTrue(multi.hasNext)
    }

    @Test
    fun appendUris_promotesSingleSessionAndPreservesDraft() {
        val single = BatchQueueController.startSession(listOf("content://img/1"), "20261231_014500")
        val editedCrop = IntCropSquare(x = 12, y = 34, side = 500)
        val editedTransform = ImageTransform().withRotate90Cw().withRotation(92.5f, snapToCardinals = false)
        val savedSingle = BatchQueueController.saveDraft(single, 0, editedCrop, editedTransform)

        val promoted = BatchQueueController.appendUris(
            savedSingle,
            listOf("content://img/2", "content://img/3"),
            fallbackTimestamp = "20261231_014600"
        )
        assertTrue(promoted.isBatchSession)
        assertEquals(3, promoted.totalCount)
        assertEquals(0, promoted.currentIndex)
        assertEquals("20261231_014500", promoted.sessionTimestamp)
        assertEquals(editedCrop, promoted.items[0].crop)
        assertEquals(editedTransform, promoted.items[0].transform)
        assertEquals(BatchItemStatus.PENDING, promoted.items[1].status)
        assertEquals(BatchItemStatus.PENDING, promoted.items[2].status)
    }

    @Test
    fun saveDraftAndNavigation_preservesPerItemCropAndTransform() {
        var state = BatchQueueController.startSession(
            listOf("content://img/1", "content://img/2", "content://img/3"),
            "20261231_014500"
        )
        val crop0 = IntCropSquare(10, 20, 777)
        val transform0 = ImageTransform().withFlipHorizontal()
        state = BatchQueueController.saveDraft(state, 0, crop0, transform0)

        state = BatchQueueController.moveNext(state)
        assertEquals(1, state.currentIndex)

        val crop1 = IntCropSquare(5, 15, 1001)
        val transform1 = ImageTransform().withRotate90Ccw().withRotation(266.8f, snapToCardinals = false)
        state = BatchQueueController.saveDraft(state, 1, crop1, transform1)

        state = BatchQueueController.jumpTo(state, 2)
        assertEquals(2, state.currentIndex)

        state = BatchQueueController.movePrevious(state)
        assertEquals(1, state.currentIndex)
        assertEquals(crop1, state.currentItem?.crop)
        assertEquals(transform1, state.currentItem?.transform)

        state = BatchQueueController.jumpTo(state, 0)
        assertEquals(crop0, state.currentItem?.crop)
        assertEquals(transform0, state.currentItem?.transform)
    }

    @Test
    fun markExportedAndAdvance_wrapsAroundAndDetectsFinish() {
        var state = BatchQueueController.startSession(
            listOf("content://img/1", "content://img/2", "content://img/3"),
            "20261231_014500"
        )
        // Jump to middle item first and export -> should advance to index 2.
        state = BatchQueueController.jumpTo(state, 1)
        val step1 = BatchQueueController.markExportedAndAdvance(
            state = state,
            index = 1,
            exportedUriString = "content://out/1",
            displayName = "AlbumCover_20261231_014500_001.png",
            sidePx = 1001,
            format = ExportFormat.PNG,
            fileSizeBytes = 12345L
        )
        assertFalse(step1.allFinished)
        assertEquals(2, step1.state.currentIndex)
        assertEquals(2, step1.state.nextSequenceNumber)
        assertEquals(BatchItemStatus.EXPORTED, step1.state.items[1].status)

        // Export index 2 -> should wrap around to pending index 0.
        val step2 = BatchQueueController.markExportedAndAdvance(
            state = step1.state,
            index = 2,
            exportedUriString = "content://out/2",
            displayName = "AlbumCover_20261231_014500_002.png",
            sidePx = 1400,
            format = ExportFormat.PNG,
            fileSizeBytes = 23456L
        )
        assertFalse(step2.allFinished)
        assertEquals(0, step2.state.currentIndex)
        assertTrue(step2.state.isCurrentLastPending)
        assertEquals(3, step2.state.nextSequenceNumber)

        // Export final remaining item -> allFinished = true.
        val step3 = BatchQueueController.markExportedAndAdvance(
            state = step2.state,
            index = 0,
            exportedUriString = "content://out/3",
            displayName = "AlbumCover_20261231_014500_003.png",
            sidePx = 2048,
            format = ExportFormat.PNG,
            fileSizeBytes = 34567L
        )
        assertTrue(step3.allFinished)
        assertEquals(0, step3.state.pendingCount)
        assertEquals(3, step3.state.exportedCount)
        assertEquals(4, step3.state.nextSequenceNumber)
    }

    @Test
    fun skipAndFailIsolation_excludedFromPendingIndices() {
        var state = BatchQueueController.startSession(
            listOf("content://img/1", "content://img/2", "content://img/3", "content://img/4"),
            "20261231_014500"
        )
        val skipped = BatchQueueController.markSkippedAndAdvance(state, 0)
        assertFalse(skipped.allFinished)
        assertEquals(1, skipped.state.currentIndex)
        assertEquals(BatchItemStatus.SKIPPED, skipped.state.items[0].status)

        state = BatchQueueController.markFailed(skipped.state, 1, "Corrupt header")
        assertEquals(BatchItemStatus.FAILED, state.items[1].status)
        assertEquals("Corrupt header", state.items[1].errorMessage)
        assertEquals(listOf(2, 3), BatchQueueController.pendingIndices(state))
        assertEquals(1, state.skippedCount)
        assertEquals(1, state.failedCount)

        val skip2 = BatchQueueController.markSkippedAndAdvance(state, 2)
        assertFalse(skip2.allFinished)
        assertEquals(3, skip2.state.currentIndex)

        val skip3 = BatchQueueController.markSkippedAndAdvance(skip2.state, 3)
        assertTrue(skip3.allFinished)
        assertEquals(0, skip3.state.pendingCount)
    }

    @Test
    fun removeAt_clampsCurrentIndexAcrossAllPositions() {
        val base = BatchQueueController.startSession(
            listOf("content://img/1", "content://img/2", "content://img/3"),
            "20261231_014500"
        )
        // Removing before current decrements currentIndex.
        val atLast = BatchQueueController.jumpTo(base, 2)
        val removedFirst = BatchQueueController.removeAt(atLast, 0)
        assertEquals(2, removedFirst.totalCount)
        assertEquals(1, removedFirst.currentIndex)
        assertEquals("content://img/3", removedFirst.currentItem?.uriString)
        assertTrue(removedFirst.isBatchSession)

        // Removing last while current clamps to new lastIndex and demotes to single mode.
        val removedLast = BatchQueueController.removeAt(removedFirst, 1)
        assertEquals(1, removedLast.totalCount)
        assertEquals(0, removedLast.currentIndex)
        assertFalse(removedLast.isBatchSession)

        // Removing middle when viewing middle keeps index clamped to next item.
        val atMid = BatchQueueController.jumpTo(base, 1)
        val removedMid = BatchQueueController.removeAt(atMid, 1)
        assertEquals(2, removedMid.totalCount)
        assertEquals(1, removedMid.currentIndex)
        assertEquals("content://img/3", removedMid.currentItem?.uriString)

        // Removing final remaining item clears session completely.
        val empty = BatchQueueController.removeAt(removedLast, 0)
        assertEquals(0, empty.totalCount)
        assertFalse(empty.isBatchSession)
    }

    @Test
    fun buildExportDisplayName_singleAndBatchSequences() {
        assertEquals(
            "AlbumCover_20261231_014500.png",
            BatchQueueController.buildExportDisplayName("20261231_014500", ExportFormat.PNG)
        )
        assertEquals(
            "AlbumCover_20261231_014500_001.jpg",
            BatchQueueController.buildExportDisplayName("20261231_014500", ExportFormat.JPEG, batchSequence = 1)
        )
        assertEquals(
            "AlbumCover_20261231_014500_012.webp",
            BatchQueueController.buildExportDisplayName("20261231_014500", ExportFormat.WEBP, batchSequence = 12)
        )
        assertEquals(
            "AlbumCover_20261231_014500_100.png",
            BatchQueueController.buildExportDisplayName("20261231_014500", ExportFormat.PNG, batchSequence = 100)
        )
    }
}
