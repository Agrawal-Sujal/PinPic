package com.sunflower.pinpic.presentation.gallery.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.compose.GoogleMap
import com.google.maps.android.compose.MapUiSettings
import com.google.maps.android.compose.Marker
import com.google.maps.android.compose.rememberCameraPositionState
import com.google.maps.android.compose.rememberMarkerState
import com.sunflower.pinpic.data.local.entity.Visibility
import com.sunflower.pinpic.data.remote.dto.LocationSuggestionDto
import com.sunflower.pinpic.domain.model.Location
import com.sunflower.pinpic.domain.model.Photo
import com.sunflower.pinpic.presentation.map.components.LocationSearchBar
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditPhotoBottomSheet(
    photo: Photo,
    onSearchLocations: suspend (String) -> Result<List<LocationSuggestionDto>>,
    onDismissRequest: () -> Unit,
    onSave: (
        newName: String,
        newVisibility: Visibility,
        newLocation: Location?,
        newTakenAt: String,
        resetLocation: Boolean,
        resetDate: Boolean
    ) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val coroutineScope = rememberCoroutineScope()

    var name by remember(photo.localPhotoId) { mutableStateOf(photo.photoName) }
    var visibility by remember(photo.localPhotoId) { mutableStateOf(photo.visibility) }
    var takenAt by remember(photo.localPhotoId) { mutableStateOf(photo.takenAt) }
    var locationName by remember(photo.localPhotoId) { mutableStateOf(photo.location?.locationName ?: "") }
    var selectedLat by remember(photo.localPhotoId) { mutableStateOf(photo.location?.latitude) }
    var selectedLng by remember(photo.localPhotoId) { mutableStateOf(photo.location?.longitude) }
    var resetLocation by remember(photo.localPhotoId) { mutableStateOf(false) }
    var resetDate by remember(photo.localPhotoId) { mutableStateOf(false) }

    var showMap by remember { mutableStateOf(false) }
    var isMapExpanded by remember { mutableStateOf(false) }
    var showDatePicker by remember { mutableStateOf(false) }

    val initialLatLng = remember(selectedLat, selectedLng) {
        if (selectedLat != null && selectedLng != null) {
            LatLng(selectedLat!!, selectedLng!!)
        } else {
            LatLng(20.5937, 78.9629)
        }
    }
    val cameraPositionState = rememberCameraPositionState {
        position = CameraPosition.fromLatLngZoom(initialLatLng, if (selectedLat != null) 12f else 3f)
    }

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
        ) {
            Text(
                text = "Edit Photo Details",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(16.dp))

            // Photo Name
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Photo Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(16.dp))

            // Visibility
            Text(
                text = "Visibility",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilterChip(
                    selected = visibility == Visibility.PRIVATE,
                    onClick = { visibility = Visibility.PRIVATE },
                    label = { Text("Private") },
                    leadingIcon = {
                        Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                )
                FilterChip(
                    selected = visibility == Visibility.PUBLIC,
                    onClick = { visibility = Visibility.PUBLIC },
                    label = { Text("Public") },
                    leadingIcon = {
                        Icon(Icons.Filled.Public, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                )
            }
            Spacer(modifier = Modifier.height(16.dp))

            // Date taken
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Date Taken",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (photo.isDateEdited && !resetDate) {
                        Spacer(modifier = Modifier.width(8.dp))
                        EditedBadge()
                    }
                }
                if (photo.isDateEdited && !resetDate) {
                    TextButton(
                        onClick = {
                            resetDate = true
                            takenAt = photo.originalTakenAt ?: photo.takenAt
                        }
                    ) {
                        Icon(Icons.Filled.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Reset")
                    }
                }
            }
            OutlinedButton(
                onClick = { showDatePicker = true },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Filled.CalendarToday, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(takenAt.ifBlank { "Select Date" })
            }
            if (photo.isDateEdited && !photo.originalTakenAt.isNullOrBlank()) {
                Text(
                    text = "Original: ${photo.originalTakenAt}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            Spacer(modifier = Modifier.height(16.dp))

            // Location
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Location",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (photo.isLocationEdited && !resetLocation) {
                        Spacer(modifier = Modifier.width(8.dp))
                        EditedBadge()
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (photo.isLocationEdited && !resetLocation) {
                        TextButton(
                            onClick = {
                                resetLocation = true
                                selectedLat = photo.originalLatitude
                                selectedLng = photo.originalLongitude
                                locationName = photo.originalLocationName ?: ""
                            }
                        ) {
                            Icon(Icons.Filled.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Reset")
                        }
                    }
                    TextButton(onClick = { showMap = !showMap }) {
                        Icon(Icons.Filled.Map, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(if (showMap) "Hide Map" else "Pick on Map")
                    }
                }
            }

            OutlinedTextField(
                value = locationName,
                onValueChange = {
                    locationName = it
                    resetLocation = false
                },
                label = { Text("Location Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (selectedLat != null && selectedLng != null) {
                Text(
                    text = "Coords: ${"%.5f".format(selectedLat)}, ${"%.5f".format(selectedLng)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            if (photo.isLocationEdited && photo.originalLocationName != null) {
                Text(
                    text = "Original: ${photo.originalLocationName}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }

            if (showMap) {
                val markerState = rememberMarkerState(
                    position = LatLng(selectedLat ?: 0.0, selectedLng ?: 0.0)
                )
                LaunchedEffect(selectedLat, selectedLng) {
                    val lat = selectedLat ?: return@LaunchedEffect
                    val lng = selectedLng ?: return@LaunchedEffect
                    val target = LatLng(lat, lng)
                    if (markerState.position != target) {
                        markerState.position = target
                    }
                }
                LaunchedEffect(markerState) {
                    snapshotFlow { markerState.position }
                        .collect { pos ->
                            if (selectedLat != null && selectedLng != null &&
                                (pos.latitude != selectedLat || pos.longitude != selectedLng)
                            ) {
                                selectedLat = pos.latitude
                                selectedLng = pos.longitude
                                resetLocation = false
                            }
                        }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (isMapExpanded) 420.dp else 230.dp)
                        .clip(RoundedCornerShape(16.dp))
                ) {
                    GoogleMap(
                        modifier = Modifier.fillMaxSize(),
                        cameraPositionState = cameraPositionState,
                        uiSettings = MapUiSettings(
                            zoomControlsEnabled = true,
                            mapToolbarEnabled = false
                        ),
                        onMapClick = { latLng ->
                            selectedLat = latLng.latitude
                            selectedLng = latLng.longitude
                            resetLocation = false
                        }
                    ) {
                        if (selectedLat != null && selectedLng != null) {
                            Marker(
                                state = markerState,
                                draggable = true,
                                title = locationName.ifBlank { "Selected Location" }
                            )
                        }
                    }

                    LocationSearchBar(
                        onSearch = onSearchLocations,
                        onSelectLocation = { suggestion ->
                            val lat = suggestion.latitude
                            val lng = suggestion.longitude
                            if (lat != null && lng != null) {
                                selectedLat = lat
                                selectedLng = lng
                                locationName = suggestion.name.ifBlank { suggestion.displayName ?: "" }
                                resetLocation = false
                                coroutineScope.launch {
                                    cameraPositionState.animate(
                                        CameraUpdateFactory.newLatLngZoom(LatLng(lat, lng), 14f),
                                        durationMs = 600
                                    )
                                }
                            }
                        },
                        placeholder = "Search location to drop pin...",
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 10.dp, start = 10.dp, end = 54.dp)
                    )

                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                        shadowElevation = 4.dp,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 10.dp, end = 10.dp)
                            .size(38.dp)
                    ) {
                        IconButton(onClick = { isMapExpanded = !isMapExpanded }) {
                            Icon(
                                imageVector = if (isMapExpanded) Icons.Filled.CloseFullscreen else Icons.Filled.OpenInFull,
                                contentDescription = if (isMapExpanded) "Shrink Map" else "Expand Map",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onDismissRequest,
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp),
                    shape = CircleShape
                ) {
                    Text("Cancel")
                }
                Button(
                    onClick = {
                        val finalLocation = if (selectedLat != null && selectedLng != null) {
                            Location(
                                latitude = selectedLat!!,
                                longitude = selectedLng!!,
                                locationName = locationName.trim().ifBlank { "Selected Location" },
                                isEdited = !resetLocation
                            )
                        } else {
                            null
                        }
                        onSave(
                            name.trim().ifBlank { photo.photoName },
                            visibility,
                            finalLocation,
                            takenAt,
                            resetLocation,
                            resetDate
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp),
                    shape = CircleShape
                ) {
                    Text("Save Changes", fontWeight = FontWeight.SemiBold)
                }
            }

            Spacer(modifier = Modifier.height(20.dp))
        }
    }

    if (showDatePicker) {
        val datePickerState = rememberDatePickerState()
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            val formatter = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                                timeZone = TimeZone.getTimeZone("UTC")
                            }
                            takenAt = formatter.format(Date(millis))
                            resetDate = false
                        }
                        showDatePicker = false
                    }
                ) {
                    Text("OK")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text("Cancel")
                }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }
}

@Composable
fun EditedBadge() {
    Box(
        modifier = Modifier
            .background(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(6.dp)
            )
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = "Edited",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSecondaryContainer
        )
    }
}
