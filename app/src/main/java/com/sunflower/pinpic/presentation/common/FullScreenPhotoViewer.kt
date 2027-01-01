package com.sunflower.pinpic.presentation.common

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.sunflower.pinpic.domain.model.Photo
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs

fun resolvePhotoModel(pathOrUrl: String): Any {
    return if (
        pathOrUrl.startsWith("http://", ignoreCase = true) ||
        pathOrUrl.startsWith("https://", ignoreCase = true) ||
        pathOrUrl.startsWith("content://", ignoreCase = true) ||
        pathOrUrl.startsWith("file://", ignoreCase = true)
    ) {
        pathOrUrl
    } else {
        File(pathOrUrl)
    }
}

@Composable
fun FullScreenPhotoViewer(
    photos: List<Photo>,
    initialPageIndex: Int,
    onDismissRequest: () -> Unit,
    onDeletePhoto: ((Photo) -> Unit)? = null,
    onEditPhoto: ((Photo) -> Unit)? = null
) {
    val pagerState = rememberPagerState(
        initialPage = initialPageIndex,
        pageCount = { photos.size }
    )
    
    var showInfoDialog by remember { mutableStateOf(false) }
    var showDeleteConfirmDialog by remember { mutableStateOf(false) }
    var showUiElements by remember { mutableStateOf(true) }
    var uiInteractionTick by remember { mutableIntStateOf(0) }
    var isCurrentPhotoZoomed by remember { mutableStateOf(false) }
    
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    val autoHideDelayMs = 1000L

    // Drag to dismiss state
    val offsetY = remember { Animatable(0f) }
    val dismissThreshold = 600f

    LaunchedEffect(pagerState.currentPage) {
        isCurrentPhotoZoomed = false
        uiInteractionTick++
    }

    LaunchedEffect(showUiElements, uiInteractionTick, showInfoDialog, showDeleteConfirmDialog) {
        if (showUiElements && !showInfoDialog && !showDeleteConfirmDialog) {
            delay(autoHideDelayMs)
            showUiElements = false
        }
    }

    LaunchedEffect(isCurrentPhotoZoomed) {
        if (isCurrentPhotoZoomed && offsetY.value != 0f) {
            offsetY.animateTo(0f)
        }
    }

    val progress = (abs(offsetY.value) / dismissThreshold).coerceIn(0f, 1f)
    val scale = 1f - (progress * 0.2f)
    val alpha = 1f - progress

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background.copy(alpha = alpha))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationY = offsetY.value
                        scaleX = scale
                        scaleY = scale
                    }
                    .then(
                        if (!isCurrentPhotoZoomed) {
                            Modifier.pointerInput(Unit) {
                                detectVerticalDragGestures(
                                    onDragEnd = {
                                        coroutineScope.launch {
                                            if (abs(offsetY.value) > dismissThreshold * 0.4f) {
                                                onDismissRequest()
                                            } else {
                                                offsetY.animateTo(0f)
                                            }
                                        }
                                    },
                                    onDragCancel = {
                                        coroutineScope.launch {
                                            offsetY.animateTo(0f)
                                        }
                                    },
                                    onVerticalDrag = { change, dragAmount ->
                                        change.consume()
                                        coroutineScope.launch {
                                            offsetY.snapTo(offsetY.value + dragAmount)
                                        }
                                    }
                                )
                            }
                        } else {
                            Modifier
                        }
                    )
            ) {
                HorizontalPager(
                    state = pagerState,
                    userScrollEnabled = !isCurrentPhotoZoomed,
                    modifier = Modifier.fillMaxSize()
                ) { page ->
                    val photo = photos[page]
                    val model = resolvePhotoModel(photo.photoUrl)
                    val isCurrentPage = pagerState.currentPage == page

                    ZoomablePhoto(
                        model = model,
                        isCurrentPage = isCurrentPage,
                        onToggleUi = {
                            val nextVisible = !showUiElements
                            showUiElements = nextVisible
                            if (nextVisible) uiInteractionTick++
                        },
                        onZoomChanged = { zoomed ->
                            if (pagerState.currentPage == page) {
                                isCurrentPhotoZoomed = zoomed
                            }
                        }
                    )
                }

                // Top Bar
                AnimatedVisibility(
                    visible = showUiElements,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.TopCenter)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding())
                            .padding(horizontal = 8.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            IconButton(onClick = onDismissRequest) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back",
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Text(
                                text = "${pagerState.currentPage + 1}/${photos.size}",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }

                // Bottom Bar
                AnimatedVisibility(
                    visible = showUiElements,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.BottomCenter)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 8.dp)
                            .padding(top = 16.dp, start = 16.dp, end = 16.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        BottomBarAction(icon = Icons.Outlined.Share, text = "Share") {
                            uiInteractionTick++
                            /* No-op as requested */
                        }
                        BottomBarAction(icon = Icons.Outlined.Save, text = "Save") {
                            uiInteractionTick++
                            val currentPhoto = photos[pagerState.currentPage]
                            Toast.makeText(context, "Saving photo...", Toast.LENGTH_SHORT).show()
                            coroutineScope.launch {
                                val result = com.sunflower.pinpic.common.MediaStoreUtils.savePhotosToDevice(
                                    context,
                                    listOf(currentPhoto)
                                )
                                val msg = if (result.savedCount > 0) {
                                    "Saved photo to Pictures/PinPic"
                                } else {
                                    "Failed to save photo"
                                }
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        }
                        if (onEditPhoto != null) {
                            BottomBarAction(icon = Icons.Outlined.Edit, text = "Edit") {
                                uiInteractionTick++
                                onEditPhoto(photos[pagerState.currentPage])
                            }
                        }
                        if (onDeletePhoto != null) {
                            BottomBarAction(icon = Icons.Outlined.Delete, text = "Delete") {
                                uiInteractionTick++
                                showDeleteConfirmDialog = true
                            }
                        }
                        BottomBarAction(icon = Icons.Outlined.Info, text = "Info") {
                            uiInteractionTick++
                            showInfoDialog = true
                        }
                    }
                }
            }
        }
    }
    
    if (showDeleteConfirmDialog && onDeletePhoto != null) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmDialog = false },
            title = { Text("Delete Photo") },
            text = { Text("Are you sure you want to delete this photo?") },
            confirmButton = {
                TextButton(onClick = {
                    onDeletePhoto(photos[pagerState.currentPage])
                    showDeleteConfirmDialog = false
                }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirmDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
    
    if (showInfoDialog) {
        val currentPhoto = photos[pagerState.currentPage]
        PhotoInfoDialog(
            photo = currentPhoto,
            onDismissRequest = { showInfoDialog = false },
            onEditClick = if (onEditPhoto != null) { { onEditPhoto(currentPhoto) } } else null
        )
    }
}

@Composable
private fun ZoomablePhoto(
    model: Any,
    isCurrentPage: Boolean,
    onToggleUi: () -> Unit,
    onZoomChanged: (Boolean) -> Unit
) {
    val minScale = 1f
    val maxScale = 5f
    val doubleTapScale = 2.5f

    val scale = remember { Animatable(1f) }
    val offsetX = remember { Animatable(0f) }
    val offsetY = remember { Animatable(0f) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    val coroutineScope = rememberCoroutineScope()

    val isZoomed by remember {
        derivedStateOf { scale.value > 1.01f }
    }

    LaunchedEffect(isZoomed) {
        onZoomChanged(isZoomed)
    }

    LaunchedEffect(isCurrentPage) {
        if (!isCurrentPage) {
            scale.snapTo(1f)
            offsetX.snapTo(0f)
            offsetY.snapTo(0f)
        }
    }

    fun clampOffset(targetOffset: Offset, targetScale: Float, size: IntSize): Offset {
        val maxX = (size.width * (targetScale - 1f)) / 2f
        val maxY = (size.height * (targetScale - 1f)) / 2f
        return Offset(
            x = targetOffset.x.coerceIn(-maxX, maxX),
            y = targetOffset.y.coerceIn(-maxY, maxY)
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { containerSize = it }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { onToggleUi() },
                    onDoubleTap = { tapOffset ->
                        coroutineScope.launch {
                            if (scale.value > 1.01f) {
                                launch { scale.animateTo(1f) }
                                launch { offsetX.animateTo(0f) }
                                launch { offsetY.animateTo(0f) }
                            } else {
                                val center = Offset(
                                    containerSize.width / 2f,
                                    containerSize.height / 2f
                                )
                                val rawOffset = Offset(
                                    x = (center.x - tapOffset.x) * (doubleTapScale - 1f),
                                    y = (center.y - tapOffset.y) * (doubleTapScale - 1f)
                                )
                                val clamped = clampOffset(rawOffset, doubleTapScale, containerSize)
                                launch { scale.animateTo(doubleTapScale) }
                                launch { offsetX.animateTo(clamped.x) }
                                launch { offsetY.animateTo(clamped.y) }
                            }
                        }
                    }
                )
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val pressedCount = event.changes.count { it.pressed }

                        if (pressedCount >= 2) {
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            val centroid = event.calculateCentroid(useCurrent = true)

                            if (zoomChange != 1f || panChange != Offset.Zero) {
                                val oldScale = scale.value
                                val newScale = (oldScale * zoomChange).coerceIn(minScale, maxScale)
                                val center = Offset(
                                    containerSize.width / 2f,
                                    containerSize.height / 2f
                                )
                                val centroidOffset = if (centroid != Offset.Unspecified) {
                                    centroid - center
                                } else {
                                    Offset.Zero
                                }
                                val scaleRatio = newScale / oldScale
                                val currentOffset = Offset(offsetX.value, offsetY.value)
                                val rawOffset =
                                    (currentOffset - centroidOffset) * scaleRatio + centroidOffset + panChange
                                val clamped = clampOffset(rawOffset, newScale, containerSize)

                                coroutineScope.launch {
                                    scale.snapTo(newScale)
                                    offsetX.snapTo(clamped.x)
                                    offsetY.snapTo(clamped.y)
                                }

                                event.changes.forEach { change ->
                                    if (change.positionChanged()) {
                                        change.consume()
                                    }
                                }
                            }
                        } else if (pressedCount == 1 && scale.value > 1.01f) {
                            val panChange = event.calculatePan()
                            if (panChange != Offset.Zero) {
                                val clamped = clampOffset(
                                    Offset(offsetX.value + panChange.x, offsetY.value + panChange.y),
                                    scale.value,
                                    containerSize
                                )
                                coroutineScope.launch {
                                    offsetX.snapTo(clamped.x)
                                    offsetY.snapTo(clamped.y)
                                }
                                event.changes.forEach { change ->
                                    if (change.positionChanged()) {
                                        change.consume()
                                    }
                                }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
    ) {
        AsyncImage(
            model = model,
            contentDescription = "Full Screen Photo",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale.value
                    scaleY = scale.value
                    translationX = offsetX.value
                    translationY = offsetY.value
                }
        )
    }
}

@Composable
fun BottomBarAction(icon: ImageVector, text: String, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(8.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = text,
            tint = MaterialTheme.colorScheme.onSurface
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
