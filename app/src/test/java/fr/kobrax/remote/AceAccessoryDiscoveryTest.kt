package fr.kobrax.remote

import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import fr.kobrax.remote.PrinterEntityDiscovery.Device
import fr.kobrax.remote.PrinterEntityDiscovery.Entity
import fr.kobrax.remote.AceAccessoryDiscovery as Ace

class AceAccessoryDiscoveryTest {
    private val x = Device("x", "Anycubic Kobra X", "Anycubic", "Imprimante X", identifiers = setOf("anycubic" to "SX"))
    private val k4 = Device("k4", "Anycubic Kobra 4", "Anycubic", "Imprimante 4", identifiers = setOf("anycubic" to "S4"))
    private val targetX = Ace.Target("Anycubic Kobra X Combo", x.id)
    private val target4 = Ace.Target("Anycubic Kobra 4 Combo", k4.id)

    private fun accessory(id: String, model: String, parent: Device = k4, box: Int = 0) =
        Device(id, model, "Anycubic", "Renommé par utilisateur", viaDeviceId = parent.id,
            identifiers = setOf("anycubic" to "${parent.identifiers.single().second}_ace$box"))

    private fun slot(id: String, child: Device, disabled: Boolean = false) =
        Entity("sensor.$id", child.id, translationKey = "ace_slot", disabled = disabled, platform = "anycubic")

    @Test fun exactChildOwnershipAndNotEntityNameControlsGeneration() {
        val pro = accessory("a", "ACE Pro", x)
        val two = accessory("b", "ACE 2", k4)
        val snapshot = HomeAssistantRegistry.Snapshot(listOf(x, k4, pro, two),
            listOf(slot("renamed_ace_2_fake", pro), slot("renamed_ace_pro_fake", two)))
        val queried = mutableListOf<String>()
        val resultX = Ace.detect(targetX, snapshot) { queried += it; "PLA" }
        assertEquals(Ace.Status.VERIFIED, resultX.status)
        assertEquals(mapOf(Ace.Kind.ACE_PRO to 1), Ace.totals(resultX))
        assertEquals(listOf("sensor.renamed_ace_2_fake"), queried)
        val result4 = Ace.detect(target4, snapshot) { "Empty" }
        assertEquals(mapOf(Ace.Kind.ACE_2_PRO to 1), Ace.totals(result4))
    }

    @Test fun builtInKobraXNeverGetsAnExternalAceImage() {
        val builtIn = accessory("built", "ACE 2 (built-in)", x, -1)
        val ext = accessory("ext", "ACE 2 Pro", x)
        val snapshot = HomeAssistantRegistry.Snapshot(listOf(x, builtIn, ext),
            listOf(slot("multi_color_unit_slot_1", builtIn), slot("ace_2_slot_1", ext)))
        val result = Ace.detect(targetX, snapshot) { if (it.contains("multi_color")) "PLA" else "unavailable" }
        assertEquals(mapOf(Ace.Kind.BUILT_IN to 1), Ace.totals(result))
        assertEquals(1, result.unverified)
        val legacyName = builtIn.copy(model = "ACE 2")
        val legacySnapshot = snapshot.copy(devices = listOf(x, legacyName))
        assertEquals(mapOf(Ace.Kind.BUILT_IN to 1), Ace.totals(Ace.detect(targetX, legacySnapshot) { "PLA" }))
    }

    @Test fun absentOrUnavailablePreRegisteredAceDoesNotConfirmHardware() {
        val phantom = accessory("pending", "ACE 2")
        val snapshot = HomeAssistantRegistry.Snapshot(listOf(k4, phantom), listOf(slot("unavailable", phantom)))
        for (state in listOf(null, "unavailable", "unknown", "offline", "")) {
            val result = Ace.detect(target4, snapshot) { state }
            assertEquals(Ace.Status.UNAVAILABLE, result.status)
            assertTrue(result.confirmed.isEmpty())
        }
        assertEquals(Ace.Status.NO_ACCESSORY, Ace.detect(target4, snapshot.copy(devices = listOf(k4))) { fail("unexpected state"); null }.status)
    }

    @Test fun contradictorySerialAndManualViaReassignmentIsAmbiguous() {
        val moved = accessory("old", "ACE 2", k4).copy(viaDeviceId = x.id)
        val snapshot = HomeAssistantRegistry.Snapshot(listOf(x, k4, moved), listOf(slot("old_slot", moved)))
        val result = Ace.detect(targetX, snapshot) { fail("must not query conflicting accessory"); null }
        assertEquals(Ace.Status.AMBIGUOUS, result.status)
        assertTrue(result.confirmed.isEmpty())
    }

    @Test fun onlyEnabledOwnedAceSensorCanEstablishAvailability() {
        val child = accessory("a", "ACE2 Pro")
        val snapshot = HomeAssistantRegistry.Snapshot(listOf(k4, x, child), listOf(
            slot("disabled", child, disabled = true),
            slot("foreign", x),
            Entity("sensor.generic_temperature", child.id, translationKey = "temperature", platform = "anycubic"),
            Entity("sensor.unrelated", child.id, translationKey = "ace_slot", platform = "template"),
            Entity("button.ace_slot", child.id, translationKey = "ace_slot", platform = "anycubic"),
            slot("owned_correct", child)))
        val queried = mutableListOf<String>()
        val result = Ace.detect(target4, snapshot) { queried += it; "None" }
        assertEquals(listOf("sensor.owned_correct"), queried)
        assertEquals(mapOf(Ace.Kind.ACE_2_PRO to 1), Ace.totals(result))
    }

    @Test fun multipleBoxesCountDistinctModelsAndDoNotCountDuplicateId() {
        val one = accessory("one", "ACE Pro", k4, 0)
        val two = accessory("two", "ACE 2", k4, 1)
        val three = accessory("three", "ACE 2 Pro", k4, 2)
        val snapshot = HomeAssistantRegistry.Snapshot(listOf(k4, one, two, three),
            listOf(slot("one_slot", one), slot("two_slot", two), slot("three_slot", three)))
        assertEquals(mapOf(Ace.Kind.ACE_PRO to 1, Ace.Kind.ACE_2_PRO to 2), Ace.totals(Ace.detect(target4, snapshot) { "PETG" }))
        val duplicate = snapshot.copy(devices = snapshot.devices + two.copy(model = "ACE Pro"))
        val confused = Ace.detect(target4, duplicate) { "PETG" }
        assertEquals(Ace.Status.AMBIGUOUS, confused.status)
        assertEquals(mapOf(Ace.Kind.ACE_PRO to 1, Ace.Kind.ACE_2_PRO to 1), Ace.totals(confused))
    }

    @Test fun unknownModelAndInvalidParentRemainUnverified() {
        val child = accessory("a", "Future model")
        val snapshot = HomeAssistantRegistry.Snapshot(listOf(k4, x, child), listOf(slot("slot", child)))
        assertEquals(mapOf(Ace.Kind.UNKNOWN to 1), Ace.totals(Ace.detect(target4, snapshot) { "PLA" }))
        val unbound = target4.copy(deviceId = "")
        assertEquals(Ace.Status.UNVERIFIED, Ace.detect(unbound, snapshot) { fail("must not guess"); null }.status)
        assertEquals(Ace.Status.UNVERIFIED, Ace.detect(target4, snapshot, setOf(k4.id)) { fail("already claimed"); null }.status)
        assertEquals(Ace.Status.UNVERIFIED, Ace.detect(target4.copy(deviceId = x.id), snapshot) { fail("wrong model"); null }.status)
    }

    @Test fun legacyParentRequiresExactOwnedStatusEntity() {
        val child = accessory("a", "ACE 2", x)
        val legacy = Ace.Target("Anycubic Kobra X", "", "sensor.anycubic_kobra_x_status")
        val snapshot = HomeAssistantRegistry.Snapshot(listOf(x, k4, child), listOf(slot("slot", child),
            Entity("sensor.anycubic_kobra_x_status", x.id, translationKey = "status")))
        assertEquals(mapOf(Ace.Kind.ACE_2_PRO to 1), Ace.totals(Ace.detect(legacy, snapshot) { "PLA" }))
        val wrongOwner = snapshot.copy(entities = listOf(slot("slot", child),
            Entity("sensor.anycubic_kobra_x_status", k4.id, translationKey = "status")))
        assertEquals(Ace.Status.UNVERIFIED, Ace.detect(legacy, wrongOwner) { null }.status)
    }

    @Test fun dynamicTileUsesBarePrinterForComboAndHasNoImplicitAccessory() {
        assertEquals("kobra_x", Ace.standaloneModelId("kobra_x_combo"))
        assertEquals("kobra_3_max_v2", Ace.standaloneModelId("kobra_3_max_v2_combo"))
        assertEquals("kobra_s1", Ace.standaloneModelId("kobra_s1_ace_2_pro_combo"))
        assertTrue(Ace.supports("kobra_4"))
        assertTrue(Ace.supports("kobra_x_combo"))
        assertFalse(Ace.supports("kobra_2_pro"))
        assertFalse(Ace.supports("photon_mono_m7"))
    }

    @Test fun registryAndStateReadsDetectOnlyTheSelectedChildEndToEnd() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send("""{"type":"auth_required"}""")
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    when (JSONObject(text).optString("type")) {
                        "auth" -> webSocket.send("""{"type":"auth_ok"}""")
                        "config/device_registry/list" -> webSocket.send("""{"type":"result","id":1,"success":true,"result":[
                            {"id":"x","name":"X","manufacturer":"Anycubic","model":"Anycubic Kobra X","identifiers":[["anycubic","SX"]]},
                            {"id":"k4","name":"4","manufacturer":"Anycubic","model":"Anycubic Kobra 4","identifiers":[["anycubic","S4"]]},
                            {"id":"built","name":"Multi-color unit","manufacturer":"Anycubic","model":"ACE 2 (built-in)","via_device_id":"x","identifiers":[["anycubic","SX_ace-1"]]},
                            {"id":"ext","name":"ACE 2","manufacturer":"Anycubic","model":"ACE 2","via_device_id":"k4","identifiers":[["anycubic","S4_ace0"]]}
                        ]}""")
                        "config/entity_registry/list" -> webSocket.send("""{"type":"result","id":2,"success":true,"result":[
                            {"entity_id":"sensor.integrated_slot","device_id":"built","translation_key":"ace_slot","platform":"anycubic","disabled_by":null},
                            {"entity_id":"sensor.external_slot","device_id":"ext","translation_key":"ace_slot","platform":"anycubic","disabled_by":null}
                        ]}""")
                    }
                }
            }))
            server.enqueue(MockResponse().setBody("""{"entity_id":"sensor.integrated_slot","state":"PLA"}"""))
            server.enqueue(MockResponse().setBody("""{"entity_id":"sensor.external_slot","state":"unavailable"}"""))
            val base = server.url("/").toString()
            val client = OkHttpClient()
            val registry = HomeAssistantRegistry.read(client, base, "test-token")
            val resultX = Ace.detect(targetX, registry) { Ace.readState(client, base, "test-token", it) }
            val result4 = Ace.detect(target4, registry) { Ace.readState(client, base, "test-token", it) }
            assertEquals(mapOf(Ace.Kind.BUILT_IN to 1), Ace.totals(resultX))
            assertEquals(Ace.Status.UNAVAILABLE, result4.status)
            assertTrue(result4.confirmed.isEmpty())
            assertEquals("/api/websocket", server.takeRequest().path)
            assertEquals("/api/states/sensor.integrated_slot", server.takeRequest().path)
            assertEquals("/api/states/sensor.external_slot", server.takeRequest().path)
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun restEvidenceIsReadOnlyAndMatchesExactResponseEntity() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"entity_id":"sensor.owned_slot","state":"PLA"}"""))
            server.enqueue(MockResponse().setBody("""{"entity_id":"sensor.other_slot","state":"PETG"}"""))
            server.enqueue(MockResponse().setBody("""{"entity_id":"sensor.owned_slot","state":"PLA","attributes":{"restored":true}}"""))
            val base = server.url("/").toString()
            assertEquals("PLA", Ace.readState(OkHttpClient(), base, "test-token", "sensor.owned_slot"))
            assertNull(Ace.readState(OkHttpClient(), base, "test-token", "sensor.owned_slot"))
            assertNull(Ace.readState(OkHttpClient(), base, "test-token", "sensor.owned_slot"))
            assertNull(Ace.readState(OkHttpClient(), base, "test-token", "switch.no"))
            val first = server.takeRequest()
            assertEquals("GET", first.method)
            assertEquals("/api/states/sensor.owned_slot", first.path)
            assertEquals("Bearer test-token", first.getHeader("Authorization"))
            assertEquals("GET", server.takeRequest().method)
            assertEquals("GET", server.takeRequest().method)
            assertEquals(3, server.requestCount)
        }
    }
}
