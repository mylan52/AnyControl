package fr.kobrax.remote

/** Shared layout model for settings and drag-to-reorder. Never touches printer state. */
@ConsistentCopyVisibility
internal data class DashboardLayout private constructor(val order: List<String>, val hidden: Set<String>) {
    companion object {
        fun from(order: List<String>, hidden: Set<String>): DashboardLayout =
            DashboardLayout(PrinterMenuPolicy.dashboardOrder(order), hidden.intersect(PrinterMenuPolicy.dashboardSections.toSet()))
    }

    fun setVisible(key: String, visible: Boolean): DashboardLayout {
        if (key !in order) return this
        return copy(hidden = if (visible) hidden - key else hidden + key)
    }

    fun move(key: String, offset: Int): DashboardLayout {
        val from = order.indexOf(key)
        if (from < 0 || offset !in -1..1 || offset == 0) return this
        val target = order.getOrNull(from + offset) ?: return this
        return moveTo(key, target)
    }

    /** Moving down inserts at the target's original index (after that target). */
    fun moveTo(key: String, target: String): DashboardLayout {
        val from = order.indexOf(key)
        val to = order.indexOf(target)
        if (from < 0 || to < 0 || from == to) return this
        val updated = order.toMutableList()
        updated.removeAt(from)
        updated.add(to, key)
        return copy(order = updated.toList())
    }

    fun showAll(): DashboardLayout = copy(hidden = emptySet())
    fun resetOrder(): DashboardLayout = copy(order = PrinterMenuPolicy.dashboardSections.toList())
}
