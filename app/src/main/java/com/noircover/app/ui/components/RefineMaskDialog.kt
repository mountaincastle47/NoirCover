package com.noircover.app.ui.components

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Gesture
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.noircover.app.core.CropGeometry
import com.noircover.app.core.ImageTransform
import com.noircover.app.core.InteractivePromptSession
import com.noircover.app.core.MaskCombineMode
import com.noircover.app.core.MaskHistoryStack
import com.noircover.app.core.NormPoint
import com.noircover.app.core.PromptPin
import com.noircover.app.core.SubjectMask
import com.noircover.app.core.SubjectMaskGeometry
import com.noircover.app.ui.theme.StudioColors
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.roundToInt

private enum class RefineTool(val label: String) {
    ADD_BRUSH("Add"),
    ERASE_BRUSH("Erase"),
    MAGIC_CIRCLE("Circle"),
    MANUAL_LASSO("Lasso")
}

@Composable
fun RefineMaskDialog(
    orientedPreviewBitmap: Bitmap,
    baseWidth: Int,
    baseHeight: Int,
    transform: ImageTransform,
    initialMask: SubjectMask?,
    maskWidth: Int,
    maskHeight: Int,
    onAutoDetect: suspend () -> SubjectMask?,
    onMagicSessionSegment: suspend (SubjectMask?, InteractivePromptSession, MaskCombineMode) -> SubjectMask?,
    onDismiss: () -> Unit,
    onApply: (SubjectMask?, Boolean) -> Unit
) {
    val scope = rememberCoroutineScope()
    val orientedImage = remember(orientedPreviewBitmap) { orientedPreviewBitmap.asImageBitmap() }
    val history = remember { MaskHistoryStack(initialMask, maxEntries = 20) }

    var activeMask by remember { mutableStateOf(initialMask?.clone()) }
    var historyVersion by remember { mutableIntStateOf(0) }
    var activeTool by remember { mutableStateOf(RefineTool.ADD_BRUSH) }
    var combineMode by remember { mutableStateOf(MaskCombineMode.REPLACE) }
    var magicSession by remember { mutableStateOf(InteractivePromptSession()) }
    var magicBaseMask by remember { mutableStateOf<SubjectMask?>(null) }
    var magicCombineMode by remember { mutableStateOf(MaskCombineMode.REPLACE) }
    var brushRadiusMaskPx by remember { mutableFloatStateOf(20f) }
    var showOverlay by remember { mutableStateOf(true) }
    var isProcessing by remember { mutableStateOf(false) }

    // Zoom / pan state (in screen pixels).
    var zoom by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }

    // Active stroke / lasso points for live feedback.
    var livePathPts by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var liveCursorScreen by remember { mutableStateOf<Offset?>(null) }

    // Render semi-transparent cyan overlay bitmap whenever mask changes.
    val overlayBitmap = remember(activeMask, maskWidth, maskHeight) {
        val m = activeMask ?: return@remember null
        buildOverlayBitmap(m)
    }
    val overlayImage = remember(overlayBitmap) { overlayBitmap?.asImageBitmap() }

    val (rotW, rotH) = CropGeometry.rotatedCanvasSize(baseWidth, baseHeight, transform.normalizedRotation)

    fun computeBaseImageRect(container: IntSize): Rect {
        if (container.width <= 0 || container.height <= 0 || rotW <= 0 || rotH <= 0) return Rect.Zero
        val imgAspect = rotW.toFloat() / rotH.toFloat()
        val viewAspect = container.width.toFloat() / container.height.toFloat()
        val w: Float
        val h: Float
        if (imgAspect > viewAspect) {
            w = container.width.toFloat()
            h = w / imgAspect
        } else {
            h = container.height.toFloat()
            w = h * imgAspect
        }
        val left = (container.width - w) * 0.5f
        val top = (container.height - h) * 0.5f
        return Rect(Offset(left, top), Size(w, h))
    }

    fun screenToBaseNorm(pt: Offset, baseRect: Rect, currentZoom: Float, currentPan: Offset): NormPoint {
        val center = Offset(canvasSize.width * 0.5f, canvasSize.height * 0.5f)
        val unzoomedX = (pt.x - center.x - currentPan.x) / currentZoom + center.x
        val unzoomedY = (pt.y - center.y - currentPan.y) / currentZoom + center.y
        val rx = (unzoomedX - baseRect.left) * (rotW.toDouble() / baseRect.width.toDouble())
        val ry = (unzoomedY - baseRect.top) * (rotH.toDouble() / baseRect.height.toDouble())
        return SubjectMaskGeometry.rotatedCanvasToBaseNorm(rx, ry, baseWidth, baseHeight, transform)
    }

    fun pushMask(next: SubjectMask?) {
        history.push(next)
        activeMask = history.current?.clone()
        historyVersion++
    }

    fun resetMagicSession() {
        magicSession = InteractivePromptSession()
        magicBaseMask = null
        magicCombineMode = combineMode
    }

    // Touch handler reads latest state through rememberUpdatedState.
    val curTool by rememberUpdatedState(activeTool)
    val curCombineMode by rememberUpdatedState(combineMode)
    val curMagicSession by rememberUpdatedState(magicSession)
    val curMagicBaseMask by rememberUpdatedState(magicBaseMask)
    val curMagicCombineMode by rememberUpdatedState(magicCombineMode)
    val curBrushRadius by rememberUpdatedState(brushRadiusMaskPx)
    val curMask by rememberUpdatedState(activeMask)
    val curProcessing by rememberUpdatedState(isProcessing)
    val curZoom by rememberUpdatedState(zoom)
    val curPan by rememberUpdatedState(panOffset)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(StudioColors.Background)
                .safeDrawingPadding()
        ) {
            // Top bar.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .background(StudioColors.Surface)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "Cancel", tint = StudioColors.TextPrimary)
                    }
                    Text(
                        text = "REFINE MASK",
                        color = StudioColors.TextPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 1.2.sp
                    )
                }

                // Trigger recomposition from historyVersion reads.
                val canUndo = historyVersion >= 0 && history.canUndo
                val canRedo = historyVersion >= 0 && history.canRedo

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        enabled = canUndo && !isProcessing,
                        onClick = {
                            resetMagicSession()
                            activeMask = history.undo()
                            historyVersion++
                        }
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.Undo,
                            contentDescription = "Undo",
                            tint = if (canUndo) StudioColors.TextPrimary else StudioColors.TextSecondary.copy(alpha = 0.4f),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        enabled = canRedo && !isProcessing,
                        onClick = {
                            resetMagicSession()
                            activeMask = history.redo()
                            historyVersion++
                        }
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.Redo,
                            contentDescription = "Redo",
                            tint = if (canRedo) StudioColors.TextPrimary else StudioColors.TextSecondary.copy(alpha = 0.4f),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (zoom > 1.01f) StudioColors.SurfaceVariant else Color.Transparent)
                            .clickable {
                                zoom = 1f
                                panOffset = Offset.Zero
                            }
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "${"%.1f".format(zoom)}×",
                            color = if (zoom > 1.01f) StudioColors.SubjectCyan else StudioColors.TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    IconButton(onClick = { showOverlay = !showOverlay }) {
                        Icon(
                            Icons.Rounded.Layers,
                            contentDescription = "Toggle mask tint",
                            tint = if (showOverlay) StudioColors.SubjectCyan else StudioColors.TextSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        enabled = !isProcessing,
                        onClick = { onApply(activeMask, false) }
                    ) {
                        Icon(Icons.Rounded.Check, contentDescription = "Done", tint = StudioColors.SubjectCyan)
                    }
                }
            }
            HorizontalDivider(thickness = 1.dp, color = StudioColors.Outline)

            // Main zoomable mask canvas.
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clipToBounds()
                    .background(Color(0xFF0A0A0C))
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .onSizeChanged { canvasSize = it }
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                if (curProcessing) return@awaitEachGesture
                                val baseRect = computeBaseImageRect(canvasSize)
                                if (baseRect.width <= 0f || baseRect.height <= 0f) return@awaitEachGesture

                                var isMultiTouch = false
                                var pinchStartDist = 0f
                                var pinchStartZoom = curZoom
                                var pinchStartMid = Offset.Zero
                                var pinchStartPan = curPan

                                // Local working buffer for fluid zero-GC brush dragging.
                                var workingBrushMask: ByteArray? = null
                                var lastMaskPt: Pair<Float, Float>? = null
                                val drawnScreenPts = ArrayList<Offset>(64)

                                fun commitBrushPoint(screenPt: Offset) {
                                    val add = curTool == RefineTool.ADD_BRUSH
                                    val buf = workingBrushMask ?: (curMask?.pixels?.copyOf()
                                        ?: ByteArray(maskWidth * maskHeight)).also {
                                        workingBrushMask = it
                                    }
                                    val norm = screenToBaseNorm(screenPt, baseRect, curZoom, curPan)
                                    val mx = (norm.x * maskWidth).coerceIn(0f, (maskWidth - 1).toFloat())
                                    val my = (norm.y * maskHeight).coerceIn(0f, (maskHeight - 1).toFloat())
                                    val prev = lastMaskPt ?: (mx to my)
                                    SubjectMaskGeometry.applyBrushStrokeInPlace(
                                        pixels = buf,
                                        width = maskWidth,
                                        height = maskHeight,
                                        fromX = prev.first,
                                        fromY = prev.second,
                                        toX = mx,
                                        toY = my,
                                        radiusPx = curBrushRadius,
                                        value = if (add) 1 else 0
                                    )
                                    lastMaskPt = mx to my
                                    activeMask = SubjectMask(maskWidth, maskHeight, buf.copyOf())
                                }

                                val toolAtDown = curTool
                                if (toolAtDown == RefineTool.ADD_BRUSH || toolAtDown == RefineTool.ERASE_BRUSH) {
                                    liveCursorScreen = down.position
                                } else {
                                    drawnScreenPts.add(down.position)
                                    livePathPts = listOf(down.position)
                                }

                                try {
                                    var movedSingle = false
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val pressed = event.changes.filter { it.pressed }
                                        if (pressed.isEmpty()) break

                                        if (pressed.size >= 2) {
                                            val p0 = pressed[0].position
                                            val p1 = pressed[1].position
                                            val mid = Offset((p0.x + p1.x) * 0.5f, (p0.y + p1.y) * 0.5f)
                                            val dist = hypot(p1.x - p0.x, p1.y - p0.y).coerceAtLeast(10f)
                                            if (!isMultiTouch) {
                                                isMultiTouch = true
                                                livePathPts = emptyList()
                                                liveCursorScreen = null
                                                pinchStartDist = dist
                                                pinchStartZoom = curZoom
                                                pinchStartMid = mid
                                                pinchStartPan = curPan
                                            } else {
                                                val newZoom = (pinchStartZoom * (dist / pinchStartDist))
                                                    .coerceIn(1f, 8f)
                                                val panDelta = mid - pinchStartMid
                                                zoom = newZoom
                                                val maxPanX = canvasSize.width * (newZoom - 1f) * 0.5f
                                                val maxPanY = canvasSize.height * (newZoom - 1f) * 0.5f
                                                panOffset = if (newZoom <= 1.01f) {
                                                    Offset.Zero
                                                } else {
                                                    Offset(
                                                        (pinchStartPan.x + panDelta.x).coerceIn(-maxPanX, maxPanX),
                                                        (pinchStartPan.y + panDelta.y).coerceIn(-maxPanY, maxPanY)
                                                    )
                                                }
                                            }
                                            pressed.forEach { it.consume() }
                                        } else if (!isMultiTouch) {
                                            val pt = pressed[0].position
                                            if (!movedSingle && hypot(pt.x - down.position.x, pt.y - down.position.y) > 2f) {
                                                movedSingle = true
                                                if (toolAtDown == RefineTool.ADD_BRUSH || toolAtDown == RefineTool.ERASE_BRUSH) {
                                                    commitBrushPoint(down.position)
                                                }
                                            }
                                            if (toolAtDown == RefineTool.ADD_BRUSH || toolAtDown == RefineTool.ERASE_BRUSH) {
                                                liveCursorScreen = pt
                                                if (movedSingle) {
                                                    commitBrushPoint(pt)
                                                }
                                            } else {
                                                drawnScreenPts.add(pt)
                                                livePathPts = drawnScreenPts.toList()
                                            }
                                            pressed[0].consume()
                                        }
                                    }

                                    if (!isMultiTouch) {
                                        if (toolAtDown == RefineTool.ADD_BRUSH || toolAtDown == RefineTool.ERASE_BRUSH) {
                                            if (!movedSingle) {
                                                // Single tap dab.
                                                commitBrushPoint(down.position)
                                            }
                                            workingBrushMask?.let { finalBuf ->
                                                pushMask(SubjectMask(maskWidth, maskHeight, finalBuf))
                                            }
                                        } else if (toolAtDown == RefineTool.MAGIC_CIRCLE && drawnScreenPts.isNotEmpty()) {
                                            var minX = Float.POSITIVE_INFINITY
                                            var minY = Float.POSITIVE_INFINITY
                                            var maxX = Float.NEGATIVE_INFINITY
                                            var maxY = Float.NEGATIVE_INFINITY
                                            for (p in drawnScreenPts) {
                                                if (p.x < minX) minX = p.x
                                                if (p.y < minY) minY = p.y
                                                if (p.x > maxX) maxX = p.x
                                                if (p.y > maxY) maxY = p.y
                                            }
                                            val span = hypot(maxX - minX, maxY - minY)
                                            val modeSnapshot = curCombineMode
                                            val baseSnapshot = curMask?.clone()
                                            if (span < 28f) {
                                                val tapNorm = screenToBaseNorm(down.position, baseRect, curZoom, curPan)
                                                val existingSession = curMagicSession
                                                val baseForSession: SubjectMask?
                                                val sessionMode: MaskCombineMode
                                                val nextSession: InteractivePromptSession
                                                if (existingSession.isEmpty) {
                                                    baseForSession = baseSnapshot
                                                    sessionMode = modeSnapshot
                                                    nextSession = existingSession.withAddedPin(tapNorm, positive = true)
                                                    magicBaseMask = baseForSession
                                                    magicCombineMode = sessionMode
                                                } else {
                                                    baseForSession = curMagicBaseMask
                                                    sessionMode = curMagicCombineMode
                                                    val isPositive = modeSnapshot != MaskCombineMode.ERASE
                                                    nextSession = existingSession.withAddedPin(tapNorm, positive = isPositive)
                                                }
                                                magicSession = nextSession
                                                scope.launch {
                                                    isProcessing = true
                                                    try {
                                                        val seg = onMagicSessionSegment(baseForSession, nextSession, sessionMode)
                                                        if (seg != null) {
                                                            pushMask(seg)
                                                        }
                                                    } finally {
                                                        isProcessing = false
                                                    }
                                                }
                                            } else if (drawnScreenPts.size >= 3) {
                                                val normPts = drawnScreenPts.map {
                                                    screenToBaseNorm(it, baseRect, curZoom, curPan)
                                                }
                                                val nextSession = InteractivePromptSession.fromCircle(normPts, maskWidth, maskHeight)
                                                magicBaseMask = baseSnapshot
                                                magicCombineMode = modeSnapshot
                                                magicSession = nextSession
                                                scope.launch {
                                                    isProcessing = true
                                                    try {
                                                        val seg = onMagicSessionSegment(baseSnapshot, nextSession, modeSnapshot)
                                                        if (seg != null) {
                                                            pushMask(seg)
                                                        }
                                                    } finally {
                                                        isProcessing = false
                                                    }
                                                }
                                            }
                                        } else if (drawnScreenPts.size >= 3 && toolAtDown == RefineTool.MANUAL_LASSO) {
                                            val normPts = drawnScreenPts.map {
                                                screenToBaseNorm(it, baseRect, curZoom, curPan)
                                            }
                                            val maskPts = normPts.map {
                                                (it.x * maskWidth) to (it.y * maskHeight)
                                            }
                                            val updated = SubjectMaskGeometry.applyPolygonLasso(
                                                base = curMask,
                                                width = maskWidth,
                                                height = maskHeight,
                                                polygonMaskPts = maskPts,
                                                mode = curCombineMode
                                            )
                                            pushMask(updated)
                                        }
                                    }
                                } finally {
                                    livePathPts = emptyList()
                                    liveCursorScreen = null
                                }
                            }
                        }
                ) {
                    val baseRect = computeBaseImageRect(canvasSize)
                    if (baseRect.width <= 0f || baseRect.height <= 0f) return@Canvas

                    val viewCenter = Offset(size.width * 0.5f, size.height * 0.5f)
                    val pxPerSrc = baseRect.width / rotW.toFloat()
                    val baseScreenW = baseWidth * pxPerSrc
                    val baseScreenH = baseHeight * pxPerSrc
                    val baseTopLeft = Offset(
                        x = baseRect.center.x - baseScreenW * 0.5f,
                        y = baseRect.center.y - baseScreenH * 0.5f
                    )
                    val dstOffset = IntOffset(baseTopLeft.x.roundToInt(), baseTopLeft.y.roundToInt())
                    val dstSize = IntSize(
                        baseScreenW.roundToInt().coerceAtLeast(1),
                        baseScreenH.roundToInt().coerceAtLeast(1)
                    )
                    val hasRot = CropGeometry.exactCardinalAngle(transform.normalizedRotation) != 0

                    withTransform({
                        translate(left = panOffset.x, top = panOffset.y)
                        scale(scaleX = zoom, scaleY = zoom, pivot = viewCenter)
                    }) {
                        // Oriented photo.
                        if (hasRot) {
                            withTransform({
                                rotate(degrees = transform.normalizedRotation, pivot = baseRect.center)
                            }) {
                                drawImage(orientedImage, dstOffset = dstOffset, dstSize = dstSize)
                            }
                        } else {
                            drawImage(orientedImage, dstOffset = dstOffset, dstSize = dstSize)
                        }

                        // Semi-transparent cyan subject mask overlay (unflipped base space -> apply flip + rot).
                        if (showOverlay && overlayImage != null) {
                            withTransform({
                                if (hasRot) {
                                    rotate(degrees = transform.normalizedRotation, pivot = baseRect.center)
                                }
                                if (transform.isFlippedHorizontal) {
                                    scale(scaleX = -1f, scaleY = 1f, pivot = baseRect.center)
                                }
                            }) {
                                drawImage(
                                    image = overlayImage,
                                    dstOffset = dstOffset,
                                    dstSize = dstSize,
                                    alpha = 0.48f
                                )
                            }
                        }

                        // Visible green (+) / red (−) pins for iterative Magic Circle refinement.
                        if (activeTool == RefineTool.MAGIC_CIRCLE && magicSession.userPins.isNotEmpty()) {
                            val invZoom = 1f / zoom.coerceAtLeast(1f)
                            val pinR = 7.dp.toPx() * invZoom
                            val pinOutline = 1.6.dp.toPx() * invZoom
                            val glyphHalf = 3.2.dp.toPx() * invZoom
                            val glyphStroke = 1.8.dp.toPx() * invZoom
                            for (pin: PromptPin in magicSession.userPins) {
                                val (rx, ry) = SubjectMaskGeometry.baseNormToRotatedCanvas(
                                    nx = pin.point.x.toDouble(),
                                    ny = pin.point.y.toDouble(),
                                    baseW = baseWidth,
                                    baseH = baseHeight,
                                    transform = transform
                                )
                                val sx = (baseRect.left + rx * pxPerSrc).toFloat()
                                val sy = (baseRect.top + ry * pxPerSrc).toFloat()
                                val center = Offset(sx, sy)
                                val fill = if (pin.positive) Color(0xFF22C55E) else Color(0xFFEF4444)
                                drawCircle(color = fill, radius = pinR, center = center)
                                drawCircle(color = Color.White, radius = pinR, center = center, style = Stroke(width = pinOutline))
                                drawLine(
                                    color = Color.White,
                                    start = Offset(sx - glyphHalf, sy),
                                    end = Offset(sx + glyphHalf, sy),
                                    strokeWidth = glyphStroke,
                                    cap = StrokeCap.Round
                                )
                                if (pin.positive) {
                                    drawLine(
                                        color = Color.White,
                                        start = Offset(sx, sy - glyphHalf),
                                        end = Offset(sx, sy + glyphHalf),
                                        strokeWidth = glyphStroke,
                                        cap = StrokeCap.Round
                                    )
                                }
                            }
                        }
                    }

                    // Live lasso / magic circle preview stroke.
                    if (livePathPts.size >= 2) {
                        val path = Path().apply {
                            moveTo(livePathPts[0].x, livePathPts[0].y)
                            for (i in 1 until livePathPts.size) {
                                lineTo(livePathPts[i].x, livePathPts[i].y)
                            }
                            if (activeTool == RefineTool.MANUAL_LASSO) close()
                        }
                        val strokeColor = if (combineMode == MaskCombineMode.ERASE) {
                            StudioColors.ErrorRed
                        } else {
                            StudioColors.SubjectCyan
                        }
                        drawPath(
                            path = path,
                            color = strokeColor,
                            style = Stroke(
                                width = 2.5.dp.toPx(),
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
                            )
                        )
                    }

                    // Live brush radius ring while painting.
                    val cursor = liveCursorScreen
                    if (cursor != null && (activeTool == RefineTool.ADD_BRUSH || activeTool == RefineTool.ERASE_BRUSH)) {
                        val screenRadius = (brushRadiusMaskPx * (baseScreenW / maskWidth.toFloat()) * zoom)
                            .coerceAtLeast(6f)
                        drawCircle(
                            color = if (activeTool == RefineTool.ADD_BRUSH) StudioColors.SubjectCyan else StudioColors.ErrorRed,
                            radius = screenRadius,
                            center = cursor,
                            style = Stroke(width = 1.8.dp.toPx())
                        )
                    }
                }

                // Subtle hint pill at top of canvas.
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 10.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color(0xB80E0E10))
                        .border(1.dp, StudioColors.Outline, RoundedCornerShape(999.dp))
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    val hint = when {
                        isProcessing -> "Snapping to object…"
                        activeTool == RefineTool.ADD_BRUSH -> "Paint to add · 2 fingers to zoom/pan"
                        activeTool == RefineTool.ERASE_BRUSH -> "Paint to erase · 2 fingers to zoom/pan"
                        activeTool == RefineTool.MAGIC_CIRCLE -> "Tap or circle an object · 2 fingers to zoom"
                        else -> "Trace exact polygon · 2 fingers to zoom"
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (isProcessing) {
                            CircularProgressIndicator(
                                color = StudioColors.SubjectCyan,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(12.dp)
                            )
                        }
                        Text(hint, color = StudioColors.TextPrimary, fontSize = 11.sp)
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = StudioColors.Outline)

            // Bottom control panel.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(StudioColors.Surface)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Tool selector row.
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    RefineTool.entries.forEach { tool ->
                        val selected = activeTool == tool
                        val icon = when (tool) {
                            RefineTool.ADD_BRUSH -> Icons.Rounded.Brush
                            RefineTool.ERASE_BRUSH -> Icons.Rounded.CleaningServices
                            RefineTool.MAGIC_CIRCLE -> Icons.Rounded.RadioButtonUnchecked
                            RefineTool.MANUAL_LASSO -> Icons.Rounded.Gesture
                        }
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .height(36.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (selected) StudioColors.SubjectCyan else StudioColors.SurfaceVariant)
                                .border(
                                    1.dp,
                                    if (selected) StudioColors.SubjectCyan else StudioColors.Outline,
                                    RoundedCornerShape(8.dp)
                                )
                                .clickable {
                                    if (activeTool != tool) {
                                        if (activeTool == RefineTool.MAGIC_CIRCLE || tool == RefineTool.MAGIC_CIRCLE) {
                                            resetMagicSession()
                                        }
                                        activeTool = tool
                                    }
                                }
                                .padding(horizontal = 4.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = tool.label,
                                tint = if (selected) StudioColors.Background else StudioColors.TextPrimary,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = tool.label,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (selected) StudioColors.Background else StudioColors.TextPrimary,
                                maxLines = 1
                            )
                        }
                    }
                }

                // Contextual row: Brush size slider OR Polarity pills.
                if (activeTool == RefineTool.ADD_BRUSH || activeTool == RefineTool.ERASE_BRUSH) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(34.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "SIZE",
                            color = StudioColors.TextSecondary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp
                        )
                        Slider(
                            value = brushRadiusMaskPx,
                            onValueChange = { brushRadiusMaskPx = it },
                            valueRange = 4f..60f,
                            colors = SliderDefaults.colors(
                                thumbColor = if (activeTool == RefineTool.ADD_BRUSH) StudioColors.SubjectCyan else StudioColors.ErrorRed,
                                activeTrackColor = if (activeTool == RefineTool.ADD_BRUSH) StudioColors.SubjectCyan else StudioColors.ErrorRed,
                                inactiveTrackColor = StudioColors.Outline
                            ),
                            modifier = Modifier.weight(1f)
                        )
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(StudioColors.SurfaceVariant),
                            contentAlignment = Alignment.Center
                        ) {
                            val dot = ((brushRadiusMaskPx / 60f) * 18f).coerceIn(4f, 18f).dp
                            Box(
                                modifier = Modifier
                                    .size(dot)
                                    .clip(CircleShape)
                                    .background(
                                        if (activeTool == RefineTool.ADD_BRUSH) StudioColors.SubjectCyan else StudioColors.ErrorRed
                                    )
                            )
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(34.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "MODE",
                            color = StudioColors.TextSecondary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp
                        )
                        MaskCombineMode.entries.forEach { mode ->
                            val selected = combineMode == mode
                            val label = when (mode) {
                                MaskCombineMode.REPLACE -> "Replace"
                                MaskCombineMode.ADD -> "Add"
                                MaskCombineMode.ERASE -> "Erase"
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(30.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(
                                        if (selected) {
                                            if (mode == MaskCombineMode.ERASE) StudioColors.ErrorRed else StudioColors.TextPrimary
                                        } else {
                                            StudioColors.SurfaceVariant
                                        }
                                    )
                                    .border(1.dp, StudioColors.Outline, RoundedCornerShape(8.dp))
                                    .clickable { combineMode = mode },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = label,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (selected) StudioColors.Background else StudioColors.TextPrimary
                                )
                            }
                        }
                        if (activeTool == RefineTool.MAGIC_CIRCLE && !magicSession.isEmpty) {
                            Box(
                                modifier = Modifier
                                    .height(30.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(StudioColors.SurfaceVariant)
                                    .border(1.dp, StudioColors.SubjectCyan.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
                                    .clickable { resetMagicSession() }
                                    .padding(horizontal = 10.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "New",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = StudioColors.SubjectCyan
                                )
                            }
                        }
                    }
                }

                // Bottom action row: Auto, Clear, Apply & Center.
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        enabled = !isProcessing,
                        onClick = {
                            scope.launch {
                                isProcessing = true
                                try {
                                    resetMagicSession()
                                    val detected = onAutoDetect()
                                    if (detected != null) pushMask(detected)
                                } finally {
                                    isProcessing = false
                                }
                            }
                        },
                        modifier = Modifier
                            .weight(0.28f)
                            .height(42.dp),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, StudioColors.Outline),
                        contentPadding = PaddingValues(horizontal = 6.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = StudioColors.SurfaceVariant,
                            contentColor = StudioColors.TextPrimary
                        )
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Auto", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }

                    OutlinedButton(
                        enabled = !isProcessing && activeMask != null && !activeMask!!.isEmpty(),
                        onClick = {
                            resetMagicSession()
                            pushMask(null)
                        },
                        modifier = Modifier
                            .weight(0.26f)
                            .height(42.dp),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, StudioColors.Outline),
                        contentPadding = PaddingValues(horizontal = 6.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = StudioColors.SurfaceVariant,
                            contentColor = StudioColors.TextPrimary
                        )
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Clear", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }

                    Button(
                        enabled = !isProcessing,
                        onClick = { onApply(activeMask, true) },
                        modifier = Modifier
                            .weight(0.46f)
                            .height(42.dp),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = StudioColors.SubjectCyan,
                            contentColor = StudioColors.Background
                        )
                    ) {
                        Icon(Icons.Rounded.CenterFocusStrong, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Apply & Center", fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
            }
        }
    }
}

private fun buildOverlayBitmap(mask: SubjectMask): Bitmap {
    val w = mask.width
    val h = mask.height
    val colors = IntArray(w * h)
    val tint = AndroidColor.argb(255, 74, 222, 222) // #4ADEDE
    val p = mask.pixels
    for (i in p.indices) {
        colors[i] = if (p[i].toInt() != 0) tint else 0
    }
    return Bitmap.createBitmap(colors, w, h, Bitmap.Config.ARGB_8888)
}
