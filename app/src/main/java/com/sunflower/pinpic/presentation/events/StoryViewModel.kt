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

data class StoryUiState(
    val collection: PhotoCollection? = null,
    val allPhotos: List<Photo> = emptyList(),
    val isLoading: Boolean = true,
    val notFound: Boolean = false
)

@HiltViewModel
class StoryViewModel @Inject constructor(
    private val collectionRepository: LocalCollectionRepository,
    private val photoRepository: PhotoRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(StoryUiState())
    val uiState: StateFlow<StoryUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            photoRepository.getAllPhotosFlow().collect { result ->
                if (result is Result.Success) {
                    _uiState.update { it.copy(allPhotos = result.data) }
                }
            }
        }
    }

    fun loadCollection(collectionId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, notFound = false) }
            val collection = collectionRepository.getCollectionById(collectionId)
            _uiState.update {
                it.copy(
                    collection = collection,
                    isLoading = false,
                    notFound = collection == null
                )
            }
        }
    }

    fun addPhotos(collectionId: String, photosToAdd: List<Photo>) {
        viewModelScope.launch {
            collectionRepository.addPhotosToCollection(collectionId, photosToAdd)
            val updated = collectionRepository.getCollectionById(collectionId)
            _uiState.update { it.copy(collection = updated, notFound = updated == null) }
        }
    }

    fun removePhoto(collectionId: String, localPhotoId: Int) {
        viewModelScope.launch {
            collectionRepository.removePhotoFromCollection(collectionId, localPhotoId)
            val updated = collectionRepository.getCollectionById(collectionId)
            _uiState.update { it.copy(collection = updated, notFound = updated == null) }
        }
    }

    fun updateDetails(
        collectionId: String,
        type: CollectionType,
        title: String,
        description: String?,
        coverPhotoId: Int?
    ) {
        viewModelScope.launch {
            collectionRepository.updateCollectionDetails(collectionId, type, title, description, coverPhotoId)
            val updated = collectionRepository.getCollectionById(collectionId)
            _uiState.update { it.copy(collection = updated, notFound = updated == null) }
        }
    }

    fun deleteCollection(collectionId: String, onDeleted: () -> Unit) {
        viewModelScope.launch {
            collectionRepository.deleteCollection(collectionId)
            onDeleted()
        }
    }
}
