package com.jmcomic.android.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.commit
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.jmcomic.android.JmApp
import com.jmcomic.android.R
import com.jmcomic.android.core.UpdateChecker
import com.jmcomic.android.core.VerificationBus
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.databinding.ActivityMainBinding
import com.jmcomic.android.ui.album.AlbumFragment
import com.jmcomic.android.ui.album.AlbumViewModel
import com.jmcomic.android.ui.home.HomeFragment
import com.jmcomic.android.ui.home.HomeViewModel
import com.jmcomic.android.ui.common.applyBottomInset
import com.jmcomic.android.ui.jm.JmDetailFragment
import com.jmcomic.android.ui.jm.JmHomeFragment
import com.jmcomic.android.ui.eh.EhHomeFragment
import com.jmcomic.android.ui.eh.EhReaderFragment
import com.jmcomic.android.ui.eh.EhDetailFragment
import com.jmcomic.android.ui.diversity.DiversityFragment
import com.jmcomic.android.ui.diversity.DiversityViewerFragment
import com.jmcomic.android.ui.jm.JmReaderFragment
import com.jmcomic.android.ui.jm.ReaderChapterHandoff
import com.jmcomic.android.ui.web.WebLoginActivity
import com.jmcomic.android.site.adapters.JmAlbumInfo
import com.jmcomic.android.site.adapters.JmChapter
import com.jmcomic.android.ui.viewer.ViewerFragment
import com.jmcomic.android.ui.viewer.SinglePostViewerFragment
import com.jmcomic.android.ui.viewer.SinglePostViewerViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Single activity host for the three layers: list -> grid -> immersive viewer.
 * Fragments keep their state in activity-scoped ViewModels, so rotation and
 * back navigation never reload the current album.
 */
class MainActivity : AppCompatActivity() {

    lateinit var binding: ActivityMainBinding
        private set

    val container get() = (application as JmApp).container
    private var viewerActive = false
    private var verificationOpen = false
    private var lastChallengeUrl = ""
    private var lastChallengeAt = 0L
    private var currentTab = 0

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        if (savedInstanceState != null) {
            currentTab = savedInstanceState.getInt(KEY_CURRENT_TAB, 0).coerceIn(0, 3)
        }
        if (savedInstanceState == null) {
            supportFragmentManager.commit {
                replace(R.id.fragment_container, JmHomeFragment())
            }
        }
        binding.bottomNav.addOnTabSelectedListener(object : com.google.android.material.tabs.TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: com.google.android.material.tabs.TabLayout.Tab) {
                if (tab.position != currentTab) selectTab(tab.position)
            }

            override fun onTabUnselected(tab: com.google.android.material.tabs.TabLayout.Tab) = Unit
            override fun onTabReselected(tab: com.google.android.material.tabs.TabLayout.Tab) = Unit
        })
        binding.bottomNav.getTabAt(currentTab)?.select()
        binding.bottomNav.applyBottomInset()
        supportFragmentManager.addOnBackStackChangedListener {
            val top = supportFragmentManager.findFragmentById(R.id.fragment_container)
            updateBottomNav(top)
        }
        supportFragmentManager.registerFragmentLifecycleCallbacks(
            object : FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentResumed(fm: FragmentManager, f: Fragment) {
                    updateBottomNav(f)
                }
            },
            false,
        )
        handleOpenAlbumIntent(intent)
        observeChallenges()
        showPrismDisclaimerIfNeeded()
        requestNotificationPermissionIfNeeded()
        autoUpdateCheck()
    }

    private fun autoUpdateCheck() {
        if (!container.settings.prismDisclaimerAccepted) return
        lifecycleScope.launch {
            // Never compete with the first gallery request for bandwidth.
            delay(4_000)
            runCatching { UpdateChecker.autoCheck(this@MainActivity) }
        }
    }

    private fun showPrismDisclaimerIfNeeded() {
        if (container.settings.prismDisclaimerAccepted) return
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.prism_disclaimer_title)
            .setMessage(R.string.prism_disclaimer_message)
            .setCancelable(false)
            .setPositiveButton(R.string.prism_disclaimer_accept) { _, _ ->
                container.settings.prismDisclaimerAccepted = true
            }
            .setNegativeButton(R.string.prism_disclaimer_exit) { _, _ -> finishAffinity() }
            .show()
    }

    private fun selectTab(index: Int) {
        currentTab = index
        supportFragmentManager.popBackStack(null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE)
        val fragment = when (index) {
            1 -> HomeFragment.newInstance(HomeFragment.MODULE_GALLERY)
            2 -> EhHomeFragment()
            3 -> DiversityFragment()
            else -> JmHomeFragment()
        }
        supportFragmentManager.commit {
            setReorderingAllowed(true)
            replace(R.id.fragment_container, fragment)
        }
    }

    private fun updateBottomNav(fragment: Fragment?) {
        val primary = fragment is HomeFragment || fragment is DiversityFragment
        binding.bottomNav.visibility =
            if (primary) android.view.View.VISIBLE else android.view.View.GONE
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOpenAlbumIntent(intent)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && container.settings.ehVolumePage &&
            event.keyCode in listOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN)
        ) {
            val ehReader = supportFragmentManager.findFragmentById(R.id.fragment_container) as? EhReaderFragment
            val viewer = supportFragmentManager.findFragmentById(R.id.fragment_container) as? ViewerFragment
            if (ehReader != null || viewer != null) {
                val up = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP
                val delta = if (container.settings.ehReverseVolume) {
                    if (up) 1 else -1
                } else {
                    if (up) -1 else 1
                }
                if (ehReader != null) ehReader.pageBy(delta) else viewer?.ehPageBy(delta)
                return true
            }
        }
        if (event.action == KeyEvent.ACTION_DOWN && container.settings.jmVolumeKeyPage) {
            val reader = supportFragmentManager.findFragmentById(R.id.fragment_container) as? JmReaderFragment
            if (reader != null) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_VOLUME_UP -> {
                        reader.pageBy(-1)
                        return true
                    }
                    KeyEvent.KEYCODE_VOLUME_DOWN -> {
                        reader.pageBy(1)
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun handleOpenAlbumIntent(intent: Intent?) {
        val albumId = intent?.getStringExtra(EXTRA_OPEN_ALBUM_ID).orEmpty()
        val ehId = intent?.getStringExtra(EXTRA_OPEN_EH_ID).orEmpty()
        if (albumId.isBlank() && ehId.isNotBlank()) {
            val resume = intent?.getBooleanExtra(EXTRA_OPEN_EH_RESUME, false) == true
            val savedPage = intent?.getIntExtra(EXTRA_OPEN_PAGE, 0) ?: 0
            val post = Post(
                site = "eh",
                id = ehId,
                title = intent?.getStringExtra(EXTRA_OPEN_ALBUM_TITLE).orEmpty(),
                author = intent?.getStringExtra(EXTRA_OPEN_ALBUM_AUTHOR).orEmpty(),
                previewUrl = intent?.getStringExtra(EXTRA_OPEN_ALBUM_COVER).orEmpty(),
                pageUrl = intent?.getStringExtra(EXTRA_OPEN_EH_PAGE_URL).orEmpty(),
                itemCount = intent?.getIntExtra(EXTRA_OPEN_EH_PAGES, 0) ?: 0,
            )
            intent?.removeExtra(EXTRA_OPEN_EH_ID)
            if (resume) openEhAlbumFromHistory(post, savedPage) else openEhDetail(post)
            return
        }
        if (albumId.isBlank()) return
        val title = intent?.getStringExtra(EXTRA_OPEN_ALBUM_TITLE).orEmpty()
        val author = intent?.getStringExtra(EXTRA_OPEN_ALBUM_AUTHOR).orEmpty()
        val cover = intent?.getStringExtra(EXTRA_OPEN_ALBUM_COVER).orEmpty()
        val chapterId = intent?.getStringExtra(EXTRA_OPEN_CHAPTER_ID).orEmpty()
        val chapterName = intent?.getStringExtra(EXTRA_OPEN_CHAPTER_NAME).orEmpty()
        val chapterIndex = intent?.getIntExtra(EXTRA_OPEN_CHAPTER_INDEX, 1) ?: 1
        val page = intent?.getIntExtra(EXTRA_OPEN_PAGE, 0) ?: 0
        intent?.removeExtra(EXTRA_OPEN_ALBUM_ID)
        intent?.removeExtra(EXTRA_OPEN_CHAPTER_ID)
        if (chapterId.isNotBlank()) {
            openJmReaderFromHistory(
                albumId = albumId,
                albumTitle = title,
                author = author,
                coverUrl = cover,
                chapterId = chapterId,
                chapterName = chapterName,
                chapterIndex = chapterIndex,
                page = page,
            )
        } else {
            openJmDetail(albumId, title, cover)
        }
    }

    private fun observeChallenges() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                VerificationBus.challenges.collect { event ->
                    if (verificationOpen) return@collect
                    if (container.registry.get(event.siteId)?.handlesWebChallenge == true) {
                        return@collect
                    }
                    val now = SystemClock.elapsedRealtime()
                    if (event.url == lastChallengeUrl && now - lastChallengeAt < 8_000) return@collect
                    lastChallengeUrl = event.url
                    lastChallengeAt = now
                    verificationOpen = true
                    val target = verificationTarget(event.siteId, event.url)
                    startActivity(
                        Intent(this@MainActivity, WebLoginActivity::class.java).apply {
                            putExtra(WebLoginActivity.EXTRA_SITE_ID, event.siteId)
                            putExtra(WebLoginActivity.EXTRA_URL, target)
                            putExtra(WebLoginActivity.EXTRA_COOKIE_URL, event.url)
                            putExtra(WebLoginActivity.EXTRA_AUTO_SAVE, true)
                        },
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        verificationOpen = false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_CURRENT_TAB, currentTab)
    }

    private fun verificationTarget(siteId: String, challengedUrl: String): String {
        if (siteId == com.jmcomic.android.ui.diversity.DiversityConst.SITE_ID) {
            // The gallery landing page now has an age gate; the API challenge
            // URL completes Hostinger verification and yields the cookie used
            // by the requests (WebView's JSON document is handled by auto-save).
            return com.jmcomic.android.ui.diversity.DiversityConst.GALLERY_URL
        }
        val base = container.registry.get(siteId)?.baseUrl.orEmpty()
        // Danbooru's HTML post listing carries the managed challenge while its
        // home page may be cached without issuing clearance. Verify on /posts
        // so the resulting cf_clearance also covers /posts.json.
        if (siteId == "danbooru") return base.trimEnd('/') + "/posts"
        // Moebooru API challenges are issued per API request; the clearance
        // cookie obtained from the HTML root does not cover post.json reliably.
        // Verify on the challenged API URL itself (WebView then shows the JSON
        // document and cookie auto-save captures cf_clearance).
        if (siteId == "yande" || siteId == "konachan") {
            return challengedUrl.ifBlank { base }
        }
        // Open the normal HTML site rather than the challenged API URL.
        // API endpoints can return raw JSON in WebView (blank document.title,
        // no cf_clearance, only __cf_bm…), which used to make auto-save stay
        // on the verification screen forever (e.g. Danbooru / Konachan).
        if (base.isNotBlank()) return base
        val path = runCatching { java.net.URI(challengedUrl).path.orEmpty() }.getOrDefault("")
        val lower = path.lowercase()
        val looksLikeMedia = listOf(
            ".jpg", ".jpeg", ".png", ".webp", ".avif", ".gif", ".mp4", ".webm", ".m3u8",
        ).any { lower.endsWith(it) }
        return if (!looksLikeMedia && challengedUrl.isNotBlank()) challengedUrl else base
    }

    fun openAlbum(post: Post) {
        val album = androidx.lifecycle.ViewModelProvider(this).get(AlbumViewModel::class.java)
        album.open(post)
        supportFragmentManager.commit {
            setReorderingAllowed(true)
            replace(R.id.fragment_container, AlbumFragment())
            addToBackStack("album")
        }
    }

    fun openEhDetail(post: Post) {
        val album = androidx.lifecycle.ViewModelProvider(this).get(AlbumViewModel::class.java)
        album.open(post)
        supportFragmentManager.commit {
            setReorderingAllowed(true)
            replace(R.id.fragment_container, EhDetailFragment())
            addToBackStack("eh_album")
        }
    }

    /** Clicking a translated EH tag returns to the EH tab and searches its original tag. */
    fun searchEhTag(tag: String) {
        val normalized = tag.trim()
        if (normalized.isBlank()) return
        currentTab = 2
        supportFragmentManager.popBackStack(null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE)
        val home = androidx.lifecycle.ViewModelProvider(this).get(HomeViewModel::class.java)
        if (home.state.value.siteId != "eh") home.selectSite("eh")
        home.submitSearch(normalized)
        supportFragmentManager.commit {
            setReorderingAllowed(true)
            replace(R.id.fragment_container, EhHomeFragment())
        }
        binding.bottomNav.getTabAt(2)?.select()
    }

    /** Open an EH album and jump directly to its saved page once images resolve. */
    fun openEhAlbumFromHistory(post: Post, page: Int) {
        val album = androidx.lifecycle.ViewModelProvider(this).get(AlbumViewModel::class.java)
        album.open(post)
        supportFragmentManager.commit {
            setReorderingAllowed(true)
            replace(R.id.fragment_container, EhDetailFragment())
            addToBackStack("eh_album")
        }
        lifecycleScope.launch {
            repeat(600) {
                kotlinx.coroutines.delay(250)
                val state = album.state.value
                if (state.post?.id != post.id) return@launch
                if (state.items.isNotEmpty()) {
                    val target = page.coerceIn(0, state.items.lastIndex)
                    album.setCurrent(target)
                    openEhReader(target)
                    return@launch
                }
            }
        }
    }

    fun openViewer(index: Int) {
        val album = androidx.lifecycle.ViewModelProvider(this).get(AlbumViewModel::class.java)
        val items = album.state.value.items
        if (items.isEmpty()) return
        album.setCurrent(index.coerceIn(0, items.lastIndex))
        supportFragmentManager.commit {
            setReorderingAllowed(true)
            replace(R.id.fragment_container, ViewerFragment())
            addToBackStack("viewer")
        }
    }

    /** EH uses the EhViewer-style dedicated reader instead of the generic viewer. */
    fun openEhReader(index: Int) {
        val album = androidx.lifecycle.ViewModelProvider(this).get(AlbumViewModel::class.java)
        val items = album.state.value.items
        if (items.isEmpty()) return
        album.setCurrent(index.coerceIn(0, items.lastIndex))
        supportFragmentManager.commit {
            setReorderingAllowed(true)
            replace(R.id.fragment_container, EhReaderFragment())
            addToBackStack("eh_reader")
        }
    }

    fun openDiversityViewer(index: Int) {
        supportFragmentManager.commit {
            setReorderingAllowed(true)
            replace(R.id.fragment_container, DiversityViewerFragment.newInstance(index))
            addToBackStack("diversity_viewer")
        }
    }

    /** Single-image gallery viewer with horizontal/vertical post switching. */
    fun openSinglePostViewer(posts: List<Post>, index: Int) {
        if (posts.isEmpty()) return
        val vm = androidx.lifecycle.ViewModelProvider(this)
            .get(SinglePostViewerViewModel::class.java)
        vm.open(posts, index)
        supportFragmentManager.commit {
            setReorderingAllowed(true)
            replace(R.id.fragment_container, SinglePostViewerFragment())
            addToBackStack("single_viewer")
        }
    }

    fun openJmDetail(post: Post) {
        supportFragmentManager.commit {
            setReorderingAllowed(true)
            replace(
                R.id.fragment_container,
                JmDetailFragment.newInstance(post.id, post.title, post.coverUrl),
            )
            addToBackStack("jm_detail")
        }
    }

    fun openJmDetail(albumId: String, title: String, cover: String) {
        openJmDetail(
            Post(
                site = "jm",
                id = albumId,
                title = title,
                previewUrl = cover,
            )
        )
    }

    fun openJmReader(info: JmAlbumInfo, chapter: JmChapter, page: Int = 0) {
        val chapters = info.chapters
        // Huge chapter lists exceed the Binder transaction limit when put into
        // a Bundle; keep those in-process and let the reader fall back to
        // JmReaderViewModel.loadFromAlbum() if the process is recreated.
        val stashChapters = ReaderChapterHandoff.shouldStash(chapters)
        if (stashChapters) ReaderChapterHandoff.stash(info.id, chapters)
        val fragment = JmReaderFragment().apply {
            arguments = Bundle().apply {
                putString(JmReaderFragment.ARG_ALBUM_TITLE, info.title)
                putString(JmReaderFragment.ARG_ALBUM_ID, info.id)
                putString(JmReaderFragment.ARG_ALBUM_AUTHOR, info.author)
                putString(JmReaderFragment.ARG_ALBUM_COVER, info.coverUrl)
                putString(JmReaderFragment.ARG_CHAPTER_ID, chapter.id)
                putString(JmReaderFragment.ARG_CHAPTER_NAME, chapter.name)
                putInt(JmReaderFragment.ARG_CHAPTER_INDEX, chapter.index)
                putInt(JmReaderFragment.ARG_RESUME_PAGE, page)
                if (!stashChapters) {
                    putStringArrayList(
                        JmReaderFragment.ARG_CHAPTERS,
                        ArrayList(chapters.map { "${it.id}\t${it.name}\t${it.index}" }),
                    )
                }
            }
        }
        supportFragmentManager.commit {
            setReorderingAllowed(true)
            replace(R.id.fragment_container, fragment)
            addToBackStack("jm_reader")
        }
    }

    fun openJmReaderFromHistory(
        albumId: String,
        albumTitle: String,
        author: String,
        coverUrl: String,
        chapterId: String,
        chapterName: String,
        chapterIndex: Int,
        page: Int,
    ) {
        val fragment = JmReaderFragment().apply {
            arguments = Bundle().apply {
                putString(JmReaderFragment.ARG_ALBUM_TITLE, albumTitle)
                putString(JmReaderFragment.ARG_ALBUM_ID, albumId)
                putString(JmReaderFragment.ARG_ALBUM_AUTHOR, author)
                putString(JmReaderFragment.ARG_ALBUM_COVER, coverUrl)
                putString(JmReaderFragment.ARG_CHAPTER_ID, chapterId)
                putString(JmReaderFragment.ARG_CHAPTER_NAME, chapterName)
                putInt(JmReaderFragment.ARG_CHAPTER_INDEX, chapterIndex)
                putInt(JmReaderFragment.ARG_RESUME_PAGE, page)
            }
        }
        supportFragmentManager.commit {
            setReorderingAllowed(true)
            replace(R.id.fragment_container, fragment)
            addToBackStack("jm_reader")
        }
    }

    /** Tap a page in the vertical reader to inspect it with pinch-zoom. */
    fun openJmPageZoom(item: MediaItem, albumTitle: String) {
        val album = androidx.lifecycle.ViewModelProvider(this).get(AlbumViewModel::class.java)
        val post = Post(
            site = "jm",
            id = item.id,
            title = albumTitle,
            previewUrl = item.previewUrl,
            sampleUrl = item.sampleUrl,
            fileUrl = item.url,
            width = item.width,
            height = item.height,
            ext = item.ext,
            pageUrl = item.pageUrl,
            itemCount = 1,
            kindHint = item.kind,
        )
        album.openSingle(post, listOf(item), 0)
        openViewer(0)
    }

    fun enterImmersive() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
    }

    fun exitImmersive() {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.show(WindowInsetsCompat.Type.systemBars())
    }

    fun setViewerActive(active: Boolean) {
        viewerActive = active
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && viewerActive) enterImmersive()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        lifecycleScope.launch {
            delay(3_000)
            // On a fresh install the disclaimer dialog owns the first screen;
            // defer the system permission prompt to a later launch instead of
            // stacking it over the first gallery load.
            if (container.settings.prismDisclaimerAccepted &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            ) {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    companion object {
        const val EXTRA_OPEN_ALBUM_ID = "open_album_id"
        const val EXTRA_OPEN_ALBUM_TITLE = "open_album_title"
        const val EXTRA_OPEN_ALBUM_COVER = "open_album_cover"
        const val EXTRA_OPEN_ALBUM_AUTHOR = "open_album_author"
        const val EXTRA_OPEN_CHAPTER_ID = "open_chapter_id"
        const val EXTRA_OPEN_CHAPTER_NAME = "open_chapter_name"
        const val EXTRA_OPEN_CHAPTER_INDEX = "open_chapter_index"
        const val EXTRA_OPEN_PAGE = "open_page"
        const val EXTRA_OPEN_EH_ID = "open_eh_id"
        const val EXTRA_OPEN_EH_PAGE_URL = "open_eh_page_url"
        const val EXTRA_OPEN_EH_PAGES = "open_eh_pages"
        const val EXTRA_OPEN_EH_RESUME = "open_eh_resume"
        private const val KEY_CURRENT_TAB = "current_tab"
    }
}
