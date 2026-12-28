package fr.kobrax.remote

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SmartPreheatPolicyTest {
    private val target = SmartPreheatPolicy.Target("s1", "sensor.s1_status", "binary_sensor.s1_printing", "number.s1_nozzle_target", "number.s1_bed_target")
    private val preset = SmartPreheatPolicy.presets.first()
    private fun profile() = JSONObject().put("ha_device_id", target.device).put("entities", JSONObject()
        .put("status", target.status).put("printing", target.printing).put("nozzle_target", target.nozzle).put("bed_target", target.bed))
    private fun device(model: String = "Anycubic Kobra S1") = PrinterEntityDiscovery.Device("s1", model, "Anycubic", "Imprimante",
        identifiers = setOf("anycubic" to "serial"))
    private fun entity(id: String, key: String, device: String = "s1", platform: String = "anycubic") =
        PrinterEntityDiscovery.Entity(id, device, translationKey = key, platform = platform)
    private val entities = listOf(entity(target.status, "status"), entity(target.printing, "printing"), entity(target.nozzle, "nozzle_target"), entity(target.bed, "bed_target"))
    private fun state(value: String, max: Int = 300, unit: String = "°C") =
        JSONObject().put("state", value).put("attributes", JSONObject().put("min", 0).put("max", max).put("unit_of_measurement", unit))
    private fun snapshot(id: String) = when (id) {
        target.status -> JSONObject().put("state", "idle")
        target.printing -> JSONObject().put("state", "off")
        target.nozzle -> state("0")
        target.bed -> state("0", 110)
        else -> error("unknown")
    }

    @Test fun supportsOnlyConfirmedIdleModels() {
        for (model in listOf("kobra_s1", "kobra_s1_combo", "kobra_s1_ace_2_pro_combo", "kobra_s1_max", "kobra_s1_max_combo"))
            assertTrue(model, SmartPreheatPolicy.supportsIdle(model))
        for (model in listOf("kobra_x", "kobra_x_combo", "kobra_4", "kobra_4_combo", "kobra_3", "kobra_2", "photon", null))
            assertNull(model, SmartPreheatPolicy.target(model, profile()))
        assertTrue(SmartPreheatPolicy.canPrepare(SlicerMachineProfiles.machineFor("kobra_x")))
        assertTrue(SmartPreheatPolicy.canPrepare(SlicerMachineProfiles.machineFor("kobra_4")))
        assertFalse(SmartPreheatPolicy.canPrepare(null))
    }

    @Test fun manualConfirmationIsModelSpecificAndNeverImplicit() {
        for ((id, name) in listOf("kobra_x" to "Anycubic Kobra X", "kobra_4_combo" to "Anycubic Kobra 4",
                "kobra_3_v2" to "Anycubic Kobra 3 V2", "kobra_go" to "Anycubic Kobra Go")) {
            assertTrue(SmartPreheatPolicy.canConfirmManual(id))
            assertNull(SmartPreheatPolicy.target(id, profile()))
            assertEquals(target, SmartPreheatPolicy.target(id, profile(), manualConfirmed = true))
            val registry = HomeAssistantRegistry.Snapshot(listOf(device(name)), entities)
            assertFalse(SmartPreheatPolicy.verified(id, target, registry))
            assertTrue(SmartPreheatPolicy.verified(id, target, registry, manualConfirmed = true))
            assertFalse(SmartPreheatPolicy.verified(id, target, HomeAssistantRegistry.Snapshot(listOf(device()), entities), manualConfirmed = true))
        }
        assertFalse(SmartPreheatPolicy.canConfirmManual("photon"))
        assertNull(SmartPreheatPolicy.target("photon", profile(), manualConfirmed = true))
        assertNull(SmartPreheatPolicy.target("kobra_x", null, manualConfirmed = true))
    }

    @Test fun requiresExactRegistryRolesAndModel() {
        assertEquals(target, SmartPreheatPolicy.target("kobra_s1", profile()))
        assertNull(SmartPreheatPolicy.target("kobra_s1", null))
        assertTrue(SmartPreheatPolicy.verified("kobra_s1", target, HomeAssistantRegistry.Snapshot(listOf(device()), entities)))
        assertFalse(SmartPreheatPolicy.verified("kobra_s1", target, HomeAssistantRegistry.Snapshot(listOf(device("Anycubic Kobra X")), entities)))
        assertFalse(SmartPreheatPolicy.verified("kobra_s1", target, HomeAssistantRegistry.Snapshot(listOf(device()), entities.dropLast(1) + entity(target.bed, "bed_target", "other"))))
        assertFalse(SmartPreheatPolicy.verified("kobra_s1", target, HomeAssistantRegistry.Snapshot(listOf(device()), entities.dropLast(1) + entity(target.bed, "bed_target", platform = "template"))))
        val swapped = target.copy(nozzle = target.bed, bed = target.nozzle)
        assertFalse(SmartPreheatPolicy.verified("kobra_s1", swapped, HomeAssistantRegistry.Snapshot(listOf(device()), entities)))
    }

    @Test fun validatesBothBeforeAnyWriteAndRejectsBadUnits() {
        val writes = mutableListOf<String>()
        val invalid = runCatching { SmartPreheatPolicy.apply(preset, target, { id ->
            if (id == target.bed) state("0", 50) else snapshot(id)
        }, { true }, { id, _ -> writes.add(id) }) }
        assertTrue(invalid.isFailure); assertTrue(writes.isEmpty())
        assertFalse(SmartPreheatPolicy.validTarget("bed_target", state("unavailable", 110), 60))
        assertFalse(SmartPreheatPolicy.validTarget("bed_target", state("0", 110, "°F"), 60))
    }

    @Test fun requiresIdleAndStopsOnSelectionChange() {
        for (value in listOf("printing", "preheating", "paused", "unavailable", "unknown", "finished")) {
            val writes = mutableListOf<String>()
            val result = runCatching { SmartPreheatPolicy.apply(preset, target, { id ->
                if (id == target.status) JSONObject().put("state", value) else snapshot(id)
            }, { true }, { id, _ -> writes.add(id) }) }
            assertTrue(value, result.isFailure); assertTrue(writes.isEmpty())
        }
        val contradictoryWrites = mutableListOf<String>()
        val contradictory = runCatching { SmartPreheatPolicy.apply(preset, target, { id ->
            if (id == target.printing) JSONObject().put("state", "on") else snapshot(id)
        }, { true }, { id, _ -> contradictoryWrites.add(id) }) }
        assertTrue(contradictory.isFailure); assertTrue(contradictoryWrites.isEmpty())
        var active = true
        val writes = mutableListOf<String>()
        val result = runCatching { SmartPreheatPolicy.apply(preset, target, ::snapshot, { active }, { id, _ -> writes.add(id); active = false }) }
        assertTrue(result.isFailure); assertEquals(listOf(target.nozzle), writes)
    }

    @Test fun sendsTwoSequentialSetpointsOnlyOnSuccessAndNeverRetries() {
        val writes = mutableListOf<Pair<String, Int>>()
        assertEquals(2, SmartPreheatPolicy.apply(preset, target, ::snapshot, { true }, { id, value -> writes.add(id to value) }))
        assertEquals(listOf(target.nozzle to 200, target.bed to 60), writes)
        writes.clear()
        val failure = runCatching { SmartPreheatPolicy.apply(preset, target, ::snapshot, { true }, { id, value ->
            writes.add(id to value); throw java.io.IOException("timeout")
        }) }
        assertTrue(failure.isFailure); assertEquals(listOf(target.nozzle to 200), writes)
    }
}
