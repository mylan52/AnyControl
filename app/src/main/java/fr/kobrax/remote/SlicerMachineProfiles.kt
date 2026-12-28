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
        "kobra_plus" to "Kobra Plus", "kobra_max" to "Kobra Max", "vyper" to "Vyper"
    )

    fun machineFor(modelId: String?): String? = models[modelId]?.let { "Anycubic $it 0.4 nozzle" }

    fun profilesPath(machine: String): String =
        "/api/profiles?machine=" + URLEncoder.encode(machine, StandardCharsets.UTF_8.name())

    /** Preserve old KX preferences; other machine families never read the KX defaults. */
    fun preferenceKey(key: String, machine: String): String =
        if (machine == LEGACY_MACHINE) key else ProfileCapabilities.preferenceKey(key, machine, false)

    data class Remote(
        val machine: String, val modelSelection: Boolean, val processes: List<String>,
        val filaments: List<String>, val defaultProcess: String, val defaultFilament: String
    ) {
        fun process(saved: String?): String = saved?.takeIf { it in processes } ?: defaultProcess
        fun filament(saved: String?): String = saved?.takeIf { it in filaments } ?: defaultFilament

        fun requireResult(result: JSONObject, selectedProcess: String? = null, selectedFilament: String? = null) {
            // A legacy server proves it is KX-only in the initial response. A
            // model-selecting server must echo the actual model in every result.
            val actual = result.optString("machine", "")
            if (actual != machine && !(actual.isBlank() && !modelSelection && machine == LEGACY_MACHINE))
                throw IOException("Le G-code ne confirme pas le profil machine demandé : $machine.")
            if (modelSelection && (result.optString("machine_model") != machine.removeSuffix(" 0.4 nozzle") ||
                        result.optString("nozzle") != "0.4"))
                throw IOException("Le G-code ne confirme pas le modèle et la buse de 0,4 mm.")
            if ((selectedProcess != null && result.optString("process") != selectedProcess) ||
                (selectedFilament != null && result.optString("filament") != selectedFilament))
                throw IOException("Le G-code ne confirme pas les profils de qualité et de filament choisis.")
        }
    }

    fun parse(machine: String, data: JSONObject): Remote {
        val reported = data.optString("machine")
        if (reported != machine) throw IOException("Profil machine attendu : $machine. Serveur : ${reported.ifBlank { "non confirmé" }}. Mets à jour le module slicer.")
        val modelSelection = data.optBoolean("machine_selection", false)
        if (!modelSelection && machine != LEGACY_MACHINE)
            throw IOException("Le module slicer doit être mis à jour pour ce modèle.")
        if (modelSelection && (data.optString("machine_model") != machine.removeSuffix(" 0.4 nozzle") ||
                data.optString("nozzle") != "0.4"))
            throw IOException("Le serveur ne confirme pas la buse de 0,4 mm.")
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
        return Remote(machine, modelSelection, processes, filaments, defaultProcess, defaultFilament)
    }
}
