package fr.kobrax.remote

/** Only reuse a successful result from the currently installed build. */
internal object UpdateCheckCache {
    fun isFresh(
        result: String?,
        checkedBuild: Int,
        installedBuild: Int,
        checkedAt: Long,
        now: Long,
        ttl: Long,
        force: Boolean = false
    ): Boolean =
        !force && result == "up_to_date" &&
            checkedBuild == installedBuild &&
            checkedAt > 0L &&
            now >= checkedAt &&
            now - checkedAt < ttl
}

/** Only the ordinary manual button may reuse a previous successful result.
 * Startup remains silent when current, but still goes to the network. */
internal enum class UpdateCheckTrigger(val showResult: Boolean, val bypassCache: Boolean) {
    STARTUP(false, true),
    MANUAL(true, false),
    FORCE(true, true)
}
