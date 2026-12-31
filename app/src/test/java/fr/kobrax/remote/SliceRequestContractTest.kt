package fr.kobrax.remote

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class SliceRequestContractTest {
    private val caps = JSONObject().put(SliceProjectOptions.SEQUENCE_CAPABILITY, true)
        .put(SliceProjectOptions.COLOR_CAPABILITY, true).put(SliceProjectOptions.SAME_FILAMENT, true)
    private val legacy = JSONObject().put(SliceProjectOptions.SAME_FILAMENT,true)
    private val multi = SliceProjectOptions.FilamentSlots(7,listOf("#FF0000","#FFFFFF"))
    private val single = SliceProjectOptions.FilamentSlots(1, emptyList())
    private val project = SliceProjectOptions(printSequence = SliceProjectOptions.PrintSequence.PROJECT)
    private val layer = SliceProjectOptions()
    private val keep = SliceProjectOptions.ColorMode.KEEP
    private val mono = SliceProjectOptions.ColorMode.MONO

    @Test fun defaultByLayerAndProjectPreserveExplicit() {
        for (original in listOf(false, true)) {
            val slots = if (original) single else null
            val result = SliceRequestContract.create(layer,caps,original,true,slots,null,false)
            val payload = JSONObject().put("plate",2).put("arrange",false)
            result.apply(payload)
            assertEquals("by layer",payload.optString("print_sequence"))
            assertFalse(payload.has("color_mode"))
            assertFalse(payload.has(SliceProjectOptions.SAME_FILAMENT))
            assertEquals(2,payload.getInt("plate"))
            assertFalse(payload.getBoolean("arrange"))
            val preserved = SliceRequestContract.create(project,caps,original,true,slots,null,false)
            preserved.apply(payload)
            assertEquals("project",payload.optString("print_sequence"))
        }
    }

    @Test fun oldModuleRequiresExplicitChoiceAndOmitsUnknownFields() {
        for (cap in listOf(null, JSONObject(), JSONObject().put(SliceProjectOptions.SEQUENCE_CAPABILITY,"true"))) {
            assertThrows(IOException::class.java) { SliceRequestContract.create(layer,cap,false,true,null,null,false) }
            val contract = SliceRequestContract.create(project,cap,false,true,null,null,false)
            val payload = JSONObject().put("print_sequence","by layer").put("color_mode","monochrome")
            contract.apply(payload)
            assertFalse(payload.has("print_sequence"))
            assertFalse(payload.has("color_mode"))
            contract.requireResult(JSONObject())
        }
    }

    @Test fun keepRequiresConsentAndKobraXExactMachine() {
        val confirmed = layer.copy(confirmSameFilamentAllSlots = true)
        for ((options, machine) in listOf(layer to true, confirmed to false))
            assertThrows(IOException::class.java) { SliceRequestContract.create(options,caps,true,machine,multi,keep,false) }
        val negotiated = SliceRequestContract.create(confirmed,caps,true,true,multi,keep,false)
        val payload = JSONObject()
        negotiated.apply(payload)
        assertEquals("keep",payload.optString("color_mode"))
        assertEquals(true,payload.opt(SliceProjectOptions.SAME_FILAMENT))
        val old = SliceRequestContract.create(project.copy(confirmSameFilamentAllSlots=true),legacy,true,true,multi,keep,false)
        old.apply(payload)
        assertFalse(payload.has("color_mode"))
        assertEquals(true,payload.opt(SliceProjectOptions.SAME_FILAMENT))
        old.requireResult(JSONObject().put("filament_slot_count",7).put("filament_colors",JSONArray(multi.colors)))
    }

    @Test fun monoIsOneSpoolAcrossModelsAndNeverImpliesSharedMaterialConsent() {
        for (machine in listOf(false,true)) {
            val converted = SliceRequestContract.create(layer,caps,true,machine,multi,mono,false)
            val payload = JSONObject().put(SliceProjectOptions.SAME_FILAMENT,true)
            converted.apply(payload)
            assertEquals("monochrome",payload.getString("color_mode"))
            assertFalse(payload.has(SliceProjectOptions.SAME_FILAMENT))
            assertEquals(7,converted.sourceSlots)
        }
        assertThrows(IOException::class.java) { SliceRequestContract.create(project,legacy,true,true,multi,mono,false) }
        assertThrows(IOException::class.java) { SliceRequestContract.create(layer,caps,false,true,multi,mono,false) }
        assertThrows(IOException::class.java) { SliceRequestContract.create(layer,caps,true,true,single,mono,false) }
        assertThrows(IOException::class.java) { SliceRequestContract.create(layer.copy(confirmSameFilamentAllSlots=true),caps,true,true,multi,mono,false) }
    }

    @Test fun backendMustConfirmRequestedLayerAndMonoReceipts() {
        val contract = SliceRequestContract.create(layer,caps,true,false,multi,mono,false)
        fun good() = JSONObject().put("print_sequence_requested","by layer").put("print_sequence_confirmed","by layer")
            .put("color_mode","monochrome").put("source_filament_slot_count",7).put("filament_slot_count",1)
            .put("source_filament_colors",JSONArray(multi.colors)).put("monochrome_confirmed",true)
        contract.requireResult(good())
        for ((key,value) in listOf("print_sequence_requested" to "project", "print_sequence_confirmed" to "by object",
            "color_mode" to "keep", "source_filament_slot_count" to 3, "filament_slot_count" to 7, "monochrome_confirmed" to "true",
            "source_filament_colors" to JSONArray(listOf("#000000")))) {
            assertThrows(IOException::class.java) { contract.requireResult(good().put(key,value)) }
        }
        val noConfirmation = good()
        noConfirmation.remove("monochrome_confirmed")
        assertThrows(IOException::class.java) { contract.requireResult(noConfirmation) }
    }

    @Test fun pendingRecoveryRetainsResultProofRequirements() {
        val contract = SliceRequestContract.create(layer,caps,true,false,multi,mono,false)
        val restored = SliceRequestContract.fromPending(JSONObject().put("slice_contract",contract.toPending()))!!
        assertEquals(contract,restored)
        assertThrows(IOException::class.java) { restored.requireResult(JSONObject().put("status","sliced")) }
        assertNull(SliceRequestContract.fromPending(JSONObject()))
    }

    @Test fun missingSlotInspectionCannotBecomeColorConsent() {
        assertThrows(IOException::class.java) { SliceRequestContract.create(layer,caps,true,true,null,null,false) }
        assertThrows(IOException::class.java) { SliceRequestContract.create(layer,caps,true,true,multi,null,false) }
    }

    @Test fun keepColorsRequireMatchingSourceAndEffectiveColors() {
        val contract = SliceRequestContract.create(layer.copy(confirmSameFilamentAllSlots=true),caps,true,true,multi,keep,false)
        val response = JSONObject().put("print_sequence_requested","by layer").put("print_sequence_confirmed","by layer")
            .put("color_mode","keep").put("source_filament_slot_count",7).put("filament_slot_count",7)
            .put("source_filament_colors",JSONArray(multi.colors)).put("filament_colors",JSONArray(multi.colors))
        contract.requireResult(response)
        assertThrows(IOException::class.java) { contract.requireResult(response.put("filament_colors",JSONArray(listOf("#000000")))) }
    }

    @Test fun pendingRecoveryPreservesRequestedLayoutAndPlate() {
        val contract = SliceRequestContract.create(layer.copy(plate=2, arrange=false),caps,true,true,single,null,false)
        val restored = SliceRequestContract.fromPending(JSONObject().put("slice_contract",contract.toPending()))!!
        assertEquals(contract,restored)
        fun good() = JSONObject().put("print_sequence_requested","by layer").put("print_sequence_confirmed","by layer")
            .put("requested_plate",2).put("arrange",false).put("filament_slot_count",1)
            .put("gcodes", JSONArray().put(JSONObject().put("plate",2)))
        restored.requireResult(good())
        assertThrows(IOException::class.java) { restored.requireResult(good().put("arrange",true)) }
        assertThrows(IOException::class.java) { restored.requireResult(good().put("requested_plate",1)) }
        assertThrows(IOException::class.java) { restored.requireResult(good().put("gcodes",JSONArray().put(JSONObject().put("plate",1)))) }
    }
}
