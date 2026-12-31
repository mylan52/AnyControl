package fr.kobrax.remote

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

class HomeAssistantConnectionTest {
    private val host = "http://192.168.42.10:8123"
    private val token = "synthetic-ha-token-0123456789-abcdefghijk"
    private val other = "other-synthetic-ha-token-0123456789"

    @Test fun exactUrlsAndCopiedApiRootsNormalizeWithoutChangingPort() {
        for (ending in listOf("", "/", "/api", "/api/")) {
            assertEquals(host, HomeAssistantConnection.normalizeBase(host + ending))
        }
        assertEquals("http://100.64.10.11:80", HomeAssistantConnection.normalizeBase("http://100.64.10.11:80/api/"))
        assertEquals("https://ha.example.org:443", HomeAssistantConnection.normalizeBase("https://ha.example.org:443/api"))
        assertEquals("https://example.ts.net", HomeAssistantConnection.normalizeBase("https://example.ts.net/"))
        assertTrue(HomeAssistantConnection.sameOrigin("https://ha.example.org:443/api/", "https://HA.EXAMPLE.ORG"))
        assertFalse(HomeAssistantConnection.sameOrigin(host, "http://192.168.42.10:80"))
        assertFalse(HomeAssistantConnection.sameOrigin(host, "https://192.168.42.10:8123"))
    }

    @Test fun noPublicCleartextCredentialsRedirectPathOrWrongPort() {
        val invalid = listOf("http://example.org", "http://8.8.8.8:8123", "http://user@192.168.42.10:8123",
            "$host/api/hassio_ingress/session", "$host/login", "$host/api/%2F", "$host/?token=value", "$host#fragment",
            "http://192.168.042.10:8123", "http://192.168.42.10:0", "http://192.168.42.10:99999",
            "http://192.168.42.10:", "http://100.128.0.10:8123")
        invalid.forEach { assertNull(it, HomeAssistantConnection.normalizeBase(it)) }
        assertFalse(HomeAssistantConnection.tokenValid("alpha beta"))
        assertFalse(HomeAssistantConnection.tokenValid("inva\nlid"))
        assertTrue(HomeAssistantConnection.tokenValid("  $token  "))
    }

    @Test fun startupRestoresOnlyCompleteMatchingActiveProfilePair() {
        val recovered = HomeAssistantConnection.resolve("", "", host + "/api/", token)
        assertEquals(HomeAssistantConnection.Origin.RECOVERED_ACTIVE_PROFILE, recovered.origin)
        assertEquals(HomeAssistantConnection.Credentials(host, token), recovered.credentials)
        assertEquals(HomeAssistantConnection.Origin.RECOVERED_ACTIVE_PROFILE,
            HomeAssistantConnection.resolve(host, "", host, token).origin)
        assertEquals(HomeAssistantConnection.Origin.RECOVERED_ACTIVE_PROFILE,
            HomeAssistantConnection.resolve("", token, host, token).origin)
        assertEquals(HomeAssistantConnection.Origin.MISSING, HomeAssistantConnection.resolve("", "", null, null).origin)
        assertEquals(HomeAssistantConnection.Origin.GLOBAL, HomeAssistantConnection.resolve(host, token, null, null).origin)
        assertEquals(HomeAssistantConnection.Origin.GLOBAL,
            HomeAssistantConnection.resolve(host, token, host+"/api/", token).origin)
        assertEquals(HomeAssistantConnection.Origin.GLOBAL,
            HomeAssistantConnection.resolve("https://ha.example.org:443", token, "https://ha.example.org", token).origin)
    }

    @Test fun conflictsAreNeverSilentlyOverwrittenOrCombined() {
        for (result in listOf(
            HomeAssistantConnection.resolve("http://192.168.42.20:8123", "", host, token),
            HomeAssistantConnection.resolve("", other, host, token),
            HomeAssistantConnection.resolve(host, other, host, token),
            HomeAssistantConnection.resolve("https://other.example.org", token, host, token),
            HomeAssistantConnection.resolve("http://192.168.42.10:80", token, host, token),
            HomeAssistantConnection.resolve(host, token, "", ""),
            HomeAssistantConnection.resolve(host, token, host, "")
        )) {
            assertEquals(HomeAssistantConnection.Origin.CONFLICT, result.origin)
            assertNull(result.credentials)
        }
        assertFalse(HomeAssistantConnection.Credentials(host, token).toString().contains(token))
    }

    @Test fun apiProbeUsesExactPathAndTokenWithoutAssumingStateEntities() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"message":"API running."}"""))
            val credentials = HomeAssistantConnection.credentials(server.url("/api/").toString(), "  $token ")
            HomeAssistantConnection.probe(OkHttpClient(), HomeAssistantConnection.request(credentials))
            val req = server.takeRequest()
            assertEquals("/api/", req.path)
            assertEquals("GET", req.method)
            assertEquals("Bearer $token", req.getHeader("Authorization"))
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun wrongApiHtmlUnauthorizedAndProxyFailuresAreDistinguished() {
        MockWebServer().use { server ->
            server.start()
            val creds = HomeAssistantConnection.credentials(server.url("/").toString(), token)
            val cases = listOf(
                Triple(200, "<html>Login $token</html>", HomeAssistantConnection.Problem.BAD_RESPONSE),
                Triple(401, "private $token", HomeAssistantConnection.Problem.AUTH),
                Triple(403, "", HomeAssistantConnection.Problem.AUTH),
                Triple(404, "", HomeAssistantConnection.Problem.API_NOT_FOUND),
                Triple(502, "", HomeAssistantConnection.Problem.SERVER)
            )
            for ((code, body, problem) in cases) {
                server.enqueue(MockResponse().setResponseCode(code).setBody(body))
                val failure = assertThrows(HomeAssistantConnection.Failure::class.java) {
                    HomeAssistantConnection.probe(OkHttpClient(), HomeAssistantConnection.request(creds))
                }
                assertEquals(problem, failure.problem)
                assertFalse(failure.message.orEmpty().contains(token))
            }
            assertEquals(cases.size, server.requestCount)
        }
    }

    @Test fun redirectsAreNeverFollowedOrSentTokenToOtherPort() {
        MockWebServer().use { source -> MockWebServer().use { otherPort ->
            source.start(); otherPort.start()
            source.enqueue(MockResponse().setResponseCode(302).addHeader("Location", otherPort.url("/api/")))
            val failure = assertThrows(HomeAssistantConnection.Failure::class.java) {
                HomeAssistantConnection.probe(OkHttpClient(), HomeAssistantConnection.request(
                    HomeAssistantConnection.credentials(source.url("/").toString(), token)))
            }
            assertEquals(HomeAssistantConnection.Problem.REDIRECT, failure.problem)
            assertEquals(1, source.requestCount)
            assertEquals(0, otherPort.requestCount)
        } }
    }

    @Test fun transportFailuresSanitizeAndDifferentiate() {
        val req = HomeAssistantConnection.request(HomeAssistantConnection.credentials(host, token))
        val cases = listOf(
            UnknownHostException(token) to HomeAssistantConnection.Problem.DNS,
            SocketTimeoutException(token) to HomeAssistantConnection.Problem.TIMEOUT,
            ConnectException(token) to HomeAssistantConnection.Problem.REFUSED,
            SSLException(token) to HomeAssistantConnection.Problem.TLS
        )
        for ((exception, problem) in cases) {
            val client = OkHttpClient.Builder().addInterceptor { throw exception }.build()
            val failure = assertThrows(HomeAssistantConnection.Failure::class.java) { HomeAssistantConnection.probe(client, req) }
            assertEquals(problem, failure.problem)
            assertFalse(failure.message.orEmpty().contains(token))
        }
    }
}
