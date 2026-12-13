package dev.zacx.muster.core.net

import dev.zacx.muster.core.model.DraftShow
import dev.zacx.muster.core.model.ShownDraft
import java.security.MessageDigest

/**
 * An officer draft's card's draft, read through the card and CHECKED against
 * the push ([DraftShow]): its whole text and its image's bytes, each of which
 * hashed to the push's sha256 on this phone. [shown] is those hashes: what
 * the card's buttons carry, and the step-up key signs, once the notification
 * draws [body] and [images].
 */
class FetchedDraft(val body: String, val images: List<ByteArray>, val shown: ShownDraft)

/**
 * Reads card [askId]'s draft and checks it (muster docs/push.md, "Buttons on
 * the phone"). Null — so no button, the tap opens the card — when anything
 * does not hold:
 *
 * - muster refused or could not be reached (the card decided, the draft
 *   changed since its push, the phone offline);
 * - the push names more images than this app draws ([DraftShow.MAX_IMAGES]);
 * - the text's sha256 (computed HERE, over the text received) is not the
 *   push's, or the media muster lists are not the push's, in order, or one is
 *   not an image this app draws;
 * - an image's bytes (at most [MAX_IMAGE_BYTES]) do not hash to its sha256.
 *
 * Blocking: call it off the main thread.
 */
object DraftFetch {
    /** muster's largest outbound image (internal/plugins MaxImageBytes). */
    const val MAX_IMAGE_BYTES = 5 shl 20

    /** The image types muster serves a phone (internal/api phoneImageTypes). */
    val IMAGE_TYPES = setOf("image/jpeg", "image/png", "image/webp")

    fun fetch(api: DeviceApi, token: String, askId: Long, draft: DraftShow): FetchedDraft? {
        if (draft.media.size > DraftShow.MAX_IMAGES) return null
        val id = askId.toString()
        val d = (runCatching { api.decision(token, id) }.getOrNull() as? DeviceApi.Result.Ok)?.value ?: return null
        if (d.id != askId || sha256(d.body.toByteArray(Charsets.UTF_8)) != draft.bodySha256 || d.bodySha256 != draft.bodySha256) return null
        if (d.media.map { it.sha256 } != draft.media || d.media.any { it.contentType !in IMAGE_TYPES }) return null
        val images = draft.media.map { sum ->
            val r = runCatching { api.decisionMedia(token, id, sum, MAX_IMAGE_BYTES) }.getOrNull()
            val bytes = (r as? DeviceApi.Result.Ok)?.value ?: return null
            if (sha256(bytes) != sum) return null
            bytes
        }
        return FetchedDraft(d.body, images, draft.asShown())
    }

    internal fun sha256(b: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
}
