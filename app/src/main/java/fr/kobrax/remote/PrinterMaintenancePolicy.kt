package fr.kobrax.remote

import org.json.JSONObject

/** Maintenance is deliberately a read/heat-only assistant, never a movement or extrusion control. */
internal object PrinterMaintenancePolicy {
    data class Material(val name: String, val normalRange: IntRange, val suggested: Int)
    // Anycubic's filament loading guide and PLA+ product guide; normal filament temperatures,
    // not a high-temperature deep-cleaning procedure. The user's spool/model must permit the value.
    val materials = listOf(
        Material("PLA", 190..230, 200),
        Material("PLA+", 190..230, 210),
        Material("PETG", 230..250, 240),
        Material("TPU", 210..230, 220),
        Material("ABS", 220..240, 230)
    )

    fun applicable(modelId: String?): Boolean = SmartPreheatPolicy.modelName(modelId) != null

    data class CoolingTarget(val device: String, val entities: Map<String, String>)
    private val coolingRoles = listOf("status", "printing", "nozzle", "bed", "nozzle_target", "bed_target")
    fun coolingTarget(modelId: String?, profile: JSONObject?): CoolingTarget? {
        if (!applicable(modelId) || profile == null) return null
        val device = profile.optString("ha_device_id").takeIf { it.isNotBlank() } ?: return null
        val mapped = coolingRoles.associateWith { ProfileCapabilities.mappedEntity(profile, it) ?: return null }
        if (mapped.values.toSet().size != mapped.size) return null
        return CoolingTarget(device, mapped)
    }

    fun verifiedCooling(modelId: String?, target: CoolingTarget, registry: HomeAssistantRegistry.Snapshot): Boolean =
        target.entities.keys == coolingRoles.toSet() &&
            SmartPreheatPolicy.verifiedRoles(modelId, target.device, registry, target.entities)

    /** This uses the measured temperature, not the setpoint; reject missing, implausible or non-Celsius values. */
    fun temperature(role: String, state: JSONObject): Double? {
        val ceiling = when (role) {
            "nozzle", "nozzle_target" -> 300.0
            "bed", "bed_target" -> 120.0
            else -> return null
        }
        val unit = state.optJSONObject("attributes")?.optString("unit_of_measurement")
        if (unit !in setOf("°C", "℃")) return null
        val value = state.optString("state").toDoubleOrNull() ?: return null
        return value.takeIf { it.isFinite() && it in 0.0..ceiling }
    }

    fun verifiedNozzleSensor(modelId: String?, target: SmartPreheatPolicy.Target, entity: String,
                            registry: HomeAssistantRegistry.Snapshot): Boolean =
        SmartPreheatPolicy.verifiedRoles(modelId, target.device, registry, mapOf("nozzle" to entity,
           "status" to target.status, "printing" to target.printing, "nozzle_target" to target.nozzle))

    fun normalForAssistedHeating(material: Material, actual: JSONObject, selected: Int): Boolean {
        val measured = temperature("nozzle", actual) ?: return false
        return material in materials && selected in material.normalRange && measured <= selected + 10
    }

    enum class CoolingStatus { COOL, WAIT, HEATING_ENABLED, NOT_IDLE, UNKNOWN }
    data class CoolingResult(val status: CoolingStatus, val nozzle: Double? = null, val bed: Double? = null,
                             val nozzleTarget: Double? = null, val bedTarget: Double? = null)

    // Use a conservative temperature indication, never a certificate of physical safety.
    private const val COOL_THRESHOLD = 35.0
    fun coolingStatus(target: CoolingTarget, readState: (String) -> JSONObject, stillCurrent: () -> Boolean): CoolingResult {
        fun read(role: String): JSONObject = readState(target.entities.getValue(role))
        fun idle() = stillCurrent() && read("printing").optString("state") == "off" &&
            SmartPreheatPolicy.idle(read("status").optString("state"))
        if (!idle()) return CoolingResult(CoolingStatus.NOT_IDLE)
        val nozzle = temperature("nozzle", read("nozzle"))
        val bed = temperature("bed", read("bed"))
        val nozzleSet = temperature("nozzle_target", read("nozzle_target"))
        val bedSet = temperature("bed_target", read("bed_target"))
        if (!idle()) return CoolingResult(CoolingStatus.NOT_IDLE)
        val status = when {
            nozzle == null || bed == null || nozzleSet == null || bedSet == null -> CoolingStatus.UNKNOWN
            nozzleSet != 0.0 || bedSet != 0.0 -> CoolingStatus.HEATING_ENABLED
            nozzle > COOL_THRESHOLD || bed > COOL_THRESHOLD -> CoolingStatus.WAIT
            else -> CoolingStatus.COOL
        }
        return CoolingResult(status, nozzle, bed, nozzleSet, bedSet)
    }
}
