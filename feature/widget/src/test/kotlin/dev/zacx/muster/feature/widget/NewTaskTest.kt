package dev.zacx.muster.feature.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NewTaskTest {
    /** 1 to 4000 characters as muster counts them: an emoji is one. */
    @Test
    fun whatMayBeSent() {
        assertTrue(NewTask.sendable("x"))
        assertTrue(NewTask.sendable("x".repeat(4000)))
        assertTrue(NewTask.sendable("\uD83D\uDE00".repeat(4000)))
        assertFalse(NewTask.sendable("x".repeat(4001)))
        assertFalse(NewTask.sendable(""))
        assertFalse(NewTask.sendable(" \n "))
        assertEquals(1, NewTask.length("\uD83D\uDE00"))
    }
}
