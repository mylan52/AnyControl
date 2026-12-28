package fr.kobrax.remote

import org.junit.Assert.*
import org.junit.Test

class DashboardLayoutTest {
    private val defaults = PrinterMenuPolicy.dashboardSections

    @Test fun sanitizesSavedPreferencesAndRetainsAllSections() {
        val layout = DashboardLayout.from(listOf("status", "junk", "status", "printers"), setOf("tools", "removed"))
        assertEquals(listOf("status", "printers", "tools", "alerts", "lan", "profile"), layout.order)
        assertEquals(setOf("tools"), layout.hidden)
    }

    @Test fun hideAndShowAreReversibleAndDoNotChangeOrder() {
        val initial = DashboardLayout.from(defaults, emptySet())
        val hidden = initial.setVisible("status", false).setVisible("lan", false)
        assertEquals(setOf("status", "lan"), hidden.hidden)
        assertEquals(defaults, hidden.order)
        assertEquals(setOf("lan"), hidden.setVisible("status", true).hidden)
        assertEquals(initial, hidden.showAll())
        assertEquals(emptySet<String>(), initial.hidden)
    }

    @Test fun adjacentDownAndUpActuallyMove() {
        val initial = DashboardLayout.from(defaults, emptySet())
        val down = initial.move("printers", 1)
        assertEquals(listOf("status", "printers", "tools", "alerts", "lan", "profile"), down.order)
        assertEquals(initial, down.move("printers", -1))
        assertEquals(initial, initial.move("printers", -1))
        assertEquals(initial, initial.move("profile", 1))
    }

    @Test fun dragMovesToTargetIndexInBothDirections() {
        val initial = DashboardLayout.from(defaults, setOf("tools"))
        val after = initial.moveTo("printers", "profile")
        assertEquals(listOf("status", "tools", "alerts", "lan", "profile", "printers"), after.order)
        assertEquals(initial, after.moveTo("printers", "status"))
        assertEquals(setOf("tools"), after.hidden)
        assertEquals(after, after.moveTo("status", "missing"))
    }

    @Test fun resetOrderKeepsVisibilityAndShowAllKeepsOrder() {
        val layout = DashboardLayout.from(listOf("profile"), setOf("printers", "status"))
        assertEquals(defaults, layout.resetOrder().order)
        assertEquals(layout.hidden, layout.resetOrder().hidden)
        assertEquals(layout.order, layout.showAll().order)
    }

    @Test fun allHiddenCanAlwaysBeRestored() {
        val hidden = DashboardLayout.from(defaults, defaults.toSet())
        assertEquals(6, hidden.hidden.size)
        assertEquals(emptySet<String>(), hidden.showAll().hidden)
    }
}
