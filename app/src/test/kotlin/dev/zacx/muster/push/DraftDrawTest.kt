package dev.zacx.muster.push

import androidx.work.NetworkType
import dev.zacx.muster.core.model.DraftCardCodec
import dev.zacx.muster.core.model.PayloadV2Parser
import dev.zacx.muster.core.model.Push
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The job that reads an officer draft's card's draft outlives the push: it is
 * expedited WorkManager work that waits for a network, and it carries the
 * card exactly as the push parsed it.
 */
class DraftDrawTest {
    private val card = (
        PayloadV2Parser.parse(
            """{"v":2,"type":"attention","id":"ask-77","tag":"attention-ask-77","title":"marketing drafted this. Send it?","body":"A post.",
            "url":"/attention?tab=drafts#draft-5","ask":{"id":77,"options":["Approve","Reject"]},
            "actions":[{"id":"ask_answer","target":"77","option":0},{"id":"ask_answer","target":"77","option":1}],
            "draft":{"body_sha256":"${"1".repeat(64)}","media":["${"2".repeat(64)}"]}}""".encodeToByteArray(),
        ) as Push.Show
        ).payload

    @Test
    fun theJobIsExpeditedWaitsForANetworkAndCarriesTheCard() {
        val r = DraftDraw.request("t1", "t1:attention-ask-77", "k1", card)!!
        assertTrue(r.workSpec.expedited)
        assertEquals(NetworkType.CONNECTED, r.workSpec.constraints.requiredNetworkType)
        assertEquals(card, DraftDraw.payload(r.workSpec.input))
        assertEquals("k1", r.workSpec.input.getString(DraftDraw.KEY))
        assertEquals("t1:attention-ask-77", r.workSpec.input.getString(DraftDraw.TAG))
        assertEquals("muster-draft-draw:t1:t1:attention-ask-77", DraftDraw.uniqueName("t1", "t1:attention-ask-77"))
    }

    /** Only a draft card is a job; the card round-trips through the push's own parser. */
    @Test
    fun onlyADraftCardIsAJob() {
        assertNull(DraftDraw.request("t1", "x", "k", card.copy(draft = null)))
        assertEquals(card, (PayloadV2Parser.parse(DraftCardCodec.encode(card)!!) as Push.Show).payload)
    }
}
