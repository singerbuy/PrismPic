package com.jmcomic.android.site

import android.content.Context
import com.jmcomic.android.core.Logx
import com.jmcomic.android.core.Settings
import com.jmcomic.android.net.HttpEngine
import com.jmcomic.android.net.WebHtmlFetcher
import com.jmcomic.android.site.adapters.AnimePicturesAdapter
import com.jmcomic.android.site.adapters.CosplayteleAdapter
import com.jmcomic.android.site.adapters.MisskonAdapter
import com.jmcomic.android.site.adapters.HentaiCosplayAdapter
import com.jmcomic.android.site.adapters.EveriaAdapter
import com.jmcomic.android.site.adapters.AnihonetwallpaperAdapter
import com.jmcomic.android.site.adapters.DanbooruAdapter
import com.jmcomic.android.site.adapters.GelbooruAdapter
import com.jmcomic.android.site.adapters.JmAdapter
import com.jmcomic.android.site.adapters.EhAdapter
import com.jmcomic.android.site.adapters.MoebooruAdapter
import com.jmcomic.android.site.adapters.SixteenKAdapter
import com.jmcomic.android.site.adapters.WallhavenAdapter
import com.jmcomic.android.site.rule.RuleAdapter
import com.jmcomic.android.site.rule.RuleLoader
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Built-in adapters plus user JSON rules. Built-ins are created once so their
 * cookies/route state stay stable across rule reloads.
 */
class SiteRegistry private constructor(
    private val context: Context?,
    private val http: HttpEngine?,
    private val settings: Settings,
    testAdapters: List<SiteAdapter>?,
) {
    constructor(context: Context, http: HttpEngine, settings: Settings) :
        this(context, http, settings, null)

    /** JVM test seam: inject adapters without constructing Android WebView/rule loader. */
    internal constructor(adapters: List<SiteAdapter>, settings: Settings) :
        this(null, null, settings, adapters)

    private val webFetcher = context?.applicationContext?.let(::WebHtmlFetcher)
    private val filterSplit = Regex("[,;\\s]+")

    private val builtins: List<SiteAdapter> = testAdapters ?: listOf(
        JmAdapter(http!!, settings),
        EhAdapter(http, settings),
        MoebooruAdapter(http, settings, "yande"),
        MoebooruAdapter(http, settings, "konachan"),
        DanbooruAdapter(http, settings, webFetcher!!),
        GelbooruAdapter(http, settings),
        WallhavenAdapter(http, settings),
        CosplayteleAdapter(http, settings),
        MisskonAdapter(http, settings),
        HentaiCosplayAdapter(http, settings),
        EveriaAdapter(http, settings),
        AnihonetwallpaperAdapter(http, settings),
        SixteenKAdapter(http, settings, "16knote"),
        SixteenKAdapter(http, settings, "16kclub", webFetcher),
        AnimePicturesAdapter(http, settings),
    )

    private val ruleLoader = if (context != null && http != null) {
        RuleLoader(context, http, settings)
    } else {
        null
    }
    private var current: List<SiteAdapter> = emptyList()
    /** Id index rebuilt with [current]; image header lookups hit it per request. */
    private var byId: Map<String, SiteAdapter> = emptyMap()

    val ruleErrors = MutableStateFlow<List<String>>(emptyList())
    val ruleCount = MutableStateFlow(0)

    init {
        if (ruleLoader != null) {
            reloadRules()
        } else {
            current = builtins
            byId = current.associateBy { it.id }
        }
    }

    fun reloadRules(): Int {
        val result = ruleLoader!!.load()
        val merged = SiteRuleMerge.merge(
            builtins = builtins,
            builtinId = { it.id },
            rules = result.adapters,
            ruleId = { it.id },
            ruleOverride = { it.overrideBuiltin },
            loadErrors = result.errors,
        )
        current = merged.adapters.filter { allowed(it.id) }
        byId = current.associateBy { it.id }
        ruleCount.value = result.adapters.size
        ruleErrors.value = merged.errors
        Logx.i("Registry", "loaded ${current.size} sites (${result.adapters.size} rules)")
        return current.size
    }

    fun sites(): List<SiteAdapter> = current

    fun get(siteId: String): SiteAdapter? = byId[siteId]

    fun require(siteId: String): SiteAdapter =
        get(siteId) ?: current.firstOrNull()
        ?: throw com.jmcomic.android.core.UnsupportedCapabilityException("没有可用的站点")

    fun defaultSite(): String {
        val configured = settings.site
        if (byId.containsKey(configured)) return configured
        return current.firstOrNull()?.id ?: "yande"
    }

    fun mediaHeaders(siteId: String): Map<String, String> =
        get(siteId)?.mediaHeaders().orEmpty()

    fun adapters(): List<SiteAdapter> = current

    private fun allowed(siteId: String): Boolean {
        val mode = settings.siteMode.lowercase()
        val ids = settings.siteFilter
            .split(filterSplit)
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
        val key = siteId.lowercase()
        return when (mode) {
            "whitelist" -> ids.isEmpty() || key in ids
            "blacklist" -> key !in ids
            else -> true
        }
    }
}
