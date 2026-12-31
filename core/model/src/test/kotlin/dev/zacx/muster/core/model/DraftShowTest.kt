package dev.zacx.muster.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An officer draft's card (payload v2 `draft`, muster docs/push.md "Buttons
 * on the phone"): what is read from the push, and which buttons it may draw
 * given what the phone drew.
 */
class DraftShowTest {
    private val body = "1".repeat(64)
    private val img = "2".repeat(64)

    private fun parse(extra: String, type: String = "attention", ask: Boolean = true): PayloadV2 {
        val askJson = if (ask) {
            ""","ask":{"id":77,"options":["Approve","Reject"]},"actions":[{"id":"ask_answer","target":"77","option":0},{"id":"ask_answer","target":"77","option":1}]"""
        } else {
            ""
        }
        val p = PayloadV2Parser.parse(
            """{"v":2,"type":"$type","id":"ask-77","tag":"attention-ask-77","title":"Officer drafted this. Send it?","body":"A post."$askJson$extra}""".encodeToByteArray(),
        )
        return (p as Push.Show).payload
    }

    @Test
    fun aCardsDraftIsReadWithItsHashes() {
        val p = parse(""","draft":{"body_sha256":"$body","media":["$img"]}""")
        assertEquals(DraftShow(body, listOf(img)), p.draft)
        assertEquals(DraftShow(body, emptyList()), parse(""","draft":{"body_sha256":"$body","media":[]}""").draft)
    }

    /** Malformed, or anywhere but an attention ask: no draft (and so no button that would need one). */
    @Test
    fun aMalformedOrMisplacedDraftIsNone() {
        listOf(
            ""","draft":{"body_sha256":"${body.uppercase().replace('1', 'A')}","media":[]}""",
            ""","draft":{"body_sha256":"${body.take(63)}","media":[]}""",
            ""","draft":{"body_sha256":"$body"}""",
            ""","draft":{"body_sha256":"$body","media":[7]}""",
            ""","draft":{"body_sha256":"$body","media":["${img.take(10)}"]}""",
            ""","draft":{"body_sha256":"$body","media":[${List(11) { "\"$img\"" }.joinToString(",")}]}""",
            ""","draft":"$body"""",
        ).forEach { assertNull(it, parse(it).draft) }
        assertNull(parse(""","draft":{"body_sha256":"$body","media":[]}""", ask = false).draft)
        assertNull(parse(""","draft":{"body_sha256":"$body","media":[]}""", type = "review", ask = false).draft)
    }

    /**
     * A draft card: no button until the phone drew exactly the push's draft
     * (never a Reject alone), then every button carries what it drew. A card
     * with no draft keeps its buttons as sent, with nothing to sign beside
     * the answer.
     */
    @Test
    fun aDraftCardsButtonsWaitForTheDraftItDrew() {
        val withDraft = parse(""","draft":{"body_sha256":"$body","media":["$img"]}""")
        val ask = withDraft.ask!!
        val draft = withDraft.draft!!
        assertEquals(listOf("Approve", "Reject"), ask.buttons().map { it.label })

        assertEquals(emptyList<AskAction>(), DraftButtons.of(ask, draft, null))
        assertEquals(emptyList<AskAction>(), DraftButtons.of(ask, draft, ShownDraft(body, listOf("3".repeat(64)))))
        assertEquals(emptyList<AskAction>(), DraftButtons.of(ask, draft, ShownDraft("4".repeat(64), listOf(img))))
        assertEquals(emptyList<AskAction>(), DraftButtons.of(ask, draft, ShownDraft(body, emptyList())))

        val drew = ShownDraft(body, listOf(img))
        val buttons = DraftButtons.of(ask, draft, drew)
        assertEquals(listOf("Approve" to drew, "Reject" to drew), buttons.map { it.answer to it.shown })


        val plain = parse("")
        assertNull(plain.draft)
        assertEquals(listOf("Approve", "Reject"), DraftButtons.of(plain.ask!!, null, null).map { it.answer })
        assertTrue(DraftButtons.of(plain.ask!!, null, null).all { it.shown == null })
    }

    @Test
    fun thisBuildAdvertisesDraftMedia() {
        assertEquals(listOf("draft_media"), PushCapabilities.ADVERTISED)
        assertEquals(listOf("draft_media"), PushCapabilities.advertised(widgetPlaced = false, stateServed = true))
        assertEquals("an older server would drop it silently", listOf("draft_media"), PushCapabilities.advertised(widgetPlaced = true, stateServed = false))
        assertEquals(listOf("draft_media", "status-v1"), PushCapabilities.advertised(widgetPlaced = true, stateServed = true))
    }
}
