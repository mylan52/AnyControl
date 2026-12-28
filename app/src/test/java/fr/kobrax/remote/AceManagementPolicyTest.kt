package fr.kobrax.remote

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import fr.kobrax.remote.PrinterEntityDiscovery.Device
import fr.kobrax.remote.PrinterEntityDiscovery.Entity
import fr.kobrax.remote.AceManagementPolicy as P

class AceManagementPolicyTest {
    private val k4=Device("printer-a","Kobra 4","Anycubic","Printer A",identifiers=setOf("anycubic" to "SA"))
    private val x=Device("printer-b","Kobra X","Anycubic","Printer B",identifiers=setOf("anycubic" to "SB"))
    private val future=Device("printer-c","Kobra S1 Max","Anycubic","Printer C",identifiers=setOf("anycubic" to "SC"))
    private fun box(parent:Device,n:Int,model:String="ACE 2")=Device(
        parent.id+"-$n",model,"Anycubic","Custom name $n",viaDeviceId=parent.id,
        identifiers=setOf("anycubic" to "${parent.identifiers.single().second}_ace$n"))
    private fun entity(b:Device,domain:String,suffix:String,translation:String,id:String=domain+".renamed_"+b.id.replace("-","_")+"_"+suffix,disabled:Boolean=false)=
        Entity(id,b.id,translationKey=translation,platform="anycubic",disabled=disabled,uniqueId=b.identifiers.single().second+"_"+suffix)
    private fun entities(b: Device)=listOf(
        entity(b,"sensor","slot_1","ace_slot"),
        entity(b,"sensor","slot_1_remaining","ace_slot_remaining"),
        entity(b,"sensor","slot_2","ace_slot"),
        entity(b,"sensor","loaded_slot","ace_loaded_slot"),
        entity(b,"sensor","humidity","ace_humidity"),
        entity(b,"sensor","box_temperature","ace_box_temperature"),
        entity(b,"sensor","drying_remaining","ace_drying_remaining"),
        entity(b,"switch","auto_feed","ace_auto_feed"),
        entity(b,"switch","drying","ace_drying"),
        entity(b,"number","drying_temp","drying_temp"),
        entity(b,"number","drying_duration","drying_duration"))
    private fun state(e:Entity,s:String,attributes:JSONObject=JSONObject())=JSONObject().put("entity_id",e.id).put("state",s).put("attributes",attributes)
    private fun snapshot(parent:Device,bs:List<Device>,other:List<Device> = emptyList()):HomeAssistantRegistry.Snapshot =
        HomeAssistantRegistry.Snapshot(listOf(parent)+bs+other,bs.flatMap(::entities))
    private fun attrs(min:Int,max:Int,step:Int,unit:String)=JSONObject().put("min",min).put("max",max).put("step",step).put("unit_of_measurement",unit)
    private fun states(es: List<Entity>):Map<String,JSONObject> = es.associate { e -> e.id to when(e.translationKey) {
        "ace_slot"->state(e,if(e.uniqueId.endsWith("slot_1")) "TPU" else "Empty",JSONObject().put("material","TPU").put("color","#6F6F6F"))
        "ace_slot_remaining"->state(e,"100",JSONObject().put("unit_of_measurement","%"))
        "ace_loaded_slot"->state(e,"None")
        "ace_humidity"->state(e,"23",JSONObject().put("unit_of_measurement","%"))
        "ace_box_temperature"->state(e,"55",JSONObject().put("unit_of_measurement","°C"))
        "ace_drying_remaining"->state(e,"0",JSONObject().put("unit_of_measurement","min"))
        "ace_drying","ace_auto_feed"->state(e,"off")
        "drying_temp"->state(e,"45",attrs(35,65,5,"°C"))
        "drying_duration"->state(e,"4",attrs(1,12,1,"h"))
        else->state(e,"unknown")
    } }
    private fun target(d:Device)=AceAccessoryDiscovery.Target(d.model,d.id)
    private fun one(registry:HomeAssistantRegistry.Snapshot,parent:Device=k4,values:Map<String,JSONObject> = states(registry.entities)):P.UnitState {
        val box=P.discover(target(parent),registry,emptySet()){values[it]}.boxes.single()
        return P.readUnit(box){values[it]}
    }

    @Test fun exactLiveSlotsAndControlsFollowKobra4FromRegistry() {
        val b=box(k4,0); val reg=snapshot(k4,listOf(b))
        val u=one(reg)
        assertEquals(11,u.box.entities.size)
        assertEquals("TPU",u.state("slot_1"));assertEquals("Empty",u.state("slot_2"))
        assertEquals(100.0,P.remaining(u,1)!!,0.0);assertNull(P.remaining(u,2))
        assertEquals("#6F6F6F",P.color(u,1));assertEquals(45.0,P.setpoint(u,P.TEMP)!!,0.0)
        assertEquals((35..65 step 5).map(Int::toDouble),P.range(u,P.TEMP)!!.choices())
        assertEquals((1..12).map(Int::toDouble),P.range(u,P.TIME)!!.choices())
    }

    @Test fun discoversLaterPrinterAndSeveralNewBoxesWithoutNamePrefixOrModelAllowlist() {
        val a=box(k4,0);val b=box(k4,1,"ACE Pro");val x1=box(x,0);val c=box(future,0)
        val reg=snapshot(k4,listOf(a,b,x1,c),listOf(x,future))
        val values=states(reg.entities);val called=mutableListOf<String>()
        val first=P.discover(target(k4),reg,emptySet()){called+=it;values[it]}
        assertEquals(listOf(a.id,b.id),first.boxes.map{it.deviceId})
        assertFalse(called.any{it in entities(x1).map{e->e.id} || it in entities(c).map{e->e.id}})
        assertEquals(c.id,P.discover(target(future),reg,emptySet()){values[it]}.boxes.single().deviceId)
        assertTrue(P.discover(target(k4),reg,setOf(k4.id)){values[it]}.boxes.isEmpty())
        val removed=reg.copy(devices=reg.devices-a)
        assertEquals(listOf(b.id),P.discover(target(k4),removed,emptySet()){values[it]}.boxes.map{it.deviceId})
    }

    @Test fun wrongOwnerOrDuplicateOrDisabledNeverWrites() {
        val b=box(k4,0);val reg=snapshot(k4,listOf(b),listOf(x))
        val es=reg.entities
        val feed=es.single{it.translationKey=="ace_auto_feed"}
        val wrong=reg.copy(entities=es-feed+feed.copy(uniqueId="SB_ace0_auto_feed"))
        assertFalse(one(wrong).box.entities.containsKey(P.AUTO))
        val dup=reg.copy(entities=es+feed.copy(id="switch.other"))
        assertNull(P.command(one(dup),P.AUTO,on=true,idle=true))
        val disabled=reg.copy(entities=es-feed+feed.copy(disabled=true))
        assertNull(P.command(one(disabled),P.AUTO,on=true,idle=true))
        val moved=reg.copy(devices=listOf(k4,x,b.copy(viaDeviceId=x.id)))
        assertTrue(P.discover(target(x),moved,emptySet()){states(es)[it]}.boxes.isEmpty())
        val unbound=target(k4).copy(deviceId="")
        assertTrue(P.discover(unbound,reg,emptySet()){states(es)[it]}.boxes.isEmpty())
    }

    @Test fun builtInNeverExposesDryerButMayExposeAutoFeed() {
        val reg=snapshot(x,listOf(box(x,-1,"ACE 2 (built-in)")))
        val u=one(reg,x)
        assertFalse(P.DRY in u.box.entities);assertFalse(P.TEMP in u.box.entities)
        assertNotNull(P.command(u,P.AUTO,on=true,idle=true))
    }

    @Test fun dryStartRequiresCurrentOffAndBothExactSetpoints() {
        val u=one(snapshot(k4,listOf(box(k4,0))))
        val start=P.command(u,P.DRY,on=true)!!
        assertEquals("/api/services/switch/turn_on",start.path);assertEquals(45.0,start.expectedTemp!!,0.0)
        assertEquals(4.0,start.expectedTime!!,0.0)
        assertTrue(P.verifies(start,u,false))
        val changed=u.copy(values=u.values+(P.TEMP to JSONObject(u.values.getValue(P.TEMP).toString()).put("state","50")))
        assertFalse(P.verifies(start,changed,false))
        val on=u.copy(values=u.values+(P.DRY to JSONObject(u.values.getValue(P.DRY).toString()).put("state","on")))
        assertNull(P.command(on,P.DRY,on=true));assertNotNull(P.command(on,P.DRY,on=false))
        val noTime=u.copy(values=u.values-P.TIME);assertNull(P.command(noTime,P.DRY,on=true))
        assertNull(P.command(u,P.DRY,on=false))
    }

    @Test fun setpointStrictStepAndUnitAndAutoFeedIdle() {
        val u=one(snapshot(k4,listOf(box(k4,0))))
        for(v in listOf(34.0,66.0,47.0,Double.NaN,45.0))assertNull(P.command(u,P.TEMP,value=v))
        assertNull(P.command(u,P.TIME,value=13.0));assertNull(P.command(u,P.TIME,value=2.5))
        val cmd=P.command(u,P.TEMP,value=50.0)!!
        assertEquals("/api/services/number/set_value",cmd.path);assertEquals(50.0,cmd.body().getDouble("value"),0.0)
        assertEquals(u.box.entities[P.TEMP],cmd.body().getString("entity_id"))
        assertNull(P.command(u,P.AUTO,on=true,idle=false))
        assertNotNull(P.command(u,P.AUTO,on=true,idle=true))
        val bad=u.copy(values=u.values+(P.TEMP to JSONObject(u.values.getValue(P.TEMP).toString()).put("attributes",attrs(35,75,5,"°C"))))
        assertNull(P.command(bad,P.TEMP,value=50.0));assertNull(P.command(bad,P.DRY,on=true))
        val swapped=u.copy(box=u.box.copy(entities=u.box.entities+(P.TEMP to "number.other_unit")))
        assertFalse(P.verifies(cmd,swapped,false))
    }

    @Test fun serviceRequestsOnlyUseExactRoleAndPayload() {
        val u=one(snapshot(k4,listOf(box(k4,0))))
        val credentials=HomeAssistantConnection.credentials("https://ha.example.test","test-token")
        val cmd=P.command(u,P.TEMP,value=55.0)!!
        val req=P.request(credentials,cmd)
        assertEquals("https://ha.example.test/api/services/number/set_value",req.url.toString())
        assertEquals("POST",req.method)
        assertEquals("Bearer test-token",req.header("Authorization"))
        assertEquals(setOf("entity_id","value"),cmd.body().keys().asSequence().toSet())
        val start=P.command(u,P.DRY,on=true)!!
        assertEquals(setOf("entity_id"),start.body().keys().asSequence().toSet())
        assertEquals("https://ha.example.test/api/services/switch/turn_on",P.request(credentials,start).url.toString())
        val other=one(snapshot(k4,listOf(box(k4,1))))
        assertFalse(P.verifies(start,other,false))
    }

    @Test fun missingTelemetryCannotBeReplacedWithAvailableSetpointsOrFakeEntity() {
        val reg=snapshot(k4,listOf(box(k4,0)));val v=states(reg.entities)
        val replaced=v.mapValues { (id,json) -> if(id.startsWith("sensor.")) JSONObject(json.toString()).put("entity_id","sensor.unrelated") else json }
        assertTrue(P.discover(target(k4),reg,emptySet()){replaced[it]}.boxes.isEmpty())
        val u=one(reg)
        val unconfirmed=u.copy(box=u.box.copy(writable=false))
        assertNull(P.command(unconfirmed,P.DRY,on=true))
        val fake=P.readUnit(u.box){ JSONObject().put("entity_id","switch.other").put("state","on") }
        assertTrue(fake.values.isEmpty())
    }

    @Test fun autoFeedRequiresOwnedIdleAndNotPrinting() {
        val st=Entity("sensor.status_a",k4.id,translationKey="status",platform="anycubic")
        val pr=Entity("binary_sensor.print_a",k4.id,translationKey="printing",platform="anycubic")
        val reg=HomeAssistantRegistry.Snapshot(listOf(k4,x),listOf(st,pr))
        assertTrue(P.idle(k4.id,reg){ id -> if(id==st.id)state(st,"idle") else state(pr,"off") })
        assertFalse(P.idle(k4.id,reg){ id -> if(id==st.id)state(st,"printing") else state(pr,"on") })
        assertFalse(P.idle(k4.id,reg.copy(entities=listOf(st,pr.copy(deviceId=x.id)))){null})
    }
}
