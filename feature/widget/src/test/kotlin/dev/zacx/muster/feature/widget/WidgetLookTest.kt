package dev.zacx.muster.feature.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.pow

/** The widget's colours are muster's, one set for light and dark phones, and every pair that is drawn can be read. */
class WidgetLookTest {
    private val res = File("src/main/res")
    private val colours = Regex("name=\"widget_(\\w+)\">#FF([0-9A-F]{6})<").findAll(File(res, "values/colors.xml").readText())
        .associate { it.groupValues[1] to it.groupValues[2] }

    private fun light(c: String): Double {
        fun part(i: Int) = (colours.getValue(c).substring(i, i + 2).toInt(16) / 255.0).let { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * part(0) + 0.7152 * part(2) + 0.0722 * part(4)
    }

    private fun contrast(a: String, b: String): Double = listOf(light(a), light(b)).sortedDescending().let { (x, y) -> (x + 0.05) / (y + 0.05) }

    /** web/css/tokens.css in ZacxDev/muster, `.dark`, as it was when the widget was drawn. */
    @Test
    fun theColoursAreMusters() = assertEquals(
        mapOf(
            "bg" to "110F1C", "s1" to "19162A", "s2" to "221E37", "line" to "2F2A48", "edge" to "6E6790",
            "fg" to "EEEBF7", "fg2" to "C3BDD9", "muted" to "9A93B5", "accent" to "E4B556", "on_accent" to "1E1606",
            "error" to "FF8F8F", "warning" to "FFAE5E", "open" to "B9B3D3", "complete" to "7FD6A4", "idle" to "9A96AA",
        ),
        colours,
    )

    /** WCAG AA: 4.5 for text, 3 for a dot, an icon and a button's edge. */
    @Test
    fun whatIsDrawnCanBeRead() {
        for (on in listOf("s1", "bg")) {
            for (c in listOf("fg", "fg2", "muted", "accent", "error")) assertTrue("$c on $on: ${contrast(c, on)}", contrast(c, on) >= 4.5)
            for (c in listOf("accent", "idle", "warning", "open", "complete", "edge")) assertTrue("$c on $on: ${contrast(c, on)}", contrast(c, on) >= 3)
        }
        assertTrue(contrast("on_accent", "accent") >= 4.5 && contrast("fg2", "s2") >= 4.5)
        assertEquals("the control", 1.0, contrast("s1", "s1"), 0.0)
    }

    /** muster is dark only, so nothing here may be swapped for a light phone or for the wallpaper's colours. */
    @Test
    fun noOtherPaletteTakesItsPlace() {
        assertEquals(listOf("values"), res.listFiles().orEmpty().filter { File(it, "colors.xml").exists() }.map { it.name })
        val named = res.walk().filter { it.extension == "xml" }.flatMap { f -> Regex("@android:color/\\w+|\"#[0-9A-Fa-f]{3,8}\"").findAll(f.readText()).map { f.name + " " + it.value } }.toList()
        assertEquals(emptyList<String>(), named)
    }
}
