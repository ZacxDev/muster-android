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

    private fun with(areas: String, detail: String = "summary") = ok("""{"v":1,"detail":"$detail","counts":{}$areas}""")

    /** 🔴 Left out (an older server), null (off, or not read) and none are three things, and only the last is "nothing". */
    @Test
    fun aPartThatIsLeftOutIsNotAnEmptyOne() {
        assertEquals(PhoneSummary.Area.NotServed, with("").chiefWork)
        assertEquals(PhoneSummary.Area.NotServed, with("").pages)
        for (junk in listOf("null", "7", "[]", "{}", """{"total":"3"}""", """{"total":-1,"items":{}}""")) {
            assertEquals(junk, PhoneSummary.Area.Unknown, with(""","chief_work":$junk""").chiefWork)
            assertEquals(junk, PhoneSummary.Area.Unknown, with(""","pages":$junk""").pages)
        }
        assertEquals(PhoneSummary.Area.Known(0, emptyList<PhoneSummary.Page>()), with(""","pages":{"total":0,"items":[]}""").pages)
        // A count that is not one is not known, and never fewer than are listed.
        fun total(t: String) = (with(""","pages":{"total":$t,"items":[{"title":"A"},{"title":"B"}]}""").pages as PhoneSummary.Area.Known).total
        assertEquals(listOf(null, 2, 9), listOf("null", "1", "9").map(::total))
    }

    @Test
    fun theChiefsWorkAndThePagesAreRead() {
        val s = with(
            ""","chief_work":{"total":7,"items":[
                {"id":"w1","title":"Move the photos","state":"working","who":"Photo fix","since":"2026-01-05T14:00:00Z","path":"/tasks/1"},
                {"id":"w2","title":"Compare","state":"waiting"},{"id":"w3","title":"C","state":"queued"},{"id":"w4","title":"D","state":"finished"},
                {"id":"w5","title":"E","state":"dreaming","path":"https://elsewhere.example.test/x"},{"id":"w6","state":"working"},"junk"]},
              "pages":{"total":12,"items":[{"id":"31","title":"Launch checklist","updated_at":"2026-01-05T14:27:00Z","path":"/pages/31/view"},{"id":"30","title":" "}]},
              "links":{"pages":"/pages"}""",
        )
        val work = s.chiefWork as PhoneSummary.Area.Known
        assertEquals(7, work.total)
        assertEquals(PhoneSummary.WorkItem("w1", "Move the photos", PhoneSummary.WorkState.WORKING, "Photo fix", Instant.parse("2026-01-05T14:00:00Z"), "/tasks/1"), work.items[0])
        assertEquals(PhoneSummary.WorkState.entries.toList(), work.items.map { it.state })
        assertNull("only a path on this server", work.items.last().path)
        assertEquals(listOf(PhoneSummary.Page("31", "Launch checklist", Instant.parse("2026-01-05T14:27:00Z"), "/pages/31/view")), (s.pages as PhoneSummary.Area.Known).items)
        assertEquals("/pages", s.links.pages)
    }

    /** Numbers only: the totals stay, and no title, whatever the body carried. */
    @Test
    fun numbersOnlyKeepsTheTotalsOfThePartsAlone() {
        val s = with(""","chief_work":{"total":7,"items":[{"title":"A"}]},"pages":{"total":12,"items":[{"title":"B"}]}""", "numbers")
        assertEquals(PhoneSummary.Area.Known(7, emptyList<PhoneSummary.WorkItem>()), s.chiefWork)
        assertEquals(PhoneSummary.Area.Known(12, emptyList<PhoneSummary.Page>()), s.pages)
    }

    /** Names come as their owners wrote them, some as the first line of a text with its markup. */
    @Test
    fun aNameIsOneTidyLine() {
        val want = mapOf(
            "## Finding (measured" to "Finding (measured", "\n\n> - **Fix** the\tlogin\nand more" to "Fix the login", "1. First" to "First",
            "`go test` is slow" to "go test is slow", "a_b * c # d" to "a_b * c # d", "#42 is late" to "#42 is late", "***" to "***", "2.4 release" to "2.4 release",
        )
        for ((raw, tidy) in want) {
            val s = ok("""{"v":1,"counts":{},"agents":[{"id":"1","name":${kotlinx.serialization.json.JsonPrimitive(raw)},"state":"working"}]}""")
            assertEquals(raw, tidy, s.agents.single().name)
        }
        // 🔴 A question is never tidied: what is signed is the answer to exactly what was asked.
        assertEquals("## Which?", ok(full.replace("Which header should the new page use?", "## Which?")).decisions.single().line)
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

    /**
     * 🔴 The phone's own check, whatever the server lets through: no buttons
     * under a question, a reason or an option with something in it that cannot
     * be seen or that turns the letters round. The text itself is still shown.
     */
    @Test
    fun hiddenCharactersTakeTheButtonsAway() {
        val hidden = listOf(0x202E, 0x202D, 0x2066, 0x2069, 0x200F, 0x061C, 0x200B, 0x200D, 0x2060, 0xFEFF, 0x00AD, 0x034F, 0x3164, 0x2800, 0xFE0F, 0xE0041, 0xE000, 0x2028, 0x7F)
        for (c in hidden) {
            val x = String(Character.toChars(c))
            val name = "U+%04X".format(c)
            for (bad in listOf(
                full.replace("Which header", "Which$x header"),
                full.replace("With photo", "With$x photo"),
                full.replace(""""path":"/asks/2164",""", """"path":"/asks/2164","context":"be${x}cause",""") ,
            )) {
                val d = ok(bad).decisions.single()
                assertNull(name, d.answer)
                assertTrue(name, d.line.isNotEmpty())
            }
        }
        // What people write is not hidden: accents, other scripts, quotes, an emoji.
        for (good in listOf("Größe ändern?", "Продолжить?", "続けますか。", "هل نستمر؟", "Go on – “now”? \uD83D\uDE00", "a\u00A0b")) {
            assertEquals(good, 2164L, ok(full.replace("Which header should the new page use?", good)).decisions.single().answer?.ask)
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
