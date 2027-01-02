package dev.zacx.muster.feature.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a person meets when a widget is placed: which tab it opens on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = HostApp::class, qualifiers = "w360dp-h800dp")
class WidgetConfigActivityTest {
    @get:Rule
    val compose = createEmptyComposeRule()
    private val app: HostApp = ApplicationProvider.getApplicationContext()

    private fun launch(id: Int) = ActivityScenario.launchActivityForResult<WidgetConfigActivity>(
        Intent(app, WidgetConfigActivity::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id),
    )

    /** With one server too: several of these in a launcher's stack are each on a tab of their own. */
    @Test
    fun theTabIsChosenWhereTheWidgetIsPlaced() {
        place(app, 5, 6)
        launch(5).use { s ->
            compose.onNodeWithText("Overview").assertIsSelected()
            compose.onNodeWithText("Asks").performScrollTo().performClick()
            assertEquals("nothing is changed before Done", WidgetTab.OVERVIEW, app.widgets.bindings.tab(5))
            compose.onNodeWithTag(TAG_CONFIG_DONE).performClick()
            assertEquals(Activity.RESULT_OK, s.result.resultCode)
            assertEquals(5, s.result.resultData.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0))
        }
        assertEquals(WidgetTab.ASKS, app.widgets.bindings.tab(5))
        assertEquals("t1", app.widgets.bindings.chosen(5))
        assertEquals(WidgetTab.OVERVIEW, app.widgets.bindings.tab(6))
        // Opened again later, it is on what was chosen.
        launch(5).use { compose.onNodeWithText("Asks").assertIsSelected() }
    }

    /** Exported for launchers: for a widget that is none of this app's it closes, and nothing is kept. */
    @Test
    fun aWidgetThatIsNotPlacedIsRefused() {
        launch(77).use { assertEquals(Lifecycle.State.DESTROYED, it.state) }
        assertNull(app.widgets.bindings.chosen(77))
    }
}
