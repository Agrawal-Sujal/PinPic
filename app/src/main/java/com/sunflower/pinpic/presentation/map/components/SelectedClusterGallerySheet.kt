package com.sunflower.pinpic.presentation.map.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.sunflower.pinpic.domain.model.Cluster
import com.sunflower.pinpic.domain.model.Photo
import com.sunflower.pinpic.presentation.common.resolvePhotoModel
import com.sunflower.pinpic.presentation.gallery.GalleryContent
import com.sunflower.pinpic.presentation.gallery.GalleryUiState

@Composable
fun SelectedClusterGallerySheet(
    photos: List<Photo>,
    onClose: () -> Unit,
    onDeletePhotos: (List<Photo>) -> Unit,
    cluster: Cluster? = null,
    onEditCluster: ((Cluster) -> Unit)? = null,
    showThumbnailAndLocation: Boolean = true,
    modifier: Modifier = Modifier
) {
    var showEditDialog by remember { mutableStateOf(false) }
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

    val canEditCluster = showThumbnailAndLocation && cluster != null && onEditCluster != null && photos.isNotEmpty()

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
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
                allPhotos = photos,
                showHeader = false,
                onEdit = null
            )

            if (canEditCluster) {
                var expanded by remember { mutableStateOf(false) }
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                ) {
                    IconButton(onClick = { expanded = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "Menu")
                    }
                    DropdownMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Edit Thumbnail") },
                            onClick = {
                                showEditDialog = true
                                expanded = false
                            }
                        )
                    }
                }
            }
        }
    }

    if (showEditDialog && canEditCluster && cluster != null && onEditCluster != null) {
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
        title = { Text("Edit Cluster Thumbnail") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text("Select a photo from this cluster:", style = MaterialTheme.typography.labelMedium)
                Spacer(modifier = Modifier.height(8.dp))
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
                                .size(64.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .border(
                                    width = if (isSelected) 3.dp else 0.dp,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent,
                                    shape = RoundedCornerShape(8.dp)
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
            TextButton(
                enabled = selectedThumbnailId != null && photos.any { it.localPhotoId == selectedThumbnailId },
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
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
