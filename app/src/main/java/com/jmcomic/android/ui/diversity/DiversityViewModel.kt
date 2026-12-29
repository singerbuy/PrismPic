package com.jmcomic.android.ui.diversity

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jmcomic.android.JmApp
import com.jmcomic.android.core.ChallengeException
import com.jmcomic.android.core.VerificationBus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.random.Random

/** State holder for the Gynodiversity diversity module, restored from Settings. */
class DiversityViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as JmApp).container
    private val settings = container.settings
    private val client = DiversityClient(container.http)

    private val _state = MutableStateFlow(readSettings())
    val state: StateFlow<DiversityUiState> = _state.asStateFlow()

    private var token = 0

    init {
        viewModelScope.launch {
            VerificationBus.verified.collect { siteId ->
                if (siteId == DiversityConst.SITE_ID) {
                    loadPage(_state.value.page, clear = _state.value.posts.isEmpty())
                }
            }
        }
        loadPage(1, clear = true)
    }

    private fun readSettings(): DiversityUiState {
        val view = settings.diversityView.uppercase()
            .takeIf { it in DiversityConst.VIEW_CODES } ?: "VA"
        val requires = settings.diversityRequires.split(',').map { it.trim().uppercase() }
            .filter { it in DiversityConst.VIEW_CODES && it != view }.toSet()
        val sort = settings.diversitySort.takeIf { it in DiversityConst.SORTS } ?: "newest"
        val size = settings.diversitySize.takeIf { it in DiversityConst.SIZES } ?: 24
        val thumb = settings.diversityThumb.takeIf { it in DiversityConst.THUMBS } ?: "medium"
        val seed = if (sort == "random") newSeed() else 0L
        return DiversityUiState(
            view = view, requires = requires, sort = sort, size = size,
            thumb = thumb, seed = seed,
        )
    }

    private fun save(state: DiversityUiState) {
        settings.diversityView = state.view
        settings.diversityRequires = state.requires
            .sortedBy { DiversityConst.VIEW_CODES.indexOf(it) }.joinToString(",")
        settings.diversitySort = state.sort
        settings.diversitySize = state.size
        settings.diversityThumb = state.thumb
    }

    private fun newSeed(): Long = Random.nextLong(1L, 0xFFFFFFFFL)

    fun setView(code: String) {
        if (code !in DiversityConst.VIEW_CODES || code == _state.value.view) return
        val next = _state.value.copy(view = code, requires = _state.value.requires - code, page = 1)
        _state.value = next
        save(next)
        loadPage(1, clear = true)
    }

    fun toggleRequire(code: String) {
        val current = _state.value
        if (code == current.view || code !in DiversityConst.VIEW_CODES) return
        val requires = if (code in current.requires) current.requires - code else current.requires + code
        val next = current.copy(requires = requires, page = 1)
        _state.value = next
        save(next)
        loadPage(1, clear = true)
    }

    fun setSort(sort: String) {
        if (sort !in DiversityConst.SORTS || sort == _state.value.sort) return
        val next = _state.value.copy(
            sort = sort,
            seed = if (sort == "random") newSeed() else 0L,
            page = 1,
        )
        _state.value = next
        save(next)
        loadPage(1, clear = true)
    }

    fun setSize(size: Int) {
        if (size !in DiversityConst.SIZES || size == _state.value.size) return
        val next = _state.value.copy(size = size, page = 1)
        _state.value = next
        save(next)
        loadPage(1, clear = true)
    }

    fun setThumb(thumb: String) {
        if (thumb !in DiversityConst.THUMBS || thumb == _state.value.thumb) return
        val next = _state.value.copy(thumb = thumb)
        _state.value = next
        save(next)
    }

    fun shuffle() {
        if (_state.value.sort != "random") return
        _state.value = _state.value.copy(seed = newSeed(), page = 1)
        loadPage(1, clear = true)
    }

    fun goToPage(page: Int) {
        val state = _state.value
        if (state.loading) return
        val target = page.coerceIn(1, state.pageCount)
        if (target == state.page && state.posts.isNotEmpty()) return
        loadPage(target, clear = true)
    }

    fun previousPage() = goToPage(_state.value.page - 1)
    fun nextPage() = goToPage(_state.value.page + 1)

    fun reload() = loadPage(_state.value.page, clear = _state.value.posts.isEmpty())

    fun onVerified() = loadPage(_state.value.page, clear = _state.value.posts.isEmpty())

    private fun loadPage(page: Int, clear: Boolean) {
        val current = ++token
        val snapshot = _state.value
        _state.update {
            it.copy(
                page = page,
                loading = true,
                error = "",
                challengeUrl = "",
                posts = if (clear) emptyList() else it.posts,
            )
        }
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    client.fetch(
                        view = snapshot.view,
                        sort = snapshot.sort,
                        size = snapshot.size,
                        page = page,
                        seed = snapshot.seed,
                        requires = snapshot.requires,
                    )
                }
                if (current != token) return@launch
                _state.update {
                    it.copy(
                        posts = result.posts,
                        page = result.page,
                        total = result.total,
                        contributors = result.contributors,
                        loading = false,
                        error = "",
                        challengeUrl = "",
                    )
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (challenge: ChallengeException) {
                if (current != token) return@launch
                _state.update {
                    it.copy(
                        loading = false,
                        posts = emptyList(),
                        error = "需要站点验证：请打开 Gynodiversity 页面通过人机验证后重试。",
                        challengeUrl = challenge.challengedUrl.ifBlank { DiversityConst.GALLERY_URL },
                    )
                }
            } catch (error: Exception) {
                if (current != token) return@launch
                _state.update {
                    it.copy(
                        loading = false,
                        posts = if (clear) emptyList() else it.posts,
                        error = error.message?.takeIf { m -> m.isNotBlank() } ?: "多样性加载失败，请稍后重试",
                    )
                }
            }
        }
    }
}
