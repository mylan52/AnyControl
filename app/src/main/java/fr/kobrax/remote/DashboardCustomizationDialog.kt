package fr.kobrax.remote

import android.app.Activity
import android.app.AlertDialog
import android.content.DialogInterface
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** A single scrollable custom content view: no setMessage/setMultiChoiceItems conflict. */
internal object DashboardCustomizationDialog {
    fun show(activity: Activity, initial: DashboardLayout, english: Boolean, darkTheme: Boolean,
             onSave: (DashboardLayout) -> Unit): AlertDialog {
        fun wording(fr: String, en: String) = if (english) en else fr
        val names = linkedMapOf(
            "printers" to wording("Mes imprimantes et bibliothèque", "My printers and library"),
            "status" to wording("État et progression", "Status and progress"),
            "tools" to wording("Outils de l’imprimante", "Printer tools"),
            "alerts" to wording("Surveillance et alertes", "Monitoring and alerts"),
            "lan" to wording("Statut LAN", "LAN status"),
            "profile" to wording("Profil de l’imprimante", "Printer profile")
        )
        val builder = AlertDialog.Builder(activity, if (darkTheme) android.R.style.Theme_Material_Dialog_Alert else android.R.style.Theme_Material_Light_Dialog_Alert)
        val context = builder.context
        fun dp(value: Int) = (value * context.resources.displayMetrics.density + 0.5f).toInt()
        var draft = initial
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(12))
            tag = "dashboard-customize-content"
        }
        val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        content.addView(TextView(context).apply {
            text = wording("Coche les sections à afficher. Déplace-les avec les flèches, puis enregistre.",
                "Choose the sections to display. Move them with the arrows, then save.")
            textSize = 14f
            setPadding(0, 0, 0, dp(12))
        })
        content.addView(rows)
        fun render() {
            rows.removeAllViews()
            for ((index, key) in draft.order.withIndex()) {
                val name = names.getValue(key)
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(52)
                }
                row.addView(CheckBox(context).apply {
                    tag = "dashboard-visible-$key"
                    text = name
                    textSize = 15f
                    isChecked = key !in draft.hidden
                    setOnCheckedChangeListener { _, visible -> draft = draft.setVisible(key, visible) }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                fun moveButton(offset: Int, symbol: String, enabled: Boolean) = Button(context).apply {
                    tag = if (offset < 0) "dashboard-up-$key" else "dashboard-down-$key"
                    text = symbol
                    textSize = 20f
                    minWidth = 0
                    minimumWidth = 0
                    setPadding(0, 0, 0, 0)
                    contentDescription = if (offset < 0) wording("Monter $name", "Move $name up")
                        else wording("Descendre $name", "Move $name down")
                    isEnabled = enabled
                    setOnClickListener {
                        draft = draft.move(key, offset)
                        render()
                    }
                }
                row.addView(moveButton(-1, "↑", index > 0), LinearLayout.LayoutParams(dp(48), dp(48)))
                row.addView(moveButton(1, "↓", index < draft.order.lastIndex), LinearLayout.LayoutParams(dp(48), dp(48)))
                rows.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }
        content.addView(Button(context).apply {
            text = wording("Ordre par défaut", "Default order")
            isAllCaps = false
            tag = "dashboard-reset-order"
            setOnClickListener { draft = draft.resetOrder(); render() }
        })
        render()
        val scroll = ScrollView(context).apply {
            isFillViewport = false
            addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val dialog = builder
            .setTitle(wording("Personnaliser le tableau de bord", "Customize dashboard"))
            .setView(scroll)
            .setNeutralButton(wording("Tout afficher", "Show all"), null)
            .setNegativeButton(wording("Annuler", "Cancel"), null)
            .setPositiveButton(wording("Enregistrer", "Save")) { _, _ -> onSave(draft) }
            .create()
        dialog.show()
        // The button exists immediately after show(); don't depend on a queued
        // OnShow listener before it becomes usable.
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener { draft = draft.showAll(); render() }
        return dialog
    }
}
