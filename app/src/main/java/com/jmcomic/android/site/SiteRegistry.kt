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
    onWarmRequestsIdle: (() -> Unit)? = null,
) {
    constructor(context: Context, http: HttpEngine, settings: Settings) :
        this(context, http, settings, null, null)

    /** JVM test seam: inject adapters without constructing Android WebView/rule loader. */
    internal constructor(adapters: List<SiteAdapter>, settings: Settings) :
        this(null, null, settings, adapters, null)

    internal constructor(
        context: Context,
        http: HttpEngine,
        settings: Settings,
        onWarmRequestsIdle: (() -> Unit)?,
    ) : this(context, http, settings, null, onWarmRequestsIdle)

    private val webFetcher = context?.applicationContext?.let { WebHtmlFetcher(it, onWarmRequestsIdle) }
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
    /** [adapters] and the id index are published together as one immutable snapshot. */
    internal data class Snapshot(
        val adapters: List<SiteAdapter>,
        val byId: Map<String, SiteAdapter>,
    )

    @Volatile
    private var snapshot: Snapshot = Snapshot(emptyList(), emptyMap())

    val ruleErrors = MutableStateFlow<List<String>>(emptyList())
    val ruleCount = MutableStateFlow(0)

    init {
        if (ruleLoader != null) {
            reloadRules()
        } else {
            publish(builtins)
        }
    }

    private fun publish(adapters: List<SiteAdapter>) {
        snapshot = Snapshot(adapters, adapters.associateBy { it.id })
    }

    /** JVM test seam for concurrent snapshot publication. */
    internal fun publishAdapters(adapters: List<SiteAdapter>) = publish(adapters)

    internal fun snapshot(): Snapshot = snapshot

    /** True while any warm WebView request holds an in-flight lease. */
    internal fun hasActiveWebRequests(): Boolean = webFetcher?.hasActiveRequests() == true

    /** Destroy warm WebViews owned by this registry's fetcher on host teardown. */
    fun release() {
        webFetcher?.release()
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
        val adapters = merged.adapters.filter { allowed(it.id) }
        publish(adapters)
        ruleCount.value = result.adapters.size
        ruleErrors.value = merged.errors
        Logx.i("Registry", "loaded ${adapters.size} sites (${result.adapters.size} rules)")
        return adapters.size
    }

    fun sites(): List<SiteAdapter> = snapshot.adapters

    fun get(siteId: String): SiteAdapter? = snapshot.byId[siteId]

    /** Resolve from one snapshot read so lookup and default fallback never mix generations. */
    fun require(siteId: String): SiteAdapter = requireUsing({ snapshot }, siteId)

    /** JVM test seam: inject the snapshot supplier to assert a single read per call. */
    internal fun requireUsing(snapshotProvider: () -> Snapshot, siteId: String): SiteAdapter {
        val snap = snapshotProvider()
        return snap.byId[siteId] ?: snap.adapters.firstOrNull()
            ?: throw com.jmcomic.android.core.UnsupportedCapabilityException("没有可用的站点")
    }

    fun defaultSite(): String {
        val configured = settings.site
        val snap = snapshot
        if (snap.byId.containsKey(configured)) return configured
        return snap.adapters.firstOrNull()?.id ?: "yande"
    }

    fun mediaHeaders(siteId: String): Map<String, String> =
        get(siteId)?.mediaHeaders().orEmpty()

    fun adapters(): List<SiteAdapter> = snapshot.adapters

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
