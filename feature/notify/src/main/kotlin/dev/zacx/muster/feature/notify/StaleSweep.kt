package dev.zacx.muster.feature.notify

/**
 * The stale-notification sweep's two pure halves (muster docs/push.md, "When
 * a notification is withdrawn"; the browser's worker does the same).
 *
 * A withdrawal is a push like any other and can be lost (both sends of it),
 * which leaves a notification up about an ask or an episode that is already
 * settled. So when the app opens or comes to the front, each paired server is
 * asked which of ITS attention notifications this phone still shows are
 * stale, and exactly those are withdrawn ([AndroidNotifier.sweepStale]).
 *
 * - [ask]: the server tags to ask about. Only this tenant's notifications
 *   (namespaced `<tenant>:attention-…`; the legacy tenant's bare
 *   `attention-…` too, drawn before the upgrade), as the server sent them,
 *   each once, at most [MAX_TAGS] (muster reads no more).
 * - [toWithdraw]: of the server's answer, only the tags that were ASKED about.
 *   A tag the server names that this phone did not ask about is ignored, so
 *   a wrong or hostile answer can never close another notification.
 */
object StaleSweep {
    /** The attention family's prefix: the only tags muster judges. */
    const val ATTENTION = "attention-"

    /** muster's maxStaleTags: one sweep's question names at most this many tags. */
    const val MAX_TAGS = 64

    /** The server tags of [tenant]'s attention notifications among [activeTags] (each once, in order, at most [MAX_TAGS]). */
    fun ask(tenant: NotifyTenant, activeTags: List<String?>): List<String> {
        val prefix = tenant.namespace("")
        val out = LinkedHashSet<String>()
        for (tag in activeTags) {
            if (tag == null) continue
            val server = when {
                tag.startsWith(prefix) -> tag.substring(prefix.length)
                tenant.legacy && tag.startsWith(ATTENTION) -> tag
                else -> continue
            }
            if (server.startsWith(ATTENTION) && server.length > ATTENTION.length) out += server
            if (out.size == MAX_TAGS) break
        }
        return out.toList()
    }

    /** The server tags to withdraw: those in [stale] that were in [asked], each once. */
    fun toWithdraw(asked: List<String>, stale: List<String>): List<String> {
        val askedSet = asked.toSet()
        return stale.filter { it in askedSet }.distinct()
    }
}
