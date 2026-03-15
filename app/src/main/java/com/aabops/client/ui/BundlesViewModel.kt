package com.aabops.client.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.aabops.client.data.api.BundleMetadata
import com.aabops.client.data.BundlesRepository
import com.aabops.client.di.AppModule
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class BundlesUiState(
    val bundles: List<BundleMetadata> = emptyList(),
    val isLoading: Boolean = false,
    val error: String? = null
)

class BundlesViewModel(private val repository: BundlesRepository) : ViewModel() {

    private val _uiState = MutableStateFlow(BundlesUiState())
    val uiState: StateFlow<BundlesUiState> = _uiState.asStateFlow()

    init {
        loadBundles()
    }

    fun loadBundles() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            when (val result = repository.listBundles()) {
                is com.aabops.client.data.Result.Success -> _uiState.update {
                    it.copy(bundles = result.data, isLoading = false, error = null)
                }
                is com.aabops.client.data.Result.Error -> _uiState.update {
                    it.copy(isLoading = false, error = result.message)
                }
            }
        }
    }

    fun clearError() {
        _uiState.update { it.copy(error = null) }
    }

    companion object {
        fun factory(context: Context): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return BundlesViewModel(AppModule.repository()) as T
                }
            }
    }
}
