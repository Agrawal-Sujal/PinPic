package com.sunflower.pinpic.presentation.map


import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MyLocation

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberStandardBottomSheetState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.LatLngBounds
import com.google.android.gms.maps.model.MapStyleOptions
import com.google.maps.android.compose.CameraMoveStartedReason
import com.google.maps.android.compose.CameraPositionState
import com.google.maps.android.compose.GoogleMap
import com.google.maps.android.compose.MapProperties
import com.google.maps.android.compose.MapUiSettings
import com.google.maps.android.compose.Marker
import com.google.maps.android.compose.rememberCameraPositionState
import com.google.maps.android.compose.rememberMarkerState
import com.sunflower.pinpic.MainActivity
import com.sunflower.pinpic.R
import com.sunflower.pinpic.domain.map.BBox
import com.sunflower.pinpic.domain.map.ClusterNode
import com.sunflower.pinpic.domain.model.Photo
import com.sunflower.pinpic.presentation.gallery.GalleryContent
import com.sunflower.pinpic.presentation.gallery.GalleryUiState
import com.sunflower.pinpic.data.remote.dto.LocationSuggestionDto
import com.sunflower.pinpic.presentation.map.components.AddPhotoBottomSheetContent
import com.sunflower.pinpic.presentation.map.components.ClusterRadiusControl
import com.sunflower.pinpic.presentation.map.components.LocationSearchBar
import com.sunflower.pinpic.presentation.map.components.MapZoomControls
import com.sunflower.pinpic.presentation.map.components.MarkerIconFactory
import com.sunflower.pinpic.presentation.map.components.PhotoMapMarker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds

private const val MARKER_CHUNK_SIZE = 10
private const val MARKER_CHUNK_DELAY_MS = 32L
private val MAP_CONTROL_BUTTON_SIZE = 46.dp
private val MAP_CONTROL_SPACING = 12.dp

enum class AddPhotoMode {
    NONE,
    SELECT_LOCATION,
    LOCATION_SELECTED,
    PHOTOS_SELECTED
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapScreen(
    viewModel: MapViewModel = hiltViewModel(),
    onBackClick: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()
    val context = LocalContext.current

    if (uiState.isLoading) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        }
        return
    }

    if (uiState.errorMessage != null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = uiState.errorMessage ?: "Unknown Error",
                color = MaterialTheme.colorScheme.error
            )
        }
        return
    }

    val density = LocalDensity.current.density
    val iconFactory = remember(density) { MarkerIconFactory(density) }

    LaunchedEffect(iconFactory) {
        withContext(Dispatchers.Default) { iconFactory.warmUp() }
    }

    var renderedNodes by remember { mutableStateOf<List<ClusterNode>>(emptyList()) }

    val coroutineScope = rememberCoroutineScope()
    var showGallerySheet by remember { mutableStateOf(false) }
    var bottomSheetPhotos by remember { mutableStateOf<List<Photo>>(emptyList()) }
    var expandedDates by remember { mutableStateOf(emptySet<String>()) }
    var expandedLocations by remember { mutableStateOf(emptySet<String>()) }
    var isClusterClick by remember { mutableStateOf(false) }
    var selectedClusterPhotos by remember { mutableStateOf<List<Photo>?>(null) }
    var searchedLocation by remember { mutableStateOf<LocationSuggestionDto?>(null) }
    var selectedCluster by remember {
        mutableStateOf<com.sunflower.pinpic.domain.model.Cluster?>(
            null
        )
    }
    var sheetHeightDp by remember { mutableStateOf(0.dp) }

    val bottomSheetScaffoldState = rememberBottomSheetScaffoldState(
        bottomSheetState = rememberStandardBottomSheetState(
            initialValue = SheetValue.Hidden,
            skipHiddenState = false
        )
    )

    val bottomSheetUiState = remember(bottomSheetPhotos, expandedDates, expandedLocations) {
        val byDate = bottomSheetPhotos.groupBy { it.takenAt }
        val byLoc = bottomSheetPhotos.groupBy { it.location?.locationName ?: "Unknown Location" }
        GalleryUiState(
            photosGroupedByDate = byDate,
            photosGroupedByLocation = byLoc,
            expandedDates = expandedDates,
            expandedLocations = expandedLocations,
            isLoading = false
        )
    }

    var selectedAddPhotoLocation by remember { mutableStateOf<LatLng?>(null) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    var dateText by remember { mutableStateOf("") }
    var timeText by remember { mutableStateOf("") }
    var pendingUris by remember { mutableStateOf<List<android.net.Uri>>(emptyList()) }
    var addPhotoMode by remember { mutableStateOf(AddPhotoMode.NONE) }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris ->
        if (uris.isNotEmpty()) {
            val isFirstSelection = pendingUris.isEmpty()
            pendingUris = (pendingUris + uris).distinct()

            if (isFirstSelection) {
                val calendar = Calendar.getInstance()
                dateText = SimpleDateFormat("dd/MM/yyyy", Locale.US).format(calendar.time)
                timeText = SimpleDateFormat("hh:mm a", Locale.US).format(calendar.time)
            }

            addPhotoMode = AddPhotoMode.PHOTOS_SELECTED
        }
    }

    LaunchedEffect(uiState.visibleNodes) {
        val newById = uiState.visibleNodes.associateBy { it.id }
        // Keep unchanged nodes, replace any node whose content changed
        renderedNodes = renderedNodes.mapNotNull { existing ->
            val updated = newById[existing.id] ?: return@mapNotNull null
            if (existing.lat == updated.lat &&
                existing.lon == updated.lon &&
                existing.count == updated.count &&
                existing.thumbnailUrl == updated.thumbnailUrl &&
                existing.pointId == updated.pointId
            ) existing else updated
        }

        val alreadyRenderedIds = renderedNodes.map { it.id }.toSet()
        val toAdd = uiState.visibleNodes.filter { it.id !in alreadyRenderedIds }

        toAdd.chunked(MARKER_CHUNK_SIZE).forEach { chunk ->
            renderedNodes = renderedNodes + chunk
            delay(MARKER_CHUNK_DELAY_MS.milliseconds)
        }
    }

//    val themeMode by viewModel.themeModeFlow.collectAsState(initial = "LIGHT")
//    val isDarkTheme = when (themeMode) {
//        "DARK" -> true
//        "SYSTEM" -> isSystemInDarkTheme()
//        else -> false
//    }
    val isDarkTheme = MainActivity.darkTheme

    val mapJson = if (isDarkTheme) {
        R.raw.dark
    } else {
        R.raw.light
    }

    val cameraPositionState = rememberCameraPositionState {
        position = CameraPosition.fromLatLngZoom(LatLng(20.0, 0.0), 2f)
    }

    val moveToCurrentLocation: () -> Unit = {
        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val location = try {
            locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
        } catch (_: SecurityException) {
            null
        }

        location?.let { loc ->
            coroutineScope.launch {
                cameraPositionState.animate(
                    CameraUpdateFactory.newLatLngZoom(
                        LatLng(
                            loc.latitude,
                            loc.longitude
                        ), 15f
                    )
                )
            }
        }
    }

    var hasLocationPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    ) == PackageManager.PERMISSION_GRANTED
        )
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        hasLocationPermission = isGranted
        if (isGranted) {
            moveToCurrentLocation()
        }
    }

    LaunchedEffect(Unit) {
        if (hasLocationPermission) {
            moveToCurrentLocation()
        } else {
            locationPermissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    LaunchedEffect(cameraPositionState.isMoving) {
        if (cameraPositionState.isMoving && cameraPositionState.cameraMoveStartedReason == CameraMoveStartedReason.GESTURE) {
            if (addPhotoMode == AddPhotoMode.NONE) {
                isClusterClick = false
                selectedAddPhotoLocation = null
                selectedClusterPhotos = null
                selectedCluster = null
            }
        }
    }

    val mapProperties = remember(hasLocationPermission, mapJson) {
        MapProperties(
            mapStyleOptions = MapStyleOptions.loadRawResourceStyle(context, mapJson),
            isMyLocationEnabled = hasLocationPermission
        )
    }

    LaunchedEffect(cameraPositionState) {
        snapshotFlow { cameraPositionState.position }
            .collect {
                reportCamera(cameraPositionState, viewModel)
            }
    }

    val mapUiSettings = remember {
        MapUiSettings(
            zoomControlsEnabled = false,
            mapToolbarEnabled = false,
            myLocationButtonEnabled = false
        )
    }

    LaunchedEffect(showGallerySheet, addPhotoMode) {
        if (showGallerySheet || addPhotoMode != AddPhotoMode.NONE) {
            coroutineScope.launch { bottomSheetScaffoldState.bottomSheetState.expand() }
        } else {
            coroutineScope.launch { bottomSheetScaffoldState.bottomSheetState.hide() }
        }
    }

    BottomSheetScaffold(
        scaffoldState = bottomSheetScaffoldState,
        sheetPeekHeight = 0.dp,
        sheetSwipeEnabled = showGallerySheet, // Only allow swipe to dismiss for gallery
        sheetContainerColor = MaterialTheme.colorScheme.background,
        sheetDragHandle = { BottomSheetDefaults.DragHandle() },
        sheetContent = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .onGloballyPositioned { coordinates ->
                        sheetHeightDp = (coordinates.size.height / density).dp
                    }
            ) {
                if (showGallerySheet) {
                    GalleryContent(
                        uiState = bottomSheetUiState,
                        onToggleDate = { date ->
                            expandedDates =
                                if (expandedDates.contains(date)) expandedDates - date else expandedDates + date
                        },
                        onToggleLocation = { loc ->
                            expandedLocations =
                                if (expandedLocations.contains(loc)) expandedLocations - loc else expandedLocations + loc
                        },
                        onDeletePhotos = { photos ->
                            val deletedIds = photos.map { it.localPhotoId }.toSet()
                            viewModel.deletePhotos(photos)
                            bottomSheetPhotos = bottomSheetPhotos.filter { it.localPhotoId !in deletedIds }
                            if (bottomSheetPhotos.isEmpty()) {
                                showGallerySheet = false
                            }
                        },
                        allPhotos = bottomSheetPhotos,
                        allowSelection = false
                    )
                } else if (addPhotoMode != AddPhotoMode.NONE) {
                    AddPhotoBottomSheetContent(
                        addPhotoMode = addPhotoMode,
                        pendingUris = pendingUris,
                        onSelectPhotosClick = {
                            photoPickerLauncher.launch(
                                PickVisualMediaRequest(
                                    ActivityResultContracts.PickVisualMedia.ImageOnly
                                )
                            )
                        },
                        dateText = dateText,
                        onDateTextChange = { dateText = it },
                        timeText = timeText,
                        onTimeTextChange = { timeText = it },
                        onDatePickerClick = { showDatePicker = true },
                        onTimePickerClick = { showTimePicker = true },
                        onNextClick = {
                            if (selectedAddPhotoLocation != null) {
                                val finalDateStr = try {
                                    if (dateText.isNotBlank()) {
                                        val parsedDate = SimpleDateFormat(
                                            "dd/MM/yyyy",
                                            Locale.US
                                        ).parse(dateText)
                                        if (parsedDate != null) {
                                            SimpleDateFormat("yyyy-MM-dd", Locale.US).format(
                                                parsedDate
                                            )
                                        } else {
                                            dateText
                                        }
                                    } else null
                                } catch (_: Exception) {
                                    dateText.ifBlank { null }
                                }

                                viewModel.importPhotos(
                                    context,
                                    pendingUris,
                                    selectedAddPhotoLocation!!,
                                    finalDateStr,
                                    timeText.ifBlank { null }
                                )
                            }
                            addPhotoMode = AddPhotoMode.NONE
                            selectedAddPhotoLocation = null
                            pendingUris = emptyList()
                            dateText = ""
                            timeText = ""
                        }
                    )
                } else {
                    Spacer(modifier = Modifier.height(1.dp))
                }
            }
        }
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            GoogleMap(
                modifier = Modifier.fillMaxSize(),
                cameraPositionState = cameraPositionState,
                properties = mapProperties,
                uiSettings = mapUiSettings,
                onMapLoaded = { reportCamera(cameraPositionState, viewModel) },
                onMapClick = { latLng ->
                    if (addPhotoMode == AddPhotoMode.SELECT_LOCATION || addPhotoMode == AddPhotoMode.LOCATION_SELECTED) {
                        coroutineScope.launch {
                            selectedAddPhotoLocation = latLng
                            addPhotoMode = AddPhotoMode.LOCATION_SELECTED
                        }
                    } else if (addPhotoMode == AddPhotoMode.NONE) {
                        isClusterClick = false
                        selectedAddPhotoLocation = null
                        selectedClusterPhotos = null
                        selectedCluster = null
                    }
                }
            ) {
                renderedNodes.forEach { node ->
                    key(node.id, node.lat, node.lon) {
                        if (node.isCluster) {
                            Marker(
                                state = rememberMarkerState(position = LatLng(node.lat, node.lon)),
                                icon = iconFactory.cluster(node.count),
                                anchor = Offset(0.5f, 0.5f),
                                flat = true,
                                onClick = {
                                    coroutineScope.launch {
                                        val children = viewModel.getChildrenForNode(node.id)
                                        val currentZoom = cameraPositionState.position.zoom
                                        val maxZoom = 20f
                                        val targetZoom = (node.zoom + 1).toFloat().coerceAtMost(maxZoom)
                                        val hasDistinctCoords = children.any { child ->
                                            child.lat != children.first().lat || child.lon != children.first().lon
                                        }

                                        if (children.isNotEmpty() && currentZoom < maxZoom && hasDistinctCoords) {
                                            selectedClusterPhotos = null
                                            selectedCluster = null
                                            isClusterClick = false

                                            val boundsBuilder = LatLngBounds.builder()
                                            children.forEach { child ->
                                                boundsBuilder.include(LatLng(child.lat, child.lon))
                                            }
                                            val bounds = boundsBuilder.build()
                                            val center = LatLng(node.lat, node.lon)

                                            cameraPositionState.animate(
                                                update = CameraUpdateFactory.newLatLngBounds(bounds, 120),
                                                durationMs = 450
                                            )
                                            // Ensure camera reaches at least node.zoom + 1 so the merged cluster actually splits
                                            if (cameraPositionState.position.zoom < targetZoom) {
                                                cameraPositionState.animate(
                                                    update = CameraUpdateFactory.newLatLngZoom(center, targetZoom),
                                                    durationMs = 250
                                                )
                                            }
                                        } else {
                                            // Fallback: co-located children at max zoom — show photos instead of a no-op
                                            val photos = viewModel.getPhotosForNode(node.id)
                                            if (photos.isNotEmpty()) {
                                                selectedClusterPhotos = photos
                                                // Never fabricate Cluster(localClusterId = node.id.toInt()) for merged nodes
                                                selectedCluster = null
                                                isClusterClick = true
                                            }
                                        }
                                    }
                                    true
                                }
                            )
                        } else {
                            PhotoMapMarker(
                                node = node,
                                viewModel = viewModel,
                                onClick = {
                                    coroutineScope.launch {
                                        val (photos, cluster) = viewModel.getPhotosAndClusterForNode(node.id)
                                        if (photos.isNotEmpty()) {
                                            showGallerySheet = false
                                            addPhotoMode = AddPhotoMode.NONE
                                            selectedClusterPhotos = photos
                                            selectedCluster = cluster
                                            isClusterClick = false
                                        }
                                    }
                                },
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }
                    }
                }

                selectedAddPhotoLocation?.let { latLng ->
                    val markerState = rememberMarkerState(position = latLng)
                    markerState.position = latLng
                    Marker(
                        state = markerState,
                        icon = BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_RED)
                    )
                }

                searchedLocation?.let { suggestion ->
                    val lat = suggestion.latitude
                    val lng = suggestion.longitude
                    if (lat != null && lng != null) {
                        val searchedLatLng = LatLng(lat, lng)
                        val searchedMarkerState = rememberMarkerState(position = searchedLatLng)
                        searchedMarkerState.position = searchedLatLng
                        Marker(
                            state = searchedMarkerState,
                            title = suggestion.name.ifBlank { suggestion.displayName ?: "Selected Location" },
                            snippet = suggestion.displayName,
                            icon = BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_AZURE)
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .systemBarsPadding()
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .padding(top = 16.dp, start = 16.dp, end = 16.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.Top,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Surface(
                        modifier = Modifier.size(MAP_CONTROL_BUTTON_SIZE),
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surface,
                        shadowElevation = 4.dp
                    ) {
                        IconButton(onClick = {
                            if (addPhotoMode != AddPhotoMode.NONE) {
                                addPhotoMode = AddPhotoMode.NONE
                                selectedAddPhotoLocation = null
                                pendingUris = emptyList()
                            } else {
                                onBackClick()
                            }
                        }) {
                            Icon(
                                imageVector = if (addPhotoMode != AddPhotoMode.NONE) Icons.Filled.Close else Icons.Filled.ArrowBack,
                                contentDescription = if (addPhotoMode != AddPhotoMode.NONE) "Cancel" else "Back",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    if (addPhotoMode == AddPhotoMode.NONE) {
                        Spacer(modifier = Modifier.width(10.dp))
                        LocationSearchBar(
                            onSearch = { query -> viewModel.searchLocations(query) },
                            onSelectLocation = { suggestion ->
                                searchedLocation = suggestion
                                val lat = suggestion.latitude
                                val lng = suggestion.longitude
                                if (lat != null && lng != null) {
                                    coroutineScope.launch {
                                        cameraPositionState.animate(
                                            update = CameraUpdateFactory.newLatLngZoom(
                                                LatLng(lat, lng),
                                                13f
                                            ),
                                            durationMs = 700
                                        )
                                    }
                                }
                            },
                            onClear = { searchedLocation = null },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                if (addPhotoMode == AddPhotoMode.NONE) {
                    Spacer(modifier = Modifier.height(10.dp))
                    ClusterRadiusControl(
                        radius = uiState.clusterRadius,
                        onRadiusChange = { viewModel.setClusterRadius(it) },
                        modifier = Modifier.align(Alignment.End)
                    )
                }
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp),
                horizontalAlignment = Alignment.End
            ) {
                AnimatedVisibility(visible = addPhotoMode != AddPhotoMode.PHOTOS_SELECTED) {
                    Column(horizontalAlignment = Alignment.End) {
                        MapZoomControls(
                            onZoomIn = {
                                coroutineScope.launch {
                                    cameraPositionState.animate(
                                        update = CameraUpdateFactory.zoomIn(),
                                        durationMs = 250
                                    )
                                }
                            },
                            onZoomOut = {
                                coroutineScope.launch {
                                    cameraPositionState.animate(
                                        update = CameraUpdateFactory.zoomOut(),
                                        durationMs = 250
                                    )
                                }
                            },
                            canZoomIn = cameraPositionState.position.zoom < 21f,
                            canZoomOut = cameraPositionState.position.zoom > 2f,
                            buttonSize = MAP_CONTROL_BUTTON_SIZE
                        )
                        Spacer(modifier = Modifier.height(MAP_CONTROL_SPACING))
                    }
                }

                AnimatedVisibility(visible = addPhotoMode == AddPhotoMode.NONE) {
                    Column(horizontalAlignment = Alignment.End) {
                        FloatingActionButton(
                            onClick = {
                                showGallerySheet = false
                                selectedClusterPhotos = null
                                selectedCluster = null
                                addPhotoMode = AddPhotoMode.SELECT_LOCATION
                            },
                            modifier = Modifier.size(MAP_CONTROL_BUTTON_SIZE),
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            elevation = FloatingActionButtonDefaults.elevation(
                                defaultElevation = 4.dp,
                                pressedElevation = 6.dp
                            ),
                            shape = CircleShape
                        ) {
                            Icon(
                                Icons.Filled.Add,
                                contentDescription = "Add Photo"
                            )
                        }
                        Spacer(modifier = Modifier.height(MAP_CONTROL_SPACING))
                    }
                }

                AnimatedVisibility(visible = addPhotoMode != AddPhotoMode.PHOTOS_SELECTED) {
                    FloatingActionButton(
                        onClick = {
                            val hasPerm = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.ACCESS_FINE_LOCATION
                            ) == PackageManager.PERMISSION_GRANTED ||
                                    ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.ACCESS_COARSE_LOCATION
                                    ) == PackageManager.PERMISSION_GRANTED
                            hasLocationPermission = hasPerm

                            if (hasPerm) {
                                moveToCurrentLocation()

                                if (addPhotoMode == AddPhotoMode.SELECT_LOCATION || addPhotoMode == AddPhotoMode.LOCATION_SELECTED) {
                                    val locationManager =
                                        context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
                                    val location = try {
                                        locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                                            ?: locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                                    } catch (_: SecurityException) {
                                        null
                                    }
                                    location?.let { loc ->
                                        coroutineScope.launch {
                                            val latLng = LatLng(loc.latitude, loc.longitude)
                                            selectedAddPhotoLocation = latLng
                                            addPhotoMode = AddPhotoMode.LOCATION_SELECTED
                                        }
                                    }
                                }
                            } else {
                                locationPermissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
                            }
                        },
                        modifier = Modifier.size(MAP_CONTROL_BUTTON_SIZE),
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.primary,
                        elevation = FloatingActionButtonDefaults.elevation(
                            defaultElevation = 4.dp,
                            pressedElevation = 6.dp
                        ),
                        shape = CircleShape
                    ) {
                        Icon(
                            Icons.Filled.MyLocation,
                            contentDescription = "Current Location"
                        )
                    }
                }

                val bottomSpacerHeight by androidx.compose.animation.core.animateDpAsState(
                    targetValue = if (addPhotoMode == AddPhotoMode.SELECT_LOCATION || addPhotoMode == AddPhotoMode.LOCATION_SELECTED) {
                        sheetHeightDp + 52.dp
                    } else {
                        16.dp
                    },
                    label = "fabBottomPadding"
                )
                Spacer(modifier = Modifier.height(bottomSpacerHeight))
            }


        } // End of Box
    } // End of BottomSheetScaffold content

    // Handle back button / swipe down on bottom sheet
    LaunchedEffect(bottomSheetScaffoldState.bottomSheetState.currentValue) {
        if (bottomSheetScaffoldState.bottomSheetState.currentValue == SheetValue.Hidden) {
            showGallerySheet = false
            selectedClusterPhotos = null
            selectedCluster = null
        }
    }

    if (!selectedClusterPhotos.isNullOrEmpty()) {
        val sheetState =
            androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)
        androidx.compose.material3.ModalBottomSheet(
            onDismissRequest = {
                selectedClusterPhotos = null
                selectedCluster = null
                isClusterClick = false
            },
            sheetState = sheetState,
            dragHandle = null,
            containerColor = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.fillMaxSize()
        ) {
            com.sunflower.pinpic.presentation.map.components.SelectedClusterGallerySheet(
                photos = selectedClusterPhotos!!,
                cluster = selectedCluster,
                showThumbnailAndLocation = !isClusterClick,
                onClose = {
                    coroutineScope.launch {
                        sheetState.hide()
                    }.invokeOnCompletion {
                        if (!sheetState.isVisible) {
                            selectedClusterPhotos = null
                            selectedCluster = null
                            isClusterClick = false
                        }
                    }
                },
                onEditCluster = if (!isClusterClick && selectedCluster != null) {
                    { updatedCluster ->
                        viewModel.updateCluster(updatedCluster)
                        selectedCluster = updatedCluster
                    }
                } else null,
                onEditPhoto = { photo, newName, newVisibility, newLocation, newTakenAt, resetLocation, resetDate ->
                    viewModel.editPhotoDetails(
                        photo = photo,
                        newName = newName,
                        newVisibility = newVisibility,
                        newLocation = newLocation,
                        newTakenAt = newTakenAt,
                        resetLocation = resetLocation,
                        resetDate = resetDate,
                        onComplete = { ok ->
                            if (ok) {
                                coroutineScope.launch {
                                    val cid = selectedCluster?.localClusterId
                                    if (cid != null) {
                                        val refreshed = viewModel.getPhotosOfCluster(cid)
                                        if (refreshed.isEmpty()) {
                                            selectedClusterPhotos = null
                                            selectedCluster = null
                                            isClusterClick = false
                                        } else {
                                            selectedClusterPhotos = refreshed
                                            selectedCluster = selectedCluster?.copy(photoCount = refreshed.size)
                                        }
                                    } else {
                                        selectedClusterPhotos = selectedClusterPhotos?.map { existing ->
                                            if (existing.localPhotoId == photo.localPhotoId) {
                                                existing.copy(
                                                    photoName = newName,
                                                    visibility = newVisibility,
                                                    location = newLocation,
                                                    takenAt = newTakenAt
                                                )
                                            } else existing
                                        }
                                    }
                                }
                            }
                        }
                    )
                },
                onUpdateVisibility = { photos, visibility ->
                    val ids = photos.map { it.localPhotoId }.toSet()
                    viewModel.updatePhotosVisibility(photos, visibility)
                    selectedClusterPhotos = selectedClusterPhotos?.map { existing ->
                        if (existing.localPhotoId in ids) existing.copy(visibility = visibility) else existing
                    }
                },
                onSearchLocations = { query -> viewModel.searchLocations(query) },
                onAddNewPhotos = { uris ->
                    val fallbackLoc = selectedCluster?.location
                        ?: selectedClusterPhotos?.firstOrNull()?.location
                        ?: com.sunflower.pinpic.domain.model.Location(
                            latitude = cameraPositionState.position.target.latitude,
                            longitude = cameraPositionState.position.target.longitude,
                            locationName = "Unknown Location"
                        )
                    viewModel.importPhotosIntoCluster(
                        context = context,
                        uris = uris,
                        cluster = selectedCluster,
                        fallbackLocation = fallbackLoc,
                        onComplete = { newClusterId, refreshed ->
                            if (refreshed.isNotEmpty()) {
                                selectedClusterPhotos = refreshed
                                if (selectedCluster != null) {
                                    selectedCluster = selectedCluster?.copy(photoCount = refreshed.size)
                                } else if (newClusterId != null) {
                                    selectedCluster = com.sunflower.pinpic.domain.model.Cluster(
                                        localClusterId = newClusterId,
                                        location = fallbackLoc,
                                        photoCount = refreshed.size,
                                        thumbnail = refreshed.firstOrNull(),
                                        photos = refreshed
                                    )
                                    isClusterClick = false
                                }
                            }
                        }
                    )
                },
                onAddExistingPhotos = { photos ->
                    val fallbackLoc = selectedCluster?.location
                        ?: selectedClusterPhotos?.firstOrNull()?.location
                    viewModel.addExistingPhotosToCluster(
                        photos = photos,
                        cluster = selectedCluster,
                        fallbackLocation = fallbackLoc,
                        onComplete = { newClusterId, refreshed ->
                            if (refreshed.isNotEmpty()) {
                                selectedClusterPhotos = refreshed
                                if (selectedCluster != null) {
                                    selectedCluster = selectedCluster?.copy(photoCount = refreshed.size)
                                } else if (newClusterId != null && fallbackLoc != null) {
                                    selectedCluster = com.sunflower.pinpic.domain.model.Cluster(
                                        localClusterId = newClusterId,
                                        location = fallbackLoc,
                                        photoCount = refreshed.size,
                                        thumbnail = refreshed.firstOrNull(),
                                        photos = refreshed
                                    )
                                    isClusterClick = false
                                }
                            }
                        }
                    )
                },
                onLoadGalleryPhotos = { viewModel.getAllPhotosForPicker() },
                onDeletePhotos = { photos ->
                    val deletedIds = photos.map { it.localPhotoId }.toSet()
                    viewModel.deletePhotos(photos)
                    val remaining = selectedClusterPhotos?.filter { it.localPhotoId !in deletedIds }.orEmpty()
                    if (remaining.isEmpty()) {
                        selectedClusterPhotos = null
                        selectedCluster = null
                        isClusterClick = false
                    } else {
                        selectedClusterPhotos = remaining
                        selectedCluster = selectedCluster?.let { current ->
                            val newThumb = current.thumbnail?.takeIf { it.localPhotoId !in deletedIds }
                                ?: remaining.firstOrNull()
                            current.copy(thumbnail = newThumb, photoCount = remaining.size)
                        }
                    }
                }
            )
        }
    }

    if (showDatePicker) {
        val datePickerState = rememberDatePickerState()
        DatePickerDialog(
            onDismissRequest = {
                showDatePicker = false
            },
            confirmButton = {
                TextButton(onClick = {
                    val millis = datePickerState.selectedDateMillis
                    if (millis != null) {
                        dateText = SimpleDateFormat(
                            "dd/MM/yyyy",
                            Locale.US
                        ).format(Date(millis))
                    }
                    showDatePicker = false
                }) {
                    Text("Done")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showDatePicker = false
                }) {
                    Text("Cancel")
                }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }

    if (showTimePicker) {
        val timePickerState = rememberTimePickerState()
        AlertDialog(
            onDismissRequest = {
                showTimePicker = false
            },
            title = { Text("Select Time") },
            text = {
                TimePicker(state = timePickerState)
            },
            confirmButton = {
                TextButton(onClick = {
                    val calendar = Calendar.getInstance().apply {
                        set(Calendar.HOUR_OF_DAY, timePickerState.hour)
                        set(Calendar.MINUTE, timePickerState.minute)
                        set(Calendar.SECOND, 0)
                    }
                    timeText = SimpleDateFormat("hh:mm a", Locale.US).format(calendar.time)
                    showTimePicker = false
                }) {
                    Text("Done")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showTimePicker = false
                }) {
                    Text("Cancel")
                }
            }
        )
    }
}

fun reportCamera(cameraPositionState: CameraPositionState, viewModel: MapViewModel) {
    val bounds = cameraPositionState.projection?.visibleRegion?.latLngBounds ?: return
    viewModel.onCameraIdle(
        CameraState(
            bbox = BBox(
                minLon = bounds.southwest.longitude,
                minLat = bounds.southwest.latitude,
                maxLon = bounds.northeast.longitude,
                maxLat = bounds.northeast.latitude
            ),
            zoom = cameraPositionState.position.zoom.toInt()
        )
    )
}