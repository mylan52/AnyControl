package fr.kobrax.remote

import org.junit.Assert.*
import org.junit.Test
import fr.kobrax.remote.PrinterEntityDiscovery as Discovery

class PrinterEntityDiscoveryTest {
    private val x = Discovery.Device("device-x", "Anycubic Kobra X", "Anycubic", "Kobra X atelier")
    private val k4 = Discovery.Device("device-4", "Anycubic Kobra 4", "Anycubic", "Nouvelle imprimante")
    private val xStatus = Discovery.Entity("sensor.anycubic_kobra_x_status", x.id, translationKey = "status")
    private val k4Status = Discovery.Entity("sensor.renommee_etat", k4.id, translationKey = "status")
    private val k4Pause = Discovery.Entity("button.kobra_4_pause", k4.id, translationKey = "pause")
    @Test fun exactModelIgnoresUserRenamedDevice() {
        assertEquals(listOf(k4), Discovery.candidates("Anycubic Kobra 4", listOf(x, k4), emptySet()))
    }
    @Test fun comboMatchesBaseButNotDifferentModel() {
        assertEquals(listOf(k4), Discovery.candidates("Anycubic Kobra 4 Combo", listOf(x, k4), emptySet()))
    }
    @Test fun s1BundleMatchesSamePhysicalPrinterNotS1Max() {
        val s1 = Discovery.Device("s1", "Anycubic Kobra S1", "Anycubic", "S1")
        val max = s1.copy(id = "s1max", model = "Anycubic Kobra S1 Max")
        assertEquals(listOf(s1), Discovery.candidates("Anycubic Kobra S1 ACE 2 Pro Combo", listOf(s1, max), emptySet()))
        assertTrue(Discovery.samePrinterModel("Anycubic Kobra X", "Anycubic Kobra X Combo"))
        assertFalse(Discovery.samePrinterModel("Anycubic Kobra X", "Anycubic Kobra 4 Combo"))
    }
    @Test fun sameModelMultipleDevicesRemainAmbiguous() {
        val another = k4.copy(id = "device-4b")
        assertEquals(2, Discovery.candidates("Kobra 4", listOf(k4, another), emptySet()).size)
    }
    @Test fun claimedAndDisabledDevicesAreExcluded() {
        assertTrue(Discovery.candidates("Kobra 4", listOf(k4, k4.copy(id = "other", disabled = true)), setOf(k4.id)).isEmpty())
    }
    @Test fun wrongManufacturerIsNotAutoSelected() {
        assertTrue(Discovery.candidates("Kobra 4", listOf(k4.copy(model = "Kobra 4", manufacturer = "Other")), emptySet()).isEmpty())
    }
    @Test fun ownershipNotEntityPrefixAndRenamedId() {
        val result = Discovery.match(k4.id, listOf(xStatus, k4Status, k4Pause))
        assertEquals(k4Status.id, result.entities["status"])
        assertEquals(k4Pause.id, result.entities["pause"])
        assertFalse(xStatus.id in result.entities.values)
    }
    @Test fun otherPrinterNeverUsedAsFallback() {
        assertTrue(Discovery.match(k4.id, listOf(xStatus)).entities.isEmpty())
    }
    @Test fun duplicateRoleIsNotGuessed() {
        val result = Discovery.match(k4.id, listOf(k4Status, k4Status.copy(id = "sensor.another_status")))
        assertNull(result.entities["status"])
        assertTrue("status" in result.ambiguous)
    }
    @Test fun disabledAndReservedEntitiesExcluded() {
        assertTrue(Discovery.match(k4.id, listOf(k4Pause.copy(disabled = true), k4Status), setOf(k4Status.id)).entities.isEmpty())
    }
    @Test fun registryMetadataBeatsSuffixAndWrongSemanticKey() {
        val unrelated = Discovery.Entity("sensor.kobra_4_camera_status", k4.id, translationKey = "camera_status")
        assertNull(Discovery.match(k4.id, listOf(unrelated)).entities["status"])
        val weaker = Discovery.Entity("sensor.kobra_4_status", k4.id)
        assertEquals(k4Status.id, Discovery.match(k4.id, listOf(weaker, k4Status)).entities["status"])
    }
    @Test fun integrationAliasesAndDomains() {
        val entries = listOf(
            Discovery.Entity("number.model_fan", k4.id, translationKey = "fan_speed"),
            Discovery.Entity("number.hotend", k4.id, translationKey = "nozzle_target"),
            Discovery.Entity("sensor.filename", k4.id, translationKey = "filename"),
            Discovery.Entity("light.camera_l", k4.id, translationKey = "camera_light"),
            Discovery.Entity("camera.live", k4.id, translationKey = "camera"),
            Discovery.Entity("sensor.pause", k4.id, translationKey = "pause")
        )
        val result = Discovery.match(k4.id, entries)
        assertEquals("number.model_fan", result.entities["part_fan"])
        assertEquals("number.hotend", result.entities["nozzle_target"])
        assertEquals("sensor.filename", result.entities["file"])
        assertEquals("light.camera_l", result.entities["camera_light"])
        assertEquals("camera.live", result.entities["camera"])
        assertNull(result.entities["pause"])
    }
    @Test fun noDeviceIdCannotMatch() {
        assertTrue(Discovery.match("", listOf(k4Status.copy(deviceId = ""))).entities.isEmpty())
    }
}
