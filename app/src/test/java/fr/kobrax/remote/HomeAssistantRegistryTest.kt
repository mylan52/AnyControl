package fr.kobrax.remote

import okhttp3.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

class HomeAssistantRegistryTest {
    @Test fun readOnlyHandshakeAndOutOfOrderResults() {
        val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
        MockWebServer().use { server ->
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send("""{"type":"auth_required"}""")
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val json = JSONObject(text); val type = json.optString("type")
                    requests.add(type)
                    when(type) {
                        "auth" -> {
                            if (json.optString("access_token") != "test-token") webSocket.send("""{"type":"auth_invalid"}""")
                            else webSocket.send("""{"type":"auth_ok"}""")
                        }
                        "config/entity_registry/list" -> {
                            webSocket.send("""{"type":"result","id":2,"success":true,"result":[{"entity_id":"sensor.k4_status","device_id":"k4","disabled_by":null,"translation_key":"status","platform":"anycubic","unique_id":"serial_status","name":"Renamed state"}]}""")
                            webSocket.send("""{"type":"result","id":1,"success":true,"result":[{"id":"k4","model":"Anycubic Kobra 4","manufacturer":"Anycubic","name":"Atelier","name_by_user":null,"disabled_by":null,"via_device_id":"parent-id","configuration_url":"http://192.168.42.8","identifiers":[["anycubic","serial"],["malformed"],null]}]}""")
                        }
                    }
                }
            }))
            val snapshot = HomeAssistantRegistry.read(OkHttpClient(), server.url("/").toString(), "test-token")
            assertEquals("k4", snapshot.devices.single().id)
            assertEquals("Atelier", snapshot.devices.single().name)
            assertEquals("parent-id", snapshot.devices.single().viaDeviceId)
            assertEquals("http://192.168.42.8", snapshot.devices.single().configurationUrl)
            assertEquals(setOf("anycubic" to "serial"), snapshot.devices.single().identifiers)
            assertEquals("anycubic", snapshot.entities.single().platform)
            assertEquals("sensor.k4_status", snapshot.entities.single().id)
            assertEquals("serial_status", snapshot.entities.single().uniqueId)
            assertEquals("Renamed state", snapshot.entities.single().displayName)
            assertFalse(snapshot.entities.single().disabled)
            assertEquals(listOf("auth", "config/device_registry/list", "config/entity_registry/list"), requests.toList())
            assertEquals("/api/websocket", server.takeRequest(1, TimeUnit.SECONDS)?.path)
        }
    }

    @Test fun authenticationRejectionFailsWithoutRegistryRequest() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send("""{"type":"auth_required"}""") }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    webSocket.send("""{"type":"auth_invalid"}""")
                }
            }))
            assertThrows(IOException::class.java) {
                HomeAssistantRegistry.read(OkHttpClient(), server.url("/").toString(), "invalid")
            }
        }
    }

    @Test fun registryPermissionFailureIsNotTreatedAsEmpty() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send("""{"type":"auth_required"}""") }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val json = JSONObject(text)
                    if (json.optString("type") == "auth") webSocket.send("""{"type":"auth_ok"}""")
                    else webSocket.send("""{"type":"result","id":1,"success":false,"error":{"code":"unauthorized"}}""")
                }
            }))
            assertThrows(IOException::class.java) {
                HomeAssistantRegistry.read(OkHttpClient(), server.url("/").toString(), "test")
            }
        }
    }
}
