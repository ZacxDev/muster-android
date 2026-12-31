package dev.zacx.muster.feature.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

class AnswerNotesTest {
    private fun note(ask: Long, s: AnswerNote.State) = AnswerNote(ask, s, at = 0)

    /** 🔴 The step-up screen says "Sending…" while a read decides that the last note may go: the new one stays. */
    @Test
    fun aReadNeverRemovesANoteNewerThanTheOneItLookedAt() {
        val notes = AnswerNotes()
        notes["t1"] = note(1, AnswerNote.State.FAILED)
        val looking = CountDownLatch(1)
        lateinit var writer: Thread
        notes.settle("t1", null) {
            if (it.ask == 1L) {
                writer = thread { looking.countDown(); notes["t1"] = note(2, AnswerNote.State.SENDING) }
                looking.await()
                Thread.sleep(100) // the writer is there now, or waits for this to end
            }
            false
        }
        writer.join()
        assertEquals(2L, notes.over("t1", null)?.ask)
    }

    @Test
    fun whatIsKnownHereIsBeforeWhatIsOnTheDisk() {
        val notes = AnswerNotes()
        val disk = note(1, AnswerNote.State.SENT)
        assertEquals(disk, notes.over("t1", disk))
        assertEquals(disk, notes.settle("t1", disk) { true })
        assertNull(notes.settle("t1", disk) { false })
        notes["t1"] = null
        assertNull("cancelled here, whatever the disk says", notes.over("t1", disk))
        notes.forget("t1")
        assertEquals(disk, notes.over("t1", disk))
    }
}
