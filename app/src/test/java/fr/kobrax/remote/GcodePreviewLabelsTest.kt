package fr.kobrax.remote

import org.junit.Assert.*
import org.junit.Test

class GcodePreviewLabelsTest {
    @Test fun resultAndHistoryShowSlicedModel() {
        assertEquals("Visualiser le modèle tranché", GcodePreviewLabels.button(GcodePreviewLabels.Origin.SLICED, false))
        assertEquals("Modèle tranché · couche par couche", GcodePreviewLabels.title(GcodePreviewLabels.Origin.SLICED, false))
        assertEquals("View sliced model", GcodePreviewLabels.button(GcodePreviewLabels.Origin.SLICED, true))
        assertEquals("Sliced model · layer by layer", GcodePreviewLabels.title(GcodePreviewLabels.Origin.SLICED, true))
    }

    @Test fun importedGcodeRemainsClearlyIdentified() {
        for (english in listOf(false, true)) {
            assertTrue(GcodePreviewLabels.button(GcodePreviewLabels.Origin.IMPORTED, english).contains("G-code"))
            assertTrue(GcodePreviewLabels.title(GcodePreviewLabels.Origin.IMPORTED, english).contains("G-code"))
            assertNotEquals(GcodePreviewLabels.title(GcodePreviewLabels.Origin.SLICED, english), GcodePreviewLabels.title(GcodePreviewLabels.Origin.IMPORTED, english))
        }
    }
}
