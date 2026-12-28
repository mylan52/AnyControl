package fr.kobrax.remote

/** Only one UI selection may be staged while the old view is still visible.
 * Tickets prevent a deferred callback from committing after cancellation or recreation.
 * All changes are on the UI thread; readers can also observe the pending flag. */
internal class PrinterTileSelection {
    data class Ticket(val sequence: Long, val name: String, val previous: String)
    private var sequence = 0L
    @Volatile private var pending: Ticket? = null
    val isPending: Boolean get() = pending != null

    fun begin(name: String, activeName: String): Ticket? {
        if (pending != null || !PrinterMenuPolicy.shouldSelectTile(name, activeName)) return null
        return Ticket(++sequence, name.trim(), activeName).also { pending = it }
    }

    fun finish(ticket: Ticket): Boolean {
        if (pending != ticket) return false
        pending = null
        return true
    }

    fun cancel(): Boolean {
        if (pending == null) return false
        pending = null
        return true
    }
}
