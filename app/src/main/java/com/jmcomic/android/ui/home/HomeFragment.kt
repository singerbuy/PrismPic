package com.jmcomic.android.ui.home

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.RadioGroup
import android.widget.RadioButton
import android.widget.SeekBar
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.jmcomic.android.JmApp
import com.jmcomic.android.R
import com.jmcomic.android.core.TextUtils
import com.jmcomic.android.data.model.PERIOD_LABELS
import com.jmcomic.android.data.JmHistoryEntry
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.site.adapters.JmCategory
import com.jmcomic.android.site.adapters.JmFilterCatalog
import com.jmcomic.android.databinding.DialogJmLoginBinding
import com.jmcomic.android.databinding.DialogJmMenuBinding
import com.jmcomic.android.databinding.FragmentHomeBinding
import com.jmcomic.android.ui.MainActivity
import com.jmcomic.android.ui.common.applyBottomInset
import com.jmcomic.android.ui.common.applyBottomMarginInset
import com.jmcomic.android.ui.common.applyDynamicGrid
import com.jmcomic.android.ui.common.applyTopInset
import com.jmcomic.android.ui.common.dp
import com.jmcomic.android.ui.common.showSnack
import com.jmcomic.android.ui.common.tintMenuIcons
import com.jmcomic.android.ui.downloads.DownloadsActivity
import com.jmcomic.android.ui.jm.JmLibraryActivity
import com.jmcomic.android.ui.jm.JmFeedActivity
import com.jmcomic.android.ui.jm.JmCommentsActivity
import com.jmcomic.android.ui.settings.DomainActivity
import com.jmcomic.android.ui.settings.SettingsActivity
import com.jmcomic.android.ui.web.WebLoginActivity
import com.jmcomic.android.ui.eh.EhFavoritesActivity
import com.jmcomic.android.ui.eh.EhPostAdapter
import org.json.JSONObject
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

/** Layer 1: gallery/album list with site, tag, rating and ranking controls. */
open class HomeFragment : Fragment() {

    private val jmModule: Boolean
        get() = arguments?.getString(ARG_MODULE) == MODULE_JM
    private val ehModule: Boolean
        get() = arguments?.getString(ARG_MODULE) == MODULE_EH

    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!

    private val viewModel: HomeViewModel by activityViewModels()

    private var adapter: RecyclerView.Adapter<*>? = null
    private var isJmList = false
    private var isEhCardAdapter = false
    private var singleColumnList = false
    private var restoredScroll = false

    private val webLoginLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == android.app.Activity.RESULT_OK) {
                viewModel.refresh()
            }
        }

    private val jmLibraryLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data ?: return@registerForActivityResult
            if (result.resultCode != android.app.Activity.RESULT_OK) return@registerForActivityResult
            val albumId = data.getStringExtra(JmLibraryActivity.EXTRA_ALBUM_ID).orEmpty()
            if (albumId.isBlank()) return@registerForActivityResult
            val title = data.getStringExtra(JmLibraryActivity.EXTRA_TITLE).orEmpty()
            val cover = data.getStringExtra(JmLibraryActivity.EXTRA_COVER).orEmpty()
            val chapterId = data.getStringExtra(JmLibraryActivity.EXTRA_CHAPTER_ID).orEmpty()
            val continueRead = data.getBooleanExtra(JmLibraryActivity.EXTRA_CONTINUE, false)
            if (continueRead && chapterId.isNotBlank()) {
                (requireActivity() as MainActivity).openJmReaderFromHistory(
                    albumId = albumId,
                    albumTitle = title,
                    author = data.getStringExtra(JmLibraryActivity.EXTRA_AUTHOR).orEmpty(),
                    coverUrl = cover,
                    chapterId = chapterId,
                    chapterName = data.getStringExtra(JmLibraryActivity.EXTRA_CHAPTER_NAME).orEmpty(),
                    chapterIndex = data.getIntExtra(JmLibraryActivity.EXTRA_CHAPTER_INDEX, 1),
                    page = data.getIntExtra(JmLibraryActivity.EXTRA_PAGE, 0),
                )
            } else {
                (requireActivity() as MainActivity).openJmDetail(albumId, title, cover)
            }
        }

    private val container get() = (requireActivity().application as JmApp).container

    override fun onCreateView(
        inflater: LayoutInflater,
        parent: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentHomeBinding.inflate(inflater, parent, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        restoredScroll = false
        binding.root.applyTopInset()
        binding.toolbar.inflateMenu(R.menu.menu_home)
        binding.toolbar.tintMenuIcons(R.color.text_primary)
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_downloads -> {
                    startActivity(android.content.Intent(requireContext(), DownloadsActivity::class.java))
                    true
                }
                R.id.action_settings -> {
                    startActivity(android.content.Intent(requireContext(), SettingsActivity::class.java))
                    true
                }
                R.id.action_login -> {
                    openLogin()
                    true
                }
                R.id.action_jm_history -> {
                    startJmLibrary(JmLibraryActivity.TAB_HISTORY)
                    true
                }
                R.id.action_jm_favorites -> {
                    startJmLibrary(JmLibraryActivity.TAB_FAVORITES)
                    true
                }
                R.id.action_jm_random -> {
                    startActivity(JmFeedActivity.intent(requireContext(), JmFeedActivity.MODE_RANDOM))
                    true
                }
                R.id.action_jm_week -> {
                    startActivity(JmFeedActivity.intent(requireContext(), JmFeedActivity.MODE_WEEK))
                    true
                }
                R.id.action_jm_comments -> {
                    startActivity(android.content.Intent(requireContext(), JmCommentsActivity::class.java))
                    true
                }
                R.id.action_jm_tracking -> {
                    startActivity(JmFeedActivity.intent(requireContext(), JmFeedActivity.MODE_TRACKING))
                    true
                }
                R.id.action_jm_domains -> {
                    startActivity(android.content.Intent(requireContext(), DomainActivity::class.java))
                    true
                }
                R.id.action_jm_ranking -> {
                    startActivity(JmFeedActivity.intent(requireContext(), JmFeedActivity.MODE_RANKING))
                    true
                }
                else -> false
            }
        }
        buildJmQuickChips()

        if (jmModule) {
            viewModel.selectSite("jm")
            binding.siteScroll.visibility = View.GONE
            binding.toolbar.title = getString(R.string.tab_jm)
        } else if (ehModule) {
            viewModel.selectSite("eh")
            binding.siteScroll.visibility = View.GONE
            binding.toolbar.title = getString(R.string.tab_eh)
        } else {
            viewModel.openGalleryModule()
            binding.siteScroll.visibility = View.VISIBLE
            binding.toolbar.title = getString(R.string.tab_gallery)
        }
        setupList(viewModel.state.value.siteId)
        binding.recycler.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            updateListSpans(view.width)
        }
        binding.recycler.applyBottomInset(extra = requireContext().dp(12))
        binding.banner.applyBottomMarginInset(requireContext().dp(12))

        binding.recycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                super.onScrolled(recyclerView, dx, dy)
                val count = recyclerView.adapter?.itemCount ?: 0
                val last = lastVisiblePosition(recyclerView)
                if (last >= count - 6 && count > 0) {
                    viewModel.loadMore()
                }
            }

            override fun onScrollStateChanged(
                recyclerView: RecyclerView,
                newState: Int,
            ) {
                super.onScrollStateChanged(recyclerView, newState)
                viewModel.scrollPosition = firstVisiblePosition(recyclerView)
            }
        })

        binding.refresh.setColorSchemeColors(ContextCompat.getColor(requireContext(), R.color.accent))
        binding.refresh.setOnRefreshListener { viewModel.refresh() }

        binding.searchButton.setOnClickListener { submitSearch() }
        binding.searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                submitSearch()
                true
            } else {
                false
            }
        }
        binding.searchInput.doAfterTextChangedCompat { text ->
            binding.searchClear.visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
        }
        binding.searchClear.setOnClickListener {
            binding.searchInput.setText("")
            viewModel.submitSearch("")
        }

        binding.chipMode.setOnClickListener { viewModel.togglePopular() }
        binding.chipRating.setOnClickListener { viewModel.toggleRating() }
        binding.chipPeriod.setOnClickListener { showPeriodMenu() }
        binding.chipJmFilter.setOnClickListener { showJmFilterDialog() }
        binding.chipJmType.setOnClickListener { showJmTypeDialog() }
        binding.chipJmTag.setOnClickListener { showJmTagDialog() }
        binding.jmMenuButton.setOnClickListener { showJmMenu() }

        binding.emptyRetry.setOnClickListener { viewModel.refresh() }
        binding.emptyProxy.setOnClickListener {
            startActivity(Intent(requireContext(), SettingsActivity::class.java))
        }
        binding.bannerAction.setOnClickListener {
            val state = viewModel.state.value
            when {
                state.challengeUrl != null -> openWebLogin(state.siteId, state.challengeUrl)
                state.suggestProxy -> startActivity(Intent(requireContext(), SettingsActivity::class.java))
                else -> viewModel.refresh()
            }
        }

        buildSiteChips()
        updateJmAccountMenu()
        binding.searchInput.setText(viewModel.state.value.query)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { render(it) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        binding.searchInput.setText(viewModel.state.value.query)
        refreshContinueCard()
        if (jmModule) {
            if (viewModel.state.value.siteId != "jm") viewModel.selectSite("jm")
        } else if (ehModule) {
            if (viewModel.state.value.siteId != "eh") viewModel.selectSite("eh")
        } else if (viewModel.state.value.siteId == "jm" || viewModel.state.value.siteId == "eh") {
            viewModel.openGalleryModule()
        }
        if (!jmModule && !ehModule && container.registry.sites().size - 2 != binding.siteChips.childCount) {
            buildSiteChips()
        }
        if (!jmModule && !ehModule && container.registry.get(viewModel.state.value.siteId) == null) {
            viewModel.openGalleryModule()
        }
        updateJmAccountMenu()
        viewModel.onResumeSettingsChanged()
    }

    private fun render(state: HomeUiState) {
        updateJmAccountMenu()
        if (useListLayout(state.siteId) != isJmList) setupList(state.siteId)
        val current = adapter
        when (current) {
            is PostAdapter -> current.submitList(state.posts) { restoreScrollIfNeeded(state) }
            is EhPostAdapter -> current.submitList(state.posts) { restoreScrollIfNeeded(state) }
            is WaterfallAdapter -> current.submitList(state.posts) { restoreScrollIfNeeded(state) }
            else -> Unit
        }
        binding.countLabel.text = state.countLabel
        binding.progress.visibility = if (state.loading && state.posts.isEmpty()) View.VISIBLE else View.GONE
        binding.refresh.isRefreshing = state.loading && state.posts.isNotEmpty()

        val empty = !state.loading && state.posts.isEmpty()
        binding.emptyView.visibility = if (empty) View.VISIBLE else View.GONE
        if (empty) {
            binding.emptyTitle.text = if (state.error != null) "加载失败" else getString(R.string.empty_posts)
            val hint = state.error ?: getString(R.string.empty_posts_hint)
            binding.emptyHint.text = if (state.suggestProxy && state.error != null) {
                "$hint\n${getString(R.string.proxy_retry_hint)}"
            } else {
                hint
            }
            binding.emptyRetry.visibility = if (state.error != null) View.VISIBLE else View.GONE
            binding.emptyProxy.visibility = if (state.suggestProxy) View.VISIBLE else View.GONE
        }

        val error = state.error
        binding.banner.visibility = if (error != null && state.posts.isNotEmpty()) View.VISIBLE else View.GONE
        binding.bannerText.text = if (state.suggestProxy) {
            "$error · ${getString(R.string.proxy_retry_hint)}"
        } else {
            error
        }
        binding.bannerAction.text = when {
            state.challengeUrl != null -> getString(R.string.open_web)
            state.suggestProxy -> getString(R.string.proxy_settings)
            else -> getString(R.string.retry)
        }

        binding.chipMode.text = when (state.mode) {
            "popular" -> getString(R.string.mode_popular)
            "search" -> getString(R.string.mode_search)
            else -> getString(R.string.mode_latest)
        }
        binding.chipRating.text = if (state.rating == "safe") getString(R.string.rating_safe) else getString(R.string.all)
        val jm = state.siteId == "jm"
        val hideLegacyFilters = jm || state.siteId == "eh"
        binding.chipMode.visibility = if (hideLegacyFilters) View.GONE else View.VISIBLE
        binding.chipRating.visibility = if (hideLegacyFilters) View.GONE else View.VISIBLE
        binding.chipPeriod.visibility =
            if (!hideLegacyFilters && state.mode == "popular") View.VISIBLE else View.GONE
        binding.chipPeriod.text = PERIOD_LABELS[state.period] ?: getString(R.string.period_week)
        binding.chipJmFilter.visibility = View.GONE
        binding.chipJmType.visibility = if (jm) View.VISIBLE else View.GONE
        binding.chipJmTag.visibility = if (jm) View.VISIBLE else View.GONE
        binding.chipJmType.text =
            if (state.jmCategoryName.isNotBlank()) {
                getString(R.string.jm_filter_type_label, state.jmCategoryName)
            } else {
                getString(R.string.jm_filter_type)
            }
        binding.chipJmTag.text =
            if (state.jmTag.isNotBlank()) {
                getString(
                    R.string.jm_filter_tag_label,
                    state.jmTag.split(',').map { it.trim() }
                        .filter { it.isNotBlank() }.joinToString("、"),
                )
            } else {
                getString(R.string.jm_filter_tag)
            }

        for (index in 0 until binding.siteChips.childCount) {
            val chip = binding.siteChips.getChildAt(index) as? Chip ?: continue
            chip.isChecked = chip.tag == state.siteId
        }
    }

    private fun restoreScrollIfNeeded(state: HomeUiState) {
        if (!restoredScroll && state.posts.isNotEmpty()) {
            restoredScroll = true
            if (viewModel.scrollPosition > 0) {
                binding.recycler.scrollToPosition(viewModel.scrollPosition)
            }
        }
    }

    private fun setupList(siteId: String) {
        val list = useListLayout(siteId)
        val ehCards = siteId == "eh"
        if (list == isJmList && ehCards == isEhCardAdapter && binding.recycler.adapter != null) return
        isJmList = list
        isEhCardAdapter = ehCards
        singleColumnList = siteId in COSPLAY_STYLE_SITES
        restoredScroll = false
        binding.recycler.adapter = null
        val width = binding.recycler.width.takeIf { it > 0 }
            ?: resources.displayMetrics.widthPixels
        if (list) {
            if (ehCards) {
                val next = EhPostAdapter(container.images) { post -> openPost(post) }
                adapter = next
                binding.recycler.layoutManager = GridLayoutManager(requireContext(), jmSpans(width))
                binding.recycler.adapter = next
                return
            }
            val next = PostAdapter(
                siteNames = container.registry.sites().associate { it.id to it.name },
                images = container.images,
                showMeta = { container.settings.showMeta },
                onClick = { post -> openPost(post) },
                onDownload = { post -> downloadPost(post) },
            )
            adapter = next
            binding.recycler.layoutManager = GridLayoutManager(
                requireContext(),
                if (singleColumnList) 1 else jmSpans(width),
            )
            binding.recycler.adapter = next
        } else {
            val next = WaterfallAdapter(container.images) { post -> openPost(post) }
            adapter = next
            binding.recycler.layoutManager = StaggeredGridLayoutManager(
                waterfallSpans(width),
                StaggeredGridLayoutManager.VERTICAL,
            )
            binding.recycler.adapter = next
        }
    }

    private fun jmSpans(width: Int): Int =
        if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
            2
        } else {
            1
        }

    private fun waterfallSpans(width: Int): Int = com.jmcomic.android.ui.common.spanCountFor(
        widthPx = width,
        targetCellDp = 170,
        min = 2,
        max = 6,
        density = resources.displayMetrics.density,
    )

    private fun updateListSpans(width: Int) {
        if (width <= 0) return
        val manager = binding.recycler.layoutManager
        if (isJmList) {
            val spans = if (singleColumnList) 1 else jmSpans(width)
            val grid = manager as? GridLayoutManager ?: return
            if (grid.spanCount == spans) return
            val first = grid.findFirstVisibleItemPosition()
            grid.spanCount = spans
            if (first >= 0) grid.scrollToPosition(first)
        } else {
            val spans = waterfallSpans(width)
            val staggered = manager as? StaggeredGridLayoutManager ?: return
            if (staggered.spanCount == spans) return
            val first = staggered.findFirstVisibleItemPositions(null).minOrNull() ?: 0
            staggered.spanCount = spans
            staggered.scrollToPosition(first)
        }
    }

    private fun useListLayout(siteId: String): Boolean =
        siteId == "jm" || siteId == "eh" || siteId in COSPLAY_STYLE_SITES

    private fun firstVisiblePosition(recyclerView: RecyclerView): Int {
        return when (val manager = recyclerView.layoutManager) {
            is GridLayoutManager -> manager.findFirstVisibleItemPosition()
            is StaggeredGridLayoutManager ->
                manager.findFirstVisibleItemPositions(null).minOrNull() ?: 0

            else -> 0
        }.coerceAtLeast(0)
    }

    private fun lastVisiblePosition(recyclerView: RecyclerView): Int {
        return when (val manager = recyclerView.layoutManager) {
            is GridLayoutManager -> manager.findLastVisibleItemPosition()
            is StaggeredGridLayoutManager ->
                manager.findLastVisibleItemPositions(null).maxOrNull() ?: 0

            else -> 0
        }
    }

    private fun openPost(post: com.jmcomic.android.data.model.Post) {
        if (post.site == "jm") {
            (requireActivity() as MainActivity).openJmDetail(post)
            return
        }
        if (post.site == "eh") {
            (requireActivity() as MainActivity).openEhDetail(post)
            return
        }
        if (post.site == "misskon" || post.site == "hentaicosplay" || post.site == "everia") {
            (requireActivity() as MainActivity).openAlbum(post)
            return
        }
        if (post.images.size > 1 || post.itemCount > 1) {
            (requireActivity() as MainActivity).openAlbum(post)
            return
        }
        if (post.images.size == 1) {
            openSingle(post, post.images, 0)
            return
        }
        if (post.fileUrl.isNotBlank()) {
            // Most single-image sites already expose the original in the list;
            // do not hit a detail endpoint just to open the viewer.
            val single = container.registry.get(post.site)
                ?.singleItemAlbum(post)?.items.orEmpty()
            if (single.isNotEmpty()) {
                openSingle(post, single, 0)
                return
            }
        }
        // Images are unknown until detail (16K, ...): resolve, then
        // decide between the album grid and a direct full-screen image.
        viewLifecycleOwner.lifecycleScope.launch {
            val detailed = container.repository.detail(post)
            val items = detailed.images
            when {
                items.size > 1 -> (requireActivity() as MainActivity).openAlbum(detailed)
                items.size == 1 -> openSingle(detailed, items, 0)
                else -> {
                    val single = container.registry.get(detailed.site)
                        ?.singleItemAlbum(detailed)?.items.orEmpty()
                    if (single.isNotEmpty()) {
                        openSingle(detailed, single, 0)
                    } else {
                        (requireActivity() as MainActivity).openAlbum(detailed)
                    }
                }
            }
        }
    }

    private fun startJmLibrary(tab: Int) {
        jmLibraryLauncher.launch(
            android.content.Intent(requireContext(), JmLibraryActivity::class.java)
                .putExtra(JmLibraryActivity.EXTRA_TAB, tab),
        )
    }

    private fun loadJmCatalog(onLoaded: (JmFilterCatalog) -> Unit) {
        viewLifecycleOwner.lifecycleScope.launch {
            val catalog = withContext(Dispatchers.IO) {
                runCatching { container.jmAdapter()?.categories() }.getOrNull()
            }
            if (!isAdded || _binding == null) return@launch
            if (catalog == null) {
                binding.root.showSnack("分类同步失败，请稍后重试")
            } else {
                onLoaded(catalog)
            }
        }
    }

    private fun showJmTypeDialog() {
        loadJmCatalog { catalog ->
            val context = requireContext()
            val selected = viewModel.state.value
            val root = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(context.dp(18), context.dp(8), context.dp(18), context.dp(4))
            }
            val group = ChipGroup(context).apply {
                isSingleSelection = true
                chipSpacingVertical = context.dp(2)
            }
            val all = Chip(context).apply {
                text = getString(R.string.jm_filter_all)
                tag = JmCategory("", getString(R.string.jm_filter_all), "")
                isCheckable = true
                isChecked = selected.jmCategorySlug.isBlank()
            }
            group.addView(all)
            catalog.categories.forEach { category ->
                group.addView(Chip(context).apply {
                    text = category.name
                    tag = category
                    isCheckable = true
                    isChecked = selected.jmCategorySlug == category.slug
                })
            }
            root.addView(group)
            val dialog = MaterialAlertDialogBuilder(context)
                .setTitle(R.string.jm_filter_type)
                .setView(ScrollView(context).apply { addView(root) })
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.jm_filter_apply) { _, _ ->
                    val category = (group.selectedChip()?.tag as? JmCategory)
                        ?.takeIf { it.slug.isNotBlank() }
                    viewModel.setJmFilter(
                        categorySlug = category?.slug.orEmpty(),
                        categoryName = category?.name.orEmpty(),
                        tag = selected.jmTag,
                    )
                }
                .create()
            dialog.show()
        }
    }

    private fun showJmTagDialog() {
        loadJmCatalog { catalog ->
            val context = requireContext()
            val selected = viewModel.state.value
            val selectedTags = selected.jmTag.split(',').map { it.trim() }
                .filter { it.isNotBlank() }
            val customTags = container.settings.jmCustomTags.split(',').map { it.trim() }
                .filter { it.isNotBlank() }
            val root = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(context.dp(18), context.dp(8), context.dp(18), context.dp(4))
            }
            val group = ChipGroup(context).apply {
                isSingleSelection = false
                chipSpacingVertical = context.dp(2)
            }
            var tagDialog: androidx.appcompat.app.AlertDialog? = null
            val allTags = (catalog.tagGroups.flatMap { it.tags } + customTags).distinct()
            allTags.forEach { tag ->
                val isCustom = tag in customTags
                val chip = Chip(context).apply {
                    text = com.jmcomic.android.core.GlobalTagTranslator.translate(tag)
                    this.tag = tag
                    isCheckable = true
                    isChecked = tag in selectedTags
                    setOnLongClickListener {
                        if (isCustom) {
                            tagDialog?.dismiss()
                            confirmDeleteCustomTag(tag)
                        } else {
                            binding.root.showSnack("内置标签不可删除")
                        }
                        true
                    }
                }
                group.addView(chip)
            }
            group.addView(Chip(context).apply {
                text = "+"
                contentDescription = "添加标签"
                isCheckable = false
                setOnClickListener {
                    tagDialog?.dismiss()
                    promptAddCustomTag()
                }
            })
            root.addView(group)
            val dialog = MaterialAlertDialogBuilder(context)
                .setTitle(R.string.jm_filter_tag_multi)
                .setView(ScrollView(context).apply { addView(root) })
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.jm_filter_apply) { _, _ ->
                    val tags = group.checkedChipIds.mapNotNull { id ->
                        (group.findViewById<Chip>(id)?.tag as? String)
                            ?.takeIf { it.isNotBlank() }
                    }
                    viewModel.setJmFilter(
                        categorySlug = selected.jmCategorySlug,
                        categoryName = selected.jmCategoryName,
                        tag = tags.joinToString(","),
                    )
                }
                .create()
            dialog.show()
            tagDialog = dialog
        }
    }

    private fun promptAddCustomTag() {
        val context = requireContext()
        val input = android.widget.EditText(context).apply {
            hint = "自定义标签"
            setSingleLine(true)
        }
        MaterialAlertDialogBuilder(context)
            .setTitle("添加标签")
            .setView(input)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton("添加") { _, _ ->
                val tag = input.text?.toString()?.trim().orEmpty()
                if (tag.isBlank()) return@setPositiveButton
                val tags = container.settings.jmCustomTags.split(',').map { it.trim() }
                    .filter { it.isNotBlank() }.toMutableList()
                if (tag !in tags) tags.add(tag)
                container.settings.jmCustomTags = tags.joinToString(",")
                showJmTagDialog()
            }
            .show()
    }

    private fun confirmDeleteCustomTag(tag: String) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("删除标签")
            .setMessage("删除本地自定义标签「$tag」？")
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.jm_delete_comment) { _, _ ->
                val tags = container.settings.jmCustomTags.split(',').map { it.trim() }
                    .filter { it.isNotBlank() && it != tag }
                container.settings.jmCustomTags = tags.joinToString(",")
                showJmTagDialog()
            }
            .show()
    }

    private fun showJmMenu() {
        val menu = DialogJmMenuBinding.inflate(layoutInflater)
        val dialog = Dialog(requireContext())
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(menu.root)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        // Remove the default fade/slide so drawer open/close and item actions feel immediate.
        dialog.window?.setWindowAnimations(0)

        // Dismiss first, then start the target action on the next main-loop message:
        // launching an Activity while the dialog window is still closing causes lag.
        // IMPORTANT: do not use menu.root.post() here -- once the dialog is dismissed
        // the root view is detached, so View.post() queues the runnable for a future
        // attach that never happens and the menu item silently does nothing.
        fun runAction(action: () -> Unit) {
            dialog.dismiss()
            Handler(Looper.getMainLooper()).post {
                if (isAdded && viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    action()
                }
            }
        }

        val logged = container.jmAdapter()?.hasSession() == true
        menu.menuUserName.text =
            if (logged) container.settings.jmUsername.ifBlank { "JM 账号" } else "未登录"
        menu.menuUserSubtitle.text =
            if (logged) "已登录 JM · 点击查看账号" else "点击登录 JM 账号"

        menu.menuAccount.setOnClickListener {
            runAction {
                val adapter = container.jmAdapter()
                if (adapter?.hasSession() == true) showJmAccount(adapter) else showJmLogin()
            }
        }
        menu.menuHome.setOnClickListener { dialog.dismiss() }
        menu.menuCategory.setOnClickListener { runAction { showJmTypeDialog() } }
        menu.menuFavorite.setOnClickListener { runAction { startJmLibrary(JmLibraryActivity.TAB_FAVORITES) } }
        menu.menuDownload.setOnClickListener {
            runAction { startActivity(Intent(requireContext(), DownloadsActivity::class.java)) }
        }
        menu.menuHistory.setOnClickListener { runAction { startJmLibrary(JmLibraryActivity.TAB_HISTORY) } }
        menu.menuBatch.setOnClickListener { runAction { showBatchParse() } }
        menu.menuSearchHistory.setOnClickListener { runAction { showSearchHistory() } }
        menu.menuSetting.setOnClickListener {
            runAction { startActivity(Intent(requireContext(), SettingsActivity::class.java)) }
        }
        menu.menuCheckUpdate.setOnClickListener {
            runAction {
                viewLifecycleOwner.lifecycleScope.launch {
                    com.jmcomic.android.core.UpdateChecker.manualCheck(requireContext())
                }
            }
        }
        menu.menuAbout.setOnClickListener {
            runAction {
                startActivity(Intent(requireContext(), com.jmcomic.android.ui.settings.AboutActivity::class.java))
            }
        }
        menu.menuDomains.setOnClickListener {
            runAction { startActivity(Intent(requireContext(), DomainActivity::class.java)) }
        }
        menu.menuProfile.setOnClickListener { runAction { showJmProfile() } }
        menu.menuCheckin.setOnClickListener { runAction { doJmCheckIn() } }
        menu.menuAccountFav.setOnClickListener {
            runAction { startActivity(JmFeedActivity.intent(requireContext(), JmFeedActivity.MODE_FAVORITES)) }
        }
        menu.menuExportFav.setOnClickListener { runAction { exportJmFavorites() } }
        menu.menuTagFav.setOnClickListener { runAction { showJmFavoriteTags() } }
        menu.menuTracking.setOnClickListener {
            runAction { startActivity(JmFeedActivity.intent(requireContext(), JmFeedActivity.MODE_TRACKING)) }
        }
        menu.menuWebLogin.setOnClickListener {
            runAction {
                startActivity(
                    Intent(requireContext(), WebLoginActivity::class.java)
                        .putExtra(WebLoginActivity.EXTRA_SITE_ID, "jm")
                        .putExtra(WebLoginActivity.EXTRA_URL, "https://18comic.vip/login")
                        .putExtra(WebLoginActivity.EXTRA_AUTO_SAVE, true),
                )
            }
        }
        dialog.show()
        dialog.window?.setLayout(
            requireContext().dp(300),
            WindowManager.LayoutParams.MATCH_PARENT,
        )
        dialog.window?.setGravity(Gravity.START)
    }

    private fun showBatchParse() {
        val input = android.widget.EditText(requireContext()).apply {
            hint = "粘贴 ID、链接或文本，自动提取数字 ID"
            minLines = 5
            gravity = Gravity.TOP or Gravity.START
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.jm_batch_parse)
            .setView(input)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.jm_batch_parse) { _, _ ->
                val ids = Regex("\\d{5,}").findAll(input.text?.toString().orEmpty())
                    .map { it.value }.distinct().take(100).toList()
                if (ids.isEmpty()) {
                    binding.root.showSnack("未找到有效作品 ID")
                } else {
                    startActivity(JmFeedActivity.batchIntent(requireContext(), ids))
                }
            }
            .show()
    }

    private fun showJmProfile() {
        if (!jmModule) return
        val adapter = container.jmAdapter() ?: return
        if (!adapter.hasSession()) {
            showJmLogin()
            return
        }
        if (container.settings.jmUserId.isBlank()) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.jm_profile)
                .setMessage("当前是旧版登录会话，缺少 UID。请重新登录一次以同步用户资料。")
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.login) { _, _ -> showJmLogin() }
                .show()
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) { adapter.profile() }
            }
            result.onSuccess { profile ->
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.jm_profile)
                    .setMessage(profileText(profile))
                    .setPositiveButton(R.string.close, null)
                    .show()
            }.onFailure { binding.root.showSnack(it.message ?: "资料加载失败") }
        }
    }

    private fun profileText(profile: JSONObject): String = buildString {
        append("用户名：").append(profile.optString("username").ifBlank { "-" }).append("\n")
        append("UID：").append(profile.optString("uid").ifBlank { "-" }).append("\n")
        append("等级：").append(profile.optString("level")).append(" ")
        append(profile.optString("level_name")).append("\n")
        append("金币：").append(profile.optString("coin")).append("\n")
        append("经验：").append(profile.optString("exp"))
    }

    private fun doJmCheckIn() {
        val adapter = container.jmAdapter() ?: return
        if (!adapter.hasSession()) {
            showJmLogin()
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) { adapter.checkIn() }
            }
            result.onSuccess { binding.root.showSnack(it) }
                .onFailure { binding.root.showSnack(it.message ?: "签到失败") }
        }
    }

    private fun showJmFavoriteTags() {
        val adapter = container.jmAdapter() ?: return
        if (!adapter.hasSession()) {
            showJmLogin()
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val tags = runCatching {
                withContext(Dispatchers.IO) { adapter.favoriteTags() }
            }.getOrElse {
                binding.root.showSnack(it.message ?: "标签加载失败")
                return@launch
            }
            val builder = MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.jm_favorite_tags)
                .setNegativeButton(R.string.close, null)
                .setPositiveButton("添加") { _, _ -> promptJmFavoriteTag() }
            if (tags.isEmpty()) builder.setMessage("暂无收藏标签")
            else builder.setItems(tags.toTypedArray()) { _, index ->
                updateJmFavoriteTag(tags[index], "remove")
            }
            builder.show()
        }
    }

    private fun exportJmFavorites() {
        val adapter = container.jmAdapter() ?: return
        if (!adapter.hasSession()) {
            showJmLogin()
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val page = adapter.accountFavorites(1)
                    val directory = java.io.File(requireContext().getExternalFilesDir(null), "exports")
                        .apply { mkdirs() }
                    val file = java.io.File(directory, "jm_favorites.json")
                    val array = org.json.JSONArray()
                    page.posts.forEach { post ->
                        array.put(
                            JSONObject()
                                .put("id", post.id)
                                .put("title", post.title)
                                .put("author", post.author)
                                .put("cover", post.previewUrl),
                        )
                    }
                    file.writeText(array.toString(2))
                    file
                }
            }
            result.onSuccess { binding.root.showSnack("已导出：${it.absolutePath}") }
                .onFailure { binding.root.showSnack(it.message ?: "导出失败") }
        }
    }

    private fun promptJmFavoriteTag() {
        val input = android.widget.EditText(requireContext()).apply {
            hint = "多个标签用逗号分隔"
            setSingleLine(true)
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("添加收藏标签")
            .setView(input)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton("添加") { _, _ ->
                val text = input.text?.toString()?.trim().orEmpty()
                if (text.isNotBlank()) updateJmFavoriteTag(text, "add")
            }
            .show()
    }

    private fun updateJmFavoriteTag(tags: String, action: String) {
        viewLifecycleOwner.lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    container.jmAdapter()?.updateFavoriteTags(tags, action)
                }
            }
            result.onSuccess { binding.root.showSnack(if (action == "add") "已添加" else "已移除") }
                .onFailure { binding.root.showSnack(it.message ?: "操作失败") }
        }
    }

    private fun showSearchHistory() {
        val history = container.settings.jmSearchHistory
            .split('\n').map { it.trim() }.filter { it.isNotBlank() }
        if (history.isEmpty()) {
            binding.root.showSnack("暂无搜索历史")
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.jm_search_history)
            .setItems(history.toTypedArray()) { _, index ->
                binding.searchInput.setText(history[index])
                viewModel.submitSearch(history[index])
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun showJmFilterDialog() {
        val context = requireContext()
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(18), context.dp(12), context.dp(18), context.dp(4))
        }
        val loading = TextView(context).apply {
            text = getString(R.string.jm_filter_loading)
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            textSize = 13f
            setPadding(0, context.dp(12), 0, context.dp(12))
        }
        root.addView(loading)
        val scroll = ScrollView(context).apply { addView(root) }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.jm_filter)
            .setView(scroll)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.jm_filter_apply, null)
            .create()
        dialog.show()
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).isEnabled = false

        viewLifecycleOwner.lifecycleScope.launch {
            val catalog = withContext(Dispatchers.IO) {
                runCatching { container.jmAdapter()?.categories() }.getOrNull()
            }
            if (!isAdded || _binding == null) return@launch
            if (catalog == null || (catalog.categories.isEmpty() && catalog.tagGroups.isEmpty())) {
                loading.text = "分类同步失败，请稍后重试"
                return@launch
            }
            root.removeAllViews()
            buildJmFilterContent(root, catalog, dialog)
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).isEnabled = true
        }
    }

    private fun buildJmFilterContent(
        root: LinearLayout,
        catalog: JmFilterCatalog,
        dialog: androidx.appcompat.app.AlertDialog,
    ) {
        val context = requireContext()
        val selected = viewModel.state.value
        fun heading(text: Int) {
            root.addView(TextView(context).apply {
                this.text = getString(text)
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                textSize = 13f
                setPadding(0, context.dp(12), 0, context.dp(4))
            })
        }

        heading(R.string.jm_filter_type)
        val categories = ChipGroup(context).apply {
            isSingleSelection = true
            chipSpacingVertical = context.dp(2)
        }
        val allCategory = Chip(context).apply {
            text = getString(R.string.jm_filter_all)
            tag = JmCategory("", getString(R.string.jm_filter_all), "")
            isCheckable = true
        }
        categories.addView(allCategory)
        catalog.categories.forEach { category ->
            categories.addView(Chip(context).apply {
                text = category.name
                tag = category
                isCheckable = true
                if (selected.jmCategorySlug == category.slug) isChecked = true
            })
        }
        if (selected.jmCategorySlug.isBlank()) {
            allCategory.isChecked = true
        }
        root.addView(categories)

        heading(R.string.jm_filter_tag_multi)
        val tagGroup = ChipGroup(context).apply {
            isSingleSelection = false
            chipSpacingVertical = context.dp(2)
        }
        val selectedTags = selected.jmTag.split(',').map { it.trim() }.filter { it.isNotBlank() }
        catalog.tagGroups.flatMap { it.tags }.distinct().forEach { tag ->
            tagGroup.addView(Chip(context).apply {
                text = com.jmcomic.android.core.GlobalTagTranslator.translate(tag)
                this.tag = tag
                isCheckable = true
                if (tag in selectedTags) isChecked = true
            })
        }
        root.addView(tagGroup)

        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val category = (categories.selectedChip()?.tag as? JmCategory)
                ?.takeIf { it.slug.isNotBlank() }
            val tags = tagGroup.checkedChipIds.mapNotNull { id ->
                (tagGroup.findViewById<Chip>(id)?.tag as? String)?.takeIf { it.isNotBlank() }
            }
            viewModel.setJmFilter(
                categorySlug = category?.slug.orEmpty(),
                categoryName = category?.name.orEmpty(),
                tag = tags.joinToString(","),
            )
            dialog.dismiss()
        }
    }

    private fun openSingle(
        post: com.jmcomic.android.data.model.Post,
        items: List<com.jmcomic.android.data.model.MediaItem>,
        index: Int,
    ) {
        val state = viewModel.state.value
        val candidates = state.posts
            .filter { it.site == post.site && it.site != "jm" && !it.isAlbum }
            .let { list ->
                if (list.any { it.key == post.key }) list else listOf(post) + list
            }
        val target = candidates.indexOfFirst { it.key == post.key }.coerceAtLeast(0)
        (requireActivity() as MainActivity).openSinglePostViewer(candidates, target)
    }

    private fun buildSiteChips() {
        binding.siteChips.removeAllViews()
        val accent = ContextCompat.getColor(requireContext(), R.color.accent)
        val surface = ContextCompat.getColor(requireContext(), R.color.surface_variant)
        val textSecondary = ContextCompat.getColor(requireContext(), R.color.text_secondary)
        val white = ContextCompat.getColor(requireContext(), android.R.color.white)
        val checkedBg = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(accent, surface))
        val checkedText = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(white, textSecondary))
        val selected = viewModel.state.value.siteId
        var selectedChip: Chip? = null
        container.registry.sites().forEach { site ->
            if (site.id == "jm" || site.id == "eh") return@forEach
            val chip = Chip(requireContext()).apply {
                id = View.generateViewId()
                text = site.name
                tag = site.id
                isCheckable = true
                isChecked = site.id == selected
                chipMinHeight = requireContext().dp(32).toFloat()
                chipStrokeWidth = 0f
                chipBackgroundColor = checkedBg
                setTextColor(checkedText)
                textSize = 12f
            }
            chip.setOnClickListener {
                binding.searchInput.setText("")
                viewModel.selectSite(site.id)
            }
            binding.siteChips.addView(chip)
            if (site.id == selected) selectedChip = chip
        }
        selectedChip?.let { chip ->
            binding.siteChips.post {
                binding.siteScroll.smoothScrollTo((chip.left - requireContext().dp(16)).coerceAtLeast(0), 0)
            }
        }
    }

    private fun showPeriodMenu() {
        val periods = PERIOD_LABELS.keys.toList()
        val labels = periods.map { PERIOD_LABELS[it] ?: it }.toTypedArray()
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.filter_period)
            .setItems(labels) { _, which -> viewModel.setPeriod(periods[which]) }
            .show()
    }

    private fun submitSearch() {
        val text = binding.searchInput.text?.toString().orEmpty()
        if (jmModule && text.isNotBlank()) {
            val history = container.settings.jmSearchHistory
                .split('\n').map { it.trim() }.filter { it.isNotBlank() && it != text.trim() }
            container.settings.jmSearchHistory =
                (listOf(text.trim()) + history).take(20).joinToString("\n")
        }
        viewModel.submitSearch(text)
        val imm = requireContext().getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(binding.searchInput.windowToken, 0)
        binding.searchInput.clearFocus()
    }

    private fun downloadPost(post: com.jmcomic.android.data.model.Post) {
        viewLifecycleOwner.lifecycleScope.launch {
            var resolved = post
            if (resolved.fileUrl.isBlank() || resolved.images.isEmpty()) {
                resolved = container.repository.detail(resolved)
            }
            if (resolved.fileUrl.isBlank() && resolved.images.isEmpty()) {
                val adapter = container.registry.get(resolved.site)
                if (adapter != null) {
                    binding.root.showSnack(getString(R.string.resolving_download))
                    val content = try {
                        withContext(Dispatchers.IO) { adapter.album(resolved) {} }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        null
                    }
                    if (content != null && content.items.isNotEmpty()) {
                        resolved = resolved.copy(images = content.items)
                    }
                }
            }
            val requests = if (resolved.images.isNotEmpty()) {
                container.enqueueAlbum(resolved, resolved.images)
            } else {
                container.enqueuePost(resolved)
            }
            if (requests.isEmpty()) {
                binding.root.showSnack(getString(R.string.viewer_no_items))
                return@launch
            }
            container.downloads.enqueue(requests)
            binding.root.showSnack(getString(R.string.download_started))
        }
    }

    private fun openLogin() {
        val siteId = viewModel.state.value.siteId
        if (siteId == "jm") {
            val adapter = container.jmAdapter()
            if (adapter?.hasSession() == true) showJmAccount(adapter) else showJmLogin()
        } else {
            val site = container.registry.get(siteId) ?: return
            openWebLogin(siteId, site.baseUrl)
        }
    }

    private fun openWebLogin(siteId: String, url: String) {
        val intent = android.content.Intent(requireContext(), WebLoginActivity::class.java).apply {
            putExtra(WebLoginActivity.EXTRA_SITE_ID, siteId)
            putExtra(WebLoginActivity.EXTRA_URL, url)
        }
        webLoginLauncher.launch(intent)
    }

    private fun showJmLogin() {
        val dialogBinding = DialogJmLoginBinding.inflate(layoutInflater)
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.login)
            .setView(dialogBinding.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.login, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val username = dialogBinding.inputUsername.text?.toString().orEmpty().trim()
                val password = dialogBinding.inputPassword.text?.toString().orEmpty()
                if (username.isEmpty() || password.isEmpty()) {
                    return@setOnClickListener
                }
                dialogBinding.loginProgress.visibility = View.VISIBLE
                viewLifecycleOwner.lifecycleScope.launch {
                    val adapter = container.jmAdapter()
                    if (adapter == null) {
                        dialog.dismiss()
                        return@launch
                    }
                    runCatching { adapter.login(username, password) }
                        .onSuccess { name ->
                            dialog.dismiss()
                            updateJmAccountMenu()
                            viewLifecycleOwner.lifecycleScope.launch {
                                runCatching {
                                    withContext(Dispatchers.IO) {
                                        container.jmAdapter()?.watchList(1)
                                    }
                                }.onSuccess { page ->
                                    page?.posts?.let { posts ->
                                        container.jmLocal.mergeAccountHistory(
                                            posts.map { post ->
                                                com.jmcomic.android.data.JmHistoryEntry(
                                                    albumId = post.id,
                                                    title = post.title,
                                                    author = post.author,
                                                    coverUrl = post.previewUrl,
                                                    updatedAt = 0L,
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                            binding.root.showSnack(getString(R.string.login_success, name))
                        }
                        .onFailure { error ->
                            dialogBinding.loginProgress.visibility = View.GONE
                            binding.root.showSnack("登录失败：${error.message}")
                        }
                }
            }
        }
        dialog.show()
    }

    private fun showJmAccount(adapter: com.jmcomic.android.site.adapters.JmAdapter) {
        val name = container.settings.jmUsername.ifBlank { getString(R.string.jm_account) }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.jm_account)
            .setMessage(getString(R.string.jm_logged_in, name))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.jm_logout) { _, _ ->
                adapter.logout()
                updateJmAccountMenu()
                binding.root.showSnack(getString(R.string.jm_logout_done))
            }
            .show()
    }

    private fun updateJmAccountMenu() {
        binding.toolbar.visibility = if (jmModule || ehModule) View.GONE else View.VISIBLE
        binding.jmTopRow.visibility = if (jmModule || ehModule) View.VISIBLE else View.GONE
        binding.jmHomeTitle.visibility = if (jmModule || ehModule) View.VISIBLE else View.GONE
        binding.jmMenuButton.visibility = if (jmModule) View.VISIBLE else View.GONE
        binding.jmHomeTitle.text = if (ehModule) "EH Viewer" else getString(R.string.jm_viewer_title)
        if (!jmModule && !ehModule) binding.jmContinueCard.visibility = View.GONE
        binding.toolbar.title = when {
            jmModule -> ""
            ehModule -> getString(R.string.tab_eh)
            else -> getString(R.string.tab_gallery)
        }
        binding.siteScroll.visibility = if (jmModule || ehModule) View.GONE else View.VISIBLE
        val menu = binding.toolbar.menu
        menu.findItem(R.id.action_downloads)?.isVisible = !jmModule
        menu.findItem(R.id.action_settings)?.isVisible = !jmModule
        listOf(
            R.id.action_login,
            R.id.action_jm_history,
            R.id.action_jm_favorites,
            R.id.action_jm_random,
            R.id.action_jm_week,
            R.id.action_jm_comments,
            R.id.action_jm_tracking,
            R.id.action_jm_domains,
            R.id.action_jm_ranking,
        ).forEach { id -> menu.findItem(id)?.isVisible = false }
    }

    private fun refreshContinueCard() {
        if (ehModule) {
            val entry = container.ehLocal.lastHistory()
            if (entry == null) {
                binding.jmContinueCard.visibility = View.GONE
                return
            }
            binding.jmContinueCard.visibility = View.VISIBLE
            binding.jmContinueTitle.text = entry.post.displayTitle
            binding.jmContinueSubtitle.text = "第 ${entry.page + 1} 页 / 共 ${entry.total} 页"
            binding.jmContinueCover.setImageDrawable(null)
            if (entry.post.previewUrl.isNotBlank()) {
                container.images.loadThumb(
                    siteId = "eh",
                    item = MediaItem(
                        id = "eh-continue-${entry.post.id}",
                        url = entry.post.previewUrl,
                        previewUrl = entry.post.previewUrl,
                        sampleUrl = entry.post.previewUrl,
                        ext = com.jmcomic.android.core.TextUtils.extFromUrl(entry.post.previewUrl),
                    ),
                    targetPx = 600,
                    isActive = { _binding != null },
                ) { bitmap -> binding.jmContinueCover.setImageBitmap(bitmap) }
            }
            binding.jmContinueCard.setOnClickListener {
                (requireActivity() as MainActivity).openEhAlbumFromHistory(entry.post, entry.page)
            }
            return
        }
        if (!jmModule) {
            binding.jmContinueCard.visibility = View.GONE
            return
        }
        val entry = container.jmLocal.histories().firstOrNull { it.chapterId.isNotBlank() }
        if (entry == null) {
            binding.jmContinueCard.visibility = View.GONE
            return
        }
        binding.jmContinueCard.visibility = View.VISIBLE
        binding.jmContinueTitle.text = entry.title
        binding.jmContinueSubtitle.text = buildString {
            append(entry.chapterName.ifBlank { "第 ${entry.chapterIndex} 话" })
            if (entry.page > 0) append(" · 第 ${entry.page + 1} 页")
        }
        binding.jmContinueCover.setImageDrawable(null)
        if (entry.coverUrl.isNotBlank()) {
            val item = MediaItem(
                id = "continue-${entry.albumId}",
                url = entry.coverUrl,
                previewUrl = entry.coverUrl,
                sampleUrl = entry.coverUrl,
            )
            container.images.loadThumb(
                siteId = "jm",
                item = item,
                targetPx = 240,
                isActive = { _binding != null },
            ) { bitmap -> binding.jmContinueCover.setImageBitmap(bitmap) }
        }
        binding.jmContinueCard.setOnClickListener {
            (requireActivity() as MainActivity).openJmReaderFromHistory(
                albumId = entry.albumId,
                albumTitle = entry.title,
                author = entry.author,
                coverUrl = entry.coverUrl,
                chapterId = entry.chapterId,
                chapterName = entry.chapterName,
                chapterIndex = entry.chapterIndex,
                page = entry.page,
            )
        }
    }

    private fun showEhCategoryDialog() {
        val categories = listOf(
            "Misc" to 1, "Doujinshi" to 2, "Manga" to 4, "Artist CG" to 8,
            "Game CG" to 16, "Western" to 32, "Non-H" to 64,
            "Image Set" to 128, "Cosplay" to 256, "Asian Porn" to 512,
        )
        val selected = container.settings.ehIncludedCategories.split(',')
            .mapNotNull { it.trim().toIntOrNull() }.toSet()
        val checked = BooleanArray(categories.size) { categories[it].second in selected }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.eh_category_filter)
            .setMultiChoiceItems(categories.map { it.first }.toTypedArray(), checked) { _, index, value ->
                checked[index] = value
            }
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.jm_filter_apply) { _, _ ->
                container.settings.ehIncludedCategories = categories
                    .filterIndexed { index, _ -> checked[index] }
                    .joinToString(",") { it.second.toString() }
                viewModel.refresh()
            }
            .show()
    }

    private fun showEhTagDialog() {
        val input = android.widget.EditText(requireContext()).apply {
            hint = getString(R.string.eh_tag_hint)
            setText(container.settings.ehSearchTags)
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.eh_tag_filter)
            .setView(input)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.jm_filter_apply) { _, _ ->
                container.settings.ehSearchTags = input.text?.toString()?.trim().orEmpty()
                viewModel.refresh()
            }
            .show()
    }

    private fun showEhAdvancedDialog() {
        val context = requireContext()
        val settings = container.settings
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(20), context.dp(8), context.dp(20), context.dp(4))
        }
        fun input(hint: String, value: String, numeric: Boolean = false): android.widget.EditText =
            android.widget.EditText(context).apply {
                this.hint = hint
                setText(value)
                inputType = if (numeric) android.text.InputType.TYPE_CLASS_NUMBER
                else android.text.InputType.TYPE_CLASS_TEXT
            }
        val title = input("标题包含", settings.ehAdvancedTitle)
        val tags = input("标签（空格分隔）", settings.ehAdvancedTags)
        val uploader = input("上传者", settings.ehUploader)
        val minPages = input("最少页数", settings.ehMinPages.toString(), true)
        val minRating = input("最低评分 0-5", settings.ehMinRating.toString(), true)
        val use = android.widget.CheckBox(context).apply {
            text = "启用高级搜索"
            isChecked = settings.ehUseAdvanced
        }
        listOf(use, title, tags, uploader, minPages, minRating).forEach { root.addView(it) }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.eh_advanced_search)
            .setView(ScrollView(context).apply { addView(root) })
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.jm_filter_apply) { _, _ ->
                settings.ehUseAdvanced = use.isChecked
                settings.ehAdvancedTitle = title.text?.toString()?.trim().orEmpty()
                settings.ehAdvancedTags = tags.text?.toString()?.trim().orEmpty()
                settings.ehUploader = uploader.text?.toString()?.trim().orEmpty()
                settings.ehMinPages = minPages.text?.toString()?.toIntOrNull() ?: 0
                settings.ehMinRating = minRating.text?.toString()?.toIntOrNull() ?: 0
                viewModel.refresh()
            }
            .show()
    }

    private fun showEhSettingsDialog() {
        val context = requireContext()
        val settings = container.settings
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(20), context.dp(8), context.dp(20), context.dp(4))
        }
        root.addView(TextView(context).apply {
            text = getString(R.string.eh_site)
            textSize = 13f
            setPadding(0, context.dp(6), 0, context.dp(4))
        })
        val siteGroup = RadioGroup(context).apply { orientation = LinearLayout.HORIZONTAL }
        val siteE = android.widget.RadioButton(context).apply { id = View.generateViewId(); text = "E-Hentai" }
        val siteEx = android.widget.RadioButton(context).apply { id = View.generateViewId(); text = "ExHentai" }
        siteGroup.addView(siteE)
        siteGroup.addView(siteEx)
        if (settings.ehSite == "ex") siteEx.isChecked = true else siteE.isChecked = true
        siteGroup.setOnCheckedChangeListener { _, checkedId ->
            settings.ehSite = if (checkedId == siteEx.id) "ex" else "e"
            viewModel.refresh()
        }
        root.addView(siteGroup)
        val ehAdapter = container.registry.get("eh") as? com.jmcomic.android.site.adapters.EhAdapter
        val accountLabel = TextView(context).apply {
            text = when {
                settings.ehAccountName.isNotBlank() -> "账号：${settings.ehAccountName}"
                ehAdapter?.hasSession() == true ->
                    "账号：UID ${ehAdapter.accountId()}（名称检测中…）"
                else -> "未登录"
            }
            textSize = 13f
            setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, context.dp(8), 0, context.dp(4))
        }
        root.addView(accountLabel)
        val login = com.google.android.material.button.MaterialButton(
            context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle,
        ).apply {
            text = getString(R.string.eh_login)
            setOnClickListener {
                startActivity(
                    android.content.Intent(context, WebLoginActivity::class.java)
                        .putExtra(WebLoginActivity.EXTRA_SITE_ID, "eh")
                        .putExtra(WebLoginActivity.EXTRA_URL, "https://forums.e-hentai.org/index.php?act=Login")
                        .putExtra(
                            WebLoginActivity.EXTRA_COOKIE_URL,
                            if (settings.ehSite == "ex") "https://exhentai.org/" else "https://e-hentai.org/",
                        )
                        .putExtra(WebLoginActivity.EXTRA_AUTO_SAVE, false),
                )
            }
        }
        root.addView(login)
        val cookieLogin = com.google.android.material.button.MaterialButton(
            context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle,
        ).apply {
            text = getString(R.string.eh_cookie_login)
            setOnClickListener { showEhCookieLoginDialog() }
        }
        root.addView(cookieLogin)
        val logout = com.google.android.material.button.MaterialButton(
            context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle,
        ).apply {
            text = getString(R.string.eh_logout)
            visibility = if (ehAdapter?.hasSession() == true) View.VISIBLE else View.GONE
            setOnClickListener {
                ehAdapter?.logout()
                settings.ehAccountName = ""
                accountLabel.text = "未登录"
                visibility = View.GONE
                binding.root.showSnack(getString(R.string.eh_logout_done))
                viewModel.refresh()
            }
        }
        root.addView(logout)
        val reader = com.google.android.material.button.MaterialButton(
            context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle,
        ).apply {
            text = getString(R.string.eh_reader_settings)
            setOnClickListener {
                com.jmcomic.android.ui.eh.EhReaderMenuDialog.show(requireContext(), container.settings)
            }
        }
        root.addView(reader)
        if (ehAdapter?.hasSession() == true) {
            viewLifecycleOwner.lifecycleScope.launch {
                val name = withContext(Dispatchers.IO) { ehAdapter.accountName() }
                if (name.isNotBlank()) {
                    settings.ehAccountName = name
                    accountLabel.text = "账号：$name"
                } else if (settings.ehAccountName.isBlank()) {
                    accountLabel.text = "账号：UID ${ehAdapter.accountId()}"
                }
            }
        }
        MaterialAlertDialogBuilder(context)
            .setTitle("EH 设置")
            .setView(root)
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun showEhCookieLoginDialog() {
        val context = requireContext()
        val input = android.widget.EditText(context).apply {
            hint = "粘贴 Cookie：ipb_member_id=...; ipb_pass_hash=...; igneous=..."
            setSingleLine(false)
            minLines = 2
            maxLines = 4
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setTextSize(13f)
        }
        input.setTextIsSelectable(true)
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.eh_cookie_login)
            .setView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(context.dp(20), context.dp(8), context.dp(20), context.dp(4))
                addView(input)
            })
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.eh_cookie_save) { _, _ ->
                val parsed = parseEhCookieLine(input.text?.toString().orEmpty())
                if (parsed["ipb_member_id"].isNullOrBlank() || parsed["ipb_pass_hash"].isNullOrBlank()) {
                    binding.root.showSnack("未识别到 ipb_member_id / ipb_pass_hash，请粘贴完整的 Cookie 行")
                    return@setPositiveButton
                }
                val allowed = setOf("ipb_member_id", "ipb_pass_hash", "igneous", "sk")
                listOf("e-hentai.org", "exhentai.org").forEach { domain ->
                    parsed.forEach { (name, value) ->
                        if (name in allowed) {
                            container.cookies.put("eh", name, value, domain)
                        }
                    }
                }
                binding.root.showSnack(getString(R.string.eh_cookie_saved))
                viewModel.refresh()
            }
            .show()
    }

    /** Accepts a pasted Cookie header / key=value line / JSON-ish line. */
    private fun parseEhCookieLine(raw: String): Map<String, String> {
        val normalized = raw.replace("\r", "")
            .replace("Cookie:", "", ignoreCase = true)
            .replace("\\n", " ")
        val result = linkedMapOf<String, String>()
        val pattern = Regex(
            "\"?(ipb_member_id|ipb_pass_hash|igneous|sk)\"?\\s*[=:]\\s*\"?([^;\\s\"\\\\]+)",
            RegexOption.IGNORE_CASE,
        )
        pattern.findAll(normalized).forEach { match ->
            result[match.groupValues[1]] = match.groupValues[2]
        }
        return result
    }

    private fun showEhReaderSettingsDialog() {
        val context = requireContext()
        val settings = container.settings
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(20), context.dp(8), context.dp(20), context.dp(4))
        }
        fun heading(text: String) {
            root.addView(TextView(context).apply {
                this.text = text
                textSize = 13f
                setPadding(0, context.dp(8), 0, context.dp(2))
            })
        }
        heading(getString(R.string.eh_reader_settings))
        root.addView(TextView(context).apply {
            text = "阅读方向"
            textSize = 13f
            setPadding(0, context.dp(6), 0, 0)
        })
        val direction = RadioGroup(context).apply { orientation = LinearLayout.HORIZONTAL }
        val ltr = android.widget.RadioButton(context).apply { id = View.generateViewId(); text = "从左到右" }
        val rtl = android.widget.RadioButton(context).apply { id = View.generateViewId(); text = "从右到左" }
        direction.addView(ltr); direction.addView(rtl)
        if (settings.ehReadingDirection == "rtl") rtl.isChecked = true else ltr.isChecked = true
        root.addView(direction)
        direction.setOnCheckedChangeListener { _, id ->
            settings.ehReadingDirection = if (id == rtl.id) "rtl" else "ltr"
        }
        heading("屏幕方向")
        val rotation = RadioGroup(context).apply { orientation = LinearLayout.HORIZONTAL }
        val auto = android.widget.RadioButton(context).apply { id = View.generateViewId(); text = "自动" }
        val portrait = android.widget.RadioButton(context).apply { id = View.generateViewId(); text = "竖屏" }
        val landscape = android.widget.RadioButton(context).apply { id = View.generateViewId(); text = "横屏" }
        rotation.addView(auto); rotation.addView(portrait); rotation.addView(landscape)
        when (settings.ehScreenRotation) {
            "portrait" -> portrait.isChecked = true
            "landscape" -> landscape.isChecked = true
            else -> auto.isChecked = true
        }
        root.addView(rotation)
        rotation.setOnCheckedChangeListener { _, id ->
            settings.ehScreenRotation = when (id) {
                portrait.id -> "portrait"
                landscape.id -> "landscape"
                else -> "auto"
            }
        }
        fun switch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
            val sw = com.google.android.material.materialswitch.MaterialSwitch(context).apply {
                text = label
                isChecked = checked
                setOnCheckedChangeListener { _, value -> onChange(value) }
            }
            root.addView(sw)
        }
        switch("防止熄屏", settings.ehKeepScreenOn) { settings.ehKeepScreenOn = it }
        switch("音量键翻页", settings.ehVolumePage) { settings.ehVolumePage = it }
        switch("反向音量键", settings.ehReverseVolume) { settings.ehReverseVolume = it }
        switch("全屏阅读", settings.ehFullscreen) { settings.ehFullscreen = it }
        switch("显示阅读进度", settings.ehShowProgress) { settings.ehShowProgress = it }
        switch("自定义亮度", settings.ehCustomLightness) { settings.ehCustomLightness = it }
        heading("亮度")
        val light = SeekBar(context).apply {
            max = 200
            progress = settings.ehLightness
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) settings.ehLightness = progress
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        root.addView(light)
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.eh_reader_settings)
            .setView(ScrollView(context).apply { addView(root) })
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun buildJmQuickChips() {
        binding.jmQuickChips.removeAllViews()
        val items = when {
            jmModule -> listOf(
                getString(R.string.jm_week) to {
                    startActivity(JmFeedActivity.intent(requireContext(), JmFeedActivity.MODE_WEEK))
                },
                getString(R.string.jm_weekly_serial) to {
                    startActivity(JmFeedActivity.intent(requireContext(), JmFeedActivity.MODE_SERIAL))
                },
                getString(R.string.jm_hot_tags) to { showJmHotTags() },
                getString(R.string.jm_latest_updates) to {
                    startActivity(JmFeedActivity.intent(requireContext(), JmFeedActivity.MODE_LATEST))
                },
                getString(R.string.jm_random) to {
                    startActivity(JmFeedActivity.intent(requireContext(), JmFeedActivity.MODE_RANDOM))
                },
            )
            ehModule -> listOf(
                getString(R.string.eh_category_filter) to { showEhCategoryDialog() },
                getString(R.string.eh_tag_filter) to { showEhTagDialog() },
                getString(R.string.eh_advanced_search) to { showEhAdvancedDialog() },
                getString(R.string.eh_favorites) to {
                    startActivity(android.content.Intent(requireContext(), EhFavoritesActivity::class.java))
                },
                getString(R.string.eh_history) to {
                    startActivity(android.content.Intent(requireContext(), com.jmcomic.android.ui.eh.EhHistoryActivity::class.java))
                },
                getString(R.string.downloads) to {
                    startActivity(android.content.Intent(requireContext(), DownloadsActivity::class.java))
                },
                getString(R.string.eh_settings) to { showEhSettingsDialog() },
                getString(R.string.eh_reader_options) to {
                    com.jmcomic.android.ui.eh.EhReaderMenuDialog.show(requireContext(), container.settings)
                },
            )
            else -> emptyList()
        }
        items.forEach { (label, action) ->
            val chip = Chip(requireContext()).apply {
                text = label
                isCheckable = false
                textSize = 12f
                chipMinHeight = requireContext().dp(32).toFloat()
                chipStrokeWidth = 1f
                chipStrokeColor = ColorStateList.valueOf(
                    ContextCompat.getColor(requireContext(), R.color.divider),
                )
                chipBackgroundColor = ColorStateList.valueOf(
                    ContextCompat.getColor(requireContext(), R.color.surface),
                )
                setTextColor(ContextCompat.getColor(requireContext(), R.color.text_secondary))
            }
            chip.setOnClickListener { action() }
            binding.jmQuickChips.addView(chip)
        }
    }

    private fun showJmHotTags() {
        viewLifecycleOwner.lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    container.jmAdapter()?.hotTags().orEmpty()
                }
            }
            result.onSuccess { tags ->
                if (tags.isEmpty()) {
                    binding.root.showSnack("暂无热标签")
                    return@onSuccess
                }
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.jm_hot_tags)
                    .setItems(tags.toTypedArray()) { _, index ->
                        startActivity(
                            JmFeedActivity.intent(
                                requireContext(),
                                JmFeedActivity.MODE_SEARCH,
                                tags[index],
                            ),
                        )
                    }
                    .setNegativeButton(R.string.close, null)
                    .show()
            }.onFailure { binding.root.showSnack(it.message ?: "热标签加载失败") }
        }
    }

    override fun onDestroyView() {
        binding.recycler.adapter = null
        adapter = null
        _binding = null
        super.onDestroyView()
    }

    companion object {
        const val ARG_MODULE = "module"
        const val MODULE_JM = "jm"
        const val MODULE_GALLERY = "gallery"
        const val MODULE_EH = "eh"
        val COSPLAY_STYLE_SITES = setOf("cosplaytele", "misskon", "hentaicosplay", "everia")

        fun newInstance(module: String): HomeFragment = HomeFragment().apply {
            arguments = Bundle().apply { putString(ARG_MODULE, module) }
        }
    }
}

/** Small helper so we don't need a TextWatcher boilerplate in the fragment. */
private fun ChipGroup.selectedChip(): Chip? = findViewById(checkedChipId)

private fun android.widget.EditText.doAfterTextChangedCompat(action: (String?) -> Unit) {
    addTextChangedListener(object : android.text.TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
            action(s?.toString())
        }
        override fun afterTextChanged(s: android.text.Editable?) = Unit
    })
}
