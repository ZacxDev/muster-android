package dev.zacx.muster.core.net

import dev.zacx.muster.core.model.ActionId
import dev.zacx.muster.core.model.AskOutcome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** `GET /api/device/state` and the signed message to the chief, on the wire. */
class PhoneStateNetTest {
    private val server = MockWebServer()
    private val token = "mdv_" + "B".repeat(43)
    private val nonce = "mdc_" + "A".repeat(43)
    private lateinit var api: DeviceApi

    @Before
    fun setUp() {
        server.start()
        api = DeviceApi(server.url("/").toString().trimEnd('/'))
    }

    @After
    fun tearDown() = server.close()

    private fun answer(code: Int, body: String = "", etag: String? = null) =
        server.enqueue(MockResponse.Builder().code(code).apply { if (code != 304) body(body); etag?.let { addHeader("ETag", it) } }.build())

    @Test
    fun aReadCarriesTheCredentialAndTheETag() {
        answer(200, "{}", "\"e1\"")
        answer(304)
        assertEquals(DeviceApi.StateResult.Fresh("{}", "\"e1\""), api.state(token, null))
        assertEquals(DeviceApi.StateResult.Unchanged, api.state(token, "\"e1\""))
        val first = server.takeRequest()
        assertEquals("GET /api/device/state", first.method + " " + first.url.encodedPath)
        assertEquals("include=chief_work,pages", first.url.encodedQuery)
        assertEquals("Bearer $token", first.headers["Authorization"])
        assertNull(first.headers["If-None-Match"])
        assertEquals("\"e1\"", server.takeRequest().headers["If-None-Match"])
    }

    @Test
    fun onlyMustersOwnRefusalIsARevocation() {
        answer(401, """{"error":"${DeviceApi.DEVICE_TOKEN_REFUSAL}"}""")
        answer(401, "<html>sign in</html>")
        answer(404, "not found")
        answer(302)
        answer(503)
        answer(304)
        assertEquals(DeviceApi.StateResult.Revoked, api.state(token, null))
        assertTrue(api.state(token, null) is DeviceApi.StateResult.Failed)
        assertEquals(DeviceApi.StateResult.NotServed, api.state(token, null))
        repeat(2) { assertTrue(api.state(token, null) is DeviceApi.StateResult.Failed) }
        // A 304 to a request that named no ETag says nothing about what the phone holds.
        assertTrue(api.state(token, null) is DeviceApi.StateResult.Failed)
    }

    @Test
    fun tooManyRequestsSaysWhenToAskAgain() {
        for ((header, want) in listOf("45" to 45_000L, null to 60_000L, "soon" to 60_000L, "0" to 1_000L, "99999" to 900_000L)) {
            server.enqueue(MockResponse.Builder().code(429).apply { header?.let { addHeader("Retry-After", it) } }.build())
            assertEquals("$header", DeviceApi.StateResult.Busy(want), api.state(token, null))
        }
    }

    @Test
    fun anOversizedBodyIsAFailureNeverCut() {
        answer(200, "x".repeat(DeviceApi.MAX_STATE + 1))
        assertTrue(api.state(token, null) is DeviceApi.StateResult.Failed)
    }

    /** The message and its hash are literals, computed outside this code (printf | sha256sum). */
    @Test
    fun aMessageToTheChiefIsSignedOverItsExactText() {
        val signed = "muster-device-action-v1\n$nonce\nchief_message\nchief\nbef4261f394bf71fd2b565cd76396ac9ed7953f9110c69ee49d7a82871238fbf"
        val req = AskRequest(ActionId.CHIEF_MESSAGE, "chief", "ship it")
        val body = Json.encodeToString(DeviceApi.Challenge.serializer(), DeviceApi.Challenge(nonce, 120, signed))
        answer(200, body)
        answer(200, """{"ok":true}""")
        val ready = SignedAsk(api, token).prepare(req) as SignedAsk.Prepared.Ready
        assertEquals(signed, String(ready.message))
        assertEquals(AskOutcome.Done, SignedAsk(api, token).send(req, ready.nonce, byteArrayOf(1, 2, 3)))

        val challenge = Json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject
        assertEquals("chief_message", challenge["action"]!!.jsonPrimitive.content)
        assertEquals("chief", challenge["target"]!!.jsonPrimitive.content)
        val sent = server.takeRequest()
        assertEquals("/api/device/chief/message", sent.url.encodedPath)
        val o = Json.parseToJsonElement(sent.body!!.utf8()).jsonObject
        assertEquals(setOf("nonce", "signature", "text"), o.keys)
        assertEquals("ship it", o["text"]!!.jsonPrimitive.content)
    }

    @Test
    fun theChiefsRefusalsAreSaidPlainly() {
        val req = AskRequest(ActionId.CHIEF_MESSAGE, "chief", "x")
        val want = mapOf(
            "no_chief" to SignedAsk.CHIEF_NOT_FOUND, "chief_not_running" to SignedAsk.CHIEF_NOT_RUNNING, "invalid_text" to SignedAsk.CHIEF_TEXT,
            "challenge_expired" to SignedAsk.RETRY,
        )
        for ((code, said) in want) {
            answer(409, """{"error":"e","code":"$code"}""")
            assertEquals(AskOutcome.Failed(said), SignedAsk(api, token).send(req, nonce, byteArrayOf(1)))
        }
    }

    @Test
    fun aMessageHasOneTargetAndAText() {
        assertThrows(IllegalArgumentException::class.java) { AskRequest(ActionId.CHIEF_MESSAGE, "41", "x") }
        assertThrows(IllegalArgumentException::class.java) { AskRequest(ActionId.CHIEF_MESSAGE, "chief", null) }
        assertThrows(IllegalArgumentException::class.java) { AskRequest(ActionId.ASK_ANSWER, "chief", "x").also { api.challenge(token, it.action, it.target, null) } }
    }
}
