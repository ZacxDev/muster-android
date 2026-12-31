package dev.zacx.muster

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 34], application = Application::class)
class TapIntentTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    /** "Aa" and "BB" share a hash code; each notification must still open its own path. */
    @Test
    fun collidingTagsDoNotShareATapIntent() {
        assertEquals("Aa".hashCode(), "BB".hashCode())
        val a = MusterApp.tapPendingIntent(app, "t1", "Aa", "/tasks/1")
        val b = MusterApp.tapPendingIntent(app, "t1", "BB", "/tasks/2")
        assertNotEquals(a, b)
        assertEquals("/tasks/1", shadowOf(a).savedIntent.getStringExtra(MainActivity.EXTRA_PATH))
        assertEquals("/tasks/2", shadowOf(b).savedIntent.getStringExtra(MainActivity.EXTRA_PATH))
    }

    /** Glance makes a widget's PendingIntents under one request code: only the intent tells them apart. */
    @Test
    fun widgetTapsAreToldApartByServerAndPath() {
        val all = listOf("t1" to "/asks/1", "t1" to "/asks/2", "t2" to "/asks/1", "t1" to null).map { (t, p) -> MusterApp.widgetTapIntent(app, t, p) }
        for (a in all.indices) for (b in 0 until a) assertEquals(false, all[a].filterEquals(all[b]))
        assertEquals("/asks/1", all[2].getStringExtra(MainActivity.EXTRA_PATH))
        assertEquals("t2", all[2].getStringExtra(MusterApp.EXTRA_TENANT))
        // A widget with no server opens the app, and names none.
        assertEquals(null, MusterApp.widgetTapIntent(app, null, "/x").getStringExtra(MusterApp.EXTRA_TENANT))
    }
}
