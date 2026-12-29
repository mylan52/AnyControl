package fr.kobrax.remote

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView

/** No control calls: this view only presents read-only filament choices. */
internal class MaintenanceFilamentPicker(
    context: Context, panel: LinearLayout, private val modelId: String?,
    private val heating: SmartPreheatPolicy.Heating, private val tr: (String,String) -> String
) {
    private var loaded = emptyList<String>()
    private var remote = emptyList<SmartPreheatPolicy.RemotePreset>()
    private var choices = MaintenanceFilamentChoices.build(heating,loaded,remote)
    private var changing = false
    var onChanged: () -> Unit = {}
    val spinner = Spinner(context)
    val loadedNote = TextView(context).apply { text = tr("Bobines : détection…","Spools: checking…"); textSize = 12f }
    val remoteNote = TextView(context).apply { text = tr("Profils Any Slicer : vérification…","Any Slicer profiles: checking…"); textSize = 12f }
    val guidance = TextView(context).apply { textSize = 13f }
    val manual = EditText(context).apply {
        hint = tr("Température recommandée par le fabricant (°C)","Spool manufacturer’s recommended temperature (°C)")
        inputType = android.text.InputType.TYPE_CLASS_NUMBER
        visibility = View.GONE
    }
    init {
        panel.addView(loadedNote); panel.addView(remoteNote); panel.addView(spinner); panel.addView(guidance); panel.addView(manual)
        replaceChoices()
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (!changing) { changing = true; manual.text.clear(); changing = false; refresh(); onChanged() }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) { refresh(); onChanged() }
        }
        manual.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (!changing) { refresh(); onChanged() }
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        refresh()
    }
    private fun choice() = choices.getOrNull(spinner.selectedItemPosition - 1)
    fun selection(confirmed: Boolean) = MaintenanceFilamentChoices.resolve(choice(),modelId,heating,
        manual.text.toString().toIntOrNull(),confirmed)
    private fun choiceLabel(c: MaintenanceFilamentChoices.Choice): String {
        val temp = MaintenanceFilamentChoices.suggested(c,modelId,heating)
        return c.name + (if (c.loaded) tr(" · chargée"," · loaded") else "") +
            (if (c.source == MaintenanceFilamentChoices.Source.SLICER) tr(" · profil Any Slicer"," · Any Slicer profile") else "") +
            (temp?.let { " · $it °C" } ?: tr(" · consigne manuelle"," · manual setpoint"))
    }
    private fun replaceChoices() {
        val selected = choice()
        changing = true
        choices = MaintenanceFilamentChoices.build(heating,loaded,remote)
        spinner.adapter = ArrayAdapter(spinner.context,android.R.layout.simple_spinner_dropdown_item,
            listOf(tr("Filament inconnu / mélangé","Unknown / mixed filament")) + choices.map(::choiceLabel))
        // Preserve the choice by identity rather than its old row number. Never select a loaded spool automatically.
        val next = selected?.let { old -> choices.indexOfFirst { it.copy(loaded = old.loaded) == old } } ?: -1
        spinner.setSelection(next + 1)
        manual.text.clear()
        changing = false
        refresh(); onChanged()
    }
    private fun refresh() {
        val c = choice()
        val suggested = c?.let { MaintenanceFilamentChoices.suggested(it,modelId,heating) }
        manual.visibility = if (c != null && suggested == null) View.VISIBLE else View.GONE
        guidance.text = when {
            c == null -> tr("Identifie le filament avant toute chauffe.","Identify the filament before heating.")
            suggested == null -> tr("Aucune consigne vérifiée : saisis la température normale du fabricant, sans la deviner.","No verified setpoint: enter the manufacturer's normal temperature, do not guess.")
            else -> "${c.name} · " + tr("consigne proposée : ","suggested setpoint: ") + "$suggested °C" +
                (if (heating.bed) c.remote?.bedType?.let { "\n" + tr("Type de plateau : ","Bed type: ") + it }.orEmpty() else "")
        }
    }
    fun showLoaded(value: AceAccessoryDiscovery.LoadedMaterials?) {
        loaded = value?.names.orEmpty()
        loadedNote.text = tr("Bobines chargées : ","Loaded spools: ") +
            (value?.names?.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: tr("aucune matière confirmée","no confirmed material")) +
            (if ((value?.unknown ?: 0) > 0) tr(" · matière inconnue"," · unknown material") else "") +
            (if (value == null || value.unavailable) tr(" · détection partielle/indisponible"," · partial/unavailable detection") else "")
        replaceChoices()
    }
    fun showRemote(value: List<SmartPreheatPolicy.RemotePreset>?) {
        remote = value.orEmpty()
        remoteNote.text = if (value == null) tr("Profils Any Slicer indisponibles.","Any Slicer profiles unavailable.")
            else tr("${value.size} profils exacts du modèle et de la buse","${value.size} exact printer and nozzle profiles")
        replaceChoices()
    }
}
