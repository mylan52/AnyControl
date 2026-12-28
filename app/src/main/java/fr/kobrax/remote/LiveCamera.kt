package fr.kobrax.remote

import okhttp3.*
import org.json.JSONObject
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** One viewer's resources. Closing is permanent and cancels all attached calls/sockets. */
internal class LiveCameraSession {
    private val closed = AtomicBoolean(false)
    private val cleanup = mutableListOf<() -> Unit>()
    val active: Boolean get() = !closed.get()
    fun attach(cancel: () -> Unit) {
        synchronized(cleanup) {
            if (active) cleanup.add(cancel) else cancel()
        }
    }
    fun close() {
        synchronized(cleanup) {
            if (!closed.compareAndSet(false, true)) return
            cleanup.forEach { runCatching { it() } }
            cleanup.clear()
        }
    }
    fun requireActive() { if (!active) throw IOException("Flux fermé.") }
}

/** HA camera streaming transport: authenticated WS HLS negotiation or one MJPEG HTTP request. */
internal object LiveCamera {
    enum class Mode { HLS, MJPEG }
    private val entityPattern = Regex("^camera\\.[a-z0-9_]+$")
    private val streamPrefix = Regex("^/api/hls/[a-fA-F0-9]{64}/master_playlist\\.m3u8$")
    fun mode(state: JSONObject): Mode {
        val feature = state.optJSONObject("attributes")?.optInt("supported_features", -1) ?: -1
        if (feature < 0) throw IOException("Capacité vidéo inconnue.")
        return if ((feature and 2) != 0) Mode.HLS else Mode.MJPEG // CameraEntityFeature.STREAM
    }
    fun verifiedIdentity(device: PrinterEntityDiscovery.Device?, entity: PrinterEntityDiscovery.Entity?, model: String?): Boolean =
        device != null && entity != null && model != null &&
            CentralHaProfiles.deviceEligible(device, model) && CameraAccessoryDiscovery.matchesRole(device, entity, "camera")

    private fun checkedEntity(entity: String): String {
        if (!entityPattern.matches(entity)) throw IOException("Caméra invalide.")
        return entity
    }
    fun mjpegRequest(credentials: HomeAssistantConnection.Credentials, entity: String): Request =
        HomeAssistantConnection.request(credentials, "/api/camera_proxy_stream/${checkedEntity(entity)}")
            .newBuilder().header("Accept", "multipart/x-mixed-replace").build()

    /** The path is minted by HA camera/stream and includes an opaque stream identifier.
     * It is never shown or persisted. No general HA bearer is in a URL. */
    class HlsScope private constructor(private val base: HttpUrl, private val directory: String, val url: HttpUrl) {
        companion object {
            fun parse(credentials: HomeAssistantConnection.Credentials, path: String): HlsScope {
                if (!streamPrefix.matches(path)) throw IOException("Adresse vidéo Home Assistant non reconnue.")
                val base = Request.Builder().url(credentials.base).build().url
                val url = base.resolve(path) ?: throw IOException("Adresse vidéo invalide.")
                return HlsScope(base, path.substringBeforeLast('/') + "/", url)
            }
        }
        fun permits(candidate: HttpUrl): Boolean =
            candidate.scheme == base.scheme && candidate.host == base.host && candidate.port == base.port &&
                candidate.username.isEmpty() && candidate.password.isEmpty() && candidate.fragment == null &&
                candidate.encodedPath.startsWith(directory) &&
                candidate.encodedPath.removePrefix(directory).matches(Regex("(?:master_playlist\\.m3u8|playlist\\.m3u8|init\\.mp4|segment/[0-9]+(?:\\.[0-9]+)?\\.m4s)")) &&
                candidate.queryParameterNames.all { it in setOf("_HLS_msn", "_HLS_part", "_HLS_skip") }
        /** Dedicated, no redirects and no authorization header, even on an allowed segment.
         * HA HLS uses its opaque stream identifier for access. */
        fun client(session: LiveCameraSession, http: OkHttpClient): OkHttpClient {
            val client = http.newBuilder().dispatcher(Dispatcher()).cache(null)
                .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                .callTimeout(35, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
                .addInterceptor { chain ->
                    session.requireActive()
                    if (!permits(chain.request().url)) throw IOException("Ressource vidéo hors du flux autorisé.")
                    chain.proceed(chain.request().newBuilder().removeHeader("Authorization").build())
                }.build()
            session.attach { client.dispatcher.cancelAll() }
            return client
        }
        override fun toString() = "HlsScope(redacted)"
    }

    fun hlsScope(session: LiveCameraSession, http: OkHttpClient,
                 credentials: HomeAssistantConnection.Credentials, entity: String): HlsScope {
        session.requireActive()
        val checked = checkedEntity(entity)
        val done = CountDownLatch(1)
        var scope: HlsScope? = null
        var error: String? = null
        fun fail(message: String) { error = message; done.countDown() }
        val socket = http.newBuilder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
            .newWebSocket(Request.Builder().url(credentials.base + "/api/websocket").build(), object : WebSocketListener() {
                private var phase = 0
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (!session.active || done.count == 0L) return
                    try {
                        val response = JSONObject(text)
                        when (response.optString("type")) {
                            "auth_required" -> if (phase == 0) {
                                phase = 1
                                if (!webSocket.send(JSONObject().put("type", "auth").put("access_token", credentials.token).toString()))
                                    fail("Authentification vidéo impossible.")
                            } else fail("Réponse vidéo inattendue.")
                            "auth_invalid" -> fail("Jeton Home Assistant refusé.")
                            "auth_ok" -> if (phase == 1) {
                                phase = 2
                                if (!webSocket.send(JSONObject().put("id", 1).put("type", "camera/stream")
                                        .put("entity_id", checked).put("format", "hls").toString())) fail("Demande vidéo impossible.")
                            } else fail("Réponse vidéo inattendue.")
                            "result" -> if (phase == 2 && response.optInt("id") == 1) {
                                if (!response.optBoolean("success")) fail("Flux HLS indisponible sur Home Assistant.")
                                else {
                                    scope = HlsScope.parse(credentials, response.optJSONObject("result")?.optString("url").orEmpty())
                                    done.countDown()
                                }
                            }
                        }
                    } catch (_: Exception) { fail("Réponse vidéo Home Assistant invalide.") }
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (done.count != 0L) fail("Connexion vidéo Home Assistant impossible.")
                }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (done.count != 0L) fail("Connexion vidéo fermée.")
                }
            })
        session.attach { socket.cancel(); done.countDown() }
        try {
            if (!done.await(40, TimeUnit.SECONDS)) throw IOException("Délai de connexion vidéo dépassé.")
            session.requireActive()
            error?.let { throw IOException(it) }
            return scope ?: throw IOException("Flux HLS indisponible.")
        } finally { socket.cancel() }
    }

    fun mjpeg(session: LiveCameraSession, http: OkHttpClient, credentials: HomeAssistantConnection.Credentials,
              entity: String, frame: (ByteArray) -> Unit) {
        session.requireActive()
        val call = http.newBuilder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .callTimeout(0, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
            .newCall(mjpegRequest(credentials, entity))
        session.attach { call.cancel() }
        session.requireActive()
        call.execute().use { response ->
            if (!response.isSuccessful) throw IOException("Flux MJPEG indisponible (HTTP ${response.code}).")
            val body = response.body ?: throw IOException("Flux vidéo vide.")
            val parser = MultipartJpeg(body.byteStream(), response.header("Content-Type").orEmpty())
            while (session.active) {
                val bytes = parser.next() ?: throw EOFException("Flux MJPEG terminé.")
                if (session.active) frame(bytes)
            }
        }
    }

    /** HA async_get_still_stream emits multipart with Content-Length for every JPEG.
     * Never label a standalone JPEG or repeated /api/camera_proxy fetch as live. */
    class MultipartJpeg(private val input: InputStream, contentType: String) {
        private val boundary: String
        init {
            val parts = contentType.split(';')
            if (!parts.first().trim().equals("multipart/x-mixed-replace", true))
                throw IOException("Home Assistant n’a pas fourni un flux MJPEG continu.")
            val value = parts.drop(1).map { it.trim() }.singleOrNull { it.substringBefore('=').trim().equals("boundary", true) }
                ?.substringAfter('=')?.trim()?.removeSurrounding("\"") ?: ""
            if (!value.matches(Regex("[a-zA-Z0-9_.-]{1,70}"))) throw IOException("Séparateur MJPEG invalide.")
            boundary = "--" + value
        }
        private fun line(): String? {
            val out = java.io.ByteArrayOutputStream()
            while (out.size() <= 8192) {
                val b = input.read()
                if (b < 0) return if (out.size() == 0) null else throw EOFException("Flux MJPEG incomplet.")
                if (b == 10) return out.toString("US-ASCII").trimEnd('\r')
                out.write(b)
            }
            throw IOException("En-tête MJPEG trop long.")
        }
        fun next(): ByteArray? {
            var separator = line() ?: return null
            if (separator.isEmpty()) separator = line() ?: return null
            if (separator == boundary + "--") return null
            // Some HA versions specify an already-prefixed boundary in Content-Type.
            if (separator != boundary && !(boundary.startsWith("----") && separator == boundary.removePrefix("--")))
                throw IOException("Séparateur vidéo inattendu.")
            val headers = linkedMapOf<String, String>()
            for (i in 0..15) {
                val header = line() ?: throw EOFException("En-tête MJPEG incomplet.")
                if (header.isEmpty()) break
                if (i == 15 || ':' !in header) throw IOException("En-tête MJPEG invalide.")
                val key = header.substringBefore(':').trim().lowercase(java.util.Locale.ROOT)
                if (headers.put(key, header.substringAfter(':').trim()) != null) throw IOException("En-tête MJPEG ambigu.")
            }
            val length = headers["content-length"]?.toIntOrNull() ?: 0
            if (headers["content-type"]?.substringBefore(';')?.trim()?.lowercase(java.util.Locale.ROOT) != "image/jpeg" ||
                length !in 4..(12 * 1024 * 1024)) throw IOException("Image MJPEG invalide.")
            val data = ByteArray(length)
            var offset = 0
            while (offset < data.size) {
                val read = input.read(data, offset, data.size - offset)
                if (read <= 0) throw EOFException("Image MJPEG tronquée.")
                offset += read
            }
            if (data[0] != 0xff.toByte() || data[1] != 0xd8.toByte() ||
                data[data.lastIndex - 1] != 0xff.toByte() || data.last() != 0xd9.toByte())
                throw IOException("Image JPEG invalide.")
            return data
        }
    }
}
