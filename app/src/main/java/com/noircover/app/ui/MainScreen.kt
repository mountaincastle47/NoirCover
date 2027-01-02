package com.noircover.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GridOff
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.noircover.app.core.BackNavigationAction
import com.noircover.app.core.BackNavigationGuard
import com.noircover.app.core.BatchItemStatus
import com.noircover.app.core.SubjectMaskGeometry
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.noircover.app.data.ExportResult
import com.noircover.app.data.PickerPreferences
import com.noircover.app.data.PrimaryPickerMode
import com.noircover.app.imaging.ExternalGalleryApp
import com.noircover.app.ui.components.BatchProgressDialog
import com.noircover.app.ui.components.BatchQueueBar
import com.noircover.app.ui.components.BatchQueueOverviewDialog
import com.noircover.app.ui.components.BatchSummaryDialog
import com.noircover.app.ui.components.CropStudioCanvas
import com.noircover.app.ui.components.ExportPreviewDialog
import com.noircover.app.ui.components.PrecisionControlDeck
import com.noircover.app.ui.components.RefineMaskDialog
import com.noircover.app.ui.components.SettingsDialog
import com.noircover.app.ui.theme.StudioColors

@Composable
fun MainScreen(
    viewModel: EditorViewModel,
    installedGalleriesProvider: () -> List<ExternalGalleryApp>,
    onPickPrimary: (appendToQueue: Boolean) -> Unit,
    onPickDocument: (appendToQueue: Boolean) -> Unit,
    onRequestExportCurrent: () -> Unit,
    onRequestExportAll: () -> Unit,
    onShareSingle: (ExportResult) -> Unit,
    onShareBatch: (List<ExportResult>) -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var showSettings by remember { mutableStateOf(false) }
    var installedGalleries by remember { mutableStateOf<List<ExternalGalleryApp>>(emptyList()) }
    var showQueueOverview by remember { mutableStateOf(false) }
    var showLeaveEditorDialog by remember { mutableStateOf(false) }
    var isExitArmed by remember { mutableStateOf(false) }
    var exitArmToken by remember { mutableIntStateOf(0) }

    val isBusyExporting = state.isExporting || state.batchExportProgress != null
    val hasActiveEditor = state.loadedImage != null || state.batchQueue.isBatchSession
    val interceptBack = !state.isRefineMaskOpen &&
        (isBusyExporting || hasActiveEditor || state.isLoadingImage || !isExitArmed)

    LaunchedEffect(state.errorMessage) {
        val msg = state.errorMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearError()
    }

    LaunchedEffect(showSettings) {
        if (showSettings) {
            installedGalleries = installedGalleriesProvider()
        }
    }

    LaunchedEffect(hasActiveEditor, state.isLoadingImage, showSettings) {
        if (hasActiveEditor || state.isLoadingImage || showSettings) {
            isExitArmed = false
            exitArmToken = 0
        }
    }

    LaunchedEffect(hasActiveEditor) {
        if (!hasActiveEditor) {
            showLeaveEditorDialog = false
        }
    }

    LaunchedEffect(exitArmToken) {
        if (exitArmToken == 0) return@LaunchedEffect
        val snackbarJob = launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(
                message = EXIT_SNACKBAR_MESSAGE,
                duration = SnackbarDuration.Indefinite
            )
        }
        try {
            delay(BackNavigationGuard.DOUBLE_BACK_EXIT_WINDOW_MS)
        } finally {
            isExitArmed = false
            if (snackbarHostState.currentSnackbarData?.visuals?.message == EXIT_SNACKBAR_MESSAGE) {
                snackbarHostState.currentSnackbarData?.dismiss()
            }
            snackbarJob.cancel()
        }
    }

    BackHandler(enabled = interceptBack) {
        when (
            BackNavigationGuard.resolveBackAction(
                isExporting = state.isExporting,
                isBatchExporting = state.batchExportProgress != null,
                hasLoadedImage = state.loadedImage != null,
                isBatchSession = state.batchQueue.isBatchSession,
                isLoadingImage = state.isLoadingImage,
                isExitArmed = isExitArmed
            )
        ) {
            BackNavigationAction.IGNORE_BUSY_EXPORT -> Unit
            BackNavigationAction.PROMPT_LEAVE_EDITOR -> showLeaveEditorDialog = true
            BackNavigationAction.CANCEL_LOADING_TO_HOME -> viewModel.closeEditor()
            BackNavigationAction.ARM_EXIT_AND_NOTIFY -> {
                isExitArmed = true
                exitArmToken++
            }
            BackNavigationAction.ALLOW_SYSTEM_EXIT -> Unit
        }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(StudioColors.Background)
            .safeDrawingPadding(),
        containerColor = StudioColors.Background,
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Slim dark-studio top bar.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .background(StudioColors.Surface)
                    .padding(start = if (hasActiveEditor) 4.dp else 16.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (hasActiveEditor) {
                        IconButton(
                            onClick = { showLeaveEditorDialog = true },
                            enabled = !isBusyExporting
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "Back to start screen",
                                tint = if (isBusyExporting) StudioColors.TextSecondary else StudioColors.TextPrimary,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                    }
                    Text(
                        text = "NOIRCOVER",
                        color = StudioColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 1.6.sp
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { onPickPrimary(false) }) {
                        Icon(
                            imageVector = Icons.Rounded.PhotoLibrary,
                            contentDescription = "Open photo gallery",
                            tint = StudioColors.TextPrimary,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                    IconButton(onClick = { onPickDocument(false) }) {
                        Icon(
                            imageVector = Icons.Rounded.FolderOpen,
                            contentDescription = "Browse all image files",
                            tint = StudioColors.TextPrimary,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                    if (state.loadedImage != null) {
                        IconButton(onClick = viewModel::toggleGrid) {
                            Icon(
                                imageVector = if (state.showGrid) Icons.Rounded.GridOn else Icons.Rounded.GridOff,
                                contentDescription = if (state.showGrid) "Hide grid" else "Show grid",
                                tint = if (state.showGrid) StudioColors.TextPrimary else StudioColors.TextSecondary,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                    }
                    IconButton(onClick = { showSettings = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = "Settings",
                            tint = StudioColors.TextPrimary,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                }
            }
            HorizontalDivider(thickness = 1.dp, color = StudioColors.Outline)

            if (state.batchQueue.isBatchSession) {
                BatchQueueBar(
                    queue = state.batchQueue,
                    isBusy = isBusyExporting || state.isLoadingImage,
                    onPrevious = viewModel::goToPreviousQueueItem,
                    onNext = viewModel::goToNextQueueItem,
                    onOpenOverview = { showQueueOverview = true },
                    onSkip = viewModel::skipCurrentQueueItem,
                    onAddMore = { onPickPrimary(true) },
                    onExportAllRemaining = onRequestExportAll
                )
            }

            val loaded = state.loadedImage
            val crop = state.crop

            when {
                state.isLoadingImage -> {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(
                                color = StudioColors.TextPrimary,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(32.dp)
                            )
                            Text(
                                text = "Decoding image…",
                                color = StudioColors.TextSecondary,
                                fontSize = 13.sp
                            )
                        }
                    }
                }

                loaded == null || crop == null -> {
                    EmptyStudioState(
                        pickerPreferences = state.pickerPreferences,
                        onPickPrimary = { onPickPrimary(false) },
                        onPickDocument = { onPickDocument(false) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    )
                }

                else -> {
                    val orientedBmp = state.orientedPreviewBitmap ?: loaded.previewBitmap
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .background(StudioColors.Background)
                    ) {
                        val subjectAnchorCanvasPoint = if (state.subjectEnabled && state.subjectMetrics != null) {
                            val (ax, ay) = state.subjectMetrics!!.anchorPoint(state.subjectAnchor)
                            Offset(ax.toFloat(), ay.toFloat())
                        } else {
                            null
                        }
                        CropStudioCanvas(
                            sourceKey = loaded.uri,
                            orientedPreviewBitmap = orientedBmp,
                            baseWidth = state.baseWidth,
                            baseHeight = state.baseHeight,
                            isFlippedHorizontal = state.transform.isFlippedHorizontal,
                            straightenDegrees = state.transform.normalizedRotation,
                            isStraightening = state.isStraightening,
                            crop = crop,
                            gradedPreviewBitmap = state.gradedPreviewBitmap,
                            showGrid = state.showGrid,
                            showSubjectOverlay = (state.activeControlTab == EditorControlTab.SUBJECT || state.isCircleSelectMode) && state.subjectEnabled,
                            subjectOverlayBitmap = state.subjectOverlayBitmap,
                            subjectAnchorCanvasPoint = subjectAnchorCanvasPoint,
                            isCircleSelectMode = state.isCircleSelectMode,
                            interactivePins = state.interactiveSession.userPins,
                            tapPinPositive = state.tapPinPositive,
                            hasActiveSession = !state.interactiveSession.isEmpty,
                            onSetTapPinPolarity = viewModel::setTapPinPolarity,
                            onUndoPin = viewModel::undoLastPromptPin,
                            onResetSession = viewModel::resetInteractiveSession,
                            onDoneInteractive = viewModel::toggleCircleSelectMode,
                            onTapSelect = viewModel::onTapSelectPoint,
                            onCircleDrawn = viewModel::onCircleSelectDrawn,
                            badgeRenderer = viewModel.badgeRenderer,
                            onInteractionStart = viewModel::onInteractionStart,
                            onCropChanged = viewModel::onCropChanged,
                            onInteractionEnd = viewModel::onInteractionEnd,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    val batchExportLabel = if (state.batchQueue.isBatchSession) {
                        val targetSide = state.activeExportConfig.resolveTargetSide(crop.side)
                        val fmt = state.activeExportConfig.format.label
                        val status = state.batchQueue.currentItem?.status
                        val prefix = when {
                            status == BatchItemStatus.EXPORTED && state.batchQueue.pendingCount > 0 -> "Re-export & Next"
                            status == BatchItemStatus.EXPORTED -> "Re-export"
                            state.batchQueue.isCurrentLastPending -> "Export & Finish"
                            else -> "Export & Next"
                        }
                        "$prefix · $targetSide×$targetSide $fmt"
                    } else {
                        null
                    }

                    PrecisionControlDeck(
                        crop = crop,
                        sourceWidth = state.hudSourceWidth,
                        sourceHeight = state.hudSourceHeight,
                        nudgeStep = state.nudgeStep,
                        transform = state.transform,
                        activeTab = state.activeControlTab,
                        exportConfig = state.activeExportConfig,
                        isExporting = isBusyExporting,
                        subjectEnabled = state.subjectEnabled,
                        subjectAnchor = state.subjectAnchor,
                        hasSubjectMask = state.subjectMask != null && !state.subjectMask!!.isEmpty(),
                        subjectEngine = state.subjectEngine,
                        subjectNotFound = state.subjectNotFound,
                        isDetectingSubject = state.isDetectingSubject,
                        isCircleSelectMode = state.isCircleSelectMode,
                        exportButtonLabel = batchExportLabel,
                        onSelectTab = viewModel::selectControlTab,
                        onNudge = viewModel::nudge,
                        onHoldStart = viewModel::onInteractionStart,
                        onHoldEnd = viewModel::onInteractionEnd,
                        onToggleStep = viewModel::toggleNudgeStep,
                        onCenter = viewModel::centerCrop,
                        onFitMax = viewModel::fitMaxCrop,
                        onRotateCcw = viewModel::rotateCcw,
                        onRotateCw = viewModel::rotateCw,
                        onFlipH = viewModel::flipHorizontal,
                        onFlipV = viewModel::flipVertical,
                        onStraightenStart = viewModel::onStraightenStart,
                        onStraightenChanged = viewModel::onStraightenChanged,
                        onStraightenEnd = viewModel::onStraightenEnd,
                        onResetStraighten = viewModel::resetStraighten,
                        onResetTransform = viewModel::resetTransform,
                        onToggleSubjectEnabled = viewModel::toggleSubjectEnabled,
                        onToggleSubjectAnchor = viewModel::toggleSubjectAnchor,
                        onAutoDetectSubject = { viewModel.detectMainSubject(autoCenter = true) },
                        onToggleCircleSelect = viewModel::toggleCircleSelectMode,
                        onOpenRefineMask = viewModel::openRefineMask,
                        onFitSubject = viewModel::fitSubjectCrop,
                        onCenterSubject = viewModel::centerOnSubject,
                        onClearSubject = viewModel::clearSubjectMask,
                        onExportConfigChanged = viewModel::updateActiveExportConfig,
                        onExport = onRequestExportCurrent
                    )
                }
            }
        }
    }

    if (state.isRefineMaskOpen && state.loadedImage != null) {
        val loadedForRefine = state.loadedImage!!
        val orientedForRefine = state.orientedPreviewBitmap ?: loadedForRefine.previewBitmap
        val (maskW, maskH) = state.subjectMask?.let { it.width to it.height }
            ?: SubjectMaskGeometry.maskDimensionsFor(
                loadedForRefine.previewBitmap.width,
                loadedForRefine.previewBitmap.height,
                SubjectMaskGeometry.DEFAULT_MASK_MAX_EDGE
            )
        RefineMaskDialog(
            orientedPreviewBitmap = orientedForRefine,
            baseWidth = state.baseWidth,
            baseHeight = state.baseHeight,
            transform = state.transform,
            initialMask = state.subjectMask,
            maskWidth = maskW,
            maskHeight = maskH,
            onAutoDetect = { viewModel.autoDetectMaskForRefine() },
            onMagicSessionSegment = { baseMask, session, mode ->
                viewModel.magicSessionForRefine(baseMask, session, mode)
            },
            onDismiss = viewModel::closeRefineMask,
            onApply = { updatedMask, autoCenter ->
                viewModel.applyRefinedMask(updatedMask, autoCenter)
            }
        )
    }

    if (showSettings) {
        SettingsDialog(
            currentDefaults = state.defaultExportConfig,
            currentPickerPreferences = state.pickerPreferences,
            currentSubjectPreferences = state.subjectPreferences,
            installedGalleries = installedGalleries,
            onDismiss = { showSettings = false },
            onSave = { exportConfig, pickerPrefs, subjectPrefs ->
                showSettings = false
                viewModel.saveSettings(exportConfig, pickerPrefs, subjectPrefs)
            }
        )
    }

    if (showQueueOverview && state.batchQueue.isBatchSession) {
        BatchQueueOverviewDialog(
            queue = state.batchQueue,
            onJumpTo = { idx ->
                showQueueOverview = false
                viewModel.jumpToQueueItem(idx)
            },
            onRemove = { idx ->
                viewModel.removeQueueItem(idx)
                if (state.batchQueue.totalCount <= 2) {
                    showQueueOverview = false
                }
            },
            onAddMore = {
                showQueueOverview = false
                onPickPrimary(true)
            },
            onDismiss = { showQueueOverview = false }
        )
    }

    state.batchExportProgress?.let { progress ->
        BatchProgressDialog(
            progress = progress,
            onCancel = viewModel::cancelBatchExport
        )
    }

    state.batchSummary?.let { summary ->
        BatchSummaryDialog(
            summary = summary,
            onShareAll = onShareBatch,
            onNewBatch = {
                viewModel.dismissBatchSummary()
                onPickPrimary(false)
            },
            onDismiss = viewModel::dismissBatchSummary
        )
    }

    state.exportResult?.let { result ->
        ExportPreviewDialog(
            result = result,
            onShare = onShareSingle,
            onOpenAnother = {
                viewModel.dismissExportResult()
                onPickPrimary(false)
            },
            onDismiss = viewModel::dismissExportResult
        )
    }

    if (showLeaveEditorDialog && hasActiveEditor && !isBusyExporting) {
        LeaveEditorDialog(
            message = BackNavigationGuard.leaveEditorMessage(
                isBatchSession = state.batchQueue.isBatchSession,
                totalCount = state.batchQueue.totalCount,
                pendingCount = state.batchQueue.pendingCount
            ),
            onStay = { showLeaveEditorDialog = false },
            onLeave = {
                showLeaveEditorDialog = false
                showQueueOverview = false
                isExitArmed = false
                exitArmToken = 0
                viewModel.closeEditor()
            }
        )
    }
}

private const val EXIT_SNACKBAR_MESSAGE = "Press back again to exit"

@Composable
private fun LeaveEditorDialog(
    message: String,
    onStay: () -> Unit,
    onLeave: () -> Unit
) {
    Dialog(
        onDismissRequest = onStay,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            shape = RoundedCornerShape(16.dp),
            color = StudioColors.Surface,
            border = BorderStroke(1.dp, StudioColors.Outline)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "Leave editor?",
                    color = StudioColors.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = message,
                    color = StudioColors.TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onStay,
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, StudioColors.Outline),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = StudioColors.SurfaceVariant,
                            contentColor = StudioColors.TextPrimary
                        )
                    ) {
                        Text("Stay", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    }
                    Button(
                        onClick = onLeave,
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = StudioColors.TextPrimary,
                            contentColor = StudioColors.Background
                        )
                    ) {
                        Text("Leave to Home", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyStudioState(
    pickerPreferences: PickerPreferences,
    onPickPrimary: () -> Unit,
    onPickDocument: () -> Unit,
    modifier: Modifier = Modifier
) {
    val pickerHint = when (pickerPreferences.primaryMode) {
        PrimaryPickerMode.EXTERNAL_GALLERY -> {
            val appName = pickerPreferences.preferredGalleryLabel ?: "Choose App"
            "External Gallery · $appName"
        }
        PrimaryPickerMode.SYSTEM_PHOTO_PICKER -> "System Photo Picker"
    }

    Box(
        modifier = modifier.padding(28.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(StudioColors.Surface)
                .border(1.dp, StudioColors.Outline, RoundedCornerShape(16.dp))
                .padding(horizontal = 24.dp, vertical = 34.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Minimal monochrome 1:1 album cover glyph.
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .border(2.dp, StudioColors.TextPrimary, RoundedCornerShape(4.dp))
                    .background(Color.Black)
                    .padding(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(width = 18.dp, height = 11.dp)
                        .background(StudioColors.TextPrimary)
                )
            }

            Text(
                text = "1:1 Black & White Cover Maker",
                color = StudioColors.TextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Text(
                text = "Pixel-exact square cropping, batch queue processing, automatic tonal B&W grading, and locked vector Parental Advisory placement.",
                color = StudioColors.TextSecondary,
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                textAlign = TextAlign.Center
            )

            Spacer(Modifier.height(4.dp))

            Button(
                onClick = onPickPrimary,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = StudioColors.TextPrimary,
                    contentColor = StudioColors.Background
                )
            ) {
                Icon(
                    imageVector = Icons.Rounded.PhotoLibrary,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text("Choose Photo(s)", fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
            }

            Text(
                text = pickerHint,
                color = StudioColors.TextSecondary,
                fontSize = 11.sp
            )

            OutlinedButton(
                onClick = onPickDocument,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, StudioColors.Outline),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = StudioColors.SurfaceVariant,
                    contentColor = StudioColors.TextPrimary
                )
            ) {
                Icon(
                    imageVector = Icons.Rounded.FolderOpen,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text("Browse Files (Multi / BMP / DNG)", fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp)
            }
        }
    }
}
