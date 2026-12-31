package com.jmcomic.android.ui.home

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jmcomic.android.JmApp
import com.jmcomic.android.core.VerificationBus
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.data.model.SearchQuery
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class HomeUiState(
    val siteId: String = "yande",
    val posts: List<Post> = emptyList(),
    val total: Int = 0,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val hasMore: Boolean = true,
    val error: String? = null,
    val challengeUrl: String? = null,
    val capabilityBlocked: Boolean = false,
    val suggestProxy: Boolean = false,
    val mode: String = "latest",
    val query: String = "",
    val rating: String = "safe",
    val period: String = "week",
    val jmCategorySlug: String = "",
    val jmCategoryName: String = "",
    val jmTag: String = "",
) {
    val countLabel: String
        get() {
            if (loading && posts.isEmpty()) return "正在加载…"
            if (posts.isEmpty()) return ""
            val loaded = "已加载 ${posts.size}"
            return if (total > 0) "共 $total · $loaded" else loaded
        }
}

/** Layer-1 state machine: batches of <=40 cards, stale-result tokens, one load at a time. */
class HomeViewModel(application: Application) : AndroidViewModel(application) {

    private val container = (application as JmApp).container
    private val repository = container.repository
    private val settings = container.settings

    private val _state = MutableStateFlow(
        HomeUiState(
            siteId = container.registry.defaultSite(),
            mode = settings.mode,
            query = settings.query,
            rating = if (settings.safeMode) "safe" else "all",
            period = settings.period,
            jmCategorySlug = settings.jmCategorySlug,
            jmCategoryName = settings.jmCategoryName,
            jmTag = settings.jmTag,
        )
    )
    val state: StateFlow<HomeUiState> = _state.asStateFlow()

    var scrollPosition: Int = 0

    private var token = 0
    private var nextPage = 1
    private var adapterHasMore = true
    private var inFlight = false
    private var bootstrapped = false
    private var lastProxy: String = container.proxy.describe()
    /** Keys of the posts currently in `_state.posts`; lets loadMore() append incrementally. */
    private val seenKeys = HashSet<String>()

    init {
        viewModelScope.launch {
            VerificationBus.verified.collect { siteId ->
                if (siteId == _state.value.siteId) reload(force = true)
            }
        }
    }

    /**
     * First site selection for the visible module. The ViewModel's default site
     * (e.g. yande) must not fire a wasted network request before the JM/EH tab
     * selects its own site, otherwise the two requests compete on first launch.
     */
    fun bootstrap(siteId: String) {
        if (bootstrapped) {
            selectSite(siteId)
            return
        }
        bootstrapped = true
        val current = _state.value
        if (current.siteId != siteId) {
            scrollPosition = 0
            settings.site = siteId
            if (siteId != "jm" && siteId != "eh") settings.gallerySite = siteId
            settings.mode = "latest"
            settings.query = ""
            _state.update {
                it.copy(siteId = siteId, mode = "latest", query = "", posts = emptyList())
            }
        }
        reload()
    }

    fun reload(force: Boolean = false) {
        val snapshot = _state.value
        token++
        val current = token
        nextPage = 1
        adapterHasMore = true
        inFlight = true
        seenKeys.clear()
        _state.update {
            it.copy(
                posts = emptyList(),
                loading = true,
                loadingMore = false,
                hasMore = true,
                error = null,
                challengeUrl = null,
                capabilityBlocked = false,
                suggestProxy = false,
                total = 0,
            )
        }
        viewModelScope.launch {
            val result = repository.fetchBatch(
                siteId = snapshot.siteId,
                mode = snapshot.mode,
                query = queryFor(snapshot, 1),
                startPage = 1,
                force = force,
            )
            if (current != token) return@launch
            inFlight = false
            nextPage = result.nextPage
            adapterHasMore = result.hasMore
            seenKeys.clear()
            result.posts.forEach { seenKeys.add(it.key) }
            _state.update {
                it.copy(
                    posts = result.posts,
                    loading = false,
                    hasMore = result.hasMore,
                    total = result.total,
                    error = result.error.takeIf { message -> message.isNotBlank() },
                    challengeUrl = result.challengedUrl.takeIf { _ -> result.challenge },
                    capabilityBlocked = result.capability,
                    suggestProxy = result.suggestProxy,
                )
            }
            if (result.capability) {
                // A ranking-only failure should not keep the list stuck.
                _state.update { it.copy(mode = "latest", capabilityBlocked = false) }
                reload()
            }
        }
    }

    fun loadMore() {
        val snapshot = _state.value
        if (inFlight || snapshot.loading || !snapshot.hasMore || !adapterHasMore) return
        inFlight = true
        token++
        val current = token
        _state.update { it.copy(loadingMore = true) }
        viewModelScope.launch {
            val result = repository.fetchBatch(
                siteId = snapshot.siteId,
                mode = snapshot.mode,
                query = queryFor(snapshot, nextPage),
                startPage = nextPage,
            )
            if (current != token) return@launch
            inFlight = false
            nextPage = result.nextPage
            adapterHasMore = result.hasMore
            // Append only the unseen posts: the old LinkedHashMap rebuild copied
            // and re-hashed the whole list on every page.
            val merged = ArrayList<Post>(snapshot.posts.size + result.posts.size)
            merged.addAll(snapshot.posts)
            result.posts.forEach { post ->
                if (seenKeys.add(post.key)) merged.add(post)
            }
            _state.update {
                it.copy(
                    posts = merged,
                    loadingMore = false,
                    hasMore = result.hasMore,
                    total = maxOf(it.total, result.total),
                    error = result.error.takeIf { message -> message.isNotBlank() },
                    challengeUrl = result.challengedUrl.takeIf { _ -> result.challenge },
                    suggestProxy = result.suggestProxy,
                )
            }
        }
    }

    fun selectSite(siteId: String) {
        if (siteId == _state.value.siteId) return
        scrollPosition = 0
        settings.site = siteId
        if (siteId != "jm" && siteId != "eh") settings.gallerySite = siteId
        _state.update { it.copy(siteId = siteId, mode = "latest", query = "", posts = emptyList()) }
        settings.mode = "latest"
        settings.query = ""
        reload()
    }

    fun openGalleryModule() {
        var target = settings.gallerySite
        if (target.isBlank() || target == "jm" || target == "eh" || container.registry.get(target) == null) {
            target = container.registry.sites()
                .map { it.id }
                .firstOrNull { it != "jm" && it != "eh" }
                ?: "localtest"
        }
        if (_state.value.siteId == target) {
            reload()
        } else {
            bootstrap(target)
        }
    }

    fun submitSearch(text: String) {
        val normalized = text.trim()
        val mode = if (normalized.isEmpty()) "latest" else "search"
        settings.query = normalized
        settings.mode = mode
        _state.update { it.copy(query = normalized, mode = mode) }
        reload()
    }

    fun setJmFilter(categorySlug: String, categoryName: String, tag: String) {
        settings.jmCategorySlug = categorySlug
        settings.jmCategoryName = categoryName
        settings.jmTag = tag
        _state.update {
            it.copy(
                jmCategorySlug = categorySlug,
                jmCategoryName = categoryName,
                jmTag = tag,
            )
        }
        reload()
    }

    fun togglePopular() {
        val site = container.registry.get(_state.value.siteId)
        val supportsPopular = site?.capabilities?.popularOptions?.isNotEmpty() == true
        if (!supportsPopular) {
            _state.update { it.copy(error = "${site?.name ?: "该站点"} 暂不支持榜单") }
            return
        }
        val next = if (_state.value.mode == "popular") {
            if (_state.value.query.isBlank()) "latest" else "search"
        } else {
            "popular"
        }
        settings.mode = next
        _state.update { it.copy(mode = next, period = settings.period) }
        reload()
    }

    fun toggleRating() {
        val next = if (_state.value.rating == "safe") "all" else "safe"
        settings.safeMode = next == "safe"
        _state.update { it.copy(rating = next) }
        reload()
    }

    fun setPeriod(period: String) {
        settings.period = period
        _state.update { it.copy(period = period) }
        reload()
    }

    fun refresh() = reload(force = true)

    fun onResumeSettingsChanged() {
        var changed = false
        val proxy = container.proxy.describe()
        if (proxy != lastProxy) {
            lastProxy = proxy
            changed = true
        }
        if (!settings.safeMode && _state.value.rating == "safe") {
            _state.update { it.copy(rating = "all") }
            changed = true
        } else if (settings.safeMode && _state.value.rating == "all") {
            _state.update { it.copy(rating = "safe") }
            changed = true
        }
        val site = settings.site
        if (site != _state.value.siteId) {
            _state.update { it.copy(siteId = site) }
            changed = true
        }
        if (changed) reload()
    }

    private fun queryFor(state: HomeUiState, page: Int): SearchQuery = SearchQuery(
        tags = if (state.mode == "popular") state.query else if (state.mode == "search") state.query else "",
        page = page,
        rating = state.rating,
        sort = "",
        period = state.period,
        jmCategorySlug = state.jmCategorySlug,
        jmCategoryName = state.jmCategoryName,
        jmTag = state.jmTag,
    )
}
