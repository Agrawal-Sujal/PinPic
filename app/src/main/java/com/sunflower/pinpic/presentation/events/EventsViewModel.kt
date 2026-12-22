package com.sunflower.pinpic.presentation.events

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sunflower.pinpic.common.Result
import com.sunflower.pinpic.data.local.entity.CollectionType
import com.sunflower.pinpic.data.repository.LocalCollectionRepository
import com.sunflower.pinpic.domain.model.Photo
import com.sunflower.pinpic.domain.model.PhotoCollection
import com.sunflower.pinpic.domain.repository.PhotoRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class EventsUiState(
    val collections: List<PhotoCollection> = emptyList(),
    val allPhotos: List<Photo> = emptyList(),
    val isLoading: Boolean = true
)

@HiltViewModel
class EventsViewModel @Inject constructor(
    private val collectionRepository: LocalCollectionRepository,
    private val photoRepository: PhotoRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(EventsUiState())
    val uiState: StateFlow<EventsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            collectionRepository.getAllCollectionsFlow().collect { list ->
                _uiState.update { it.copy(collections = list, isLoading = false) }
            }
        }
        viewModelScope.launch {
            photoRepository.getAllPhotosFlow().collect { result ->
                if (result is Result.Success) {
                    _uiState.update { it.copy(allPhotos = result.data) }
                }
            }
        }
    }

    fun createCollection(
        type: CollectionType,
        title: String,
        description: String?,
        selectedPhotos: List<Photo>,
        onCreated: (String) -> Unit
    ) {
        viewModelScope.launch {
            val id = collectionRepository.createCollection(type, title, description, selectedPhotos)
            onCreated(id)
        }
    }
}
