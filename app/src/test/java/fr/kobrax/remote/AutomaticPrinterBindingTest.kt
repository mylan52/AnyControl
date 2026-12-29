package fr.kobrax.remote

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AutomaticPrinterBindingTest {
    private val epoch = "central-epoch"
    private fun profile(name: String, model: String = "kobra_4") =
        JSONObject().put("name", name).put("model_id", model).put("isolated_entities", true)
            .put("local_profile_id", "local-$name").put("notes", "preserve")
    private fun device(id: String, model: String = "Anycubic Kobra 4") =
        PrinterEntityDiscovery.Device(id, model, "Anycubic", "Printer $id",
            identifiers = setOf("anycubic" to "serial-$id"))
    private fun entities(id: String) = listOf(
        PrinterEntityDiscovery.Entity("sensor.${id}_status", id, translationKey = "status", platform = "anycubic"),
        PrinterEntityDiscovery.Entity("sensor.${id}_progress", id, translationKey = "progress", platform = "anycubic"),
        PrinterEntityDiscovery.Entity("camera.${id}", id, translationKey = "camera",
            platform = "anycubic", uniqueId = "serial-${id}_camera"),
        PrinterEntityDiscovery.Entity("switch.${id}_light", id, translationKey = "camera_light",
            platform = "anycubic", uniqueId = "serial-${id}_camera_light")
    )
    private fun plan(profiles: List<JSONObject>, devices: List<PrinterEntityDiscovery.Device>,
                     entries: List<PrinterEntityDiscovery.Entity>) =
        AutomaticPrinterBinding.plan(JSONArray(profiles), HomeAssistantRegistry.Snapshot(devices, entries), epoch)

    @Test fun newlyAddedProfileBindsAndPreservesConfiguration() {
        val added = profile("Mon imprimante")
        val plan = plan(listOf(added), listOf(device("k4"), device("kx","Anycubic Kobra X")), entities("k4") + entities("kx"))
        val bound = plan.bindings.getValue("Mon imprimante")
        assertEquals(AutomaticPrinterBinding.State.BOUND, plan.states["Mon imprimante"])
        assertTrue(CentralHaProfiles.bound(bound, epoch))
        assertEquals("k4", bound.optString("ha_device_id"))
        assertEquals("sensor.k4_status",bound.getJSONObject("entities").getString("status"))
        assertEquals("camera.k4",bound.getJSONObject("entities").getString("camera"))
        assertEquals("switch.k4_light",bound.getJSONObject("entities").getString("camera_light"))
        assertEquals("preserve",bound.getString("notes"))
        assertEquals("local-Mon imprimante",bound.getString("local_profile_id"))
        assertFalse(added.has("entities"))
        assertTrue(plan(listOf(bound),listOf(device("k4")),entities("k4")).bindings.isEmpty())
    }

    @Test fun delayedDiscoveryRetriesUntilDeviceAndStatusExist() {
        val added = profile("K4")
        assertEquals(AutomaticPrinterBinding.State.WAITING,plan(listOf(added),emptyList(),emptyList()).states["K4"])
        assertEquals(AutomaticPrinterBinding.State.MISSING_ENTITIES,plan(listOf(added), listOf(device("k4")),entities("k4").drop(1)).states["K4"])
        assertTrue(plan(listOf(added),listOf(device("k4")),entities("k4")).bindings.containsKey("K4"))
    }

    @Test fun severalPrintersAreResolvedWithoutSelectingEachTile() {
        val items = listOf(profile("K4"),profile("KX","kobra_x"))
        val plan = plan(items,listOf(device("k4"),device("kx","Anycubic Kobra X")),entities("k4")+entities("kx"))
        assertEquals(setOf("K4","KX"),plan.bindings.keys)
        assertEquals("kx",plan.bindings.getValue("KX").optString("ha_device_id"))
    }

    @Test fun multipleSameModelOrMultiplePendingProfilesNeverGuess() {
        val added = profile("K4")
        val a = plan(listOf(added),listOf(device("a"),device("b")),entities("a")+entities("b"))
        assertTrue(a.bindings.isEmpty()); assertEquals(AutomaticPrinterBinding.State.AMBIGUOUS,a.states["K4"])
        val b = plan(listOf(added,profile("K4 bis")),listOf(device("a")),entities("a"))
        assertTrue(b.bindings.isEmpty()); assertTrue(b.states.values.all { it == AutomaticPrinterBinding.State.AMBIGUOUS })
    }

    @Test fun previousDeviceAndManualMappingsAreReservedEvenAfterAccountChange() {
        val saved = profile("Ancienne").put("ha_device_id","a")
            .put("entities",JSONObject().put("status","sensor.a_status"))
        val new = profile("K4")
        val plan = plan(listOf(saved,new),listOf(device("a"),device("b")),entities("a")+entities("b"))
        assertEquals(setOf("K4"),plan.bindings.keys)
        assertEquals("b",plan.bindings.getValue("K4").getString("ha_device_id"))
        assertFalse(CentralHaProfiles.bound(saved,epoch))
        val manual = profile("Manuel").put("entities",JSONObject().put("status","sensor.a_status"))
        val blocked = plan(listOf(manual,new),listOf(device("a")),entities("a"))
        assertTrue(blocked.bindings.isEmpty())
    }

    @Test fun aceChildForeignDisabledAndDuplicateRegistryEntriesCannotBind() {
        val added = profile("K4")
        val invalid = listOf(
            device("a").copy(viaDeviceId="parent"),
            device("b").copy(manufacturer="Wrong"),
            device("c").copy(disabled=true),
            device("d").copy(identifiers=emptySet()),
            device("e"),device("e")
        )
        assertTrue(plan(listOf(added),invalid,invalid.flatMap { entities(it.id) }).bindings.isEmpty())
        val duplicateStates = entities("a") + entities("a").first()
        assertTrue(plan(listOf(added),listOf(device("a")),duplicateStates).bindings.isEmpty())
    }

    @Test fun optionalAmbiguousCameraDoesNotBlockExactPrinterAndNeverGuesses() {
        val entries = entities("a") + PrinterEntityDiscovery.Entity(
            "camera.a_other","a",translationKey="camera",platform="anycubic",uniqueId="serial-a_camera")
        val bound = plan(listOf(profile("K4")),listOf(device("a")),entries).bindings.getValue("K4")
        assertFalse(bound.getJSONObject("entities").has("camera"))
        assertTrue(bound.getJSONObject("entities").has("status"))
    }

    @Test fun delayedRegistrationThroughRealRegistryClient() {
        val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
        okhttp3.mockwebserver.MockWebServer().use { server ->
            fun response(registered: Boolean) = okhttp3.mockwebserver.MockResponse().withWebSocketUpgrade(object : okhttp3.WebSocketListener() {
                override fun onOpen(webSocket: okhttp3.WebSocket, response: okhttp3.Response) {
                    webSocket.send("""{"type":"auth_required"}""")
                }
                override fun onMessage(webSocket: okhttp3.WebSocket, text: String) {
                    val message = JSONObject(text)
                    val type = message.optString("type")
                    requests.add(type)
                    when (type) {
                        "auth" -> webSocket.send("""{"type":"auth_ok"}""")
                        "config/device_registry/list" -> {
                            val list = if (registered) """[{"id":"k4","model":"Anycubic Kobra 4","manufacturer":"Anycubic","disabled_by":null,"identifiers":[["anycubic","serial-k4"]]}]""" else "[]"
                            webSocket.send(JSONObject().put("type","result").put("id",1).put("success",true).put("result",JSONArray(list)).toString())
                        }
                        "config/entity_registry/list" -> {
                            val list = if (registered) """[{"entity_id":"sensor.k4_status","device_id":"k4","translation_key":"status","platform":"anycubic","disabled_by":null}]""" else "[]"
                            webSocket.send(JSONObject().put("type","result").put("id",2).put("success",true).put("result",JSONArray(list)).toString())
                        }
                        else -> fail("Unexpected HA operation: $type")
                    }
                }
            })
            server.enqueue(response(false)); server.enqueue(response(true))
            val saved = JSONArray().put(profile("K4")).toString()
            val client = okhttp3.OkHttpClient()
            val base = server.url("/").toString()
            val first = HomeAssistantRegistry.read(client,base,"test-token")
            assertEquals(AutomaticPrinterBinding.State.WAITING,AutomaticPrinterBinding.plan(JSONArray(saved),first,epoch).states["K4"])
            val second = HomeAssistantRegistry.read(client,base,"test-token")
            val bound = AutomaticPrinterBinding.plan(JSONArray(saved),second,epoch).bindings.getValue("K4")
            assertTrue(ProfileCapabilities.monitorTarget(JSONArray().put(bound),"K4",epoch).canMonitor)
            assertEquals(listOf("auth","config/device_registry/list","config/entity_registry/list",
                "auth","config/device_registry/list","config/entity_registry/list"),requests.toList())
        }
    }
}
