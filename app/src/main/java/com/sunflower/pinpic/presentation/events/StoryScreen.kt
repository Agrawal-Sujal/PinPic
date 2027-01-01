package com.sunflower.pinpic.presentation.events

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import coil.compose.AsyncImage
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.compose.GoogleMap
import com.google.maps.android.compose.Marker
import com.google.maps.android.compose.Polyline
import com.google.maps.android.compose.rememberCameraPositionState
import com.google.maps.android.compose.rememberMarkerState
import com.sunflower.pinpic.data.local.entity.CollectionType
import com.sunflower.pinpic.domain.model.Photo
import com.sunflower.pinpic.domain.model.PhotoCollection
import com.sunflower.pinpic.presentation.common.FullScreenPhotoViewer
import com.sunflower.pinpic.presentation.events.components.AddPhotosBottomSheet
import com.sunflower.pinpic.presentation.events.components.EditCollectionBottomSheet
import com.sunflower.pinpic.presentation.events.components.TripReplayOverlay
import java.io.File

@Composable
fun StoryScreen(
    collectionId: String,
    onBack: () -> Unit,
    viewModel: StoryViewModel = hiltViewModel()
) {
    LaunchedEffect(collectionId) {
        viewModel.loadCollection(collectionId)
    }

    val uiState by viewModel.uiState.collectAsState()
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showEditSheet by remember { mutableStateOf(false) }
    var showAddPhotosSheet by remember { mutableStateOf(false) }
    var photoToRemove by remember { mutableStateOf<Photo?>(null) }
    var selectedPhotoIndex by remember { mutableStateOf<Int?>(null) }

    when {
        uiState.isLoading -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            }
        }
        uiState.notFound || uiState.collection == null -> {
            LaunchedEffect(Unit) { onBack() }
        }
        else -> {
            val collection = uiState.collection!!
            val onPhotoClick: (Photo) -> Unit = { photo ->
                val idx = collection.photos.indexOfFirst { it.localPhotoId == photo.localPhotoId }
                if (idx >= 0) selectedPhotoIndex = idx
            }
            val onRemovePhotoClick: (Photo) -> Unit = { photo ->
                photoToRemove = photo
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
                    .systemBarsPadding()
            ) {
                // Top Bar
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 1.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            IconButton(onClick = onBack) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back"
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = collection.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${collection.type.label} • ${collection.photos.size} photos",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { showAddPhotosSheet = true }) {
                                Icon(
                                    imageVector = Icons.Filled.AddPhotoAlternate,
                                    contentDescription = "Add photos"
                                )
                            }
                            IconButton(onClick = { showEditSheet = true }) {
                                Icon(
                                    imageVector = Icons.Filled.Edit,
                                    contentDescription = "Edit collection details"
                                )
                            }
                            IconButton(onClick = { showDeleteDialog = true }) {
                                Icon(
                                    imageVector = Icons.Filled.Delete,
                                    contentDescription = "Delete collection",
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }

                // Polymorphic dispatch matching Web's StoryPage.jsx
                when (collection.type) {
                    CollectionType.TRIP -> TripStoryLayout(collection, onPhotoClick, onRemovePhotoClick)
                    CollectionType.VISIT -> VisitStoryLayout(collection, onPhotoClick, onRemovePhotoClick)
                    CollectionType.EVENT -> EventStoryLayout(collection, onPhotoClick, onRemovePhotoClick)
                    CollectionType.DAY_OUT -> DayOutStoryLayout(collection, onPhotoClick, onRemovePhotoClick)
                    CollectionType.CUSTOM -> CustomStoryLayout(collection, onPhotoClick, onRemovePhotoClick)
                }
            }

            if (showEditSheet) {
                EditCollectionBottomSheet(
                    collection = collection,
                    onDismissRequest = { showEditSheet = false },
                    onSave = { type, title, description, coverId ->
                        showEditSheet = false
                        viewModel.updateDetails(collectionId, type, title, description, coverId)
                    }
                )
            }

            if (showAddPhotosSheet) {
                val existingIds = remember(collection.photos) {
                    collection.photos.map { it.localPhotoId }.toSet()
                }
                val availableToAdd = remember(uiState.allPhotos, existingIds) {
                    uiState.allPhotos.filterNot { it.localPhotoId in existingIds }
                }
                AddPhotosBottomSheet(
                    availablePhotos = availableToAdd,
                    onDismissRequest = { showAddPhotosSheet = false },
                    onAddPhotos = { chosen ->
                        showAddPhotosSheet = false
                        viewModel.addPhotos(collectionId, chosen)
                    }
                )
            }

            if (photoToRemove != null) {
                AlertDialog(
                    onDismissRequest = { photoToRemove = null },
                    title = { Text("Remove Photo") },
                    text = { Text("Remove this photo from the collection? It will remain in your gallery and on the map.") },
                    confirmButton = {
                        TextButton(onClick = {
                            val target = photoToRemove
                            photoToRemove = null
                            if (target != null) {
                                viewModel.removePhoto(collectionId, target.localPhotoId)
                            }
                        }) {
                            Text("Remove", color = MaterialTheme.colorScheme.error)
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { photoToRemove = null }) {
                            Text("Cancel")
                        }
                    }
                )
            }

            if (selectedPhotoIndex != null && collection.photos.isNotEmpty()) {
                FullScreenPhotoViewer(
                    photos = collection.photos,
                    initialPageIndex = selectedPhotoIndex!!,
                    onDismissRequest = { selectedPhotoIndex = null },
                    onDeletePhoto = null
                )
            }
        }
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text("Delete Collection") },
            text = { Text("Are you sure you want to delete this collection? Your photos will not be deleted.") },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteDialog = false
                    viewModel.deleteCollection(collectionId, onBack)
                }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun TripStoryLayout(
    collection: PhotoCollection,
    onPhotoClick: (Photo) -> Unit,
    onRemovePhotoClick: (Photo) -> Unit
) {
    val geoPhotos = remember(collection.photos) {
        collection.photos.filter { it.location != null }
    }
    var showReplay by remember { mutableStateOf(false) }
    var replayIndex by remember { mutableIntStateOf(0) }
    var isPlaying by remember { mutableStateOf(false) }
    var playbackSpeed by remember { mutableIntStateOf(1) }

    val startLatLng = geoPhotos.firstOrNull()?.location?.let { LatLng(it.latitude, it.longitude) }
        ?: LatLng(20.5937, 78.9629)
    val cameraPositionState = rememberCameraPositionState {
        position = CameraPosition.fromLatLngZoom(startLatLng, if (geoPhotos.isNotEmpty()) 10f else 3f)
    }

    LaunchedEffect(replayIndex, showReplay) {
        if (showReplay) {
            val stop = collection.photos.getOrNull(replayIndex)?.location ?: return@LaunchedEffect
            cameraPositionState.animate(
                CameraUpdateFactory.newLatLngZoom(LatLng(stop.latitude, stop.longitude), 13f),
                durationMs = 600
            )
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            contentPadding = PaddingValues(bottom = if (showReplay) 230.dp else 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (geoPhotos.isNotEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(240.dp)
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                            .clip(RoundedCornerShape(20.dp))
                    ) {
                        GoogleMap(
                            modifier = Modifier.fillMaxSize(),
                            cameraPositionState = cameraPositionState
                        ) {
                            val points = geoPhotos.mapNotNull { p ->
                                p.location?.let { LatLng(it.latitude, it.longitude) }
                            }
                            if (points.size >= 2) {
                                Polyline(
                                    points = points,
                                    color = MaterialTheme.colorScheme.primary,
                                    width = 6f
                                )
                            }
                            geoPhotos.forEachIndexed { idx, p ->
                                val loc = p.location ?: return@forEachIndexed
                                Marker(
                                    state = rememberMarkerState(position = LatLng(loc.latitude, loc.longitude)),
                                    title = "#${idx + 1} ${loc.locationName}"
                                )
                            }
                        }

                        if (!showReplay && collection.photos.isNotEmpty()) {
                            Button(
                                onClick = {
                                    replayIndex = 0
                                    showReplay = true
                                    isPlaying = true
                                },
                                shape = CircleShape,
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(12.dp)
                            ) {
                                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Replay Trip", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            if (!collection.description.isNullOrBlank()) {
                item {
                    Text(
                        text = collection.description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }
            }

            val groupedByDate = collection.photos.groupBy { it.takenAt.ifBlank { "Undated" } }
            groupedByDate.forEach { (date, photos) ->
                item {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CalendarToday,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = date,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                item {
                    StoryPhotoGrid(
                        photos = photos,
                        onPhotoClick = onPhotoClick,
                        onRemovePhotoClick = onRemovePhotoClick
                    )
                }
            }
        }

        if (showReplay) {
            TripReplayOverlay(
                photos = collection.photos,
                currentIndex = replayIndex,
                isPlaying = isPlaying,
                playbackSpeed = playbackSpeed,
                onPlayPause = { isPlaying = it },
                onPrevious = { if (replayIndex > 0) replayIndex-- },
                onNext = { if (replayIndex < collection.photos.lastIndex) replayIndex++ },
                onSpeedChange = { playbackSpeed = it },
                onClose = {
                    isPlaying = false
                    showReplay = false
                },
                onSelectPhoto = onPhotoClick,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 16.dp)
            )
        }
    }
}

@Composable
private fun VisitStoryLayout(
    collection: PhotoCollection,
    onPhotoClick: (Photo) -> Unit,
    onRemovePhotoClick: (Photo) -> Unit
) {
    LazyColumn(
        contentPadding = PaddingValues(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            StoryHeroHeader(collection)
        }
        item {
            StoryPhotoGrid(
                photos = collection.photos,
                onPhotoClick = onPhotoClick,
                onRemovePhotoClick = onRemovePhotoClick
            )
        }
    }
}

@Composable
private fun EventStoryLayout(
    collection: PhotoCollection,
    onPhotoClick: (Photo) -> Unit,
    onRemovePhotoClick: (Photo) -> Unit
) {
    // Group by time-of-day buckets matching Web's groupPhotosByTimeOfDay
    val buckets = remember(collection.photos) {
        val morning = mutableListOf<Photo>()
        val afternoon = mutableListOf<Photo>()
        val evening = mutableListOf<Photo>()
        val night = mutableListOf<Photo>()
        collection.photos.forEach { photo ->
            val hour = Regex("""T(\d{2}):""").find(photo.takenAt)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: 12
            when (hour) {
                in 5..11 -> morning.add(photo)
                in 12..16 -> afternoon.add(photo)
                in 17..20 -> evening.add(photo)
                else -> night.add(photo)
            }
        }
        listOf(
            "Morning" to morning,
            "Afternoon / Ceremony" to afternoon,
            "Evening / Reception" to evening,
            "Late Night / Party" to night
        ).filter { it.second.isNotEmpty() }
    }

    LazyColumn(
        contentPadding = PaddingValues(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item { StoryHeroHeader(collection) }
        buckets.forEach { (label, photos) ->
            item {
                Text(
                    text = "$label (${photos.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }
            item {
                StoryPhotoGrid(
                    photos = photos,
                    onPhotoClick = onPhotoClick,
                    onRemovePhotoClick = onRemovePhotoClick
                )
            }
        }
    }
}

@Composable
private fun DayOutStoryLayout(
    collection: PhotoCollection,
    onPhotoClick: (Photo) -> Unit,
    onRemovePhotoClick: (Photo) -> Unit
) {
    val stops = remember(collection.photos) {
        collection.photos.groupBy { it.location?.locationName ?: "Stop" }.entries.toList()
    }

    LazyColumn(
        contentPadding = PaddingValues(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item { StoryHeroHeader(collection) }
        items(stops.size) { index ->
            val (stopName, photos) = stops[index]
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 16.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "${index + 1}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Icon(
                        imageVector = Icons.Filled.LocationOn,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = stopName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
                StoryPhotoGrid(
                    photos = photos,
                    onPhotoClick = onPhotoClick,
                    onRemovePhotoClick = onRemovePhotoClick
                )
            }
        }
    }
}

@Composable
private fun CustomStoryLayout(
    collection: PhotoCollection,
    onPhotoClick: (Photo) -> Unit,
    onRemovePhotoClick: (Photo) -> Unit
) {
    LazyColumn(
        contentPadding = PaddingValues(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item { StoryHeroHeader(collection) }
        item {
            StoryPhotoGrid(
                photos = collection.photos,
                onPhotoClick = onPhotoClick,
                onRemovePhotoClick = onRemovePhotoClick
            )
        }
    }
}

@Composable
private fun StoryHeroHeader(collection: PhotoCollection) {
    Column(modifier = Modifier.fillMaxWidth()) {
        val coverPath = collection.coverPhoto?.photoUrl
        if (!coverPath.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(210.dp)
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .clip(RoundedCornerShape(20.dp))
            ) {
                val model: Any = if (coverPath.startsWith("http")) coverPath else File(coverPath)
                AsyncImage(
                    model = model,
                    contentDescription = collection.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.6f))
                            )
                        )
                )
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(16.dp)
                ) {
                    Text(
                        text = collection.title,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color.White
                    )
                    if (!collection.startDate.isNullOrBlank()) {
                        Text(
                            text = if (collection.endDate.isNullOrBlank() || collection.startDate == collection.endDate) {
                                collection.startDate
                            } else {
                                "${collection.startDate} – ${collection.endDate}"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White.copy(alpha = 0.9f)
                        )
                    }
                }
            }
        }
        if (!collection.description.isNullOrBlank()) {
            Text(
                text = collection.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
        }
    }
}

@Composable
private fun StoryPhotoGrid(
    photos: List<Photo>,
    onPhotoClick: (Photo) -> Unit,
    onRemovePhotoClick: (Photo) -> Unit
) {
    val rows = photos.chunked(3)
    Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
    ) {
        rows.forEach { row ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                for (i in 0 until 3) {
                    if (i < row.size) {
                        val photo = row[i]
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .clickable { onPhotoClick(photo) }
                        ) {
                            val path = photo.lowerResolutionPhotoUrl ?: photo.photoUrl
                            val model: Any = if (path.startsWith("http")) path else File(path)
                            AsyncImage(
                                model = model,
                                contentDescription = photo.photoName,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(4.dp)
                                    .size(24.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.6f))
                                    .clickable { onRemovePhotoClick(photo) },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Remove photo from collection",
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}
