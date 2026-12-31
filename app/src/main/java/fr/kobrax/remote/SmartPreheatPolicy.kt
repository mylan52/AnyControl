package fr.kobrax.remote

import org.json.JSONObject
import java.io.IOException
import java.util.Locale

/** The stock local integration advertises idle preheat only on S1/S1 Max.
 * A user may explicitly confirm that the normal HA controls already work at idle on
 * their own exact FDM model. This never bypasses HA's own refusal or invokes LAN directly. */
internal object SmartPreheatPolicy {
    data class Preset(val material: String, val nozzle: Int, val bed: Int)
    val presets = listOf(Preset("PLA", 200, 60), Preset("PLA+", 210, 60),
        Preset("PETG", 240, 80), Preset("ABS", 250, 100), Preset("TPU", 220, 50))
    /** An exact material label only: do not infer temperatures for blends, composites,
     * or unknown names from a prefix. */
    fun exactPreset(material: String): Preset? = presets.singleOrNull { it.material.equals(material.trim(), true) }

    /** Manual values are never inferred from material labels. This is a conservative
     * upper bound before the exact live entity and idle checks in apply(). */
    private val manualLimits = mapOf(
        "Anycubic Kobra X" to (300 to 100), "Anycubic Kobra 4" to (300 to 100),
        "Anycubic Kobra S1" to (320 to 120), "Anycubic Kobra S1 Max" to (350 to 120),
        "Anycubic Kobra 3" to (300 to 110), "Anycubic Kobra 3 V2" to (300 to 110),
        "Anycubic Kobra 3 Max V2" to (300 to 90),
        "Anycubic Kobra 2" to (260 to 110), "Anycubic Kobra 2 Neo" to (260 to 110),
        "Anycubic Kobra 2 Pro" to (260 to 110), "Anycubic Kobra 2 Plus" to (260 to 90),
        "Anycubic Kobra 2 Max" to (260 to 90), "Anycubic Kobra" to (260 to 110),
        "Anycubic Kobra Neo" to (260 to 110), "Anycubic Kobra Plus" to (260 to 90),
        "Anycubic Kobra Max" to (260 to 90), "Anycubic Vyper" to (260 to 110)
    )
    fun manualPreset(material: String, nozzle: Int?, bed: Int?, modelId: String?, heating: Heating): Preset? {
        val limits = manualLimits[modelName(modelId)] ?: return null
        if (material.isBlank()) return null
        if ((heating.nozzle && (nozzle == null || nozzle !in 1..minOf(limits.first,280))) ||
            (heating.bed && (bed == null || bed !in 1..limits.second))) return null
        return Preset(material, if (heating.nozzle) nozzle!! else 0, if (heating.bed) bed!! else 0)
    }

    data class RemotePreset(val name: String, val material: String?, val nozzle: Int?, val bed: Int?, val bedType: String?) {
        fun forHeating(modelId: String?, heating: Heating): Preset? = manualPreset(name,nozzle,bed,modelId,heating)
    }
    fun remotePresets(data: JSONObject, compatible: List<String>): List<RemotePreset> {
        val array = data.optJSONArray("filament_preheat_profiles") ?: return emptyList()
        if (array.length() != compatible.size) throw IOException("Inventaire de préchauffage incomplet.")
        fun temp(row: JSONObject, key: String, max: Int): Int? {
            val value = row.opt(key) as? Number ?: return null
            val n = value.toInt()
            return n.takeIf { value.toDouble() == n.toDouble() && n in 1..max }
        }
        return compatible.mapIndexed { i,name ->
            val row = array.optJSONObject(i) ?: throw IOException("Profil de préchauffage invalide.")
            if (row.optString("name") != name) throw IOException("Profil filament incompatible.")
            val bedType = SlicerEnhancements.safeProfile(row.opt("bed_type"))
            RemotePreset(name,SlicerEnhancements.safeProfile(row.opt("material")),
                temp(row,"nozzle_temperature",300),temp(row,"bed_temperature",120).takeIf { bedType != null },bedType)
        }
    }

    private val idleModels = setOf("kobra_s1", "kobra_s1_combo", "kobra_s1_ace_2_pro_combo",
        "kobra_s1_max", "kobra_s1_max_combo")

    fun supportsIdle(modelId: String?): Boolean = modelId in idleModels
    private val additionalFdm = mapOf("kobra_go" to "Kobra Go", "4max_pro_2" to "4Max Pro 2.0", "4max_metal" to "4Max Metal",
        "mega_x" to "Mega X", "mega_pro" to "Mega Pro", "mega_zero_2" to "Mega Zero 2.0", "mega_zero" to "Mega Zero",
        "mega_se" to "Mega SE", "i3_mega" to "i3 Mega", "predator" to "Predator", "kossel" to "Kossel", "kossel_plus" to "Kossel Plus", "4max" to "4Max")
    internal fun modelName(modelId: String?): String? =
        additionalFdm[modelId]?.let { "Anycubic $it" } ?: SlicerMachineProfiles.modelFor(modelId)
    fun canConfirmManual(modelId: String?): Boolean = !supportsIdle(modelId) && modelName(modelId) != null
    fun canUseIdle(modelId: String?, manualConfirmed: Boolean): Boolean =
        supportsIdle(modelId) || (manualConfirmed && canConfirmManual(modelId))
    fun idle(state: String): Boolean = state.trim().lowercase(Locale.ROOT) in setOf("idle", "ready")
    fun canPrepare(machine: String?): Boolean = !machine.isNullOrBlank()

    enum class Heating(val nozzle: Boolean, val bed: Boolean) {
        NOZZLE(true, false), BED(false, true), BOTH(true, true)
    }

    private fun Target.roles(heating: Heating): Map<String, String> = buildMap {
        put("status", status); put("printing", printing)
        if (heating.nozzle) put("nozzle_target", nozzle)
        if (heating.bed) put("bed_target", bed)
    }

    data class Target(val device: String, val status: String, val printing: String, val nozzle: String, val bed: String)
    fun target(modelId: String?, profile: JSONObject?, manualConfirmed: Boolean = false, heating: Heating = Heating.BOTH): Target? {
        if (!canUseIdle(modelId, manualConfirmed) || profile == null) return null
        val device = profile.optString("ha_device_id").takeIf { it.isNotBlank() } ?: return null
        val status = ProfileCapabilities.mappedEntity(profile, "status") ?: return null
        val printing = ProfileCapabilities.mappedEntity(profile, "printing") ?: return null
        val nozzle = ProfileCapabilities.mappedEntity(profile, "nozzle_target").orEmpty()
        val bed = ProfileCapabilities.mappedEntity(profile, "bed_target").orEmpty()
        if ((heating.nozzle && nozzle.isBlank()) || (heating.bed && bed.isBlank()) ||
            (nozzle.isNotBlank() && nozzle == bed)) return null
        return Target(device, status, printing, nozzle, bed)
    }

    /** Verify exact model, integration, and ownership and role of each entity, not just its domain. */
    fun verified(modelId: String?, target: Target, registry: HomeAssistantRegistry.Snapshot,
                 manualConfirmed: Boolean = false, heating: Heating = Heating.BOTH): Boolean =
        canUseIdle(modelId, manualConfirmed) && verifiedRoles(modelId, target.device, registry, target.roles(heating))

    internal fun verifiedRoles(modelId: String?, deviceId: String, registry: HomeAssistantRegistry.Snapshot,
                               expected: Map<String, String>): Boolean {
        if (expected.values.any { it.isBlank() } || expected.values.toSet().size != expected.size) return false
        val modelName = modelName(modelId) ?: return false
        val device = registry.devices.singleOrNull { it.id == deviceId && !it.disabled } ?: return false
        if (!device.manufacturer.equals("Anycubic", true) || device.viaDeviceId.isNotBlank() ||
            !PrinterEntityDiscovery.samePrinterModel(device.model, modelName) ||
            device.identifiers.none { it.first == "anycubic" }) return false
        val own = registry.entities.filter { it.deviceId == deviceId && !it.disabled && it.platform == "anycubic" }
        val roles = PrinterEntityDiscovery.match(deviceId, own).entities
        return expected.all { (role, entity) -> roles[role] == entity }
    }

    fun validTarget(role: String, state: JSONObject, value: Int): Boolean {
        val current = state.optString("state").toDoubleOrNull() ?: return false
        val attrs = state.optJSONObject("attributes") ?: return false
        val range = PrinterMenuPolicy.numericRange(role, attrs.optString("unit_of_measurement"),
            attrs.optDouble("min", Double.NaN), attrs.optDouble("max", Double.NaN)) ?: return false
        return current.isFinite() && current in range && value.toDouble() in range
    }

    /** Validate every chosen setpoint before sending any. Recheck idle and selected bounds before each write.
     * On a failed/ambiguous write, stop, without retry or automatic rollback. */
    fun apply(preset: Preset, target: Target, readState: (String) -> JSONObject,
              stillCurrent: () -> Boolean, write: (String, Int) -> Unit, heating: Heating = Heating.BOTH): Int {
        fun requireIdle() {
            if (!stillCurrent() || readState(target.printing).optString("state") != "off" || !idle(readState(target.status).optString("state")))
                throw IOException("Imprimante non disponible ou non au repos.")
        }
        requireIdle()
        val chosen = buildList {
            if (heating.nozzle) add(Triple("nozzle_target", target.nozzle, preset.nozzle))
            if (heating.bed) add(Triple("bed_target", target.bed, preset.bed))
        }
        if (chosen.any { it.second.isBlank() } || chosen.map { it.second }.toSet().size != chosen.size ||
            chosen.any { (role, entity, value) -> !validTarget(role, readState(entity), value) })
            throw IOException("Consignes ou limites de température non confirmées.")
        var sent = 0
        try {
            for ((role, entity, value) in chosen) {
                requireIdle()
                if (!validTarget(role, readState(entity), value) || !stillCurrent()) throw IOException("Profil ou limites modifiés.")
                write(entity, value)
                sent++
            }
        } catch (e: Exception) {
            throw IOException("Préchauffage interrompu : $sent consigne(s) confirmée(s) par Home Assistant. Vérifie les cibles sur l’imprimante ; aucune relance automatique. ${e.message ?: ""}", e)
        }
        return sent
    }
}
