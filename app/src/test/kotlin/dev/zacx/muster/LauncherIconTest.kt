package dev.zacx.muster

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.xmlpull.v1.XmlPullParser
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import dev.zacx.muster.feature.notify.R as NotifyR

/**
 * The launcher, themed and notification icons are muster's mark, the "m on
 * three feet" (muster docs/brand.md). Each layer is rendered and read back:
 * the pack's geometry is found in the pixels at points given in the pack's
 * own coordinates (its mark box is 0..100 x 0..74), so a different picture,
 * a filled ring or a stretched mark fails here, whatever the drawable says.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30, 34], application = Application::class)
class LauncherIconTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    /** The manifest names the launcher icon; without it the launcher shows a generic one. */
    @Test
    fun applicationIconIsTheMusterAdaptiveIcon() {
        assertEquals(R.mipmap.ic_launcher, app.applicationInfo.icon)
        for (id in intArrayOf(R.mipmap.ic_launcher, R.mipmap.ic_launcher_round)) {
            val icon = app.getDrawable(id)
            assertTrue("$id is $icon", icon is AdaptiveIconDrawable)
            assertNotNull((icon as AdaptiveIconDrawable).foreground)
            assertNotNull(icon.background)
        }
    }

    /** Android 13+ themed icons draw the monochrome layer; without it they fall back to the colour icon. */
    @Test
    @Config(sdk = [34])
    fun adaptiveIconHasAMonochromeLayer() {
        val icon = app.getDrawable(R.mipmap.ic_launcher) as AdaptiveIconDrawable
        assertNotNull(icon.monochrome)
    }

    /** The background layer is the pack's ground, navy. */
    @Test
    fun backgroundIsThePacksGround() {
        assertEquals(NAVY, app.getColor(R.color.ic_launcher_background))
    }

    /**
     * Invariant guard (the old icon kept it too): no launcher mask clips the
     * mark. Every painted pixel of the foreground and the monochrome layer is
     * inside the 66dp safe zone, a circle of radius 33dp about the centre.
     */
    @Test
    fun markStaysInsideTheSafeZone() {
        for (id in intArrayOf(R.drawable.ic_launcher_foreground, R.drawable.ic_launcher_monochrome)) {
            val bmp = render(id, LAYER_PX)
            val c = LAYER_PX / 2.0
            var farthest = 0.0
            forEachPixel(bmp) { x, y, argb ->
                if (Color.alpha(argb) > 0) farthest = max(farthest, hypot(x + 0.5 - c, y + 0.5 - c))
            }
            val farthestDp = farthest / PX_PER_DP
            // Half a pixel of antialiasing past the true edge, nothing more.
            assertTrue("layer $id paints ${"%.2f".format(farthestDp)}dp from the centre", farthestDp <= 33.0 + 0.5 / PX_PER_DP)
        }
    }

    /** The foreground is the mark in the pack's colours, centred, the ring hollow. */
    @Test
    fun foregroundIsTheMarkInThePacksColours() {
        val bmp = render(R.drawable.ic_launcher_foreground, LAYER_PX)
        val box = markBox(bmp)
        assertCentred(box, LAYER_PX)
        for ((pt, want) in COLOUR_SAMPLES) {
            val got = box.sample(bmp, pt)
            assertColour("${pt.first},${pt.second}", want, got)
        }
        for (pt in HOLLOW) assertEquals("pack point $pt is clear", 0, Color.alpha(box.sample(bmp, pt)))
    }

    /** The drawable declares exactly the pack's three mark colours, each at least 3:1 on the ground. */
    @Test
    fun foregroundColoursAreThePacksAndContrastWithTheGround() {
        val declared = declaredColours(R.drawable.ic_launcher_foreground)
        assertEquals(setOf(BRASS, OFF_WHITE, VIOLET), declared)
        val ground = app.getColor(R.color.ic_launcher_background)
        for (c in declared) {
            val ratio = contrast(c, ground)
            assertTrue("#%06X is %.2f:1 on the ground".format(c and 0xFFFFFF, ratio), ratio >= 3.0)
        }
    }

    /** The themed-icon layer is the mark as one white silhouette, the ring still hollow. */
    @Test
    fun monochromeIsTheMarkSilhouette() {
        val bmp = render(R.drawable.ic_launcher_monochrome, LAYER_PX)
        assertOnlyWhite(bmp)
        val box = markBox(bmp)
        assertCentred(box, LAYER_PX)
        for ((pt, _) in COLOUR_SAMPLES) assertEquals("pack point $pt is solid", 255, Color.alpha(box.sample(bmp, pt)))
        for (pt in HOLLOW) assertEquals("pack point $pt is clear", 0, Color.alpha(box.sample(bmp, pt)))
    }

    /**
     * The status-bar icon is the white mark on transparent (Android uses its
     * alpha only), placed like muster's badge-72: 64 of 72 wide, centred,
     * so at least 1dp clear on every side of the 24dp box. At 72 px (24dp
     * on a 3x screen) the ring's hole is still open.
     */
    @Test
    fun notificationIconIsTheWhiteMark() {
        val big = render(NotifyR.drawable.ic_stat_muster, 288)
        assertOnlyWhite(big)
        val box = markBox(big)
        assertCentred(box, 288)
        assertEquals("width, 64/72 of the box", 256.0, box.w, 3.0)
        assertTrue("1dp clear at the sides", box.left >= 288 / 24.0)
        for ((pt, _) in COLOUR_SAMPLES) assertEquals("pack point $pt is solid", 255, Color.alpha(box.sample(big, pt)))
        for (pt in HOLLOW) assertEquals("pack point $pt is clear", 0, Color.alpha(box.sample(big, pt)))

        val xxhdpi = render(NotifyR.drawable.ic_stat_muster, 72)
        val small = markBox(xxhdpi)
        assertEquals("the ring's centre at 72 px", 0, Color.alpha(small.sample(xxhdpi, RING_CENTRE)))
    }

    // --- helpers ---

    /** The painted mark's box in a render, and pack coordinates mapped into it. */
    private class Box(val left: Double, val top: Double, val w: Double, val h: Double) {
        fun sample(bmp: Bitmap, pt: Pair<Double, Double>): Int {
            val s = w / 100.0
            return bmp.getPixel((left + pt.first * s).toInt(), (top + pt.second * s).toInt())
        }
    }

    private fun render(id: Int, px: Int): Bitmap {
        val d = app.getDrawable(id)!!
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, px, px)
        d.draw(Canvas(bmp))
        return bmp
    }

    private inline fun forEachPixel(bmp: Bitmap, f: (Int, Int, Int) -> Unit) {
        for (y in 0 until bmp.height) for (x in 0 until bmp.width) f(x, y, bmp.getPixel(x, y))
    }

    /** The box of the pixels at least half covered, so antialiasing moves it by under a pixel. */
    private fun markBox(bmp: Bitmap): Box {
        var l = Int.MAX_VALUE; var t = Int.MAX_VALUE; var r = -1; var b = -1
        forEachPixel(bmp) { x, y, argb ->
            if (Color.alpha(argb) >= 128) {
                if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y
            }
        }
        assertTrue("something is painted", r >= 0)
        val box = Box(l.toDouble(), t.toDouble(), (r - l + 1).toDouble(), (b - t + 1).toDouble())
        // The pack's mark is 100 x 74: not stretched, not another picture's box.
        assertEquals("aspect of the mark's box", 74.0 / 100.0, box.h / box.w, 0.02)
        return box
    }

    private fun assertCentred(box: Box, px: Int) {
        val c = px / 2.0
        assertEquals("centre x", c, box.left + box.w / 2, 1.5)
        assertEquals("centre y", c, box.top + box.h / 2, 1.5)
    }

    private fun assertOnlyWhite(bmp: Bitmap) {
        forEachPixel(bmp) { x, y, argb ->
            if (Color.alpha(argb) > 0) {
                assertEquals("pixel $x,$y is white", 0xFFFFFF, argb and 0xFFFFFF)
            }
        }
    }

    private fun assertColour(what: String, want: Int, got: Int) {
        val ok = Color.alpha(got) == 255 &&
            abs(Color.red(got) - Color.red(want)) <= 2 &&
            abs(Color.green(got) - Color.green(want)) <= 2 &&
            abs(Color.blue(got) - Color.blue(want)) <= 2
        assertTrue("pack point $what: want #%08X, got #%08X".format(want, got), ok)
    }

    /** Every android:fillColor and android:strokeColor the vector declares. */
    private fun declaredColours(id: Int): Set<Int> {
        val out = mutableSetOf<Int>()
        val p = app.resources.getXml(id)
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            if (p.eventType != XmlPullParser.START_TAG) continue
            for (i in 0 until p.attributeCount) {
                if (p.getAttributeName(i) == "fillColor" || p.getAttributeName(i) == "strokeColor") {
                    out += p.getAttributeIntValue(i, 0) or (0xFF shl 24)
                }
            }
        }
        return out
    }

    /** WCAG 2 contrast ratio. */
    private fun contrast(a: Int, b: Int): Double {
        fun lum(c: Int): Double {
            fun ch(v: Int): Double { val s = v / 255.0; return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4) }
            return 0.2126 * ch(Color.red(c)) + 0.7152 * ch(Color.green(c)) + 0.0722 * ch(Color.blue(c))
        }
        val (hi, lo) = lum(a).let { la -> val lb = lum(b); if (la > lb) la to lb else lb to la }
        return (hi + 0.05) / (lo + 0.05)
    }

    private companion object {
        const val PX_PER_DP = 4
        const val LAYER_PX = 108 * PX_PER_DP

        // muster docs/brand.md, Colours.
        val NAVY = 0xFF110F1C.toInt()
        val BRASS = 0xFFE4B556.toInt()
        val OFF_WHITE = 0xFFEEEBF7.toInt()
        val VIOLET = 0xFF6E6790.toInt()

        val RING_CENTRE = 86.0 to 60.0

        /** Points inside each part of the pack's mark (pack units, at least 3 from any edge). */
        val COLOUR_SAMPLES = listOf(
            (14.0 to 30.0) to BRASS, // the left stem
            (32.0 to 6.0) to BRASS, // the first arch
            (14.0 to 68.0) to BRASS, // the first foot
            (50.0 to 40.0) to OFF_WHITE, // the second "n"'s left leg
            (68.0 to 6.0) to OFF_WHITE, // its arch
            (86.0 to 36.0) to OFF_WHITE, // its right leg
            (86.0 to 71.0) to OFF_WHITE, // the ring, below its centre
            (50.0 to 66.0) to VIOLET, // the middle foot
        )

        /** Points the mark leaves clear: the ring's hole, and under each arch. */
        val HOLLOW = listOf(RING_CENTRE, 82.0 to 60.0, 32.0 to 40.0, 68.0 to 40.0)
    }
}
