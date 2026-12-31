package com.jmcomic.android.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.jmcomic.android.BuildConfig
import com.jmcomic.android.JmApp
import com.jmcomic.android.R
import com.jmcomic.android.net.HttpEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Checks the GitHub Releases feed for a newer PrismPic build.
 *
 * The app never ships credentials: it only performs an unauthenticated GET
 * against the public releases endpoint, routed through the app's own proxy
 * settings so users behind a proxy can still receive update notices.
 */
object UpdateChecker {

    private const val LATEST_RELEASE_API =
        "https://api.github.com/repos/singerbuy/PrismPic/releases/latest"
    private const val RELEASES_URL = "https://github.com/singerbuy/PrismPic/releases/latest"
    private const val AUTO_CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000

    data class ReleaseInfo(
        val tag: String,
        val versionName: String,
        val title: String,
        val notes: String,
        val pageUrl: String,
        val apkUrl: String?,
    )

    sealed interface Result {
        data class Available(val release: ReleaseInfo) : Result
        data object UpToDate : Result
        data class Failed(val message: String) : Result
    }

    suspend fun check(http: HttpEngine): Result = withContext(Dispatchers.IO) {
        try {
            val text = http.getText(
                siteId = "update",
                url = LATEST_RELEASE_API,
                headers = mapOf(
                    "Accept" to "application/vnd.github+json",
                    "X-GitHub-Api-Version" to "2022-11-28",
                ),
                referer = "",
                timeoutSec = 12,
                retries = 0,
                limiterKey = "update",
                limiterIntervalSec = null,
                accept = "application/vnd.github+json",
            )
            val obj = JSONObject(text)
            val tag = obj.optString("tag_name").trim()
            if (tag.isBlank()) {
                return@withContext Result.Failed("发布信息为空")
            }
            val version = parseVersion(tag)
            if (!isNewer(version)) {
                return@withContext Result.UpToDate
            }
            val assets = obj.optJSONArray("assets")
            var apkUrl: String? = null
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = asset.optString("browser_download_url").ifBlank { null }
                        break
                    }
                }
            }
            Result.Available(
                ReleaseInfo(
                    tag = tag,
                    versionName = version,
                    title = obj.optString("name").ifBlank { tag },
                    notes = obj.optString("body").trim(),
                    pageUrl = obj.optString("html_url").ifBlank { RELEASES_URL },
                    apkUrl = apkUrl,
                ),
            )
        } catch (e: Exception) {
            Result.Failed(e.message?.take(120) ?: "网络请求失败")
        }
    }

    /** Compare semantic version numbers in the release tag with the installed build. */
    private fun parseVersion(tag: String): String {
        val match = Regex("v?(\\d+(?:\\.\\d+)+)(?:[-+]|$)", RegexOption.IGNORE_CASE).find(tag)
        return match?.groupValues?.get(1) ?: tag.trimStart('v', 'V')
    }

    private fun isNewer(remoteVersion: String): Boolean {
        val remoteParts = remoteVersion.split('.').mapNotNull { it.toIntOrNull() }
        if (remoteParts.isEmpty()) return false
        val localParts = BuildConfig.VERSION_NAME.split('.').mapNotNull { it.toIntOrNull() }
        val size = maxOf(remoteParts.size, localParts.size, 3)
        for (i in 0 until size) {
            val r = remoteParts.getOrElse(i) { 0 }
            val l = localParts.getOrElse(i) { 0 }
            if (r != l) return r > l
        }
        return false
    }

    /** Whether a check result counts towards the 24h throttle. Failed checks must retry. */
    fun shouldStamp(result: Result): Boolean = result !is Result.Failed

    /** Called once on app start; throttled to one network check per 24 hours. */
    suspend fun autoCheck(context: Context) {
        val settings = (context.applicationContext as JmApp).container.settings
        val now = System.currentTimeMillis()
        if (now - settings.lastUpdateCheckAt < AUTO_CHECK_INTERVAL_MS) return
        val result = check((context.applicationContext as JmApp).container.http)
        // Only a completed check (up to date or an available release) counts as
        // "checked"; a network failure must not silence retries for 24 hours.
        if (shouldStamp(result)) settings.lastUpdateCheckAt = now
        showResultIfAvailable(context, result, manual = false)
    }

    /** Called explicitly from the About page or JM sidebar; always checks and shows feedback. */
    suspend fun manualCheck(context: Context) {
        val settings = (context.applicationContext as JmApp).container.settings
        toast(context, context.getString(R.string.update_checking))
        val result = check((context.applicationContext as JmApp).container.http)
        if (shouldStamp(result)) settings.lastUpdateCheckAt = System.currentTimeMillis()
        showResultIfAvailable(context, result, manual = true)
    }

    private fun showResultIfAvailable(context: Context, result: Result, manual: Boolean) {
        when (result) {
            is Result.Available -> {
                val settings = (context.applicationContext as JmApp).container.settings
                // Skipping a version only silences automatic checks. An explicit
                // manual check must always respond; otherwise "检查更新" appears broken.
                if (!manual && settings.skippedUpdateTag == result.release.tag) return
                showUpdateDialog(context, result.release, settings)
            }
            is Result.UpToDate -> {
                if (manual) {
                    toast(context, context.getString(R.string.update_up_to_date))
                }
            }
            is Result.Failed -> {
                if (manual) {
                    toast(
                        context,
                        context.getString(R.string.update_failed, result.message),
                    )
                }
            }
        }
    }

    private fun showUpdateDialog(
        context: Context,
        release: ReleaseInfo,
        settings: Settings,
    ) {
        val message = buildString {
            append(
                context.getString(
                    R.string.update_current,
                    BuildConfig.VERSION_NAME,
                    release.versionName,
                ),
            )
            if (release.notes.isNotBlank()) {
                append("\n\n")
                append(context.getString(R.string.update_release_notes))
                append("：\n")
                append(release.notes.take(600))
            }
        }
        AlertDialog.Builder(context)
            .setTitle(R.string.update_found_title)
            .setMessage(message)
            .setPositiveButton(R.string.update_download) { _, _ ->
                val target = release.apkUrl ?: release.pageUrl
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)))
                }.onFailure {
                    toast(context, context.getString(R.string.update_failed, target))
                }
            }
            .setNeutralButton(R.string.update_skip) { _, _ ->
                settings.skippedUpdateTag = release.tag
            }
            .setNegativeButton(R.string.update_later, null)
            .show()
    }

    private fun toast(context: Context, message: String) {
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }
}
