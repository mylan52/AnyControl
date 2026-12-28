package fr.kobrax.remote

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class SlicerMachineProfilesTest {
    private val kx = SlicerMachineProfiles.LEGACY_MACHINE
    private val k4 = "Anycubic Kobra 4 0.4 nozzle"
    private fun response(machine: String, modern: Boolean = true) = JSONObject()
        .put("machine", machine)
        .put("machine_model", machine.removeSuffix(" 0.4 nozzle"))
        .put("nozzle", "0.4")
        .put("machine_selection", modern)
        .put("processes", JSONArray(listOf("0.20mm Standard", "0.12mm Standard")))
        .put("filaments", JSONArray(listOf("Anycubic PLA", "Anycubic PETG")))
        .put("status", JSONObject().put("machine", true).put("engine", true))

    @Test fun exactMappingsAreIndependentOfLegacyControls() {
        assertEquals(kx, SlicerMachineProfiles.machineFor("kobra_x"))
        assertEquals(kx, SlicerMachineProfiles.machineFor("kobra_x_combo"))
        assertEquals(k4, SlicerMachineProfiles.machineFor("kobra_4"))
        assertEquals(k4, SlicerMachineProfiles.machineFor("kobra_4_combo"))
        assertNotEquals(SlicerMachineProfiles.machineFor("kobra_3_max_combo"), SlicerMachineProfiles.machineFor("kobra_3_max_v2_combo"))
        assertEquals("Anycubic Kobra S1 0.4 nozzle", SlicerMachineProfiles.machineFor("kobra_s1_ace_2_pro_combo"))
        assertNull(SlicerMachineProfiles.machineFor("photon_p1"))
        assertNull(SlicerMachineProfiles.machineFor("kobra_go"))
        assertNull(SlicerMachineProfiles.machineFor(null))
    }

    @Test fun inventoryShowsOnlyExactModelAndInstalledDiameters() {
        fun item(model: String, diameter: String, quality: Int = 4, filament: Int = 8): JSONObject =
            JSONObject().put("model", model).put("machine", "$model $diameter nozzle").put("nozzle", diameter)
                .put("process_count", quality).put("filament_count", filament)
        val inventory = JSONObject().put("machine_selection", true).put("machines", JSONArray(listOf(
            item("Anycubic Kobra 4", "0.8"), item("Anycubic Kobra X", "0.6"), item("Anycubic Kobra 4", "0.25"),
            item("Anycubic Kobra 4", "0.4"), item("Anycubic Chiron", "0.4"))))
        assertEquals(listOf("0.25", "0.4", "0.8"), SlicerMachineProfiles.parseAvailable("Anycubic Kobra 4", inventory).map { it.identity.nozzle })
        assertEquals(listOf("0.6"), SlicerMachineProfiles.parseAvailable("Anycubic Kobra X", inventory).map { it.identity.nozzle })
        assertTrue(SlicerMachineProfiles.parseAvailable("Anycubic Vyper", inventory).isEmpty())
        val bad = JSONObject(inventory.toString()).put("machines", JSONArray(listOf(item("Anycubic Kobra 4", "0.25").put("nozzle", "0.4"))))
        assertThrows(IOException::class.java) { SlicerMachineProfiles.parseAvailable("Anycubic Kobra 4", bad) }
        val duplicate = JSONObject(inventory.toString()).put("machines", JSONArray(listOf(item("Anycubic Kobra 4", "0.4"), item("Anycubic Kobra 4", "0.4"))))
        assertThrows(IOException::class.java) { SlicerMachineProfiles.parseAvailable("Anycubic Kobra 4", duplicate) }
    }

    @Test fun otherDiameterRequiresExactNozzleAndLayerLimits() {
        val machine = SlicerMachineProfiles.machineFor("kobra_4", "0.25")!!
        assertEquals("Anycubic Kobra 4 0.25 nozzle", machine)
        val data = response(machine).put("machine_model", "Anycubic Kobra 4").put("nozzle", "0.25")
            .put("layer_height_min", 0.06).put("layer_height_max", 0.20)
        val profiles = SlicerMachineProfiles.parse(machine, data)
        assertEquals("0.25", profiles.nozzle)
        profiles.requireResult(data)
        assertTrue(SlicerMachineProfiles.layerChoices(profiles.layerHeightMin, profiles.layerHeightMax).all { it.toDouble() in 0.06..0.2 })
        assertThrows(IOException::class.java) { profiles.requireResult(response(k4)) }
        assertThrows(IOException::class.java) { profiles.requireResult(JSONObject(data.toString()).put("nozzle", "0.4")) }
        assertThrows(IOException::class.java) { SlicerMachineProfiles.parse(machine, JSONObject(data.toString()).put("layer_height_max", 0.32)) }
        assertThrows(IOException::class.java) { SlicerMachineProfiles.parse(machine, JSONObject(data.toString()).apply { remove("layer_height_min") }) }
        assertNull(SlicerMachineProfiles.machineFor("kobra_4", "0.7"))
        assertNull(SlicerMachineProfiles.machineFor("photon_mono_m7", "0.4"))
    }

    @Test fun nozzleChoicesAndPreferencesAreSeparateForEachPrinter() {
        assertNotEquals(SlicerMachineProfiles.nozzleKey("kobra_x", "A"), SlicerMachineProfiles.nozzleKey("kobra_x", "B"))
        assertNotEquals(SlicerMachineProfiles.nozzleKey("kobra_x", "A"), SlicerMachineProfiles.nozzleKey("kobra_4", "A"))
        assertNotEquals(SlicerMachineProfiles.preferenceKey("slicer_process", k4),
            SlicerMachineProfiles.preferenceKey("slicer_process", "Anycubic Kobra 4 0.6 nozzle"))
        assertEquals("Anycubic 4Max Pro 2 0.4 nozzle", SlicerMachineProfiles.machineFor("4max_pro_2"))
        assertEquals("Anycubic i3 Mega S 0.4 nozzle", SlicerMachineProfiles.machineFor("i3_mega_s"))
    }

    @Test fun realApiInventoryCanBeParsedWithoutDroppingAnyExactPair() {
        val raw = javaClass.getResourceAsStream("/exact_machine_catalog.json")?.bufferedReader()?.use { it.readText() }
            ?: listOf(java.io.File("src/test/resources/exact_machine_catalog.json"), java.io.File("app/src/test/resources/exact_machine_catalog.json")).first { it.isFile }.readText()
        val inventory = JSONObject(raw)
        val array = inventory.getJSONArray("machines")
        val models = (0 until array.length()).map { array.getJSONObject(it).getString("model") }.distinct()
        val pairs = models.flatMap { SlicerMachineProfiles.parseAvailable(it, inventory) }
        assertEquals(22, models.size)
        assertEquals(45, pairs.size)
        assertEquals(191, pairs.sumOf { it.qualities })
        assertEquals(415, pairs.sumOf { it.filaments })
        assertEquals(listOf("0.25", "0.4", "0.6", "0.8"), SlicerMachineProfiles.parseAvailable("Anycubic Kobra X", inventory).map { it.identity.nozzle })
        assertEquals(listOf("0.25", "0.4", "0.6", "0.8"), SlicerMachineProfiles.parseAvailable("Anycubic Kobra 4", inventory).map { it.identity.nozzle })
    }

    @Test fun oldServerIsValidOnlyForExplicitKobraX() {
        val old = response(kx, false).apply { remove("machine_model"); remove("nozzle") }
        val remote = SlicerMachineProfiles.parse(kx, old)
        assertFalse(remote.modelSelection)
        remote.requireResult(JSONObject())
        assertThrows(IOException::class.java) { SlicerMachineProfiles.parse(k4, old) }
        assertThrows(IOException::class.java) { SlicerMachineProfiles.parse(k4, response(k4, false)) }
        assertThrows(IOException::class.java) { remote.requireResult(JSONObject().put("machine", k4)) }
    }

    @Test fun newServerMustEchoMachineAndNozzleOnHandshakeAndResult() {
        val remote = SlicerMachineProfiles.parse(k4, response(k4))
        assertTrue(remote.modelSelection)
        remote.requireResult(response(k4))
        assertThrows(IOException::class.java) { remote.requireResult(JSONObject()) }
        assertThrows(IOException::class.java) { remote.requireResult(response(kx)) }
        assertThrows(IOException::class.java) { remote.requireResult(response(k4).put("nozzle", "0.6")) }
        val validSelection = response(k4).put("process", "0.20mm Standard").put("filament", "Anycubic PLA")
        remote.requireResult(validSelection, "0.20mm Standard", "Anycubic PLA")
        assertThrows(IOException::class.java) { remote.requireResult(validSelection, "0.12mm Standard", "Anycubic PLA") }
        assertThrows(IOException::class.java) { SlicerMachineProfiles.parse(k4, response(k4).put("machine_model", "Anycubic Kobra X")) }
    }

    @Test fun archivesRequireExplicitServerCapability() {
        assertFalse(SlicerMachineProfiles.parse(k4, response(k4)).archiveSupported)
        assertTrue(SlicerMachineProfiles.parse(k4, response(k4).put("gcode_archive", true)).archiveSupported)
        assertTrue(SlicerMachineProfiles.parse(k4, response(k4).put("capabilities", JSONObject().put("gcode_archive", true))).archiveSupported)
    }

    @Test fun qualityAndFilamentListsAreExactAndMissingSelectionUsesOnlyRemoteDefaults() {
        val remote = SlicerMachineProfiles.parse(k4, response(k4).put("default_process", "0.12mm Standard"))
        assertEquals("0.12mm Standard", remote.process("not installed"))
        assertEquals("Anycubic PLA", remote.filament(null))
        assertEquals("Anycubic PETG", remote.filament("Anycubic PETG"))
        assertThrows(IOException::class.java) { SlicerMachineProfiles.parse(k4, response(k4).put("processes", JSONArray())) }
        assertThrows(IOException::class.java) { SlicerMachineProfiles.parse(k4, response(k4).put("filaments", JSONArray(listOf("PLA", "PLA")))) }
        assertThrows(IOException::class.java) { SlicerMachineProfiles.parse(k4, response(k4).put("status", JSONObject().put("machine", true))) }
    }

    @Test fun preferencesAndRequestAreMachineSpecific() {
        assertEquals("slicer_process", SlicerMachineProfiles.preferenceKey("slicer_process", kx))
        assertNotEquals("slicer_process", SlicerMachineProfiles.preferenceKey("slicer_process", k4))
        assertNotEquals(SlicerMachineProfiles.preferenceKey("slicer_process", k4),
            SlicerMachineProfiles.preferenceKey("slicer_process", "Anycubic Kobra 3 0.4 nozzle"))
        assertEquals("/api/profiles?machine=Anycubic+Kobra+4+0.4+nozzle", SlicerMachineProfiles.profilesPath(k4))
    }
}
