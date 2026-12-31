package dev.zacx.muster.feature.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is true, before anything is drawn. */
class WidgetViewTest {
    private val minute = 60_000L

    /** 🔴 Read under another pairing, or with no pairing: nothing of it is shown. */
    @Test
    fun aSummaryNeverOutlivesItsPairing() {
        assertEquals(WidgetView.State.READY, view(snapshot(body())).state)
        val other = view(snapshot(body(), device = 6))
        assertEquals(WidgetView.State.LOADING, other.state)
        assertNull(other.summary)
        val unpaired = view(snapshot(body()), device(token = null))
        assertEquals(WidgetView.State.UNPAIRED, unpaired.state)
        assertNull(unpaired.summary)
    }

    /** A widget whose server was removed asks; it never shows another server's. */
    @Test
    fun aRemovedServerIsNeverReplacedByAnother() {
        val v = WidgetView.of(tenants(tenant("t2", device("https://b.example.test"))), "t1", snapshot(body()), NOW)
        assertEquals(WidgetView.State.CHOOSE_SERVER, v.state)
        assertNull(v.summary)
    }

    @Test
    fun itIsOldAfterTwoMissedReads() {
        assertFalse(view(snapshot(body(), age = 34 * minute)).old)
        assertTrue(view(snapshot(body(), age = 36 * minute)).old)
        // The clock was set back: the time shown is in the future, so it proves nothing.
        assertTrue(view(snapshot(body(), age = -10 * minute)).old)
    }

    @Test
    fun theHeadline() {
        fun h(s: WidgetSnapshot) = view(s).headline
        assertEquals(WidgetView.Headline.Count(2), h(snapshot(body())))
        assertEquals(WidgetView.Headline.Unknown, h(snapshot(body(needs = "null", decisions = "[]"))))
        assertEquals(WidgetView.Headline.Clear, h(snapshot(body(needs = "0", decisions = "[]"))))
        assertEquals(WidgetView.Headline.WasClear, h(snapshot(body(needs = "0", decisions = "[]"), age = 40 * minute)))
        assertEquals(WidgetView.Headline.WasClear, h(snapshot(body(needs = "0", decisions = "[]"), problem = ReadProblem.UNREACHABLE)))
        // A listed question outweighs a count of none.
        assertEquals(WidgetView.Headline.Count(1), h(snapshot(body(needs = "0", decisions = "[$ASK]"))))
    }

    @Test
    fun onlyWhatIsAdvertisedAndCanBeSignedIsOffered() {
        fun can(d: dev.zacx.muster.core.auth.DeviceRecord, b: String = body()) = view(snapshot(b), d).let { it.canAnswer to it.canMessage }
        assertEquals(true to true, can(device()))
        assertEquals(false to false, can(device(key = null)))
        assertEquals(false to true, can(device(actions = false)))
        assertEquals(true to false, can(device(chief = false)))
        assertEquals("not known is not advertised", false to false, can(device(actions = null, chief = null)))
        assertEquals("no chief to send to", true to false, can(device(), body(chief = "null")))
    }

    /** "Sending…" does not stand for ever when the app was killed in the middle: it becomes "may not have been sent". */
    @Test
    fun aSendNobodyHeardOfAgainIsNotCalledSending() {
        fun note(age: Long) = view(snapshot(body(), note = AnswerNote(2164, AnswerNote.State.SENDING, at = NOW - age))).note
        assertEquals(AnswerNote.State.SENDING, note(80_000)?.state)
        assertEquals(AnswerNote.State.GONE, note(100_000)?.state)
        assertEquals("unknown", note(100_000)?.message)
        assertNull(note(11 * minute))
    }

    /** muster's times are drawn by this phone's clock, whatever the two disagree by. */
    @Test
    fun aClockThatIsOffDoesNotChangeHowLongItWaited() {
        val v = view(snapshot(body()).copy(skew = 90 * minute))
        assertEquals(NOW - 12 * minute - 5_000 + 90 * minute, v.local(v.top!!.since!!))
    }
}
