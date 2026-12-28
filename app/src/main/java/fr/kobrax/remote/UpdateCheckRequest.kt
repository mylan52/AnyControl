package fr.kobrax.remote

import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/** Every actual check revalidates the public GitHub release endpoint. Only
 * UpdateCheckCache can avoid issuing a request, for an ordinary manual tap.
 *
 * During repository migration, use the canonical repository first. Only the
 * actual response HTTP 404 enables one request to the old repository. A redirect,
 * rate limit, network error or invalid release must not trigger the fallback.
 */
internal object UpdateCheckRequest {
    private const val NEW_REPO = "https://api.github.com/repos/mylan52/AnyControl"
    private const val LEGACY_REPO = "https://api.github.com/repos/mylan52/KobraXRemote"

    enum class Resource(val path: String) {
        LATEST("/releases/latest"),
        HISTORY("/releases?per_page=10")
    }

    fun build(resource: Resource = Resource.LATEST, legacy: Boolean = false): Request = Request.Builder()
        .url((if (legacy) LEGACY_REPO else NEW_REPO) + resource.path)
        .header("Accept", "application/vnd.github+json")
        .header("X-GitHub-Api-Version", "2022-11-28")
        .header("User-Agent", "AnyRemote-Android")
        .cacheControl(CacheControl.FORCE_NETWORK)
        .build()

    /** Metadata only: do not follow redirects, so an indirect 404 cannot authorize
     * falling back. Downloaded release asset URLs remain unchanged and use the
     * existing download client (including normal GitHub asset redirects). */
    fun execute(client: OkHttpClient, resource: Resource = Resource.LATEST,
                stillAllowed: () -> Boolean = { true }): Response {
        if (!stillAllowed()) throw IOException("Vérification GitHub annulée.")
        val metadataClient = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
        val primary = metadataClient.newCall(build(resource)).execute()
        if (primary.code != 404) return primary
        primary.close()
        if (!stillAllowed()) throw IOException("Vérification GitHub annulée.")
        return metadataClient.newCall(build(resource, legacy = true)).execute()
    }
}
