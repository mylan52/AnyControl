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
