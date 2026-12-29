package fr.kobrax.remote

import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException

class SlicerHandshakeTest {
    private val base = "http://192.168.10.9:8098"
    private val token = "synthetic-bearer-0123456789-abcdefghijk"
    private val path = SlicerMachineProfiles.profilesPath("Anycubic Kobra 4 0.4 nozzle")
    private fun response(code: Int, body: String, onRequest: (Request) -> Unit = {}): OkHttpClient =
        OkHttpClient.Builder().addInterceptor { chain ->
            onRequest(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("mock")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()

    @Test fun healthIsUnauthenticatedAndProfilesUseOnlyHaBearerAndExactMachine() {
        val health = SlicerHandshake.request(base, token, "/health")
        assertNull(health.header("Authorization"))
        assertEquals("/health", health.url.encodedPath)
        assertTrue(SlicerHandshake.json(response(200, """{"engine":"OrcaSlicer","ok":true,"addon_version":"0.6.15-alpha"}"""), health).optBoolean("ok"))
        val req = SlicerHandshake.request(base, token, path)
        assertEquals("Bearer $token", req.header("Authorization"))
        assertEquals("Anycubic Kobra 4 0.4 nozzle", req.url.queryParameter("machine"))
        val json = """{"machine":"Anycubic Kobra 4 0.4 nozzle","machine_model":"Anycubic Kobra 4","nozzle":"0.4","machine_selection":true,"processes":["0.20mm Standard"],"filaments":["Anycubic PLA"],"status":{"machine":true,"engine":true},"bed_temperature_max":100,"layer_height_min":0.05,"layer_height_max":0.32}"""
        val result = SlicerHandshake.json(response(200, json) { assertEquals("Bearer $token", it.header("Authorization")) }, req, true)
        assertEquals("Anycubic Kobra 4 0.4 nozzle", SlicerMachineProfiles.parse("Anycubic Kobra 4 0.4 nozzle", result).machine)
    }

    @Test fun privateDirectEndpointAndValidTokenAreMandatory() {
        for (invalid in listOf("https://public.example.com:8098", "http://192.168.10.9:80", "$base/api/hassio_ingress/session")) {
            assertEquals(SlicerHandshake.Problem.INVALID_URL,
                assertThrows(SlicerHandshake.Failure::class.java) { SlicerHandshake.request(invalid, token, path) }.problem)
        }
        for (invalid in listOf("", "short", token+"\n", token+" ")) {
            assertEquals(SlicerHandshake.Problem.INVALID_TOKEN,
                assertThrows(SlicerHandshake.Failure::class.java) { SlicerHandshake.request(base, invalid, path) }.problem)
        }
        assertThrows(SlicerHandshake.Failure::class.java) { SlicerHandshake.request(base, token, "/") }
    }

    @Test fun classifiesSpecificServerFailuresWithoutLeakingResponseOrToken() {
        val request = SlicerHandshake.request(base, token, path)
        val cases = listOf(
            Triple(401, "Jeton Home Assistant refusé.", SlicerHandshake.Problem.AUTH),
            Triple(503, "Adresse Home Assistant invalide dans la configuration du slicer.", SlicerHandshake.Problem.HA_CONFIG),
            Triple(503, "Impossible de joindre Home Assistant pour vérifier la connexion.", SlicerHandshake.Problem.HA_UNREACHABLE),
            Triple(503, "Vérification Home Assistant temporairement indisponible.", SlicerHandshake.Problem.HA_UNREACHABLE),
            Triple(400, "Modèle ou buse non pris en charge par le slicer FDM.", SlicerHandshake.Problem.MACHINE_UNSUPPORTED),
            Triple(503, "Profils de tranchage exacts indisponibles pour une machine.", SlicerHandshake.Problem.PROFILES_UNAVAILABLE),
            Triple(404, "Not Found", SlicerHandshake.Problem.MODULE_MISMATCH),
            Triple(302, "", SlicerHandshake.Problem.REDIRECT),
            Triple(500, "Sensitive: $token", SlicerHandshake.Problem.HTTP)
        )
        for ((code, detail, problem) in cases) {
            val failure = assertThrows(SlicerHandshake.Failure::class.java) {
                SlicerHandshake.json(response(code, JSONObject().put("detail", detail).toString()), request, true)
            }
            assertEquals(problem, failure.problem)
            assertFalse(failure.message.orEmpty().contains(token))
        }
    }

    @Test fun distinguishesTransportAndNonJsonFromAuthentication() {
        val req = SlicerHandshake.request(base, token, path)
        val cases = listOf(SocketTimeoutException("private token $token") to SlicerHandshake.Problem.TIMEOUT,
            SSLException("private token $token") to SlicerHandshake.Problem.TLS,
            java.io.IOException("private token $token") to SlicerHandshake.Problem.TRANSPORT)
        for ((exception, problem) in cases) {
            val client = OkHttpClient.Builder().addInterceptor { throw exception }.build()
            val failure = assertThrows(SlicerHandshake.Failure::class.java) { SlicerHandshake.json(client, req) }
            assertEquals(problem, failure.problem)
            assertFalse(failure.message.orEmpty().contains(token))
        }
        assertEquals(SlicerHandshake.Problem.BAD_RESPONSE,
            assertThrows(SlicerHandshake.Failure::class.java) { SlicerHandshake.json(response(200, "<html>Ingress</html>"), req) }.problem)
    }

    @Test fun doesNotFollowRedirectOrResendAuthorization() {
        val server = okhttp3.mockwebserver.MockWebServer()
        val destination = okhttp3.mockwebserver.MockWebServer()
        server.start(); destination.start()
        try {
            server.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(307).addHeader("Location", destination.url("/stolen")))
            val client = OkHttpClient.Builder().followRedirects(true).addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().url(server.url(chain.request().url.encodedPath)).build())
            }.build()
            val failure = assertThrows(SlicerHandshake.Failure::class.java) {
                SlicerHandshake.json(client, SlicerHandshake.request(base, token, path))
            }
            assertEquals(SlicerHandshake.Problem.REDIRECT, failure.problem)
            assertEquals(1, server.requestCount)
            assertEquals(0, destination.requestCount)
        } finally { server.shutdown(); destination.shutdown() }
    }
    @Test fun directHaMarkerCannotBeConfusedWithHtmlLogin() {
        assertTrue(SlicerHandshake.haApiConfirmed("""{"message":"API running."}"""))
        assertFalse(SlicerHandshake.haApiConfirmed("<html><form>Sign in</form></html>"))
        assertFalse(SlicerHandshake.haApiConfirmed("""{"ok":true}"""))
    }
}
