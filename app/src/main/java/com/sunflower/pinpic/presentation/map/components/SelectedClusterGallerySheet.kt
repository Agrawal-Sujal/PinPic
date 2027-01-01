package com.sunflower.pinpic.presentation.map.components

import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.sunflower.pinpic.data.local.entity.Visibility
import com.sunflower.pinpic.data.remote.dto.LocationSuggestionDto
import com.sunflower.pinpic.domain.model.Cluster
import com.sunflower.pinpic.domain.model.Location
import com.sunflower.pinpic.domain.model.Photo
import com.sunflower.pinpic.presentation.common.resolvePhotoModel
import com.sunflower.pinpic.presentation.gallery.GalleryContent
import com.sunflower.pinpic.presentation.gallery.GalleryUiState
import com.sunflower.pinpic.ui.theme.PinPicTheme
import kotlinx.coroutines.launch

@RequiresApi(Build.VERSION_CODES.Q)
@Composable
fun SelectedClusterGallerySheet(
    photos: List<Photo>,
    onClose: () -> Unit,
    onDeletePhotos: (List<Photo>) -> Unit,
    cluster: Cluster? = null,
    onEditCluster: ((Cluster) -> Unit)? = null,
    onEditPhoto: ((
        photo: Photo,
        newName: String,
        newVisibility: Visibility,
        newLocation: Location?,
        newTakenAt: String,
        resetLocation: Boolean,
        resetDate: Boolean
    ) -> Unit)? = null,
    onUpdateVisibility: ((List<Photo>, Visibility) -> Unit)? = null,
    onSearchLocations: (suspend (String) -> Result<List<LocationSuggestionDto>>)? = null,
    onAddNewPhotos: ((List<Uri>) -> Unit)? = null,
    onAddExistingPhotos: ((List<Photo>) -> Unit)? = null,
    onLoadGalleryPhotos: (suspend () -> List<Photo>)? = null,
    showThumbnailAndLocation: Boolean = true,
    modifier: Modifier = Modifier
) {
    val coroutineScope = rememberCoroutineScope()
    var showEditDialog by remember { mutableStateOf(false) }
    var showAddChooser by remember { mutableStateOf(false) }
    var showGalleryPicker by remember { mutableStateOf(false) }
    var galleryCandidates by remember { mutableStateOf<List<Photo>>(emptyList()) }
    var isLoadingCandidates by remember { mutableStateOf(false) }
    var isSelectionMode by remember { mutableStateOf(false) }
    var forceSelectionMode by remember { mutableStateOf(false) }

    val groupedByDate = remember(photos) { photos.groupBy { it.takenAt } }
    val groupedByLocation = remember(photos) { photos.groupBy { it.location?.locationName ?: "Unknown Location" } }

    var uiState by remember(photos) {
        mutableStateOf(
            GalleryUiState(
                photosGroupedByDate = groupedByDate,
                photosGroupedByLocation = groupedByLocation
            )
        )
    }

    val mediaPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris ->
        if (uris.isNotEmpty()) {
            onAddNewPhotos?.invoke(uris)
        }
    }

    val canEditCluster = showThumbnailAndLocation && cluster != null && onEditCluster != null && photos.size > 1
    val canAddPhotos = onAddNewPhotos != null || onAddExistingPhotos != null

    val locationLabel = remember(cluster, photos) {
        val loc = cluster?.location ?: photos.firstOrNull()?.location
        val name = loc?.locationName?.takeIf { it.isNotBlank() && it != "Unknown Location" }
        when {
            name != null -> name
            loc != null -> "${"%.4f".format(loc.latitude)}, ${"%.4f".format(loc.longitude)}"
            else -> "Cluster location"
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
    ) {
        // Mini Gallery Header (hidden when SelectionActionBar takes over)
        if (!isSelectionMode) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${photos.size} ${if (photos.size == 1) "Photo" else "Photos"}",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.LocationOn,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = locationLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (canAddPhotos) {
                        Button(
                            onClick = { showAddChooser = true },
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                            elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
                            modifier = Modifier.height(36.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = "Add photos",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Add",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                    }

                    if (photos.isNotEmpty()) {
                        IconButton(onClick = { forceSelectionMode = true }) {
                            Icon(
                                imageVector = Icons.Default.Checklist,
                                contentDescription = "Select photos",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (canEditCluster) {
                        var expanded by remember { mutableStateOf(false) }
                        Box {
                            IconButton(onClick = { expanded = true }) {
                                Icon(
                                    imageVector = Icons.Default.MoreVert,
                                    contentDescription = "More options",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            DropdownMenu(
                                expanded = expanded,
                                onDismissRequest = { expanded = false },
                                containerColor = MaterialTheme.colorScheme.surface,
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = "Edit Thumbnail",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Outlined.Image,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    },
                                    onClick = {
                                        showEditDialog = true
                                        expanded = false
                                    }
                                )
                            }
                        }
                    }

                    IconButton(onClick = onClose) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        }

        Box(modifier = Modifier.weight(1f)) {
            GalleryContent(
                uiState = uiState,
                onToggleDate = { dateStr ->
                    val currentExpanded = uiState.expandedDates
                    val newExpanded = if (currentExpanded.contains(dateStr)) {
                        currentExpanded - dateStr
                    } else {
                        currentExpanded + dateStr
                    }
                    uiState = uiState.copy(expandedDates = newExpanded)
                },
                onToggleLocation = { locStr ->
                    val currentExpanded = uiState.expandedLocations
                    val newExpanded = if (currentExpanded.contains(locStr)) {
                        currentExpanded - locStr
                    } else {
                        currentExpanded + locStr
                    }
                    uiState = uiState.copy(expandedLocations = newExpanded)
                },
                onDeletePhotos = onDeletePhotos,
                onUpdateVisibility = onUpdateVisibility,
                onEditPhoto = onEditPhoto,
                onSearchLocations = onSearchLocations,
                onSelectionModeChange = { active ->
                    isSelectionMode = active
                    if (!active) forceSelectionMode = false
                },
                forceSelectionMode = forceSelectionMode,
                onExitSelectionMode = { forceSelectionMode = false },
                allPhotos = photos,
                allowSelection = true,
                showHeader = false
            )
        }
    }

    if (showAddChooser) {
        AlertDialog(
            onDismissRequest = { showAddChooser = false },
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    text = "Add Photos to Spot",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (onAddNewPhotos != null) {
                        AddOptionCard(
                            icon = {
                                Icon(
                                    imageVector = Icons.Outlined.Upload,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                            },
                            title = "Upload New Photos",
                            subtitle = "Pick from device and pin to this location",
                            onClick = {
                                showAddChooser = false
                                mediaPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            }
                        )
                    }
                    if (onAddExistingPhotos != null && onLoadGalleryPhotos != null) {
                        AddOptionCard(
                            icon = {
                                Icon(
                                    imageVector = Icons.Outlined.Image,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.size(20.dp)
                                )
                            },
                            title = "Move From Gallery",
                            subtitle = "Selected photos will move to this spot",
                            onClick = {
                                showAddChooser = false
                                showGalleryPicker = true
                                isLoadingCandidates = true
                                coroutineScope.launch {
                                    val currentIds = photos.map { it.localPhotoId }.toSet()
                                    galleryCandidates = onLoadGalleryPhotos()
                                        .filter { it.localPhotoId !in currentIds }
                                    isLoadingCandidates = false
                                }
                            }
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showAddChooser = false }) {
                    Text(
                        text = "Cancel",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        )
    }

    if (showGalleryPicker && onAddExistingPhotos != null) {
        AddFromGalleryDialog(
            photos = galleryCandidates,
            isLoading = isLoadingCandidates,
            onDismiss = { showGalleryPicker = false },
            onConfirm = { selected ->
                onAddExistingPhotos(selected)
                showGalleryPicker = false
            }
        )
    }

    if (showEditDialog && canEditCluster) {
        EditClusterMetadataDialog(
            cluster = cluster,
            photos = photos,
            onDismiss = { showEditDialog = false },
            onSave = { updatedCluster ->
                onEditCluster(updatedCluster)
                showEditDialog = false
            }
        )
    }
}

@Composable
private fun AddOptionCard(
    icon: @Composable () -> Unit,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.background),
                contentAlignment = Alignment.Center
            ) {
                icon()
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun AddFromGalleryDialog(
    photos: List<Photo>,
    isLoading: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (List<Photo>) -> Unit
) {
    var selectedIds by remember { mutableStateOf(emptySet<Int>()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text(
                text = "Move From Gallery",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 180.dp, max = 380.dp)
            ) {
                if (isLoading) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    }
                } else if (photos.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "No other photos available in your gallery.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    Text(
                        text = "Selected photos will move to this cluster's location.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 10.dp)
                    )
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        items(photos, key = { it.localPhotoId }) { photo ->
                            val isSelected = photo.localPhotoId in selectedIds
                            val model = resolvePhotoModel(photo.effectiveThumbnail)
                            Box(
                                modifier = Modifier
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .border(
                                        width = if (isSelected) 2.5.dp else 0.dp,
                                        color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent,
                                        shape = RoundedCornerShape(10.dp)
                                    )
                                    .clickable {
                                        selectedIds = if (isSelected) {
                                            selectedIds - photo.localPhotoId
                                        } else {
                                            selectedIds + photo.localPhotoId
                                        }
                                    }
                            ) {
                                AsyncImage(
                                    model = model,
                                    contentDescription = photo.photoName,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                                if (isSelected) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(Color.Black.copy(alpha = 0.3f))
                                    )
                                    Icon(
                                        imageVector = Icons.Filled.CheckCircle,
                                        contentDescription = "Selected",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(4.dp)
                                            .size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = selectedIds.isNotEmpty(),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ),
                onClick = {
                    onConfirm(photos.filter { it.localPhotoId in selectedIds })
                }
            ) {
                Text(
                    text = if (selectedIds.isEmpty()) "Move" else "Move (${selectedIds.size})",
                    fontWeight = FontWeight.SemiBold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = "Cancel",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    )
}

@Composable
fun EditClusterMetadataDialog(
    cluster: Cluster,
    photos: List<Photo>,
    onDismiss: () -> Unit,
    onSave: (Cluster) -> Unit
) {
    // Restrict thumbnails strictly to existing photos in this cluster for data integrity
    var selectedThumbnailId by remember(cluster.localClusterId, photos) {
        mutableStateOf(
            cluster.thumbnail?.localPhotoId?.takeIf { id -> photos.any { it.localPhotoId == id } }
                ?: photos.firstOrNull()?.localPhotoId
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text(
                text = "Edit Cluster Thumbnail",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Select a photo from this cluster:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(10.dp))
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(photos, key = { it.localPhotoId }) { photo ->
                        val isSelected = photo.localPhotoId == selectedThumbnailId
                        val model = photo.effectiveThumbnail.takeIf { it.isNotBlank() }?.let { resolvePhotoModel(it) }
                        AsyncImage(
                            model = model,
                            contentDescription = "Thumbnail option",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(68.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .border(
                                    width = if (isSelected) 3.dp else 1.dp,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                    shape = RoundedCornerShape(10.dp)
                                )
                                .clickable {
                                    selectedThumbnailId = photo.localPhotoId
                                }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = selectedThumbnailId != null && photos.any { it.localPhotoId == selectedThumbnailId },
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ),
                onClick = {
                    val matchedPhoto = photos.firstOrNull { it.localPhotoId == selectedThumbnailId }
                        ?: photos.firstOrNull()
                    if (matchedPhoto != null) {
                        onSave(cluster.copy(thumbnail = matchedPhoto))
                    } else {
                        onDismiss()
                    }
                }
            ) {
                Text("Save", fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = "Cancel",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    )
}

private fun sampleClusterAndPhotos(): Pair<Cluster, List<Photo>> {
    val loc = Location(
        latitude = 19.0760,
        longitude = 72.8777,
        locationName = "Marine Drive, Mumbai"
    )
    val photos = (1..9).map { idx ->
        Photo(
            localPhotoId = idx,
            userId = "preview-user",
            photoName = "Sunset #$idx",
            takenAt = "2026-12-2${idx.coerceAtMost(9)}",
            editedAt = "2026-12-2${idx.coerceAtMost(9)}",
            location = loc,
            visibility = if (idx % 2 == 0) Visibility.PUBLIC else Visibility.PRIVATE,
            photoUrl = ""
        )
    }
    val cluster = Cluster(
        localClusterId = 1,
        location = loc,
        photoCount = photos.size,
        thumbnail = photos.first(),
        photos = photos
    )
    return cluster to photos
}

@RequiresApi(Build.VERSION_CODES.Q)
@Preview(name = "Light", showBackground = true, widthDp = 412, heightDp = 915)
@Preview(name = "Dark", showBackground = true, widthDp = 412, heightDp = 915, uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES)
@Composable
fun SelectedClusterGallerySheetPreview() {
    val (cluster, photos) = remember { sampleClusterAndPhotos() }
    val isDark = (androidx.compose.ui.platform.LocalConfiguration.current.uiMode and
        android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
        android.content.res.Configuration.UI_MODE_NIGHT_YES
    PinPicTheme(darkTheme = isDark) {
        SelectedClusterGallerySheet(
            photos = photos,
            cluster = cluster,
            onClose = {},
            onDeletePhotos = {},
            onEditCluster = {},
            onEditPhoto = { _, _, _, _, _, _, _ -> },
            onUpdateVisibility = { _, _ -> },
            onAddNewPhotos = {},
            onAddExistingPhotos = {},
            onLoadGalleryPhotos = { emptyList() }
        )
    }
}
