package fr.kobrax.remote

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CentralHaProfilesTest {
    private val epoch = "central-epoch"
    private val old = JSONObject().put("name","Kobra 4").put("model_id","kobra_4").put("model_name","Anycubic Kobra 4")
        .put("ha_host","http://192.168.42.10:8123").put("ha_token","synthetic-old-token")
        .put("ha_device_id","d4").put("entities",JSONObject().put("status","sensor.k4_status").put("camera","camera.k4"))
        .put("slicer_url","http://192.168.42.11:8098").put("slicer_url_explicit",true)
        .put("notes","preserve").put(CentralHaProfiles.BINDING_EPOCH,epoch)
    private fun device(id: String = "d4", model: String = "Anycubic Kobra 4") =
        PrinterEntityDiscovery.Device(id, model, "Anycubic", "K4", identifiers = setOf("anycubic" to "serial"))
    private val entities = listOf(PrinterEntityDiscovery.Entity("sensor.k4_status","d4",platform="anycubic"),
        PrinterEntityDiscovery.Entity("camera.k4","d4",platform="anycubic"))
    private fun registry(devices: List<PrinterEntityDiscovery.Device> = listOf(device()), entries: List<PrinterEntityDiscovery.Entity> = entities) =
        HomeAssistantRegistry.Snapshot(devices, entries)

    @Test fun migrationRemovesOnlyOldConnectionAndBindingEvidence() {
        val migrated = CentralHaProfiles.sanitize(JSONArray().put(old)).getJSONObject(0)
        assertFalse(migrated.has("ha_host")); assertFalse(migrated.has("ha_token"))
        assertTrue(old.has("ha_host")) // input untouched
        assertEquals(old.optString("ha_device_id"), migrated.optString("ha_device_id"))
        assertEquals(old.optJSONObject("entities").toString(), migrated.optJSONObject("entities").toString())
        assertEquals("preserve",migrated.optString("notes"))
        assertEquals(old.optString("slicer_url"),migrated.optString("slicer_url"))
        assertFalse(CentralHaProfiles.bound(migrated,epoch))
        assertTrue(CentralHaProfiles.verified(migrated,"Anycubic Kobra 4",registry()))
        migrated.put(CentralHaProfiles.BINDING_EPOCH,epoch)
        assertTrue(CentralHaProfiles.bound(migrated,epoch))
        assertFalse(CentralHaProfiles.bound(migrated,"new-epoch"))
        assertTrue(CentralHaProfiles.bound(CentralHaProfiles.sanitize(JSONArray().put(migrated)).getJSONObject(0),epoch))
        assertFalse(CentralHaProfiles.bound(CentralHaProfiles.sanitize(JSONArray().put(migrated),true).getJSONObject(0),epoch))
    }

    @Test fun crossInstanceMissingWrongModelMovedEntityOrDuplicateStayUnverified() {
        val profile = CentralHaProfiles.sanitize(JSONArray().put(old)).getJSONObject(0)
        assertFalse(CentralHaProfiles.verified(profile,"Anycubic Kobra 4",registry(listOf(device("other-device")))))
        assertFalse(CentralHaProfiles.verified(profile,"Anycubic Kobra 4",registry(listOf(device(model="Anycubic Kobra X")))))
        assertFalse(CentralHaProfiles.verified(profile,"Anycubic Kobra 4",registry(listOf(device().copy(disabled=true)))))
        assertFalse(CentralHaProfiles.verified(profile,"Anycubic Kobra 4",registry(listOf(device().copy(identifiers=emptySet())))))
        assertFalse(CentralHaProfiles.verified(profile,"Anycubic Kobra 4",registry(entries=entities.map { it.copy(deviceId="other") })))
        assertFalse(CentralHaProfiles.verified(profile,"Anycubic Kobra 4",registry(entries=entities.map { it.copy(platform="template") })))
        assertFalse(CentralHaProfiles.verified(profile,"Anycubic Kobra 4",registry(),setOf("d4")))
        assertFalse(CentralHaProfiles.verified(profile,"Anycubic Kobra 4",registry(),otherEntityIds=setOf("camera.k4")))
    }

    @Test fun independentSlicerOverrideSurvivesDuckDnsHaAndDoesNotMutateDefaults() {
        val migrated = CentralHaProfiles.sanitize(JSONArray().put(old)).getJSONObject(0)
        val global = "http://192.168.42.20:8098"
        assertEquals(old.optString("slicer_url") to true,CentralHaProfiles.slicerSaved(migrated,global))
        assertEquals(global to null,CentralHaProfiles.slicerSaved(JSONObject(),global))
        val legacy = JSONObject().put("slicer_url",old.optString("slicer_url")).put("slicer_url_explicit",false)
        val fallback = CentralHaProfiles.slicerSaved(legacy,"")
        assertEquals(old.optString("slicer_url"),SlicerConnection.base(fallback.first,"https://my-home.example.org",fallback.second))
        assertEquals(global,CentralHaProfiles.slicerSaved(null,global).first)
    }

    @Test fun pendingBindingsNeverGrantMonitorRoutes() {
        val migrated = CentralHaProfiles.sanitize(JSONArray().put(old)).getJSONObject(0)
        assertFalse(ProfileCapabilities.monitorTarget(JSONArray().put(migrated),"Kobra 4",epoch).canMonitor)
        migrated.put(CentralHaProfiles.BINDING_EPOCH,epoch)
        assertTrue(ProfileCapabilities.monitorTarget(JSONArray().put(migrated),"Kobra 4",epoch).canMonitor)
        assertFalse(ProfileCapabilities.monitorTarget(JSONArray().put(migrated),"Kobra 4","different").canMonitor)
        assertFalse(ProfileCapabilities.monitorTarget(JSONArray(),"Kobra X",epoch).canMonitor)
    }
}
