package com.noircover.app.core

enum class BackNavigationAction {
    IGNORE_BUSY_EXPORT,
    PROMPT_LEAVE_EDITOR,
    CANCEL_LOADING_TO_HOME,
    ARM_EXIT_AND_NOTIFY,
    ALLOW_SYSTEM_EXIT
}

object BackNavigationGuard {
    const val DOUBLE_BACK_EXIT_WINDOW_MS: Long = 2000L

    fun resolveBackAction(
        isExporting: Boolean,
        isBatchExporting: Boolean,
        hasLoadedImage: Boolean,
        isBatchSession: Boolean,
        isLoadingImage: Boolean,
        isExitArmed: Boolean
    ): BackNavigationAction = when {
        isExporting || isBatchExporting -> BackNavigationAction.IGNORE_BUSY_EXPORT
        hasLoadedImage || isBatchSession -> BackNavigationAction.PROMPT_LEAVE_EDITOR
        isLoadingImage -> BackNavigationAction.CANCEL_LOADING_TO_HOME
        isExitArmed -> BackNavigationAction.ALLOW_SYSTEM_EXIT
        else -> BackNavigationAction.ARM_EXIT_AND_NOTIFY
    }

    fun isWithinExitWindow(
        armedAtMs: Long?,
        nowMs: Long,
        windowMs: Long = DOUBLE_BACK_EXIT_WINDOW_MS
    ): Boolean {
        if (armedAtMs == null) return false
        val elapsed = nowMs - armedAtMs
        return elapsed in 0L..windowMs
    }

    fun leaveEditorMessage(
        isBatchSession: Boolean,
        totalCount: Int,
        pendingCount: Int
    ): String = when {
        !isBatchSession ->
            "Return to the start screen? Your current crop and rotation adjustments will be cleared."
        pendingCount > 0 ->
            "Return to the start screen? Your active batch queue ($totalCount photos, $pendingCount pending) and unsaved edits will be cleared."
        else ->
            "Return to the start screen? Your current batch session ($totalCount photos) will be cleared."
    }
}
