package fr.kobrax.remote

import android.app.Activity
import android.view.ContextThemeWrapper
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Spinner
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class SlicerSettingsViewsTest {
    @Test fun fieldsHaveVisibleAssociatedTitlesInBothThemes() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        for (theme in listOf(android.R.style.Theme_Material_Dialog_Alert, android.R.style.Theme_Material_Light_Dialog_Alert)) {
            val context = ContextThemeWrapper(activity, theme)
            val panel = LinearLayout(context)
            val spinner = Spinner(context)
            val title = SlicerSettingsViews.title(panel, "Profil de filament", spinner)
            assertEquals("Profil de filament", title.text.toString())
            assertEquals(spinner.id, title.labelFor)
            val slider = SeekBar(context).apply { max = 100; progress = 15 }
            val caption = SlicerSettingsViews.slider(panel, "Remplissage", slider) { "$it %" }
            assertEquals("Remplissage : 15 %", caption.text.toString())
            slider.progress = 38
            assertEquals("Remplissage : 38 %", caption.text.toString())
            assertEquals(caption.text, slider.contentDescription)
            assertEquals(slider.id, caption.labelFor)
            assertTrue(android.graphics.Color.alpha(title.currentTextColor) > 100)
            val luminance = android.graphics.Color.luminance(title.currentTextColor)
            if (theme == android.R.style.Theme_Material_Dialog_Alert) assertTrue(luminance > 0.5f)
            else assertTrue(luminance < 0.5f)
        }
    }

    @Test fun manualHeatingRequiresExplicitCheckboxEachTime() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        var called = false
        val checkbox = android.widget.CheckBox(activity)
        val dialog = android.app.AlertDialog.Builder(activity).setView(checkbox)
            .setPositiveButton("Préchauffer") { _, _ -> called = true }.create()
        dialog.show()
        SlicerSettingsViews.requireConfirmation(dialog, checkbox)
        val button = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
        assertFalse(button.isEnabled)
        assertFalse(called)
        checkbox.isChecked = true
        assertTrue(button.isEnabled)
        checkbox.isChecked = false
        assertFalse(button.isEnabled)
        SlicerSettingsViews.requireConfirmation(dialog, checkbox)
        assertFalse(button.isEnabled)
    }

    @Test fun translatedChoicePreservesRawIdentifier() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val panel = LinearLayout(activity)
        val adapter = SlicerSettingsViews.choices(activity, listOf("gyroid")) { "Gyroïde" }
        assertEquals("gyroid", adapter.getItem(0))
        assertEquals("Gyroïde", (adapter.getView(0, null, panel) as android.widget.TextView).text.toString())
        assertEquals("Gyroïde", (adapter.getDropDownView(0, null, panel) as android.widget.TextView).text.toString())
    }
}
