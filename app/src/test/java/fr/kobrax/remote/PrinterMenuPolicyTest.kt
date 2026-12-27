package fr.kobrax.remote

import org.junit.Assert.*
import org.junit.Test
import fr.kobrax.remote.PrinterMenuPolicy as Policy

class PrinterMenuPolicyTest {
    @Test fun tileTapSelectsOtherPrinterButNeverReselectsActive() {
        assertTrue(Policy.shouldSelectTile("Kobra 4", "Kobra X"))
        assertTrue(Policy.shouldSelectTile("Kobra X", ""))
        assertFalse(Policy.shouldSelectTile("Kobra X", "kobra x"))
        assertFalse(Policy.shouldSelectTile(" Kobra X ", "Kobra X"))
        assertFalse(Policy.shouldSelectTile("", "Kobra X"))
    }

    @Test fun gearMenuContainsExactlyThreeManagementActions() {
        assertEquals(listOf(Policy.TileSettingsAction.EDIT, Policy.TileSettingsAction.DETECT,
            Policy.TileSettingsAction.REMOVE), Policy.tileSettingsActions)
        assertEquals(listOf("Modifier le modèle / la photo", "Détecter automatiquement les entités",
            "Supprimer de la configuration"), Policy.tileSettingsActions.map { it.caption })
    }

    @Test fun fivePagesStableAndInOriginalOrder() {
        assertEquals(listOf("Accueil", "Impression", "Caméra", "Slicer", "Réglages"), Policy.pages)
    }

    @Test fun customDashboardOrderSurvivesLegacyAndMappedProfiles() {
        val saved = listOf("status", "printers", "profile", "tools", "alerts", "lan")
        assertEquals(saved, Policy.dashboardOrder(saved))
        assertEquals(
            listOf("profile", "status", "printers", "tools", "alerts", "lan"),
            Policy.dashboardOrder(listOf("profile", "status", "unknown", "status"))
        )
    }

    @Test fun mappedCommandNeverFallsBackToLegacy() {
        for (verified in listOf(false, true)) for (mapped in listOf(false, true)) {
            assertEquals(Policy.Route.LEGACY, Policy.route(true, verified, mapped))
            assertEquals(if (verified && mapped) Policy.Route.MAPPED else Policy.Route.UNAVAILABLE,
                Policy.route(false, verified, mapped))
        }
    }

    @Test fun gcodeUploadRequiresKnownUnsharedLegacyTarget() {
        assertTrue(Policy.canUploadGcode(true, false))
        assertFalse(Policy.canUploadGcode(true, true))
        assertFalse(Policy.canUploadGcode(false, false))
        assertFalse(Policy.canUploadGcode(false, true))
    }

    @Test fun fanRangeRequiresPercentageAndValidLimits() {
        assertEquals(0.0..70.0, Policy.numericRange("part_fan", "%", 0.0, 70.0))
        assertNull(Policy.numericRange("part_fan", "%", 0.0, 255.0))
        assertNull(Policy.numericRange("aux_fan", "rpm", 0.0, 100.0))
        assertNull(Policy.numericRange("aux_fan", "%", 50.0, 10.0))
        assertNull(Policy.numericRange("aux_fan", "%", Double.NaN, 100.0))
    }

    @Test fun temperatureBoundsAreCappedAndNeverExtended() {
        assertEquals(0.0..300.0, Policy.numericRange("nozzle_target", "°C", 0.0, 350.0))
        assertEquals(30.0..90.0, Policy.numericRange("bed_target", "℃", 30.0, 90.0))
        assertNull(Policy.numericRange("bed_target", "°F", 0.0, 250.0))
        assertNull(Policy.numericRange("bed_target", "°C", 140.0, 150.0))
        assertNull(Policy.numericRange("nozzle_target", "°C", -1.0, 200.0))
        assertNull(Policy.numericRange("unknown", "°C", 0.0, 100.0))
        val r = Policy.numericRange("bed_target", "°C", 0.0, 90.0)!!
        assertFalse(r.contains(Double.NaN))
        assertFalse(r.contains(Double.POSITIVE_INFINITY))
        assertFalse(r.contains(91.0))
    }
}
