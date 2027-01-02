package dev.zacx.muster.feature.widget

import android.util.AtomicFile
import dev.zacx.muster.core.auth.Aead
import dev.zacx.muster.core.auth.Tenants
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** Why the last read of a server brought nothing new. */
@Serializable
enum class ReadProblem {
    NONE,

    /** It could not be read: no network, no answer, or not a usable one. */
    UNREACHABLE,

    /** It does not serve the summary. */
    SERVER_TOO_OLD,

    /** It answered in a version this app does not know. */
    APP_TOO_OLD,
}

/** The last answer sent from the widget, shown where its buttons were. */
@Serializable
data class AnswerNote(val ask: Long, val state: State, val message: String? = null, val at: Long) {
    @Serializable
    enum class State { SENDING, SENT, GONE, FAILED }
}

/** What the widget keeps of one server: the last summary, and when it was read. */
@Serializable
data class WidgetSnapshot(
    /** The pairing it was read under. A summary never outlives its pairing. */
    val device: Long? = null,
    /** The body as muster sent it; null: none held. */
    val body: String? = null,
    val etag: String? = null,
    /** What [body] was asked for by name (PhoneSummaryParser.INCLUDE of that version of the app); null: read before there was anything to name. */
    val asked: String? = null,
    /** When muster last confirmed [body] (this phone's clock, ms); 0: never. */
    val readAt: Long = 0,
    /** The same moment by the clock nobody can set (ms since the phone started), and which start that was; 0: not known. */
    val readTick: Long = 0,
    val boot: Int = 0,
    /** This phone's clock minus muster's at the read that brought [body], ms. */
    val skew: Long = 0,
    val problem: ReadProblem = ReadProblem.NONE,
    val note: AnswerNote? = null,
)

/**
 * One file per server, each sealed as a whole under the Keystore record key
 * (like the pairing), bound to its server by the AAD: names and questions are
 * never on disk in the clear, and one server's file does not open as
 * another's. In noBackupFilesDir. A file that cannot be opened reads as none.
 */
class SnapshotStore(
    private val dir: File,
    private val aead: Aead,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val lock = Mutex()
    private val cache = HashMap<String, WidgetSnapshot?>()

    suspend fun read(tenant: String): WidgetSnapshot? = lock.withLock { load(tenant) }

    /**
     * The one write path. [f] gets what is held and gives what to keep; null
     * deletes it. It runs under the store's lock, so what it checks (is this
     * pairing still there?) still holds when the write happens.
     */
    suspend fun update(tenant: String, f: suspend (WidgetSnapshot?) -> WidgetSnapshot?): WidgetSnapshot? = lock.withLock {
        val old = load(tenant)
        val next = f(old)
        when {
            next == null -> drop(tenant)
            next != old -> {
                withContext(io) {
                    dir.mkdirs()
                    val sealed = aead.encrypt(json.encodeToString(WidgetSnapshot.serializer(), next).encodeToByteArray(), aad(tenant))
                    val file = AtomicFile(file(tenant))
                    val out = file.startWrite()
                    try {
                        out.write(sealed)
                        file.finishWrite(out)
                    } catch (e: Exception) {
                        file.failWrite(out)
                        throw e
                    }
                }
                cache[tenant] = next
            }
        }
        next
    }

    /** Deletes what is held of [tenant]. */
    suspend fun wipe(tenant: String) = lock.withLock { drop(tenant) }

    /** Deletes every file but those of [keep]: a server removed, or no longer on any widget. */
    suspend fun keepOnly(keep: Set<String>) = lock.withLock {
        val held = withContext(io) { dir.listFiles().orEmpty().map { it.name.substringBefore('.') }.toSet() }
        (held + cache.keys - keep).forEach { drop(it) }
    }

    private suspend fun drop(tenant: String) {
        cache[tenant] = null
        if (Tenants.validId(tenant)) withContext(io) { AtomicFile(file(tenant)).delete() }
    }

    private suspend fun load(tenant: String): WidgetSnapshot? {
        if (tenant in cache) return cache[tenant]
        val s = withContext(io) {
            runCatching {
                json.decodeFromString(
                    WidgetSnapshot.serializer(),
                    aead.decrypt(AtomicFile(file(tenant)).readFully(), aad(tenant)).decodeToString(),
                )
            }.getOrNull()
        }
        cache[tenant] = s
        return s
    }

    private fun file(tenant: String): File {
        require(Tenants.validId(tenant)) { "not a tenant id" }
        return File(dir, "$tenant.sealed")
    }

    private fun aad(tenant: String) = "dev.zacx.muster/widget/v1/$tenant".encodeToByteArray()

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
    }
}
