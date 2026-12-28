package fr.kobrax.remote

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BedReleasePolicyTest {
    private val heater = SmartPreheatPolicy.Target("s1", "sensor.s1_status", "binary_sensor.s1_printing",
        "number.s1_nozzle_target", "number.s1_bed_target")
    private val roles = mapOf("status" to heater.status, "printing" to heater.printing,
        "nozzle_target" to heater.nozzle, "bed_target" to heater.bed,
        "nozzle" to "sensor.s1_nozzle_temperature", "bed" to "sensor.s1_bed_temperature")
    private val cooling = PrinterMaintenancePolicy.CoolingTarget("s1", roles)
    private fun state(v: Any, unit: String = "°C", max: Int = 110) = JSONObject().put("state", v)
        .put("attributes", JSONObject().put("min", 0).put("max", max).put("unit_of_measurement", unit))
    private fun snapshot(id: String) = when (id) {
        heater.status -> JSONObject().put("state", "idle")
        heater.printing -> JSONObject().put("state", "off")
        heater.nozzle -> state(0, max = 300)
        heater.bed -> state(0)
        roles["nozzle"], roles["bed"] -> state(24)
        else -> error("unknown")
    }

    @Test fun allDocumentedMaterialsUseOnlyLowReferenceSetpointAndBedWrite() {
        val expected = mapOf("PLA" to 60, "PLA+" to 55, "PETG" to 70, "TPU" to 40, "ABS" to 90)
        assertEquals(expected, PrinterMaintenancePolicy.bedMaterials.associate { it.name to it.suggested })
        for (m in PrinterMaintenancePolicy.bedMaterials) {
            assertTrue(m.suggested in m.normalRange)
            assertTrue(PrinterMaintenancePolicy.releaseHeatingReady(m, m.suggested, heater, cooling, ::snapshot) { true })
            val writes = mutableListOf<Pair<String, Int>>()
            val n = SmartPreheatPolicy.apply(SmartPreheatPolicy.Preset(m.name, 0, m.suggested), heater, ::snapshot,
                { true }, { entity, value ->
                    assertTrue(PrinterMaintenancePolicy.releaseHeatingReady(m, value, heater, cooling, ::snapshot) { true })
                    writes.add(entity to value)
                }, SmartPreheatPolicy.Heating.BED)
            assertEquals(1, n)
            assertEquals(listOf(heater.bed to m.suggested), writes)
        }
    }

    @Test fun unknownCustomTemperatureWrongDeviceAndChangedSelectionBlocked() {
        val pla = PrinterMaintenancePolicy.bedMaterials.first()
        assertFalse(PrinterMaintenancePolicy.releaseHeatingReady(
            PrinterMaintenancePolicy.BedMaterial("unknown", 40..110, 60), 60, heater, cooling, ::snapshot) { true })
        assertFalse(PrinterMaintenancePolicy.releaseHeatingReady(pla, 70, heater, cooling, ::snapshot) { true })
        assertFalse(PrinterMaintenancePolicy.releaseHeatingReady(pla, 60, heater, cooling.copy(device = "other"), ::snapshot) { true })
        assertFalse(PrinterMaintenancePolicy.releaseHeatingReady(pla, 60, heater, cooling.copy(entities = roles +
            ("bed_target" to "number.other_bed")), ::snapshot) { true })
        assertFalse(PrinterMaintenancePolicy.releaseHeatingReady(pla, 60, heater, cooling, { error("must not read") }) { false })
    }

    @Test fun activeHeatingHotbedNozzlePrintingAndBadSensorOrLimitsBlocked() {
        val pla = PrinterMaintenancePolicy.bedMaterials.first()
        fun ready(overrides: Map<String, JSONObject>) =
            PrinterMaintenancePolicy.releaseHeatingReady(pla, 60, heater, cooling, { id -> overrides[id] ?: snapshot(id) }) { true }
        for (bad in listOf(
            mapOf(heater.bed to state(30)),
            mapOf(heater.nozzle to state(200, max = 300)),
            mapOf(roles.getValue("nozzle") to state(50)),
            mapOf(roles.getValue("bed") to state(60)),
            mapOf(roles.getValue("bed") to state("unknown")),
            mapOf(roles.getValue("bed") to state(24, "°F")),
            mapOf(heater.bed to state(0, max = 50)),
            mapOf(heater.status to JSONObject().put("state", "printing")),
            mapOf(heater.printing to JSONObject().put("state", "on"))
        )) assertFalse(bad.toString(), ready(bad))
    }

    @Test fun changedBedSetpointDuringPreflightIsBlocked() {
        val pla = PrinterMaintenancePolicy.bedMaterials.first()
        var bedReads = 0
        assertFalse(PrinterMaintenancePolicy.releaseHeatingReady(pla, 60, heater, cooling, { id ->
            if (id == heater.bed && ++bedReads > 1) state(50) else snapshot(id)
        }) { true })
    }

    @Test fun explicitStopWritesZeroOnlyToBedAndNeverRetries() {
        val writes = mutableListOf<Pair<String, Int>>()
        fun read(id: String): JSONObject = if (id == heater.bed) state(60) else snapshot(id)
        assertEquals(1, SmartPreheatPolicy.apply(SmartPreheatPolicy.Preset("Stop bed", 0, 0), heater,
            ::read, { true }, { entity, value -> writes += entity to value }, SmartPreheatPolicy.Heating.BED))
        assertEquals(listOf(heater.bed to 0), writes)
        writes.clear()
        val failure = runCatching { SmartPreheatPolicy.apply(SmartPreheatPolicy.Preset("Stop bed", 0, 0), heater,
            ::read, { true }, { entity, value -> writes += entity to value; throw java.io.IOException("refused") }, SmartPreheatPolicy.Heating.BED) }
        assertTrue(failure.isFailure)
        assertEquals(listOf(heater.bed to 0), writes)
    }
}
