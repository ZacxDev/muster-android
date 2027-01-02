package dev.zacx.muster.core.net

import dev.zacx.muster.core.model.ActionId
import dev.zacx.muster.core.model.PhoneSummaryParser
import dev.zacx.muster.core.model.ShownDraft
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * The client for muster's device tier, `/api/device/...` (muster
 * docs/auth.md, "Paired devices"; internal/api/devices.go).
 *
 * - `POST /api/device/pair` takes no credential: the pairing code is the
 *   authority.
 * - Every other route takes the device credential as `Authorization: Bearer
 *   mdv_…` and nothing else.
 *
 * Redirects are NOT followed: the credential goes to the origin the user
 * entered and nowhere else, and a 3xx is an error.
 */
class DeviceApi(
    origin: String,
    client: OkHttpClient = defaultClient(),
) {
    private val base: HttpUrl = requireNotNull(origin.toHttpUrlOrNull()) { "not a URL" }
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false).build()

    // --- pairing --------------------------------------------------------------

    @Serializable
    data class PairRequest(
        val code: String,
        val name: String,
        @SerialName("app_version") val appVersion: String,
        // All three present, or all three absent (a read-only phone).
        @SerialName("stepup_pubkey") val stepUpPubkey: String? = null,
        @SerialName("stepup_key_type") val stepUpKeyType: String? = null,
        @SerialName("stepup_key_level") val stepUpKeyLevel: String? = null,
    )

    @Serializable
    data class PairedDevice(
        val id: Long,
        val name: String = "",
        @SerialName("stepup_key") val stepUpKey: Boolean = false,
        @SerialName("stepup_key_type") val stepUpKeyType: String = "",
        @SerialName("stepup_key_level") val stepUpKeyLevel: String = "",
    )

    @Serializable
    private data class PairResponse(val token: String, val device: PairedDevice)

    sealed interface PairResult {
        data class Paired(val token: String, val device: PairedDevice) : PairResult

        /** 403: the step-up key's type or level is refused. The code is NOT spent. */
        data class KeyRefused(val message: String) : PairResult

        /**
         * 403 `stepup_proof_required`: muster pairs a step-up key only after a
         * fresh proof on the account (a passkey or an already paired phone).
         * The code is NOT spent. Not a refusal of THIS key: pairing read-only
         * instead would be wrong.
         */
        data class ProofRequired(val message: String) : PairResult

        /** 401: the code is unknown, used, expired, or its session ended. */
        data class BadCode(val message: String) : PairResult

        /** 400: the request was malformed (a bug, or a label muster refuses). */
        data class Invalid(val message: String) : PairResult

        /** 409: the account has its maximum number of phones. */
        data class TooMany(val message: String) : PairResult

        data object Throttled : PairResult

        data class Failed(val message: String) : PairResult
    }

    fun pair(req: PairRequest): PairResult {
        val body = json.encodeToString(PairRequest.serializer(), req).toRequestBody(JSON)
        val call = Request.Builder().url(url("api/device/pair")).post(body).build()
        return try {
            http.newCall(call).execute().use { r ->
                val text = r.body.string()
                when (r.code) {
                    201 -> {
                        val p = runCatching { json.decodeFromString(PairResponse.serializer(), text) }.getOrNull()
                        if (p == null || !CredentialShape.ok(p.token)) PairResult.Failed("muster answered with no usable credential")
                        else PairResult.Paired(p.token, p.device)
                    }
                    400 -> PairResult.Invalid(errorOf(text))
                    401 -> PairResult.BadCode(errorOf(text))
                    403 -> if (codeOf(text) == STEPUP_PROOF_REQUIRED) PairResult.ProofRequired(errorOf(text)) else PairResult.KeyRefused(errorOf(text))
                    409 -> PairResult.TooMany(errorOf(text))
                    429 -> PairResult.Throttled
                    else -> PairResult.Failed("muster answered ${r.code}")
                }
            }
        } catch (e: IOException) {
            PairResult.Failed("muster could not be reached")
        }
    }

    // --- the web shell's sign-in origins ---------------------------------------

    @Serializable
    private data class WebInfo(@SerialName("sso_origins") val ssoOrigins: List<String> = emptyList())

    sealed interface WebOrigins {
        /** muster answered: these are the origins its sign-in passes through (possibly none). */
        data class Advertised(val ssoOrigins: List<String>) : WebOrigins

        /** 404: a muster that predates the route. The caller keeps what it stored (none, for a new server). */
        data object NotOffered : WebOrigins

        /** No usable answer (network, a 3xx, a 5xx, a body that is not the shape). Keep what is stored. */
        data class Failed(val message: String) : WebOrigins
    }

    /**
     * `GET /api/device/web`: the sign-in origins an SSO gate in front of this
     * muster sends a browser through. It takes NO credential, because it is
     * read before the first sign-in (and so before pairing): the WebView must
     * know them before it loads muster's first page. The edge must therefore
     * leave `/api/device/` ungated, which muster's device tier needs anyway.
     * The answer is a list of strings only; [Advertised] carries them as
     * sent, and the shell's OriginPolicy keeps only bare `https` origins.
     */
    fun webOrigins(): WebOrigins {
        val call = Request.Builder().url(url("api/device/web")).get().build()
        return try {
            http.newCall(call).execute().use { r ->
                when (r.code) {
                    200 -> runCatching { json.decodeFromString(WebInfo.serializer(), r.body.string()) }.getOrNull()
                        ?.let { WebOrigins.Advertised(it.ssoOrigins.take(MAX_ADVERTISED).map { o -> o.take(300) }) }
                        ?: WebOrigins.Failed("muster's answer could not be read")
                    404 -> WebOrigins.NotOffered
                    else -> WebOrigins.Failed("muster answered ${r.code}")
                }
            }
        } catch (e: IOException) {
            WebOrigins.Failed("muster could not be reached")
        }
    }

    // --- the device tier --------------------------------------------------------

    @Serializable
    data class Config(
        @SerialName("server_version") val serverVersion: String = "",
        val push: PushConfig = PushConfig(),
        val pairing: PairingPolicy = PairingPolicy(),
        val features: Features = Features(),
    )

    @Serializable
    data class PushConfig(
        val served: Boolean = false,
        @SerialName("vapid_public_key") val vapidPublicKey: String = "",
        val hosts: List<String> = emptyList(),
    )

    @Serializable
    data class PairingPolicy(@SerialName("pin_keys_allowed") val pinKeysAllowed: Boolean = false)

    @Serializable
    data class Features(
        val push: Boolean = false,
        val actions: Boolean = false,
        val bubbles: Boolean = false,
        /** It serves the summary ([state]). */
        val state: Boolean = false,
        /** It takes a signed message to the chief ([ActionId.CHIEF_MESSAGE]). */
        @SerialName("chief_message") val chiefMessage: Boolean = false,
    )

    sealed interface Result<out T> {
        data class Ok<T>(val value: T) : Result<T>

        /**
         * 401 with muster's device refusal body: the credential was refused
         * (removed, disabled, signed out). Unpair locally.
         */
        data object Revoked : Result<Nothing>

        /**
         * Any other answer. [code] is muster's machine-readable refusal code
         * (`challenge_expired`, `not_open`, …) when the body carries one, else "".
         */
        data class Failed(val status: Int, val message: String, val code: String = "") : Result<Nothing>
    }

    fun config(token: String): Result<Config> = call(token, Request.Builder().url(url("api/device/config")).get()) {
        json.decodeFromString(Config.serializer(), it)
    }

    /**
     * A push registration. [capabilities] is what this app can show (muster
     * internal/push Caps): muster offers a draft's Approve with its image and
     * whole text only to a phone that says it draws them. ⚠ NO DEFAULT: this
     * Json does not encode a property equal to its default, so a defaulted
     * list would never reach muster.
     */
    @Serializable
    data class PushRegistration(
        val endpoint: String,
        val p256dh: String,
        val auth: String,
        val capabilities: List<String>,
    )

    /** Registers this phone's UnifiedPush endpoint. muster sends it a test push first. */
    fun putPush(token: String, reg: PushRegistration): Result<Unit> = call(
        token,
        Request.Builder().url(url("api/device/push"))
            .put(json.encodeToString(PushRegistration.serializer(), reg).toRequestBody(JSON)),
    ) { }

    fun deletePush(token: String): Result<Unit> =
        call(token, Request.Builder().url(url("api/device/push")).delete()) { }

    @Serializable
    private data class StaleTagsRequest(val tags: List<String>)

    @Serializable
    private data class StaleTagsResponse(val stale: List<String>)

    /**
     * `POST /api/device/push/stale-tags` (muster internal/api/push_sweep.go):
     * of the server [tags] (`attention-…`, as muster sent them) of the
     * notifications this phone shows, the ones about an item that is no longer
     * open, judged under this phone's owner. An answer with no `stale` list is
     * a failure, never "none are stale" or "all are".
     */
    fun staleTags(token: String, tags: List<String>): Result<List<String>> {
        val body = json.encodeToString(StaleTagsRequest.serializer(), StaleTagsRequest(tags))
        return call(token, Request.Builder().url(url("api/device/push/stale-tags")).post(body.toRequestBody(JSON))) {
            json.decodeFromString(StaleTagsResponse.serializer(), it).stale
        }
    }

    // --- the summary ------------------------------------------------------------

    /** The answer to one read of the summary. */
    sealed interface StateResult {
        /** The body as sent (PhoneSummaryParser reads it), and the ETag to send next time. */
        data class Fresh(val body: String, val etag: String?) : StateResult

        /** 304: what the phone holds under the ETag it sent is still right. */
        data object Unchanged : StateResult

        /** 404: a muster without the route. */
        data object NotServed : StateResult

        /** muster ended this pairing. */
        data object Revoked : StateResult

        /** 429: ask again in [afterMs] (muster's Retry-After; a minute when it does not say). */
        data class Busy(val afterMs: Long) : StateResult

        data class Failed(val status: Int, val message: String) : StateResult
    }

    /**
     * `GET /api/device/state`: the short summary the home screen widget draws,
     * with the parts that are asked for by name ([PhoneSummaryParser.INCLUDE];
     * an older server ignores that), under this phone's owner. Read only. [etag] is the one the last body
     * came with. A body over [MAX_STATE] bytes is a failure, never cut.
     */
    fun state(token: String, etag: String?): StateResult {
        require(CredentialShape.ok(token)) { "not a device credential" }
        val req = Request.Builder().url(url("api/device/state").newBuilder().encodedQuery("include=" + PhoneSummaryParser.INCLUDE).build()).get().header("Authorization", "Bearer $token")
            .apply { if (etag != null) header("If-None-Match", etag) }.build()
        return try {
            http.newCall(req).execute().use { r ->
                if (r.code == 304) {
                    return@use if (etag != null) StateResult.Unchanged else StateResult.Failed(304, "muster answered 304 to no question")
                }
                val src = r.body.source()
                val buf = okio.Buffer()
                while (buf.size <= MAX_STATE && src.read(buf, 8192) != -1L) Unit
                if (buf.size > MAX_STATE) return@use StateResult.Failed(r.code, "muster's answer is too large")
                val text = buf.readUtf8()
                when {
                    r.code == 200 -> StateResult.Fresh(text, r.header("ETag")?.takeIf { it.length <= 200 })
                    // Only muster's own refusal ends the pairing (see [answer]).
                    r.code == 401 && errorOf(text) == DEVICE_TOKEN_REFUSAL -> StateResult.Revoked
                    r.code == 404 -> StateResult.NotServed
                    r.code == 429 -> StateResult.Busy((r.header("Retry-After")?.trim()?.toLongOrNull()?.coerceIn(1, 900) ?: 60) * 1000)
                    else -> StateResult.Failed(r.code, "muster answered ${r.code}")
                }
            }
        } catch (e: IOException) {
            StateResult.Failed(0, "muster could not be reached")
        }
    }

    /** Unpairs this phone: muster deletes the device row and its push registration. */
    fun unpair(token: String): Result<Unit> =
        call(token, Request.Builder().url(url("api/device")).delete()) { }

    // --- signed actions -----------------------------------------------------------

    @Serializable
    private data class ChallengeRequest(
        val action: String,
        val target: String,
        @SerialName("text_sha256") val textSha256: String? = null,
    )

    /**
     * A one-time challenge (single use, 2 minutes). [message] is what muster
     * says to sign. [confirms] is present only for a step-up confirmation
     * card (muster docs/mirroring.md, "Confirming a card from its
     * notification"): the card's own text, which the prompt shows so the user
     * sees what a Confirm or Refuse decides. Display only: it is never signed.
     */
    @Serializable
    data class Challenge(
        val nonce: String,
        @SerialName("expires_in") val expiresIn: Int = 0,
        val message: String = "",
        val confirms: String? = null,
    )

    /**
     * `POST /api/device/challenge`: a challenge bound to [action], [target]
     * and, for an answer, the sha256 of its exact text
     * ([DeviceActionMessage.textSha256]).
     */
    fun challenge(token: String, action: ActionId, target: String, textSha256: String?): Result<Challenge> {
        requireSignedAsk(action, target)
        val body = json.encodeToString(ChallengeRequest.serializer(), ChallengeRequest(action.wire, target, textSha256))
        return call(token, Request.Builder().url(url("api/device/challenge")).post(body.toRequestBody(JSON))) {
            json.decodeFromString(Challenge.serializer(), it)
        }
    }

    @Serializable
    private data class Shown(
        @SerialName("body_sha256") val bodySha256: String,
        @SerialName("media_sha256") val mediaSha256: List<String>,
    )

    @Serializable
    private data class ActionRequest(
        val nonce: String,
        val signature: String,
        val answer: String? = null,
        val shown: Shown? = null,
        /** A message to the chief: its exact text, which the signature covers. */
        val text: String? = null,
    )

    /**
     * The signed action (an ask's, or a connector request's Approve or
     * Deny): `POST` [action]'s fixed route ([ActionId.route], `{id}` =
     * [target]) with the challenge's nonce, the base64 DER signature and,
     * for an answer, the exact answer text.
     */
    fun askAction(
        token: String,
        action: ActionId,
        target: String,
        nonce: String,
        signature: String,
        answer: String?,
        shown: ShownDraft? = null,
    ): Result<Unit> {
        requireSignedAsk(action, target)
        require((action in AskRequest.WITH_TEXT) == (answer != null)) { "an answer or a message carries its text; a dismiss or a decision none" }
        require(shown == null || action == ActionId.ASK_ANSWER) { "only an answer carries what the phone drew" }
        val req = if (action == ActionId.CHIEF_MESSAGE) {
            ActionRequest(nonce, signature, text = answer)
        } else {
            ActionRequest(nonce, signature, answer, shown?.let { Shown(it.bodySha256, it.mediaSha256) })
        }
        val body = json.encodeToString(ActionRequest.serializer(), req)
        val path = action.route.removePrefix("/").replace("{id}", target)
        return call(token, Request.Builder().url(url(path)).post(body.toRequestBody(JSON))) { }
    }

    // --- an officer draft's card, as this phone draws it --------------------------

    /** One medium of a card's draft: its sha256, its type and size, as muster states them. */
    @Serializable
    data class DecisionMedium(
        val sha256: String,
        @SerialName("content_type") val contentType: String = "",
        val size: Long = 0,
    )

    /** A card's draft, whole (muster `GET /api/device/decisions/{id}`). */
    @Serializable
    data class DecisionDraft(
        val id: Long,
        val body: String,
        @SerialName("body_sha256") val bodySha256: String,
        val media: List<DecisionMedium> = emptyList(),
    )

    /**
     * `GET /api/device/decisions/{id}`: the draft of phone decision card [askId]
     * — its whole text and its media — read through the card, under this
     * phone's owner. Refused (409) once the card is decided or the draft
     * changed: the caller then offers no button.
     */
    fun decision(token: String, askId: String): Result<DecisionDraft> {
        require(ASK_TARGET.matches(askId)) { "a card's id: decimal, no leading zeros" }
        return call(token, Request.Builder().url(url("api/device/decisions/$askId")).get()) {
            json.decodeFromString(DecisionDraft.serializer(), it)
        }
    }

    /**
     * `GET /api/device/decisions/{id}/media/{sha256}`: one image of card
     * [askId]'s draft, at most [maxBytes] (a larger body is a failure, never
     * cut). The caller hashes what it gets before it draws it.
     */
    fun decisionMedia(token: String, askId: String, sha256: String, maxBytes: Int): Result<ByteArray> {
        require(ASK_TARGET.matches(askId)) { "a card's id: decimal, no leading zeros" }
        require(SHA256_HEX.matches(sha256)) { "a medium's sha256: 64 lowercase hex" }
        require(CredentialShape.ok(token)) { "not a device credential" }
        val req = Request.Builder().url(url("api/device/decisions/$askId/media/$sha256")).get()
            .header("Authorization", "Bearer $token").build()
        return try {
            http.newCall(req).execute().use { r ->
                if (r.code != 200) {
                    // A refusal (the card decided, the draft changed) or a
                    // revoked credential: either way, nothing to draw.
                    val text = r.body.string()
                    return@use Result.Failed(r.code, errorOf(text).ifEmpty { "muster answered ${r.code}" }, codeOf(text))
                }
                val src = r.body.source()
                val buf = okio.Buffer()
                while (buf.size <= maxBytes && src.read(buf, 8192) != -1L) Unit
                if (buf.size > maxBytes) Result.Failed(r.code, "the image is larger than this phone draws") else Result.Ok(buf.readByteArray())
            }
        } catch (e: IOException) {
            Result.Failed(0, "muster could not be reached")
        }
    }

    private fun requireSignedAsk(action: ActionId, target: String) {
        require(action in AskRequest.SIGNED) { "muster routes only the ask's and the connector request's signed actions" }
        if (action == ActionId.CHIEF_MESSAGE) {
            require(target == ActionId.CHIEF_TARGET) { "a message to the chief names the chief" }
        } else {
            require(ASK_TARGET.matches(target)) { "an ask's or a request's id: decimal, no leading zeros" }
        }
    }

    private fun <T> call(token: String, b: Request.Builder, parse: (String) -> T): Result<T> {
        require(CredentialShape.ok(token)) { "not a device credential" }
        val req = b.header("Authorization", "Bearer $token").build()
        return try {
            http.newCall(req).execute().use { r -> answer(r, parse) }
        } catch (e: IOException) {
            Result.Failed(0, "muster could not be reached")
        }
    }

    private fun <T> answer(r: Response, parse: (String) -> T): Result<T> {
        val text = r.body.string()
        return when {
            // 🔴 Only muster's own refusal ends the pairing. A bare 401, or
            // one from a proxy or an edge in front of muster, is an error:
            // forgetting the credential on it would unpair the phone for a
            // fault that is not muster's answer.
            r.code == 401 && errorOf(text) == DEVICE_TOKEN_REFUSAL -> Result.Revoked
            r.code in 200..299 -> runCatching { Result.Ok(parse(text)) }
                .getOrElse { Result.Failed(r.code, "muster's answer could not be read") }
            else -> Result.Failed(r.code, errorOf(text).ifEmpty { "muster answered ${r.code}" }, codeOf(text))
        }
    }

    private fun url(path: String): HttpUrl = base.newBuilder().encodedPath("/$path").query(null).fragment(null).build()

    private fun errorOf(text: String): String =
        runCatching { json.decodeFromString(ErrorBody.serializer(), text).error }.getOrDefault("").take(300)

    private fun codeOf(text: String): String =
        runCatching { json.decodeFromString(ErrorBody.serializer(), text).code }.getOrDefault("").take(64)

    @Serializable
    private data class ErrorBody(val error: String = "", val code: String = "")

    companion object {
        /** muster's internal/api DeviceTokenRefusal, exactly. */
        const val DEVICE_TOKEN_REFUSAL = "this route takes a paired device credential (mdv_…)"

        /** muster's 403 code on POST /api/device/pair for a step-up key without a fresh proof. */
        const val STEPUP_PROOF_REQUIRED = "stepup_proof_required"

        /** More advertised origins than this are not read (the shell keeps at most 8). */
        private const val MAX_ADVERTISED = 16

        /** The largest summary read: 10 questions, 30 agents and the chief's work and pages fit many times over. */
        const val MAX_STATE = 128 * 1024

        private val JSON = "application/json".toMediaType()
        private val ASK_TARGET = Regex("^[1-9][0-9]{0,18}$")
        private val SHA256_HEX = Regex("^[0-9a-f]{64}$")
        private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}

/** The shapes muster mints: a prefix and 32 random bytes as base64url, no padding. */
object CredentialShape {
    private val token = Regex("^mdv_[A-Za-z0-9_-]{43}$")
    private val code = Regex("^mdp_[A-Za-z0-9_-]{43}$")

    fun ok(s: String): Boolean = token.matches(s)

    fun codeOk(s: String): Boolean = code.matches(s)
}
