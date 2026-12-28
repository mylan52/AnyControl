package fr.kobrax.remote

import android.view.View
import android.widget.LinearLayout

/** Reuse the live cards; do not rebuild the activity or refresh printer connections. */
internal object DashboardLayoutViews {
    fun apply(container: LinearLayout, layout: DashboardLayout) {
        val sections = (0 until container.childCount).map { container.getChildAt(it) }
            .mapNotNull { view -> (view.tag as? String)?.let { it to view } }.toMap()
        layout.order.forEachIndexed { index, key ->
            val section = sections[key] ?: return@forEachIndexed
            val current = container.indexOfChild(section)
            if (current != index) {
                container.removeView(section)
                container.addView(section, index.coerceAtMost(container.childCount))
            }
            section.visibility = if (key in layout.hidden) View.GONE else View.VISIBLE
        }
        container.requestLayout()
    }
}
