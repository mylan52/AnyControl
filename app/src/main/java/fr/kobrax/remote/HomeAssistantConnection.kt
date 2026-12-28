package fr.kobrax.remote

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.util.Locale
import javax.net.ssl.SSLException

/** HA connection identity, recovery and read-only probe. No fallback to another host or port. */
internal object HomeAssistantConnection {
    enum class Problem { MISSING_ADDRESS, INVALID_ADDRESS, MISSING_TOKEN, INVALID_TOKEN, CONFLICT,
        AUTH, REDIRECT, API_NOT_FOUND, SERVER, BAD_RESPONSE, DNS, REFUSED, TIMEOUT, TLS, TRANSPORT, HTTP, OFFLINE }
    class Failure(val problem: Problem, val status: Int? = null) : IOException(caption(problem, status))

    data class Credentials(val base: String, val token: String) {
        override fun toString(): String = "Credentials(redacted)"
    }
    enum class Origin { GLOBAL, RECOVERED_ACTIVE_PROFILE, MISSING, CONFLICT }
    data class Resolution(val origin: Origin, val credentials: Credentials? = null) {
        override fun toString(): String = "Resolution($origin)"
    }

    private fun localHttpHost(value: String): Boolean {
        val host = value.lowercase(Locale.ROOT).trimEnd('.')
        if (host in setOf("localhost", "homeassistant") || host.endsWith(".local") || host.endsWith(".ts.net")) return true
        val parts = host.split('.')
        if (parts.size != 4 || parts.any { it.isEmpty() || (it.length > 1 && it.startsWith("0")) ||
                it.any { c -> c !in '0'..'9' } || (it.toIntOrNull() ?: -1) !in 0..255 }) return false
        val (a, b) = parts.map { it.toInt() }
        return a == 10 || a == 127 || (a == 169 && b == 254) || (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) || (a == 100 && b in 64..127)
    }

    /** Accept an HA origin or its exact API root copied from the server. No Ingress,
     * credentials, query, fragments, untrusted public cleartext or arbitrary paths. */
    fun normalizeBase(raw: String?): String? = try {
        val input = raw.orEmpty().trim()
        val uri = URI(input)
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        val host = uri.host
        if (scheme !in setOf("http", "https") || host.isNullOrBlank() ||
            uri.userInfo != null || uri.query != null || uri.fragment != null ||
            uri.port == 0 || uri.port > 65535 || uri.rawAuthority?.endsWith(":") == true ||
            uri.rawPath !in setOf("", "/", "/api", "/api/") ||
            (scheme == "http" && !localHttpHost(host))) null
        else URI(scheme, null, host, uri.port, null, null, null).toASCIIString()
    } catch (_: Exception) { null }

    /** Identity comparison only. An explicit default port remains in the stored URL. */
    fun sameOrigin(a: String?, b: String?): Boolean {
        val left = normalizeBase(a) ?: return false
        val right = normalizeBase(b) ?: return false
        val x = URI(left); val y = URI(right)
        fun port(uri: URI) = if (uri.port != -1) uri.port else if (uri.scheme == "https") 443 else 80
        return x.scheme == y.scheme && x.host.equals(y.host, ignoreCase = true) && port(x) == port(y)
    }

    fun tokenValid(raw: String?): Boolean = raw.orEmpty().trim().let {
        it.isNotEmpty() && it.length <= 4096 && it.all { c -> c.code in 33..126 }
    }

    fun credentials(rawHost: String?, rawToken: String?): Credentials {
        if (rawHost.isNullOrBlank()) throw Failure(Problem.MISSING_ADDRESS)
        val base = normalizeBase(rawHost) ?: throw Failure(Problem.INVALID_ADDRESS)
        if (rawToken.isNullOrBlank()) throw Failure(Problem.MISSING_TOKEN)
        if (!tokenValid(rawToken)) throw Failure(Problem.INVALID_TOKEN)
        return Credentials(base, rawToken.trim())
    }

    /**
     * Recover precisely the selected profile's complete pair, only when global
     * data is missing and remaining fields agree. Never combine token from one
     * endpoint with an address from another or silently replace a conflicting pair.
     */
    fun resolve(globalHost: String?, globalToken: String?, activeHost: String?, activeToken: String?): Resolution {
        val global = runCatching { credentials(globalHost, globalToken) }.getOrNull()
        val active = runCatching { credentials(activeHost, activeToken) }.getOrNull()
        if (global != null) {
            // Absence of an active profile permits a legacy global-only connection;
            // an existing but incomplete profile cannot be silently assigned it.
            if (activeHost == null && activeToken == null) return Resolution(Origin.GLOBAL, global)
            return if (active != null && sameOrigin(active.base, global.base) && active.token == global.token)
                Resolution(Origin.GLOBAL, global) else Resolution(Origin.CONFLICT)
        }
        if (active == null) return Resolution(Origin.MISSING)
        val hostMatches = globalHost.isNullOrBlank() || sameOrigin(globalHost, active.base)
        val tokenMatches = globalToken.isNullOrBlank() || globalToken.trim() == active.token
        return if (hostMatches && tokenMatches) Resolution(Origin.RECOVERED_ACTIVE_PROFILE, active)
        else Resolution(Origin.CONFLICT)
    }

    fun request(credentials: Credentials, path: String = "/api/"): Request {
        if (!path.startsWith("/api/") || path.startsWith("//")) throw Failure(Problem.INVALID_ADDRESS)
        return Request.Builder().url(credentials.base + path)
            .header("Authorization", "Bearer ${credentials.token}")
            .header("Accept", "application/json").get().build()
    }

    fun apiConfirmed(body: String): Boolean =
        try { JSONObject(body).optString("message") == "API running." } catch (_: Exception) { false }

    fun classify(status: Int): Problem = when {
        status in 300..399 -> Problem.REDIRECT
        status in setOf(401, 403) -> Problem.AUTH
        status == 404 -> Problem.API_NOT_FOUND
        status in 500..599 -> Problem.SERVER
        else -> Problem.HTTP
    }

    /** Exact authenticated GET /api/. Never follow redirects, retry or try a second address. */
    fun probe(client: OkHttpClient, request: Request) {
        try {
            client.newBuilder().followRedirects(false).followSslRedirects(false)
                .retryOnConnectionFailure(false).build().newCall(request).execute().use { response ->
                    if (response.code != 200) throw Failure(classify(response.code), response.code)
                    if (!apiConfirmed(response.body?.string().orEmpty())) throw Failure(Problem.BAD_RESPONSE)
                }
        } catch (e: Failure) { throw e }
        catch (_: SSLException) { throw Failure(Problem.TLS) }
        catch (_: UnknownHostException) { throw Failure(Problem.DNS) }
        catch (_: SocketTimeoutException) { throw Failure(Problem.TIMEOUT) }
        catch (_: ConnectException) { throw Failure(Problem.REFUSED) }
        catch (_: java.io.InterruptedIOException) { throw Failure(Problem.TIMEOUT) }
        catch (_: IOException) { throw Failure(Problem.TRANSPORT) }
    }

    fun caption(problem: Problem, status: Int? = null, english: Boolean = false): String {
        fun t(fr: String, en: String) = if (english) en else fr
        val message = when (problem) {
            Problem.MISSING_ADDRESS -> t("Adresse Home Assistant manquante. Configure la connexion.", "Missing Home Assistant address. Configure the connection.")
            Problem.INVALID_ADDRESS -> t("Adresse refusée. Utilise l’origine HTTP privée/Tailscale ou HTTPS, sans chemin autre que /api/.", "Invalid address. Use a private/Tailscale HTTP origin or HTTPS, with no path other than /api/.")
            Problem.MISSING_TOKEN -> t("Jeton Home Assistant manquant. Renseigne le jeton longue durée.", "Missing Home Assistant token. Enter the long-lived access token.")
            Problem.INVALID_TOKEN -> t("Format du jeton invalide. Recopie le jeton longue durée complet, sans espace.", "Invalid token format. Copy the full long-lived token with no spaces.")
            Problem.CONFLICT -> t("Les identifiants du profil actif diffèrent de ceux du cache. Choisis la connexion dans Réglages avant de réessayer.", "The active profile credentials differ from the cache. Choose the connection in Settings before retrying.")
            Problem.AUTH -> t("Home Assistant refuse le jeton. Il peut être expiré, révoqué ou provenir d’une autre instance.", "Home Assistant rejected the token. It may be expired, revoked or from another instance.")
            Problem.REDIRECT -> t("L’adresse renvoie une redirection. Utilise directement l’adresse et le port finaux de Home Assistant ; le jeton n’est jamais retransmis.", "The address redirects. Use the final Home Assistant address and port directly; the token is never forwarded.")
            Problem.API_NOT_FOUND -> t("Le serveur répond mais l’API Home Assistant est absente. Vérifie l’adresse et le port (8123 standard, ou celui de ton proxy).", "The server responds but the Home Assistant API is missing. Check the address and port (8123 standard, or your proxy's port).")
            Problem.SERVER -> t("Home Assistant ou son proxy est temporairement indisponible.", "Home Assistant or its proxy is temporarily unavailable.")
            Problem.BAD_RESPONSE -> t("Le serveur répond, mais pas avec l’API Home Assistant attendue. Vérifie que tu n’utilises pas une page de connexion ou Ingress.", "The server responds, but not with the expected Home Assistant API. Check that you are not using a login or Ingress page.")
            Problem.DNS -> t("Nom de serveur introuvable. Vérifie l’adresse ou le DNS de Tailscale.", "Server name not found. Check the address or Tailscale DNS.")
            Problem.REFUSED -> t("Connexion refusée. Vérifie le port, le réseau et que Home Assistant est démarré.", "Connection refused. Check the port, network and that Home Assistant is running.")
            Problem.TIMEOUT -> t("Délai de connexion dépassé. Vérifie le Wi-Fi ou Tailscale et l’adresse du serveur.", "Connection timed out. Check Wi-Fi or Tailscale and the server address.")
            Problem.TLS -> t("Vérification HTTPS impossible. Vérifie le certificat et le protocole ; aucun certificat n’est ignoré.", "HTTPS verification failed. Check certificate and protocol; no certificate checks are bypassed.")
            Problem.TRANSPORT -> t("Serveur inaccessible. Vérifie le réseau, Tailscale, l’adresse et le port.", "Server unreachable. Check network, Tailscale, address and port.")
            Problem.HTTP -> t("Home Assistant n’a pas accepté la requête.", "Home Assistant did not accept the request.")
            Problem.OFFLINE -> t("Le mode hors ligne bloque les connexions. Désactive-le pour tester Home Assistant.", "Offline mode blocks connections. Disable it to test Home Assistant.")
        }
        return if (status != null) "$message (HTTP $status)" else message
    }
}
