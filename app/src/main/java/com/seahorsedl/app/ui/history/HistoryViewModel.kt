package com.seahorsedl.app.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.seahorsedl.app.data.db.HistoryEntity
import com.seahorsedl.app.data.model.MediaKind
import com.seahorsedl.app.data.repository.HistoryRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class HistoryFilter(val label: String) {
    ALL("All"),
    VIDEO("Video"),
    AUDIO("Audio")
}

data class HistoryUiState(
    val loading: Boolean = true,
    val allItems: List<HistoryEntity> = emptyList(),
    val query: String = "",
    val filter: HistoryFilter = HistoryFilter.ALL,
    val selection: Set<String> = emptySet(),
    val message: String? = null
) {
    val items: List<HistoryEntity>
        get() = allItems.filter { item ->
            val matchesFilter = when (filter) {
                HistoryFilter.ALL -> true
                HistoryFilter.VIDEO -> item.mediaKind == MediaKind.VIDEO
                HistoryFilter.AUDIO -> item.mediaKind == MediaKind.AUDIO
            }
            val matchesQuery = query.isBlank() ||
                item.title.contains(query, ignoreCase = true) ||
                item.channel?.contains(query, ignoreCase = true) == true
            matchesFilter && matchesQuery
        }

    val isSelectionMode: Boolean get() = selection.isNotEmpty()
}

@HiltViewModel
class HistoryViewModel @Inject constructor(
    private val repository: HistoryRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(HistoryUiState())
    val uiState: StateFlow<HistoryUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            repository.history.collect { items ->
                _uiState.update { state ->
                    state.copy(loading = false, allItems = items)
                }
            }
        }
    }

    fun setQuery(query: String) {
        _uiState.update { it.copy(query = query) }
    }

    fun setFilter(filter: HistoryFilter) {
        _uiState.update { it.copy(filter = filter) }
    }

    fun toggleSelection(id: String) {
        _uiState.update { state ->
            val selection = if (id in state.selection) {
                state.selection - id
            } else {
                state.selection + id
            }
            state.copy(selection = selection)
        }
    }

    fun clearSelection() {
        _uiState.update { it.copy(selection = emptySet()) }
    }

    fun deleteSelected() {
        val ids = _uiState.value.selection.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            repository.delete(ids)
            _uiState.update {
                it.copy(selection = emptySet(), message = "Removed from history")
            }
        }
    }

    fun selectedItems(): List<HistoryEntity> {
        val state = _uiState.value
        return state.allItems.filter { it.id in state.selection }
    }

    fun showMessage(message: String) {
        _uiState.update { it.copy(message = message) }
    }

    fun consumeMessage() {
        _uiState.update { it.copy(message = null) }
    }
}
