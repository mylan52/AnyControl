package fr.kobrax.remote

import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** In-place image/subtitle update. Identical observations do not reload image resources. */
internal class PrinterComboTileViews(
    private val photo: ImageView,
    private val composition: LinearLayout,
    private val subtitle: TextView,
    private val active: Boolean,
    private val fallbackModelName: String
) {
    private var last: PrinterComboPresentation.Appearance? = null

    fun render(appearance: PrinterComboPresentation.Appearance, translate: (String) -> String,
               label: (String, Boolean) -> TextView): Boolean {
        if (appearance == last) return false
        last = appearance
        val name = appearance.modelName ?: fallbackModelName
        photo.setImageResource(appearance.printerDrawable)
        photo.contentDescription = "${translate("Illustration")} $name"
        subtitle.text = if (active) "✓ ${translate("Active")} · $name" else "$name · ${translate("Filament")} · FDM"
        composition.removeAllViews()
        composition.visibility = if (appearance.composition.isEmpty()) View.GONE else View.VISIBLE
        // Pair the actual bare printer with images of confirmed accessory types and show
        // multiplicity as a count. Never claim an unavailable exact bundle photograph.
        for (box in appearance.composition) {
            val group = LinearLayout(photo.context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(1, 0, 1, 0)
            }
            val description = (if (box.count > 1) "${box.count} × " else "") + translate(box.kind.caption)
            if (box.drawable != null) {
                group.addView(ImageView(photo.context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setImageResource(box.drawable)
                    contentDescription = description
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            } else {
                group.addView(label("ACE ?", false).apply {
                    gravity = Gravity.CENTER
                    contentDescription = description
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            }
            if (box.count > 1) group.addView(label("×${box.count}", true).apply {
                gravity = Gravity.CENTER
            })
            composition.addView(group, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        return true
    }
}
