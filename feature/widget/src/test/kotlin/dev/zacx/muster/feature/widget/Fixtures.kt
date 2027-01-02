package dev.zacx.muster.feature.widget

import android.app.Application
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import dev.zacx.muster.core.auth.Aead
import dev.zacx.muster.core.auth.AesGcmAead
import dev.zacx.muster.core.auth.DeviceRecord
import dev.zacx.muster.core.auth.TenantRecord
import dev.zacx.muster.core.auth.TenantRepository
import dev.zacx.muster.core.auth.Tenants
import dev.zacx.muster.core.auth.TenantsFile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.robolectric.Shadows.shadowOf
import javax.crypto.spec.SecretKeySpec

internal const val NOW = 1_767_623_525_000L // 2026-01-05T14:32:05Z
internal val TOKEN = "mdv_" + "T".repeat(43)

internal class MemTenants(initial: Tenants) : TenantsFile {
    val state = MutableStateFlow(initial)
    override val data: Flow<Tenants> = state
    override suspend fun write(t: Tenants) { state.value = t }
}

internal fun repo(f: MemTenants) = TenantRepository(f, { DeviceRecord() }, {})

internal fun device(
    origin: String = "https://a.example.test",
    id: Long = 7,
    key: String? = "k",
    token: String? = TOKEN,
    state: Boolean? = true,
    actions: Boolean? = true,
    chief: Boolean? = true,
) = DeviceRecord(
    origin = origin, token = token, deviceId = if (token == null) null else id, keyAlias = key,
    servesState = state, servesActions = actions, servesChiefMessage = chief,
)

internal fun tenant(id: String, d: DeviceRecord) = TenantRecord(id, Tenants.labelFor(d.origin!!), 0, "p-$id", d)

internal fun tenants(vararg t: TenantRecord) = Tenants(current = t.firstOrNull()?.id, all = t.toList(), migrated = true)

internal fun testAead(): Aead = AesGcmAead { SecretKeySpec(ByteArray(32) { 3 }, "AES") }

/** One body of the summary; [decisions] and [agents] are JSON lists. */
internal fun body(
    needs: String = "2",
    working: String = "5",
    finished: String = "3",
    quiet: String = "1",
    decisions: String = "[$ASK,$OTHER]",
    agents: String = AGENTS,
    chief: String = """{"unread":1,"path":"/agents/1"}""",
    partial: Boolean = false,
    detail: String = "summary",
    v: Int = 1,
    links: String = "null",
    /** What is asked for by name; null: the server is older than that and leaves it out. */
    work: String? = """{"total":7,"items":$WORK}""",
    pages: String? = """{"total":12,"items":$PAGES}""",
) = """{"v":$v,"as_of":"2026-01-05T14:32:05Z","detail":"$detail","partial":$partial,
    "counts":{"needs_you":$needs,"working":$working,"finished":$finished,"quiet":$quiet},
    "decisions":$decisions,"agents":$agents,"chief":$chief,"links":$links${work?.let { ",\"chief_work\":$it" }.orEmpty()}${pages?.let { ",\"pages\":$it" }.orEmpty()}}"""

internal const val ASK = """{"id":"ask:2164","who":"Shop redesign","line":"Which header should the new page use?",
    "since":"2026-01-05T14:20:00Z","path":"/asks/2164","answer":{"ask":2164,"options":["Compact","With photo"]}}"""
internal const val OTHER = """{"id":"ask:2170","who":"Invoice export","line":"Approve the plan?","since":"2026-01-05T14:01:00Z","path":"/asks/2170"}"""
internal const val AGENTS = """[
    {"id":"s:1","name":"Search speed-up","state":"working","since":"2026-01-05T13:28:00Z","path":"/s/1"},
    {"id":"s:2","name":"Photo upload fix","state":"working","since":"2026-01-05T14:13:00Z","path":"/s/2"},
    {"id":"s:3","name":"Docs refresh","state":"quiet","since":"2026-01-05T12:30:00Z","path":"/s/3"},
    {"id":"s:4","name":"Login page","state":"finished","since":"2026-01-05T13:50:00Z","path":"/s/4"}]"""

internal const val WORK = """[
    {"id":"w:1","title":"Move the photos to the new store","state":"working","who":"Photo upload fix","since":"2026-01-05T14:10:00Z","path":"/tasks/1"},
    {"id":"w:2","title":"Compare three hosts","state":"waiting","who":"Research","since":"2026-01-05T13:42:00Z","path":"/tasks/2"},
    {"id":"w:3","title":"Weekly numbers","state":"queued","who":"","since":"2026-01-05T12:32:00Z","path":"/tasks/3"},
    {"id":"w:4","title":"Login page","state":"finished","who":"Login page","since":"2026-01-05T11:32:00Z","path":"/tasks/4"},
    {"id":"w:5","title":"Something newer","state":"dreaming","who":"Research","since":"2026-01-05T11:00:00Z","path":"/tasks/5"}]"""
internal const val PAGES = """[
    {"id":"31","title":"Launch checklist","updated_at":"2026-01-05T14:27:00Z","path":"/pages/31/view"},
    {"id":"30","title":"Three hosts compared","updated_at":"2026-01-05T12:10:00Z","path":"/pages/30/view"},
    {"id":"29","title":"Photo store: what changes","updated_at":"2026-01-03T09:00:00Z","path":"/pages/29/view"}]"""

internal const val REASON = "The old header hides the search on small screens, and half of the visitors use one."

internal fun ask(line: String = "Which header should the new page use?", options: String = """["Compact","With photo"]""", context: String? = null) =
    """{"id":"ask:2164","who":"Shop redesign","line":"$line",${context?.let { "\"context\":\"$it\"," }.orEmpty()}"since":"2026-01-05T14:20:00Z","path":"/asks/2164","answer":{"ask":2164,"options":$options}}"""

internal fun snapshot(body: String?, age: Long = 0, problem: ReadProblem = ReadProblem.NONE, note: AnswerNote? = null, device: Long = 7, asked: String? = "chief_work,pages") =
    WidgetSnapshot(device = device, asked = asked, body = body, etag = "\"e\"", readAt = NOW - age, problem = problem, note = note)

internal fun view(s: WidgetSnapshot?, d: DeviceRecord = device(), vararg more: TenantRecord) =
    WidgetView.of(tenants(tenant("t1", d), *more), "t1", s, NOW, sendUnknown = "unknown")

private const val HOUR = 3_600_000L

/** Every state the widget can be in, by name. */
internal fun everyState(): Map<String, WidgetView> = linkedMapOf(
    "no-server" to WidgetView.of(tenants(), null, null, NOW),
    "choose" to WidgetView.of(tenants(tenant("t1", device())), "gone", null, NOW),
    "unpaired" to view(null, device(token = null)),
    "loading" to view(null),
    "unreachable-empty" to view(snapshot(null, problem = ReadProblem.UNREACHABLE)),
    "server-too-old" to view(snapshot(null, problem = ReadProblem.SERVER_TOO_OLD)),
    "app-too-old" to view(snapshot(null, problem = ReadProblem.APP_TOO_OLD)),
    "ready" to view(snapshot(body())),
    "ready-several-servers" to view(snapshot(body()), device(), tenant("t2", device("https://b.example.test"))),
    "ready-no-buttons" to view(snapshot(body(decisions = "[$OTHER]", needs = "1"))),
    "ready-four-options" to view(snapshot(body(decisions = "[${ask(options = """["One","Two","Three","Four"]""")}]", needs = "1"))),
    "ready-long-question" to view(snapshot(body(decisions = "[${ask(line = "word ".repeat(28).trim())}]", needs = "1"))),
    "ready-long-options" to view(snapshot(body(decisions = "[${ask(options = """["${"Keep the old one until spring comes ab"}","${"Replace it with the new one right now"}"]""")}]"))),
    "ready-reason" to view(snapshot(body(decisions = "[${ask(context = REASON)},$OTHER]"))),
    "ready-long-reason" to view(snapshot(body(decisions = "[${ask(line = "word ".repeat(28).trim(), context = "why ".repeat(70).trim())},$OTHER]"))),
    "more-than-listed" to view(snapshot(body(needs = "4"))),
    "no-times" to view(snapshot(body(decisions = """[{"id":"1","who":"Shop","line":"Which one?","path":"/asks/1"}]""", needs = "1", finished = "null", agents = """[{"id":"1","name":"Search","state":"working"},{"id":"2","name":"Login","state":"finished"}]"""))),
    "clear-several-servers" to view(snapshot(body(needs = "0", decisions = "[]")), device(), tenant("t2", device("https://b.example.test"))),
    "old-several-servers" to view(snapshot(body(), age = 30 * HOUR), device(), tenant("t2", device("https://b.example.test"))),
    "clear" to view(snapshot(body(needs = "0", decisions = "[]"))),
    "clear-nobody-working" to view(snapshot(body(needs = "0", working = "0", finished = "0", quiet = "0", decisions = "[]", agents = "[]"))),
    "clear-old" to view(snapshot(body(needs = "0", decisions = "[]"), age = 5 * HOUR)),
    "clear-unreachable" to view(snapshot(body(needs = "0", decisions = "[]"), age = 60_000, problem = ReadProblem.UNREACHABLE)),
    "unknown" to view(snapshot(body(needs = "null", decisions = "[]", partial = true))),
    "all-unknown" to view(snapshot(body("null", "null", "null", "null", "[]", "[]", "null", partial = true))),
    "features-off" to view(snapshot(body(working = "null", finished = "null", quiet = "null", agents = "[]", chief = "null"))),
    "old" to view(snapshot(body(), age = 30 * HOUR)),
    "unreachable" to view(snapshot(body(), age = 60_000, problem = ReadProblem.UNREACHABLE)),
    "numbers-only" to view(snapshot(body(detail = "numbers"))),
    "read-only-phone" to view(snapshot(body()), device(key = null)),
    "nothing-advertised" to view(snapshot(body()), device(actions = false, chief = false)),
    "sending" to view(snapshot(body(), note = AnswerNote(2164, AnswerNote.State.SENDING, at = NOW))),
    "sent" to view(snapshot(body(), note = AnswerNote(2164, AnswerNote.State.SENT, at = NOW))),
    "failed" to view(snapshot(body(), note = AnswerNote(2164, AnswerNote.State.FAILED, "Not sent: muster could not be reached. Tap the button again.", NOW))),
    "older-server" to view(snapshot(body(work = null, pages = null))),
    "app-just-updated" to view(snapshot(body(work = null, pages = null), asked = null)),
    "areas-unknown" to view(snapshot(body(work = "null", pages = "null"))),
    "areas-empty" to view(snapshot(body(work = """{"total":0,"items":[]}""", pages = """{"total":0,"items":[]}""", chief = """{"unread":0,"path":"/agents/1"}"""))),
    "areas-empty-old" to view(snapshot(body(needs = "0", working = "0", quiet = "0", finished = "0", decisions = "[]", agents = "[]", work = """{"total":0,"items":[]}""", pages = """{"total":0,"items":[]}"""), age = 5 * HOUR)),
    "raw-names" to view(
        snapshot(
            body(
                needs = "1", decisions = """[{"id":"ask:1","who":"## Finding (measured today)\nand more","line":"Go on?","path":"/asks/1"}]""",
                agents = """[{"id":"1","name":"**Search**  speed-up\n- one","state":"working","path":"/s/1"}]""",
                work = """{"total":1,"items":[{"id":"1","title":"### Plan `b`","state":"working","who":"> quoted","path":"/tasks/1"}]}""",
                pages = """{"total":1,"items":[{"id":"1","title":"# Notes","updated_at":"2026-01-05T14:27:00Z","path":"/pages/1/view"}]}""",
            ),
        ),
    ),
    "many" to view(
        snapshot(
            body(
                decisions = (1..10).joinToString(",", "[", "]") { """{"id":"$it","who":"Agent $it","line":"Question $it?","path":"/asks/$it"}""" },
                agents = (1..30).joinToString(",", "[", "]") { """{"id":"$it","name":"Agent $it","state":"${if (it > 20) "finished" else "working"}","since":"2026-01-05T13:28:00Z","path":"/s/$it"}""" },
                needs = "14", working = "20", finished = "10", quiet = "0",
                work = (1..40).joinToString(",", """{"total":41,"items":[""", "]}") { """{"id":"$it","title":"Item $it","state":"working","who":"Agent $it","path":"/tasks/$it"}""" },
                pages = (1..40).joinToString(",", """{"total":120,"items":[""", "]}") { """{"id":"$it","title":"Page $it","updated_at":"2026-01-05T13:28:00Z","path":"/pages/$it/view"}""" },
            ),
        ),
    ),
)

/** Puts widget [ids] on Robolectric's home screen. */
internal fun place(context: Context, vararg ids: Int) {
    val m = shadowOf(AppWidgetManager.getInstance(context))
    ids.forEach { m.addBoundWidget(it, AppWidgetProviderInfo().apply { provider = ComponentName(context, MusterWidgetReceiver::class.java) }) }
}

/** An application with no widget centre: nothing of the real one starts in a JVM test. */
class PlainApp : Application()
