package dev.zacx.muster.feature.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 34], application = PlainApp::class)
class WidgetBindingsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    /** The size the launcher reports is what the layouts are planned for: Android 12's list, or before it the least and the most of each side. */
    @Test
    fun theLaunchersSizeIsRead() {
        place(context, 5)
        val b = WidgetBindings(context)
        assertEquals("nothing reported", emptyList<DpSize>(), b.sizes(5))
        AppWidgetManager.getInstance(context).updateAppWidgetOptions(
            5,
            Bundle().apply {
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 276)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 553)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 117)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 220)
            },
        )
        assertEquals(listOf(DpSize(276.dp, 220.dp), DpSize(553.dp, 117.dp)), b.sizes(5))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        AppWidgetManager.getInstance(context).updateAppWidgetOptions(
            5, Bundle().apply { putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, arrayListOf(SizeF(276f, 220f))) },
        )
        assertEquals(listOf(DpSize(276.dp, 220.dp)), b.sizes(5))
    }

    /** A launcher may drop a widget without a word: what was chosen for it goes all the same, and nothing else does. */
    @Test
    fun nothingIsKeptOfAWidgetThatIsGone() {
        place(context, 5)
        val b = WidgetBindings(context)
        for (id in listOf(5, 8)) { b.choose(id, "t1"); b.showTab(id, WidgetTab.ASKS) }
        b.prune()
        assertEquals(setOf("w5", "tab5"), context.getSharedPreferences("muster-widget", Context.MODE_PRIVATE).all.keys)
    }

    /** Each placed widget is on its own tab, and still is when the app has started anew (a restart of the phone, an update). */
    @Test
    fun eachWidgetKeepsItsOwnTab() {
        place(context, 5, 6)
        val b = WidgetBindings(context)
        assertEquals(WidgetTab.OVERVIEW, b.tab(5))
        b.choose(5, "t1")
        b.showTab(5, WidgetTab.ASKS)
        b.showTab(6, WidgetTab.PAGES)
        val anew = WidgetBindings(context)
        assertEquals(listOf(WidgetTab.ASKS, WidgetTab.PAGES), listOf(5, 6).map(anew::tab))
        assertEquals("the server it shows is not touched", "t1", anew.chosen(5))
        // 🔴 On disk by these words: an update that renames one sends every widget on it back to the overview.
        assertEquals(listOf("overview", "chief", "sessions", "asks", "pages"), WidgetTab.entries.map { it.key })
        assertEquals("asks", context.getSharedPreferences("muster-widget", Context.MODE_PRIVATE).getString("tab5", null))
        // A tab of a later version that was taken back; and a widget that is gone, whose number may come again.
        context.getSharedPreferences("muster-widget", Context.MODE_PRIVATE).edit().putString("tab6", "calendar").commit()
        b.forget(listOf(5))
        assertEquals(listOf(WidgetTab.OVERVIEW, WidgetTab.OVERVIEW), listOf(5, 6).map(anew::tab))
    }
}
