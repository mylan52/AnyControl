package fr.kobrax.remote

import org.junit.Assert.*
import org.junit.Test

class PrinterDashboardPresentationTest {
    @Test fun idleKobraXHidesOldJobButPreservesTemperatures() {
        val raw = linkedMapOf("État" to "idle", "Progression" to "0", "Buse" to "25.0",
            "Plateau" to "21.0", "Temps restant" to "0", "Fichier" to "previous.gcode",
            "Fin estimée" to "—", "Filament consommé" to "0.4")
        val presentation = PrinterDashboardPresentation.render(raw)
        assertEquals("État : Au repos\nBuse : 25.0 °C\nPlateau : 21.0 °C", presentation.text)
        assertFalse(presentation.showProgress)
        assertEquals("previous.gcode", raw["Fichier"])
        assertEquals("idle", raw["État"])
    }

    @Test fun idleMappedPrinterHidesUnknownJobAndKeepsFanValues() {
        val raw = linkedMapOf("État" to " IDLE ", "Progression" to "unknown",
            "Buse" to "23", "Plateau" to "22", "Temps restant" to "unknown",
            "Fichier" to "unknown", "Filament consommé" to "unknown", "Ventilateur pièce" to "0")
        assertEquals("État : Au repos\nBuse : 23 °C\nPlateau : 22 °C\nVentilateur pièce : 0",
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
        assertTrue(active.text.contains("Buse : 220 °C"))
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

    @Test fun declaredTemperatureUnitsAreRespectedAndConvertedToCelsius() {
        val raw = linkedMapOf("Buse" to "212", "Plateau" to "293.15")
        val view = PrinterDashboardPresentation.render(raw, temperatureUnits = mapOf("Buse" to "°F", "Plateau" to "K"))
        assertEquals("Buse : 100.0 °C\nPlateau : 20.0 °C", view.text)
        assertEquals("212", raw["Buse"])
        assertEquals("293.15", raw["Plateau"])
        assertEquals("Buse : 25.5 °C", PrinterDashboardPresentation.render(mapOf("Buse" to "25.5"),
            temperatureUnits = mapOf("Buse" to "℃")).text)
    }

    @Test fun invalidTemperaturesHaveNoMisleadingUnit() {
        for (invalid in listOf("unknown", "unavailable", "NaN", "Infinity", "", "idle")) {
            assertEquals("Buse : —", PrinterDashboardPresentation.render(mapOf("Buse" to invalid)).text)
        }
        assertEquals("Plateau : —", PrinterDashboardPresentation.render(mapOf("Plateau" to "70"),
            temperatureUnits = mapOf("Plateau" to "%")).text)
        assertEquals("Plateau : 0 °C", PrinterDashboardPresentation.render(mapOf("Plateau" to "0")).text)
    }

    @Test fun persistentNotificationUsesTranslatedStateAndSuppressesIdleProgress() {
        for (state in listOf("idle", "IDLE", "ready", "standby")) {
            assertEquals("État : Au repos", PrinterDashboardPresentation.monitorSummary(state, 0))
            assertEquals("État : Au repos", PrinterDashboardPresentation.monitorSummary(state, null))
        }
        assertEquals("État : Impression en cours · 42 %", PrinterDashboardPresentation.monitorSummary("printing", 42))
        assertEquals("État : En pause · 18 %", PrinterDashboardPresentation.monitorSummary("paused", 18))
        assertEquals("État : Indisponible", PrinterDashboardPresentation.monitorSummary("unavailable", 0))
        assertEquals("État : Impression en cours · progression indisponible", PrinterDashboardPresentation.monitorSummary("printing", -1))
        assertEquals("Status : Idle", PrinterDashboardPresentation.monitorSummary("idle", 0, true))
    }

    @Test fun unknownAndFaultStateRemainExplicit() {
        assertEquals("Erreur", PrinterDashboardPresentation.stateLabel("error"))
        assertEquals("Non vérifié", PrinterDashboardPresentation.stateLabel("unknown"))
        assertEquals("Indisponible", PrinterDashboardPresentation.stateLabel("offline"))
        assertEquals("new_vendor_state", PrinterDashboardPresentation.stateLabel("new_vendor_state"))
    }

    @Test fun englishLocaleKeepsSingleIdleLabelAndFinishedIsNotIdle() {
        val idle = PrinterDashboardPresentation.render(linkedMapOf("État" to "idle", "Buse" to "23", "Fichier" to "old.gcode"), true)
        assertEquals("Status : Idle\nNozzle : 23 °C", idle.text)
        assertFalse(idle.showProgress)
        val finished = PrinterDashboardPresentation.render(mapOf("État" to "finished", "Progression" to "100"))
        assertTrue(finished.showProgress)
        assertTrue(finished.text.contains("Impression terminée"))
    }
}
