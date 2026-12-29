package fr.kobrax.remote

import android.app.Activity
import android.os.Looper
import android.widget.LinearLayout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import fr.kobrax.remote.SmartPreheatPolicy.Heating

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MaintenanceFilamentPickerTest {
    @Test fun bothRealPickersShowLoadedAndExactProfilesWithoutAutomaticChoice() {
        for (h in listOf(Heating.NOZZLE, Heating.BED)) {
            val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            val panel = LinearLayout(activity)
            activity.setContentView(panel)
            val picker = MaintenanceFilamentPicker(activity,panel,"kobra_4",h) { fr,_ -> fr }
            picker.showLoaded(AceAccessoryDiscovery.LoadedMaterials(listOf("PETG-CF","PCTG"),0,false))
            picker.showRemote(listOf(SmartPreheatPolicy.RemotePreset("Anycubic PETG-CF","PETG-CF",255,75,"PEI")))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(picker.loadedNote.text.contains("PETG-CF"))
            val rows = (0 until picker.spinner.count).map { picker.spinner.getItemAtPosition(it).toString() }
            assertTrue(rows.any { it.startsWith("PETG-CF · chargée") })
            assertTrue(rows.any { it.startsWith("PCTG · chargée") })
            val row = rows.indexOfFirst { it.startsWith("Anycubic PETG-CF · chargée") }
            assertTrue(row > 0)
            assertTrue(rows[row].contains(if (h.nozzle) "255 °C" else "75 °C"))
            assertEquals(0,picker.spinner.selectedItemPosition)
            assertNull(picker.selection(true))
            picker.spinner.setSelection(row)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(picker.selection(false))
            assertEquals(if (h.nozzle) 255 else 75,picker.selection(true)?.value)
        }
    }
}
