package fr.kobrax.remote

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CameraAccessoryDiscoveryTest {
    private val x = PrinterEntityDiscovery.Device("x", "Anycubic Kobra X", "Anycubic", "Printer X",
        identifiers = setOf("anycubic" to "SERIAL-X"))
    private val k4 = PrinterEntityDiscovery.Device("k4", "Anycubic Kobra 4", "Anycubic", "Printer 4",
        identifiers = setOf("anycubic" to "SERIAL-4"))
    private fun entry(id: String, device: PrinterEntityDiscovery.Device = x, uniqueId: String = "",
                      translation: String = "", original: String = "", platform: String = "anycubic",
                      disabled: Boolean = false, name: String = "") =
        PrinterEntityDiscovery.Entity(id, device.id, original, translation, disabled, platform, uniqueId, name)

    @Test fun exactSerialAndDeviceHandleRenamedAreaAndFriendlyLabels() {
        val cameraX = entry("camera.renamed_front", uniqueId = "SERIAL-X_camera", name = "My printer view")
        val lightX = entry("light.room_a_renamed_led", uniqueId = "SERIAL-X_camera_light", name = "Work light")
        val camera4 = entry("camera.area_b_printer", k4, "SERIAL-4_camera")
        val light4 = entry("light.room_b_light", k4, "SERIAL-4_camera_light")
        val all = listOf(cameraX, lightX, camera4, light4)
        assertEquals(mapOf("camera" to cameraX.id, "camera_light" to lightX.id),
            CameraAccessoryDiscovery.plan(x, all).selected)
        assertEquals(mapOf("camera" to camera4.id, "camera_light" to light4.id),
            CameraAccessoryDiscovery.plan(k4, all).selected)
    }

    @Test fun nativeCameraAndLightUseExactRegistrySemanticKeysNotUserName() {
        val camera = entry("camera.custom_name", translation = "camera")
        val led = entry("light.user_customization", translation = "camera_light", name = "Renamed")
        val chamber = entry("light.other_custom_name", original = "Chamber Light")
        val generic = entry("light.random", name = "Camera light")
        assertEquals(mapOf("camera" to camera.id, "camera_light" to led.id, "chamber_light" to chamber.id),
            CameraAccessoryDiscovery.plan(x, listOf(camera, led, chamber, generic)).selected)
    }

    @Test fun onlyExactSerialProofAllowsSwitchAndActualServiceRoutes() {
        val proved = entry("switch.renamed_camera_led", uniqueId = "SERIAL-X_camera_light", translation = "camera_light")
        val generic = entry("switch.camera_light", translation = "camera_light")
        val otherSerial = entry("switch.fake_light", uniqueId = "SERIAL-4_camera_light", translation = "camera_light")
        val drying = entry("switch.ace_dryer", uniqueId = "SERIAL-X_ace1_drying", translation = "ace_drying")
        val wrongRole = entry("switch.wrong_label", uniqueId = "SERIAL-X_chamber_light", translation = "camera_light")
        val plan = CameraAccessoryDiscovery.plan(x, listOf(proved, generic, otherSerial, drying, wrongRole))
        assertEquals(mapOf("camera_light" to proved.id), plan.selected)
        assertEquals("/api/services/switch/toggle", CameraAccessoryDiscovery.lightService(proved.id, "toggle"))
        assertEquals("/api/services/light/turn_on", CameraAccessoryDiscovery.lightService("light.lamp", "turn_on"))
        assertNull(CameraAccessoryDiscovery.lightService("switch.lamp", "set_value"))
        assertNull(CameraAccessoryDiscovery.lightService("button.lamp", "press"))
        assertEquals(proved.id, ProfileCapabilities.mappedEntity(JSONObject().put("entities", JSONObject().put("camera_light", proved.id)), "camera_light"))
    }

    @Test fun ambiguousCandidatesAreNotGuessedAndStillValidManualChoiceSurvives() {
        val first = entry("camera.first", translation = "camera")
        val second = entry("camera.second", uniqueId = "SERIAL-X_camera")
        val foreign = entry("camera.foreign", k4, "SERIAL-4_camera")
        val plan = CameraAccessoryDiscovery.plan(x, listOf(first, second, foreign))
        assertNull(plan.selected["camera"])
        assertEquals(setOf(first.id, second.id), plan.ambiguous.getValue("camera").map { it.id }.toSet())
        assertEquals(first.id, CameraAccessoryDiscovery.plan(x, listOf(first, second, foreign), mapOf("camera" to first.id)).selected["camera"])
        assertEquals(second.id, CameraAccessoryDiscovery.plan(x, listOf(first.copy(disabled=true), second), mapOf("camera" to first.id)).selected["camera"])
        assertEquals(second.id, CameraAccessoryDiscovery.plan(x, listOf(first, second), reserved = setOf(first.id)).selected["camera"])
    }

    @Test fun disabledForeignFakeDuplicateAndUnverifiedOwnerNeverMatch() {
        val proved = entry("camera.view", uniqueId = "SERIAL-X_camera")
        val bad = listOf(proved.copy(disabled = true), proved.copy(platform = "mqtt"),
            proved.copy(deviceId = k4.id), proved.copy(uniqueId = "SERIAL-4_camera"))
        for (entity in bad) assertFalse(CameraAccessoryDiscovery.matchesRole(x, entity, "camera"))
        assertFalse(CameraAccessoryDiscovery.matchesRole(x.copy(identifiers=emptySet()), proved, "camera"))
        assertFalse(CameraAccessoryDiscovery.matchesRole(x.copy(viaDeviceId=k4.id), proved, "camera"))
        assertTrue(CameraAccessoryDiscovery.plan(x, listOf(proved, proved)).selected.isEmpty())
    }

    @Test fun cameraAndLightAvailabilityFailClosedWithoutReadingStreamAttributes() {
        fun state(value: String) = JSONObject().put("state",value).put("attributes", JSONObject().put("access_token","fake-secret"))
        for (value in listOf("idle","streaming","recording","on")) assertTrue(CameraAccessoryDiscovery.available("camera",state(value)))
        for (value in listOf("unavailable","unknown","off","")) assertFalse(CameraAccessoryDiscovery.available("camera",state(value)))
        assertTrue(CameraAccessoryDiscovery.available("camera_light",state("on")))
        assertTrue(CameraAccessoryDiscovery.available("chamber_light",state("off")))
        assertFalse(CameraAccessoryDiscovery.available("camera_light",state("unavailable")))
    }

    @Test fun centralBindingRejectsNonLightingSwitchDespiteCorrectDomainAndOwner() {
        val status = entry("sensor.status", translation = "status")
        val led = entry("switch.camera_light", uniqueId = "SERIAL-X_camera_light")
        val profile = JSONObject().put("ha_device_id",x.id).put("entities", JSONObject().put("status",status.id).put("camera_light",led.id))
        assertTrue(CentralHaProfiles.verified(profile,x.model,HomeAssistantRegistry.Snapshot(listOf(x), listOf(status,led))))
        assertFalse(CentralHaProfiles.verified(profile,x.model,HomeAssistantRegistry.Snapshot(listOf(x), listOf(status,led.copy(uniqueId = "SERIAL-X_power")))))
    }
}
