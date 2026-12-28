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
    private val idleModels = setOf("kobra_s1", "kobra_s1_combo", "kobra_s1_ace_2_pro_combo",
        "kobra_s1_max", "kobra_s1_max_combo")

    fun supportsIdle(modelId: String?): Boolean = modelId in idleModels
    private val additionalFdm = mapOf("kobra_go" to "Kobra Go", "4max_pro_2" to "4Max Pro 2.0", "4max_metal" to "4Max Metal",
        "mega_x" to "Mega X", "mega_pro" to "Mega Pro", "mega_zero_2" to "Mega Zero 2.0", "mega_zero" to "Mega Zero",
        "mega_se" to "Mega SE", "i3_mega" to "i3 Mega", "predator" to "Predator", "kossel" to "Kossel", "kossel_plus" to "Kossel Plus", "4max" to "4Max")
    private fun modelName(modelId: String?): String? =
        additionalFdm[modelId]?.let { "Anycubic $it" } ?: SlicerMachineProfiles.modelFor(modelId)
    fun canConfirmManual(modelId: String?): Boolean = !supportsIdle(modelId) && modelName(modelId) != null
    fun canUseIdle(modelId: String?, manualConfirmed: Boolean): Boolean =
        supportsIdle(modelId) || (manualConfirmed && canConfirmManual(modelId))
    fun idle(state: String): Boolean = state.trim().lowercase(Locale.ROOT) in setOf("idle", "ready")
    fun canPrepare(machine: String?): Boolean = !machine.isNullOrBlank()

    data class Target(val device: String, val status: String, val printing: String, val nozzle: String, val bed: String)
    fun target(modelId: String?, profile: JSONObject?, manualConfirmed: Boolean = false): Target? {
        if (!canUseIdle(modelId, manualConfirmed) || profile == null) return null
        val device = profile.optString("ha_device_id").takeIf { it.isNotBlank() } ?: return null
        val status = ProfileCapabilities.mappedEntity(profile, "status") ?: return null
        val printing = ProfileCapabilities.mappedEntity(profile, "printing") ?: return null
        val nozzle = ProfileCapabilities.mappedEntity(profile, "nozzle_target") ?: return null
        val bed = ProfileCapabilities.mappedEntity(profile, "bed_target") ?: return null
        if (nozzle == bed) return null
        return Target(device, status, printing, nozzle, bed)
    }

    /** Verify exact model, integration, and ownership and role of each entity, not just its domain. */
    fun verified(modelId: String?, target: Target, registry: HomeAssistantRegistry.Snapshot, manualConfirmed: Boolean = false): Boolean {
        if (!canUseIdle(modelId, manualConfirmed)) return false
        val modelName = modelName(modelId) ?: return false
        val device = registry.devices.singleOrNull { it.id == target.device && !it.disabled } ?: return false
        if (!device.manufacturer.equals("Anycubic", true) || device.viaDeviceId.isNotBlank() ||
            !PrinterEntityDiscovery.samePrinterModel(device.model, modelName) ||
            device.identifiers.none { it.first == "anycubic" }) return false
        val own = registry.entities.filter { it.deviceId == target.device && !it.disabled && it.platform == "anycubic" }
        val roles = PrinterEntityDiscovery.match(target.device, own).entities
        return roles["status"] == target.status && roles["printing"] == target.printing && roles["nozzle_target"] == target.nozzle &&
            roles["bed_target"] == target.bed && target.nozzle != target.bed
    }

    fun validTarget(role: String, state: JSONObject, value: Int): Boolean {
        val current = state.optString("state").toDoubleOrNull() ?: return false
        val attrs = state.optJSONObject("attributes") ?: return false
        val range = PrinterMenuPolicy.numericRange(role, attrs.optString("unit_of_measurement"),
            attrs.optDouble("min", Double.NaN), attrs.optDouble("max", Double.NaN)) ?: return false
        return current.isFinite() && current in range && value.toDouble() in range
    }

    /** Validate both setpoints before sending either. Check state again immediately before each write.
     * On a failed/ambiguous write, stop, without retry or automatic rollback. */
    fun apply(preset: Preset, target: Target, readState: (String) -> JSONObject,
              stillCurrent: () -> Boolean, write: (String, Int) -> Unit): Int {
        fun requireIdle() {
            if (!stillCurrent() || readState(target.printing).optString("state") != "off" || !idle(readState(target.status).optString("state")))
                throw IOException("Imprimante non disponible ou non au repos.")
        }
        requireIdle()
        if (!validTarget("nozzle_target", readState(target.nozzle), preset.nozzle) ||
            !validTarget("bed_target", readState(target.bed), preset.bed))
            throw IOException("Consignes ou limites de température non confirmées.")
        var sent = 0
        try {
            for ((entity, value) in listOf(target.nozzle to preset.nozzle, target.bed to preset.bed)) {
                requireIdle()
                if (!stillCurrent()) throw IOException("Profil modifié.")
                write(entity, value)
                sent++
            }
        } catch (e: Exception) {
            throw IOException("Préchauffage interrompu : $sent consigne(s) confirmée(s) par Home Assistant. Vérifie les cibles sur l’imprimante ; aucune relance automatique. ${e.message ?: ""}", e)
        }
        return sent
    }
}
