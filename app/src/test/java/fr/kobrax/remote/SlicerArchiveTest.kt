package fr.kobrax.remote

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SlicerArchiveTest {
    private fun generated() = JSONArray(listOf(
        JSONObject().put("plate", 1).put("size", 100),
        JSONObject().put("plate", 2).put("size", 200)))
    private fun valid() = JSONObject().put("gcodes", generated()).put("archive", JSONObject()
        .put("status", "saved").put("path", "archives/model-abc123").put("plates", JSONArray(listOf(
            JSONObject().put("plate", 1).put("filename", "plate_1.gcode").put("size", 100),
            JSONObject().put("plate", 2).put("filename", "plate_2.gcode").put("size", 200)))))
    @Test fun neverClaimsArchiveUnlessRequestedAndConfirmed() {
        assertEquals("disabled", SlicerArchive.parse(JSONObject(), false).status)
        assertEquals("unknown", SlicerArchive.parse(JSONObject(), true).status)
        assertEquals("unknown", SlicerArchive.parse(valid(), false).status)
        assertEquals("saved", SlicerArchive.parse(valid(), true).status)
        assertEquals("archives/model-abc123", SlicerArchive.parse(valid(), true).path)
        val failed = JSONObject().put("archive", JSONObject().put("status", "error").put("error", "quota"))
        assertEquals("error", SlicerArchive.parse(failed, true).status)
        assertTrue(SlicerArchive.parse(failed, true).message().contains("quota"))
    }
    @Test fun exactPlatesAndSafeRelativePathsRequired() {
        for (path in listOf("../archives/unsafe", "archives/../secret", "/share/kobra_slicer/archives/x", "archives/..")) {
            val result = valid()
            result.getJSONObject("archive").put("path", path)
            assertEquals(path, "unknown", SlicerArchive.parse(result, true).status)
        }
        val wrongSize = valid()
        wrongSize.getJSONObject("archive").getJSONArray("plates").getJSONObject(0).put("size", 101)
        assertEquals("unknown", SlicerArchive.parse(wrongSize, true).status)
        val wrongName = valid()
        wrongName.getJSONObject("archive").getJSONArray("plates").getJSONObject(0).put("filename", "../plate_1.gcode")
        assertEquals("unknown", SlicerArchive.parse(wrongName, true).status)
        val missing = valid()
        missing.getJSONObject("archive").getJSONArray("plates").remove(1)
        assertEquals("unknown", SlicerArchive.parse(missing, true).status)
    }
}
