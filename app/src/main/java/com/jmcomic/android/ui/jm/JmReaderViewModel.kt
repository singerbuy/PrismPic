package com.jmcomic.android.ui.jm

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jmcomic.android.JmApp
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.site.adapters.JmChapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class JmReaderState(
    val loading: Boolean = false,
    val items: List<MediaItem> = emptyList(),
    val error: String? = null,
    val chapters: List<JmChapter> = emptyList(),
    val chapterPosition: Int = 0,
    val chapterId: String = "",
    val chapterName: String = "",
    val hasNext: Boolean = false,
)

/** Loads every original page of one JM chapter and can advance to the next. */
class JmReaderViewModel(application: Application) : AndroidViewModel(application) {

    private val adapter = (application as JmApp).container.jmAdapter()
    private val _state = MutableStateFlow(JmReaderState())
    val state: StateFlow<JmReaderState> = _state.asStateFlow()

    private var chapters: List<JmChapter> = emptyList()
    private var cursor: Int = -1
    private var job: Job? = null

    fun load(allChapters: List<JmChapter>, index: Int) {
        chapters = allChapters
        cursor = index.coerceIn(0, (allChapters.size - 1).coerceAtLeast(0))
        if (allChapters.isEmpty()) {
            _state.value = JmReaderState(error = "没有可用的章节")
            return
        }
        loadCurrent()
    }

    fun loadFromAlbum(
        albumId: String,
        chapterId: String,
        chapterIndex: Int,
    ) {
        job?.cancel()
        _state.value = JmReaderState(loading = true)
        job = viewModelScope.launch {
            val jm = adapter
            if (jm == null) {
                _state.value = JmReaderState(error = "JM 适配器不可用")
                return@launch
            }
            val info = runCatching {
                withContext(Dispatchers.IO) { jm.albumInfo(albumId) }
            }.getOrElse { error ->
                _state.value = JmReaderState(error = error.message ?: "加载章节列表失败")
                return@launch
            }
            chapters = info.chapters
            if (chapters.isEmpty()) {
                _state.value = JmReaderState(error = "没有可用的章节")
                return@launch
            }
            cursor = chapters.indexOfFirst { it.id == chapterId }
                .takeIf { it >= 0 }
                ?: (chapterIndex - 1).coerceIn(0, chapters.lastIndex)
            job = null
            loadCurrent()
        }
    }

    fun loadNext() {
        if (_state.value.loading) return
        if (chapters.isEmpty() || cursor >= chapters.lastIndex) return
        cursor += 1
        loadCurrent()
    }

    fun loadPrevious() {
        if (_state.value.loading) return
        if (chapters.isEmpty() || cursor <= 0) return
        cursor -= 1
        loadCurrent()
    }

    fun retry() {
        if (cursor in chapters.indices) loadCurrent()
    }

    private fun loadCurrent() {
        val chapter = chapters.getOrNull(cursor) ?: return
        job?.cancel()
        _state.value = JmReaderState(
            loading = true,
            chapters = chapters,
            chapterPosition = cursor + 1,
            chapterId = chapter.id,
            chapterName = chapter.name,
            hasNext = cursor < chapters.lastIndex,
        )
        job = viewModelScope.launch {
            val jm = adapter
            if (jm == null) {
                _state.value = _state.value.copy(loading = false, error = "JM 适配器不可用")
                return@launch
            }
            runCatching {
                withContext(Dispatchers.IO) { jm.chapterItems(chapter.id, chapter.name) }
            }.onSuccess { items ->
                _state.value = if (items.isEmpty()) {
                    _state.value.copy(loading = false, error = "本章没有可用图片")
                } else {
                    _state.value.copy(loading = false, items = items, error = null)
                }
            }.onFailure { error ->
                _state.value = _state.value.copy(
                    loading = false,
                    error = error.message ?: "加载章节失败",
                )
            }
        }
    }
}
