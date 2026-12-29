package com.jmcomic.android.ui.viewer

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.jmcomic.android.JmApp
import com.jmcomic.android.R
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.databinding.FragmentSingleViewerBinding
import com.jmcomic.android.media.ImageEngine
import com.jmcomic.android.ui.MainActivity
import com.jmcomic.android.ui.common.applyTopMarginInset
import com.jmcomic.android.ui.common.dp
import com.jmcomic.android.ui.common.showSnack
import com.jmcomic.android.ui.home.HomeViewModel
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Large-image viewer for single gallery posts (not albums, not JM). Horizontal
 * paging is handled by ViewPager2, vertical flings are mapped to previous/next,
 * and every page keeps the same pinch-zoom behaviour as the album viewer.
 */
class SinglePostViewerFragment : Fragment() {

    private var _binding: FragmentSingleViewerBinding? = null
    private val binding get() = _binding!!
    private val viewModel: SinglePostViewerViewModel by activityViewModels()
    private val homeViewModel: HomeViewModel by activityViewModels()
    private val container get() = (requireActivity().application as JmApp).container

    private lateinit var posts: MutableList<Post>
    private lateinit var pagerAdapter: SinglePostPagerAdapter
    private var barsVisible = true

    private val videoHost = object : VideoHost {
        override val autoPlay: Boolean get() = container.settings.videoAutoPlay
        override val images: ImageEngine get() = container.images

        override fun headers(siteId: String, url: String): Map<String, String> {
            val adapter = container.registry.get(siteId)
            val headers = container.http.mediaHeaders(
                siteId = siteId,
                url = url,
                referer = adapter?.referer.orEmpty(),
            ).toMutableMap()
            adapter?.mediaHeaders()?.let { headers.putAll(it) }
            return headers
        }

        override suspend fun resolve(siteId: String, item: MediaItem): String {
            val adapter = container.registry.get(siteId) ?: return item.url
            return runCatching { adapter.resolveVideo(item) }.getOrDefault(item.url)
        }

        override fun onControllerVisibility(visible: Boolean) = Unit
    }

    private val pageCallback = object : ViewPager2.OnPageChangeCallback() {
        override fun onPageSelected(position: Int) {
            if (posts.isEmpty()) return
            val index = position.coerceIn(0, posts.lastIndex)
            viewModel.setIndex(index)
            syncHomeProgress(index)
            maybeLoadMore(index)
            pagerAdapter.onPageSelected(index)
            render(index)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        parent: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentSingleViewerBinding.inflate(inflater, parent, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        posts = viewModel.posts.toMutableList()
        if (posts.isEmpty()) {
            requireActivity().supportFragmentManager.popBackStack()
            return
        }
        binding.topBar.applyTopMarginInset(requireContext().dp(8), useCutout = true)
        binding.btnClose.setOnClickListener {
            requireActivity().supportFragmentManager.popBackStack()
        }

        pagerAdapter = SinglePostPagerAdapter(
            posts = posts,
            container = container,
            scope = viewLifecycleOwner.lifecycleScope,
            videoHost = videoHost,
            onTap = { toggleBars() },
            onLongPress = { post, item, index -> confirmDownload(post, item, index) },
        )
        binding.pager.adapter = pagerAdapter
        binding.pager.offscreenPageLimit = 1
        binding.pager.registerOnPageChangeCallback(pageCallback)
        binding.root.onVerticalFling = { delta -> goTo(binding.pager.currentItem + delta) }
        val initial = viewModel.index.coerceIn(0, posts.lastIndex)
        binding.pager.setCurrentItem(initial, false)
        render(initial)
        pagerAdapter.onPageSelected(initial)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                homeViewModel.state.collect { state ->
                    val site = posts.firstOrNull()?.site ?: return@collect
                    if (state.siteId != site) return@collect
                    val known = posts.mapTo(mutableSetOf()) { it.key }
                    val extra = state.posts.filter {
                        it.site == site && it.site != "jm" && !it.isAlbum && it.key !in known
                    }
                    if (extra.isNotEmpty()) {
                        pagerAdapter.append(extra)
                        viewModel.setPosts(posts)
                        render(binding.pager.currentItem)
                    }
                }
            }
        }
    }

    private fun render(index: Int) {
        val post = posts.getOrNull(index) ?: return
        binding.title.text = post.displayTitle
        binding.counter.text = getString(R.string.viewer_counter, index + 1, posts.size)
    }

    private fun goTo(position: Int) {
        val target = position.coerceIn(0, posts.lastIndex)
        if (target == binding.pager.currentItem) return
        binding.pager.setCurrentItem(target, true)
    }

    private fun syncHomeProgress(index: Int) {
        val key = posts.getOrNull(index)?.key ?: return
        val homeIndex = homeViewModel.state.value.posts.indexOfFirst { it.key == key }
        if (homeIndex >= 0) homeViewModel.scrollPosition = homeIndex
    }

    private fun maybeLoadMore(index: Int) {
        val state = homeViewModel.state.value
        if (index < posts.size - 4) return
        if (!state.hasMore || state.loading || state.loadingMore) return
        homeViewModel.loadMore()
    }

    private fun toggleBars() {
        barsVisible = !barsVisible
        binding.topBar.animate().alpha(if (barsVisible) 1f else 0f).setDuration(160)
            .withEndAction {
                binding.topBar.visibility = if (barsVisible) View.VISIBLE else View.GONE
            }.start()
    }

    private fun confirmDownload(post: Post, item: MediaItem, index: Int) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.download_confirm_title)
            .setMessage(R.string.download_confirm_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.download_confirm_action) { _, _ ->
                val request = container.enqueueItem(post, item, index)
                if (request == null) {
                    binding.root.showSnack(getString(R.string.viewer_no_items))
                } else {
                    container.downloads.enqueue(listOf(request), startService = false)
                    binding.root.showSnack(getString(R.string.download_started))
                }
            }
            .show()
    }

    override fun onStart() {
        super.onStart()
        (requireActivity() as MainActivity).apply {
            setViewerActive(true)
            enterImmersive()
        }
    }

    override fun onStop() {
        if (this::pagerAdapter.isInitialized) pagerAdapter.detachAll()
        if (this::posts.isInitialized) syncHomeProgress(binding.pager.currentItem)
        (requireActivity() as MainActivity).apply {
            setViewerActive(false)
            exitImmersive()
        }
        super.onStop()
    }

    override fun onDestroyView() {
        if (this::pagerAdapter.isInitialized) binding.pager.adapter = null
        binding.pager.unregisterOnPageChangeCallback(pageCallback)
        (requireActivity() as MainActivity).setViewerActive(false)
        (requireActivity() as MainActivity).exitImmersive()
        _binding = null
        super.onDestroyView()
    }
}

/**
 * Lazily resolves each post to one media item using the normal adapter detail
 * path, so 16K / anime / booru single posts all share the same viewer.
 */
class SinglePostPagerAdapter(
    private val posts: MutableList<Post>,
    private val container: com.jmcomic.android.AppContainer,
    private val scope: CoroutineScope,
    private val videoHost: VideoHost,
    private val onTap: () -> Unit,
    private val onLongPress: (Post, MediaItem, Int) -> Unit,
) : RecyclerView.Adapter<SinglePostPagerAdapter.Holder>() {

    private val pages = mutableMapOf<Int, ViewerPage>()
    private var currentIndex = 0

    override fun getItemCount(): Int = posts.size

    fun append(extra: List<Post>) {
        if (extra.isEmpty()) return
        val start = posts.size
        posts.addAll(extra)
        notifyItemRangeInserted(start, extra.size)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val containerView = FrameLayout(parent.context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(android.graphics.Color.BLACK)
        }
        return Holder(containerView)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val post = posts[position]
        holder.bind(post, position)
    }

    override fun onViewRecycled(holder: Holder) {
        holder.release()
        super.onViewRecycled(holder)
    }

    fun onPageSelected(index: Int) {
        currentIndex = index
        pages[index]?.attach()
        pages.forEach { (position, page) ->
            if (position != index && page.isVideo) page.detach()
        }
    }

    fun detachAll() {
        pages.values.forEach { it.detach() }
        pages.clear()
    }

    inner class Holder(private val root: FrameLayout) : RecyclerView.ViewHolder(root) {
        private var job: Job? = null
        private var page: ViewerPage? = null
        private var boundKey: String = ""
        private var boundPosition: Int = RecyclerView.NO_POSITION
        private val progress = ProgressBar(root.context).apply {
            layoutParams = FrameLayout.LayoutParams(
                root.context.dp(28),
                root.context.dp(28),
                android.view.Gravity.CENTER,
            )
            indeterminateTintList = android.content.res.ColorStateList.valueOf(
                androidx.core.content.ContextCompat.getColor(root.context, R.color.accent),
            )
        }

        fun bind(post: Post, position: Int) {
            release()
            boundKey = post.key
            boundPosition = position
            root.addView(progress)
            job = scope.launch {
                val detailed = withContext(Dispatchers.IO) {
                    if (post.fileUrl.isBlank()) {
                        container.repository.detail(post)
                    } else {
                        post
                    }
                }
                if (boundKey != post.key) return@launch
                val item = container.registry.get(post.site)
                    ?.singleItemAlbum(detailed)?.items?.firstOrNull()
                if (item == null) {
                    root.removeView(progress)
                    val error = TextView(root.context).apply {
                        text = root.context.getString(R.string.viewer_load_failed)
                        setTextColor(android.graphics.Color.WHITE)
                        gravity = android.view.Gravity.CENTER
                    }
                    root.addView(error, FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        android.view.Gravity.CENTER,
                    ))
                    return@launch
                }
                val viewPage: ViewerPage = if (item.isVideo) {
                    VideoPageView(root.context, videoHost).also {
                        it.onLongPress = { onLongPress(post, item, boundPosition) }
                    }
                } else {
                    ImagePageView(root.context, container.images).also {
                        it.onTap = onTap
                        it.onLongPress = { onLongPress(post, item, boundPosition) }
                    }
                }
                viewPage.bind(post.site, item)
                root.removeView(progress)
                root.addView(
                    viewPage.view,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    ),
                )
                page = viewPage
                if (boundPosition == RecyclerView.NO_POSITION) return@launch
                pages[boundPosition] = viewPage
                if (boundPosition == currentIndex) viewPage.attach()
            }
        }

        fun release() {
            boundKey = ""
            boundPosition = RecyclerView.NO_POSITION
            job?.cancel()
            job = null
            page?.detach()
            page = null
            root.removeAllViews()
        }
    }
}
