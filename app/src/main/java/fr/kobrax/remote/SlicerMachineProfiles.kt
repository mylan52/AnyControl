package fr.kobrax.remote

import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** Explicit FDM machine selection. Never infer a different printer from a name fragment. */
internal object SlicerMachineProfiles {
    const val LEGACY_MACHINE = "Anycubic Kobra X 0.4 nozzle"
    private val models = mapOf(
        "kobra_x" to "Kobra X", "kobra_x_combo" to "Kobra X",
        "kobra_4" to "Kobra 4", "kobra_4_combo" to "Kobra 4",
        "kobra_s1" to "Kobra S1", "kobra_s1_combo" to "Kobra S1", "kobra_s1_ace_2_pro_combo" to "Kobra S1",
        "kobra_s1_max" to "Kobra S1 Max", "kobra_s1_max_combo" to "Kobra S1 Max",
        "kobra_3" to "Kobra 3", "kobra_3_combo" to "Kobra 3",
        "kobra_3_v2" to "Kobra 3 V2", "kobra_3_v2_combo" to "Kobra 3 V2",
        "kobra_3_max" to "Kobra 3 Max", "kobra_3_max_combo" to "Kobra 3 Max",
        "kobra_3_max_v2" to "Kobra 3 Max V2", "kobra_3_max_v2_combo" to "Kobra 3 Max V2",
        "kobra_2" to "Kobra 2", "kobra_2_neo" to "Kobra 2 Neo", "kobra_2_pro" to "Kobra 2 Pro",
        "kobra_2_plus" to "Kobra 2 Plus", "kobra_2_max" to "Kobra 2 Max",
        "kobra_original" to "Kobra", "kobra_neo" to "Kobra Neo",
        "kobra_plus" to "Kobra Plus", "kobra_max" to "Kobra Max", "vyper" to "Vyper",
        "4max_pro" to "4Max Pro", "4max_pro_2" to "4Max Pro 2", "chiron" to "Chiron", "i3_mega_s" to "i3 Mega S"
    )

    val nozzleDiameters = listOf("0.2", "0.25", "0.4", "0.6", "0.8")
    fun modelFor(modelId: String?): String? = models[modelId]?.let { "Anycubic $it" }
    fun machineFor(modelId: String?, nozzle: String = "0.4"): String? =
        modelFor(modelId)?.takeIf { nozzle in nozzleDiameters }?.let { "$it $nozzle nozzle" }

    data class Identity(val model: String, val nozzle: String) {
        val machine: String get() = "$model $nozzle nozzle"
    }
    fun identity(machine: String): Identity? {
        val nozzle = nozzleDiameters.singleOrNull { machine.endsWith(" $it nozzle") } ?: return null
        val model = machine.removeSuffix(" $nozzle nozzle")
        return Identity(model, nozzle).takeIf { models.values.any { name -> "Anycubic $name" == model } }
    }

    /** Server inventory is authoritative and only exact model/nozzle pairs with non-empty presets are selectable. */
    data class Available(val identity: Identity, val qualities: Int, val filaments: Int)
    fun parseAvailable(expectedModel: String, data: JSONObject): List<Available> {
        if (!data.optBoolean("machine_selection", false)) throw IOException("Le module ne confirme pas la sélection des machines.")
        val entries = data.optJSONArray("machines") ?: throw IOException("Inventaire des machines absent.")
        if (entries.length() > 1024) throw IOException("Inventaire des machines invalide.")
        val result = mutableListOf<Available>()
        for (i in 0 until entries.length()) {
            val item = entries.optJSONObject(i) ?: continue
            if (item.optString("model") != expectedModel) continue
            val exact = identity(item.optString("machine")) ?: throw IOException("Profil machine non reconnu.")
            val qualities = item.optInt("process_count", 0)
            val filaments = item.optInt("filament_count", 0)
            if (exact.model != expectedModel || item.optString("nozzle") != exact.nozzle || qualities !in 1..512 || filaments !in 1..512)
                throw IOException("Buse ou profils machine incohérents.")
            result.add(Available(exact, qualities, filaments))
        }
        if (result.map { it.identity.machine }.distinct().size != result.size) throw IOException("Inventaire des buses ambigu.")
        return result.sortedBy { it.identity.nozzle.toDouble() }
    }

    fun nozzleKey(modelId: String, profileName: String): String =
        ProfileCapabilities.preferenceKey("slicer_installed_nozzle", "$modelId|$profileName", false)

    /** For all diameters, never offer a manual layer height beyond the actual preset's limits. */
    fun layerChoices(min: Double, max: Double): List<String> =
        listOf("0.05", "0.06", "0.08", "0.10", "0.12", "0.14", "0.16", "0.18", "0.20",
            "0.24", "0.28", "0.30", "0.32", "0.36", "0.40", "0.44", "0.48", "0.52", "0.56", "0.60", "0.64")
            .filter { it.toDouble() + 1e-8 >= min && it.toDouble() <= max + 1e-8 }

    fun profilesPath(machine: String): String =
        "/api/profiles?machine=" + URLEncoder.encode(machine, StandardCharsets.UTF_8.name())

    /** Preserve old KX preferences; other machine families never read the KX defaults. */
    fun preferenceKey(key: String, machine: String): String =
        if (machine == LEGACY_MACHINE) key else ProfileCapabilities.preferenceKey(key, machine, false)

    data class Remote(
        val machine: String, val modelSelection: Boolean, val processes: List<String>,
        val filaments: List<String>, val defaultProcess: String, val defaultFilament: String,
        val layerHeightMin: Double, val layerHeightMax: Double, val bedTemperatureMax: Int, val archiveSupported: Boolean
    ) {
        val identity: Identity get() = SlicerMachineProfiles.identity(machine) ?: error("Unknown machine")
        val nozzle: String get() = identity.nozzle
        val model: String get() = identity.model
        fun process(saved: String?): String = saved?.takeIf { it in processes } ?: defaultProcess
        fun filament(saved: String?): String = saved?.takeIf { it in filaments } ?: defaultFilament

        fun requireResult(result: JSONObject, selectedProcess: String? = null, selectedFilament: String? = null) {
            // A legacy server proves it is KX-only in the initial response. A
            // model-selecting server must echo the actual model in every result.
            val actual = result.optString("machine", "")
            if (actual != machine && !(actual.isBlank() && !modelSelection && machine == LEGACY_MACHINE))
                throw IOException("Le G-code ne confirme pas le profil machine demandé : $machine.")
            if (modelSelection && (result.optString("machine_model") != model ||
                        result.optString("nozzle") != nozzle))
                throw IOException("Le G-code ne confirme pas le modèle et la buse de $nozzle mm.")
            if ((selectedProcess != null && result.optString("process") != selectedProcess) ||
                (selectedFilament != null && result.optString("filament") != selectedFilament))
                throw IOException("Le G-code ne confirme pas les profils de qualité et de filament choisis.")
        }
    }

    fun parse(machine: String, data: JSONObject): Remote {
        val exact = identity(machine) ?: throw IOException("Profil machine local inconnu.")
        val reported = data.optString("machine")
        if (reported != machine) throw IOException("Profil machine attendu : $machine. Serveur : ${reported.ifBlank { "non confirmé" }}. Mets à jour le module slicer.")
        val modelSelection = data.optBoolean("machine_selection", false)
        if (!modelSelection && machine != LEGACY_MACHINE)
            throw IOException("Le module slicer doit être mis à jour pour ce modèle.")
        if (modelSelection && (data.optString("machine_model") != exact.model ||
                data.optString("nozzle") != exact.nozzle))
            throw IOException("Le serveur ne confirme pas la buse de ${exact.nozzle} mm.")
        val status = data.optJSONObject("status")
            ?: throw IOException("État du moteur de tranchage absent.")
        if (!status.optBoolean("machine") || !status.optBoolean("engine"))
            throw IOException("Moteur ou profil machine indisponible sur le module slicer.")
        fun names(key: String): List<String> {
            val array = data.optJSONArray(key) ?: throw IOException("Profils $key absents.")
            if (array.length() !in 1..512) throw IOException("Nombre de profils $key invalide.")
            val list = (0 until array.length()).map {
                (array.opt(it) as? String)?.takeIf { s -> s.isNotBlank() && s.length <= 180 }
                    ?: throw IOException("Profil $key invalide.")
            }
            if (list.distinct().size != list.size) throw IOException("Profils $key ambigus.")
            return list
        }
        val processes = names("processes")
        val filaments = names("filaments")
        val defaultProcess = data.optString("default_process").takeIf { it in processes }
            ?: processes.firstOrNull { it == "0.20mm Standard" } ?: processes.first()
        val defaultFilament = data.optString("default_filament").takeIf { it in filaments }
            ?: filaments.firstOrNull { it == "Anycubic PLA" }
            ?: filaments.firstOrNull { it == "Generic PLA" } ?: filaments.first()
        val cap = exact.nozzle.toDouble() * 0.8
        // Previous modules only expose 0.4 mm. Keep their conservative defaults.
        val min = data.optDouble("layer_height_min", if (exact.nozzle == "0.4") 0.05 else Double.NaN)
        val max = data.optDouble("layer_height_max", if (exact.nozzle == "0.4") cap else Double.NaN)
        if (!min.isFinite() || !max.isFinite() || min <= 0 || min > max || max > cap + 1e-8)
            throw IOException("Limites de hauteur de couche non confirmées.")
        val hardBedCap = if (exact.model in setOf("Anycubic Kobra X", "Anycubic Kobra 4")) 100 else 120
        val bedMax = data.optInt("bed_temperature_max", hardBedCap)
        if (bedMax !in 0..hardBedCap) throw IOException("Limite de température plateau non confirmée.")
        return Remote(machine, modelSelection, processes, filaments, defaultProcess, defaultFilament, min, max, bedMax,
            data.optBoolean("gcode_archive", false) || data.optJSONObject("capabilities")?.optBoolean("gcode_archive", false) == true)
    }
}
