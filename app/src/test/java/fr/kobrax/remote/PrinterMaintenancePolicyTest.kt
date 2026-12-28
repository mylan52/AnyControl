package fr.kobrax.remote

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PrinterMaintenancePolicyTest {
    private val heater = SmartPreheatPolicy.Target("s1", "sensor.s1_status", "binary_sensor.s1_printing",
        "number.s1_nozzle_target", "number.s1_bed_target")
    private val roles = mapOf("status" to heater.status, "printing" to heater.printing, "nozzle_target" to heater.nozzle,
        "bed_target" to heater.bed, "nozzle" to "sensor.s1_nozzle_temperature", "bed" to "sensor.s1_bed_temperature")
    private fun profile(mappings: Map<String, String> = roles) = JSONObject().put("ha_device_id", heater.device).put("entities", JSONObject(mappings))
    private fun registry(mappings: Map<String, String> = roles, model: String = "Anycubic Kobra S1") =
        HomeAssistantRegistry.Snapshot(listOf(PrinterEntityDiscovery.Device("s1", model, "Anycubic", "Imprimante",
            identifiers = setOf("anycubic" to "serial"))),
            mappings.map { (role, id) -> PrinterEntityDiscovery.Entity(id, "s1", translationKey = when (role) { "nozzle" -> "nozzle_temperature"; "bed" -> "bed_temperature"; else -> role }, platform = "anycubic") })
    private fun state(v: Any, unit: String = "°C", max: Int = 300) = JSONObject().put("state", v)
        .put("attributes", JSONObject().put("min", 0).put("max", max).put("unit_of_measurement", unit))
    private fun snapshot(id: String) = when (id) {
        heater.status -> state("idle")
        heater.printing -> state("off")
        heater.nozzle -> state(0)
        heater.bed -> state(0, max = 110)
        roles["nozzle"], roles["bed"] -> state(24)
        else -> error("unknown")
    }

    @Test fun heatingOnlyOneElementNeverRequiresReadsOrWritesForOther() {
        for ((h, excluded, expected, temp) in listOf(
            listOf(SmartPreheatPolicy.Heating.NOZZLE, "bed_target", heater.nozzle, 200),
            listOf(SmartPreheatPolicy.Heating.BED, "nozzle_target", heater.bed, 60)
        )) {
            val heating = h as SmartPreheatPolicy.Heating
            val mapping = roles - (excluded as String)
            val target = SmartPreheatPolicy.target("kobra_s1", profile(mapping), heating = heating)!!
            assertNull(SmartPreheatPolicy.target("kobra_s1", profile(mapping)))
            assertTrue(SmartPreheatPolicy.verified("kobra_s1", target, registry(mapping), heating = heating))
            assertFalse(SmartPreheatPolicy.verified("kobra_s1", target, registry(mapping, "Anycubic Kobra X"), heating = heating))
            val reads = mutableListOf<String>()
            val writes = mutableListOf<Pair<String, Int>>()
            val n = SmartPreheatPolicy.apply(SmartPreheatPolicy.presets.first(), target, { id -> reads.add(id); snapshot(id) },
                { true }, { id, t -> writes.add(id to t) }, heating)
            assertEquals(1, n)
            assertEquals(listOf(expected to temp), writes)
            assertFalse(reads.contains(roles[excluded]))
            assertFalse(reads.contains(""))
        }
    }

    @Test fun unavailableUnselectedEntityDoesNotBlockSelectedElement() {
        val writes = mutableListOf<String>()
        val count = SmartPreheatPolicy.apply(SmartPreheatPolicy.presets.first(), heater, { id ->
            if (id == heater.bed) error("must not read") else snapshot(id)
        }, { true }, { id, _ -> writes.add(id) }, SmartPreheatPolicy.Heating.NOZZLE)
        assertEquals(1, count)
        assertEquals(listOf(heater.nozzle), writes)
    }

    @Test fun selectionLimitsRecheckedAndNeverSwapped() {
        val reads = mutableListOf<String>()
        val writes = mutableListOf<String>()
        val result = runCatching { SmartPreheatPolicy.apply(SmartPreheatPolicy.presets.first(), heater, { id ->
            reads.add(id)
            if (id == heater.nozzle && reads.count { it == id } > 1) state(0, max = 150) else snapshot(id)
        }, { true }, { id, _ -> writes.add(id) }, SmartPreheatPolicy.Heating.NOZZLE) }
        assertTrue(result.isFailure)
        assertTrue(writes.isEmpty())
        assertFalse(SmartPreheatPolicy.verified("kobra_s1", heater.copy(nozzle = heater.bed), registry(),
            heating = SmartPreheatPolicy.Heating.NOZZLE))
    }

    @Test fun nozzleAssistantUsesDocumentedMaterialTemperatureAndMeasuredCelsius() {
        for (m in PrinterMaintenancePolicy.materials) {
            assertTrue(m.suggested in m.normalRange)
            assertTrue(PrinterMaintenancePolicy.normalForAssistedHeating(m, state(24), m.suggested))
            assertFalse(PrinterMaintenancePolicy.normalForAssistedHeating(m, state("unavailable"), m.suggested))
            assertFalse(PrinterMaintenancePolicy.normalForAssistedHeating(m, state(25, "°F"), m.suggested))
            assertFalse(PrinterMaintenancePolicy.normalForAssistedHeating(m, state(299), m.suggested))
            assertFalse(PrinterMaintenancePolicy.normalForAssistedHeating(m, state(25), 299))
        }
        assertFalse(PrinterMaintenancePolicy.normalForAssistedHeating(
            PrinterMaintenancePolicy.Material("Unknown", 100..300, 240), state(20), 240))
        assertTrue(PrinterMaintenancePolicy.verifiedNozzleSensor("kobra_s1", heater, roles.getValue("nozzle"), registry()))
        assertFalse(PrinterMaintenancePolicy.verifiedNozzleSensor("kobra_s1", heater, roles.getValue("bed"), registry()))
        assertFalse(PrinterMaintenancePolicy.verifiedNozzleSensor("kobra_s1", heater, roles.getValue("nozzle"), registry(roles - "nozzle")))
    }

    @Test fun removalChecksAllActualAndTargetTemperaturesWithoutWrites() {
        val target = PrinterMaintenancePolicy.coolingTarget("kobra_s1", profile())!!
        assertTrue(PrinterMaintenancePolicy.verifiedCooling("kobra_s1", target, registry()))
        assertFalse(PrinterMaintenancePolicy.verifiedCooling("kobra_s1", target, registry(roles - "nozzle")))
        assertNull(PrinterMaintenancePolicy.coolingTarget("photon_mono_m7", profile()))
        fun status(override: Map<String, JSONObject> = emptyMap()) =
            PrinterMaintenancePolicy.coolingStatus(target, { id -> override[id] ?: snapshot(id) }, { true }).status
        assertEquals(PrinterMaintenancePolicy.CoolingStatus.COOL, status())
        assertEquals(PrinterMaintenancePolicy.CoolingStatus.WAIT, status(mapOf(roles.getValue("bed") to state(60))))
        assertEquals(PrinterMaintenancePolicy.CoolingStatus.WAIT, status(mapOf(roles.getValue("nozzle") to state(220))))
        assertEquals(PrinterMaintenancePolicy.CoolingStatus.HEATING_ENABLED, status(mapOf(heater.bed to state(60))))
        assertEquals(PrinterMaintenancePolicy.CoolingStatus.UNKNOWN, status(mapOf(roles.getValue("bed") to state("unknown"))))
        assertEquals(PrinterMaintenancePolicy.CoolingStatus.UNKNOWN, status(mapOf(roles.getValue("nozzle") to state(25, "°F"))))
        assertEquals(PrinterMaintenancePolicy.CoolingStatus.NOT_IDLE, status(mapOf(heater.status to state("printing"))))
        assertEquals(PrinterMaintenancePolicy.CoolingStatus.NOT_IDLE, status(mapOf(heater.printing to state("on"))))
        assertEquals(PrinterMaintenancePolicy.CoolingStatus.NOT_IDLE,
            PrinterMaintenancePolicy.coolingStatus(target, { error("must not read") }, { false }).status)
    }
}
