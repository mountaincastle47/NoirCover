package com.noircover.app.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.noircover.app.core.AutoBwProcessor
import com.noircover.app.core.BatchQueueController
import com.noircover.app.core.BatchQueueState
import com.noircover.app.core.CropGeometry
import com.noircover.app.core.ExifOrientationMapper
import com.noircover.app.core.ImageTransform
import com.noircover.app.core.IntCropSquare
import com.noircover.app.core.InteractivePromptSession
import com.noircover.app.core.MaskCombineMode
import com.noircover.app.core.NormPoint
import com.noircover.app.core.NudgeDirection
import com.noircover.app.core.SubjectMask
import com.noircover.app.core.SubjectMaskGeometry
import com.noircover.app.core.SubjectMetrics
import com.noircover.app.data.ExportConfig
import com.noircover.app.data.ExportPreferencesRepository
import com.noircover.app.data.ExportResult
import com.noircover.app.data.PickerPreferences
import com.noircover.app.data.SubjectCenterAnchor
import com.noircover.app.data.SubjectPreferences
import com.noircover.app.imaging.ExportPipeline
import com.noircover.app.imaging.ImageLoader
import com.noircover.app.imaging.LoadedSourceImage
import com.noircover.app.imaging.ParentalAdvisoryRenderer
import com.noircover.app.imaging.SegmentationEngine
import com.noircover.app.imaging.SubjectSegmenter
import com.noircover.app.imaging.toMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

enum class EditorControlTab {
    CROP,
    TRANSFORM,
    SUBJECT
}

data class BatchExportProgress(
    val currentItemNumber: Int,
    val completed: Int,
    val total: Int,
    val exportedCount: Int,
    val failedCount: Int,
    val isCancelling: Boolean = false
)

data class BatchSummaryState(
    val results: List<ExportResult>,
    val totalCount: Int,
    val skippedCount: Int,
    val failedItems: List<Pair<Int, String>>
)

data class EditorUiState(
    val loadedImage: LoadedSourceImage? = null,
    val isLoadingImage: Boolean = false,
    val crop: IntCropSquare? = null,
    val transform: ImageTransform = ImageTransform(),
    val orientedPreviewBitmap: Bitmap? = null,
    val orientedPreviewLuma: ByteArray? = null,
    val activeControlTab: EditorControlTab = EditorControlTab.CROP,
    val isStraightening: Boolean = false,
    val showGrid: Boolean = true,
    val nudgeStep: Int = 1,
    val gradedPreviewBitmap: Bitmap? = null,
    val isRecomputingPreview: Boolean = false,
    val activeExportConfig: ExportConfig = ExportConfig(),
    val defaultExportConfig: ExportConfig = ExportConfig(),
    val pickerPreferences: PickerPreferences = PickerPreferences(),
    val subjectPreferences: SubjectPreferences = SubjectPreferences(),
    val subjectEnabled: Boolean = true,
    val subjectAnchor: SubjectCenterAnchor = SubjectCenterAnchor.BOUNDING_BOX,
    val subjectMask: SubjectMask? = null,
    val subjectOverlayBitmap: Bitmap? = null,
    val subjectMetrics: SubjectMetrics? = null,
    val subjectEngine: SegmentationEngine? = null,
    val subjectNotFound: Boolean = false,
    val isDetectingSubject: Boolean = false,
    val isCircleSelectMode: Boolean = false,
    val interactiveSession: InteractivePromptSession = InteractivePromptSession(),
    val tapPinPositive: Boolean = true,
    val isRefineMaskOpen: Boolean = false,
    val batchQueue: BatchQueueState = BatchQueueState(),
    val batchExportProgress: BatchExportProgress? = null,
    val batchSummary: BatchSummaryState? = null,
    val isExporting: Boolean = false,
    val exportResult: ExportResult? = null,
    val errorMessage: String? = null
) {
    val baseWidth: Int
        get() = loadedImage?.sourceWidth ?: 0

    val baseHeight: Int
        get() = loadedImage?.sourceHeight ?: 0

    val hudSourceWidth: Int
        get() {
            val loaded = loadedImage ?: return 0
            return transform.cardinalDimensions(loaded.sourceWidth, loaded.sourceHeight).first
        }

    val hudSourceHeight: Int
        get() {
            val loaded = loadedImage ?: return 0
            return transform.cardinalDimensions(loaded.sourceWidth, loaded.sourceHeight).second
        }

    val canvasWidth: Int
        get() {
            if (loadedImage == null) return 0
            return CropGeometry.rotatedCanvasSize(baseWidth, baseHeight, transform.normalizedRotation).first
        }

    val canvasHeight: Int
        get() {
            if (loadedImage == null) return 0
            return CropGeometry.rotatedCanvasSize(baseWidth, baseHeight, transform.normalizedRotation).second
        }
}

class EditorViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val preferencesRepo = ExportPreferencesRepository(appContext)
    val badgeRenderer = ParentalAdvisoryRenderer(appContext)
    private val subjectSegmenter = SubjectSegmenter(appContext)

    private val _uiState = MutableStateFlow(EditorUiState())
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    private val batchExportedResults = LinkedHashMap<Long, ExportResult>()
    private var previewJob: Job? = null
    private var transformJob: Job? = null
    private var loadJob: Job? = null
    private var subjectJob: Job? = null
    private var batchExportJob: Job? = null
    @Volatile
    private var cancelBatchRequested: Boolean = false
    private var isInteracting: Boolean = false
    private var currentHasManualCrop: Boolean = false
    private var straightenAnchorCrop: IntCropSquare? = null
    private var straightenAnchorAngle: Float = 0f

    init {
        viewModelScope.launch {
            preferencesRepo.defaultExportConfig.collect { defaults ->
                _uiState.update { state ->
                    val shouldMirrorActive = state.loadedImage == null
                    state.copy(
                        defaultExportConfig = defaults,
                        activeExportConfig = if (shouldMirrorActive) defaults else state.activeExportConfig
                    )
                }
            }
        }
        viewModelScope.launch {
            preferencesRepo.pickerPreferences.collect { pickerPrefs ->
                _uiState.update { it.copy(pickerPreferences = pickerPrefs) }
            }
        }
        viewModelScope.launch {
            preferencesRepo.subjectPreferences.collect { subjectPrefs ->
                _uiState.update { state ->
                    if (state.loadedImage == null) {
                        state.copy(
                            subjectPreferences = subjectPrefs,
                            subjectEnabled = subjectPrefs.enabledByDefault,
                            subjectAnchor = subjectPrefs.defaultAnchor
                        )
                    } else {
                        state.copy(subjectPreferences = subjectPrefs)
                    }
                }
            }
        }
    }

    override fun onCleared() {
        subjectJob?.cancel()
        subjectSegmenter.close()
        super.onCleared()
    }

    fun loadImage(uri: Uri) {
        openImages(listOf(uri), appendToQueue = false)
    }

    fun openImages(uris: List<Uri>, appendToQueue: Boolean = false) {
        if (uris.isEmpty()) return
        val state = _uiState.value

        if (appendToQueue && state.loadedImage != null) {
            val timestamp = currentTimestamp()
            val withCurrentFlushed = ensureAndFlushCurrentDraft(state, timestamp)
            val appended = BatchQueueController.appendUris(
                state = withCurrentFlushed,
                uris = uris.map { it.toString() },
                fallbackTimestamp = timestamp
            )
            _uiState.update {
                it.copy(
                    batchQueue = appended,
                    batchSummary = null,
                    exportResult = null,
                    errorMessage = null
                )
            }
            return
        }

        // Fresh single or batch session.
        batchExportJob?.cancel()
        loadJob?.cancel()
        transformJob?.cancel()
        previewJob?.cancel()
        subjectJob?.cancel()
        cancelBatchRequested = false
        currentHasManualCrop = false
        straightenAnchorCrop = null
        batchExportedResults.clear()

        val sessionQueue = BatchQueueController.startSession(
            uris = uris.map { it.toString() },
            sessionTimestamp = currentTimestamp()
        )

        loadJob = viewModelScope.launch {
            val defaults = preferencesRepo.defaultExportConfig.first()
            val subjectDefaults = preferencesRepo.subjectPreferences.first()
            _uiState.update {
                it.copy(
                    batchQueue = sessionQueue,
                    defaultExportConfig = defaults,
                    activeExportConfig = defaults,
                    subjectPreferences = subjectDefaults,
                    subjectEnabled = subjectDefaults.enabledByDefault,
                    subjectAnchor = subjectDefaults.defaultAnchor,
                    subjectMask = null,
                    subjectOverlayBitmap = null,
                    subjectMetrics = null,
                    subjectEngine = null,
                    subjectNotFound = false,
                    isDetectingSubject = false,
                    isCircleSelectMode = false,
                    interactiveSession = InteractivePromptSession(),
                    tapPinPositive = true,
                    isRefineMaskOpen = false,
                    batchExportProgress = null,
                    batchSummary = null,
                    exportResult = null,
                    errorMessage = null
                )
            }
            loadQueueItemInternal(targetIndex = 0, savePreviousDraft = false)
        }
    }

    fun goToPreviousQueueItem() {
        val state = _uiState.value
        if (!state.batchQueue.hasPrevious || state.isExporting || state.batchExportProgress != null) return
        jumpToQueueItem(state.batchQueue.currentIndex - 1)
    }

    fun goToNextQueueItem() {
        val state = _uiState.value
        if (!state.batchQueue.hasNext || state.isExporting || state.batchExportProgress != null) return
        jumpToQueueItem(state.batchQueue.currentIndex + 1)
    }

    fun jumpToQueueItem(index: Int) {
        val state = _uiState.value
        if (state.isExporting || state.batchExportProgress != null) return
        if (index !in state.batchQueue.items.indices) return
        if (index == state.batchQueue.currentIndex && state.loadedImage != null) return

        loadJob?.cancel()
        transformJob?.cancel()
        previewJob?.cancel()
        subjectJob?.cancel()
        straightenAnchorCrop = null

        loadJob = viewModelScope.launch {
            loadQueueItemInternal(targetIndex = index, savePreviousDraft = true)
        }
    }

    fun skipCurrentQueueItem() {
        val state = _uiState.value
        if (!state.batchQueue.isBatchSession || state.isExporting || state.batchExportProgress != null) return

        val flushed = flushCurrentDraft(state.batchQueue, state)
        val advance = BatchQueueController.markSkippedAndAdvance(flushed, flushed.currentIndex)

        if (advance.allFinished) {
            _uiState.update {
                it.copy(
                    batchQueue = advance.state,
                    batchSummary = buildSummary(advance.state)
                )
            }
        } else {
            _uiState.update { it.copy(batchQueue = advance.state) }
            loadJob?.cancel()
            transformJob?.cancel()
            previewJob?.cancel()
            straightenAnchorCrop = null
            loadJob = viewModelScope.launch {
                loadQueueItemInternal(targetIndex = advance.state.currentIndex, savePreviousDraft = false)
            }
        }
    }

    fun removeQueueItem(index: Int) {
        val state = _uiState.value
        if (state.isExporting || state.batchExportProgress != null) return
        if (index !in state.batchQueue.items.indices) return

        val removed = state.batchQueue.items[index]
        val wasCurrent = index == state.batchQueue.currentIndex
        val flushed = if (!wasCurrent) flushCurrentDraft(state.batchQueue, state) else state.batchQueue
        val nextQueue = BatchQueueController.removeAt(flushed, index)
        batchExportedResults.remove(removed.id)

        if (nextQueue.items.isEmpty()) {
            loadJob?.cancel()
            transformJob?.cancel()
            previewJob?.cancel()
            straightenAnchorCrop = null
            _uiState.update {
                it.copy(
                    loadedImage = null,
                    isLoadingImage = false,
                    crop = null,
                    transform = ImageTransform(),
                    orientedPreviewBitmap = null,
                    orientedPreviewLuma = null,
                    gradedPreviewBitmap = null,
                    batchQueue = nextQueue,
                    batchSummary = null,
                    exportResult = null
                )
            }
            return
        }

        _uiState.update { it.copy(batchQueue = nextQueue) }
        if (wasCurrent) {
            loadJob?.cancel()
            transformJob?.cancel()
            previewJob?.cancel()
            straightenAnchorCrop = null
            loadJob = viewModelScope.launch {
                loadQueueItemInternal(targetIndex = nextQueue.currentIndex, savePreviousDraft = false)
            }
        }
    }

    private suspend fun loadQueueItemInternal(targetIndex: Int, savePreviousDraft: Boolean) {
        val currentState = _uiState.value
        val baseQueue = if (savePreviousDraft) {
            flushCurrentDraft(currentState.batchQueue, currentState)
        } else {
            currentState.batchQueue
        }
        val jumpedQueue = BatchQueueController.jumpTo(baseQueue, targetIndex)
        val item = jumpedQueue.currentItem ?: return

        _uiState.update {
            it.copy(
                batchQueue = jumpedQueue,
                isLoadingImage = true,
                errorMessage = null,
                exportResult = null
            )
        }

        try {
            val loaded = ImageLoader.load(appContext, Uri.parse(item.uriString))
            val restoredTransform = item.transform
            val baseW = loaded.sourceWidth
            val baseH = loaded.sourceHeight
            val restoredCrop = if (item.crop != null) {
                CropGeometry.clampRotated(item.crop, baseW, baseH, restoredTransform.normalizedRotation)
            } else {
                CropGeometry.initialCrop(baseW, baseH)
            }
            val restoredMask = item.subjectMask
            val restoredOverlay = restoredMask?.let { buildSubjectOverlayBitmap(it) }
            val restoredMetrics = restoredMask?.let {
                SubjectMaskGeometry.computeMetricsInRotatedCanvas(it, baseW, baseH, restoredTransform)
            }
            currentHasManualCrop = item.hasManualCrop

            val (orientedBmp, orientedLuma) = withContext(Dispatchers.Default) {
                val orient = restoredTransform.baseFlipOrientation
                if (ExifOrientationMapper.isIdentity(orient)) {
                    loaded.previewBitmap to loaded.previewLuma
                } else {
                    val bmp = ImageLoader.applyExifOrientationExact(
                        input = loaded.previewBitmap,
                        exifOrientation = orient,
                        recycleInput = false
                    )
                    val (luma, _) = ExifOrientationMapper.transformBytesForward(
                        rawBytes = loaded.previewLuma,
                        rawW = loaded.previewBitmap.width,
                        rawH = loaded.previewBitmap.height,
                        orientation = orient
                    )
                    bmp to luma
                }
            }

            val queueWithDraft = BatchQueueController.saveDraft(
                state = _uiState.value.batchQueue,
                index = targetIndex,
                crop = restoredCrop,
                transform = restoredTransform,
                subjectMask = restoredMask,
                hasManualCrop = item.hasManualCrop
            )

            _uiState.update {
                it.copy(
                    loadedImage = loaded,
                    isLoadingImage = false,
                    crop = restoredCrop,
                    transform = restoredTransform,
                    orientedPreviewBitmap = orientedBmp,
                    orientedPreviewLuma = orientedLuma,
                    activeControlTab = EditorControlTab.CROP,
                    isStraightening = false,
                    gradedPreviewBitmap = null,
                    subjectMask = restoredMask,
                    subjectOverlayBitmap = restoredOverlay,
                    subjectMetrics = restoredMetrics,
                    subjectEngine = if (restoredMask != null) SegmentationEngine.MANUAL else null,
                    subjectNotFound = false,
                    isDetectingSubject = false,
                    isCircleSelectMode = false,
                    interactiveSession = InteractivePromptSession(),
                    tapPinPositive = true,
                    isRefineMaskOpen = false,
                    batchQueue = queueWithDraft,
                    errorMessage = null
                )
            }

            recomputeGradedPreview(
                loaded = loaded,
                orientedBitmap = orientedBmp,
                orientedLuma = orientedLuma,
                transform = restoredTransform,
                crop = restoredCrop,
                delayMs = 0L
            )

            if (_uiState.value.subjectEnabled && restoredMask == null) {
                detectMainSubject(autoCenter = !item.hasManualCrop)
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            val msg = t.message?.takeIf { m -> m.isNotBlank() }
                ?: "Could not open image. Please try another file."
            _uiState.update {
                val failedQueue = if (it.batchQueue.isBatchSession) {
                    BatchQueueController.markFailed(it.batchQueue, targetIndex, msg)
                } else {
                    it.batchQueue
                }
                it.copy(
                    isLoadingImage = false,
                    batchQueue = failedQueue,
                    errorMessage = msg
                )
            }
        }
    }

    fun selectControlTab(tab: EditorControlTab) {
        _uiState.update { state ->
            val leavingSubject = tab != EditorControlTab.SUBJECT
            state.copy(
                activeControlTab = tab,
                isCircleSelectMode = if (leavingSubject) false else state.isCircleSelectMode,
                interactiveSession = if (leavingSubject) InteractivePromptSession() else state.interactiveSession,
                tapPinPositive = if (leavingSubject) true else state.tapPinPositive
            )
        }
    }

    fun onInteractionStart() {
        isInteracting = true
        previewJob?.cancel()
    }

    fun onCropChanged(newCrop: IntCropSquare) {
        val state = _uiState.value
        val loaded = state.loadedImage ?: return
        val clamped = CropGeometry.clampRotated(
            newCrop,
            loaded.sourceWidth,
            loaded.sourceHeight,
            state.transform.normalizedRotation
        )
        currentHasManualCrop = true
        _uiState.update { it.copy(crop = clamped) }
    }

    fun onInteractionEnd() {
        isInteracting = false
        val state = _uiState.value
        val loaded = state.loadedImage ?: return
        val orientedBmp = state.orientedPreviewBitmap ?: return
        val orientedLuma = state.orientedPreviewLuma ?: return
        val crop = state.crop ?: return
        recomputeGradedPreview(loaded, orientedBmp, orientedLuma, state.transform, crop, delayMs = 90L)
    }

    fun nudge(direction: NudgeDirection, fromHoldRepeat: Boolean = false) {
        val state = _uiState.value
        val loaded = state.loadedImage ?: return
        val orientedBmp = state.orientedPreviewBitmap ?: return
        val orientedLuma = state.orientedPreviewLuma ?: return
        val crop = state.crop ?: return
        val next = CropGeometry.nudgeRotated(
            crop = crop,
            direction = direction,
            stepPx = state.nudgeStep,
            baseW = loaded.sourceWidth,
            baseH = loaded.sourceHeight,
            straightenDegrees = state.transform.normalizedRotation
        )
        if (next == crop) return
        currentHasManualCrop = true
        _uiState.update { it.copy(crop = next) }
        if (!fromHoldRepeat && !isInteracting) {
            recomputeGradedPreview(loaded, orientedBmp, orientedLuma, state.transform, next, delayMs = 50L)
        }
    }

    fun toggleNudgeStep() {
        _uiState.update { state ->
            state.copy(nudgeStep = if (state.nudgeStep == 1) 10 else 1)
        }
    }

    fun centerCrop() {
        val state = _uiState.value
        val loaded = state.loadedImage ?: return
        val orientedBmp = state.orientedPreviewBitmap ?: return
        val orientedLuma = state.orientedPreviewLuma ?: return
        val crop = state.crop ?: return
        val metrics = state.subjectMetrics
        val centered = if (state.subjectEnabled && metrics != null) {
            SubjectMaskGeometry.centerOnSubjectPreservingSize(
                crop = crop,
                metrics = metrics,
                anchor = state.subjectAnchor,
                baseW = loaded.sourceWidth,
                baseH = loaded.sourceHeight,
                rotationDegrees = state.transform.normalizedRotation
            )
        } else {
            CropGeometry.centerPreservingSizeRotated(
                crop = crop,
                baseW = loaded.sourceWidth,
                baseH = loaded.sourceHeight,
                straightenDegrees = state.transform.normalizedRotation
            )
        }
        _uiState.update { it.copy(crop = centered) }
        recomputeGradedPreview(loaded, orientedBmp, orientedLuma, state.transform, centered, delayMs = 0L)
    }

    fun centerOnSubject() {
        val state = _uiState.value
        val loaded = state.loadedImage ?: return
        val orientedBmp = state.orientedPreviewBitmap ?: return
        val orientedLuma = state.orientedPreviewLuma ?: return
        val crop = state.crop ?: return
        val metrics = state.subjectMetrics ?: run {
            detectMainSubject(autoCenter = true)
            return
        }
        val centered = SubjectMaskGeometry.centerOnSubjectPreservingSize(
            crop = crop,
            metrics = metrics,
            anchor = state.subjectAnchor,
            baseW = loaded.sourceWidth,
            baseH = loaded.sourceHeight,
            rotationDegrees = state.transform.normalizedRotation
        )
        _uiState.update { it.copy(crop = centered) }
        recomputeGradedPreview(loaded, orientedBmp, orientedLuma, state.transform, centered, delayMs = 0L)
    }

    fun fitSubjectCrop() {
        val state = _uiState.value
        val loaded = state.loadedImage ?: return
        val orientedBmp = state.orientedPreviewBitmap ?: return
        val orientedLuma = state.orientedPreviewLuma ?: return
        val metrics = state.subjectMetrics ?: return
        val fitted = SubjectMaskGeometry.fitSubjectCrop(
            metrics = metrics,
            anchor = state.subjectAnchor,
            baseW = loaded.sourceWidth,
            baseH = loaded.sourceHeight,
            rotationDegrees = state.transform.normalizedRotation
        )
        currentHasManualCrop = true
        _uiState.update { it.copy(crop = fitted) }
        recomputeGradedPreview(loaded, orientedBmp, orientedLuma, state.transform, fitted, delayMs = 0L)
    }

    fun toggleSubjectEnabled() {
        val next = !_uiState.value.subjectEnabled
        viewModelScope.launch { preferencesRepo.saveSubjectEnabled(next) }
        _uiState.update {
            it.copy(
                subjectEnabled = next,
                isCircleSelectMode = if (next) it.isCircleSelectMode else false
            )
        }
        if (next && _uiState.value.loadedImage != null && _uiState.value.subjectMask == null) {
            detectMainSubject(autoCenter = true)
        }
    }

    fun toggleSubjectAnchor() {
        val state = _uiState.value
        val nextAnchor = if (state.subjectAnchor == SubjectCenterAnchor.BOUNDING_BOX) {
            SubjectCenterAnchor.CENTROID
        } else {
            SubjectCenterAnchor.BOUNDING_BOX
        }
        _uiState.update { it.copy(subjectAnchor = nextAnchor) }
        val loaded = state.loadedImage ?: return
        val orientedBmp = state.orientedPreviewBitmap ?: return
        val orientedLuma = state.orientedPreviewLuma ?: return
        val crop = state.crop ?: return
        val metrics = state.subjectMetrics ?: return
        if (state.subjectEnabled) {
            val centered = SubjectMaskGeometry.centerOnSubjectPreservingSize(
                crop = crop,
                metrics = metrics,
                anchor = nextAnchor,
                baseW = loaded.sourceWidth,
                baseH = loaded.sourceHeight,
                rotationDegrees = state.transform.normalizedRotation
            )
            _uiState.update { it.copy(crop = centered) }
            recomputeGradedPreview(loaded, orientedBmp, orientedLuma, state.transform, centered, delayMs = 0L)
        }
    }

    fun detectMainSubject(autoCenter: Boolean = true) {
        val state = _uiState.value
        val loaded = state.loadedImage ?: return
        subjectJob?.cancel()
        _uiState.update {
            it.copy(
                isDetectingSubject = true,
                subjectNotFound = false,
                interactiveSession = InteractivePromptSession(),
                tapPinPositive = true
            )
        }
        subjectJob = viewModelScope.launch {
            val result = subjectSegmenter.detectMainSubject(loaded.previewBitmap, loaded.uri)
            val current = _uiState.value
            if (current.loadedImage?.uri != loaded.uri) return@launch

            if (result == null) {
                _uiState.update {
                    it.copy(
                        isDetectingSubject = false,
                        subjectNotFound = true
                    )
                }
                return@launch
            }

            val overlay = withContext(Dispatchers.Default) { buildSubjectOverlayBitmap(result.mask) }
            val metrics = SubjectMaskGeometry.computeMetricsInRotatedCanvas(
                mask = result.mask,
                baseW = loaded.sourceWidth,
                baseH = loaded.sourceHeight,
                transform = current.transform
            )

            val shouldCenter = autoCenter && current.subjectEnabled && metrics != null
            val nextCrop = if (shouldCenter && current.crop != null) {
                SubjectMaskGeometry.centerOnSubjectPreservingSize(
                    crop = current.crop,
                    metrics = metrics!!,
                    anchor = current.subjectAnchor,
                    baseW = loaded.sourceWidth,
                    baseH = loaded.sourceHeight,
                    rotationDegrees = current.transform.normalizedRotation
                )
            } else {
                current.crop
            }

            _uiState.update {
                it.copy(
                    subjectMask = result.mask,
                    subjectOverlayBitmap = overlay,
                    subjectMetrics = metrics,
                    subjectEngine = result.engine,
                    subjectNotFound = metrics == null,
                    isDetectingSubject = false,
                    crop = nextCrop
                )
            }

            if (shouldCenter && nextCrop != null && nextCrop != current.crop) {
                val orientedBmp = current.orientedPreviewBitmap ?: loaded.previewBitmap
                val orientedLuma = current.orientedPreviewLuma ?: loaded.previewLuma
                recomputeGradedPreview(loaded, orientedBmp, orientedLuma, current.transform, nextCrop, delayMs = 0L)
            }
        }
    }

    fun toggleCircleSelectMode() {
        _uiState.update { state ->
            if (!state.subjectEnabled) return@update state
            val nextMode = !state.isCircleSelectMode
            state.copy(
                isCircleSelectMode = nextMode,
                interactiveSession = if (!nextMode) InteractivePromptSession() else state.interactiveSession,
                tapPinPositive = if (!nextMode) true else state.tapPinPositive
            )
        }
    }

    fun setTapPinPolarity(positive: Boolean) {
        _uiState.update { it.copy(tapPinPositive = positive) }
    }

    fun resetInteractiveSession() {
        subjectJob?.cancel()
        _uiState.update {
            it.copy(
                interactiveSession = InteractivePromptSession(),
                tapPinPositive = true,
                isDetectingSubject = false,
                subjectNotFound = false
            )
        }
    }

    fun undoLastPromptPin() {
        val state = _uiState.value
        val loaded = state.loadedImage ?: return
        if (state.interactiveSession.userPins.isEmpty()) return
        subjectJob?.cancel()
        val popped = state.interactiveSession.withoutLastPin()
        if (popped.isEmpty) {
            _uiState.update {
                it.copy(
                    interactiveSession = popped,
                    isDetectingSubject = false,
                    subjectNotFound = false
                )
            }
            return
        }
        _uiState.update {
            it.copy(
                interactiveSession = popped,
                isDetectingSubject = true,
                subjectNotFound = false
            )
        }
        subjectJob = viewModelScope.launch {
            val result = subjectSegmenter.segmentFromSession(
                sourceBitmap = loaded.previewBitmap,
                session = popped,
                cacheKey = loaded.uri
            )
            applyInteractiveSubjectResult(loaded, result)
        }
    }

    fun onTapSelectPoint(pointBaseNorm: NormPoint) {
        val state = _uiState.value
        val loaded = state.loadedImage ?: return
        subjectJob?.cancel()
        val positive = if (state.interactiveSession.isEmpty) true else state.tapPinPositive
        val nextSession = state.interactiveSession.withAddedPin(pointBaseNorm, positive)
        _uiState.update {
            it.copy(
                interactiveSession = nextSession,
                isDetectingSubject = true,
                subjectNotFound = false
            )
        }
        subjectJob = viewModelScope.launch {
            val result = subjectSegmenter.segmentFromSession(
                sourceBitmap = loaded.previewBitmap,
                session = nextSession,
                cacheKey = loaded.uri
            )
            applyInteractiveSubjectResult(loaded, result)
        }
    }

    fun onCircleSelectDrawn(polygonBaseNorm: List<NormPoint>) {
        val state = _uiState.value
        val loaded = state.loadedImage ?: return
        if (polygonBaseNorm.size < 3) return
        subjectJob?.cancel()
        val (mw, mh) = SubjectMaskGeometry.maskDimensionsFor(
            loaded.previewBitmap.width,
            loaded.previewBitmap.height,
            SubjectMaskGeometry.DEFAULT_MASK_MAX_EDGE
        )
        val nextSession = InteractivePromptSession.fromCircle(polygonBaseNorm, mw, mh)
        _uiState.update {
            it.copy(
                interactiveSession = nextSession,
                tapPinPositive = true,
                isDetectingSubject = true,
                subjectNotFound = false
            )
        }
        subjectJob = viewModelScope.launch {
            val result = subjectSegmenter.segmentFromSession(
                sourceBitmap = loaded.previewBitmap,
                session = nextSession,
                cacheKey = loaded.uri
            )
            applyInteractiveSubjectResult(loaded, result)
        }
    }

    private suspend fun applyInteractiveSubjectResult(
        loaded: LoadedSourceImage,
        result: com.noircover.app.imaging.SubjectDetectionResult?
    ) {
        val current = _uiState.value
        if (current.loadedImage?.uri != loaded.uri) return
        if (result == null || result.mask.isEmpty()) {
            _uiState.update { it.copy(isDetectingSubject = false, subjectNotFound = true) }
            return
        }
        val overlay = withContext(Dispatchers.Default) { buildSubjectOverlayBitmap(result.mask) }
        val metrics = SubjectMaskGeometry.computeMetricsInRotatedCanvas(
            mask = result.mask,
            baseW = loaded.sourceWidth,
            baseH = loaded.sourceHeight,
            transform = current.transform
        )
        val nextCrop = if (current.subjectEnabled && metrics != null && current.crop != null) {
            SubjectMaskGeometry.centerOnSubjectPreservingSize(
                crop = current.crop,
                metrics = metrics,
                anchor = current.subjectAnchor,
                baseW = loaded.sourceWidth,
                baseH = loaded.sourceHeight,
                rotationDegrees = current.transform.normalizedRotation
            )
        } else {
            current.crop
        }
        _uiState.update {
            it.copy(
                subjectMask = result.mask,
                subjectOverlayBitmap = overlay,
                subjectMetrics = metrics,
                subjectEngine = result.engine,
                subjectNotFound = metrics == null,
                isDetectingSubject = false,
                crop = nextCrop
            )
        }
        if (nextCrop != null && nextCrop != current.crop) {
            val orientedBmp = current.orientedPreviewBitmap ?: loaded.previewBitmap
            val orientedLuma = current.orientedPreviewLuma ?: loaded.previewLuma
            recomputeGradedPreview(loaded, orientedBmp, orientedLuma, current.transform, nextCrop, delayMs = 0L)
        }
    }

    fun clearSubjectMask() {
        subjectJob?.cancel()
        _uiState.update {
            it.copy(
                subjectMask = null,
                subjectOverlayBitmap = null,
                subjectMetrics = null,
                subjectEngine = null,
                subjectNotFound = false,
                isDetectingSubject = false,
                isCircleSelectMode = false,
                interactiveSession = InteractivePromptSession(),
                tapPinPositive = true
            )
        }
    }

    fun openRefineMask() {
        _uiState.update {
            it.copy(
                isCircleSelectMode = false,
                interactiveSession = InteractivePromptSession(),
                tapPinPositive = true,
                isRefineMaskOpen = true
            )
        }
    }

    fun closeRefineMask() {
        _uiState.update { it.copy(isRefineMaskOpen = false) }
    }

    suspend fun autoDetectMaskForRefine(): SubjectMask? {
        val loaded = _uiState.value.loadedImage ?: return null
        return subjectSegmenter.detectMainSubject(loaded.previewBitmap, loaded.uri)?.mask
    }

    suspend fun magicSessionForRefine(
        existingMask: SubjectMask?,
        session: InteractivePromptSession,
        mode: MaskCombineMode
    ): SubjectMask? {
        val loaded = _uiState.value.loadedImage ?: return null
        val res = subjectSegmenter.segmentFromSession(
            sourceBitmap = loaded.previewBitmap,
            session = session,
            cacheKey = loaded.uri
        ) ?: return null
        return SubjectMaskGeometry.combineMasks(existingMask, res.mask, mode)
    }

    suspend fun magicTapForRefine(
        existingMask: SubjectMask?,
        tapBaseNorm: NormPoint,
        mode: MaskCombineMode
    ): SubjectMask? {
        val loaded = _uiState.value.loadedImage ?: return null
        val res = subjectSegmenter.segmentFromTap(
            sourceBitmap = loaded.previewBitmap,
            tapBaseNorm = tapBaseNorm,
            cacheKey = loaded.uri
        ) ?: return null
        return SubjectMaskGeometry.combineMasks(existingMask, res.mask, mode)
    }

    suspend fun magicCircleForRefine(
        existingMask: SubjectMask?,
        polygonBaseNorm: List<NormPoint>,
        mode: MaskCombineMode
    ): SubjectMask? {
        val loaded = _uiState.value.loadedImage ?: return null
        val res = subjectSegmenter.segmentFromCircle(
            sourceBitmap = loaded.previewBitmap,
            polygonBaseNorm = polygonBaseNorm,
            cacheKey = loaded.uri
        ) ?: return null
        return SubjectMaskGeometry.combineMasks(existingMask, res.mask, mode)
    }

    fun applyRefinedMask(newMask: SubjectMask?, autoCenter: Boolean) {
        val state = _uiState.value
        val loaded = state.loadedImage ?: return
        val cleanMask = newMask?.takeUnless { it.isEmpty() }
        val overlay = cleanMask?.let { buildSubjectOverlayBitmap(it) }
        val metrics = cleanMask?.let {
            SubjectMaskGeometry.computeMetricsInRotatedCanvas(
                mask = it,
                baseW = loaded.sourceWidth,
                baseH = loaded.sourceHeight,
                transform = state.transform
            )
        }
        val nextCrop = if (autoCenter && metrics != null && state.crop != null) {
            SubjectMaskGeometry.centerOnSubjectPreservingSize(
                crop = state.crop,
                metrics = metrics,
                anchor = state.subjectAnchor,
                baseW = loaded.sourceWidth,
                baseH = loaded.sourceHeight,
                rotationDegrees = state.transform.normalizedRotation
            )
        } else {
            state.crop
        }
        _uiState.update {
            it.copy(
                isRefineMaskOpen = false,
                subjectEnabled = if (cleanMask != null) true else it.subjectEnabled,
                subjectMask = cleanMask,
                subjectOverlayBitmap = overlay,
                subjectMetrics = metrics,
                subjectEngine = if (cleanMask != null) SegmentationEngine.MANUAL else null,
                subjectNotFound = false,
                crop = nextCrop
            )
        }
        if (nextCrop != null && nextCrop != state.crop) {
            val orientedBmp = state.orientedPreviewBitmap ?: loaded.previewBitmap
            val orientedLuma = state.orientedPreviewLuma ?: loaded.previewLuma
            recomputeGradedPreview(loaded, orientedBmp, orientedLuma, state.transform, nextCrop, delayMs = 0L)
        }
    }

    fun fitMaxCrop() {
        val state = _uiState.value
        val loaded = state.loadedImage ?: return
        val orientedBmp = state.orientedPreviewBitmap ?: return
        val orientedLuma = state.orientedPreviewLuma ?: return
        val maxCrop = CropGeometry.fitMaxRotated(
            loaded.sourceWidth,
            loaded.sourceHeight,
            state.transform.normalizedRotation
        )
        _uiState.update { it.copy(crop = maxCrop) }
        recomputeGradedPreview(loaded, orientedBmp, orientedLuma, state.transform, maxCrop, delayMs = 0L)
    }

    fun rotateCw() = applyQuarterTurn(
        actionOrientation = ExifOrientationMapper.ORIENTATION_ROTATE_90,
        transformUpdater = { it.withRotate90Cw() }
    )

    fun rotateCcw() = applyQuarterTurn(
        actionOrientation = ExifOrientationMapper.ORIENTATION_ROTATE_270,
        transformUpdater = { it.withRotate90Ccw() }
    )

    fun flipHorizontal() = applyFlipAction(
        actionOrientation = ExifOrientationMapper.ORIENTATION_FLIP_HORIZONTAL,
        transformUpdater = { it.withFlipHorizontal() }
    )

    fun flipVertical() = applyFlipAction(
        actionOrientation = ExifOrientationMapper.ORIENTATION_FLIP_VERTICAL,
        transformUpdater = { it.withFlipVertical() }
    )

    private fun applyQuarterTurn(
        actionOrientation: Int,
        transformUpdater: (ImageTransform) -> ImageTransform
    ) {
        val state = _uiState.value
        val loaded = state.loadedImage ?: return
        val orientedBmp = state.orientedPreviewBitmap ?: return
        val orientedLuma = state.orientedPreviewLuma ?: return
        val crop = state.crop ?: return

        straightenAnchorCrop = null

        val prevCanvasW = state.canvasWidth
        val prevCanvasH = state.canvasHeight
        val nextTransform = transformUpdater(state.transform)
        val mappedCrop = ExifOrientationMapper.transformCropSquare(
            crop = crop,
            displayW = prevCanvasW,
            displayH = prevCanvasH,
            actionOrientation = actionOrientation
        )
        val clampedCrop = CropGeometry.clampRotated(
            crop = mappedCrop,
            baseW = loaded.sourceWidth,
            baseH = loaded.sourceHeight,
            straightenDegrees = nextTransform.normalizedRotation
        )
        val nextMetrics = state.subjectMask?.let {
            SubjectMaskGeometry.computeMetricsInRotatedCanvas(it, loaded.sourceWidth, loaded.sourceHeight, nextTransform)
        }

        _uiState.update { current ->
            if (current.loadedImage?.uri != loaded.uri) return@update current
            current.copy(
                transform = nextTransform,
                crop = clampedCrop,
                subjectMetrics = nextMetrics
            )
        }

        recomputeGradedPreview(
            loaded = loaded,
            orientedBitmap = orientedBmp,
            orientedLuma = orientedLuma,
            transform = nextTransform,
            crop = clampedCrop,
            delayMs = 0L
        )
    }

    private fun applyFlipAction(
        actionOrientation: Int,
        transformUpdater: (ImageTransform) -> ImageTransform
    ) {
        val state = _uiState.value
        val loaded = state.loadedImage ?: return
        val crop = state.crop ?: return

        transformJob?.cancel()
        previewJob?.cancel()
        straightenAnchorCrop = null

        val prevCanvasW = state.canvasWidth
        val prevCanvasH = state.canvasHeight
        val nextTransform = transformUpdater(state.transform)
        val mappedCrop = ExifOrientationMapper.transformCropSquare(
            crop = crop,
            displayW = prevCanvasW,
            displayH = prevCanvasH,
            actionOrientation = actionOrientation
        )
        val clampedCrop = CropGeometry.clampRotated(
            crop = mappedCrop,
            baseW = loaded.sourceWidth,
            baseH = loaded.sourceHeight,
            straightenDegrees = nextTransform.normalizedRotation
        )

        transformJob = viewModelScope.launch {
            val (orientedBmp, orientedLuma) = withContext(Dispatchers.Default) {
                val orient = nextTransform.baseFlipOrientation
                if (ExifOrientationMapper.isIdentity(orient)) {
                    loaded.previewBitmap to loaded.previewLuma
                } else {
                    val bmp = ImageLoader.applyExifOrientationExact(
                        input = loaded.previewBitmap,
                        exifOrientation = orient,
                        recycleInput = false
                    )
                    val (luma, _) = ExifOrientationMapper.transformBytesForward(
                        rawBytes = loaded.previewLuma,
                        rawW = loaded.previewBitmap.width,
                        rawH = loaded.previewBitmap.height,
                        orientation = orient
                    )
                    bmp to luma
                }
            }

            _uiState.update { current ->
                if (current.loadedImage?.uri != loaded.uri) return@update current
                val nextMetrics = current.subjectMask?.let {
                    SubjectMaskGeometry.computeMetricsInRotatedCanvas(
                        it, loaded.sourceWidth, loaded.sourceHeight, nextTransform
                    )
                }
                current.copy(
                    transform = nextTransform,
                    crop = clampedCrop,
                    orientedPreviewBitmap = orientedBmp,
                    orientedPreviewLuma = orientedLuma,
                    gradedPreviewBitmap = null,
                    subjectMetrics = nextMetrics
                )
            }

            recomputeGradedPreview(
                loaded = loaded,
                orientedBitmap = orientedBmp,
                orientedLuma = orientedLuma,
                transform = nextTransform,
                crop = clampedCrop,
                delayMs = 0L
            )
        }
    }

    fun onStraightenStart() {
        val state = _uiState.value
        val crop = state.crop ?: return
        isInteracting = true
        previewJob?.cancel()
        straightenAnchorCrop = crop
        straightenAnchorAngle = state.transform.normalizedRotation
        _uiState.update { it.copy(isStraightening = true) }
    }

    fun onStraightenChanged(rawDegrees: Float) {
        val state = _uiState.value
        val loaded = state.loadedImage ?: return
        val anchorCrop = straightenAnchorCrop ?: state.crop ?: return
        val anchorAngle = if (straightenAnchorCrop != null) straightenAnchorAngle else state.transform.normalizedRotation

        val nextTransform = state.transform.withRotation(rawDegrees, snapToCardinals = true)
        val nextCrop = CropGeometry.adjustCropForStraightenChange(
            anchorCrop = anchorCrop,
            anchorAngle = anchorAngle,
            newAngle = nextTransform.normalizedRotation,
            baseW = loaded.sourceWidth,
            baseH = loaded.sourceHeight
        )
        val nextMetrics = state.subjectMask?.let {
            SubjectMaskGeometry.computeMetricsInRotatedCanvas(
                it, loaded.sourceWidth, loaded.sourceHeight, nextTransform
            )
        }
        _uiState.update { it.copy(transform = nextTransform, crop = nextCrop, subjectMetrics = nextMetrics) }
    }

    fun onStraightenEnd() {
        isInteracting = false
        straightenAnchorCrop = null
        val state = _uiState.value
        _uiState.update { it.copy(isStraightening = false) }
        val loaded = state.loadedImage ?: return
        val orientedBmp = state.orientedPreviewBitmap ?: return
        val orientedLuma = state.orientedPreviewLuma ?: return
        val crop = state.crop ?: return
        recomputeGradedPreview(loaded, orientedBmp, orientedLuma, state.transform, crop, delayMs = 90L)
    }

    fun resetStraighten() {
        val state = _uiState.value
        val loaded = state.loadedImage ?: return
        val orientedBmp = state.orientedPreviewBitmap ?: return
        val orientedLuma = state.orientedPreviewLuma ?: return
        val crop = state.crop ?: return
        if (state.transform.isRotationZero) return

        straightenAnchorCrop = null
        val nextTransform = state.transform.withRotation(0f, snapToCardinals = false)
        val nextCrop = CropGeometry.adjustCropForStraightenChange(
            anchorCrop = crop,
            anchorAngle = state.transform.normalizedRotation,
            newAngle = 0f,
            baseW = loaded.sourceWidth,
            baseH = loaded.sourceHeight
        )
        val nextMetrics = state.subjectMask?.let {
            SubjectMaskGeometry.computeMetricsInRotatedCanvas(
                it, loaded.sourceWidth, loaded.sourceHeight, nextTransform
            )
        }
        _uiState.update { it.copy(transform = nextTransform, crop = nextCrop, subjectMetrics = nextMetrics) }
        recomputeGradedPreview(loaded, orientedBmp, orientedLuma, nextTransform, nextCrop, delayMs = 0L)
    }

    fun resetTransform() {
        val state = _uiState.value
        val loaded = state.loadedImage ?: return
        transformJob?.cancel()
        previewJob?.cancel()
        straightenAnchorCrop = null

        val identity = ImageTransform()
        val initialCrop = CropGeometry.initialCrop(loaded.sourceWidth, loaded.sourceHeight)
        val nextMetrics = state.subjectMask?.let {
            SubjectMaskGeometry.computeMetricsInRotatedCanvas(
                it, loaded.sourceWidth, loaded.sourceHeight, identity
            )
        }
        _uiState.update {
            it.copy(
                transform = identity,
                crop = initialCrop,
                orientedPreviewBitmap = loaded.previewBitmap,
                orientedPreviewLuma = loaded.previewLuma,
                isStraightening = false,
                subjectMetrics = nextMetrics
            )
        }
        recomputeGradedPreview(
            loaded = loaded,
            orientedBitmap = loaded.previewBitmap,
            orientedLuma = loaded.previewLuma,
            transform = identity,
            crop = initialCrop,
            delayMs = 0L
        )
    }

    fun toggleGrid() {
        _uiState.update { it.copy(showGrid = !it.showGrid) }
    }

    fun updateActiveExportConfig(config: ExportConfig) {
        _uiState.update { it.copy(activeExportConfig = config) }
    }

    fun saveSettings(
        exportConfig: ExportConfig,
        pickerPreferences: PickerPreferences,
        subjectPreferences: SubjectPreferences = _uiState.value.subjectPreferences
    ) {
        viewModelScope.launch {
            preferencesRepo.saveSettings(exportConfig, pickerPreferences, subjectPreferences)
            _uiState.update {
                it.copy(
                    defaultExportConfig = exportConfig,
                    activeExportConfig = exportConfig,
                    pickerPreferences = pickerPreferences,
                    subjectPreferences = subjectPreferences,
                    subjectEnabled = subjectPreferences.enabledByDefault,
                    subjectAnchor = subjectPreferences.defaultAnchor
                )
            }
        }
    }

    fun saveDefaultExportConfig(config: ExportConfig) {
        viewModelScope.launch {
            preferencesRepo.saveDefaults(config)
            _uiState.update {
                it.copy(
                    defaultExportConfig = config,
                    activeExportConfig = config
                )
            }
        }
    }

    fun exportCurrentCover() {
        val state = _uiState.value
        val loaded = state.loadedImage ?: return
        val crop = state.crop ?: return
        if (state.isExporting || state.batchExportProgress != null) return

        val isBatch = state.batchQueue.isBatchSession

        viewModelScope.launch {
            _uiState.update { it.copy(isExporting = true, errorMessage = null) }
            try {
                if (!isBatch) {
                    val result = ExportPipeline.export(
                        context = appContext,
                        loaded = loaded,
                        crop = crop,
                        config = state.activeExportConfig,
                        badgeRenderer = badgeRenderer,
                        transform = state.transform
                    )
                    _uiState.update {
                        it.copy(
                            isExporting = false,
                            exportResult = result
                        )
                    }
                    return@launch
                }

                // Batch mode: flush draft, export with collision-safe sequence, auto-advance.
                val flushedQueue = flushCurrentDraft(state.batchQueue, state)
                val currentIdx = flushedQueue.currentIndex
                val currentDraft = flushedQueue.items.getOrNull(currentIdx) ?: run {
                    _uiState.update { it.copy(isExporting = false) }
                    return@launch
                }

                val result = ExportPipeline.export(
                    context = appContext,
                    metadata = loaded.toMetadata(),
                    crop = crop,
                    config = state.activeExportConfig,
                    badgeRenderer = badgeRenderer,
                    transform = state.transform,
                    batchTimestamp = flushedQueue.sessionTimestamp.ifBlank { currentTimestamp() },
                    batchSequence = flushedQueue.nextSequenceNumber,
                    previewMaxEdge = BATCH_THUMB_MAX_EDGE
                )

                batchExportedResults[currentDraft.id] = result
                val advance = BatchQueueController.markExportedAndAdvance(
                    state = flushedQueue,
                    index = currentIdx,
                    exportedUriString = result.uri.toString(),
                    displayName = result.displayName,
                    sidePx = result.sidePx,
                    format = result.format,
                    fileSizeBytes = result.fileSizeBytes
                )

                if (advance.allFinished) {
                    _uiState.update {
                        it.copy(
                            isExporting = false,
                            batchQueue = advance.state,
                            batchSummary = buildSummary(advance.state)
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            isExporting = false,
                            batchQueue = advance.state
                        )
                    }
                    loadQueueItemInternal(targetIndex = advance.state.currentIndex, savePreviousDraft = false)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                val msg = t.message?.takeIf { m -> m.isNotBlank() }
                    ?: "Export failed. Please try again."
                _uiState.update {
                    val nextQueue = if (it.batchQueue.isBatchSession) {
                        BatchQueueController.markFailed(it.batchQueue, it.batchQueue.currentIndex, msg)
                    } else {
                        it.batchQueue
                    }
                    it.copy(
                        isExporting = false,
                        batchQueue = nextQueue,
                        errorMessage = msg
                    )
                }
            }
        }
    }

    fun exportAllRemaining() {
        val state = _uiState.value
        if (state.isExporting || state.batchExportProgress != null) return
        if (!state.batchQueue.isBatchSession) {
            exportCurrentCover()
            return
        }

        val flushedQueue = flushCurrentDraft(state.batchQueue, state)
        val pending = BatchQueueController.pendingIndices(flushedQueue)
        if (pending.isEmpty()) {
            _uiState.update {
                it.copy(
                    batchQueue = flushedQueue,
                    batchSummary = buildSummary(flushedQueue)
                )
            }
            return
        }

        val exportConfig = state.activeExportConfig
        val currentLoaded = state.loadedImage
        cancelBatchRequested = false

        batchExportJob = viewModelScope.launch {
            var workingQueue = flushedQueue
            var exportedCount = 0
            var failedCount = 0
            val total = pending.size

            _uiState.update {
                it.copy(
                    batchQueue = workingQueue,
                    errorMessage = null,
                    batchExportProgress = BatchExportProgress(
                        currentItemNumber = pending.first() + 1,
                        completed = 0,
                        total = total,
                        exportedCount = 0,
                        failedCount = 0
                    )
                )
            }

            try {
                for ((step, idx) in pending.withIndex()) {
                    if (cancelBatchRequested) break
                    val draft = workingQueue.items.getOrNull(idx) ?: continue

                    _uiState.update {
                        it.copy(
                            batchExportProgress = BatchExportProgress(
                                currentItemNumber = idx + 1,
                                completed = step,
                                total = total,
                                exportedCount = exportedCount,
                                failedCount = failedCount,
                                isCancelling = cancelBatchRequested
                            )
                        )
                    }

                    try {
                        val metadata = if (idx == workingQueue.currentIndex && currentLoaded != null) {
                            currentLoaded.toMetadata()
                        } else {
                            ImageLoader.loadMetadataOnly(appContext, Uri.parse(draft.uriString))
                        }
                        val itemTransform = draft.transform
                        val itemCrop = if (draft.crop != null) {
                            draft.crop
                        } else {
                            val baseCrop = CropGeometry.initialCrop(metadata.sourceWidth, metadata.sourceHeight)
                            if (state.subjectEnabled) {
                                val proxy = runCatching {
                                    ImageLoader.loadProxyBitmapForDetection(
                                        context = appContext,
                                        uri = Uri.parse(draft.uriString),
                                        meta = metadata
                                    )
                                }.getOrNull()
                                if (proxy != null) {
                                    try {
                                        val detected = subjectSegmenter.detectMainSubject(proxy)
                                        val metrics = detected?.mask?.let {
                                            SubjectMaskGeometry.computeMetricsInRotatedCanvas(
                                                mask = it,
                                                baseW = metadata.sourceWidth,
                                                baseH = metadata.sourceHeight,
                                                transform = itemTransform
                                            )
                                        }
                                        if (metrics != null) {
                                            SubjectMaskGeometry.centerOnSubjectPreservingSize(
                                                crop = baseCrop,
                                                metrics = metrics,
                                                anchor = state.subjectAnchor,
                                                baseW = metadata.sourceWidth,
                                                baseH = metadata.sourceHeight,
                                                rotationDegrees = itemTransform.normalizedRotation
                                            )
                                        } else {
                                            baseCrop
                                        }
                                    } finally {
                                        if (!proxy.isRecycled) proxy.recycle()
                                    }
                                } else {
                                    baseCrop
                                }
                            } else {
                                baseCrop
                            }
                        }

                        val result = ExportPipeline.export(
                            context = appContext,
                            metadata = metadata,
                            crop = itemCrop,
                            config = exportConfig,
                            badgeRenderer = badgeRenderer,
                            transform = itemTransform,
                            batchTimestamp = workingQueue.sessionTimestamp.ifBlank { currentTimestamp() },
                            batchSequence = workingQueue.nextSequenceNumber,
                            previewMaxEdge = BATCH_THUMB_MAX_EDGE
                        )
                        batchExportedResults[draft.id] = result
                        workingQueue = BatchQueueController.markExportedInPlace(
                            state = workingQueue,
                            index = idx,
                            exportedUriString = result.uri.toString(),
                            displayName = result.displayName,
                            sidePx = result.sidePx,
                            format = result.format,
                            fileSizeBytes = result.fileSizeBytes
                        )
                        exportedCount++
                    } catch (t: Throwable) {
                        if (t is CancellationException) throw t
                        val errMsg = t.message?.takeIf { m -> m.isNotBlank() } ?: "Export failed"
                        workingQueue = BatchQueueController.markFailed(workingQueue, idx, errMsg)
                        failedCount++
                    }
                }
            } finally {
                val cancelled = cancelBatchRequested
                cancelBatchRequested = false
                val remainingPending = BatchQueueController.pendingIndices(workingQueue)

                _uiState.update {
                    it.copy(
                        batchQueue = workingQueue,
                        batchExportProgress = null,
                        batchSummary = if (cancelled && remainingPending.isNotEmpty() && exportedCount == 0 && failedCount == 0) {
                            null
                        } else {
                            buildSummary(workingQueue)
                        }
                    )
                }

                if (cancelled && remainingPending.isNotEmpty()) {
                    loadQueueItemInternal(targetIndex = remainingPending.first(), savePreviousDraft = false)
                }
            }
        }
    }

    fun cancelBatchExport() {
        if (_uiState.value.batchExportProgress == null) return
        cancelBatchRequested = true
        _uiState.update { state ->
            state.copy(
                batchExportProgress = state.batchExportProgress?.copy(isCancelling = true)
            )
        }
    }

    fun dismissBatchSummary() {
        _uiState.update { it.copy(batchSummary = null) }
    }

    fun dismissExportResult() {
        _uiState.update { it.copy(exportResult = null) }
    }

    fun closeEditor() {
        val state = _uiState.value
        if (state.isExporting || state.batchExportProgress != null) return

        loadJob?.cancel()
        loadJob = null
        transformJob?.cancel()
        transformJob = null
        previewJob?.cancel()
        previewJob = null
        subjectJob?.cancel()
        subjectJob = null
        cancelBatchRequested = false
        isInteracting = false
        currentHasManualCrop = false
        straightenAnchorCrop = null
        straightenAnchorAngle = 0f
        batchExportedResults.clear()

        _uiState.update { current ->
            current.copy(
                loadedImage = null,
                isLoadingImage = false,
                crop = null,
                transform = ImageTransform(),
                orientedPreviewBitmap = null,
                orientedPreviewLuma = null,
                activeControlTab = EditorControlTab.CROP,
                isStraightening = false,
                gradedPreviewBitmap = null,
                isRecomputingPreview = false,
                subjectMask = null,
                subjectOverlayBitmap = null,
                subjectMetrics = null,
                subjectEngine = null,
                subjectNotFound = false,
                isDetectingSubject = false,
                isCircleSelectMode = false,
                interactiveSession = InteractivePromptSession(),
                tapPinPositive = true,
                isRefineMaskOpen = false,
                activeExportConfig = current.defaultExportConfig,
                batchQueue = BatchQueueState(),
                batchExportProgress = null,
                batchSummary = null,
                isExporting = false,
                exportResult = null,
                errorMessage = null
            )
        }
    }

    fun showMessage(message: String) {
        _uiState.update { it.copy(errorMessage = message) }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    private fun ensureAndFlushCurrentDraft(state: EditorUiState, fallbackTimestamp: String): BatchQueueState {
        val loaded = state.loadedImage ?: return state.batchQueue
        val crop = state.crop ?: return state.batchQueue
        val ensured = if (state.batchQueue.items.isEmpty()) {
            BatchQueueController.startSession(listOf(loaded.uri.toString()), fallbackTimestamp)
        } else {
            state.batchQueue
        }
        return BatchQueueController.saveDraft(
            state = ensured,
            index = ensured.currentIndex,
            crop = crop,
            transform = state.transform,
            subjectMask = state.subjectMask,
            hasManualCrop = currentHasManualCrop
        )
    }

    private fun flushCurrentDraft(queue: BatchQueueState, state: EditorUiState): BatchQueueState {
        val crop = state.crop ?: return queue
        return BatchQueueController.saveDraft(
            state = queue,
            index = queue.currentIndex,
            crop = crop,
            transform = state.transform,
            subjectMask = state.subjectMask,
            hasManualCrop = currentHasManualCrop
        )
    }

    private fun buildSubjectOverlayBitmap(mask: SubjectMask): Bitmap {
        val w = mask.width
        val h = mask.height
        val colors = IntArray(w * h)
        val tint = AndroidColor.argb(255, 74, 222, 222) // StudioColors.SubjectCyan
        val p = mask.pixels
        for (i in p.indices) {
            colors[i] = if (p[i].toInt() != 0) tint else 0
        }
        return Bitmap.createBitmap(colors, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun buildSummary(queue: BatchQueueState): BatchSummaryState {
        val results = queue.items.mapNotNull { batchExportedResults[it.id] }
        val failed = queue.items.mapIndexedNotNull { idx, item ->
            if (item.status == com.noircover.app.core.BatchItemStatus.FAILED) {
                (idx + 1) to (item.errorMessage ?: "Export failed")
            } else {
                null
            }
        }
        return BatchSummaryState(
            results = results,
            totalCount = queue.totalCount,
            skippedCount = queue.skippedCount,
            failedItems = failed
        )
    }

    private fun currentTimestamp(): String = LocalDateTime.now().format(SESSION_TIMESTAMP_FMT)

    /**
     * Recomputes crop-scoped adaptive B&W grading on the oriented preview luma buffer.
     * During drag/resize/hold/straighten, the previous gradedPreviewBitmap remains visible for instant 60/120fps motion.
     */
    private fun recomputeGradedPreview(
        loaded: LoadedSourceImage,
        orientedBitmap: Bitmap,
        orientedLuma: ByteArray,
        transform: ImageTransform,
        crop: IntCropSquare,
        delayMs: Long
    ) {
        previewJob?.cancel()
        previewJob = viewModelScope.launch {
            if (delayMs > 0L) delay(delayMs)
            _uiState.update { it.copy(isRecomputingPreview = true) }

            val graded = withContext(Dispatchers.Default) {
                val pw = orientedBitmap.width
                val ph = orientedBitmap.height
                val stats = AutoBwProcessor.analyzeRotatedRegion(
                    luma = orientedLuma,
                    previewW = pw,
                    previewH = ph,
                    baseW = loaded.sourceWidth,
                    baseH = loaded.sourceHeight,
                    crop = crop,
                    straightenDegrees = transform.normalizedRotation
                )
                val lut = AutoBwProcessor.buildToneLut(stats)
                val bwPixels = AutoBwProcessor.applyLutAndClarity(
                    luma = orientedLuma,
                    width = pw,
                    height = ph,
                    lut = lut,
                    stats = stats,
                    includeClarity = true
                )
                Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888).apply {
                    setPixels(bwPixels, 0, pw, 0, 0, pw, ph)
                }
            }

            _uiState.update { state ->
                if (state.loadedImage?.uri == loaded.uri && state.orientedPreviewBitmap === orientedBitmap) {
                    state.copy(
                        gradedPreviewBitmap = graded,
                        isRecomputingPreview = false
                    )
                } else {
                    state.copy(isRecomputingPreview = false)
                }
            }
        }
    }

    companion object {
        private const val BATCH_THUMB_MAX_EDGE = 192
        private val SESSION_TIMESTAMP_FMT = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
    }
}
