package fr.kobrax.remote

import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Read-only HA WebSocket registry client, used on a worker thread. */
object HomeAssistantRegistry {
    data class Snapshot(val devices: List<PrinterEntityDiscovery.Device>, val entities: List<PrinterEntityDiscovery.Entity>)
    fun read(client: OkHttpClient, base: String, token: String): Snapshot {
        val credentials = HomeAssistantConnection.credentials(base, token)
        val done = CountDownLatch(1)
        var devices: JSONArray? = null; var entities: JSONArray? = null; var failure: String? = null
        fun fail(message: String) { failure = message; done.countDown() }
        val socket = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
            .newWebSocket(Request.Builder().url(credentials.base + "/api/websocket").build(), object : WebSocketListener() {
            private var phase = 0
            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val json = JSONObject(text)
                    when (json.optString("type")) {
                        "auth_required" -> if (phase == 0) {
                            phase = 1
                            if (!webSocket.send(JSONObject().put("type", "auth").put("access_token", credentials.token).toString())) fail("Authentification WebSocket impossible.")
                        } else fail("Réponse d’authentification inattendue.")
                        "auth_invalid" -> fail("Jeton Home Assistant refusé.")
                        "auth_ok" -> if (phase == 1) {
                            phase = 2
                            if (!webSocket.send(JSONObject().put("id", 1).put("type", "config/device_registry/list").toString()) ||
                                !webSocket.send(JSONObject().put("id", 2).put("type", "config/entity_registry/list").toString())) fail("Lecture des registres impossible.")
                        } else fail("Réponse d’authentification inattendue.")
                        "result" -> if (phase == 2) {
                            val id = json.optInt("id")
                            if (id !in 1..2) return
                            if (!json.optBoolean("success")) { fail("Accès au registre Home Assistant refusé."); return }
                            val result = json.optJSONArray("result") ?: throw IOException("Registre invalide")
                            if (id == 1) devices = result else entities = result
                            if (devices != null && entities != null) done.countDown()
                        }
                    }
                } catch (_: Exception) { fail("Réponse du registre invalide.") }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { fail("Connexion WebSocket Home Assistant impossible.") }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { if (devices == null || entities == null) fail("Connexion au registre fermée.") }
        })
        try {
            if (!done.await(25, TimeUnit.SECONDS)) throw IOException("Délai de lecture des registres dépassé.")
            failure?.let { throw IOException(it) }
            val d = devices ?: throw IOException("Registre appareils absent.")
            val e = entities ?: throw IOException("Registre entités absent.")
            fun JSONObject.str(key: String) = if (isNull(key)) "" else optString(key, "")
            return Snapshot((0 until d.length()).mapNotNull { i -> d.optJSONObject(i)?.let {
                val identifiers = it.optJSONArray("identifiers")
                val pairs = (0 until (identifiers?.length() ?: 0)).mapNotNull identifier@ { j ->
                    val pair = identifiers?.optJSONArray(j) ?: return@identifier null
                    if (pair.length() != 2) return@identifier null
                    val domain = pair.optString(0); val value = pair.optString(1)
                    if (domain.isBlank() || value.isBlank()) null else domain to value
                }.toSet()
                PrinterEntityDiscovery.Device(it.str("id"), it.str("model"), it.str("manufacturer"),
                    it.str("name_by_user").ifBlank { it.str("name") }, !it.isNull("disabled_by"),
                    it.str("via_device_id"), pairs, it.str("configuration_url"))
            } }, (0 until e.length()).mapNotNull { i -> e.optJSONObject(i)?.let {
                PrinterEntityDiscovery.Entity(it.str("entity_id"), it.str("device_id"), it.str("original_name"), it.str("translation_key"), !it.isNull("disabled_by"), it.str("platform"), it.str("unique_id"), it.str("name"))
            } })
        } finally { socket.cancel() }
    }
}
