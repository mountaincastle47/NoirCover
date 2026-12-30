package com.noircover.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.noircover.app.core.BatchItemDraft
import com.noircover.app.core.BatchItemStatus
import com.noircover.app.core.BatchQueueState
import com.noircover.app.data.ExportResult
import com.noircover.app.imaging.ExportPipeline
import com.noircover.app.ui.BatchExportProgress
import com.noircover.app.ui.BatchSummaryState
import com.noircover.app.ui.theme.StudioColors

@Composable
fun BatchQueueBar(
    queue: BatchQueueState,
    isBusy: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onOpenOverview: () -> Unit,
    onSkip: () -> Unit,
    onAddMore: () -> Unit,
    onExportAllRemaining: () -> Unit,
    modifier: Modifier = Modifier
) {
    val currentStatus = queue.currentItem?.status ?: BatchItemStatus.PENDING

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .background(Color(0xFF141418))
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            // Left: Prev | tappable counter pill | Next | status tag
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                IconButton(
                    onClick = onPrevious,
                    enabled = queue.hasPrevious && !isBusy,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                        contentDescription = "Previous photo in queue",
                        tint = if (queue.hasPrevious && !isBusy) {
                            StudioColors.TextPrimary
                        } else {
                            StudioColors.TextSecondary.copy(alpha = 0.35f)
                        },
                        modifier = Modifier.size(20.dp)
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(StudioColors.SurfaceVariant)
                        .border(1.dp, StudioColors.Outline, RoundedCornerShape(999.dp))
                        .clickable(enabled = !isBusy, onClick = onOpenOverview)
                        .padding(horizontal = 9.dp, vertical = 3.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "${queue.currentIndex + 1} / ${queue.totalCount}",
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = StudioColors.TextPrimary
                        ),
                        maxLines = 1
                    )
                }

                IconButton(
                    onClick = onNext,
                    enabled = queue.hasNext && !isBusy,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = "Next photo in queue",
                        tint = if (queue.hasNext && !isBusy) {
                            StudioColors.TextPrimary
                        } else {
                            StudioColors.TextSecondary.copy(alpha = 0.35f)
                        },
                        modifier = Modifier.size(20.dp)
                    )
                }

                if (currentStatus != BatchItemStatus.PENDING) {
                    StatusBadge(status = currentStatus)
                }
            }

            // Right: Skip | Add | Export All (N)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.padding(end = 6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(StudioColors.SurfaceVariant)
                        .border(1.dp, StudioColors.Outline, RoundedCornerShape(7.dp))
                        .clickable(enabled = !isBusy, onClick = onSkip)
                        .padding(horizontal = 7.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SkipNext,
                            contentDescription = "Skip photo",
                            tint = StudioColors.TextPrimary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "Skip",
                            color = StudioColors.TextPrimary,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }

                IconButton(
                    onClick = onAddMore,
                    enabled = !isBusy,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "Add more photos to queue",
                        tint = StudioColors.TextPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                val pending = queue.pendingCount
                val canExportAll = pending > 0 && !isBusy
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(if (canExportAll) StudioColors.TextPrimary else StudioColors.Outline)
                        .clickable(enabled = canExportAll, onClick = onExportAllRemaining)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DoneAll,
                            contentDescription = null,
                            tint = if (canExportAll) StudioColors.Background else StudioColors.TextSecondary,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = "All ($pending)",
                            color = if (canExportAll) StudioColors.Background else StudioColors.TextSecondary,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }
            }
        }
        HorizontalDivider(thickness = 1.dp, color = StudioColors.Outline)
    }
}

@Composable
private fun StatusBadge(status: BatchItemStatus) {
    val (label, bg, fg) = when (status) {
        BatchItemStatus.PENDING -> Triple("Pending", StudioColors.SurfaceVariant, StudioColors.TextSecondary)
        BatchItemStatus.EXPORTED -> Triple("Done", Color(0xFF1F3B2A), Color(0xFF8BE0A4))
        BatchItemStatus.SKIPPED -> Triple("Skipped", Color(0xFF332D1B), StudioColors.UpscaleAmber)
        BatchItemStatus.FAILED -> Triple("Failed", Color(0xFF421F23), Color(0xFFFF8A95))
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

@Composable
fun BatchQueueOverviewDialog(
    queue: BatchQueueState,
    onJumpTo: (Int) -> Unit,
    onRemove: (Int) -> Unit,
    onAddMore: () -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            shape = RoundedCornerShape(16.dp),
            color = StudioColors.Surface,
            border = BorderStroke(1.dp, StudioColors.Outline)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "Batch Queue (${queue.totalCount})",
                            color = StudioColors.TextPrimary,
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "${queue.pendingCount} pending · ${queue.exportedCount} done · ${queue.skippedCount} skipped" +
                                if (queue.failedCount > 0) " · ${queue.failedCount} failed" else "",
                            color = StudioColors.TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Close queue",
                            tint = StudioColors.TextSecondary
                        )
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(queue.items, key = { _, item -> item.id }) { index, item ->
                        QueueOverviewRow(
                            index = index,
                            item = item,
                            isCurrent = index == queue.currentIndex,
                            onSelect = { onJumpTo(index) },
                            onRemove = { onRemove(index) }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onAddMore,
                        modifier = Modifier
                            .weight(1f)
                            .height(40.dp),
                        shape = RoundedCornerShape(9.dp),
                        border = BorderStroke(1.dp, StudioColors.Outline),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = StudioColors.SurfaceVariant,
                            contentColor = StudioColors.TextPrimary
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("Add Photos", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }

                    Button(
                        onClick = onDismiss,
                        modifier = Modifier
                            .weight(0.75f)
                            .height(40.dp),
                        shape = RoundedCornerShape(9.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = StudioColors.TextPrimary,
                            contentColor = StudioColors.Background
                        )
                    ) {
                        Text("Close", fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun QueueOverviewRow(
    index: Int,
    item: BatchItemDraft,
    isCurrent: Boolean,
    onSelect: () -> Unit,
    onRemove: () -> Unit
) {
    val detail = buildString {
        if (item.crop != null) {
            append("${item.crop.side}×${item.crop.side} px")
        } else {
            append("Auto-center 1:1")
        }
        val tSummary = item.transform.compactSummary()
        if (tSummary != null) {
            append(" · ")
            append(tSummary)
        }
        if (item.status == BatchItemStatus.FAILED && !item.errorMessage.isNullOrBlank()) {
            append(" · ")
            append(item.errorMessage)
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(9.dp))
            .background(if (isCurrent) Color(0xFF23232B) else StudioColors.SurfaceVariant)
            .border(
                width = 1.dp,
                color = if (isCurrent) StudioColors.TextPrimary.copy(alpha = 0.7f) else StudioColors.Outline,
                shape = RoundedCornerShape(9.dp)
            )
            .clickable(onClick = onSelect)
            .padding(start = 10.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "#${index + 1}",
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = StudioColors.TextPrimary
                    )
                )
                StatusBadge(status = item.status)
                if (isCurrent) {
                    Text(
                        text = "CURRENT",
                        color = StudioColors.TextSecondary,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp
                    )
                }
            }
            Text(
                text = detail,
                color = if (item.status == BatchItemStatus.FAILED) Color(0xFFFF8A95) else StudioColors.TextSecondary,
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        IconButton(onClick = onRemove, modifier = Modifier.size(32.dp)) {
            Icon(
                imageVector = Icons.Rounded.DeleteOutline,
                contentDescription = "Remove item ${index + 1}",
                tint = StudioColors.TextSecondary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
fun BatchProgressDialog(
    progress: BatchExportProgress,
    onCancel: () -> Unit
) {
    val fraction = (progress.completed.toFloat() / progress.total.coerceAtLeast(1).toFloat())
        .coerceIn(0f, 1f)

    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false
        )
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 28.dp),
            shape = RoundedCornerShape(16.dp),
            color = StudioColors.Surface,
            border = BorderStroke(1.dp, StudioColors.Outline)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Exporting ${(progress.completed + 1).coerceAtMost(progress.total)} of ${progress.total}…",
                    color = StudioColors.TextPrimary,
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.Bold
                )
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    color = StudioColors.TextPrimary,
                    trackColor = StudioColors.SurfaceVariant
                )
                Text(
                    text = "Item #${progress.currentItemNumber}  ·  ${progress.exportedCount} saved" +
                        if (progress.failedCount > 0) "  ·  ${progress.failedCount} failed" else "",
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum",
                        fontSize = 11.5.sp,
                        color = StudioColors.TextSecondary
                    )
                )
                TextButton(
                    onClick = onCancel,
                    enabled = !progress.isCancelling
                ) {
                    Text(
                        text = if (progress.isCancelling) "Cancelling…" else "Cancel",
                        color = if (progress.isCancelling) StudioColors.TextSecondary else StudioColors.UpscaleAmber,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
fun BatchSummaryDialog(
    summary: BatchSummaryState,
    onShareAll: (List<ExportResult>) -> Unit,
    onNewBatch: () -> Unit,
    onDismiss: () -> Unit
) {
    val totalBytes = remember(summary.results) {
        summary.results.sumOf { it.fileSizeBytes }
    }
    val totalSizeText = remember(totalBytes) {
        ExportPipeline.formatFileSize(totalBytes)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            shape = RoundedCornerShape(16.dp),
            color = StudioColors.Surface,
            border = BorderStroke(1.dp, StudioColors.Outline)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = if (summary.failedItems.isEmpty()) {
                            Icons.Rounded.CheckCircle
                        } else {
                            Icons.Rounded.ErrorOutline
                        },
                        contentDescription = null,
                        tint = if (summary.failedItems.isEmpty()) {
                            StudioColors.TextPrimary
                        } else {
                            StudioColors.UpscaleAmber
                        },
                        modifier = Modifier.size(19.dp)
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = "Exported ${summary.results.size} of ${summary.totalCount} Covers",
                        color = StudioColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                val metaLine = buildString {
                    append("Saved to Pictures/AlbumCovers")
                    if (summary.results.isNotEmpty()) {
                        append("  ·  ")
                        append(totalSizeText)
                    }
                }
                Text(
                    text = metaLine,
                    color = StudioColors.TextSecondary,
                    fontSize = 11.5.sp
                )

                if (summary.skippedCount > 0 || summary.failedItems.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF1A1618))
                            .border(1.dp, StudioColors.Outline, RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        val breakdown = buildList {
                            if (summary.skippedCount > 0) add("${summary.skippedCount} skipped")
                            if (summary.failedItems.isNotEmpty()) add("${summary.failedItems.size} failed")
                        }.joinToString("  ·  ")
                        Text(
                            text = breakdown,
                            color = StudioColors.UpscaleAmber,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        summary.failedItems.take(4).forEach { (itemNum, reason) ->
                            Text(
                                text = "#$itemNum: $reason",
                                color = Color(0xFFFF8A95),
                                fontSize = 10.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                if (summary.results.isNotEmpty()) {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(summary.results, key = { it.uri.toString() }) { result ->
                            val bmp = remember(result.previewBitmap) { result.previewBitmap.asImageBitmap() }
                            Box(
                                modifier = Modifier
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color.Black)
                                    .border(1.dp, StudioColors.Outline, RoundedCornerShape(6.dp))
                            ) {
                                Image(
                                    bitmap = bmp,
                                    contentDescription = result.displayName,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.matchParentSize()
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onNewBatch,
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, StudioColors.Outline),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = StudioColors.SurfaceVariant,
                            contentColor = StudioColors.TextPrimary
                        )
                    ) {
                        Text("New Batch", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }

                    Button(
                        onClick = { onShareAll(summary.results) },
                        enabled = summary.results.isNotEmpty(),
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = StudioColors.TextPrimary,
                            contentColor = StudioColors.Background
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = "Share All (${summary.results.size})",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }

                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.height(34.dp)
                ) {
                    Text(
                        text = "Back to Editor",
                        color = StudioColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}
