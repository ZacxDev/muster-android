package dev.zacx.muster.feature.widget

import android.app.Application
import android.content.Intent
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import dev.zacx.muster.core.net.DeviceApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File

/** An application with a widget centre over one paired server that is never asked anything. */
class HostApp : Application(), WidgetHost {
    override val widgets by lazy {
        WidgetCenter(
            this, repo(MemTenants(tenants(tenant("t1", device())))), SnapshotStore(File(noBackupFilesDir, "w"), testAead()), WidgetBindings(this), ::DeviceApi,
            readConfig = { false }, onRevoked = {}, advertise = {}, open = { _, _ -> Intent() }, scope = CoroutineScope(Dispatchers.Default),
        )
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = HostApp::class)
class NewTaskActivityTest {
    private val app: HostApp = ApplicationProvider.getApplicationContext()

    private fun open() = Robolectric.buildActivity(NewTaskActivity::class.java, NewTaskActivity.intent(app, "t1")).setup().also { ShadowLooper.idleMainLooper() }

    /** What is typed for the chief is in no screenshot and in no picture in Recents. */
    @Test
    fun itCannotBePhotographed() {
        assertTrue(open().get().window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
    }

    /** Back is not "throw it away": the next time it is opened the text is there. */
    @Test
    fun backKeepsWhatWasTyped() {
        val first = open()
        first.get().typed(app.widgets, "t1", "Tidy the docs")
        first.get().onBackPressedDispatcher.onBackPressed()
        first.pause().stop().destroy()
        assertEquals("Tidy the docs", open().get().text)
        app.widgets.drafts.remove("t1")
        assertEquals("", open().get().text)
    }
}
