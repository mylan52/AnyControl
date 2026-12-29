package fr.kobrax.remote

import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class SlicerEnhancementsTest {
    @Test fun orderByPlateAndCollisionWarning() {
        val orders = SlicerEnhancements.orders(JSONObject("""{"global":"by layer","plates":[{"plate":1,"sequence":"by layer"},{"plate":2,"sequence":"by object"}]}"""))
        assertEquals(listOf(1,2), orders.map { it.plate })
        assertTrue(SlicerEnhancements.orderSummary(orders,false).contains("risque de collision"))
        assertThrows(IOException::class.java) { SlicerEnhancements.orders(JSONObject("""{"plates":[{"plate":2},{"plate":2}]}""")) }
    }
    @Test fun validatedExactCancellationReceipt() {
        val id = "a".repeat(16)
        assertEquals("cancel_requested", SlicerEnhancements.cancellationReceipt(JSONObject().put("id",id).put("status","cancel_requested"),id))
        assertEquals("cancelled", SlicerEnhancements.cancellationReceipt(JSONObject().put("id",id).put("status","cancelled"),id))
        assertThrows(IOException::class.java) { SlicerEnhancements.cancellationReceipt(JSONObject().put("id","b".repeat(16)).put("status","cancelled"),id) }
        assertThrows(IOException::class.java) { SlicerEnhancements.cancellationReceipt(JSONObject().put("id",id).put("status","sliced"),id) }
    }
    @Test fun metricPerPlateNoInventedValues() {
        val result = JSONObject("""{"gcodes":[{"plate":2,"size":100,"print_time_seconds":123,"filament_used_grams":15.5},{"plate":1,"size":200,"print_time_seconds":null}]}""")
        val entries = SlicerEnhancements.plates(result)
        assertNull(entries[0].seconds); assertNull(entries[0].grams)
        assertEquals(123.0,entries[1].seconds!!,0.0); assertEquals(15.5,entries[1].grams!!,0.0)
        assertThrows(IOException::class.java) { SlicerEnhancements.plates(JSONObject("""{"gcodes":[{"plate":1,"size":100},{"plate":1,"size":100}]}""")) }
    }
    @Test fun orderedProfileNamesAndUnknowns() {
        val slots = SliceProjectOptions.FilamentSlots.parse(JSONObject("""{"count":3,"colors":["#FFFFFF","#FF0000","#000000"],"source_profiles":["Anycubic PLA",null,"PETG-CF"],"source_colors":["#FFFFFF",null,"#000000"]}"""))
        assertEquals(listOf("Anycubic PLA",null,"PETG-CF"),slots.sourceProfiles)
        assertEquals(listOf("#FFFFFF",null,"#000000"), slots.sourceColorsBySlot)
        assertNull(SlicerEnhancements.safeProfile("bad\nname"))
        assertThrows(IOException::class.java) { SliceProjectOptions.FilamentSlots.parse(JSONObject("""{"count":2,"colors":[],"source_profiles":["PLA"]}""")) }
    }
    @Test fun exactCapabilitiesNotStringBooleans() {
        val caps = JSONObject().put(SliceProjectOptions.SEQUENCE_CAPABILITY,true).put(SliceProjectOptions.COLOR_CAPABILITY,true).put(SlicerEnhancements.CANCEL,"true")
        assertTrue(SlicerEnhancements.healthSummary(JSONObject().put("capabilities",caps),false).contains("slice_cancellation"))
        caps.put(SlicerEnhancements.CANCEL,true).put("source_filament_profiles",true).put("plate_metrics",true).put("filament_preheat_profiles",true)
        assertTrue(SlicerEnhancements.healthSummary(JSONObject().put("capabilities",caps),false).contains("vérifiées"))
    }
    @Test fun loadedMaterialsIncludeExternalAndDeduplicateOwnedAceNotOtherPrinter() {
        val x = PrinterEntityDiscovery.Device("x","Anycubic Kobra X","Anycubic","X",identifiers=setOf("anycubic" to "SX"))
        val k4 = PrinterEntityDiscovery.Device("4","Anycubic Kobra 4","Anycubic","4",identifiers=setOf("anycubic" to "S4"))
        val ace = PrinterEntityDiscovery.Device("ace","ACE 2 (built-in)","Anycubic","ACE",viaDeviceId=x.id,identifiers=setOf("anycubic" to "SX_ace-1"))
        fun entity(id:String, owner:String, role:String) = PrinterEntityDiscovery.Entity(id, owner,translationKey=role,platform="anycubic")
        val registry = HomeAssistantRegistry.Snapshot(listOf(x,k4,ace),listOf(entity("sensor.one","ace","ace_slot"),
            entity("sensor.two","ace","ace_slot"),entity("sensor.direct4","4","external_spool"),entity("sensor.directx","x","external_spool")))
        fun read(id:String): JSONObject {
            val mat = if (id == "sensor.direct4") "PETG-CF" else if (id == "sensor.directx") "unavailable" else "PLA"
            return JSONObject().put("entity_id",id).put("state",mat).put("attributes",JSONObject().put("material",mat))
        }
        val loadedX = AceAccessoryDiscovery.loadedMaterials(AceAccessoryDiscovery.Target(x.model,x.id),registry,read=::read)
        assertEquals(listOf("PLA"),loadedX.names); assertTrue(loadedX.unavailable)
        val loaded4 = AceAccessoryDiscovery.loadedMaterials(AceAccessoryDiscovery.Target(k4.model,k4.id),registry,read=::read)
        assertEquals(listOf("PETG-CF"),loaded4.names)
        val restored4 = AceAccessoryDiscovery.loadedMaterials(AceAccessoryDiscovery.Target(k4.model,k4.id),registry) { id ->
            read(id).apply { getJSONObject("attributes").put("restored",true) }
        }
        assertTrue(restored4.names.isEmpty()); assertTrue(restored4.unavailable)
        assertNull(SmartPreheatPolicy.exactPreset("PETG-CF"))
        assertNotNull(SmartPreheatPolicy.exactPreset("pla"))
    }
    @Test fun manualValuesCannotInferOrExceedBounds() {
        assertNull(SmartPreheatPolicy.manualPreset("PETG-CF",301,70,"kobra_4",SmartPreheatPolicy.Heating.BOTH))
        assertNull(SmartPreheatPolicy.manualPreset("PETG-CF",245,101,"kobra_4",SmartPreheatPolicy.Heating.BOTH))
        assertNull(SmartPreheatPolicy.manualPreset("PETG-CF",null,null,"kobra_4",SmartPreheatPolicy.Heating.NOZZLE))
        val exact = SmartPreheatPolicy.manualPreset("PETG-CF",245,null,"kobra_4",SmartPreheatPolicy.Heating.NOZZLE)
        assertEquals(245,exact?.nozzle); assertEquals(0,exact?.bed)
    }

    @Test fun exactRemoteCatalogUsesOnlyCompatibleNamesAndKnownBedType() {
        val data = JSONObject("""{"filament_preheat_profiles":[{"name":"Vendor PETG-CF","material":"PETG-CF","nozzle_temperature":245,"bed_temperature":75,"bed_type":"textured PEI"},{"name":"Other","material":null,"nozzle_temperature":null,"bed_temperature":90,"bed_type":null}]}""")
        val presets = SmartPreheatPolicy.remotePresets(data,listOf("Vendor PETG-CF","Other"))
        val selected = presets[0].forHeating("kobra_4",SmartPreheatPolicy.Heating.BOTH)
        assertEquals(245,selected?.nozzle); assertEquals(75,selected?.bed)
        assertNull(presets[1].forHeating("kobra_4",SmartPreheatPolicy.Heating.BOTH))
        assertThrows(IOException::class.java) { SmartPreheatPolicy.remotePresets(data,listOf("Other","Vendor PETG-CF")) }
        assertNull(presets[0].copy(bed=101).forHeating("kobra_4",SmartPreheatPolicy.Heating.BOTH))
    }
}
