package dev.zacx.muster.core.net

import dev.zacx.muster.core.model.ActionId
import dev.zacx.muster.core.model.ShownDraft
import java.security.MessageDigest

/**
 * The exact message a signed device action signs (muster internal/devices
 * Message; docs/design/android.md, "The signed ask actions, as built", step 3):
 *
 *     muster-device-action-v1
 *     <nonce>
 *     <action wire id>
 *     <target>
 *     <lowercase hex sha256 of the text's UTF-8 bytes, or empty for none>
 *
 * joined by "\n", no trailing newline, UTF-8. A Dismiss has no text, so its
 * message ends in "\n" (the empty last line).
 *
 * The app BUILDS this itself and refuses a challenge whose returned `message`
 * differs: the step-up key signs only what the app put in front of the user.
 */
object DeviceActionMessage {
    const val VERSION = "muster-device-action-v1"

    /** The lowercase hex SHA-256 of [text]'s UTF-8 bytes, exactly as sent (no trimming). */
    fun textSha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    fun build(nonce: String, action: ActionId, target: String, textSha256: String?): String =
        listOf(VERSION, nonce, action.wire, target, textSha256.orEmpty()).joinToString("\n")

    /** Versions [shownText] (muster internal/api shownMarker). */
    const val SHOWN_MARKER = "muster-shown-v1"

    /**
     * The text an answer to an officer draft's card signs when it carries
     * what the phone drew ([ShownDraft]; muster internal/api
     * shownAnswerText): the answer, the marker, then the two hashes, one per
     * line, the media's comma-joined in the draft's order:
     *
     *     Approve
     *     muster-shown-v1
     *     body-sha256:<64 hex>
     *     media-sha256:<64 hex>[,<64 hex>…]
     *
     * Its sha256 is the challenge's `text_sha256`, so the step-up key's
     * signature covers the answer AND exactly what was drawn.
     */
    fun shownText(answer: String, shown: ShownDraft): String =
        "$answer\n$SHOWN_MARKER\nbody-sha256:${shown.bodySha256}\nmedia-sha256:${shown.mediaSha256.joinToString(",")}"

    /** The bytes the step-up key signs. */
    fun bytes(nonce: String, action: ActionId, target: String, textSha256: String?): ByteArray =
        build(nonce, action, target, textSha256).toByteArray(Charsets.UTF_8)
}
