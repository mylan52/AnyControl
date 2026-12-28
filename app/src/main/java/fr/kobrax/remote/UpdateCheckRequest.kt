package fr.kobrax.remote

import okhttp3.CacheControl
import okhttp3.Request

/** Every actual check revalidates the public GitHub release endpoint. Only
 * UpdateCheckCache can avoid issuing a request, for an ordinary manual tap. */
internal object UpdateCheckRequest {
    fun build(): Request = Request.Builder()
        .url("https://api.github.com/repos/mylan52/KobraXRemote/releases/latest")
        .header("Accept", "application/vnd.github+json")
        .header("X-GitHub-Api-Version", "2022-11-28")
        .header("User-Agent", "AnyRemote-Android")
        .cacheControl(CacheControl.FORCE_NETWORK)
        .build()
}
