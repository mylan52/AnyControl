package fr.kobrax.remote

/** Generated slicing results and imported G-code are intentionally labeled differently. */
object GcodePreviewLabels {
    enum class Origin { SLICED, IMPORTED }

    fun button(origin: Origin, english: Boolean): String = when (origin) {
        Origin.SLICED -> if (english) "View sliced model" else "Visualiser le modèle tranché"
        Origin.IMPORTED -> if (english) "View G-code layer by layer" else "Visualiser un G-code couche par couche"
    }

    fun title(origin: Origin, english: Boolean): String = when (origin) {
        Origin.SLICED -> if (english) "Sliced model · layer by layer" else "Modèle tranché · couche par couche"
        Origin.IMPORTED -> if (english) "G-code preview · layer by layer" else "Aperçu du G-code · couche par couche"
    }
}
