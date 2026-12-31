package dev.zacx.muster.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.time.Instant

/**
 * The short, read-only summary a paired phone may read (muster
 * `GET /api/device/state`): counts, the most urgent questions and what state
 * each agent is in. Never a chat. What the home screen widget draws.
 */
data class PhoneSummary(
    /** When the server made it, by the server's clock. */
    val asOf: Instant?,
    /** This phone is set to numbers only: no names and no lines, just counts. */
    val numbersOnly: Boolean,
    /** Something could not be read; what is missing is null, never 0. */
    val partial: Boolean,
    val counts: Counts,
    val decisions: List<Decision>,
    val agents: List<Agent>,
    val chief: Chief?,
    val links: Links = Links(),
) {
    /** 🔴 null is "not known" (a read failed, or the feature is off). It is never drawn as 0. */
    data class Counts(val needsYou: Int?, val working: Int?, val finished: Int?, val quiet: Int?)

    data class Decision(
        val id: String,
        val who: String,
        val line: String,
        val since: Instant?,
        /** A path on this server ([MusterPath]); null opens its home page. */
        val path: String?,
        /** The one single-choice question this phone may answer, or null: open it instead. */
        val answer: Answer?,
        /** Why the agent asks, in its own words, or null: it gave no reason. */
        val context: String? = null,
    )

    data class Answer(val ask: Long, val options: List<String>)

    enum class AgentState { WORKING, QUIET, FINISHED }

    data class Agent(val id: String, val name: String, val state: AgentState, val since: Instant?, val path: String?)

    /** This server's pages behind the numbers; null: it did not say. */
    data class Links(val needsYou: String? = null, val working: String? = null, val finished: String? = null, val settings: String? = null)

    data class Chief(val unread: Int?, val path: String?)
}

/** What one body of `GET /api/device/state` is. */
sealed interface ParsedSummary {
    data class Ok(val summary: PhoneSummary) : ParsedSummary

    /** A `v` this app does not know: the app has to be updated. */
    data object AppTooOld : ParsedSummary

    /** Not the shape at all. */
    data object Unreadable : ParsedSummary
}

/**
 * Reads the summary. Lenient about what is added (unknown fields and agent
 * states are ignored), strict about what is shown: a count that is not a
 * non-negative number is null, a path that is not a muster path (or is an
 * upload's) is null, and an `answer` that is not exactly what the contract
 * allows is dropped, so the widget opens the question instead.
 */
object PhoneSummaryParser {
    const val VERSION = 1
    const val MAX_DECISIONS = 10
    const val MAX_AGENTS = 30
    const val MAX_LINE = 140
    const val MAX_NAME = 100
    const val MAX_CONTEXT = 280
    const val MAX_OPTIONS = 4
    const val MAX_OPTION = 40

    private val json = Json { isLenient = false }

    fun parse(text: String): ParsedSummary {
        val o = try {
            json.parseToJsonElement(text) as? JsonObject
        } catch (e: IllegalArgumentException) {
            null
        } ?: return ParsedSummary.Unreadable
        val v = int(o["v"]) ?: return ParsedSummary.Unreadable
        if (v != VERSION) return ParsedSummary.AppTooOld
        val c = o["counts"] as? JsonObject ?: return ParsedSummary.Unreadable
        val numbers = str(o["detail"]) == "numbers"
        return ParsedSummary.Ok(
            PhoneSummary(
                asOf = time(o["as_of"]),
                numbersOnly = numbers,
                partial = (o["partial"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == true,
                counts = PhoneSummary.Counts(count(c["needs_you"]), count(c["working"]), count(c["finished"]), count(c["quiet"])),
                decisions = if (numbers) emptyList() else list(o["decisions"]).mapNotNull(::decision).take(MAX_DECISIONS),
                agents = if (numbers) emptyList() else list(o["agents"]).mapNotNull(::agent).take(MAX_AGENTS),
                chief = (o["chief"] as? JsonObject)?.let { PhoneSummary.Chief(count(it["unread"]), path(it["path"])) },
                links = (o["links"] as? JsonObject)?.let {
                    PhoneSummary.Links(path(it["needs_you"]), path(it["working"]), path(it["finished"]), path(it["settings"]))
                } ?: PhoneSummary.Links(),
            ),
        )
    }

    private fun decision(e: JsonElement): PhoneSummary.Decision? {
        val o = e as? JsonObject ?: return null
        val id = str(o["id"])?.takeIf { it.isNotBlank() } ?: return null
        val raw = str(o["line"])?.trim().orEmpty()
        val who = PayloadV2Parser.cut(str(o["who"])?.trim().orEmpty(), MAX_NAME)
        if (raw.isEmpty() && who.isEmpty()) return null
        val line = PayloadV2Parser.cut(raw, MAX_LINE)
        val given = o["context"]?.takeIf { it !is JsonNull }
        val reason = str(given)?.trim()
        val context = reason?.takeIf { it.isNotEmpty() }?.let { PayloadV2Parser.cut(it, MAX_CONTEXT) }
        // 🔴 A question this app had to cut, or a reason it had to cut or could
        // not read, is not all there is to know: no buttons under it.
        val all = raw.isNotEmpty() && line == raw && (given == null || (reason != null && context.orEmpty() == reason))
        // 🔴 And none under words that may not read as they are: what cannot be
        // seen, or turns the order of the letters round, can make one question
        // or answer look like another. (An emoji joined of several is one of
        // those too; it is then opened, which is no loss.)
        val answer = if (all && readsAsItIs(raw) && readsAsItIs(context.orEmpty())) answer(o["answer"])?.takeIf { it.options.all(::readsAsItIs) } else null
        return PhoneSummary.Decision(id, who, line, time(o["since"]), path(o["path"]), answer, context)
    }

    private fun answer(e: JsonElement?): PhoneSummary.Answer? {
        val o = e as? JsonObject ?: return null
        val ask = (o["ask"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it > 0 } ?: return null
        val raw = list(o["options"])
        // The exact text is what gets signed and sent: never trimmed, cut or guessed.
        val options = raw.mapNotNull { x -> str(x)?.takeIf { it.isNotBlank() && it.codePointCount(0, it.length) <= MAX_OPTION } }
        if (options.isEmpty() || options.size != raw.size || options.size > MAX_OPTIONS || options.toSet().size != options.size) return null
        return PhoneSummary.Answer(ask, options)
    }

    /** Nothing in [s] is invisible, changes the direction of writing, or has no meaning here. */
    internal fun readsAsItIs(s: String): Boolean = s.codePoints().allMatch { c ->
        when (Character.getType(c).toByte()) {
            Character.CONTROL, Character.FORMAT, Character.PRIVATE_USE, Character.SURROGATE, Character.UNASSIGNED,
            Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR,
            -> false
            else -> c !in BLANK && c !in 0xFE00..0xFE0F && c !in 0xE0100..0xE01EF
        }
    }

    /** Letters and marks that draw nothing: the grapheme joiner, the Hangul and Khmer fillers, the empty Braille cell. */
    private val BLANK = setOf(0x034F, 0x115F, 0x1160, 0x17B4, 0x17B5, 0x180B, 0x180C, 0x180D, 0x180F, 0x2800, 0x3164, 0xFFA0)

    private fun agent(e: JsonElement): PhoneSummary.Agent? {
        val o = e as? JsonObject ?: return null
        val name = str(o["name"])?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val state = when (str(o["state"])) {
            "working" -> PhoneSummary.AgentState.WORKING
            "quiet" -> PhoneSummary.AgentState.QUIET
            "finished" -> PhoneSummary.AgentState.FINISHED
            else -> return null
        }
        return PhoneSummary.Agent(str(o["id"]).orEmpty(), PayloadV2Parser.cut(name, MAX_NAME), state, time(o["since"]), path(o["path"]))
    }

    private fun path(e: JsonElement?): String? = MusterPath.parse(str(e))?.takeIf { !AttachmentGate.isUploadRoute(it) }

    private fun count(e: JsonElement?): Int? = int(e)?.takeIf { it >= 0 }

    private fun int(e: JsonElement?): Int? = (e as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull

    private fun str(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun list(e: JsonElement?): List<JsonElement> = e as? JsonArray ?: emptyList()

    private fun time(e: JsonElement?): Instant? = str(e)?.let { runCatching { Instant.parse(it) }.getOrNull() }
}
