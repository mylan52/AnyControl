package fr.kobrax.remote

import android.content.Context
import android.app.AlertDialog
import android.widget.CheckBox
import android.view.View
import android.widget.ArrayAdapter
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.graphics.Color
import android.graphics.Typeface
import android.util.TypedValue

/** Labels follow the actual dialog theme; stable IDs associate each field with its title. */
internal object SlicerSettingsViews {
    private fun themeColor(context: Context, attribute: Int, fallback: Int): Int {
        val value = TypedValue()
        return if (!context.theme.resolveAttribute(attribute, value, true)) fallback
        else if (value.resourceId != 0) context.getColorStateList(value.resourceId).defaultColor else value.data
    }
    fun title(panel: LinearLayout, title: String, control: View? = null, secondary: Boolean = false): TextView =
        TextView(panel.context).apply {
            text = title
            textSize = if (secondary) 13f else 15f
            setTextColor(themeColor(context, if (secondary) android.R.attr.textColorSecondary else android.R.attr.textColorPrimary, Color.WHITE))
            if (!secondary) setTypeface(null, Typeface.BOLD)
            val density = resources.displayMetrics.density
            setPadding(0, ((if (secondary) 4 else 12) * density).toInt(), 0, (5 * density).toInt())
            if (control != null) {
                if (control.id == View.NO_ID) control.id = View.generateViewId()
                labelFor = control.id
            }
            panel.addView(this)
        }
    /** Display translated choices without changing the saved/API identifiers. */
    fun choices(context: Context, values: List<String>, display: (String) -> String): ArrayAdapter<String> =
        object : ArrayAdapter<String>(context, android.R.layout.simple_spinner_item, values) {
            init { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                (super.getView(position, convertView, parent) as TextView).apply {
                    text = display(getItem(position).orEmpty())
                }
            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View =
                (super.getDropDownView(position, convertView, parent) as TextView).apply {
                    text = display(getItem(position).orEmpty())
                }
        }

    fun requireConfirmation(dialog: AlertDialog, checkbox: CheckBox) {
        val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        checkbox.isChecked = false
        button.isEnabled = false
        checkbox.setOnCheckedChangeListener { _, checked -> button.isEnabled = checked }
    }

    fun slider(panel: LinearLayout, title: String, control: SeekBar, value: (Int) -> String): TextView {
        val caption = SlicerSettingsViews.title(panel, title + " : " + value(control.progress), control)
        control.contentDescription = caption.text
        control.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                caption.text = title + " : " + value(progress)
                control.contentDescription = caption.text
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        panel.addView(control)
        return caption
    }
}
