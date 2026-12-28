package fr.kobrax.remote

import org.json.JSONObject
import java.io.IOException

/** Factory resin reference values only. Photon Workshop remains the required slicer. */
internal object ResinReferenceProfiles {
    const val SOURCE = "https://wiki.anycubic.com/en/filament-and-resin/resin-settings"
    data class Preset(val resin: String, val mode: String, val parameters: Map<String, String>, val source: String) {
        val label: String get() = "$resin · $mode"
    }

    fun read(modelId: String, data: JSONObject): List<Preset> {
        if (data.optInt("schema") != 1 || !data.optBoolean("reference_only") || data.optString("source") != SOURCE)
            throw IOException("Références résine invalides.")
        if (!modelId.matches(Regex("photon_[a-z0-9_]+"))) return emptyList()
        val entries = data.optJSONObject("profiles")?.optJSONArray(modelId) ?: return emptyList()
        if (entries.length() !in 1..128) throw IOException("Trop de références résine.")
        val result = (0 until entries.length()).map { i ->
            val item = entries.optJSONObject(i) ?: throw IOException("Référence résine invalide.")
            val name = item.optString("resin").takeIf { it.isNotBlank() && it.length <= 120 } ?: throw IOException("Matière absente.")
            val mode = item.optString("mode").takeIf { it.isNotBlank() && it.length <= 100 } ?: throw IOException("Mode absent.")
            val link = item.optString("source").takeIf { it.startsWith("$SOURCE#") && it.length < 300 } ?: throw IOException("Source non confirmée.")
            val params = item.optJSONObject("parameters") ?: throw IOException("Réglages absents.")
            if (params.length() !in 1..30) throw IOException("Réglages invalides.")
            val values = params.keys().asSequence().associateWith { key ->
                (params.opt(key) as? String)?.takeIf { it.length <= 120 && key.length <= 100 } ?: throw IOException("Réglage invalide.")
            }
            Preset(name, mode, values, link)
        }
        if (result.map { it.label }.distinct().size != result.size) throw IOException("Références résine ambiguës.")
        return result.sortedWith(compareBy({ it.resin.lowercase() }, { it.mode }))
    }

    private val labelOrder = listOf("Layer Thickness", "Layer height (published, ambiguous unit)", "Exposure Time", "Light-Off Time",
        "Bottom Exposure Time", "Bottom Layer", "Z Lift Distance", "Z Lift Speed", "Z Retract Speed", "Anti-Aliasing Level",
        "Release film", "Target temperature", "Bottom light-off delay", "Wait before/after lift", "Density")
    private val captions = mapOf("Layer Thickness" to "Épaisseur de couche (mm, valeur fabricant)",
        "Layer height (published, ambiguous unit)" to "Hauteur de couche publiée (unité incohérente, à vérifier dans Workshop)",
        "Exposure Time" to "Temps d’exposition", "Light-Off Time" to "Temps d’extinction",
        "Bottom Exposure Time" to "Exposition des couches de base", "Bottom Layer" to "Couches de base",
        "Z Lift Distance" to "Distance de levage Z", "Z Lift Speed" to "Vitesse de levage Z",
        "Z Retract Speed" to "Vitesse de retour Z", "Anti-Aliasing Level" to "Niveau d’anticrénelage",
        "Release film" to "Film de décollement", "Target temperature" to "Température cible",
        "Bottom light-off delay" to "Délai d’extinction de base", "Wait before/after lift" to "Attente avant/après levage",
        "Density" to "Densité")
    fun details(preset: Preset): String =
        (labelOrder.filter { it in preset.parameters } + preset.parameters.keys.filterNot { it in labelOrder }.sorted())
            .joinToString("\n") { key -> "${captions[key] ?: key} : ${preset.parameters.getValue(key)}" }
}
