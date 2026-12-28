package fr.kobrax.remote

import org.json.JSONObject

/** Archive is optional and separate from the temporary slicing result. */
internal object SlicerArchive {
    data class Receipt(val status: String, val path: String? = null, val detail: String? = null) {
        fun message(): String = when (status) {
            "saved" -> "Archive Home Assistant : /share/kobra_slicer/$path"
            "disabled" -> "Archivage Home Assistant : désactivé."
            "error" -> "Archivage non effectué : ${detail ?: "erreur serveur"}. Le G-code temporaire reste disponible."
            else -> "Archivage Home Assistant non confirmé : ${detail ?: "réponse incomplète"}."
        }
    }

    fun safePath(value: String): String? =
        value.takeIf { it.matches(Regex("archives/[A-Za-z0-9][A-Za-z0-9_.-]{0,180}")) &&
            it.substringAfter('/') !in setOf(".", "..") }

    fun parse(result: JSONObject, requested: Boolean): Receipt {
        val archive = result.optJSONObject("archive")
            ?: return if (requested) Receipt("unknown", detail = "le serveur n’a pas confirmé la sauvegarde") else Receipt("disabled")
        val status = archive.optString("status")
        if (!requested) return if (status == "disabled") Receipt("disabled")
            else Receipt("unknown", detail = "le serveur a signalé un archivage non demandé")
        if (status == "error") return Receipt("error", detail = archive.optString("error").take(240).ifBlank { "erreur serveur" })
        if (status != "saved") return Receipt("unknown", detail = "le serveur n’a pas confirmé la sauvegarde")
        val path = safePath(archive.optString("path")) ?: return Receipt("unknown", detail = "chemin invalide")
        val entries = archive.optJSONArray("plates") ?: return Receipt("unknown", detail = "liste des fichiers absente")
        val generated = result.optJSONArray("gcodes") ?: return Receipt("unknown", detail = "liste des plateaux absente")
        if (entries.length() !in 1..99 || entries.length() != generated.length()) return Receipt("unknown", detail = "nombre de plateaux incohérent")
        val sizes = linkedMapOf<Int, Long>()
        for (i in 0 until generated.length()) {
            val item = generated.optJSONObject(i) ?: return Receipt("unknown")
            val plate = item.optInt("plate", -1)
            val size = item.optLong("size", -1L)
            if (plate !in 1..99 || size !in 1..SliceFileStore.MAX_GCODE_BYTES || sizes.put(plate, size) != null)
                return Receipt("unknown", detail = "plateaux incohérents")
        }
        val seen = mutableSetOf<Int>()
        val filenames = mutableSetOf<String>()
        for (i in 0 until entries.length()) {
            val entry = entries.optJSONObject(i) ?: return Receipt("unknown")
            val plate = entry.optInt("plate", -1)
            val filename = entry.optString("filename")
            if (!filename.matches(Regex("[A-Za-z0-9][A-Za-z0-9_. -]{0,180}\\.gcode", RegexOption.IGNORE_CASE)) ||
                !filenames.add(filename) || !seen.add(plate) || sizes[plate] != entry.optLong("size", -1L))
                return Receipt("unknown", detail = "fichiers archivés non conformes")
        }
        return Receipt("saved", path)
    }
}
