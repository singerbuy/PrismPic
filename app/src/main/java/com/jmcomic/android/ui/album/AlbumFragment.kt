package com.jmcomic.android.ui.album

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import com.jmcomic.android.JmApp
import com.jmcomic.android.R
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.databinding.FragmentAlbumBinding
import com.jmcomic.android.ui.MainActivity
import com.jmcomic.android.ui.common.applyBottomInset
import com.jmcomic.android.ui.common.applyTopInset
import com.jmcomic.android.ui.common.dp
import com.jmcomic.android.ui.common.dpf
import com.jmcomic.android.ui.common.showSnack
import com.jmcomic.android.ui.common.tintMenuIcons
import kotlinx.coroutines.launch

/** Layer 2: pure adaptive grid of the album's images and videos. */
class AlbumFragment : Fragment() {

    private var _binding: FragmentAlbumBinding? = null
    private val binding get() = _binding!!

    private val viewModel: AlbumViewModel by activityViewModels()
    private lateinit var adapter: MediaGridAdapter
    private var scrolledToCurrent = false
    private var lastError: String? = null
    private var infoVisible = true
    private var hideAccumulatedDy = 0

    private val container get() = (requireActivity().application as JmApp).container

    override fun onCreateView(
        inflater: LayoutInflater,
        parent: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentAlbumBinding.inflate(inflater, parent, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val post = viewModel.state.value.post
        if (post == null) {
            requireActivity().supportFragmentManager.popBackStack()
            return
        }

        binding.root.applyTopInset()
        binding.toolbar.setNavigationOnClickListener {
            requireActivity().supportFragmentManager.popBackStack()
        }
        binding.toolbar.inflateMenu(R.menu.menu_album)
        binding.toolbar.tintMenuIcons(R.color.text_primary)
        val ehFavoriteItem = binding.toolbar.menu.findItem(R.id.action_eh_favorite)
        val isEh = post.site == "eh" ||
            post.pageUrl.contains("e-hentai.org") || post.pageUrl.contains("exhentai.org")
        ehFavoriteItem?.isVisible = isEh
        if (isEh) {
            ehFavoriteItem?.setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS)
            updateEhFavoriteIcon(post)
        }
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_download_album -> {
                    downloadAll()
                    true
                }
                R.id.action_open_browser -> {
                    openBrowser(post)
                    true
                }
                R.id.action_reload_album -> {
                    viewModel.reload()
                    true
                }
                R.id.action_eh_favorite -> {
                    toggleEhFavorite(post)
                    true
                }
                else -> false
            }
        }
        binding.toolbar.title = post.displayTitle
        binding.toolbar.subtitle = subtitle(post, 0)

        adapter = MediaGridAdapter(
            siteId = post.site,
            images = container.images,
            onClick = { index ->
                viewModel.setCurrent(index)
                val main = requireActivity() as MainActivity
                if (post.site == "eh") main.openEhReader(index) else main.openViewer(index)
            },
        )
        binding.recycler.layoutManager = GridLayoutManager(requireContext(), DETAIL_COLUMNS)
        binding.recycler.adapter = adapter
        binding.recycler.applyBottomInset(extra = requireContext().dp(8))
        binding.recycler.addOnScrollListener(object : androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: androidx.recyclerview.widget.RecyclerView, dx: Int, dy: Int) {
                if (dy > 0) {
                    hideAccumulatedDy += dy
                    if (hideAccumulatedDy >= 24 && infoVisible) setInfoVisible(false)
                } else if (dy < 0) {
                    hideAccumulatedDy = 0
                    if (!infoVisible) setInfoVisible(true)
                }
                if (!recyclerView.canScrollVertically(-1)) {
                    hideAccumulatedDy = 0
                    if (!infoVisible) setInfoVisible(true)
                }
            }
        })
        binding.refresh.setColorSchemeColors(ContextCompat.getColor(requireContext(), R.color.accent))
        binding.refresh.setOnRefreshListener { viewModel.reload() }
        binding.emptyView.visibility = View.GONE

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { state ->
                    adapter.selectedIndex = state.currentIndex
                    adapter.submitList(state.items)
                    binding.toolbar.subtitle = subtitle(post, state.items.size)
                    binding.progressText.text = state.progressLabel
                    binding.progressRow.visibility =
                        if (infoVisible && (state.loading || !state.complete)) View.VISIBLE else View.GONE
                    binding.progress.visibility =
                        if (state.loading && state.items.isEmpty()) View.VISIBLE else View.GONE
                    binding.refresh.isRefreshing = state.loading && state.items.isNotEmpty()
                    val empty = !state.loading && state.items.isEmpty()
                    binding.emptyView.visibility = if (empty) View.VISIBLE else View.GONE
                    if (empty) {
                        binding.emptyTitle.text = if (state.error != null) "解析失败" else getString(R.string.empty_album)
                        binding.emptyHint.text = state.error ?: getString(R.string.empty_album_hint)
                    }
                    if (!state.error.isNullOrBlank() && state.error != lastError) {
                        lastError = state.error
                        binding.root.showSnack(state.error!!)
                    }
                    if (state.items.isNotEmpty() && !scrolledToCurrent) {
                        scrolledToCurrent = true
                        binding.recycler.post { scrollToCurrent() }
                    }
                }
            }
        }
    }

    private fun updateEhFavoriteIcon(post: com.jmcomic.android.data.model.Post) {
        val item = binding.toolbar.menu.findItem(R.id.action_eh_favorite) ?: return
        val favorite = container.ehLocal.isFavorite(post.id)
        item.setIcon(if (favorite) R.drawable.ic_star else R.drawable.ic_star_border)
        item.icon?.mutate()?.let { drawable ->
            androidx.core.graphics.drawable.DrawableCompat.setTint(
                drawable,
                androidx.core.content.ContextCompat.getColor(requireContext(), R.color.accent),
            )
        }
        item.title = getString(if (favorite) R.string.jm_unfavorite else R.string.jm_favorite)
    }

    private fun toggleEhFavorite(post: com.jmcomic.android.data.model.Post) {
        val added = container.ehLocal.toggle(post)
        updateEhFavoriteIcon(post)
        binding.root.showSnack(
            getString(if (added) R.string.jm_favorite_added else R.string.jm_favorite_removed),
        )
    }

    override fun onResume() {
        super.onResume()
        if (this::adapter.isInitialized) {
            adapter.selectedIndex = viewModel.state.value.currentIndex
            binding.recycler.post { scrollToCurrent() }
        }
    }

    private fun scrollToCurrent() {
        val index = viewModel.state.value.currentIndex
        if (index < 0) return
        val manager = binding.recycler.layoutManager as? GridLayoutManager
        val first = manager?.findFirstVisibleItemPosition() ?: -1
        val last = manager?.findLastVisibleItemPosition() ?: -1
        if (index < first || index > last) {
            binding.recycler.scrollToPosition(index)
        }
    }

    private fun setInfoVisible(show: Boolean) {
        if (infoVisible == show) return
        infoVisible = show
        val info = binding.progressRow
        val shift = -requireContext().dpf(16f)
        info.animate().cancel()
        if (show) {
            if (viewModel.state.value.loading || !viewModel.state.value.complete) {
                info.visibility = View.VISIBLE
                info.alpha = 0f
                info.translationY = shift
                info.animate().alpha(1f).translationY(0f).setDuration(160).start()
            }
        } else {
            info.animate().alpha(0f).translationY(shift).setDuration(140)
                .withEndAction { if (!infoVisible) info.visibility = View.GONE }
                .start()
        }
    }

    private fun subtitle(post: Post, count: Int): String {
        val siteName = container.registry.get(post.site)?.name ?: post.site
        val size = if (count > 0) count else post.albumSize
        val chapters = post.extra["chapter_count"]?.toIntOrNull() ?: 0
        return buildString {
            append(siteName)
            append(" · ")
            append("$size 项")
            if (chapters > 1) append(" · $chapters 章")
        }
    }

    private fun downloadAll() {
        val post = viewModel.state.value.post ?: return
        val items = viewModel.state.value.items
        if (items.isEmpty()) {
            binding.root.showSnack(getString(R.string.viewer_no_items))
            return
        }
        val requests = container.enqueueAlbum(post, items)
        container.downloads.enqueue(requests)
        binding.root.showSnack(getString(R.string.download_started))
    }

    private fun openBrowser(post: Post) {
        val url = post.pageUrl.ifBlank { "https://${post.site}" }
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            binding.root.showSnack(getString(R.string.open_browser))
        }
    }

    override fun onDestroyView() {
        binding.recycler.adapter = null
        _binding = null
        super.onDestroyView()
    }

    private companion object {
        const val DETAIL_COLUMNS = 4
    }
}
