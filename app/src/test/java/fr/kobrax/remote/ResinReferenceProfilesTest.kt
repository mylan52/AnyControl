package fr.kobrax.remote

import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ResinReferenceProfilesTest {
    private fun data(): JSONObject {
        val file = listOf(File("src/main/res/raw/resin_reference_profiles.json"), File("app/src/main/res/raw/resin_reference_profiles.json")).first { it.isFile }
        return JSONObject(file.readText())
    }

    @Test fun allBundledReferenceTablesAreExactAndReadOnly() {
        val data = data()
        val models = data.getJSONObject("profiles").keys().asSequence().toList()
        assertEquals(26, models.size)
        assertEquals(360, models.sumOf { ResinReferenceProfiles.read(it, data).size })
        assertTrue(ResinReferenceProfiles.read("kobra_x", data).isEmpty())
        assertTrue(ResinReferenceProfiles.read("photon_zero", data).isEmpty())
        val p1 = ResinReferenceProfiles.read("photon_p1", data)
        val max = ResinReferenceProfiles.read("photon_p1_max", data)
        assertEquals(42, p1.size); assertEquals(44, max.size)
        val resin = p1.single { it.resin == "Standard Resin" && it.mode == "Normal" }
        assertEquals("2s", resin.parameters["Exposure Time"])
        assertEquals("50.000", resin.parameters["Layer height (published, ambiguous unit)"])
        assertTrue(ResinReferenceProfiles.details(resin).contains("unité incohérente"))
        assertEquals("2.8s", max.single { it.resin == "Standard Resin" && it.mode == "Normal" }.parameters["Exposure Time"])
        assertEquals(16, ResinReferenceProfiles.read("photon_mono_m7_max", data).size)
    }
}
