package fr.kobrax.remote

import org.junit.Assert.*
import org.junit.Test

class PrinterDashboardPresentationTest {
    @Test fun idleKobraXHidesOldJobButPreservesTemperatures() {
        val raw = linkedMapOf("État" to "idle", "Progression" to "0", "Buse" to "25.0",
            "Plateau" to "21.0", "Temps restant" to "0", "Fichier" to "previous.gcode",
            "Fin estimée" to "—", "Filament consommé" to "0.4")
        val presentation = PrinterDashboardPresentation.render(raw)
        assertEquals("État : Au repos\nBuse : 25.0\nPlateau : 21.0", presentation.text)
        assertFalse(presentation.showProgress)
        assertEquals("previous.gcode", raw["Fichier"])
        assertEquals("idle", raw["État"])
    }

    @Test fun idleMappedPrinterHidesUnknownJobAndKeepsFanValues() {
        val raw = linkedMapOf("État" to " IDLE ", "Progression" to "unknown",
            "Buse" to "23", "Plateau" to "22", "Temps restant" to "unknown",
            "Fichier" to "unknown", "Filament consommé" to "unknown", "Ventilateur pièce" to "0")
        assertEquals("État : Au repos\nBuse : 23\nPlateau : 22\nVentilateur pièce : 0",
            PrinterDashboardPresentation.render(raw).text)
        assertFalse(PrinterDashboardPresentation.render(raw).showProgress)
    }

    @Test fun activeAndPausedJobFieldsRemainVisible() {
        val raw = linkedMapOf("État" to "printing", "Progression" to "42",
            "Buse" to "220", "Fichier" to "actual.gcode", "Temps restant" to "1800")
        val active = PrinterDashboardPresentation.render(raw)
        assertTrue(active.showProgress)
        assertTrue(active.text.contains("Impression en cours"))
        assertTrue(active.text.contains("Fichier : actual.gcode"))
        assertTrue(active.text.contains("Progression : 42"))
        raw["État"] = "paused"
        val paused = PrinterDashboardPresentation.render(raw)
        assertTrue(paused.showProgress)
        assertTrue(paused.text.contains("En pause"))
        assertTrue(paused.text.contains("actual.gcode"))
    }

    @Test fun missingNumericProgressDoesNotInventZero() {
        val raw = mapOf("État" to "printing", "Progression" to "unknown", "Temps restant" to "idle")
        val view = PrinterDashboardPresentation.render(raw)
        assertFalse(view.showProgress)
        assertTrue(view.text.contains("Progression : —"))
        assertTrue(view.text.contains("Temps restant : —"))
        assertFalse(view.text.contains("idle"))
    }

    @Test fun unknownAndFaultStateRemainExplicit() {
        assertEquals("Erreur", PrinterDashboardPresentation.stateLabel("error"))
        assertEquals("Non vérifié", PrinterDashboardPresentation.stateLabel("unknown"))
        assertEquals("Indisponible", PrinterDashboardPresentation.stateLabel("offline"))
        assertEquals("new_vendor_state", PrinterDashboardPresentation.stateLabel("new_vendor_state"))
    }

    @Test fun englishLocaleKeepsSingleIdleLabelAndFinishedIsNotIdle() {
        val idle = PrinterDashboardPresentation.render(linkedMapOf("État" to "idle", "Buse" to "23", "Fichier" to "old.gcode"), true)
        assertEquals("Status : Idle\nNozzle : 23", idle.text)
        assertFalse(idle.showProgress)
        val finished = PrinterDashboardPresentation.render(mapOf("État" to "finished", "Progression" to "100"))
        assertTrue(finished.showProgress)
        assertTrue(finished.text.contains("Impression terminée"))
    }
}
