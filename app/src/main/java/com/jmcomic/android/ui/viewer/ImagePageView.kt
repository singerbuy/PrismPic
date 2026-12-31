package com.jmcomic.android.ui.viewer

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.databinding.PageImageBinding
import com.jmcomic.android.media.ImageEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** One zoomable image page; loads a preview first, then the original. */
class ImagePageView(
    context: Context,
    private val images: ImageEngine,
) : FrameLayout(context), ViewerPage {

    private val binding = PageImageBinding.inflate(LayoutInflater.from(context), this, true)

    override val view: View get() = this
    override val isVideo: Boolean get() = false

    private var siteId: String = ""
    private var item: MediaItem? = null
    private var scope: CoroutineScope? = null
    private var job: Job? = null
    private var loaded: Boolean = false
    private var loading: Boolean = false

    var onTap: (() -> Unit)? = null
    var onTapAt: ((Float, Float) -> Unit)? = null
    var onLongPress: (() -> Unit)? = null

    fun setDisplayMode(scaleMode: String, startPosition: Int) {
        binding.zoomImage.setDisplayMode(scaleMode, startPosition)
    }

    init {
        binding.zoomImage.onTap = { onTap?.invoke() }
        binding.zoomImage.onTapAt = { x, y -> onTapAt?.invoke(x, y) }
        binding.zoomImage.onLongPress = { onLongPress?.invoke() }
        binding.errorBox.setOnClickListener { load() }
    }

    override fun bind(siteId: String, item: MediaItem) {
        this.siteId = siteId
        this.item = item
        binding.zoomImage.clear()
        loaded = false
        load()
    }

    override fun attach() {
        if (!loaded && !loading) load()
    }

    /**
     * Keep an in-flight original download alive when the page is recycled during
     * fast swipes; the result is cached and the next bind/attach reuses it.
     */
    override fun detach() = Unit

    fun release() {
        job?.cancel()
        job = null
        // Cancel the scope as well so nothing keeps a reference to this view.
        scope?.cancel()
        scope = null
    }

    /** Retry after a WebView verification completed (cookies may now allow the original). */
    fun retry() {
        loaded = false
        binding.zoomImage.clear()
        load()
    }

    private fun load() {
        val media = item ?: return
        job?.cancel()
        loading = true
        val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = coroutineScope
        binding.progress.visibility = View.VISIBLE
        binding.errorBox.visibility = View.GONE
        job = coroutineScope.launch {
            try {
                val loadedImage = images.loadOriginalImage(siteId, media)
                binding.zoomImage.setBitmap(loadedImage.bitmap)
                binding.progress.visibility = View.GONE
                // If this was only a preview fallback, keep `loaded=false` so
                // reopening the page retries the real original.
                loaded = !loadedImage.fallback
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (error: Exception) {
                binding.progress.visibility = View.GONE
                binding.errorBox.visibility = View.VISIBLE
                binding.errorText.text = error.message ?: context.getString(
                    com.jmcomic.android.R.string.viewer_load_failed,
                )
            } finally {
                loading = false
            }
        }
    }
}
