package fr.kobrax.remote

import org.junit.Assert.*
import org.junit.Test

class PrinterTileSelectionTest {
    @Test fun activeTileNeverStagesARefresh() {
        val gate = PrinterTileSelection()
        assertNull(gate.begin("Kobra X", "kobra x"))
        assertNull(gate.begin(" ", "Kobra X"))
        assertFalse(gate.isPending)
    }

    @Test fun selectionStagesOnceAndBlocksDuplicateTapsUntilCommit() {
        val gate = PrinterTileSelection()
        val ticket = gate.begin("Kobra 4", "Kobra X")!!
        assertEquals("Kobra 4", ticket.name)
        assertEquals("Kobra X", ticket.previous)
        assertTrue(gate.isPending)
        assertNull(gate.begin("Kobra 4", "Kobra X"))
        assertNull(gate.begin("Kobra X", "Kobra X"))
        assertTrue(gate.finish(ticket))
        assertFalse(gate.isPending)
        assertFalse(gate.finish(ticket))
        assertNotNull(gate.begin("Kobra X", "Kobra 4"))
    }

    @Test fun cancelledCallbackCannotCommitOrClearNewSelection() {
        val gate = PrinterTileSelection()
        val old = gate.begin("Kobra 4", "Kobra X")!!
        assertTrue(gate.cancel())
        assertFalse(gate.cancel())
        val latest = gate.begin("Kobra 4", "Kobra X")!!
        assertFalse(gate.finish(old))
        assertTrue(gate.isPending)
        assertTrue(gate.finish(latest))
        assertFalse(gate.isPending)
    }

    @Test fun oldTelemetryCannotReenableCommandsAfterTap() {
        val gate = PrinterTileSelection()
        val refresh = LatestRefresh<String>()
        val old = refresh.begin("Kobra X")!!
        val ticket = gate.begin("Kobra 4", "Kobra X")!!
        refresh.invalidate()
        assertFalse(refresh.finish(old))
        assertTrue(gate.isPending)
        assertTrue(gate.finish(ticket))
        val current = refresh.begin("Kobra 4")!!
        assertFalse(refresh.finish(old))
        assertTrue(refresh.finish(current))
    }
}
