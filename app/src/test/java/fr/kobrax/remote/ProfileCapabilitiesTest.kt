package fr.kobrax.remote

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProfileCapabilitiesTest {
    private val host = "http://ha.local:8123"
    private val token = "fixture"
    private fun profile(name: String, model: String, device: String?, roles: Map<String, String>): JSONObject =
        JSONObject().put("name", name).put("model_id", model).put("ha_host", host).put("ha_token", token)
            .apply {
                if (device != null) put("ha_device_id", device)
                if (model != "kobra_x" || roles.isNotEmpty()) put("entities", JSONObject(roles)).put("isolated_entities", true)
            }
    private val x = profile("Kobra X", "kobra_x", null, emptyMap())
    private val k4 = profile("Kobra 4", "kobra_4", "device4", mapOf("status" to "sensor.k4_status", "camera" to "camera.k4", "speed" to "select.k4_speed"))
    private val both = JSONArray().put(x).put(k4)

    @Test fun k4HasItsOwnStatusCameraAndSpeedOnly() {
        val target = ProfileCapabilities.monitorTarget(both, "Kobra 4", host, token)
        assertTrue(target.canMonitor)
        assertFalse(target.legacy)
        assertEquals("sensor.k4_status", target.entity("status", "sensor.kx_status"))
        assertEquals("camera.k4", target.entity("camera", "camera.kx"))
        assertNull(target.entity("bed", "sensor.kx_bed"))
    }

    @Test fun unboundOrWrongConnectionNeverFallsBack() {
        assertFalse(ProfileCapabilities.monitorTarget(both, "Kobra 4", host, "wrong").canMonitor)
        assertFalse(ProfileCapabilities.monitorTarget(both, "Unknown", host, token).canMonitor)
        val unbound = profile("Kobra 4", "kobra_4", null, mapOf("status" to "sensor.k4_status"))
        assertFalse(ProfileCapabilities.monitorTarget(JSONArray().put(unbound), "Kobra 4", host, token).canMonitor)
    }

    @Test fun legacyAndMappedKobraXAreDifferent() {
        assertTrue(ProfileCapabilities.monitorTarget(both, "Kobra X", host, token).legacy)
        val mapped = profile("Kobra X", "kobra_x", "dx", mapOf("status" to "sensor.x"))
        val target = ProfileCapabilities.monitorTarget(JSONArray().put(mapped), "Kobra X", host, token)
        assertFalse(target.legacy)
        assertNull(target.entity("camera", "camera.kx"))
    }

    @Test fun registryOwnershipExcludesOtherPrinterAndDisabled() {
        val target = ProfileCapabilities.monitorTarget(both, "Kobra 4", host, token)
        val devices = listOf(PrinterEntityDiscovery.Device("device4", "Kobra 4", "Anycubic", "K4"))
        val entities = listOf(PrinterEntityDiscovery.Entity("sensor.k4_status", "device4"),
            PrinterEntityDiscovery.Entity("camera.k4", "deviceX"),
            PrinterEntityDiscovery.Entity("select.k4_speed", "device4", disabled = true))
        assertEquals(setOf("sensor.k4_status"), ProfileCapabilities.owned(target, devices, entities))
        assertTrue(ProfileCapabilities.owned(target, devices.map { it.copy(disabled = true) }, entities).isEmpty())
    }

    @Test fun duplicateRolesAndWrongDomainDoNotGrantCapabilities() {
        val duplicate = profile("Kobra 4", "kobra_4", "device4", mapOf("status" to "sensor.one", "nozzle" to "sensor.one"))
        assertFalse(ProfileCapabilities.monitorTarget(JSONArray().put(duplicate), "Kobra 4", host, token).canMonitor)
        assertNull(ProfileCapabilities.mappedEntity(profile("Kobra 4", "kobra_4", "device4", mapOf("speed" to "number.k4")), "speed"))
    }

    @Test fun speedUsesExactAdvertisedOptionAndRejectsAmbiguity() {
        assertEquals("silent", ProfileCapabilities.speedOption("silent", listOf("silent", "standard", "sport")))
        assertEquals("Standard", ProfileCapabilities.speedOption("standard", listOf("Standard")))
        assertNull(ProfileCapabilities.speedOption("sport", listOf("standard", "turbo")))
        assertNull(ProfileCapabilities.speedOption("standard", listOf("Normal", "standard")))
    }

    @Test fun idleAndPreparationDoNotCreateFalseCompletion() {
        assertFalse(ProfileCapabilities.isPrinting("busy"))
        assertTrue(ProfileCapabilities.isActive("preheating"))
        assertFalse(ProfileCapabilities.observedCompletion("busy", "idle", 100, false))
        assertFalse(ProfileCapabilities.observedCompletion("preheating", "idle", 100, false))
        assertFalse(ProfileCapabilities.observedCompletion("printing", "idle", 37, false))
        assertFalse(ProfileCapabilities.observedCompletion("printing", "idle", null, false))
        assertTrue(ProfileCapabilities.observedCompletion("printing", "idle", 100, false))
        assertTrue(ProfileCapabilities.observedCompletion("printing", "completed", null, false))
        assertFalse(ProfileCapabilities.observedCompletion("printing", "stopped", 100, false))
    }

    @Test fun preferenceAndScopeAreIsolated() {
        assertEquals("camera", ProfileCapabilities.preferenceKey("camera", "Kobra X", true))
        assertNotEquals(ProfileCapabilities.preferenceKey("camera", "Kobra 4", false), ProfileCapabilities.preferenceKey("camera", "Kobra X", false))
        val t = ProfileCapabilities.monitorTarget(both, "Kobra 4", host, token)
        val scope = MonitorScope(host, token, "Kobra 4", "1", t)
        assertNotEquals(scope, scope.copy(target = t.copy(deviceId = "different")))
        assertNotEquals(scope, scope.copy(target = t.copy(entities = mapOf("status" to "sensor.different"))))
    }

    @Test fun enrichmentOnlyAddsAvailableRolesWithoutOverwrite() {
        val existing = mapOf("status" to "sensor.k4_status", "camera" to "camera.old")
        val detected = mapOf("status" to "sensor.other_status", "speed" to "select.k4_speed", "camera" to "camera.k4", "nozzle" to "sensor.x")
        val owned = setOf("sensor.k4_status", "sensor.other_status", "camera.k4", "select.k4_speed", "sensor.x")
        assertEquals(mapOf("status" to "sensor.k4_status", "speed" to "select.k4_speed", "camera" to "camera.k4"),
            ProfileCapabilities.enrich(existing, detected, owned, setOf("sensor.x")))
    }
}
