package com.jmcomic.android.ui.viewer

import android.content.Context
import android.media.AudioManager
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import androidx.media3.common.MediaItem as Media3Item
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import com.jmcomic.android.R
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.databinding.PageVideoBinding
import com.jmcomic.android.media.ImageEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Host supplied by the viewer fragment (playback policy + headers + embed resolution). */
interface VideoHost {
    val autoPlay: Boolean
    val images: ImageEngine
    fun headers(siteId: String, url: String): Map<String, String>
    suspend fun resolve(siteId: String, item: MediaItem): String
    fun onControllerVisibility(visible: Boolean)
}

/**
 * One video page owning its own ExoPlayer. The player is created on attach and
 * fully released on detach, so switching pages or leaving the viewer never
 * leaves audio or a decoder running.
 */
class VideoPageView(
    context: Context,
    private val host: VideoHost,
) : FrameLayout(context), ViewerPage {

    private val binding = PageVideoBinding.inflate(LayoutInflater.from(context), this, true)

    override val view: View get() = this
    override val isVideo: Boolean get() = true

    private var siteId: String = ""
    private var item: MediaItem? = null
    private var player: ExoPlayer? = null
    private var scope: CoroutineScope? = null
    private var job: Job? = null
    private var preparedUrl: String = ""

    var onLongPress: (() -> Unit)? = null

    init {
        binding.root.zoomTarget = binding.player
        setupVolume()
        binding.player.setOnLongClickListener {
            onLongPress?.invoke()
            onLongPress != null
        }
        binding.playButton.setOnClickListener { togglePlay() }
        binding.player.setControllerVisibilityListener(
            object : PlayerView.ControllerVisibilityListener {
                override fun onVisibilityChanged(visibility: Int) {
                    binding.volumeBox.visibility =
                        if (visibility == View.VISIBLE) View.VISIBLE else View.GONE
                    host.onControllerVisibility(visibility == View.VISIBLE)
                }
            },
        )
    }

    private fun setupVolume() {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        binding.volumeBar.max = max
        binding.volumeBar.progress = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        binding.volumeBar.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, progress, 0) }
                }
            }

            override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) = Unit

            override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) = Unit
        })
    }

    override fun bind(siteId: String, item: MediaItem) {
        detach()
        this.siteId = siteId
        this.item = item
        preparedUrl = ""
        binding.root.resetZoom()
        binding.volumeBox.visibility = View.GONE
        binding.status.visibility = View.GONE
        binding.player.visibility = View.VISIBLE
        binding.playButton.visibility = View.VISIBLE
        binding.progress.visibility = View.GONE
        val posterUrl = item.previewUrl.ifBlank { item.sampleUrl }
        if (posterUrl.isNotBlank() && posterUrl != item.url) {
            val posterItem = item.copy(
                url = posterUrl,
                previewUrl = posterUrl,
                sampleUrl = posterUrl,
                kind = com.jmcomic.android.data.model.MediaKind.IMAGE,
            )
            host.images.loadThumb(
                siteId = siteId,
                item = posterItem,
                targetPx = 1080,
                isActive = { this.item?.url == item.url },
            ) { bitmap ->
                if (bitmap != null) binding.poster.setImageBitmap(bitmap)
            }
        } else {
            binding.poster.setImageDrawable(null)
        }
    }

    override fun attach() {
        if (player != null) return
        val media = item ?: return
        val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = coroutineScope
        binding.progress.visibility = View.VISIBLE
        job = coroutineScope.launch {
            val url = try {
                withContext(Dispatchers.IO) { host.resolve(siteId, media) }
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (error: Exception) {
                binding.progress.visibility = View.GONE
                binding.status.visibility = View.VISIBLE
                binding.status.text = error.message ?: context.getString(R.string.viewer_resolve_video)
                return@launch
            }
            prepare(url)
        }
    }

    override fun detach() {
        job?.cancel()
        job = null
        scope = null
        releasePlayer()
        binding.root.resetZoom()
        binding.volumeBox.visibility = View.GONE
    }

    override fun pause() {
        runCatching { player?.pause() }
    }

    private fun prepare(url: String) {
        if (preparedUrl == url && player != null) return
        releasePlayer()
        preparedUrl = url
        val exo = ExoPlayer.Builder(context).build()
        player = exo
        binding.player.player = exo
        binding.progress.visibility = View.VISIBLE
        binding.status.visibility = View.GONE
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_READY -> {
                        binding.progress.visibility = View.GONE
                        binding.poster.visibility = View.GONE
                        binding.playButton.visibility = View.GONE
                    }
                    Player.STATE_BUFFERING -> {
                        binding.progress.visibility = View.VISIBLE
                    }
                    Player.STATE_ENDED -> {
                        binding.playButton.visibility = View.VISIBLE
                        binding.poster.visibility = View.VISIBLE
                    }
                    else -> Unit
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                binding.playButton.visibility = if (isPlaying) View.GONE else View.VISIBLE
            }

            override fun onPlayerError(error: PlaybackException) {
                binding.progress.visibility = View.GONE
                binding.status.visibility = View.VISIBLE
                binding.status.text = error.message ?: "视频播放失败"
            }
        })
        val headers = host.headers(siteId, url)
        val dataSource = DefaultHttpDataSource.Factory()
            .setDefaultRequestProperties(headers)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(20_000)
            .setReadTimeoutMs(30_000)
        val mediaItem = Media3Item.fromUri(url)
        val source = if (url.contains(".m3u8", ignoreCase = true)) {
            HlsMediaSource.Factory(dataSource).createMediaSource(mediaItem)
        } else {
            ProgressiveMediaSource.Factory(dataSource).createMediaSource(mediaItem)
        }
        exo.setMediaSource(source)
        exo.prepare()
        exo.playWhenReady = host.autoPlay
    }

    private fun togglePlay() {
        val exo = player ?: return
        exo.playWhenReady = !exo.playWhenReady
        binding.playButton.setImageResource(if (exo.playWhenReady) R.drawable.ic_pause else R.drawable.ic_play)
    }

    private fun releasePlayer() {
        runCatching {
            binding.player.player = null
            player?.release()
        }
        player = null
    }

    override fun onDetachedFromWindow() {
        detach()
        super.onDetachedFromWindow()
    }
}
