package com.jmcomic.android.ui.jm

import android.os.Bundle
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.jmcomic.android.JmApp
import com.jmcomic.android.R
import com.jmcomic.android.core.Logx
import com.jmcomic.android.databinding.FragmentJmReaderBinding
import com.jmcomic.android.site.adapters.JmChapter
import com.jmcomic.android.ui.MainActivity
import com.jmcomic.android.ui.common.applyTopInset
import com.jmcomic.android.ui.common.applyBottomMarginInset
import com.jmcomic.android.databinding.SheetReaderSettingsBinding
import com.google.android.material.bottomsheet.BottomSheetDialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import com.jmcomic.android.data.LocalStoreIo
import com.jmcomic.android.data.model.Post
import android.widget.Toast
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.RadioButton
import android.widget.RadioGroup
import android.view.WindowManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.jmcomic.android.ui.common.dp
import kotlinx.coroutines.launch

/** JM chapter reader: vertical seamless mode and horizontal single-page mode. */
class JmReaderFragment : Fragment() {

    private var _binding: FragmentJmReaderBinding? = null
    private val binding get() = _binding!!
    private val viewModel: JmReaderViewModel by viewModels()
    private val container get() = (requireActivity().application as JmApp).container
    private lateinit var readerAdapter: JmReaderAdapter
    private lateinit var pagerAdapter: JmPagerAdapter

    private var controlsVisible = false
    private var horizontal = false
    private var lastChapterPosition = -1
    private var touchDownY = 0f
    private var pendingResumePage = 0
    private var pendingScrollToBottom = false
    private var currentIndex = 0
    private val progressGate = ReaderProgressGate()
    private var albumId = ""
    private var albumTitle = ""
    private var albumAuthor = ""
    private var albumCover = ""

    private val pageCallback = object : ViewPager2.OnPageChangeCallback() {
        override fun onPageSelected(position: Int) {
            currentIndex = position.coerceAtLeast(0)
            updatePageIndicator()
            if (container.settings.jmAutoShowToolbarAtEnd &&
                horizontal &&
                currentIndex == viewModel.state.value.items.lastIndex
            ) {
                setControls(true)
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        parent: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentJmReaderBinding.inflate(inflater, parent, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        albumTitle = arguments?.getString(ARG_ALBUM_TITLE).orEmpty()
        albumId = arguments?.getString(ARG_ALBUM_ID).orEmpty()
        albumAuthor = arguments?.getString(ARG_ALBUM_AUTHOR).orEmpty()
        albumCover = arguments?.getString(ARG_ALBUM_COVER).orEmpty()
        pendingResumePage = arguments?.getInt(ARG_RESUME_PAGE, 0) ?: 0
        val chapterId = arguments?.getString(ARG_CHAPTER_ID).orEmpty()
        val chapterName = arguments?.getString(ARG_CHAPTER_NAME).orEmpty()
        val chapterIndex = arguments?.getInt(ARG_CHAPTER_INDEX, 1) ?: 1
        val chapters = parseChapters()
            .ifEmpty { ReaderChapterHandoff.take(albumId) }
            .ifEmpty {
                if (chapterId.isBlank()) {
                    emptyList()
                } else {
                    listOf(JmChapter(chapterId, chapterName, chapterIndex))
                }
            }

        horizontal = container.settings.jmReaderMode == "horizontal"
        binding.root.applyTopInset()
        binding.toolbar.setNavigationOnClickListener {
            requireActivity().supportFragmentManager.popBackStack()
        }
        binding.toolbar.title = albumTitle
        binding.bottomPanel.applyBottomMarginInset(requireContext().dp(8))

        readerAdapter = JmReaderAdapter(container.images, "jm") { toggleControls() }
        binding.readerZoom.zoomTarget = binding.recycler
        binding.recycler.layoutManager = LinearLayoutManager(requireContext())
        binding.recycler.adapter = readerAdapter
        binding.recycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (horizontal) return
                val manager = recyclerView.layoutManager as? LinearLayoutManager ?: return
                val first = manager.findFirstVisibleItemPosition().coerceAtLeast(0)
                if (first != currentIndex) {
                    currentIndex = first
                    updatePageIndicator()
                }
            }
        })
        binding.recycler.setOnTouchListener { recycler, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> touchDownY = event.rawY
                MotionEvent.ACTION_UP -> {
                    val dy = touchDownY - event.rawY
                    if (dy > 80 && !recycler.canScrollVertically(1)) {
                        if (viewModel.state.value.hasNext) {
                            pendingScrollToBottom = false
                            viewModel.loadNext()
                        } else if (container.settings.jmAutoShowToolbarAtEnd) {
                            setControls(true)
                        }
                    } else if (dy < -80 && !recycler.canScrollVertically(-1)) {
                        pendingScrollToBottom = true
                        viewModel.loadPrevious()
                    }
                }
            }
            false
        }

        pagerAdapter = JmPagerAdapter(container.images) { toggleControls() }
        binding.horizontalPager.registerOnPageChangeCallback(pageCallback)

        binding.btnPrevChapter.setOnClickListener {
            pendingScrollToBottom = false
            viewModel.loadPrevious()
        }
        binding.btnNextChapter.setOnClickListener {
            pendingScrollToBottom = false
            viewModel.loadNext()
        }
        binding.btnReaderSettings.setOnClickListener { showReaderSettings() }
        binding.pageSlider.setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser && progress != currentIndex) {
                        val target = progress.coerceIn(0, viewModel.state.value.items.lastIndex.coerceAtLeast(0))
                        pageBy(target - currentIndex)
                    }
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            },
        )
        binding.retryButton.setOnClickListener { viewModel.retry() }

        if (chapters.isEmpty() && albumId.isBlank()) {
            showError("缺少章节 ID")
            return
        }
        if (chapters.isEmpty()) {
            viewModel.loadFromAlbum(albumId, chapterId, chapterIndex)
        } else {
            viewModel.load(chapters, chapterIndex - 1)
        }

        applyReadingMode()
        setControls(false)
        applyReaderSettings()

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { state ->
                    binding.progress.visibility = if (state.loading) View.VISIBLE else View.GONE
                    binding.errorView.visibility = if (state.error != null) View.VISIBLE else View.GONE
                    binding.errorText.text = state.error
                    binding.toolbar.subtitle = getString(
                        R.string.jm_reader_chapter,
                        state.chapterPosition.coerceAtLeast(1),
                    ) + if (state.chapterName.isNotBlank()) "  ${state.chapterName}" else ""
                    binding.btnPrevChapter.isEnabled = state.chapterPosition > 1
                    binding.btnNextChapter.isEnabled = state.hasNext
                    binding.chapterInfo.text = buildString {
                        append(getString(R.string.jm_reader_chapter, state.chapterPosition.coerceAtLeast(1)))
                        if (state.chapterName.isNotBlank()) append("\n").append(state.chapterName)
                    }
                    if (state.items.isNotEmpty()) {
                        readerAdapter.submitList(state.items) {
                            if (state.chapterPosition != lastChapterPosition) {
                                lastChapterPosition = state.chapterPosition
                                val target = when {
                                    pendingScrollToBottom -> state.items.lastIndex
                                    pendingResumePage > 0 -> pendingResumePage.coerceIn(0, state.items.lastIndex)
                                    else -> 0
                                }
                                pendingScrollToBottom = false
                                pendingResumePage = 0
                                currentIndex = target
                                binding.readerZoom.resetZoom()
                                if (horizontal) {
                                    binding.horizontalPager.setCurrentItem(target, false)
                                } else {
                                    binding.recycler.scrollToPosition(target)
                                }
                                updatePageIndicator()
                            }
                        }
                        pagerAdapter.setItems(state.items)
                        if (horizontal) {
                            binding.horizontalPager.setCurrentItem(currentIndex, false)
                        }
                        recordProgress(state, currentIndex)
                    }
                }
            }
        }
    }

    private fun parseChapters(): List<JmChapter> {
        val raw = arguments?.getStringArrayList(ARG_CHAPTERS).orEmpty()
        return raw.mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size < 3) return@mapNotNull null
            val id = parts[0]
            if (id.isBlank()) return@mapNotNull null
            JmChapter(
                id = id,
                name = parts[1],
                index = parts[2].toIntOrNull() ?: 0,
            )
        }
    }

    private fun applyReadingMode() {
        binding.readerZoom.visibility = if (horizontal) View.GONE else View.VISIBLE
        binding.horizontalPager.visibility = if (horizontal) View.VISIBLE else View.GONE
        binding.readerZoom.resetZoom()
        if (horizontal) {
            binding.recycler.adapter = null
            binding.horizontalPager.adapter = pagerAdapter
            pagerAdapter.setItems(viewModel.state.value.items)
            binding.horizontalPager.setCurrentItem(currentIndex, false)
        } else {
            binding.horizontalPager.adapter = null
            binding.recycler.adapter = readerAdapter
            readerAdapter.submitList(viewModel.state.value.items)
            binding.recycler.scrollToPosition(currentIndex)
        }
        updatePageIndicator()
    }

    private fun updatePageIndicator() {
        val total = viewModel.state.value.items.size
        val current = if (total > 0) currentIndex.coerceIn(0, total - 1) + 1 else 0
        binding.pageIndicator.text = current.toString()
        binding.pageTotal.text = total.toString()
        binding.pageSlider.max = (total - 1).coerceAtLeast(0)
        binding.pageSlider.progress = (current - 1).coerceAtLeast(0)
    }

    fun pageBy(delta: Int) {
        val state = viewModel.state.value
        if (state.items.isEmpty()) return
        val target = (currentIndex + delta).coerceIn(0, state.items.lastIndex)
        if (target == currentIndex) return
        currentIndex = target
        if (horizontal) {
            binding.horizontalPager.setCurrentItem(target, true)
        } else {
            binding.recycler.scrollToPosition(target)
        }
        updatePageIndicator()
    }

    private fun showReaderSettings() {
        val context = requireContext()
        val settings = container.settings
        val sheet = BottomSheetDialog(context)
        val sheetBinding = SheetReaderSettingsBinding.inflate(layoutInflater)
        sheet.setContentView(sheetBinding.root)
        sheet.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        val accent = androidx.core.content.ContextCompat.getColor(context, R.color.accent)
        val surface = androidx.core.content.ContextCompat.getColor(context, R.color.surface_variant)
        val white = androidx.core.content.ContextCompat.getColor(context, R.color.white)
        val secondary = androidx.core.content.ContextCompat.getColor(context, R.color.text_secondary)
        fun setSegments(vararg views: TextView, selected: TextView) {
            views.forEach { view ->
                val active = view === selected
                view.setBackgroundColor(if (active) accent else surface)
                view.setTextColor(if (active) white else secondary)
            }
        }
        fun refreshMode() {
            setSegments(
                sheetBinding.sheetModeVertical,
                sheetBinding.sheetModeHorizontal,
                selected = if (horizontal) sheetBinding.sheetModeHorizontal else sheetBinding.sheetModeVertical,
            )
        }
        fun refreshOrientation() {
            val selected = when (settings.jmReaderOrientation) {
                "portrait" -> sheetBinding.sheetOrientationPortrait
                "landscape" -> sheetBinding.sheetOrientationLandscape
                else -> sheetBinding.sheetOrientationAuto
            }
            setSegments(
                sheetBinding.sheetOrientationAuto,
                sheetBinding.sheetOrientationPortrait,
                sheetBinding.sheetOrientationLandscape,
                selected = selected,
            )
        }
        fun refreshBrightness() {
            val follow = settings.jmReaderBrightness < 0f
            sheetBinding.sheetBrightnessFollow.isChecked = follow
            sheetBinding.sheetBrightnessSlider.visibility = if (follow) View.GONE else View.VISIBLE
            sheetBinding.sheetBrightnessSlider.progress =
                ((settings.jmReaderBrightness.takeIf { it >= 0 } ?: 0.5f) * 100).toInt()
        }
        refreshMode()
        refreshOrientation()
        refreshBrightness()
        sheetBinding.sheetKeepAwake.isChecked = settings.jmKeepScreenOn
        sheetBinding.sheetVolumeKeys.isChecked = settings.jmVolumeKeyPage
        sheetBinding.sheetAutoToolbar.isChecked = settings.jmAutoShowToolbarAtEnd
        sheetBinding.sheetPreloadPages.setText(settings.jmReaderPreloadPages.toString())
        sheetBinding.sheetPreloadConcurrency.setText(settings.jmReaderPreloadConcurrency.toString())

        sheetBinding.sheetModeVertical.setOnClickListener {
            horizontal = false
            settings.jmReaderMode = "vertical"
            applyReadingMode()
            refreshMode()
        }
        sheetBinding.sheetModeHorizontal.setOnClickListener {
            horizontal = true
            settings.jmReaderMode = "horizontal"
            applyReadingMode()
            refreshMode()
        }
        sheetBinding.sheetOrientationAuto.setOnClickListener {
            settings.jmReaderOrientation = "auto"
            applyReaderSettings()
            refreshOrientation()
        }
        sheetBinding.sheetOrientationPortrait.setOnClickListener {
            settings.jmReaderOrientation = "portrait"
            applyReaderSettings()
            refreshOrientation()
        }
        sheetBinding.sheetOrientationLandscape.setOnClickListener {
            settings.jmReaderOrientation = "landscape"
            applyReaderSettings()
            refreshOrientation()
        }
        sheetBinding.sheetBrightnessFollow.setOnCheckedChangeListener { _, checked ->
            settings.jmReaderBrightness = if (checked) -1f else {
                sheetBinding.sheetBrightnessSlider.progress / 100f
            }
            applyReaderSettings()
            refreshBrightness()
        }
        sheetBinding.sheetBrightnessSlider.setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        settings.jmReaderBrightness = progress / 100f
                        applyReaderSettings()
                    }
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            },
        )
        sheetBinding.sheetKeepAwake.setOnCheckedChangeListener { _, checked ->
            settings.jmKeepScreenOn = checked
            applyReaderSettings()
        }
        sheetBinding.sheetVolumeKeys.setOnCheckedChangeListener { _, checked ->
            settings.jmVolumeKeyPage = checked
        }
        sheetBinding.sheetAutoToolbar.setOnCheckedChangeListener { _, checked ->
            settings.jmAutoShowToolbarAtEnd = checked
        }
        sheetBinding.sheetClose.setOnClickListener { sheet.dismiss() }
        sheetBinding.sheetDownloadChapter.setOnClickListener {
            sheet.dismiss()
            downloadChapter()
        }
        sheet.setOnDismissListener {
            sheetBinding.sheetPreloadPages.text?.toString()?.toIntOrNull()?.let {
                settings.jmReaderPreloadPages = it
            }
            sheetBinding.sheetPreloadConcurrency.text?.toString()?.toIntOrNull()?.let {
                settings.jmReaderPreloadConcurrency = it
            }
        }
        sheet.show()
    }

    private fun applyReaderSettings() {
        val settings = container.settings
        binding.root.keepScreenOn = settings.jmKeepScreenOn
        val window = requireActivity().window
        window.attributes = window.attributes.apply {
            screenBrightness = if (settings.jmReaderBrightness >= 0f) {
                settings.jmReaderBrightness
            } else {
                WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
        }
        requireActivity().requestedOrientation = when (settings.jmReaderOrientation) {
            "portrait" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            "landscape" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    private fun downloadChapter() {
        val state = viewModel.state.value
        if (state.items.isEmpty()) {
            Toast.makeText(requireContext(), "当前章节没有可下载图片", Toast.LENGTH_SHORT).show()
            return
        }
        val post = Post(
            site = "jm",
            id = albumId,
            title = albumTitle,
            previewUrl = albumCover,
            author = albumAuthor,
        )
        container.downloads.enqueue(container.enqueueAlbum(post, state.items))
        Toast.makeText(requireContext(), R.string.download_enqueued, Toast.LENGTH_SHORT).show()
    }

    private fun toggleControls() {
        controlsVisible = !controlsVisible
        setControls(controlsVisible)
    }

    private fun setControls(visible: Boolean) {
        controlsVisible = visible
        binding.toolbar.visibility = if (visible) View.VISIBLE else View.GONE
        binding.bottomPanel.visibility = if (visible) View.VISIBLE else View.GONE
        if (visible) {
            binding.root.applyTopInset()
            (requireActivity() as MainActivity).exitImmersive()
        } else {
            binding.root.setPadding(0, 0, 0, 0)
            (requireActivity() as MainActivity).enterImmersive()
        }
    }

    private fun recordProgress(state: JmReaderState, page: Int, force: Boolean = false) {
        if (albumId.isBlank() || state.chapterId.isBlank()) return
        // State re-emits for loading/error/toolbar changes; only persist real page changes,
        // except lifecycle force saves which must always commit the final position.
        if (force) progressGate.reset()
        if (!progressGate.shouldRecord(state.chapterId, page)) return
        val aId = albumId
        val aTitle = albumTitle
        val aAuthor = albumAuthor
        val aCover = albumCover
        val cId = state.chapterId
        val cName = state.chapterName
        val cIndex = state.chapterPosition
        LocalStoreIo.run {
            container.jmLocal.recordProgress(
                albumId = aId,
                title = aTitle,
                author = aAuthor,
                coverUrl = aCover,
                chapterId = cId,
                chapterName = cName,
                chapterIndex = cIndex,
                page = page,
            )
        }
        if (force && !LocalStoreIo.flushBlocking()) {
            Logx.e("JmReaderFragment", "force progress save flush timed out")
        }
    }

    private fun saveProgress(force: Boolean = false) {
        val state = viewModel.state.value
        recordProgress(state, currentIndex, force = force)
    }

    private fun showError(message: String) {
        binding.progress.visibility = View.GONE
        binding.errorView.visibility = View.VISIBLE
        binding.errorText.text = message
    }

    override fun onStart() {
        super.onStart()
        if (_binding != null) {
            setControls(controlsVisible)
            applyReaderSettings()
        }
    }

    override fun onStop() {
        if (_binding != null) saveProgress(force = true)
        (requireActivity() as MainActivity).exitImmersive()
        super.onStop()
    }

    override fun onDestroyView() {
        if (_binding != null) saveProgress(force = true)
        binding.root.keepScreenOn = false
        requireActivity().window.attributes = requireActivity().window.attributes.apply {
            screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        requireActivity().requestedOrientation =
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        binding.horizontalPager.unregisterOnPageChangeCallback(pageCallback)
        binding.horizontalPager.adapter = null
        binding.recycler.adapter = null
        _binding = null
        super.onDestroyView()
    }

    companion object {
        const val ARG_ALBUM_TITLE = "album_title"
        const val ARG_ALBUM_ID = "album_id"
        const val ARG_ALBUM_AUTHOR = "album_author"
        const val ARG_ALBUM_COVER = "album_cover"
        const val ARG_RESUME_PAGE = "resume_page"
        const val ARG_CHAPTER_ID = "chapter_id"
        const val ARG_CHAPTER_NAME = "chapter_name"
        const val ARG_CHAPTER_INDEX = "chapter_index"
        const val ARG_CHAPTERS = "chapters"
    }
}
