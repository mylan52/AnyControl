package fr.kobrax.remote

import android.app.Activity
import android.app.AlertDialog
import android.content.DialogInterface
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Exercises the actual Android dialog controls, not just the layout model. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class DashboardCustomizationDialogTest {
    private fun <T : View> find(dialog: AlertDialog, tag: String): T =
        dialog.window!!.decorView.findViewWithTag<T>(tag) ?: error("Missing control: $tag")

    @Test fun showsCheckboxesAndSaveAppliesOrderAndVisibilityToLiveCards() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val cards = LinearLayout(activity)
        val cardViews = PrinterMenuPolicy.dashboardSections.associateWith { key ->
            View(activity).apply { tag = key; cards.addView(this) }
        }
        activity.setContentView(cards)
        var saved: DashboardLayout? = null
        val initial = DashboardLayout.from(PrinterMenuPolicy.dashboardSections, emptySet())
        val dialog = DashboardCustomizationDialog.show(activity, initial, false, true) {
            saved = it
            DashboardLayoutViews.apply(cards, it)
        }
        assertTrue(dialog.isShowing)
        for (key in initial.order) assertTrue(find<CheckBox>(dialog, "dashboard-visible-$key").isChecked)
        find<CheckBox>(dialog, "dashboard-visible-lan").performClick()
        assertFalse(find<CheckBox>(dialog, "dashboard-visible-lan").isChecked)
        find<Button>(dialog, "dashboard-down-printers").performClick()
        assertNull(saved)
        assertEquals(View.VISIBLE, cardViews.getValue("lan").visibility)
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(setOf("lan"), saved?.hidden)
        assertEquals("status", cards.getChildAt(0).tag)
        assertSame(cardViews.getValue("printers"), cards.getChildAt(1))
        assertEquals(View.GONE, cardViews.getValue("lan").visibility)
    }

    @Test fun noShowAllButtonAndManualTogglesAndDefaultOrderRemain() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val initial = DashboardLayout.from(listOf("profile"), setOf("tools", "status"))
        var saved: DashboardLayout? = null
        val dialog = DashboardCustomizationDialog.show(activity, initial, true, false) { saved = it }
        assertFalse(find<CheckBox>(dialog, "dashboard-visible-tools").isChecked)
        val neutral = dialog.getButton(DialogInterface.BUTTON_NEUTRAL)
        assertTrue(neutral == null || neutral.visibility != View.VISIBLE)
        find<CheckBox>(dialog, "dashboard-visible-tools").performClick()
        assertTrue(dialog.isShowing)
        assertTrue(find<CheckBox>(dialog, "dashboard-visible-tools").isChecked)
        find<Button>(dialog, "dashboard-reset-order").performClick()
        assertFalse(find<Button>(dialog, "dashboard-up-printers").isEnabled)
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(saved)
        assertEquals(setOf("tools", "status"), initial.hidden)
    }
}
