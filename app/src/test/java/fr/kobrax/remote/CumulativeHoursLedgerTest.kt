package fr.kobrax.remote

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28])
class CumulativeHoursLedgerTest {
    @Test fun independentExistingCountersNoDoubleCountingOrCrossProfileWrite() {
        val app = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val prefs = app.getSharedPreferences("hours-test",Context.MODE_PRIVATE)
        val epoch="e"
        fun profile(name:String,device:String,status:String)=JSONObject().put("name",name).put("ha_device_id",device)
            .put("entities",JSONObject().put("status",status)).put(CentralHaProfiles.BINDING_EPOCH,epoch)
        val profiles=JSONArray().put(profile("X","x","sensor.x_status")).put(profile("4","k4","sensor.k4_status"))
        prefs.edit().putString("printer_profiles",profiles.toString()).putString(CentralHaProfiles.REGISTRY_EPOCH,epoch)
            .putString("active_printer_profile","4").commit()
        MaintenanceTracker.setCurrentHours(prefs,12.0)
        val x=CumulativePrintHours.Reading(CumulativePrintHours.Target("X","x",epoch,"sensor.x_status"),"input_number.x_total",93.9)
        val k4=CumulativePrintHours.Reading(CumulativePrintHours.Target("4","k4",epoch,"sensor.k4_status"),"input_number.k4_total",0.0)
        assertTrue(MaintenanceTracker.acceptCumulativeHours(prefs,x))
        assertTrue(MaintenanceTracker.acceptCumulativeHours(prefs,k4))
        assertEquals(12.0,MaintenanceTracker.currentHours(prefs),0.001)
        assertEquals(0.0,MaintenanceTracker.cumulativeSource(prefs)!!.observedHours,0.001)
        prefs.edit().putString("active_printer_profile","X").commit()
        assertEquals(93.9,MaintenanceTracker.currentHours(prefs),0.001)
        MaintenanceTracker.recordJobElapsedTimeSample(prefs,"3","h",true)
        MaintenanceTracker.recordPrintObservation(prefs,true,1000)
        MaintenanceTracker.recordPrintObservation(prefs,true,61000)
        assertEquals(93.9,MaintenanceTracker.currentHours(prefs),0.001)
        assertTrue(MaintenanceTracker.acceptCumulativeHours(prefs,x.copy(hours=95.0)))
        assertTrue(MaintenanceTracker.acceptCumulativeHours(prefs,x.copy(hours=95.0)))
        assertEquals(95.0,MaintenanceTracker.currentHours(prefs),0.001)
        assertFalse(MaintenanceTracker.acceptCumulativeHours(prefs,x.copy(target=x.target.copy(deviceId="k4"),hours=200.0)))
        prefs.edit().putString(CentralHaProfiles.REGISTRY_EPOCH,"new").commit()
        assertNull(MaintenanceTracker.cumulativeSource(prefs))
        assertFalse(MaintenanceTracker.acceptCumulativeHours(prefs,x.copy(hours=200.0)))
        assertEquals(95.0,MaintenanceTracker.currentHours(prefs),0.001)
    }
}
