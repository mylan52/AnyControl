package fr.kobrax.remote

import okhttp3.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class LiveCameraTest {
    private val http = OkHttpClient()
    private val jpeg1 = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 1, 0xff.toByte(), 0xd9.toByte())
    private val jpeg2 = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 2, 0xff.toByte(), 0xd9.toByte())
    private val id = "a".repeat(64)
    private val path = "/api/hls/$id/master_playlist.m3u8"
    private fun multipart(vararg frames: ByteArray): ByteArray = java.io.ByteArrayOutputStream().use { out ->
        frames.forEach {
            out.write("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${it.size}\r\n\r\n".toByteArray())
            out.write(it)
            out.write("\r\n".toByteArray())
        }
        out.write("--frame--\r\n".toByteArray())
        out.toByteArray()
    }
    private fun credentials(server: MockWebServer) = HomeAssistantConnection.credentials(server.url("/").toString(), "test-bearer")

    @Test fun streamFeatureSelectsHlsAndZeroSelectsMjpeg() {
        fun state(features: Int) = JSONObject().put("attributes", JSONObject().put("supported_features", features))
        assertEquals(LiveCamera.Mode.HLS, LiveCamera.mode(state(2)))
        assertEquals(LiveCamera.Mode.HLS, LiveCamera.mode(state(3)))
        assertEquals(LiveCamera.Mode.MJPEG, LiveCamera.mode(state(0)))
        assertThrows(IOException::class.java) { LiveCamera.mode(JSONObject()) }
    }

    @Test fun multipartReadsSuccessiveFramesAndEnds() {
        val parser = LiveCamera.MultipartJpeg(multipart(jpeg1,jpeg2).inputStream(),"multipart/x-mixed-replace; boundary=\"frame\"")
        assertArrayEquals(jpeg1,parser.next())
        assertArrayEquals(jpeg2,parser.next())
        assertNull(parser.next())
        assertThrows(IOException::class.java) { LiveCamera.MultipartJpeg(jpeg1.inputStream(),"image/jpeg") }
    }

    @Test fun multipartRejectsTruncationHugeLengthsAndNonJpegs() {
        fun parser(text: String) = LiveCamera.MultipartJpeg(text.toByteArray().inputStream(),"multipart/x-mixed-replace; boundary=frame")
        assertThrows(IOException::class.java) { parser("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: 999999999\r\n\r\n").next() }
        assertThrows(IOException::class.java) { parser("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: 10\r\n\r\nabc").next() }
        assertThrows(IOException::class.java) { parser("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: 4\r\n\r\nABCD").next() }
    }

    @Test fun mjpegSingleAuthenticatedRequestAndTwoFramesThenCancel() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type","multipart/x-mixed-replace; boundary=frame")
                .setBody(okio.Buffer().write(multipart(jpeg1,jpeg2))))
            val session = LiveCameraSession()
            val found = mutableListOf<ByteArray>()
            LiveCamera.mjpeg(session,http,credentials(server),"camera.selected") {
                found.add(it)
                if (found.size == 2) session.close()
            }
            assertEquals(2,found.size)
            assertArrayEquals(jpeg2,found[1])
            val req = server.takeRequest(1,TimeUnit.SECONDS)!!
            assertEquals("/api/camera_proxy_stream/camera.selected",req.path)
            assertEquals("Bearer test-bearer",req.getHeader("Authorization"))
            assertEquals(1,server.requestCount)
        }
    }

    @Test fun mjpegNeverFollowsRedirectOrAcceptsSingleSnapshot() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/api/camera_proxy/camera.other"))
            assertThrows(IOException::class.java) { LiveCamera.mjpeg(LiveCameraSession(),http,credentials(server),"camera.selected") { fail() } }
            assertEquals(1,server.requestCount)
            server.enqueue(MockResponse().setHeader("Content-Type","image/jpeg").setBody(okio.Buffer().write(jpeg1)))
            assertThrows(IOException::class.java) { LiveCamera.mjpeg(LiveCameraSession(),http,credentials(server),"camera.selected") { fail() } }
            assertEquals(2,server.requestCount)
        }
    }

    @Test fun hlsWebsocketUsesActualSelectedCameraAndTokenOnlyInAuthMessage() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().withWebSocketUpgrade(object: WebSocketListener() {
                override fun onOpen(webSocket: WebSocket,response: Response) {
                    webSocket.send("""{"type":"auth_required"}""")
                }
                override fun onMessage(webSocket: WebSocket,text: String) {
                    val message = JSONObject(text)
                    if(message.optString("type") == "auth") {
                        assertEquals("test-bearer",message.optString("access_token"))
                        webSocket.send("""{"type":"auth_ok"}""")
                    } else {
                        assertEquals("camera.selected",message.optString("entity_id"))
                        assertEquals("camera/stream",message.optString("type"))
                        assertEquals("hls",message.optString("format"))
                        assertFalse(message.has("access_token"))
                        webSocket.send(JSONObject().put("type","result").put("id",1).put("success",true).put("result",JSONObject().put("url",path)).toString())
                    }
                }
            }))
            val session = LiveCameraSession()
            val scope = LiveCamera.hlsScope(session,http,credentials(server),"camera.selected")
            assertEquals(path,scope.url.encodedPath)
            assertFalse(scope.toString().contains(id))
            val req = server.takeRequest(1,TimeUnit.SECONDS)!!
            assertEquals("/api/websocket",req.path)
            assertNull(req.getHeader("Authorization"))
            session.close()
        }
    }

    @Test fun hlsOnlySameOriginAndSameStreamMasterPlaylistInitAndSegmentRequests() {
        MockWebServer().use { server ->
            val cred = credentials(server)
            val scope = LiveCamera.HlsScope.parse(cred,path)
            val session = LiveCameraSession()
            val client = scope.client(session,http)
            for (relative in listOf("master_playlist.m3u8", "playlist.m3u8?_HLS_msn=3&_HLS_part=1", "init.mp4", "segment/3.m4s", "segment/3.2.m4s")) {
                server.enqueue(MockResponse().setBody(if (relative.contains("m3u8")) "#EXTM3U" else "segment"))
                val url = scope.url.resolve(relative)!!
                assertTrue(relative,scope.permits(url))
                client.newCall(Request.Builder().url(url).header("Authorization","Bearer must-not-leak").build()).execute().use { assertTrue(it.isSuccessful) }
                assertNull(server.takeRequest(1,TimeUnit.SECONDS)!!.getHeader("Authorization"))
            }
            val forbidden = listOf("https://example.com$path", "http://example.com$path",
                server.url("/api/camera_proxy/camera.other").toString(),
                server.url("/api/hls/${"b".repeat(64)}/playlist.m3u8").toString(),
                scope.url.resolve("segment/../other.m4s")!!.toString(),
                scope.url.resolve("playlist.m3u8?token=forbidden")!!.toString())
            for (url in forbidden)
                assertThrows(IOException::class.java) { client.newCall(Request.Builder().url(url).build()).execute().close() }
            assertEquals(5,server.requestCount)
            assertThrows(IOException::class.java) { LiveCamera.HlsScope.parse(cred,"https://not-ha.example$path") }
            session.close()
            assertThrows(IOException::class.java) { client.newCall(Request.Builder().url(scope.url).build()).execute().close() }
        }
    }

    @Test fun cancelledSessionCannotStartOrAttachResources() {
        val session = LiveCameraSession()
        var cancels = 0
        session.attach { cancels++ }
        session.close()
        session.close()
        session.attach { cancels++ }
        assertEquals(2,cancels)
        assertFalse(session.active)
        assertThrows(IOException::class.java) { session.requireActive() }
    }

    @Test fun sessionCancelsBlockedMjpegRead() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE))
            val session = LiveCameraSession()
            val terminated = java.util.concurrent.CountDownLatch(1)
            val worker = thread {
                try { LiveCamera.mjpeg(session,http,credentials(server),"camera.selected") { fail() } }
                catch (_: IOException) {}
                finally { terminated.countDown() }
            }
            assertNotNull(server.takeRequest(2,TimeUnit.SECONDS))
            session.close()
            assertTrue(terminated.await(2,TimeUnit.SECONDS))
            worker.join()
        }
    }

    @Test fun exactSelectedPrinterRequired() {
        val x = PrinterEntityDiscovery.Device("x","Anycubic Kobra X","Anycubic","Printer X", identifiers=setOf("anycubic" to "SERIAL-X"))
        val camera = PrinterEntityDiscovery.Entity("camera.x",x.id,"Camera","camera",false,"anycubic","SERIAL-X_camera","")
        assertTrue(LiveCamera.verifiedIdentity(x,camera,x.model))
        assertFalse(LiveCamera.verifiedIdentity(x,camera.copy(deviceId="other"),x.model))
        assertFalse(LiveCamera.verifiedIdentity(x,camera.copy(uniqueId="SERIAL-Z_camera"),x.model))
        assertFalse(LiveCamera.verifiedIdentity(x,camera,"Anycubic Kobra 4"))
        assertFalse(LiveCamera.verifiedIdentity(x,camera.copy(disabled=true),x.model))
    }
}
