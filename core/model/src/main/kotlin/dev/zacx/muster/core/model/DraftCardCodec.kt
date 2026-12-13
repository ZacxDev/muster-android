package dev.zacx.muster.core.model

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * An officer draft's card, written back to payload v2 so the job that reads
 * its draft (the app's DraftDrawWorker, which may run after the push's
 * process is gone) gets it through the SAME parser as the push itself:
 * `PayloadV2Parser.parse(encode(p))` is `p`. Only a draft card is written —
 * an `attention` ask with a [DraftShow] — and only what the parser reads
 * back: its lines, its tap path, its ask's options, suggestions and Dismiss,
 * and its draft. Anything else is null: nothing to draw later.
 */
object DraftCardCodec {
    fun encode(p: PayloadV2): ByteArray? {
        val ask = p.ask ?: return null
        val draft = p.draft ?: return null
        if (p.type != AskPush.TYPE) return null
        val options = ask.actions.filter { it.kind == AskAction.Kind.OPTION }.mapNotNull { it.answer }
        val suggestions = ask.actions.filter { it.kind == AskAction.Kind.SUGGESTION }.mapNotNull { it.answer }
        val o = buildJsonObject {
            put("v", 2)
            put("type", p.type)
            p.id?.let { put("id", it) }
            p.tag?.let { put("tag", it) }
            put("title", p.title)
            put("body", p.body)
            p.path?.let { put("url", it) }
            if (p.update) put("update", true)
            put(
                "ask",
                buildJsonObject {
                    put("id", ask.id)
                    put("options", JsonArray(options.map { JsonPrimitive(it) }))
                    put("suggestions", JsonArray(suggestions.map { JsonPrimitive(it) }))
                },
            )
            put(
                "actions",
                buildJsonArray {
                    options.indices.forEach { i -> add(action(ActionId.ASK_ANSWER, ask.target) { put("option", i) }) }
                    suggestions.indices.forEach { i -> add(action(ActionId.ASK_ANSWER, ask.target) { put("suggestion", i) }) }
                    ask.actions.firstOrNull { it.kind == AskAction.Kind.DISMISS }?.let { d ->
                        add(action(ActionId.ASK_DISMISS, ask.target) { put("label", d.label) })
                    }
                },
            )
            put(
                "draft",
                buildJsonObject {
                    put("body_sha256", draft.bodySha256)
                    put("media", JsonArray(draft.media.map { JsonPrimitive(it) }))
                },
            )
        }
        return o.toString().encodeToByteArray()
    }

    private fun action(id: ActionId, target: String, more: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject =
        buildJsonObject {
            put("id", id.wire)
            put("target", target)
            more()
        }
}
