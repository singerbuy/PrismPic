package com.jmcomic.android.ui.jm

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jmcomic.android.JmApp
import com.jmcomic.android.site.adapters.JmAlbumInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class JmDetailState(
    val loading: Boolean = false,
    val info: JmAlbumInfo? = null,
    val error: String? = null,
)

/** Loads the JM album + chapter list for the dedicated detail screen. */
class JmDetailViewModel(application: Application) : AndroidViewModel(application) {

    private val adapter = (application as JmApp).container.jmAdapter()
    private val _state = MutableStateFlow(JmDetailState())
    val state: StateFlow<JmDetailState> = _state.asStateFlow()

    private var loadedId: String = ""

    fun load(albumId: String, force: Boolean = false) {
        if (!force && loadedId == albumId && _state.value.info != null) return
        loadedId = albumId
        _state.value = JmDetailState(loading = true)
        viewModelScope.launch {
            val jm = adapter
            if (jm == null) {
                _state.value = JmDetailState(error = "JM 适配器不可用")
                return@launch
            }
            runCatching { withContext(Dispatchers.IO) { jm.albumInfo(albumId) } }
                .onSuccess { info -> _state.value = JmDetailState(info = info) }
                .onFailure { error ->
                    _state.value = JmDetailState(error = error.message ?: "加载详情失败")
                }
        }
    }
}
