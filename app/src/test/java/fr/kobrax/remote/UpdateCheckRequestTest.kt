package fr.kobrax.remote

import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class UpdateCheckRequestTest {
    private val now = 2_000_000L
    private val ttl = 30L * 60L * 1000L

    private fun canReuse(trigger: UpdateCheckTrigger, state: String = "up_to_date") =
        UpdateCheckCache.isFresh(state, 94, 94, now - 60_000L, now, ttl, trigger.bypassCache)

    @Test fun startupAlwaysChecksWithSilentSuccessAndManualCacheRemains() {
        assertFalse(canReuse(UpdateCheckTrigger.STARTUP))
        assertFalse(UpdateCheckTrigger.STARTUP.showResult)
        assertTrue(canReuse(UpdateCheckTrigger.MANUAL))
        assertTrue(UpdateCheckTrigger.MANUAL.showResult)
        assertFalse(canReuse(UpdateCheckTrigger.FORCE))
        assertTrue(UpdateCheckTrigger.FORCE.showResult)
    }

    @Test fun interruptedAndFailedChecksCannotAdvertiseCachedSuccess() {
        assertFalse(canReuse(UpdateCheckTrigger.MANUAL, "checking"))
        assertFalse(canReuse(UpdateCheckTrigger.MANUAL, "failed"))
        assertFalse(canReuse(UpdateCheckTrigger.MANUAL, "update_available"))
    }

    @Test fun startupAfterRecentSuccessQueriesLatestPublishedReleaseNotHttpCache() {
        val dir = Files.createTempDirectory("update-http-cache").toFile()
        val server = MockWebServer()
        val cache = Cache(dir, 1024L * 1024L)
        val client = OkHttpClient.Builder().cache(cache).build()
        try {
            server.start()
            for (tag in listOf("v1.7.39-alpha", "v1.7.40-alpha")) {
                server.enqueue(MockResponse().setHeader("Cache-Control", "public, max-age=1800")
                    .setHeader("Content-Type", "application/json")
                    .setBody("""{"tag_name":"$tag"}"""))
            }
            val request = UpdateCheckRequest.build()
            assertEquals("https://api.github.com/repos/mylan52/AnyControl/releases/latest", request.url.toString())
            assertTrue(request.cacheControl.noCache)
            // First actual request: installed version current.
            val fixture = request.newBuilder().url(server.url("/releases/latest")).build()
            // Seed a genuine fresh HTTP cache entry, then test startup's real request.
            val initial = fixture.newBuilder().removeHeader("Cache-Control").build()
            client.newCall(initial).execute().use {
                assertEquals("v1.7.39-alpha", JSONObject(it.body!!.string()).getString("tag_name"))
            }
            assertTrue(canReuse(UpdateCheckTrigger.MANUAL))
            assertFalse(canReuse(UpdateCheckTrigger.STARTUP))
            client.newCall(fixture).execute().use {
                assertEquals("v1.7.40-alpha", JSONObject(it.body!!.string()).getString("tag_name"))
            }
            assertEquals(2, server.requestCount)
            server.takeRequest()
            val startup = server.takeRequest()
            assertEquals("no-cache", startup.getHeader("Cache-Control"))
            assertEquals("AnyRemote-Android", startup.getHeader("User-Agent"))
        } finally {
            cache.close()
            server.shutdown()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
            dir.deleteRecursively()
        }
    }
    /** Capture the production URL/headers before rewriting to a local fixture server. */
    private fun localClient(server: MockWebServer, requests: MutableList<okhttp3.Request>) =
        OkHttpClient.Builder().followRedirects(true).addInterceptor { chain ->
            val request = chain.request()
            requests.add(request)
            val path = request.url.encodedPath + (request.url.encodedQuery?.let { "?$it" } ?: "")
            chain.proceed(request.newBuilder().url(server.url(path)).build())
        }.build()

    @Test fun canonicalFirstAndSingleFallbackOnlyOnActual404() {
        for (resource in UpdateCheckRequest.Resource.entries) {
            MockWebServer().use { server ->
                server.start()
                server.enqueue(MockResponse().setResponseCode(404))
                server.enqueue(MockResponse().setResponseCode(200).setBody("fixture"))
                val requests = mutableListOf<okhttp3.Request>()
                UpdateCheckRequest.execute(localClient(server, requests), resource).use {
                    assertEquals(200, it.code)
                    assertEquals("fixture", it.body!!.string())
                }
                assertEquals(2, server.requestCount)
                assertEquals(2, requests.size)
                assertEquals("https://api.github.com/repos/mylan52/AnyControl" + resource.path, requests[0].url.toString())
                assertEquals("https://api.github.com/repos/mylan52/KobraXRemote" + resource.path, requests[1].url.toString())
                requests.forEach {
                    assertEquals("application/vnd.github+json", it.header("Accept"))
                    assertEquals("2022-11-28", it.header("X-GitHub-Api-Version"))
                    assertEquals("AnyRemote-Android", it.header("User-Agent"))
                    assertTrue(it.cacheControl.noCache)
                }
            }
        }
    }

    @Test fun successfulOrOtherHttpStatusNeverFallbackIncludingRedirects() {
        for (status in listOf(200, 301, 302, 307, 400, 401, 403, 429, 500, 503)) {
            MockWebServer().use { server ->
                server.start()
                server.enqueue(MockResponse().setResponseCode(status).addHeader("Location", server.url("/redirected")))
                val requests = mutableListOf<okhttp3.Request>()
                UpdateCheckRequest.execute(localClient(server, requests)).use { assertEquals(status, it.code) }
                assertEquals("HTTP $status", 1, server.requestCount)
                assertEquals(1, requests.size)
                assertTrue(requests.single().url.encodedPath.contains("/AnyControl/"))
            }
        }
    }

    @Test fun fallback404ReturnedWithoutRetryOrThirdRepository() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setResponseCode(404))
            val requests = mutableListOf<okhttp3.Request>()
            UpdateCheckRequest.execute(localClient(server, requests)).use { assertEquals(404, it.code) }
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun networkExceptionAndCancellationNeverTriggerFallback() {
        var calls = 0
        val failing = OkHttpClient.Builder().addInterceptor {
            calls++
            throw java.net.SocketTimeoutException("fixture timeout")
        }.build()
        assertThrows(java.net.SocketTimeoutException::class.java) { UpdateCheckRequest.execute(failing) }
        assertEquals(1, calls)

        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(404))
            val requests = mutableListOf<okhttp3.Request>()
            val client = localClient(server, requests)
            assertThrows(java.io.IOException::class.java) {
                UpdateCheckRequest.execute(client) { requests.isEmpty() }
            }
            assertEquals(1, server.requestCount)
            assertEquals(1, requests.size)
            assertThrows(java.io.IOException::class.java) { UpdateCheckRequest.execute(client) { false } }
            assertEquals(1, server.requestCount)
        }
    }
}
