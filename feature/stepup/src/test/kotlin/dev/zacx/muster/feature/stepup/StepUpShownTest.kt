package dev.zacx.muster.feature.stepup

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.zacx.muster.core.model.ActionId
import dev.zacx.muster.core.model.AskAction
import dev.zacx.muster.core.model.ShownDraft
import dev.zacx.muster.core.net.AskRequest
import dev.zacx.muster.core.net.DeviceActionMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 🔴 An officer draft's Approve still goes through the step-up activity, and
 * signs exactly what its notification drew: the button's hashes travel in its
 * PendingIntent to the tap, and the challenge binds the answer AND them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 34], application = Application::class)
class StepUpShownTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val drew = ShownDraft("1".repeat(64), listOf("2".repeat(64)))

    @Test
    fun aDraftsApproveCarriesTheHashesItDrewToTheSignedRequest() {
        val approve = AskAction(ActionId.ASK_ANSWER, "77", "Approve", "Approve", AskAction.Kind.OPTION, shown = drew)
        val pi = StepUpActivity.pendingIntent(app, "t1", "attention-ask-77", 0, "marketing drafted this", "/attention?tab=drafts#draft-5", approve)
        val tap = StepUpActivity.Tap.from(shadowOf(pi).savedIntent)!!
        assertEquals(AskRequest(ActionId.ASK_ANSWER, "77", "Approve", drew), tap.request)
        assertEquals(DeviceActionMessage.textSha256(DeviceActionMessage.shownText("Approve", drew)), tap.request.textSha256)

        val plain = AskAction(ActionId.ASK_ANSWER, "41", "ship it", "ship it", AskAction.Kind.OPTION)
        val t2 = StepUpActivity.Tap.from(shadowOf(StepUpActivity.pendingIntent(app, "t1", "x", 0, "t", null, plain)).savedIntent)!!
        assertNull(t2.request.shown)
        assertEquals(DeviceActionMessage.textSha256("ship it"), t2.request.textSha256)
    }

    /** Half the hashes is no tap: it never sends an answer bound to less than was drawn. */
    @Test
    fun halfTheHashesIsNoTap() {
        val approve = AskAction(ActionId.ASK_ANSWER, "77", "Approve", "Approve", AskAction.Kind.OPTION, shown = drew)
        val i = shadowOf(StepUpActivity.pendingIntent(app, "t1", "attention-ask-77", 0, "t", null, approve)).savedIntent
        i.removeExtra(StepUpActivity.EXTRA_SHOWN_MEDIA)
        assertNull(StepUpActivity.Tap.from(i))
    }
}
