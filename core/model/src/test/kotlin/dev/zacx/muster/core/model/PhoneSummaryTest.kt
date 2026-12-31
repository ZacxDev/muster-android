package dev.zacx.muster.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class PhoneSummaryTest {
    private val full = """
        {"v":1,"as_of":"2026-01-05T14:32:05Z","detail":"summary","partial":false,
         "counts":{"needs_you":2,"working":5,"finished":3,"quiet":1},
         "decisions":[{"id":"ask:2164","who":"Shop redesign","line":"Which header should the new page use?",
           "since":"2026-01-05T14:20:00Z","path":"/asks/2164","answer":{"ask":2164,"options":["Compact","With photo"]}}],
         "agents":[{"id":"s:123","name":"Search speed-up","state":"working","since":"2026-01-05T13:28:00Z","path":"/mirror/view?s=123"}],
         "chief":{"unread":1,"path":"/agents/1"}}
    """.trimIndent()

    private fun ok(s: String) = (PhoneSummaryParser.parse(s) as ParsedSummary.Ok).summary

    @Test
    fun theContractsExampleIsReadWhole() {
        val s = ok(full)
        assertEquals(Instant.parse("2026-01-05T14:32:05Z"), s.asOf)
        assertEquals(PhoneSummary.Counts(2, 5, 3, 1), s.counts)
        assertEquals(
            PhoneSummary.Decision(
                "ask:2164", "Shop redesign", "Which header should the new page use?", Instant.parse("2026-01-05T14:20:00Z"),
                "/asks/2164", PhoneSummary.Answer(2164, listOf("Compact", "With photo")),
            ),
            s.decisions.single(),
        )
        assertEquals(
            PhoneSummary.Agent("s:123", "Search speed-up", PhoneSummary.AgentState.WORKING, Instant.parse("2026-01-05T13:28:00Z"), "/mirror/view?s=123"),
            s.agents.single(),
        )
        assertEquals(PhoneSummary.Chief(1, "/agents/1"), s.chief)
        assertFalse(s.partial)
        assertFalse(s.numbersOnly)
    }

    /** 🔴 null, absent, negative and a string are all "not known", never 0. */
    @Test
    fun aCountThatIsNotKnownIsNull() {
        for (c in listOf("""{}""", """{"needs_you":null}""", """{"needs_you":-1}""", """{"needs_you":"0"}""", """{"needs_you":1.5}""")) {
            assertNull(c, ok("""{"v":1,"counts":$c}""").counts.needsYou)
        }
        assertEquals(0, ok("""{"v":1,"counts":{"needs_you":0}}""").counts.needsYou)
    }

    @Test
    fun anotherVersionAsksForAnAppUpdateAndJunkIsUnreadable() {
        assertEquals(ParsedSummary.AppTooOld, PhoneSummaryParser.parse("""{"v":2,"counts":{}}"""))
        for (s in listOf("", "[]", "{", "{}", """{"v":"1","counts":{}}""", """{"v":1}""", "<html>")) {
            assertEquals(s, ParsedSummary.Unreadable, PhoneSummaryParser.parse(s))
        }
    }

    @Test
    fun unknownFieldsAndAgentStatesAreIgnored() {
        val s = ok(
            """{"v":1,"new":{"x":1},"counts":{"needs_you":0,"other":9},
               "agents":[{"id":"1","name":"A","state":"dreaming"},{"id":"2","name":"B","state":"quiet","new":1}],"chief":null}""",
        )
        assertEquals(listOf("B"), s.agents.map { it.name })
        assertNull(s.chief)
    }

    /** Numbers only is kept by the server; a body that carried names anyway shows none. */
    @Test
    fun numbersOnlyShowsNoNames() {
        val s = ok(full.replace("\"summary\"", "\"numbers\""))
        assertTrue(s.numbersOnly)
        assertTrue(s.decisions.isEmpty() && s.agents.isEmpty())
        assertEquals(2, s.counts.needsYou)
        assertEquals(1, s.chief?.unread)
    }

    /** 🔴 Buttons only for exactly what the contract allows; anything else opens the question. */
    @Test
    fun anAnswerOutsideTheContractIsDropped() {
        val good = """{"ask":2164,"options":["Compact","With photo"]}"""
        val bad = listOf(
            """{"ask":0,"options":["a"]}""", """{"ask":"2164","options":["a"]}""", """{"ask":1,"options":[]}""", """{"ask":1}""",
            """{"ask":1,"options":["a","a"]}""", """{"ask":1,"options":["a"," "]}""", """{"ask":1,"options":["a",2]}""",
            """{"ask":1,"options":["1","2","3","4","5"]}""", """{"ask":1,"options":["${"x".repeat(41)}"]}""", "null", "[]",
        )
        assertEquals(2164L, ok(full).decisions.single().answer?.ask)
        for (b in bad) assertNull(b, ok(full.replace(good, b)).decisions.single().answer)
        // A line this app had to cut is not the whole question.
        val long = ok(full.replace("Which header should the new page use?", "x".repeat(141))).decisions.single()
        assertEquals(140, long.line.length)
        assertNull(long.answer)
    }

    /** 🔴 A reason that is there but could not be read whole takes the buttons away: nobody answers without it. */
    @Test
    fun theAgentsReasonIsKeptWholeOrThereAreNoButtons() {
        fun d(context: String) = ok(full.replace(""""path":"/asks/2164",""", """"path":"/asks/2164",$context""")).decisions.single()
        d(""""context":"The old one hides the search.",""").let {
            assertEquals("The old one hides the search.", it.context)
            assertEquals(2164L, it.answer?.ask)
        }
        assertEquals(280, d(""""context":"${"x".repeat(280)}",""").context?.length)
        assertEquals(2164L, d(""""context":"${"x".repeat(280)}",""").answer?.ask)
        for (bad in listOf("\"${"x".repeat(281)}\"", "7", "[\"a\"]", "{}")) assertNull(bad, d(""""context":$bad,""").answer)
        for (none in listOf("", """"context":null,""", """"context":"",""")) {
            assertNull(none, d(none).context)
            assertEquals(none, 2164L, d(none).answer?.ask)
        }
    }

    @Test
    fun theServersOwnListPagesAreReadAndCheckedLikeEveryPath() {
        assertEquals(PhoneSummary.Links(), ok(full).links)
        val s = ok(full.replace(""""chief":""", """"links":{"needs_you":"/attention?all=1","working":"https://evil.test/","finished":"/done","settings":7},"chief":"""))
        assertEquals(PhoneSummary.Links(needsYou = "/attention?all=1", finished = "/done"), s.links)
        // As muster sends them: the fragments stay.
        val built = ok(full.replace(""""chief":""", """"links":{"needs_you":"/asks","working":"/tasks#menu","finished":"/tasks#menu","settings":"/account#devices"},"chief":"""))
        assertEquals(PhoneSummary.Links("/asks", "/tasks#menu", "/tasks#menu", "/account#devices"), built.links)
    }

    @Test
    fun onlyAMusterPathIsKept() {
        for (p in listOf("https://evil.test/x", "//evil.test", "javascript:alert(1)", "")) {
            val d = ok(full.replace("/asks/2164", p)).decisions.single()
            assertNull(p, d.path)
            assertEquals("Shop redesign", d.who)
        }
    }

    @Test
    fun theListsAreBounded() {
        val d = (1..12).joinToString(",") { """{"id":"$it","who":"w","line":"l"}""" }
        val a = (1..40).joinToString(",") { """{"id":"$it","name":"n$it","state":"working"}""" }
        val s = ok("""{"v":1,"counts":{},"decisions":[$d],"agents":[$a]}""")
        assertEquals(10, s.decisions.size)
        assertEquals(30, s.agents.size)
    }
}
