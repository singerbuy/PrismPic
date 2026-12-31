package com.jmcomic.android.ui.viewer

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.PopupMenu
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.jmcomic.android.JmApp
import com.jmcomic.android.R
import com.jmcomic.android.core.Logx
import com.jmcomic.android.core.VerificationBus
import com.jmcomic.android.data.HistoryWriteGate
import com.jmcomic.android.data.LocalStoreIo
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.databinding.FragmentViewerBinding
import com.jmcomic.android.media.ImageEngine
import com.jmcomic.android.ui.MainActivity
import com.jmcomic.android.ui.album.AlbumViewModel
import com.jmcomic.android.ui.common.applyBottomMarginInset
import com.jmcomic.android.ui.common.applyTopMarginInset
import com.jmcomic.android.ui.common.dp
import com.jmcomic.android.ui.common.showSnack
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

/**
 * Layer 3: full-bleed immersive viewer. One pager for images/videos, chrome and
 * thumbnail strip that auto-hide, and strict player release on page switch.
 */
class ViewerFragment : Fragment() {

    private var _binding: FragmentViewerBinding? = null
    private val binding get() = _binding!!

    private val albumViewModel: AlbumViewModel by activityViewModels()
    private val container get() = (requireActivity().application as JmApp).container

    private lateinit var pagerAdapter: ViewerPagerAdapter
    private lateinit var thumbAdapter: ThumbStripAdapter

    private var items: List<MediaItem> = emptyList()
    private var siteId: String = ""
    private var chromeVisible = true
    private var stripVisible = true

    private val handler = Handler(Looper.getMainLooper())
    private val hideRunnable = Runnable { hideChrome() }
    private val historyGate = HistoryWriteGate()

    private val pageCallback = object : ViewPager2.OnPageChangeCallback() {
        override fun onPageSelected(position: Int) {
            val fromSwipe = binding.pager.scrollState != ViewPager2.SCROLL_STATE_IDLE
            onPageChanged(position, fromSwipe)
        }

        override fun onPageScrollStateChanged(state: Int) {
            if (state == ViewPager2.SCROLL_STATE_DRAGGING) {
                hideStrip()
            }
        }
    }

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

        override fun onControllerVisibility(visible: Boolean) {
            if (visible) showChrome(schedule = true, showStrip = false) else scheduleHide()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        parent: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentViewerBinding.inflate(inflater, parent, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val post = albumViewModel.state.value.post
        siteId = post?.site.orEmpty()
        items = albumViewModel.state.value.items
        if (post == null || items.isEmpty()) {
            requireActivity().supportFragmentManager.popBackStack()
            return
        }

        binding.topBar.applyTopMarginInset(requireContext().dp(8), useCutout = true)
        binding.bottomBar.applyBottomMarginInset(0)
        binding.btnBack.setOnClickListener {
            requireActivity().supportFragmentManager.popBackStack()
        }
        binding.btnDownload.setOnClickListener { downloadCurrent() }
        binding.btnMore.setOnClickListener { showMoreMenu() }

        val initial = albumViewModel.state.value.currentIndex.coerceIn(0, items.lastIndex)
        if (post.site == "eh") {
            saveEhHistory(post, initial, items.size, force = true)
        }
        pagerAdapter = ViewerPagerAdapter(
            siteId = post.site,
            items = items,
            images = container.images,
            videoHost = videoHost,
            onTap = { toggleChrome() },
            onLongPress = { confirmDownloadCurrent() },
        )
        binding.pager.adapter = pagerAdapter
        if (post.site == "eh") {
            binding.pager.layoutDirection = if (container.settings.ehReadingDirection == "rtl") {
                View.LAYOUT_DIRECTION_RTL
            } else {
                View.LAYOUT_DIRECTION_LTR
            }
        }
        binding.pager.offscreenPageLimit = container.settings.preloadCount.coerceAtLeast(1)
        binding.pager.registerOnPageChangeCallback(pageCallback)

        thumbAdapter = ThumbStripAdapter(post.site, container.images) { index ->
            if (index in items.indices) {
                binding.pager.setCurrentItem(index, false)
                albumViewModel.setCurrent(index)
            }
        }
        binding.thumbStrip.layoutManager = LinearLayoutManager(
            requireContext(),
            LinearLayoutManager.HORIZONTAL,
            false,
        )
        binding.thumbStrip.adapter = thumbAdapter
        thumbAdapter.submitList(items)
        thumbAdapter.selectedIndex = initial
        binding.thumbStrip.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: android.view.MotionEvent): Boolean {
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> showChrome(schedule = false)
                    android.view.MotionEvent.ACTION_UP,
                    android.view.MotionEvent.ACTION_CANCEL -> scheduleHide()
                }
                return false
            }
        })

        binding.pager.setCurrentItem(initial, false)
        onPageChanged(initial, fromSwipe = false)
        binding.thumbStrip.post { scrollThumbTo(initial, smooth = false) }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                albumViewModel.state.collect { state ->
                    if (state.items.isNotEmpty() && state.items != items && state.items.size > items.size) {
                        // Chapters finished resolving while the viewer was open:
                        // grow the existing adapter in place so already-loaded
                        // pages and bitmaps are kept instead of rebuilt.
                        items = state.items
                        thumbAdapter.submitList(items)
                        pagerAdapter.updateItems(items)
                        val index = binding.pager.currentItem.coerceIn(0, items.lastIndex)
                        if (binding.pager.currentItem != index) {
                            binding.pager.setCurrentItem(index, false)
                        }
                        thumbAdapter.selectedIndex = index
                        onPageChanged(index, fromSwipe = false)
                    }
                }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                VerificationBus.verified.collect { siteId ->
                    if (siteId == post.site && this@ViewerFragment::pagerAdapter.isInitialized) {
                        pagerAdapter.retry(binding.pager.currentItem)
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val activity = requireActivity() as MainActivity
        val settings = container.settings
        val ehRead = siteId == "eh"
        activity.setViewerActive(!ehRead || settings.ehFullscreen)
        if (!ehRead || settings.ehFullscreen) activity.enterImmersive() else activity.exitImmersive()
        if (ehRead) {
            binding.root.keepScreenOn = settings.ehKeepScreenOn
            requireActivity().requestedOrientation = when (settings.ehScreenRotation) {
                "portrait" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                "landscape" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
            val attrs = requireActivity().window.attributes
            attrs.screenBrightness = if (settings.ehCustomLightness) {
                (settings.ehLightness / 100f).coerceIn(0f, 1f)
            } else {
                android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
            requireActivity().window.attributes = attrs
        }
        // Enter with the chrome hidden; a single tap reveals the top bar and
        // (for images) the bottom thumbnail strip.
        showChrome(schedule = true, showStrip = false)
    }

    override fun onStop() {
        handler.removeCallbacks(hideRunnable)
        if (this::pagerAdapter.isInitialized) pagerAdapter.pauseAll()
        if (_binding != null && items.isNotEmpty()) {
            val index = binding.pager.currentItem.coerceIn(0, items.lastIndex)
            albumViewModel.state.value.post?.takeIf { it.site == "eh" }?.let { target ->
                saveEhHistory(target, index, items.size, force = true)
            }
        }
        val activity = requireActivity() as MainActivity
        activity.setViewerActive(false)
        activity.exitImmersive()
        super.onStop()
    }

    private fun saveEhHistory(post: Post, index: Int, total: Int, force: Boolean = false) {
        if (post.site != "eh") return
        if (!historyGate.shouldWrite("${post.id}:$index", force = force)) return
        LocalStoreIo.run { container.ehLocal.saveHistory(post, index, total) }
        if (force && !LocalStoreIo.flushBlocking()) {
            Logx.e("ViewerFragment", "force history save flush timed out")
        }
    }

    private fun onPageChanged(position: Int, fromSwipe: Boolean = false) {
        if (items.isEmpty()) return
        val index = position.coerceIn(0, items.lastIndex)
        val item = items.getOrNull(index) ?: return
        albumViewModel.setCurrent(index)
        val total = items.size
        albumViewModel.state.value.post?.takeIf { it.site == "eh" }?.let { target ->
            saveEhHistory(target, index, total)
        }
        pagerAdapter.onPageSelected(index)
        thumbAdapter.selectedIndex = index
        scrollThumbTo(index, smooth = true)
        render(index)
        if (!fromSwipe) {
            showChrome(schedule = true, showStrip = !item.isVideo)
        }
    }

    private fun render(index: Int) {
        val post = albumViewModel.state.value.post ?: return
        val item = items.getOrNull(index) ?: return
        val siteName = container.registry.get(post.site)?.name ?: post.site
        binding.title.text = post.title.ifBlank { post.displayTitle }
        binding.subtitle.text = buildList {
            add(siteName)
            if (item.chapter.isNotBlank()) add(item.chapter)
            add(if (item.isVideo) getString(R.string.video) else getString(R.string.image))
            if (item.width > 0 && item.height > 0) add("${item.width}×${item.height}")
        }.joinToString(" · ")
        binding.counter.text = getString(R.string.viewer_counter, index + 1, items.size)
    }

    private fun scrollThumbTo(index: Int, smooth: Boolean) {
        val manager = binding.thumbStrip.layoutManager as? LinearLayoutManager ?: return
        val first = manager.findFirstVisibleItemPosition()
        val last = manager.findLastVisibleItemPosition()
        if (first != RecyclerView.NO_POSITION && index in first..last) return
        if (smooth) {
            binding.thumbStrip.smoothScrollToPosition(index)
        } else {
            val thumb = resources.getDimensionPixelSize(R.dimen.viewer_thumb_size) + requireContext().dp(12)
            val offset = ((binding.thumbStrip.width - thumb) / 2).coerceAtLeast(0)
            manager.scrollToPositionWithOffset(index, offset)
        }
    }

    // -- chrome ----------------------------------------------------------
    private fun toggleChrome() {
        val video = currentItem()?.isVideo == true
        if (video) {
            if (chromeVisible) hideChrome() else showChrome(schedule = true, showStrip = false)
        } else if (chromeVisible && stripVisible) {
            hideChrome()
        } else {
            showChrome(schedule = true, showStrip = true)
        }
    }

    private fun showChrome(schedule: Boolean, showStrip: Boolean = true) {
        if (_binding == null) return
        handler.removeCallbacks(hideRunnable)
        val wasHidden = !chromeVisible
        chromeVisible = true
        binding.topBar.visibility = View.VISIBLE
        if (wasHidden) {
            binding.topBar.alpha = 0f
        }
        binding.topBar.animate().alpha(1f).setDuration(160).start()
        stripVisible = showStrip
        if (showStrip) {
            binding.bottomBar.visibility = View.VISIBLE
            binding.bottomBar.alpha = 1f
        } else {
            binding.bottomBar.visibility = View.GONE
        }
        if (schedule) {
            handler.postDelayed(hideRunnable, container.settings.viewerChromeAutoHideMs.toLong())
        }
    }

    private fun scheduleHide() {
        if (_binding == null) return
        handler.removeCallbacks(hideRunnable)
        handler.postDelayed(hideRunnable, container.settings.viewerChromeAutoHideMs.toLong())
    }

    private fun hideChrome() {
        if (_binding == null || !chromeVisible) return
        chromeVisible = false
        stripVisible = false
        binding.bottomBar.visibility = View.GONE
        binding.topBar.animate().alpha(0f).setDuration(180).withEndAction {
            if (!chromeVisible) binding.topBar.visibility = View.GONE
        }.start()
    }

    private fun hideStrip() {
        stripVisible = false
        binding.bottomBar.visibility = View.GONE
    }

    // -- actions ---------------------------------------------------------
    private fun currentItem(): MediaItem? = items.getOrNull(binding.pager.currentItem)

    private fun confirmDownloadCurrent() {
        if (currentItem() == null) return
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.download_confirm_title)
            .setMessage(R.string.download_confirm_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.download_confirm_action) { _, _ -> downloadCurrent(startService = false) }
            .show()
    }

    private fun downloadCurrent(startService: Boolean = true) {
        val post = albumViewModel.state.value.post ?: return
        val index = binding.pager.currentItem
        val item = items.getOrNull(index) ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val adapter = container.registry.get(post.site)
            val resolved = if (item.embedUrl.isNotBlank()) {
                try {
                    adapter?.resolveVideo(item) ?: item.url
                } catch (cancel: kotlinx.coroutines.CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    item.url
                }
            } else {
                item.url
            }
            if (resolved.contains(".m3u8", ignoreCase = true)) {
                binding.root.showSnack("HLS 视频暂不支持直接下载")
                return@launch
            }
            val request = container.enqueueItem(post, item.copy(url = resolved), index)
            if (request == null) {
                binding.root.showSnack(getString(R.string.viewer_no_items))
                return@launch
            }
            container.downloads.enqueue(listOf(request), startService = startService)
            binding.root.showSnack(getString(R.string.download_started))
        }
    }

    private fun openOriginal() {
        val item = currentItem() ?: return
        val url = item.embedUrl.ifBlank { item.url }
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { binding.root.showSnack(getString(R.string.open_browser)) }
    }

    private fun showMoreMenu() {
        val popup = PopupMenu(requireContext(), binding.btnMore)
        popup.menuInflater.inflate(R.menu.menu_viewer, popup.menu)
        popup.menu.findItem(R.id.action_viewer_eh_settings)?.isVisible = siteId == "eh"
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_viewer_download -> {
                    downloadCurrent()
                    true
                }
                R.id.action_viewer_original -> {
                    openOriginal()
                    true
                }
                R.id.action_viewer_eh_settings -> {
                    com.jmcomic.android.ui.eh.EhReaderSettingsDialog.show(requireContext(), container.settings)
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    /** Volume-key page turning for the EH reader. */
    fun ehPageBy(delta: Int) {
        if (items.isEmpty()) return
        val target = (binding.pager.currentItem + delta).coerceIn(0, items.lastIndex)
        binding.pager.setCurrentItem(target, true)
    }

    override fun onDestroyView() {
        handler.removeCallbacks(hideRunnable)
        if (_binding != null && items.isNotEmpty()) {
            val index = binding.pager.currentItem.coerceIn(0, items.lastIndex)
            albumViewModel.state.value.post?.takeIf { it.site == "eh" }?.let { target ->
                saveEhHistory(target, index, items.size, force = true)
            }
        }
        if (this::pagerAdapter.isInitialized) pagerAdapter.detachAll()
        if (this::thumbAdapter.isInitialized) binding.thumbStrip.adapter = null
        binding.pager.unregisterOnPageChangeCallback(pageCallback)
        binding.pager.adapter = null
        (requireActivity() as MainActivity).setViewerActive(false)
        (requireActivity() as MainActivity).exitImmersive()
        if (siteId == "eh") {
            val activity = requireActivity()
            activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            val attrs = activity.window.attributes
            attrs.screenBrightness = android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            activity.window.attributes = attrs
        }
        _binding = null
        super.onDestroyView()
    }
}
