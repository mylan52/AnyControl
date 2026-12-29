package fr.kobrax.remote

import org.json.JSONObject
import java.io.IOException

internal object SlicerEnhancements {
    const val CANCEL = "slice_cancellation"
    fun healthSummary(health: JSONObject, english: Boolean): String {
        val version = health.optString("addon_version").takeIf { it.matches(Regex("[A-Za-z0-9._-]{1,32}")) } ?: "?"
        val caps = health.optJSONObject("capabilities")
        val missing = listOf(SliceProjectOptions.SEQUENCE_CAPABILITY, SliceProjectOptions.COLOR_CAPABILITY, CANCEL, "source_filament_profiles", "plate_metrics", "filament_preheat_profiles")
            .filter { caps?.opt(it) != true }
        return "Any Slicer $version · " + if (missing.isEmpty()) {
            if (english) "Required capabilities verified" else "Capacités requises vérifiées"
        } else {
            (if (english) "Update recommended; missing capabilities: " else "Mise à jour recommandée ; capacités absentes : ") + missing.joinToString()
        }
    }
    data class Order(val plate: Int, val sequence: String?)
    fun orders(json: JSONObject): List<Order> {
        val array = json.optJSONArray("plates") ?: throw IOException("Ordre des plateaux non vérifié.")
        if (array.length() > 99) throw IOException("Plateaux incohérents.")
        val found = (0 until array.length()).map { i ->
            val row = array.optJSONObject(i) ?: throw IOException("Plateau invalide.")
            val number = row.optInt("plate", -1)
            val sequence = row.optString("sequence").takeIf { it == "by layer" || it == "by object" }
            if (number !in 1..99) throw IOException("Plateau invalide.")
            Order(number, sequence)
        }
        if (found.map { it.plate }.distinct().size != found.size) throw IOException("Plateaux dupliqués.")
        return found
    }
    fun orderSummary(orders: List<Order>, english: Boolean): String =
        orders.joinToString("\n") { p ->
            (if (english) "Plate " else "Plateau ") + p.plate + " · " + when (p.sequence) {
                "by layer" -> if (english) "by layer" else "par couche"
                "by object" -> if (english) "by object ⚠ collision risk" else "par objet ⚠ risque de collision"
                else -> if (english) "unknown" else "inconnu"
            }
        }
    fun safeProfile(value: Any?): String? = (value as? String)?.trim()?.takeIf {
        it.isNotBlank() && it.length <= 180 && it.none { c -> c.isISOControl() }
    }
    data class PlateMetric(val plate: Int, val seconds: Double?, val grams: Double?, val size: Long)
    fun plates(result: JSONObject): List<PlateMetric> {
        val array = result.optJSONArray("gcodes") ?: throw IOException("Liste exacte des plateaux absente.")
        if (array.length() !in 1..99) throw IOException("Liste des plateaux invalide.")
        fun value(row: JSONObject, key: String) = (row.opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0.0 }
        val entries = (0 until array.length()).map { i ->
            val row = array.optJSONObject(i) ?: throw IOException("Plateau invalide.")
            val plate = row.optInt("plate",-1); val size = row.optLong("size",-1)
            if (plate !in 1..99 || size !in 1..SliceFileStore.MAX_GCODE_BYTES) throw IOException("G-code du plateau invalide.")
            PlateMetric(plate,value(row,"print_time_seconds"),value(row,"filament_used_grams"),size)
        }
        if (entries.map { it.plate }.distinct().size != entries.size) throw IOException("Plateaux ambigus.")
        return entries.sortedBy { it.plate }
    }
    fun cancellationReceipt(result: JSONObject, job: String): String {
        if (result.optString("id") != job) throw IOException("Identifiant d'annulation non confirmé.")
        return result.optString("status").takeIf { it == "cancel_requested" || it == "cancelled" }
            ?: throw IOException("Annulation non confirmée.")
    }
}
