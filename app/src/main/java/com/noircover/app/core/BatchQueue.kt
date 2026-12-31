package com.noircover.app.core

import com.noircover.app.data.ExportFormat

enum class BatchItemStatus {
    PENDING,
    EXPORTED,
    SKIPPED,
    FAILED
}

data class BatchItemDraft(
    val id: Long,
    val uriString: String,
    val crop: IntCropSquare? = null,
    val transform: ImageTransform = ImageTransform(),
    val subjectMask: SubjectMask? = null,
    val hasManualCrop: Boolean = false,
    val status: BatchItemStatus = BatchItemStatus.PENDING,
    val exportedUriString: String? = null,
    val exportedDisplayName: String? = null,
    val exportedSidePx: Int? = null,
    val exportedFormat: ExportFormat? = null,
    val exportedFileSizeBytes: Long = 0L,
    val errorMessage: String? = null
)

data class BatchQueueState(
    val items: List<BatchItemDraft> = emptyList(),
    val currentIndex: Int = 0,
    val sessionTimestamp: String = "",
    val nextSequenceNumber: Int = 1,
    val nextItemId: Long = 1L,
    val isBatchSession: Boolean = false
) {
    val currentItem: BatchItemDraft?
        get() = items.getOrNull(currentIndex)

    val totalCount: Int
        get() = items.size

    val pendingCount: Int
        get() = items.count { it.status == BatchItemStatus.PENDING }

    val exportedCount: Int
        get() = items.count { it.status == BatchItemStatus.EXPORTED }

    val skippedCount: Int
        get() = items.count { it.status == BatchItemStatus.SKIPPED }

    val failedCount: Int
        get() = items.count { it.status == BatchItemStatus.FAILED }

    val hasPrevious: Boolean
        get() = currentIndex > 0 && items.isNotEmpty()

    val hasNext: Boolean
        get() = currentIndex < items.lastIndex && items.isNotEmpty()

    val isCurrentLastPending: Boolean
        get() {
            val current = currentItem ?: return false
            return current.status == BatchItemStatus.PENDING && pendingCount == 1
        }
}

data class BatchAdvanceResult(
    val state: BatchQueueState,
    val allFinished: Boolean
)

/**
 * Pure-Kotlin state machine for single-image and step-by-step guided batch queue sessions.
 */
object BatchQueueController {

    fun buildExportDisplayName(
        timestamp: String,
        format: ExportFormat,
        batchSequence: Int? = null
    ): String {
        return if (batchSequence == null) {
            "AlbumCover_${timestamp}.${format.extension}"
        } else {
            val seq = batchSequence.coerceAtLeast(1).toString().padStart(3, '0')
            "AlbumCover_${timestamp}_${seq}.${format.extension}"
        }
    }

    fun startSession(
        uris: List<String>,
        sessionTimestamp: String
    ): BatchQueueState {
        if (uris.isEmpty()) return BatchQueueState(sessionTimestamp = sessionTimestamp)
        val items = uris.mapIndexed { idx, uri ->
            BatchItemDraft(
                id = (idx + 1).toLong(),
                uriString = uri
            )
        }
        return BatchQueueState(
            items = items,
            currentIndex = 0,
            sessionTimestamp = sessionTimestamp,
            nextSequenceNumber = 1,
            nextItemId = (items.size + 1).toLong(),
            isBatchSession = items.size >= 2
        )
    }

    fun appendUris(
        state: BatchQueueState,
        uris: List<String>,
        fallbackTimestamp: String
    ): BatchQueueState {
        if (uris.isEmpty()) return state
        var nextId = state.nextItemId
        val appended = uris.map { uri ->
            val id = nextId++
            BatchItemDraft(id = id, uriString = uri)
        }
        val combined = state.items + appended
        val safeIndex = state.currentIndex.coerceIn(0, combined.lastIndex)
        return state.copy(
            items = combined,
            currentIndex = safeIndex,
            sessionTimestamp = state.sessionTimestamp.ifBlank { fallbackTimestamp },
            nextItemId = nextId,
            isBatchSession = combined.size >= 2
        )
    }

    fun saveDraft(
        state: BatchQueueState,
        index: Int,
        crop: IntCropSquare,
        transform: ImageTransform,
        subjectMask: SubjectMask? = state.items.getOrNull(index)?.subjectMask,
        hasManualCrop: Boolean = state.items.getOrNull(index)?.hasManualCrop ?: false
    ): BatchQueueState {
        val current = state.items.getOrNull(index) ?: return state
        val updated = current.copy(
            crop = crop,
            transform = transform,
            subjectMask = subjectMask,
            hasManualCrop = hasManualCrop
        )
        return state.copy(
            items = state.items.toMutableList().apply { this[index] = updated }
        )
    }

    fun markExportedInPlace(
        state: BatchQueueState,
        index: Int,
        exportedUriString: String,
        displayName: String,
        sidePx: Int,
        format: ExportFormat,
        fileSizeBytes: Long
    ): BatchQueueState {
        val current = state.items.getOrNull(index) ?: return state
        val updated = current.copy(
            status = BatchItemStatus.EXPORTED,
            exportedUriString = exportedUriString,
            exportedDisplayName = displayName,
            exportedSidePx = sidePx,
            exportedFormat = format,
            exportedFileSizeBytes = fileSizeBytes,
            errorMessage = null
        )
        return state.copy(
            items = state.items.toMutableList().apply { this[index] = updated },
            nextSequenceNumber = state.nextSequenceNumber + 1
        )
    }

    fun markExportedAndAdvance(
        state: BatchQueueState,
        index: Int,
        exportedUriString: String,
        displayName: String,
        sidePx: Int,
        format: ExportFormat,
        fileSizeBytes: Long
    ): BatchAdvanceResult {
        val updated = markExportedInPlace(
            state = state,
            index = index,
            exportedUriString = exportedUriString,
            displayName = displayName,
            sidePx = sidePx,
            format = format,
            fileSizeBytes = fileSizeBytes
        )
        return advanceFrom(updated, index)
    }

    fun markSkippedAndAdvance(
        state: BatchQueueState,
        index: Int
    ): BatchAdvanceResult {
        val current = state.items.getOrNull(index) ?: return BatchAdvanceResult(state, allFinished = true)
        val updatedItem = current.copy(status = BatchItemStatus.SKIPPED, errorMessage = null)
        val updated = state.copy(
            items = state.items.toMutableList().apply { this[index] = updatedItem }
        )
        return advanceFrom(updated, index)
    }

    private fun advanceFrom(state: BatchQueueState, index: Int): BatchAdvanceResult {
        val nextPending = findNextPendingIndex(state.items, index)
        return if (nextPending != null) {
            BatchAdvanceResult(
                state = state.copy(currentIndex = nextPending),
                allFinished = false
            )
        } else {
            BatchAdvanceResult(
                state = state,
                allFinished = true
            )
        }
    }

    fun findNextPendingIndex(items: List<BatchItemDraft>, fromIndex: Int): Int? {
        if (items.isEmpty()) return null
        val startAfter = (fromIndex + 1).coerceAtLeast(0)
        for (i in startAfter..items.lastIndex) {
            if (items[i].status == BatchItemStatus.PENDING) return i
        }
        val wrapEnd = fromIndex.coerceAtMost(items.size)
        for (i in 0 until wrapEnd) {
            if (items[i].status == BatchItemStatus.PENDING) return i
        }
        return null
    }

    fun markFailed(
        state: BatchQueueState,
        index: Int,
        errorMessage: String
    ): BatchQueueState {
        val current = state.items.getOrNull(index) ?: return state
        val updated = current.copy(
            status = BatchItemStatus.FAILED,
            errorMessage = errorMessage
        )
        return state.copy(
            items = state.items.toMutableList().apply { this[index] = updated }
        )
    }

    fun removeAt(
        state: BatchQueueState,
        index: Int
    ): BatchQueueState {
        if (index !in state.items.indices) return state
        val remaining = state.items.toMutableList().apply { removeAt(index) }
        if (remaining.isEmpty()) {
            return BatchQueueState(
                items = emptyList(),
                currentIndex = 0,
                sessionTimestamp = state.sessionTimestamp,
                nextSequenceNumber = state.nextSequenceNumber,
                nextItemId = state.nextItemId,
                isBatchSession = false
            )
        }
        val newIndex = when {
            index < state.currentIndex -> state.currentIndex - 1
            else -> state.currentIndex.coerceAtMost(remaining.lastIndex)
        }
        return state.copy(
            items = remaining,
            currentIndex = newIndex,
            isBatchSession = remaining.size >= 2
        )
    }

    fun movePrevious(state: BatchQueueState): BatchQueueState {
        if (!state.hasPrevious) return state
        return state.copy(currentIndex = state.currentIndex - 1)
    }

    fun moveNext(state: BatchQueueState): BatchQueueState {
        if (!state.hasNext) return state
        return state.copy(currentIndex = state.currentIndex + 1)
    }

    fun jumpTo(state: BatchQueueState, index: Int): BatchQueueState {
        if (state.items.isEmpty()) return state
        val clamped = index.coerceIn(0, state.items.lastIndex)
        return state.copy(currentIndex = clamped)
    }

    fun pendingIndices(state: BatchQueueState): List<Int> {
        return state.items.mapIndexedNotNull { idx, item ->
            if (item.status == BatchItemStatus.PENDING) idx else null
        }
    }
}
