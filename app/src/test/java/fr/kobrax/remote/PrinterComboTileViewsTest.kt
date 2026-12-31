package fr.kobrax.remote

import android.app.Activity
import android.content.Context
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import fr.kobrax.remote.AceAccessoryDiscovery as Ace

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PrinterComboTileViewsTest {
    private class RecordingImageView(context: Context) : ImageView(context) {
        var lastImageResource = 0
        override fun setImageResource(resId: Int) {
            super.setImageResource(resId)
            lastImageResource = resId
        }
    }

    @Test fun liveDetectionRedrawsOnlyTheMatchingTileAndHandlesRemoval() {
        val context = Robolectric.buildActivity(Activity::class.java).setup().get()
        val p = AnycubicPrinterCatalog.find("kobra_4")
        fun render(v: PrinterComboTileViews, a: Ace.Result?) = v.render(
            PrinterComboPresentation.resolve(p, "fdm", a), { it }
        ) { text, _ -> TextView(context).apply { this.text = text } }
        val p1 = RecordingImageView(context);val p2 = RecordingImageView(context)
        val s1 = TextView(context);val s2 = TextView(context)
        val c1 = LinearLayout(context);val c2 = LinearLayout(context)
        val v1 = PrinterComboTileViews(p1,c1,s1,false,"Kobra 4")
        val v2 = PrinterComboTileViews(p2,c2,s2,true,"Kobra 4")
        val unit=Ace.UnitInfo("k4-ace",Ace.Kind.ACE_2_PRO,listOf("sensor.slot"))
        render(v1,null);render(v2,null)
        assertEquals(R.drawable.printer_kobra_4,p1.lastImageResource)
        assertEquals(R.drawable.printer_kobra_4,p2.lastImageResource)
        val attached=Ace.Result(Ace.Status.VERIFIED,listOf(unit))
        assertTrue(render(v2,attached))
        assertEquals(R.drawable.printer_kobra_4_combo,p2.lastImageResource)
        assertEquals(R.drawable.printer_kobra_4,p1.lastImageResource)
        assertTrue(s2.text.contains("Kobra 4 Combo"))
        assertTrue(s2.text.contains("Active"))
        assertFalse(s1.text.contains("Combo"))
        assertEquals(View.GONE,c2.visibility)
        assertFalse(render(v2,attached)) // no wasted image reload on repeated polling
        val multiple=Ace.Result(Ace.Status.VERIFIED,listOf(unit,unit.copy(deviceId="k4-ace2")))
        assertTrue(render(v2,multiple))
        assertEquals(View.VISIBLE,c2.visibility)
        assertEquals(1,c2.childCount)
        val group=c2.getChildAt(0) as LinearLayout
        assertTrue(group.getChildAt(0) is ImageView)
        assertEquals("2 × ACE 2 Pro",group.getChildAt(0).contentDescription.toString())
        assertEquals("×2",(group.getChildAt(1) as TextView).text)
        assertTrue(render(v2,Ace.Result(Ace.Status.UNAVAILABLE)))
        assertEquals(View.GONE,c2.visibility)
        assertEquals(0,c2.childCount)
        assertEquals(R.drawable.printer_kobra_4,p2.lastImageResource)
        assertFalse(s2.text.contains("Combo"))
    }
}
