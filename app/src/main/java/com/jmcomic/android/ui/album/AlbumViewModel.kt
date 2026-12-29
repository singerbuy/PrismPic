package com.jmcomic.android.ui.album

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jmcomic.android.JmApp
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.data.model.Post
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AlbumUiState(
    val post: Post? = null,
    val items: List<MediaItem> = emptyList(),
    val loading: Boolean = false,
    val completing: Boolean = false,
    val error: String? = null,
    val complete: Boolean = true,
    val currentIndex: Int = 0,
    val progressLabel: String = "",
)

/** Layer-2 state: progressive album resolution + the selected item index. */
class AlbumViewModel(application: Application) : AndroidViewModel(application) {

    private val container = (application as JmApp).container
    private val repository = container.repository

    private val _state = MutableStateFlow(AlbumUiState())
    val state: StateFlow<AlbumUiState> = _state.asStateFlow()

    private var loadJob: Job? = null

    fun open(post: Post) {
        val existing = _state.value.post
        if (existing?.key == post.key && _state.value.items.isNotEmpty()) {
            return
        }
        _state.update { it.copy(post = post, currentIndex = 0) }
        load(post)
    }

    /** Used for non-album posts: skip layer 2 and open the viewer directly. */
    fun openSingle(post: Post, items: List<MediaItem>, index: Int = 0) {
        loadJob?.cancel()
        _state.value = AlbumUiState(
            post = post,
            items = items,
            loading = false,
            completing = false,
            complete = true,
            error = null,
            currentIndex = index.coerceIn(0, (items.size - 1).coerceAtLeast(0)),
            progressLabel = "",
        )
    }

    fun reload() {
        val post = _state.value.post ?: return
        load(post)
    }

    private fun load(post: Post) {
        loadJob?.cancel()
        _state.update {
            it.copy(
                items = emptyList(),
                loading = true,
                completing = false,
                error = null,
                complete = false,
                progressLabel = "正在解析图集…",
            )
        }
        loadJob = viewModelScope.launch {
            try {
                repository.albumFlow(post).collect { content ->
                    val items = content.items
                    _state.update { state ->
                        state.copy(
                            items = items,
                            loading = false,
                            completing = !content.complete,
                            complete = content.complete,
                            error = null,
                            progressLabel = if (content.complete) {
                                "图集已全部加载 · ${items.size} 项"
                            } else {
                                "已解析 ${items.size} 项…"
                            },
                            currentIndex = state.currentIndex.coerceIn(
                                0,
                                (items.size - 1).coerceAtLeast(0),
                            ),
                        )
                    }
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.update {
                    it.copy(
                        loading = false,
                        completing = false,
                        complete = true,
                        error = error.message ?: "图集解析失败",
                    )
                }
            }
        }
    }

    fun setCurrent(index: Int) {
        val max = (_state.value.items.size - 1).coerceAtLeast(0)
        _state.update { it.copy(currentIndex = index.coerceIn(0, max)) }
    }

    fun currentItem(): MediaItem? = _state.value.items.getOrNull(_state.value.currentIndex)
}
