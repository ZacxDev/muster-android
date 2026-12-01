package dev.zacx.muster.core.model

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A connector request's Approve and Deny, as payload v2 carries them (muster
 * docs/design/android.md, "The signed connector actions, as built"):
 *
 *     {"v":2,"type":"connector","id":"17","tag":"connector-17", …,
 *      "actions":[{"id":"connector_approve","label":"Approve","target":"17"},
 *                 {"id":"connector_deny","label":"Deny","target":"17"}]}
 *
 * Each becomes a [AskAction.Kind.DECISION] with no text. Anything else is
 * dropped, never guessed at: an id that is not one of the two, a target that
 * is not the push's own decimal `id`, an action that names a chip (`option`,
 * `suggestion`) or an inline reply (`input`), or a second action with the same
 * id. No push `id`, or nothing left: null (no buttons; the notification still
 * shows and still opens the request's card).
 */
internal object ConnectorPushParser {
    /** The payload type a connector request's push carries. */
    const val TYPE = "connector"

    private val decimal = Regex("^[1-9][0-9]{0,18}$")

    fun parse(pushId: String?, actionsElement: JsonElement?): AskPush? {
        val id = pushId?.takeIf { decimal.matches(it) } ?: return null
        val out = mutableListOf<AskAction>()
        for (e in actionsElement as? JsonArray ?: return null) {
            val a = action(e as? JsonObject ?: continue, id) ?: continue
            if (out.none { it.action == a.action }) out += a
        }
        if (out.isEmpty()) return null
        return AskPush(id.toLong(), out)
    }

    private fun action(o: JsonObject, id: String): AskAction? {
        val wire = str(o, "id") ?: return null
        val target = str(o, "target") ?: return null
        // A button acts on the request this notification shows, and no other.
        if (target != id) return null
        // A decision carries no text: anything that would name one is malformed.
        if (o.containsKey("option") || o.containsKey("suggestion") || o.containsKey("input")) return null
        val label = str(o, "label")?.trim()?.takeIf { it.isNotEmpty() }?.let { PayloadV2Parser.cut(it, AskPush.MAX_LABEL) }
        return when (val action = ActionId.fromWire(wire)) {
            ActionId.CONNECTOR_APPROVE -> AskAction(action, target, label ?: "Approve", null, AskAction.Kind.DECISION)
            ActionId.CONNECTOR_DENY -> AskAction(action, target, label ?: "Deny", null, AskAction.Kind.DECISION)
            // Only a connector request's two ids are offered on its push.
            else -> null
        }
    }

    private fun str(o: JsonObject, key: String): String? =
        (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
}
