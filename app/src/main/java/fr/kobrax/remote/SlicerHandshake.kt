package fr.kobrax.remote

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException

/** Diagnose the Android API path independently of HA Ingress. Never expose raw
 * response bodies, endpoint exceptions, tokens or headers in UI errors. */
internal object SlicerHandshake {
    enum class Problem { INVALID_URL, INVALID_TOKEN, AUTH, HA_CONFIG, HA_UNREACHABLE, MACHINE_UNSUPPORTED,
        PROFILES_UNAVAILABLE, MODULE_MISMATCH, REDIRECT, TLS, TIMEOUT, TRANSPORT, HTTP, BAD_RESPONSE }
    class Failure(val problem: Problem, val status: Int? = null) : IOException(caption(problem, status))

    /** HA's /api/ returns the fixed API-running JSON marker, never an HTML login page. */
    fun haApiConfirmed(body: String): Boolean =
        try { JSONObject(body).optString("message") == "API running." } catch (_: Exception) { false }

    fun tokenValid(token: String): Boolean = token.length in 32..4096 && token.all { it.code in 33..126 }

    fun classify(status: Int, body: String, profiles: Boolean): Problem {
        val detail = try { JSONObject(body).optString("detail") } catch (_: Exception) { "" }
        return when {
            status in 300..399 -> Problem.REDIRECT
            status == 401 || status == 403 -> Problem.AUTH
            status == 503 && detail == "Adresse Home Assistant invalide dans la configuration du slicer." -> Problem.HA_CONFIG
            status == 503 && detail in setOf("Vérification Home Assistant temporairement indisponible.", "Impossible de joindre Home Assistant pour vérifier la connexion.") -> Problem.HA_UNREACHABLE
            profiles && status == 400 -> Problem.MACHINE_UNSUPPORTED
            profiles && status == 503 && detail.startsWith("Profils de tranchage exacts indisponibles pour ") -> Problem.PROFILES_UNAVAILABLE
            status == 404 -> Problem.MODULE_MISMATCH
            else -> Problem.HTTP
        }
    }

    fun caption(problem: Problem, status: Int? = null, english: Boolean = false): String {
        fun text(fr: String, en: String) = if (english) en else fr
        val explanation = when (problem) {
            Problem.INVALID_URL -> text("Adresse du slicer invalide. Vérifie l’IPv4 privée/Tailscale sur le port 8098.", "Invalid slicer address. Check the private/Tailscale IPv4 on port 8098.")
            Problem.INVALID_TOKEN -> text("Jeton Home Assistant invalide ou manquant. Vérifie la connexion Home Assistant.", "Missing or invalid Home Assistant token. Check the Home Assistant connection.")
            Problem.AUTH -> text("Le slicer refuse l’authentification Home Assistant. Vérifie le jeton et l’instance configurée dans le module.", "The slicer rejected Home Assistant authentication. Check the token and the instance configured in the add-on.")
            Problem.HA_CONFIG -> text("L’adresse Home Assistant configurée dans le module slicer est invalide.", "The Home Assistant address in the slicer add-on configuration is invalid.")
            Problem.HA_UNREACHABLE -> text("Le module slicer répond mais ne peut pas vérifier l’authentification auprès de Home Assistant. Vérifie ha_api_url et le réseau du Raspberry Pi.", "The slicer responds but cannot verify authentication with Home Assistant. Check ha_api_url and Raspberry Pi connectivity.")
            Problem.MACHINE_UNSUPPORTED -> text("Connexion au module établie, mais ce modèle ou diamètre exact n’est pas reconnu.", "Connected to the add-on, but this exact model or nozzle diameter is not supported.")
            Problem.PROFILES_UNAVAILABLE -> text("Connexion au module établie, mais ses profils exacts sont indisponibles.", "Connected to the add-on, but the exact profiles are unavailable.")
            Problem.MODULE_MISMATCH -> text("L’API slicer attendue est absente. Vérifie l’adresse du module sur le port 8098 et sa version.", "Expected slicer API not found. Check the add-on address on port 8098 and its version.")
            Problem.REDIRECT -> text("Le slicer renvoie une redirection non autorisée. Utilise son adresse directe, pas l’interface Ingress.", "Slicer returned a disallowed redirect. Use its direct address, not the Ingress interface.")
            Problem.TLS -> text("La vérification HTTPS a échoué. Le module standard utilise HTTP sur son port privé 8098 ; vérifie le protocole.", "HTTPS verification failed. The standard add-on uses HTTP on private port 8098; check the protocol.")
            Problem.TIMEOUT -> text("Délai expiré. Vérifie Tailscale, le réseau et que le module est démarré.", "Timed out. Check Tailscale, the network and that the add-on is running.")
            Problem.TRANSPORT -> text("Le module slicer ne répond pas. Vérifie l’adresse, le port 8098, Tailscale et l’état du module.", "Slicer add-on unreachable. Check address, port 8098, Tailscale and add-on status.")
            Problem.HTTP -> text("Le module a rejeté la requête.", "The add-on rejected the request.")
            Problem.BAD_RESPONSE -> text("Réponse du module non conforme ; aucune connexion n’est confirmée.", "Unexpected add-on response; no connection is confirmed.")
        }
        return if (status != null) "$explanation (HTTP $status)" else explanation
    }

    fun request(base: String, token: String?, path: String): Request {
        if (!SlicerConnection.allowed(base)) throw Failure(Problem.INVALID_URL)
        if (path != "/health" && path != "/api/machines" && !path.startsWith("/api/profiles?machine="))
            throw Failure(Problem.BAD_RESPONSE)
        val builder = Request.Builder().url(base + path).get().header("Accept", "application/json")
        if (path != "/health") {
            if (token == null || !tokenValid(token)) throw Failure(Problem.INVALID_TOKEN)
            builder.header("Authorization", "Bearer $token")
        }
        return builder.build()
    }

    fun json(client: OkHttpClient, request: Request, profiles: Boolean = false): JSONObject {
        try {
            // No redirect is authorized; especially never send a token to a redirected origin.
            val noRedirect = client.newBuilder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
            return noRedirect.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) throw Failure(classify(response.code, body, profiles), response.code)
                try { JSONObject(body) } catch (_: Exception) { throw Failure(Problem.BAD_RESPONSE) }
            }
        } catch (e: Failure) { throw e }
        catch (_: SSLException) { throw Failure(Problem.TLS) }
        catch (_: SocketTimeoutException) { throw Failure(Problem.TIMEOUT) }
        catch (_: IOException) { throw Failure(Problem.TRANSPORT) }
    }
}
