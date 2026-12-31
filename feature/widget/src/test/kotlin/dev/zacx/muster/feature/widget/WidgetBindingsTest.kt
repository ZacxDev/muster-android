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
}
