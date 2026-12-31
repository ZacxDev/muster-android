package dev.zacx.muster.feature.widget

import java.util.concurrent.ConcurrentHashMap

/**
 * What became of the last answer, by server, in this process: said even when it
 * cannot be written to the disk. The step-up screen writes it while a read may
 * be on its way back with news of the same question, so each change is one
 * step: a read only ever removes the note it looked at, never a newer one.
 */
internal class AnswerNotes {
    /** A server with nothing to say is different from one nothing was ever said of. */
    private class Held(val note: AnswerNote?)

    private val held = ConcurrentHashMap<String, Held>()

    operator fun set(tenant: String, note: AnswerNote?) {
        held[tenant] = Held(note)
    }

    /** The note to show, given what the disk has. */
    fun over(tenant: String, onDisk: AnswerNote?): AnswerNote? = held[tenant].let { if (it == null) onDisk else it.note }

    /** Keeps the note only if [keep] says so of it; gives what is left. */
    fun settle(tenant: String, onDisk: AnswerNote?, keep: (AnswerNote) -> Boolean): AnswerNote? {
        val h = held.computeIfPresent(tenant) { _, now -> if (now.note == null || keep(now.note)) now else Held(null) }
        return if (h == null) onDisk?.takeIf(keep) else h.note
    }

    fun forget(tenant: String) {
        held.remove(tenant)
    }
}
