package com.jmcomic.android.core

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Process-wide bridge between the HTTP layer and the UI: any ChallengeException
 * asks the host activity to open the embedded verification page, and a completed
 * verification tells screens to retry/refresh.
 */
object VerificationBus {

    data class Challenge(val siteId: String, val url: String)

    private val _challenges = MutableSharedFlow<Challenge>(extraBufferCapacity = 8)
    val challenges: SharedFlow<Challenge> = _challenges.asSharedFlow()

    private val _verified = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val verified: SharedFlow<String> = _verified.asSharedFlow()

    fun request(siteId: String, url: String) {
        if (url.isBlank()) return
        _challenges.tryEmit(Challenge(siteId, url))
    }

    fun notifyVerified(siteId: String) {
        if (siteId.isNotBlank()) _verified.tryEmit(siteId)
    }
}
