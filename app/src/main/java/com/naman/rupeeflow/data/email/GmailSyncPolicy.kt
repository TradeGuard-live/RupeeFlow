package com.naman.rupeeflow.data.email

/** Pure classification keeps retry decisions testable without Google credentials. */
object GmailSyncPolicy {
    enum class Failure { RETRY, REAUTHORIZE, PERMANENT }

    fun classify(status: Int, reasons: Set<String> = emptySet()): Failure = when {
        status == 429 || status in 500..599 ||
            reasons.any { it in setOf("rateLimitExceeded", "userRateLimitExceeded", "backendError") } -> Failure.RETRY
        status == 401 || status == 403 -> Failure.REAUTHORIZE
        else -> Failure.PERMANENT
    }
}
