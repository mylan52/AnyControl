package fr.kobrax.remote

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CumulativePrintHoursTest {
    private val epoch = "central-epoch"
    private val a = "sensor.x_status"
    private val b = "sensor.k4_status"
    private val ha = "input_number.x_heures_totales"
    private val hb = "input_number.k4_heures_totales"
    private fun profile(name:String,model:String,device:String,status:String) = JSONObject()
        .put("name",name).put("model_id",model).put("ha_device_id",device)
        .put("entities",JSONObject().put("status",status)).put(CentralHaProfiles.BINDING_EPOCH,epoch)
    private val profiles = JSONArray().put(profile("X","kobra_x","x",a)).put(profile("4","kobra_4","k4",b))
    private fun entity(id:String,device:String,translation:String="",platform:String="anycubic") =
        PrinterEntityDiscovery.Entity(id,device,translationKey=translation,platform=platform)
    private val registry=HomeAssistantRegistry.Snapshot(
        listOf(PrinterEntityDiscovery.Device("x","Anycubic Kobra X","Anycubic","X",identifiers=setOf("anycubic" to "x")),
            PrinterEntityDiscovery.Device("k4","Anycubic Kobra 4","Anycubic","4",identifiers=setOf("anycubic" to "k4"))),
        listOf(entity(a,"x","status"),entity(b,"k4","status"),entity(ha,"",platform="input_number"),entity(hb,"",platform="input_number"),
            entity("sensor.x_elapsed_time","x","elapsed_time")))
    private fun state(id:String,value:String,unit:String="h",restored:Boolean=false) = JSONObject().put("entity_id",id).put("state",value)
        .put("attributes",JSONObject().put("unit_of_measurement",unit).put("restored",restored))
    private fun config(x:String=ha,y:String=hb) = state(CumulativePrintHours.CONFIG_ENTITY,JSONObject().put(a,x).put(b,y).toString())
    @Test fun exactConfiguredCountersReadForBothProfiles() {
        val targets=CumulativePrintHours.targets(profiles,registry,epoch)
        val reads=mutableListOf<String>()
        val readings=CumulativePrintHours.scan(targets,registry) { id ->
            reads.add(id)
            when(id){CumulativePrintHours.CONFIG_ENTITY->config();ha->state(ha,"93.9");hb->state(hb,"0");else->null}
        }
        assertEquals(listOf(CumulativePrintHours.CONFIG_ENTITY,ha,hb),reads)
        assertEquals(mapOf("X" to 93.9,"4" to 0.0),readings.associate { it.target.profile to it.hours })
        assertEquals(listOf("x","k4"),readings.map { it.target.deviceId })
    }
    @Test fun duplicateAndWrongOwnerAreRejected() {
        val targets=CumulativePrintHours.targets(profiles,registry,epoch)
        assertTrue(CumulativePrintHours.configured(config(ha,ha)).isEmpty())
        val wrong=registry.copy(entities=registry.entities.map { if(it.id==ha)it.copy(deviceId="k4") else it })
        assertNull(CumulativePrintHours.source(targets.first(),wrong,CumulativePrintHours.configured(config())))
        assertFalse(CumulativePrintHours.configured(config("sensor.x_elapsed_time",hb)).containsKey(a))
        val duplicated=JSONArray(profiles.toString()).put(profile("Another X","kobra_x","x",a))
        assertEquals(listOf("4"),CumulativePrintHours.targets(duplicated,registry,epoch).map { it.profile })
        assertTrue(CumulativePrintHours.targets(profiles,registry,"other").isEmpty())
    }
    @Test fun invalidUnavailableRestoredAndWrongUnitsCannotOverwrite() {
        assertNull(CumulativePrintHours.hours(state(ha,"unknown"),ha))
        assertNull(CumulativePrintHours.hours(state(ha,"NaN"),ha))
        assertNull(CumulativePrintHours.hours(state(ha,"12","g"),ha))
        assertNull(CumulativePrintHours.hours(state(hb,"12"),ha))
        assertNull(CumulativePrintHours.hours(state(ha,"12",restored=true),ha))
        assertNull(CumulativePrintHours.hours(state(ha,"-1"),ha))
        assertEquals(2.0,CumulativePrintHours.hours(state(ha,"120","min"),ha)!!,0.0)
        assertEquals(2.0,CumulativePrintHours.hours(state(ha,"7200","s"),ha)!!,0.0)
    }
    @Test fun nativeCumulativeOnlyWithExactTranslationAndOwnership() {
        val target=CumulativePrintHours.targets(profiles,registry,epoch).first()
        assertNull(CumulativePrintHours.source(target,registry,emptyMap()))
        val native=registry.copy(entities=registry.entities+entity("sensor.x_total_print_time","x","total_print_time"))
        assertEquals("sensor.x_total_print_time",CumulativePrintHours.source(target,native,emptyMap()))
        val yaml=registry.copy(entities=registry.entities.filter { it.id!=ha })
        assertEquals(ha,CumulativePrintHours.source(target,yaml,CumulativePrintHours.configured(config())))
    }
}
