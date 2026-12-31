package dev.zacx.muster.core.model

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * An officer draft's phone decision card, for a phone that advertised
 * [PushCapabilities.DRAFT_MEDIA] (muster docs/push.md, "Buttons on the
 * phone"): payload v2's `draft`, beside the card's `ask`.
 *
 *     "draft": {"body_sha256": "<64 hex>", "media": ["<64 hex>", …]}
 *
 * The draft's text and image are NOT in the push (they would not fit one
 * record). The app reads them through the card (muster
 * `GET /api/device/decisions/{ask id}` and `…/media/{sha256}`), checks each
 * against these hashes, and draws them; only then does it offer the card's
 * buttons, each carrying the hashes it drew ([ShownDraft]) for the step-up
 * key to sign. A draft it could not read, check or draw gets no button: the
 * tap opens the card to review it.
 */
data class DraftShow(
    /** The lowercase hex sha256 of the draft's text's UTF-8 bytes. */
    val bodySha256: String,
    /** Each medium's sha256, in the draft's order. */
    val media: List<String>,
) {
    /** What the phone signs it drew when it drew exactly this. */
    fun asShown(): ShownDraft = ShownDraft(bodySha256, media)

    companion object {
        /** The most media a card names; muster files one only for a draft with at most one image. */
        const val MAX_MEDIA = 10

        /** The most images this app draws in a draft's notification. */
        const val MAX_IMAGES = 1
    }
}

/**
 * What the phone drew of a draft, as it hashed it, sent with an answer to its
 * card (the signed answer's `shown`): the step-up key signs it together with
 * the answer (core/net DeviceActionMessage.shownText), so the signature
 * covers exactly what was on the screen.
 */
data class ShownDraft(val bodySha256: String, val mediaSha256: List<String>)

/** The capabilities this app advertises with its push registration (muster internal/push Caps). */
object PushCapabilities {
    /** It draws an officer draft's one image and whole text, and signs their hashes ([DraftShow]). */
    const val DRAFT_MEDIA = "draft_media"

    /**
     * It has a home screen widget placed, and re-reads the summary on the
     * silent `status` push. Advertised only while a widget is placed.
     */
    const val STATUS = "status-v1"

    /** What this build always advertises, sorted. A change re-registers the push endpoint. */
    val ADVERTISED: List<String> = listOf(DRAFT_MEDIA)

    /**
     * What this phone advertises to a server now: [STATUS] too, while a widget
     * shows it ([widgetPlaced]) and it serves the summary ([stateServed]). An
     * older server drops the name without a word, and the phone would go on
     * believing that it was taken.
     */
    fun advertised(widgetPlaced: Boolean, stateServed: Boolean): List<String> = if (widgetPlaced && stateServed) ADVERTISED + STATUS else ADVERTISED
}

/** Parses payload v2's `draft`. Anything malformed is null: no draft, so no button that needs one. */
internal object DraftShowParser {
    private val hex = Regex("^[0-9a-f]{64}$")

    fun parse(e: JsonElement?): DraftShow? {
        val o = e as? JsonObject ?: return null
        val body = (o["body_sha256"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        if (!hex.matches(body)) return null
        val arr = o["media"] as? JsonArray ?: return null
        if (arr.size > DraftShow.MAX_MEDIA) return null
        val media = arr.map { m ->
            (m as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { hex.matches(it) } ?: return null
        }
        return DraftShow(body, media)
    }
}

/**
 * The buttons a card's notification draws, given what the phone drew of its
 * draft. A push with no `draft` is today's card: its buttons as sent. A
 * draft card's buttons appear only once [drawn] is exactly the draft the push
 * names (its text and every medium checked against the hashes), and each then carries [drawn] to be
 * signed. Not drawn yet, or not drawn whole: no button at all — never a
 * Reject alone — and the tap opens the card.
 */
object DraftButtons {
    fun of(ask: AskPush, draft: DraftShow?, drawn: ShownDraft?): List<AskAction> {
        val buttons = ask.buttons()
        if (draft == null) return buttons
        // How many images may be drawn is DraftFetch's one check (it reads
        // nothing for more), so a [drawn] here is never of more.
        if (drawn == null || drawn != draft.asShown()) return emptyList()
        return buttons.map { if (it.action == ActionId.ASK_ANSWER) it.copy(shown = drawn) else it }
    }
}
