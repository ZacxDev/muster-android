package dev.zacx.muster.core.net

import dev.zacx.muster.core.model.ActionId
import dev.zacx.muster.core.model.DraftShow
import dev.zacx.muster.core.model.PushCapabilities
import dev.zacx.muster.core.model.ShownDraft
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.security.MessageDigest

/**
 * An officer draft's card over the wire: the text the step-up key signs with
 * what the phone drew, the signed answer's body, the push registration's
 * capabilities, and the draft read through the card and checked.
 */
class DraftCardNetTest {
    private val server = MockWebServer()
    private lateinit var api: DeviceApi
    private val token = "mdv_" + "B".repeat(43)

    @Before
    fun setUp() {
        server.start()
        api = DeviceApi(server.url("/").toString())
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun json(code: Int, body: String) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    private fun bytes(b: ByteArray) =
        MockResponse.Builder().code(200).addHeader("Content-Type", "image/png").body(Buffer().write(b)).build()

    /**
     * The signed text, pinned as a literal: muster's TestTheShownTextIsPinned
     * holds the SAME string (internal/api shownAnswerText), so the two sides
     * sign and verify one byte sequence.
     */
    @Test
    fun theShownTextIsMustersLiteral() {
        val sd = ShownDraft("1".repeat(64), listOf("2".repeat(64), "3".repeat(64)))
        val want = "Approve\nmuster-shown-v1\nbody-sha256:" + "1".repeat(64) + "\nmedia-sha256:" + "2".repeat(64) + "," + "3".repeat(64)
        assertEquals(want, DeviceActionMessage.shownText("Approve", sd))
        assertEquals(
            "Reject\nmuster-shown-v1\nbody-sha256:" + "1".repeat(64) + "\nmedia-sha256:",
            DeviceActionMessage.shownText("Reject", ShownDraft("1".repeat(64), emptyList())),
        )
        val r = AskRequest(ActionId.ASK_ANSWER, "77", "Approve", sd)
        assertEquals(sha(want.toByteArray()), r.textSha256)
        assertEquals(sha("Approve".toByteArray()), AskRequest(ActionId.ASK_ANSWER, "77", "Approve").textSha256)
        assertTrue(runCatching { AskRequest(ActionId.ASK_DISMISS, "77", null, sd) }.isFailure)
    }

    @Test
    fun theSignedAnswerCarriesWhatThePhoneDrew() {
        server.enqueue(json(200, """{"ok":true,"id":77,"status":"answered"}"""))
        val sd = ShownDraft("1".repeat(64), listOf("2".repeat(64)))
        assertEquals(DeviceApi.Result.Ok(Unit), api.askAction(token, ActionId.ASK_ANSWER, "77", "mdc_n", "c2ln", "Approve", sd))
        val b = Json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject
        assertEquals("Approve", b["answer"]!!.jsonPrimitive.content)
        val shown = b["shown"]!!.jsonObject
        assertEquals("1".repeat(64), shown["body_sha256"]!!.jsonPrimitive.content)
        assertEquals(listOf("2".repeat(64)), shown["media_sha256"]!!.jsonArray.map { it.jsonPrimitive.content })

        server.enqueue(json(200, """{"ok":true}"""))
        api.askAction(token, ActionId.ASK_ANSWER, "77", "mdc_n", "c2ln", "Approve")
        assertNull(Json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject["shown"])
    }

    @Test
    fun aPushRegistrationAdvertisesWhatThisAppShows() {
        server.enqueue(json(200, """{"ok":true}"""))
        api.putPush(token, DeviceApi.PushRegistration("https://push.example.test/up1", "pk", "au", PushCapabilities.ADVERTISED))
        val b = Json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject
        assertEquals(listOf("draft_media"), b["capabilities"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    private val text = "A post with its one picture."
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 1, 2, 3, 4)

    private fun decision(body: String = text, bodySum: String = sha(text.toByteArray()), media: String = sha(png), type: String = "image/png") =
        json(200, """{"id":77,"draft":5,"body":${Json.encodeToString(kotlinx.serialization.json.JsonPrimitive(body))},"body_sha256":"$bodySum","media":[{"sha256":"$media","content_type":"$type","size":8}]}""")

    /** Read through the card: the text and the image, each hashed HERE against the push. */
    @Test
    fun theDraftIsReadThroughItsCardAndChecked() {
        val push = DraftShow(sha(text.toByteArray()), listOf(sha(png)))
        server.enqueue(decision())
        server.enqueue(bytes(png))
        val f = DraftFetch.fetch(api, token, 77, push)
        assertNotNull(f)
        assertEquals(text, f!!.body)
        assertArrayEquals(png, f.images.single())
        assertEquals(push.asShown(), f.shown)
        assertEquals("/api/device/decisions/77", server.takeRequest().url.encodedPath)
        val img = server.takeRequest()
        assertEquals("/api/device/decisions/77/media/${sha(png)}", img.url.encodedPath)
        assertEquals("Bearer $token", img.headers["Authorization"])
    }

    /**
     * Anything that does not hold is nothing drawn: no button. Each case on
     * its OWN server, every response a correct fetch would need queued — so a
     * check that is missing reaches a valid image and draws, instead of
     * failing on a neighbour's leftover response.
     */
    @Test
    fun aDraftThatDoesNotMatchItsPushIsNotDrawn() {
        val push = DraftShow(sha(text.toByteArray()), listOf(sha(png)))
        fun case(vararg responses: MockResponse): FetchedDraft? {
            val s = MockWebServer()
            s.start()
            try {
                responses.forEach { s.enqueue(it) }
                return DraftFetch.fetch(DeviceApi(s.url("/").toString()), token, 77, push)
            } finally {
                s.close()
            }
        }
        // CONTROL, the same harness: the matching draft is drawn.
        assertNotNull(case(decision(), bytes(png)))
        // muster's text is another than the push named (its own sum agreeing with the push).
        assertNull(case(decision(body = "Another text."), bytes(png)))
        // The image's bytes do not hash to its sha256.
        assertNull(case(decision(), bytes(png + byteArrayOf(9))))
        // Another medium listed, or one that is not an image.
        assertNull(case(decision(media = "6".repeat(64)), bytes(png)))
        assertNull(case(decision(type = "video/mp4"), bytes(png)))
        // The card is decided (muster refuses).
        assertNull(case(json(409, """{"error":"this card is no longer open"}"""), bytes(png)))
        // Two images: more than this app draws, refused before any request.
        val before = server.requestCount
        assertNull(DraftFetch.fetch(api, token, 77, DraftShow(push.bodySha256, listOf(sha(png), "7".repeat(64)))))
        assertEquals(before, server.requestCount)
    }

    @Test
    fun anImageLargerThanTheCapIsAFailureNotACut() {
        server.enqueue(bytes(ByteArray(64)))
        val r = api.decisionMedia(token, "77", "8".repeat(64), maxBytes = 16)
        assertTrue(r is DeviceApi.Result.Failed)
        server.enqueue(bytes(ByteArray(16)))
        assertEquals(16, (api.decisionMedia(token, "77", "8".repeat(64), maxBytes = 16) as DeviceApi.Result.Ok).value.size)
    }
}
