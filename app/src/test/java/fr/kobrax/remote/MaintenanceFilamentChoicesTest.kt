package fr.kobrax.remote

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import fr.kobrax.remote.SmartPreheatPolicy.Heating

class MaintenanceFilamentChoicesTest {
    private val remote = listOf(
        SmartPreheatPolicy.RemotePreset("Anycubic PETG-CF", "PETG-CF", 255, 75, "textured_plate"),
        SmartPreheatPolicy.RemotePreset("Anycubic ASA", "ASA", null, 90, "textured_plate"),
        SmartPreheatPolicy.RemotePreset("Generic PLA", "PLA", 205, 60, "textured_plate"),
        SmartPreheatPolicy.RemotePreset("Generic PETG", "PETG", 240, 80, "textured_plate")
    )
    @Test fun bothMenusIncludeLocalExactProfilesAndLoadedMaterialsWithoutPrefixMatching() {
        for (h in listOf(Heating.NOZZLE, Heating.BED)) {
            val choices = MaintenanceFilamentChoices.build(h,listOf("PETG-CF","PCTG","pla","PETG-CF"),remote)
            assertEquals(1,choices.count { it.name == "PETG-CF" })
            assertTrue(choices.any { it.name == "PETG-CF" && it.loaded })
            assertTrue(choices.any { it.name == "Anycubic PETG-CF" && it.loaded })
            assertTrue(choices.any { it.name == "PCTG" && it.loaded && it.remote == null })
            assertTrue(choices.any { it.name == "PLA" && it.loaded })
            assertFalse(choices.first { it.name == "PETG" }.loaded)
            assertTrue(remote.all { r -> choices.any { it.remote == r } })
            assertTrue(choices.takeWhile { it.loaded }.size == choices.count { it.loaded })
        }
    }
    @Test fun unknownLoadedMaterialNeedsExplicitManufacturerValueAndConfirmation() {
        for (h in listOf(Heating.NOZZLE, Heating.BED)) {
            val c = MaintenanceFilamentChoices.build(h,listOf("PETG-CF"),emptyList()).first()
            assertNull(MaintenanceFilamentChoices.suggested(c,"kobra_4",h))
            assertNull(MaintenanceFilamentChoices.resolve(c,"kobra_4",h,null,true))
            assertNull(MaintenanceFilamentChoices.resolve(c,"kobra_4",h,if(h.nozzle) 255 else 75,false))
            assertNull(MaintenanceFilamentChoices.resolve(c,"kobra_4",h,if(h.nozzle) 300 else 110,true))
            assertNotNull(MaintenanceFilamentChoices.resolve(c,"kobra_4",h,if(h.nozzle) 255 else 75,true))
        }
    }
    @Test fun exactRemoteUsesOnlySelectedHeaterAndRejectsAbsentOrOutOfRangeValues() {
        val choices = MaintenanceFilamentChoices.build(Heating.NOZZLE, listOf("PETG-CF"), remote)
        val cf = choices.first { it.name == "Anycubic PETG-CF" }
        val asa = choices.first { it.name == "Anycubic ASA" }
        assertEquals(255, MaintenanceFilamentChoices.suggested(cf,"kobra_4",Heating.NOZZLE))
        assertEquals(75, MaintenanceFilamentChoices.suggested(cf,"kobra_4",Heating.BED))
        assertNull(MaintenanceFilamentChoices.suggested(asa,"kobra_4",Heating.NOZZLE))
        assertNull(MaintenanceFilamentChoices.suggested(cf.copy(remote = cf.remote!!.copy(bedType = null)),"kobra_4",Heating.BED))
        assertNull(MaintenanceFilamentChoices.suggested(cf.copy(remote = cf.remote!!.copy(bed = 110)),"kobra_4",Heating.BED))
        assertNull(MaintenanceFilamentChoices.resolve(cf,"kobra_4",Heating.NOZZLE,255,false))
        val s = MaintenanceFilamentChoices.resolve(cf,"kobra_4",Heating.NOZZLE,200,true)!!
        assertEquals(255,s.value)
        assertNull(MaintenanceFilamentChoices.bed(s))
        val m = MaintenanceFilamentChoices.nozzle(s)!!
        val actual = JSONObject().put("state",25).put("attributes",JSONObject().put("unit_of_measurement","°C"))
        assertTrue(PrinterMaintenancePolicy.normalForAssistedHeating(m,actual,255))
        assertFalse(PrinterMaintenancePolicy.normalForAssistedHeating(m,actual,260))
        assertFalse(PrinterMaintenancePolicy.normalForAssistedHeating(m.copy(suggested = 260),actual,260))
        assertNull(MaintenanceFilamentChoices.nozzle(s.copy(value = 280)))
        val bed = MaintenanceFilamentChoices.bed(MaintenanceFilamentChoices.resolve(cf,"kobra_4",Heating.BED,null,true)!!)!!
        assertEquals(75,bed.suggested)
        assertEquals(75..75,bed.normalRange)
    }
}
