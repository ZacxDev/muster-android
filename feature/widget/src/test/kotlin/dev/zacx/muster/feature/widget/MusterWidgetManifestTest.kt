package dev.zacx.muster.feature.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The declarations a phone holds us to, read from the source files. */
class MusterWidgetManifestTest {
    private val main = File("src/main")

    private fun provider(dir: String) = File(main, "res/$dir/muster_widget.xml").readText()

    /** 🔴 A placed widget is bound to this name. If this test is red, placed widgets are about to die: put the name back. */
    @Test
    fun theReceiverKeepsItsName() {
        assertEquals("dev.zacx.muster.feature.widget.MusterWidgetReceiver", MusterWidgetReceiver::class.java.name)
        assertTrue("android:name=\".MusterWidgetReceiver\"" in File(main, "AndroidManifest.xml").readText())
    }

    /** Never on the lock screen: Android 16 has to be told, and the two files differ in nothing else. */
    @Test
    fun itIsForTheHomeScreenOnly() {
        val attributes = { s: String -> Regex("android:(\\w+)=\"([^\"]*)\"").findAll(s).associate { it.groupValues[1] to it.groupValues[2] } }
        val a = attributes(provider("xml"))
        val b = attributes(provider("xml-v36"))
        assertEquals("home_screen", a["widgetCategory"])
        assertEquals("home_screen|not_keyguard", b["widgetCategory"])
        assertEquals(a - "widgetCategory", b - "widgetCategory")
        assertFalse("keyguard" in provider("xml").substringAfter("<appwidget-provider"))
        // It reads when something happened, never on a timer that wakes the phone.
        assertEquals("0", a["updatePeriodMillis"])
        assertEquals("horizontal|vertical", a["resizeMode"])
        assertEquals("reconfigurable", a["widgetFeatures"])
        // Placed at the smallest size that has the tabs, a heading and the whole overview; it may be made as small as before.
        assertEquals("4x3", a["targetCellWidth"] + "x" + a["targetCellHeight"])
        assertEquals("110dp x 40dp", a["minResizeWidth"] + " x " + a["minResizeHeight"])
    }

    /** What changes something is a screen that prompts; no exported way in can reach it. */
    @Test
    fun onlyTheReceiverAndTheServerChoiceAreExported() {
        val m = File(main, "AndroidManifest.xml").readText()
        val exported = Regex("<(?:activity|receiver|service)[^>]*>").findAll(m)
            .filter { "exported=\"true\"" in it.value }.map { Regex("name=\"([^\"]+)\"").find(it.value)!!.groupValues[1] }.toSet()
        assertEquals(setOf(".MusterWidgetReceiver", ".WidgetConfigActivity"), exported)
    }
}
