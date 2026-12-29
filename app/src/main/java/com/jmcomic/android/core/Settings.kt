package com.jmcomic.android.core

import android.content.Context
import android.content.SharedPreferences
import com.jmcomic.android.net.ProxyMode
import com.jmcomic.android.net.UserAgents
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Central preference store. Mirrors the desktop `settings.py` keys (with an
 * `android`-specific storage target) so behaviour stays aligned while the
 * backend (MediaStore / SAF) is platform native.
 */
class Settings(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("jm_settings", Context.MODE_PRIVATE)

    /** Incremented on every write; collectors can refresh dependent UI. */
    val revision = MutableStateFlow(0)

    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        revision.value += 1
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    // -- browsing -------------------------------------------------------
    var site: String
        get() = prefs.getString(KEY_SITE, "yande") ?: "yande"
        set(value) = putString(KEY_SITE, value)

    /** Last selected non-JM site, kept independently from the JM module. */
    var gallerySite: String
        get() = prefs.getString(KEY_GALLERY_SITE, "yande") ?: "yande"
        set(value) = putString(KEY_GALLERY_SITE, value)

    var query: String
        get() = prefs.getString(KEY_QUERY, "") ?: ""
        set(value) = putString(KEY_QUERY, value)

    /** latest | search | popular */
    var mode: String
        get() = prefs.getString(KEY_MODE, "latest") ?: "latest"
        set(value) = putString(KEY_MODE, value)

    var period: String
        get() = prefs.getString(KEY_PERIOD, "week") ?: "week"
        set(value) = putString(KEY_PERIOD, value)

    var safeMode: Boolean
        get() = prefs.getBoolean(KEY_SAFE_MODE, true)
        set(value) = putBoolean(KEY_SAFE_MODE, value)

    var showMeta: Boolean
        get() = prefs.getBoolean(KEY_SHOW_META, true)
        set(value) = putBoolean(KEY_SHOW_META, value)

    /** 0 = automatic (width driven), otherwise a fixed 1..8 column count. */
    var gridColumns: Int
        get() = prefs.getInt(KEY_GRID_COLUMNS, 0)
        set(value) = putInt(KEY_GRID_COLUMNS, value.coerceIn(0, 8))

    /** Use the site's higher-resolution preview URL for waterfall/list thumbnails. */
    var highQualityThumb: Boolean
        get() = prefs.getBoolean(KEY_HIGH_QUALITY_THUMB, true)
        set(value) = putBoolean(KEY_HIGH_QUALITY_THUMB, value)

    /** Optional tag prefix shown on cards; mirrors the desktop meta row. */
    var cardTagCount: Int
        get() = prefs.getInt(KEY_CARD_TAGS, 3)
        set(value) = putInt(KEY_CARD_TAGS, value.coerceIn(0, 10))

    /** Last successfully authenticated JM account name (display only). */
    var jmUsername: String
        get() = prefs.getString(KEY_JM_USERNAME, "") ?: ""
        set(value) = putString(KEY_JM_USERNAME, value)

    var jmUserId: String
        get() = prefs.getString(KEY_JM_USER_ID, "") ?: ""
        set(value) = putString(KEY_JM_USER_ID, value)

    var jmProfile: String
        get() = prefs.getString(KEY_JM_PROFILE, "") ?: ""
        set(value) = putString(KEY_JM_PROFILE, value)

    // -- E-Hentai / ExHentai ---------------------------------------------
    var ehSite: String
        get() = prefs.getString(KEY_EH_SITE, "e") ?: "e"
        set(value) = putString(KEY_EH_SITE, value)

    var ehIncludedCategories: String
        get() {
            val value = prefs.getString(KEY_EH_CATEGORIES, EH_ALL_CATEGORIES)
                ?: EH_ALL_CATEGORIES
            // Migrate the early index-based default to category bits.
            return if (value == "1,2,3,4,5,6,7,8,9,10") EH_ALL_CATEGORIES else value
        }
        set(value) = putString(KEY_EH_CATEGORIES, value)

    var ehSearchTags: String
        get() = prefs.getString(KEY_EH_TAGS, "") ?: ""
        set(value) = putString(KEY_EH_TAGS, value)

    var ehAdvancedTitle: String
        get() = prefs.getString(KEY_EH_ADV_TITLE, "") ?: ""
        set(value) = putString(KEY_EH_ADV_TITLE, value)

    var ehAdvancedTags: String
        get() = prefs.getString(KEY_EH_ADV_TAGS, "") ?: ""
        set(value) = putString(KEY_EH_ADV_TAGS, value)

    var ehUploader: String
        get() = prefs.getString(KEY_EH_UPLOADER, "") ?: ""
        set(value) = putString(KEY_EH_UPLOADER, value)

    var ehMinPages: Int
        get() = prefs.getInt(KEY_EH_MIN_PAGES, 0)
        set(value) = putInt(KEY_EH_MIN_PAGES, value.coerceAtLeast(0))

    var ehMinRating: Int
        get() = prefs.getInt(KEY_EH_MIN_RATING, 0)
        set(value) = putInt(KEY_EH_MIN_RATING, value.coerceIn(0, 5))

    var ehUseAdvanced: Boolean
        get() = prefs.getBoolean(KEY_EH_USE_ADV, false)
        set(value) = putBoolean(KEY_EH_USE_ADV, value)

    var ehReadingDirection: String
        get() = prefs.getString(KEY_EH_READING_DIRECTION, "ltr") ?: "ltr"
        set(value) = putString(KEY_EH_READING_DIRECTION, value)

    var ehPageScaling: String
        get() = prefs.getString(KEY_EH_PAGE_SCALING, "fit_width") ?: "fit_width"
        set(value) = putString(KEY_EH_PAGE_SCALING, value)

    var ehKeepScreenOn: Boolean
        get() = prefs.getBoolean(KEY_EH_KEEP_SCREEN_ON, false)
        set(value) = putBoolean(KEY_EH_KEEP_SCREEN_ON, value)

    var ehVolumePage: Boolean
        get() = prefs.getBoolean(KEY_EH_VOLUME_PAGE, false)
        set(value) = putBoolean(KEY_EH_VOLUME_PAGE, value)

    var ehReverseVolume: Boolean
        get() = prefs.getBoolean(KEY_EH_REVERSE_VOLUME, false)
        set(value) = putBoolean(KEY_EH_REVERSE_VOLUME, value)

    var ehFullscreen: Boolean
        get() = prefs.getBoolean(KEY_EH_FULLSCREEN, true)
        set(value) = putBoolean(KEY_EH_FULLSCREEN, value)

    var ehShowProgress: Boolean
        get() = prefs.getBoolean(KEY_EH_SHOW_PROGRESS, true)
        set(value) = putBoolean(KEY_EH_SHOW_PROGRESS, value)

    var ehCustomLightness: Boolean
        get() = prefs.getBoolean(KEY_EH_CUSTOM_LIGHTNESS, false)
        set(value) = putBoolean(KEY_EH_CUSTOM_LIGHTNESS, value)

    var ehLightness: Int
        get() = prefs.getInt(KEY_EH_LIGHTNESS, 50)
        set(value) = putInt(KEY_EH_LIGHTNESS, value.coerceIn(0, 200))

    var ehScreenRotation: String
        get() = prefs.getString(KEY_EH_SCREEN_ROTATION, "auto") ?: "auto"
        set(value) = putString(KEY_EH_SCREEN_ROTATION, value)

    var ehRefreshRate: Int
        get() = prefs.getInt(KEY_EH_REFRESH_RATE, 0)
        set(value) = putInt(KEY_EH_REFRESH_RATE, value)

    var ehStartPosition: Int
        get() = prefs.getInt(KEY_EH_START_POSITION, 0)
        set(value) = putInt(KEY_EH_START_POSITION, value.coerceIn(0, 4))

    var ehAutoTransferTime: Int
        get() = prefs.getInt(KEY_EH_AUTO_TRANSFER_TIME, 2).coerceIn(1, 15)
        set(value) = putInt(KEY_EH_AUTO_TRANSFER_TIME, value.coerceIn(1, 15))

    var ehShowClock: Boolean
        get() = prefs.getBoolean(KEY_EH_SHOW_CLOCK, true)
        set(value) = putBoolean(KEY_EH_SHOW_CLOCK, value)

    var ehShowBattery: Boolean
        get() = prefs.getBoolean(KEY_EH_SHOW_BATTERY, true)
        set(value) = putBoolean(KEY_EH_SHOW_BATTERY, value)

    var ehShowPageInterval: Boolean
        get() = prefs.getBoolean(KEY_EH_SHOW_PAGE_INTERVAL, true)
        set(value) = putBoolean(KEY_EH_SHOW_PAGE_INTERVAL, value)

    var ehAccountName: String
        get() = prefs.getString(KEY_EH_ACCOUNT_NAME, "") ?: ""
        set(value) = putString(KEY_EH_ACCOUNT_NAME, value)

    var prismDisclaimerAccepted: Boolean
        get() = prefs.getBoolean(KEY_PRISM_DISCLAIMER_ACCEPTED, false)
        set(value) = putBoolean(KEY_PRISM_DISCLAIMER_ACCEPTED, value)

    var diversityView: String
        get() = prefs.getString(KEY_DIVERSITY_VIEW, "VA") ?: "VA"
        set(value) = putString(KEY_DIVERSITY_VIEW, value)

    var diversityRequires: String
        get() = prefs.getString(KEY_DIVERSITY_REQUIRES, "") ?: ""
        set(value) = putString(KEY_DIVERSITY_REQUIRES, value)

    var diversitySort: String
        get() = prefs.getString(KEY_DIVERSITY_SORT, "newest") ?: "newest"
        set(value) = putString(KEY_DIVERSITY_SORT, value)

    var diversitySize: Int
        get() = prefs.getInt(KEY_DIVERSITY_SIZE, 24)
        set(value) = putInt(KEY_DIVERSITY_SIZE, value)

    var diversityThumb: String
        get() = prefs.getString(KEY_DIVERSITY_THUMB, "medium") ?: "medium"
        set(value) = putString(KEY_DIVERSITY_THUMB, value)

    var jmCategorySlug: String
        get() = prefs.getString(KEY_JM_CATEGORY_SLUG, "") ?: ""
        set(value) = putString(KEY_JM_CATEGORY_SLUG, value)

    var jmCategoryName: String
        get() = prefs.getString(KEY_JM_CATEGORY_NAME, "") ?: ""
        set(value) = putString(KEY_JM_CATEGORY_NAME, value)

    var jmTag: String
        get() = prefs.getString(KEY_JM_TAG, "") ?: ""
        set(value) = putString(KEY_JM_TAG, value)

    /** User-defined local tags, stored permanently as comma-separated values. */
    var jmCustomTags: String
        get() = prefs.getString(KEY_JM_CUSTOM_TAGS, "") ?: ""
        set(value) = putString(KEY_JM_CUSTOM_TAGS, value)

    var jmSearchHistory: String
        get() = prefs.getString(KEY_JM_SEARCH_HISTORY, "") ?: ""
        set(value) = putString(KEY_JM_SEARCH_HISTORY, value)

    /** vertical (seamless strip) | horizontal (single image pager) */
    var jmReaderMode: String
        get() = prefs.getString(KEY_JM_READER_MODE, "vertical") ?: "vertical"
        set(value) = putString(KEY_JM_READER_MODE, value)

    var jmReaderBrightness: Float
        get() = prefs.getFloat(KEY_JM_BRIGHTNESS, -1f)
        set(value) {
            prefs.edit().putFloat(KEY_JM_BRIGHTNESS, value).apply()
        }

    var jmKeepScreenOn: Boolean
        get() = prefs.getBoolean(KEY_JM_KEEP_SCREEN_ON, true)
        set(value) = putBoolean(KEY_JM_KEEP_SCREEN_ON, value)

    var jmVolumeKeyPage: Boolean
        get() = prefs.getBoolean(KEY_JM_VOLUME_KEY_PAGE, true)
        set(value) = putBoolean(KEY_JM_VOLUME_KEY_PAGE, value)

    /** auto | portrait | landscape */
    var jmReaderOrientation: String
        get() = prefs.getString(KEY_JM_READER_ORIENTATION, "auto") ?: "auto"
        set(value) = putString(KEY_JM_READER_ORIENTATION, value)

    var jmAutoShowToolbarAtEnd: Boolean
        get() = prefs.getBoolean(KEY_JM_AUTO_TOOLBAR_END, true)
        set(value) = putBoolean(KEY_JM_AUTO_TOOLBAR_END, value)

    var jmReaderPreloadPages: Int
        get() = prefs.getInt(KEY_JM_PRELOAD_PAGES, 15).coerceIn(5, 50)
        set(value) = putInt(KEY_JM_PRELOAD_PAGES, value.coerceIn(5, 50))

    var jmReaderPreloadConcurrency: Int
        get() = prefs.getInt(KEY_JM_PRELOAD_CONCURRENCY, 6).coerceIn(1, 12)
        set(value) = putInt(KEY_JM_PRELOAD_CONCURRENCY, value.coerceIn(1, 12))

    // -- JM domain strategy ---------------------------------------------
    var jmApiDomains: String
        get() = prefs.getString(KEY_JM_API_DOMAINS, "") ?: ""
        set(value) = putString(KEY_JM_API_DOMAINS, value)

    var jmHtmlDomains: String
        get() = prefs.getString(KEY_JM_HTML_DOMAINS, "") ?: ""
        set(value) = putString(KEY_JM_HTML_DOMAINS, value)

    var jmImageDomains: String
        get() = prefs.getString(KEY_JM_IMAGE_DOMAINS, "") ?: ""
        set(value) = putString(KEY_JM_IMAGE_DOMAINS, value)

    var jmDomainsTestedAt: Long
        get() = prefs.getLong(KEY_JM_DOMAINS_TESTED, 0L)
        set(value) {
            prefs.edit().putLong(KEY_JM_DOMAINS_TESTED, value).apply()
        }

    // -- theme ----------------------------------------------------------
    /** system | dark | light */
    var themeMode: String
        get() = prefs.getString(KEY_THEME, "system") ?: "system"
        set(value) = putString(KEY_THEME, value)

    // -- network --------------------------------------------------------
    var proxyMode: ProxyMode
        get() = ProxyMode.fromKey(prefs.getString(KEY_PROXY_MODE, ProxyMode.SYSTEM.key))
        set(value) = putString(KEY_PROXY_MODE, value.key)

    var proxyUrl: String
        get() = prefs.getString(KEY_PROXY_URL, "") ?: ""
        set(value) = putString(KEY_PROXY_URL, value)

    var proxyBypass: String
        get() = prefs.getString(KEY_PROXY_BYPASS, "") ?: ""
        set(value) = putString(KEY_PROXY_BYPASS, value)

    var proxyFallback: Boolean
        get() = prefs.getBoolean(KEY_PROXY_FALLBACK, true)
        set(value) = putBoolean(KEY_PROXY_FALLBACK, value)

    var autoVerify: Boolean
        get() = prefs.getBoolean(KEY_AUTO_VERIFY, true)
        set(value) = putBoolean(KEY_AUTO_VERIFY, value)

    var defaultUa: String
        get() = prefs.getString(KEY_DEFAULT_UA, UserAgents.DEFAULT) ?: UserAgents.DEFAULT
        set(value) = putString(KEY_DEFAULT_UA, value.ifBlank { UserAgents.DEFAULT })

    fun userAgent(siteId: String): String {
        val map = readUaMap()
        return map[siteId]?.takeIf { it.isNotBlank() } ?: defaultUa
    }

    fun setUserAgent(siteId: String, ua: String) {
        val map = readUaMap().toMutableMap()
        if (ua.isBlank()) map.remove(siteId) else map[siteId] = ua.trim()
        putString(KEY_UA_MAP, encodeMap(map))
    }

    fun resetUserAgent(siteId: String) {
        val map = readUaMap().toMutableMap()
        map.remove(siteId)
        putString(KEY_UA_MAP, encodeMap(map))
    }

    private fun readUaMap(): Map<String, String> =
        decodeMap(prefs.getString(KEY_UA_MAP, "") ?: "")

    // -- downloads ------------------------------------------------------
    /** true: MediaStore (Pictures/JMComic), false: app external files dir. */
    var useMediaStore: Boolean
        get() = prefs.getBoolean(KEY_USE_MEDIA_STORE, true)
        set(value) = putBoolean(KEY_USE_MEDIA_STORE, value)

    var groupBySite: Boolean
        get() = prefs.getBoolean(KEY_GROUP_BY_SITE, true)
        set(value) = putBoolean(KEY_GROUP_BY_SITE, value)

    var overwriteExisting: Boolean
        get() = prefs.getBoolean(KEY_OVERWRITE, false)
        set(value) = putBoolean(KEY_OVERWRITE, value)

    var downloadThreads: Int
        get() = prefs.getInt(KEY_DOWNLOAD_THREADS, 3).coerceIn(1, 6)
        set(value) = putInt(KEY_DOWNLOAD_THREADS, value.coerceIn(1, 6))

    var openAfterDownload: Boolean
        get() = prefs.getBoolean(KEY_OPEN_AFTER, false)
        set(value) = putBoolean(KEY_OPEN_AFTER, value)

    // -- cache ----------------------------------------------------------
    var thumbCacheMb: Int
        get() = prefs.getInt(KEY_THUMB_CACHE_MB, 256).coerceIn(32, 2048)
        set(value) = putInt(KEY_THUMB_CACHE_MB, value.coerceIn(32, 2048))

    var mediaCacheMb: Int
        get() = prefs.getInt(KEY_MEDIA_CACHE_MB, 1024).coerceIn(64, 8192)
        set(value) = putInt(KEY_MEDIA_CACHE_MB, value.coerceIn(64, 8192))

    var pageCacheTtl: Int
        get() = prefs.getInt(KEY_PAGE_TTL, 90)
        set(value) = putInt(KEY_PAGE_TTL, value)

    var detailCacheTtl: Int
        get() = prefs.getInt(KEY_DETAIL_TTL, 300)
        set(value) = putInt(KEY_DETAIL_TTL, value)

    // -- viewer ---------------------------------------------------------
    var stripAutoHideMs: Int
        get() = prefs.getInt(KEY_STRIP_AUTOHIDE, 4000).coerceIn(1500, 15000)
        set(value) = putInt(KEY_STRIP_AUTOHIDE, value.coerceIn(1500, 15000))

    var preloadCount: Int
        get() = prefs.getInt(KEY_PRELOAD, 2).coerceIn(0, 4)
        set(value) = putInt(KEY_PRELOAD, value.coerceIn(0, 4))

    var viewerChromeAutoHideMs: Int
        get() = prefs.getInt(KEY_CHROME_AUTOHIDE, 3500).coerceIn(1500, 15000)
        set(value) = putInt(KEY_CHROME_AUTOHIDE, value.coerceIn(1500, 15000))

    var videoAutoPlay: Boolean
        get() = prefs.getBoolean(KEY_VIDEO_AUTOPLAY, true)
        set(value) = putBoolean(KEY_VIDEO_AUTOPLAY, value)

    // -- rules ----------------------------------------------------------
    var rulesEnabled: Boolean
        get() = prefs.getBoolean(KEY_RULES_ENABLED, true)
        set(value) = putBoolean(KEY_RULES_ENABLED, value)

    var siteMode: String
        get() = prefs.getString(KEY_SITE_MODE, "all") ?: "all"
        set(value) = putString(KEY_SITE_MODE, value)

    var siteFilter: String
        get() = prefs.getString(KEY_SITE_FILTER, "") ?: ""
        set(value) = putString(KEY_SITE_FILTER, value)

    /** Last timestamp (epoch ms) when GitHub Releases was queried for updates. */
    var lastUpdateCheckAt: Long
        get() = prefs.getLong(KEY_LAST_UPDATE_CHECK_AT, 0L)
        set(value) = putLong(KEY_LAST_UPDATE_CHECK_AT, value)

    /** Release tag the user chose to skip; an empty value means no skipped release. */
    var skippedUpdateTag: String
        get() = prefs.getString(KEY_SKIPPED_UPDATE_TAG, "") ?: ""
        set(value) = putString(KEY_SKIPPED_UPDATE_TAG, value)

    // -- helpers --------------------------------------------------------
    fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    fun putLong(key: String, value: Long) {
        prefs.edit().putLong(key, value).apply()
    }

    fun putBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }

    fun putInt(key: String, value: Int) {
        prefs.edit().putInt(key, value).apply()
    }

    fun rawString(key: String, def: String = ""): String = prefs.getString(key, def) ?: def

    private fun encodeMap(map: Map<String, String>): String =
        map.entries.joinToString("\n") { "${it.key}=${it.value}" }

    private fun decodeMap(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        return raw.lineSequence()
            .mapNotNull { line ->
                val idx = line.indexOf('=')
                if (idx <= 0) null else line.substring(0, idx) to line.substring(idx + 1)
            }
            .toMap()
    }

    companion object {
        const val KEY_SITE = "gallery_site"
        const val KEY_GALLERY_SITE = "gallery_site_saved"
        const val KEY_QUERY = "gallery_query"
        const val KEY_MODE = "gallery_mode"
        const val KEY_PERIOD = "gallery_popular_period"
        const val KEY_SAFE_MODE = "gallery_safe_mode"
        const val KEY_SHOW_META = "gallery_show_meta"
        const val KEY_GRID_COLUMNS = "gallery_columns"
        const val KEY_CARD_TAGS = "gallery_card_tags"
        const val KEY_JM_USERNAME = "jm_username"
        const val KEY_JM_USER_ID = "jm_user_id"
        const val KEY_JM_PROFILE = "jm_profile"
        const val KEY_EH_SITE = "eh_site"
        const val KEY_EH_CATEGORIES = "eh_included_categories"
        const val KEY_EH_TAGS = "eh_search_tags"
        const val KEY_EH_ADV_TITLE = "eh_adv_title"
        const val KEY_EH_ADV_TAGS = "eh_adv_tags"
        const val KEY_EH_UPLOADER = "eh_adv_uploader"
        const val KEY_EH_MIN_PAGES = "eh_adv_min_pages"
        const val KEY_EH_MIN_RATING = "eh_adv_min_rating"
        const val KEY_EH_USE_ADV = "eh_adv_use"
        const val KEY_EH_READING_DIRECTION = "eh_reading_direction"
        const val KEY_EH_PAGE_SCALING = "eh_page_scaling"
        const val KEY_EH_KEEP_SCREEN_ON = "eh_keep_screen_on"
        const val KEY_EH_VOLUME_PAGE = "eh_volume_page"
        const val KEY_EH_REVERSE_VOLUME = "eh_reverse_volume"
        const val KEY_EH_FULLSCREEN = "eh_fullscreen"
        const val KEY_EH_SHOW_PROGRESS = "eh_show_progress"
        const val KEY_EH_CUSTOM_LIGHTNESS = "eh_custom_lightness"
        const val KEY_EH_LIGHTNESS = "eh_lightness"
        const val KEY_EH_SCREEN_ROTATION = "eh_screen_rotation"
        const val KEY_EH_REFRESH_RATE = "eh_refresh_rate"
        const val KEY_EH_START_POSITION = "eh_start_position"
        const val KEY_EH_AUTO_TRANSFER_TIME = "eh_auto_transfer_time"
        const val KEY_EH_SHOW_CLOCK = "eh_show_clock"
        const val KEY_EH_SHOW_BATTERY = "eh_show_battery"
        const val KEY_EH_SHOW_PAGE_INTERVAL = "eh_show_page_interval"
        const val KEY_EH_ACCOUNT_NAME = "eh_account_name"
        const val KEY_PRISM_DISCLAIMER_ACCEPTED = "prism_disclaimer_accepted"
        const val KEY_DIVERSITY_VIEW = "diversity_view"
        const val KEY_DIVERSITY_REQUIRES = "diversity_requires"
        const val KEY_DIVERSITY_SORT = "diversity_sort"
        const val KEY_DIVERSITY_SIZE = "diversity_size"
        const val KEY_DIVERSITY_THUMB = "diversity_thumb"
        const val EH_ALL_CATEGORIES = "1,2,4,8,16,32,64,128,256,512"
        const val KEY_JM_CATEGORY_SLUG = "jm_category_slug"
        const val KEY_JM_CATEGORY_NAME = "jm_category_name"
        const val KEY_JM_TAG = "jm_tag"
        const val KEY_JM_CUSTOM_TAGS = "jm_custom_tags"
        const val KEY_JM_SEARCH_HISTORY = "jm_search_history"
        const val KEY_JM_READER_MODE = "jm_reader_mode"
        const val KEY_JM_BRIGHTNESS = "jm_reader_brightness"
        const val KEY_JM_KEEP_SCREEN_ON = "jm_reader_keep_screen_on"
        const val KEY_JM_VOLUME_KEY_PAGE = "jm_reader_volume_key_page"
        const val KEY_JM_READER_ORIENTATION = "jm_reader_orientation"
        const val KEY_JM_AUTO_TOOLBAR_END = "jm_reader_auto_toolbar_end"
        const val KEY_JM_PRELOAD_PAGES = "jm_reader_preload_pages"
        const val KEY_JM_PRELOAD_CONCURRENCY = "jm_reader_preload_concurrency"
        const val KEY_JM_API_DOMAINS = "jm_api_domains"
        const val KEY_JM_HTML_DOMAINS = "jm_html_domains"
        const val KEY_JM_IMAGE_DOMAINS = "jm_image_domains"
        const val KEY_JM_DOMAINS_TESTED = "jm_domains_tested_at"
        const val KEY_THEME = "theme_mode"
        const val KEY_PROXY_MODE = "gallery_proxy_mode"
        const val KEY_PROXY_URL = "gallery_proxy_url"
        const val KEY_PROXY_BYPASS = "gallery_proxy_bypass"
        const val KEY_PROXY_FALLBACK = "gallery_proxy_fallback"
        const val KEY_AUTO_VERIFY = "gallery_auto_verify"
        const val KEY_DEFAULT_UA = "gallery_default_ua"
        const val KEY_UA_MAP = "gallery_ua"
        const val KEY_USE_MEDIA_STORE = "gallery_use_media_store"
        const val KEY_GROUP_BY_SITE = "gallery_group_by_site"
        const val KEY_OVERWRITE = "gallery_overwrite_existing"
        const val KEY_DOWNLOAD_THREADS = "gallery_download_threads"
        const val KEY_OPEN_AFTER = "gallery_open_after_download"
        const val KEY_THUMB_CACHE_MB = "gallery_thumb_cache_mb"
        const val KEY_MEDIA_CACHE_MB = "gallery_media_cache_mb"
        const val KEY_PAGE_TTL = "gallery_page_cache_ttl"
        const val KEY_DETAIL_TTL = "gallery_detail_cache_ttl"
        const val KEY_STRIP_AUTOHIDE = "gallery_album_strip_timeout_ms"
        const val KEY_PRELOAD = "viewer_preload_count"
        const val KEY_CHROME_AUTOHIDE = "viewer_chrome_autohide_ms"
        const val KEY_VIDEO_AUTOPLAY = "viewer_video_autoplay"
        const val KEY_RULES_ENABLED = "gallery_rules_enabled"
        const val KEY_SITE_MODE = "gallery_site_mode"
        const val KEY_SITE_FILTER = "gallery_site_filter"
        const val KEY_HIGH_QUALITY_THUMB = "gallery_high_quality_thumb"
        const val KEY_LAST_UPDATE_CHECK_AT = "update_last_check_at"
        const val KEY_SKIPPED_UPDATE_TAG = "update_skipped_tag"
    }
}
