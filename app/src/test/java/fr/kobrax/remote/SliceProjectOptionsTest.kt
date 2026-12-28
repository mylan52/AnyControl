package fr.kobrax.remote

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class SliceProjectOptionsTest {
    private val field = SliceProjectOptions.SAME_FILAMENT

    @Test fun neverSendsTheFieldByDefaultForAnySource() {
        for ((extension, prepared) in listOf("stl" to false, "3mf" to false, "3mf" to true)) {
            val opts = SliceProjectOptions()
            assertFalse(opts.confirmSameFilamentAllSlots)
            val payload = JSONObject().put(field, true).put("arrange", false)
            opts.applyFilamentConfirmation(payload, extension, prepared)
            assertFalse(payload.has(field))
            assertEquals(false, payload.getBoolean("arrange"))
            opts.requireFilamentCapability(null, false)
        }
    }

    @Test fun explicitlyConfirmedOriginal3mfSendsBooleanTrue() {
        val opts = SliceProjectOptions(arrange = false, plate = 2, confirmSameFilamentAllSlots = true)
        val payload = JSONObject().put("plate", 2)
        opts.requireFilamentCapability(JSONObject().put(field, true), false)
        opts.applyFilamentConfirmation(payload, "3MF", prepared = false)
        assertEquals(true, payload.get(field))
        assertEquals(2, payload.getInt("plate"))
    }

    @Test fun confirmedStlOrTransformed3mfIsRejectedWithoutSending() {
        val opts = SliceProjectOptions(confirmSameFilamentAllSlots = true)
        for ((extension, prepared) in listOf("stl" to false, "3mf" to true)) {
            val payload = JSONObject()
            assertThrows(IOException::class.java) { opts.applyFilamentConfirmation(payload, extension, prepared) }
            assertFalse(payload.has(field))
        }
    }

    @Test fun oldModulesCannotSilentlyIgnoreExplicitConfirmation() {
        val opts = SliceProjectOptions(confirmSameFilamentAllSlots = true)
        for (cap in listOf(null, JSONObject(), JSONObject().put(field, false), JSONObject().put(field, "true"))) {
            val failure = assertThrows(IOException::class.java) { opts.requireFilamentCapability(cap, false) }
            assertTrue(failure.message.orEmpty().contains("0.6.17-alpha"))
        }
        opts.requireFilamentCapability(JSONObject().put(field, true), true)
    }

    @Test fun errorsAndExplicitCheckboxTextAreClear() {
        val raw = JSONObject().put("detail", "Unsupported field $field").toString()
        assertTrue(SliceProjectOptions.rejected(400, raw, true, false).contains("0.6.17-alpha"))
        assertTrue(SliceProjectOptions.rejected(422, raw, true, true).contains("0.6.17-alpha"))
        assertTrue(SliceProjectOptions.rejected(400, raw, false, false).contains("même matériau"))
        assertEquals("Appliquer le profil filament choisi à toutes les couleurs / bobines du projet (même matériau)",
            SliceProjectOptions.confirmationLabel(false))
        assertTrue(SliceProjectOptions.confirmationHint(true).contains("same material"))
    }
    @Test fun sevenSlotsRequireExplicitConsentBeforeSlicing() {
        val info = JSONObject().put("count", 7).put("colors", org.json.JSONArray(listOf("#ffffff", "#ff0000")))
        val slots = SliceProjectOptions.FilamentSlots.parse(info)
        assertEquals(7, slots.count)
        assertEquals(listOf("#ffffff", "#ff0000"), slots.colors)
        val failure = assertThrows(IOException::class.java) { SliceProjectOptions().requireSlotConfirmation(slots, false) }
        assertTrue(failure.message.orEmpty().contains("7 emplacement"))
        assertTrue(failure.message.orEmpty().contains("même matériau"))
        SliceProjectOptions(confirmSameFilamentAllSlots = true).requireSlotConfirmation(slots, false)
        val classic = SliceProjectOptions.FilamentSlots.parse(JSONObject().put("count", 1).put("colors", org.json.JSONArray()))
        SliceProjectOptions().requireSlotConfirmation(classic, true)
    }

    @Test fun explicitConfirmationRequiresValidatedMachine() {
        SliceProjectOptions().requireSupportedMachine(false, false)
        val opts = SliceProjectOptions(confirmSameFilamentAllSlots = true)
        opts.requireSupportedMachine(true, true)
        assertThrows(IOException::class.java) { opts.requireSupportedMachine(false, false) }
    }

    @Test fun slotCountMustBeExactAndBounded() {
        for (invalid in listOf(0, 20, -1, 2.5, "7")) {
            assertThrows(IOException::class.java) {
                SliceProjectOptions.FilamentSlots.parse(JSONObject().put("count",invalid).put("colors",org.json.JSONArray()))
            }
        }
        assertThrows(IOException::class.java) {
            SliceProjectOptions.FilamentSlots.parse(JSONObject().put("count",1).put("colors",org.json.JSONArray(listOf("#ffffff","#000000"))))
        }
    }
}
