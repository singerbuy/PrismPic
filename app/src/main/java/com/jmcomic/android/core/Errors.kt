package com.jmcomic.android.core

/**
 * Error hierarchy shared by the network layer, adapters and UI. Messages are
 * already user facing (Chinese) so screens can render them directly.
 */
open class GalleryException(message: String, cause: Throwable? = null) : Exception(message, cause)

class NetworkException(
    message: String,
    cause: Throwable? = null,
    val noRetry: Boolean = false,
) : GalleryException(message, cause)

class ParseException(message: String, cause: Throwable? = null) : GalleryException(message, cause)

class UnsupportedCapabilityException(message: String) : GalleryException(message)

class RateLimitedException(message: String, val retryAfterSec: Int = 0) : GalleryException(message)

class ChallengeException(
    val siteId: String,
    val challengedUrl: String,
    message: String,
) : GalleryException(message)

class CancelledException(message: String = "已取消") : GalleryException(message)

/** Thrown when a rule file is invalid; kept separate so the registry can report it. */
class RuleException(message: String) : GalleryException(message)
