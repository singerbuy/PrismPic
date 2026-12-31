package com.jmcomic.android.net

/** Pure state decision for the WebView JSON fetch fallback. */
object FetchJsonState {

    enum class Action { FINISH, RELOAD_ORIGIN, FAIL }

    private val challengeMarkers = listOf(
        "just a moment", "cf-challenge", "checking your browser",
        "attention required", "请稍候",
    )

    fun isUsableJson(body: String): Boolean {
        val trimmed = body.trim()
        if (!(trimmed.startsWith("[") || trimmed.startsWith("{"))) return false
        val lower = trimmed.lowercase()
        return challengeMarkers.none { lower.contains(it) }
    }

    fun action(body: String, reloadedOnce: Boolean): Action = when {
        isUsableJson(body) -> Action.FINISH
        reloadedOnce -> Action.FAIL
        else -> Action.RELOAD_ORIGIN
    }
}
