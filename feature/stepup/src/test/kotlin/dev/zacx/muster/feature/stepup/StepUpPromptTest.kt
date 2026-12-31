package dev.zacx.muster.feature.stepup

import android.app.Application
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import dev.zacx.muster.core.model.ActionId
import dev.zacx.muster.core.model.AskAction
import dev.zacx.muster.core.model.AskOutcome
import dev.zacx.muster.core.net.AskRequest
import dev.zacx.muster.core.net.SignedAsk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import kotlinx.coroutines.CompletableDeferred
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature

/** A host with a real-looking pairing (a step-up key) for "t1" only. */
class PairedHostApp : Application(), StepUpHost {
    val asked = mutableListOf<String>()
    val outcomes = mutableListOf<Shown>()

    /** What a tap from the widget or the New task screen was told, in order. */
    val steps = mutableListOf<Triple<String, String, StepUpStep>>()

    override fun inAppStep(tenant: String, key: String, step: StepUpStep) {
        steps += Triple(tenant, key, step)
    }

    override suspend fun stepUpPairing(tenant: String): StepUpHost.Pairing? {
        asked += tenant
        return if (tenant == "t1") StepUpHost.Pairing("https://a.example.test", "mdv_" + "T".repeat(43), "muster-stepup-t1", keyTakesPin = false) else null
    }

    override fun showOutcome(tenant: String, tag: String, title: String, path: String?, outcome: AskOutcome, ifShowing: Boolean) {
        outcomes += Shown(tenant, tag, outcome, ifShowing)
    }
}

/**
 * The prompt and the send, past the seams a JVM cannot run (Keystore,
 * muster, BiometricPrompt): every key is a fresh software EC key, muster
 * answers a fixed challenge, and the test plays the prompt.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 34], application = PairedHostApp::class)
class StepUpPromptTest {
    private val app: PairedHostApp = ApplicationProvider.getApplicationContext()
    private val answer = AskAction(ActionId.ASK_ANSWER, "41", "ship it", "ship it", AskAction.Kind.OPTION)

    private class FakeSeams : StepUpSeams {
        val keys = mutableListOf<KeyPair>()
        val signers = mutableListOf<Signature>()
        val sent = mutableListOf<Triple<AskRequest, String, ByteArray>>()
        val prompts = mutableListOf<Pair<Signature, StepUpSeams.PromptResult>>()
        val message = "muster-device-action-v1\nmdc_test".toByteArray()
        var throwOnPrompt = false
        /** When set, [send] suspends on it (the answer stays in flight). */
        var sendGate: CompletableDeferred<Unit>? = null
        var sending = false

        override fun signer(alias: String): Signature {
            val kp = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
            keys += kp
            return Signature.getInstance("SHA256withECDSA").apply { initSign(kp.private) }.also { signers += it }
        }

        override suspend fun challenge(p: StepUpHost.Pairing, r: AskRequest) = SignedAsk.Prepared.Ready("mdc_test", message, null)

        override suspend fun send(p: StepUpHost.Pairing, r: AskRequest, nonce: String, der: ByteArray): AskOutcome {
            sending = true
            sent += Triple(r, nonce, der)
            sendGate?.await()
            return AskOutcome.Done
        }

        override fun authenticate(activity: FragmentActivity, info: BiometricPrompt.PromptInfo, signature: Signature, result: StepUpSeams.PromptResult) {
            if (throwOnPrompt) throw IllegalStateException("no prompt")
            prompts += signature to result
        }
    }

    private val seams = FakeSeams()

    @Before
    fun setUp() {
        StepUpActivity.seams = seams
        app.asked.clear()
        app.outcomes.clear()
        app.steps.clear()
        // Android grants it at install; Robolectric has to be told.
        shadowOf(app).grantPermissions("android.permission.HIDE_OVERLAY_WINDOWS")
    }

    @After
    fun tearDown() {
        StepUpActivity.seams = StepUpSeams.Real
    }

    private fun tapIntent(tag: String, a: AskAction = answer) =
        shadowOf(StepUpActivity.pendingIntent(app, "t1", tag, 0, "chief is asking", null, a)).savedIntent

    /** Runs the main looper (every seam answers on it, no other thread), then checks [done]. */
    private fun await(done: () -> Boolean) {
        ShadowLooper.idleMainLooper()
        check(done()) { "not reached after the main looper idled" }
    }

    private fun openPrompt(tag: String = "attention-ask-41"): ActivityController<StepUpActivity> {
        val c = Robolectric.buildActivity(StepUpActivity::class.java, tapIntent(tag)).setup()
        await { seams.prompts.isNotEmpty() || app.outcomes.isNotEmpty() }
        assertEquals(StepUpFlow.Phase.PROMPTING, c.get().phase)
        return c
    }

    private fun verifies(kp: KeyPair, der: ByteArray) =
        Signature.getInstance("SHA256withECDSA").apply { initVerify(kp.public); update(seams.message) }.verify(der)

    @Test
    fun aConfirmedPromptSignsWithItsOwnKeyAndSends() {
        val c = openPrompt()
        val (sig, result) = seams.prompts.single()
        assertTrue(sig === seams.signers.single()) // the prompt wraps this attempt's signer

        result.succeeded(sig)
        await { app.outcomes.isNotEmpty() }

        val (req, nonce, der) = seams.sent.single()
        assertEquals(AskRequest(ActionId.ASK_ANSWER, "41", "ship it"), req)
        assertEquals("mdc_test", nonce)
        assertTrue(verifies(seams.keys.single(), der))
        assertEquals(listOf(Shown("t1", "attention-ask-41", AskOutcome.Done, false)), app.outcomes)
        assertTrue(c.get().isFinishing)
        assertEquals(listOf("t1"), app.asked)
    }

    private val inApp = AskRequest(ActionId.ASK_ANSWER, "41", "ship it")

    private fun go(c: ActivityController<StepUpActivity>): android.widget.Button {
        val r = c.get().review!!
        r.scroll.measure(exactly(900), exactly(4000))
        r.scroll.layout(0, 0, 900, 4000)
        r.scroll.viewTreeObserver.dispatchOnGlobalLayout()
        return r.dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
    }

    /** Opens an answer from the widget and goes past its panel, to the prompt. */
    private fun openInApp(key: String = "widget-ask:41", r: AskRequest = inApp): ActivityController<StepUpActivity> {
        val i = StepUpActivity.inAppIntent(app, "t1", key, "Which one?", "/asks/41", r)
        val c = Robolectric.buildActivity(StepUpActivity::class.java, i).setup()
        ShadowLooper.idleMainLooper()
        assertEquals("nothing before the panel", emptyList<Any>(), seams.prompts)
        go(c).performClick()
        await { seams.prompts.isNotEmpty() }
        return c
    }


    /**
     * 🔴 A widget's answer goes through the very same prompt: nothing is sent
     * before it succeeded, and its end is told to the widget, never drawn as a
     * notification.
     */
    @Test
    fun anAnswerFromTheWidgetPromptsFirstAndReportsBackToTheWidget() {
        val c = openInApp()
        assertEquals(emptyList<Any>(), seams.sent)
        assertEquals(emptyList<Any>(), app.steps)
        val (sig, result) = seams.prompts.single()
        result.succeeded(sig)
        await { app.steps.size == 2 }
        assertEquals(inApp, seams.sent.single().first)
        assertEquals(
            listOf(Triple("t1", "widget-ask:41", StepUpStep.Sending), Triple("t1", "widget-ask:41", StepUpStep.Ended(AskOutcome.Done))),
            app.steps.toList(),
        )
        assertEquals(emptyList<Shown>(), app.outcomes)
        assertTrue(c.get().isFinishing)
    }

    @Test
    fun aCancelledPromptAndARefusedSecondTapAreToldToTheirOwnCaller() {
        val c = openInApp()
        c.newIntent(StepUpActivity.inAppIntent(app, "t1", "chief:x", "New task", null, AskRequest(ActionId.CHIEF_MESSAGE, "chief", "do it")))
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(Triple("t1", "chief:x", StepUpStep.Cancelled)), app.steps.toList())
        seams.prompts.single().second.error(BiometricPrompt.ERROR_USER_CANCELED, "Cancelled")
        ShadowLooper.idleMainLooper()
        assertEquals(Triple("t1", "widget-ask:41", StepUpStep.Cancelled), app.steps.last())
        assertEquals(emptyList<Any>(), seams.sent)
        assertEquals(emptyList<Shown>(), app.outcomes)
    }

    private val question = "muster.example.test · Which header should the new page use?"
    private val reason = "The old header hides the search on small screens. ".repeat(5).trim()

    private fun openWithReason(q: String = question): ActivityController<StepUpActivity> =
        Robolectric.buildActivity(StepUpActivity::class.java, StepUpActivity.inAppIntent(app, "t1", "widget-ask:41", q, null, inApp, reason = reason)).setup()

    private fun texts(v: android.view.View): List<String> = when (v) {
        is android.widget.TextView -> listOf(v.text.toString())
        is android.view.ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    /**
     * 🔴 A question with a reason: the whole question, the whole reason and the
     * chosen answer are on the screen before anything is asked of muster, and
     * going on is possible only once their end was in view.
     */
    @Test
    fun aReasonIsShownInFullBeforeAnythingElseHappens() {
        val c = openWithReason()
        ShadowLooper.idleMainLooper()
        assertEquals(StepUpFlow.Phase.REVIEWING, c.get().phase)
        assertEquals("not even the pairing was looked up", emptyList<String>(), app.asked)
        assertEquals(emptyList<Any>(), seams.prompts)
        val r = c.get().review!!
        assertEquals(listOf(question, reason, "Your answer: ship it"), texts(r.scroll))
        for (t in listOf(question, reason)) {
            val v = ArrayList<android.view.View>().also { r.scroll.findViewsWithText(it, t, android.view.View.FIND_VIEWS_WITH_TEXT) }.single() as android.widget.TextView
            assertEquals("no line limit", Int.MAX_VALUE, v.maxLines)
            assertEquals(null, v.ellipsize)
        }
        val go = r.dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
        // Laid out too low to show it all: not yet.
        fun lay(h: Int) {
            r.scroll.measure(exactly(600), exactly(h))
            r.scroll.layout(0, 0, 600, h)
            r.scroll.viewTreeObserver.dispatchOnGlobalLayout()
        }
        go.isEnabled = false
        lay(60)
        assertFalse(go.isEnabled)
        r.scroll.scrollTo(0, 100_000)
        r.scroll.viewTreeObserver.dispatchOnGlobalLayout()
        assertTrue("its end was reached", go.isEnabled)

        go.performClick()
        await { seams.prompts.isNotEmpty() }
        assertEquals(emptyList<Any>(), seams.sent)
        val (sig, result) = seams.prompts.single()
        result.succeeded(sig)
        await { app.steps.size == 2 }
        assertEquals(inApp, seams.sent.single().first)
    }

    private fun exactly(px: Int) = android.view.View.MeasureSpec.makeMeasureSpec(px, android.view.View.MeasureSpec.EXACTLY)

    /** The panel's letters are dark on its light ground, and light on its dark one: what cannot be read was not shown. */
    @Test
    fun theReasonCanBeRead() {
        for ((mode, dark) in listOf("notnight" to true, "night" to false)) {
            org.robolectric.RuntimeEnvironment.setQualifiers("+$mode")
            val c = openWithReason()
            ShadowLooper.idleMainLooper()
            val v = ArrayList<android.view.View>().also { c.get().review!!.scroll.findViewsWithText(it, reason, android.view.View.FIND_VIEWS_WITH_TEXT) }.single() as android.widget.TextView
            val light = android.graphics.Color.luminance(android.graphics.Color.rgb(0, 0, 0) or (v.currentTextColor and 0xFFFFFF))
            assertEquals("$mode: ${Integer.toHexString(v.currentTextColor)}", dark, light < 0.2)
            assertTrue(mode, android.graphics.Color.alpha(v.currentTextColor) > 0xC0)
            c.pause().stop().destroy()
        }
    }

    @Test
    fun turningBackAtTheReasonSendsNothing() {
        val c = openWithReason()
        ShadowLooper.idleMainLooper()
        c.get().review!!.dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(Triple("t1", "widget-ask:41", StepUpStep.Cancelled)), app.steps.toList())
        assertEquals(emptyList<Any>(), seams.prompts)
        assertTrue(c.get().isFinishing)
    }

    /** 🔴 A reason with no question to show beside it cannot be shown in full: not sent. */
    @Test
    fun aReasonThatCannotBeShownWithItsQuestionIsNotSent() {
        val c = openWithReason(q = "")
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(Triple("t1", "widget-ask:41", StepUpStep.Ended(AskOutcome.Failed(StepUpFlow.REVIEW_NOT_SHOWN)))), app.steps.toList())
        assertEquals(emptyList<Any>(), seams.prompts)
        assertEquals(emptyList<Any>(), seams.sent)
        assertTrue(c.get().isFinishing)
    }

    /** 🔴 With a reason or without: the prompt is not sure to show a question whole, so the panel always does. */
    @Test
    fun everyAnswerFromInsideTheAppIsShownInFullFirst() {
        val c = Robolectric.buildActivity(StepUpActivity::class.java, StepUpActivity.inAppIntent(app, "t1", "widget-ask:41", question, null, inApp)).setup()
        ShadowLooper.idleMainLooper()
        assertEquals(StepUpFlow.Phase.REVIEWING, c.get().phase)
        assertEquals(listOf(question, "Your answer: ship it"), texts(c.get().review!!.scroll))
        assertEquals(emptyList<Any>(), seams.prompts)
    }

    /** Should Android ever refuse to keep other windows away, nothing is shown that could be covered, and nothing is sent. */
    @Test
    @Config(sdk = [34])
    fun withoutThatGuardNothingIsSent() {
        shadowOf(app).denyPermissions("android.permission.HIDE_OVERLAY_WINDOWS")
        val c = openWithReason()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(Triple("t1", "widget-ask:41", StepUpStep.Ended(AskOutcome.Failed(StepUpFlow.REVIEW_NOT_SHOWN)))), app.steps.toList())
        assertEquals(null, c.get().review?.dialog?.isShowing?.takeIf { it })
        assertEquals(emptyList<Any>(), seams.prompts)
    }

    /** What was typed a moment ago needs no such panel, and a notification's button has its question above it. */
    @Test
    fun aMessageAndANotificationGoStraightToThePrompt() {
        val i = StepUpActivity.inAppIntent(app, "t1", "chief:x", "New task", null, AskRequest(ActionId.CHIEF_MESSAGE, "chief", "do it"))
        val c = Robolectric.buildActivity(StepUpActivity::class.java, i).setup()
        await { seams.prompts.isNotEmpty() }
        assertEquals(null, c.get().review)
        seams.prompts.clear()
        assertEquals(null, openPrompt().get().review)
    }

    /**
     * 🔴 Another app's window over the panel could say something else than the
     * panel does. Android 12 is told to take them away; on 11 a tap that comes
     * through one does not count.
     */
    @Test
    fun nothingCanBeConfirmedUnderAnotherAppsWindow() {
        val c = openWithReason()
        ShadowLooper.idleMainLooper()
        val b = go(c)
        fun touch(flags: Int) {
            for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                val p = arrayOf(android.view.MotionEvent.PointerProperties().apply { id = 0; toolType = android.view.MotionEvent.TOOL_TYPE_FINGER })
                val at = arrayOf(android.view.MotionEvent.PointerCoords().apply { x = 1f; y = 1f; pressure = 1f; size = 1f })
                b.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 10, action, 1, p, at, 0, 0, 1f, 1f, 0, 0, 0, flags))
            }
            ShadowLooper.idleMainLooper()
        }
        b.measure(exactly(200), exactly(100)); b.layout(0, 0, 200, 100)
        for (flag in listOf(android.view.MotionEvent.FLAG_WINDOW_IS_OBSCURED, android.view.MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED)) {
            touch(flag)
            assertEquals(StepUpFlow.Phase.REVIEWING, c.get().phase)
            assertEquals("Another app is drawing over this. Close it, then tap again.", ShadowToast.getTextOfLatestToast())
        }
        assertEquals(emptyList<Any>(), seams.prompts)
        touch(0)
        await { seams.prompts.isNotEmpty() }
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            val flags = c.get().review!!.dialog.window!!.attributes.let { a ->
                android.view.WindowManager.LayoutParams::class.java.getField("privateFlags").getInt(a)
            }
            assertTrue("SYSTEM_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS", flags and 0x00080000 != 0)
            val asked = app.packageManager.getPackageInfo(app.packageName, android.content.pm.PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
            assertTrue("without it Android refuses", "android.permission.HIDE_OVERLAY_WINDOWS" in asked)
        }
    }

    /** The prompt for a message to the chief shows the message itself. */
    @Test
    fun theMessagePromptShowsTheMessage() {
        val r = AskRequest(ActionId.CHIEF_MESSAGE, "chief", "do it")
        assertEquals("Send this to your chief?", StepUpActivity.promptTitle(r))
        assertEquals("do it", StepUpActivity.promptDescription(r))
        val long = StepUpActivity.promptDescription(AskRequest(ActionId.CHIEF_MESSAGE, "chief", "x".repeat(1500)))
        assertEquals("x".repeat(1000) + StepUpActivity.MESSAGE_CUT, long)
    }

    /** What is sent is in the intent's data: two answers, or two servers, never share a PendingIntent. */
    @Test
    fun noTwoInAppIntentsAreTheSameToAndroid() {
        fun i(t: String, a: String) = StepUpActivity.inAppIntent(app, t, "widget-ask:41", "q", null, AskRequest(ActionId.ASK_ANSWER, "41", a))
        val all = listOf(i("t1", "Aa"), i("t1", "BB"), i("t2", "Aa")) // "Aa" and "BB" share a hash code
        for (a in all.indices) for (b in 0 until a) assertFalse(all[a].filterEquals(all[b]))
        assertTrue(i("t1", "Aa").filterEquals(i("t1", "Aa")))
    }

    /** Two attempts, two keys: the second tap is signed by the second attempt's key, never the first's. */
    @Test
    fun eachAttemptSignsWithItsOwnSignature() {
        val first = openPrompt()
        seams.prompts.single().second.error(BiometricPrompt.ERROR_USER_CANCELED, "Cancelled")
        assertTrue(first.get().isFinishing)

        val second = openPrompt("attention-ask-42")
        val (sig, result) = seams.prompts[1]
        assertTrue(sig === seams.signers[1])
        result.succeeded(sig)
        await { app.outcomes.isNotEmpty() }

        val der = seams.sent.single().third
        assertTrue(verifies(seams.keys[1], der))
        assertFalse(verifies(seams.keys[0], der))
        assertTrue(second.get().isFinishing)
    }

    /** A second tap while a prompt is genuinely open: the busy toast, and nothing sent for it. */
    @Test
    fun aSecondTapWhileThePromptIsOpenIsRefused() {
        val c = openPrompt()
        c.newIntent(tapIntent("attention-ask-42"))
        ShadowLooper.idleMainLooper()
        assertEquals("Finish the open confirmation first", ShadowToast.getTextOfLatestToast())
        assertEquals(1, seams.prompts.size)
        assertEquals(emptyList<Any>(), seams.sent)
        assertEquals(StepUpFlow.Phase.PROMPTING, c.get().phase)
        assertFalse(c.get().isFinishing)
    }

    /** 🔴 Operator decision: the user's own cancel leaves the notification exactly as it was. */
    @Test
    fun aUserCancelPostsNothing() {
        for (code in listOf(BiometricPrompt.ERROR_USER_CANCELED, BiometricPrompt.ERROR_NEGATIVE_BUTTON)) {
            seams.prompts.clear()
            val c = openPrompt()
            seams.prompts.single().second.error(code, "Cancel")
            ShadowLooper.idleMainLooper()
            assertTrue(c.get().isFinishing)
        }
        assertEquals(emptyList<Shown>(), app.outcomes)
        assertEquals(emptyList<Any>(), seams.sent)
    }

    @Test
    fun aSystemCancelAndOtherErrorsSayWhyInAShowingNotification() {
        val c = openPrompt()
        seams.prompts.single().second.error(BiometricPrompt.ERROR_CANCELED, "Canceled")
        assertTrue(c.get().isFinishing)
        seams.prompts.clear()
        val d = openPrompt("attention-ask-42")
        seams.prompts.single().second.error(BiometricPrompt.ERROR_LOCKOUT, "Too many attempts")
        assertTrue(d.get().isFinishing)
        assertEquals(
            listOf(
                Shown("t1", "attention-ask-41", AskOutcome.Failed(StepUpFlow.INTERRUPTED), true),
                Shown("t1", "attention-ask-42", AskOutcome.Failed("Not sent: Too many attempts"), true),
            ),
            app.outcomes,
        )
        assertEquals(emptyList<Any>(), seams.sent)
    }

    @Test
    fun aPromptThatCannotBeShownSaysSo() {
        seams.throwOnPrompt = true
        val c = Robolectric.buildActivity(StepUpActivity::class.java, tapIntent("attention-ask-41")).setup()
        await { app.outcomes.isNotEmpty() }
        assertEquals(listOf(Shown("t1", "attention-ask-41", AskOutcome.Failed(StepUpFlow.PROMPT_NOT_SHOWN), true)), app.outcomes)
        assertTrue(c.get().isFinishing)
        assertEquals(emptyList<Any>(), seams.sent)
    }

    /** A success whose CryptoObject came back without its signature is never sent. */
    @Test
    fun aSuccessWithoutItsSignatureIsNotSent() {
        val c = openPrompt()
        seams.prompts.single().second.succeeded(null)
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(Shown("t1", "attention-ask-41", AskOutcome.Failed(SignedAsk.REPAIR), false)), app.outcomes)
        assertEquals(emptyList<Any>(), seams.sent)
        assertTrue(c.get().isFinishing)
    }

    /**
     * 🔴 Recreated while the answer is being sent: exactly one outcome, "may
     * not have been sent", never a contradicting "Not sent" from either
     * instance, and the late result of the old send changes nothing.
     */
    @Test
    fun aRecreateWhileSendingSaysOnceThatTheResultIsUnknown() {
        val release = CompletableDeferred<Unit>()
        seams.sendGate = release
        val c = openPrompt()
        val (sig, result) = seams.prompts.single()
        result.succeeded(sig)
        await { seams.sending }
        assertEquals(StepUpFlow.Phase.SENDING, c.get().phase)

        c.recreate()
        ShadowLooper.idleMainLooper()
        release.complete(Unit) // the old send's late result
        ShadowLooper.idleMainLooper()

        assertEquals(listOf(Shown("t1", "attention-ask-41", AskOutcome.Failed(StepUpFlow.SEND_UNKNOWN), true)), app.outcomes)
        assertTrue(c.get().isFinishing)
        assertEquals(1, seams.prompts.size) // no second prompt, no second send
    }

    @Test
    fun promptErrorCodes() {
        assertEquals(StepUpActivity.PromptEnd.UserCancelled, StepUpActivity.promptEnd(BiometricPrompt.ERROR_USER_CANCELED, "x"))
        assertEquals(StepUpActivity.PromptEnd.UserCancelled, StepUpActivity.promptEnd(BiometricPrompt.ERROR_NEGATIVE_BUTTON, "x"))
        assertEquals(
            StepUpActivity.PromptEnd.Failed("prompt-interrupted", StepUpFlow.INTERRUPTED),
            StepUpActivity.promptEnd(BiometricPrompt.ERROR_CANCELED, "x"),
        )
        assertEquals(
            StepUpActivity.PromptEnd.Failed("prompt-error-7", "Not sent: Too many attempts"),
            StepUpActivity.promptEnd(BiometricPrompt.ERROR_LOCKOUT, "Too many attempts"),
        )
    }
}
