package com.jmcomic.android.net

/** Pure check that skips redundant full-file cookie rewrites. */
object CookieSavePolicy {

    fun shouldWrite(lastSavedJson: String?, nextJson: String): Boolean =
        lastSavedJson != nextJson
}
