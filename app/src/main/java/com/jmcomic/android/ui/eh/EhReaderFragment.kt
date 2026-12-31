package com.jmcomic.android.ui.eh

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.SeekBar
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.jmcomic.android.R
import com.jmcomic.android.core.Logx
import com.jmcomic.android.data.HistoryWriteGate
import com.jmcomic.android.data.LocalStoreIo
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.databinding.FragmentEhReaderBinding
import com.jmcomic.android.media.ImageEngine
import com.jmcomic.android.ui.MainActivity
import com.jmcomic.android.ui.album.AlbumViewModel
import com.jmcomic.android.ui.common.applyBottomInset
import com.jmcomic.android.ui.common.applyTopInset
import com.jmcomic.android.ui.common.dp
import com.jmcomic.android.ui.viewer.VideoHost
import com.jmcomic.android.ui.viewer.ViewerPagerAdapter
import kotlinx.coroutines.launch

/**
 * EH dedicated reader modelled on EhViewer's GalleryActivity:
 * black full-screen pager, clock/progress/battery header, reversible page
 * slider, auto-transfer button and the native "菜单" dialog from
 * dialog_gallery_menu.xml. Reads the same Settings keys as EhViewer.
 */
class EhReaderFragment : Fragment() {
    private var _binding: FragmentEhReaderBinding? = null
    private val binding get() = _binding!!
    private val albumViewModel: AlbumViewModel by activityViewModels()
    private val container get() = (requireActivity().application as com.jmcomic.android.JmApp).container

    private lateinit var pagerAdapter: ViewerPagerAdapter
    private var items: List<MediaItem> = emptyList()
    private var post: Post? = null
    private var currentIndex = 0
    private var autoRunning = false
    private var sliderShown = false
    private var pendingInitialIndex = -1
    private val handler = Handler(Looper.getMainLooper())
    private val historyGate = HistoryWriteGate()
    private val autoRunnable = object : Runnable {
        override fun run() {
            if (!autoRunning || _binding == null) return
            if (currentIndex < items.lastIndex) {
                binding.pager.setCurrentItem(currentIndex + 1, true)
                handler.postDelayed(this, container.settings.ehAutoTransferTime * 1000L)
            } else {
                stopAuto()
            }
        }
    }
    private val settings get() = container.settings

    private val videoHost = object : VideoHost {
        override val autoPlay: Boolean get() = false
        override val images: ImageEngine get() = container.images
        override fun headers(siteId: String, url: String): Map<String, String> =
            container.registry.get(siteId)?.let { adapter ->
                container.http.mediaHeaders(siteId, url, adapter.referer) + adapter.mediaHeaders()
            } ?: emptyMap()
        override suspend fun resolve(siteId: String, item: MediaItem): String = item.url
        override fun onControllerVisibility(visible: Boolean) = Unit
    }

    private val pageCallback = object : ViewPager2.OnPageChangeCallback() {
        override fun onPageSelected(position: Int) {
            // ViewPager2 may report page 0 while its first layout is in flight.
            // Keep the entry page requested by the preview/history caller.
            if (pendingInitialIndex >= 0) {
                if (position != pendingInitialIndex) {
                    binding.pager.setCurrentItem(pendingInitialIndex, false)
                    return
                }
                pendingInitialIndex = -1
            }
            currentIndex = position.coerceIn(0, (items.size - 1).coerceAtLeast(0))
            updateIndicators()
            val page = currentIndex
            val total = items.size
            post?.takeIf { it.site == "eh" }?.let { target ->
                saveHistory(target, page, total)
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentEhReaderBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        post = albumViewModel.state.value.post
        items = albumViewModel.state.value.items
        val post = post
        if (post == null || items.isEmpty()) {
            requireActivity().supportFragmentManager.popBackStack()
            return
        }
        binding.root.applyTopInset()
        binding.seekBarPanelWrap.applyBottomInset()
        currentIndex = albumViewModel.state.value.currentIndex.coerceIn(0, items.lastIndex)
        pendingInitialIndex = currentIndex
        val page = currentIndex
        val total = items.size
        post.takeIf { it.site == "eh" }?.let { target ->
            saveHistory(target, page, total, force = true)
        }
        pagerAdapter = ViewerPagerAdapter(
            siteId = post.site,
            items = items,
            images = container.images,
            videoHost = videoHost,
            onTap = { },
            onLongPress = { showPageMenu() },
            onTapAt = { x, y -> handleTap(x, y) },
        )
        binding.pager.adapter = pagerAdapter
        binding.pager.offscreenPageLimit = 1
        binding.pager.setCurrentItem(currentIndex, false)
        binding.pager.registerOnPageChangeCallback(pageCallback)
        binding.pager.post {
            if (_binding != null) binding.pager.setCurrentItem(currentIndex, false)
        }
        binding.seekBar.max = (items.size - 1).coerceAtLeast(0)
        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser && progress != currentIndex) {
                    binding.pager.setCurrentItem(progress.coerceIn(0, items.lastIndex), false)
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        binding.autoTransfer.setOnClickListener { toggleAuto() }
        binding.progress.setOnClickListener { showMenu() }
        binding.root.post { applySettings() }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                albumViewModel.state.collect { state ->
                    if (state.items.isNotEmpty() && state.items.size != items.size) {
                        items = state.items
                        pagerAdapter.updateItems(items)
                        binding.seekBar.max = (items.size - 1).coerceAtLeast(0)
                        updateIndicators()
                        val page = currentIndex
                        val total = items.size
                        post.takeIf { it.site == "eh" }?.let { target ->
                            saveHistory(target, page, total, force = true)
                        }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (_binding == null) return
        val activity = requireActivity() as MainActivity
        activity.setViewerActive(settings.ehFullscreen)
        if (settings.ehFullscreen) activity.enterImmersive() else activity.exitImmersive()
        applyWindowSettings()
    }

    override fun onStop() {
        handler.removeCallbacks(autoRunnable)
        autoRunning = false
        if (_binding != null) binding.autoTransfer.setImageResource(R.drawable.ic_eh_play)
        if (this::pagerAdapter.isInitialized) pagerAdapter.pauseAll()
        if (_binding != null && items.isNotEmpty()) {
            val page = binding.pager.currentItem.coerceIn(0, items.lastIndex)
            post?.takeIf { it.site == "eh" }?.let { target ->
                saveHistory(target, page, items.size, force = true)
            }
        }
        val activity = requireActivity() as MainActivity
        activity.setViewerActive(false)
        activity.exitImmersive()
        resetWindowSettings()
        super.onStop()
    }

    override fun onDestroyView() {
        handler.removeCallbacks(autoRunnable)
        if (_binding != null && items.isNotEmpty()) {
            val page = binding.pager.currentItem.coerceIn(0, items.lastIndex)
            post?.takeIf { it.site == "eh" }?.let { target ->
                saveHistory(target, page, items.size, force = true)
            }
        }
        if (this::pagerAdapter.isInitialized) pagerAdapter.detachAll()
        binding.pager.unregisterOnPageChangeCallback(pageCallback)
        binding.pager.adapter = null
        _binding = null
        super.onDestroyView()
    }

    private fun saveHistory(post: Post, page: Int, total: Int, force: Boolean = false) {
        if (post.site != "eh") return
        if (!historyGate.shouldWrite("${post.id}:$page", force = force)) return
        LocalStoreIo.run { container.ehLocal.saveHistory(post, page, total) }
        if (force && !LocalStoreIo.flushBlocking()) {
            Logx.e("EhReaderFragment", "force history save flush timed out")
        }
    }

    private fun applySettings() {
        if (_binding == null) return
        val activity = requireActivity() as MainActivity
        val direction = settings.ehReadingDirection
        val vertical = direction == "ttb"
        binding.pager.orientation = if (vertical) ViewPager2.ORIENTATION_VERTICAL else ViewPager2.ORIENTATION_HORIZONTAL
        binding.pager.layoutDirection =
            if (direction == "rtl") View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        binding.pager.setCurrentItem(currentIndex, false)
        pagerAdapter.setDisplayOptions(settings.ehPageScaling, settings.ehStartPosition)
        val gap = if (settings.ehShowPageInterval) requireContext().dp(8) else 0
        binding.pager.setPadding(
            if (vertical) 0 else gap,
            if (vertical) gap else 0,
            if (vertical) 0 else gap,
            if (vertical) gap else 0,
        )
        binding.pager.clipToPadding = settings.ehShowPageInterval
        activity.setViewerActive(settings.ehFullscreen)
        if (settings.ehFullscreen) activity.enterImmersive() else activity.exitImmersive()
        applyWindowSettings()
        updateIndicators()
        if (!settings.ehVolumePage && autoRunning) stopAuto()
    }

    private fun applyWindowSettings() {
        if (_binding == null) return
        val activity = requireActivity()
        binding.root.keepScreenOn = settings.ehKeepScreenOn
        activity.requestedOrientation = when (settings.ehScreenRotation) {
            "portrait" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            "landscape" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            "sensor" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR
            else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        val attrs = activity.window.attributes
        attrs.screenBrightness = if (settings.ehCustomLightness) {
            (settings.ehLightness / 100f).coerceIn(0f, 1f)
        } else {
            WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        attrs.preferredRefreshRate = if (settings.ehRefreshRate > 0) {
            settings.ehRefreshRate.toFloat()
        } else if (settings.ehRefreshRate == -1) {
            120f
        } else {
            0f
        }
        activity.window.attributes = attrs
    }

    private fun resetWindowSettings() {
        if (_binding == null) return
        runCatching {
            val activity = requireActivity()
            activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            val attrs = activity.window.attributes
            attrs.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            attrs.preferredRefreshRate = 0f
            activity.window.attributes = attrs
        }
    }

    private fun updateIndicators() {
        if (_binding == null) return
        val total = items.size
        binding.progress.text = "${currentIndex + 1} / $total"
        binding.left.text = "${currentIndex + 1}"
        binding.right.text = "$total"
        binding.seekBar.progress = currentIndex
        binding.clock.visibility = if (settings.ehShowClock) View.VISIBLE else View.GONE
        binding.progress.visibility = if (settings.ehShowProgress) View.VISIBLE else View.GONE
        binding.battery.visibility = if (settings.ehShowBattery) View.VISIBLE else View.GONE
        binding.battery.text = batteryText()
        binding.galleryHeader.visibility =
            if (settings.ehShowClock || settings.ehShowProgress || settings.ehShowBattery) View.VISIBLE else View.GONE
    }

    private fun batteryText(): String {
        // BatteryManager is a process-wide service; resolve it once per fragment.
        val manager = batteryManager
        val level = manager?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        return if (level in 0..100) "$level%" else ""
    }

    private val batteryManager by lazy(LazyThreadSafetyMode.NONE) {
        runCatching { requireContext().getSystemService(android.os.BatteryManager::class.java) }.getOrNull()
    }

    private fun handleTap(x: Float, y: Float) {
        val width = binding.pager.width.takeIf { it > 0 } ?: return
        val height = binding.pager.height.takeIf { it > 0 } ?: return
        val fx = x / width
        val fy = y / height
        when {
            fx < 1f / 3f -> pageBy(-1)
            fx > 2f / 3f -> pageBy(1)
            fy < 0.5f -> showMenu()
            else -> toggleSlider()
        }
    }

    private fun toggleSlider() {
        sliderShown = !sliderShown
        binding.seekBarPanel.visibility = if (sliderShown) View.VISIBLE else View.INVISIBLE
        if (sliderShown) {
            binding.autoTransfer.visibility = View.VISIBLE
            updateIndicators()
        } else {
            binding.autoTransfer.visibility = View.INVISIBLE
        }
    }

    fun pageBy(delta: Int) {
        if (items.isEmpty()) return
        val target = (currentIndex + delta).coerceIn(0, items.lastIndex)
        if (target != currentIndex) binding.pager.setCurrentItem(target, true)
    }

    private fun toggleAuto() {
        if (autoRunning) {
            stopAuto()
        } else {
            if (items.size <= 1) return
            autoRunning = true
            binding.autoTransfer.setImageResource(R.drawable.ic_eh_pause)
            handler.removeCallbacks(autoRunnable)
            handler.postDelayed(autoRunnable, settings.ehAutoTransferTime * 1000L)
        }
    }

    private fun stopAuto() {
        autoRunning = false
        handler.removeCallbacks(autoRunnable)
        if (_binding != null) binding.autoTransfer.setImageResource(R.drawable.ic_eh_play)
    }

    private fun showMenu() {
        EhReaderMenuDialog.show(requireContext(), settings) {
            if (_binding != null) {
                applySettings()
                if (!settings.ehVolumePage) stopAuto()
            }
        }
    }

    private fun showPageMenu() {
        val item = items.getOrNull(currentIndex) ?: return
        val options = arrayOf("刷新当前页", "保存当前页", "在浏览器打开")
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("第 ${currentIndex + 1} 页")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> pagerAdapter.retry(currentIndex)
                    1 -> {
                        val p = post ?: return@setItems
                        container.downloads.enqueue(container.enqueueAlbum(p, listOf(item)))
                        Toast.makeText(requireContext(), "已加入下载队列", Toast.LENGTH_SHORT).show()
                    }
                    2 -> if (item.pageUrl.isNotBlank()) {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.pageUrl)))
                    }
                }
            }
            .show()
    }
}
