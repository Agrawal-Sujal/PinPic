package com.sunflower.pinpic.presentation.events

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sunflower.pinpic.data.repository.LocalCollectionRepository
import com.sunflower.pinpic.domain.model.PhotoCollection
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class StoryUiState(
    val collection: PhotoCollection? = null,
    val isLoading: Boolean = true,
    val notFound: Boolean = false
)

@HiltViewModel
class StoryViewModel @Inject constructor(
    private val collectionRepository: LocalCollectionRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(StoryUiState())
    val uiState: StateFlow<StoryUiState> = _uiState.asStateFlow()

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

    fun deleteCollection(collectionId: String, onDeleted: () -> Unit) {
        viewModelScope.launch {
            collectionRepository.deleteCollection(collectionId)
            onDeleted()
        }
    }
}
