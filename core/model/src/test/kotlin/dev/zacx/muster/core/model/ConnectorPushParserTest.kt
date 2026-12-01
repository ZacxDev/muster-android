package dev.zacx.muster.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A connector request's Approve and Deny in payload v2 (muster
 * docs/design/android.md, "The signed connector actions, as built"). Every
 * expectation is a literal: the ids, the labels, the target, and which
 * buttons survive.
 */
class ConnectorPushParserTest {
    private fun show(json: String): PayloadV2 {
        val p = PayloadV2Parser.parse(json.encodeToByteArray())
        assertTrue("got $p", p is Push.Show)
        return (p as Push.Show).payload
    }

    private fun connector(actionsJson: String?, id: String? = "17", type: String = "connector"): PayloadV2 {
        val idField = if (id == null) "" else "\"id\":\"$id\","
        val actions = if (actionsJson == null) "" else ",\"actions\":$actionsJson"
        return show(
            """{"v":2,"type":"$type",$idField"tag":"connector-17","title":"Connector request: worker-7",""" +
                """"body":"github — to open the release PR","url":"/connectors#connector-request-17"$actions}""",
        )
    }

    private val both = """[{"id":"connector_approve","label":"Approve","target":"17"},{"id":"connector_deny","label":"Deny","target":"17"}]"""

    /** muster's own example, as the design doc prints it. */
    @Test
    fun mustersExampleIsApproveThenDeny() {
        val p = connector(both)
        assertEquals("connector", p.type)
        assertEquals("/connectors#connector-request-17", p.path)
        val a = p.ask!!
        assertEquals(17L, a.id)
        val want = listOf(
            AskAction(ActionId.CONNECTOR_APPROVE, "17", "Approve", null, AskAction.Kind.DECISION),
            AskAction(ActionId.CONNECTOR_DENY, "17", "Deny", null, AskAction.Kind.DECISION),
        )
        assertEquals(want, a.actions)
        assertEquals(want, a.buttons())
    }

    /** No `actions` (an older muster, or a team's request): the notification shows with no buttons. */
    @Test
    fun noActionsIsNoButtons() {
        val p = connector(null)
        assertEquals("Connector request: worker-7", p.title)
        assertNull(p.ask)
        assertNull(connector("[]").ask)
    }

    /** A button acts on the request this push shows: another target, or no push id, is dropped. */
    @Test
    fun aButtonForAnotherRequestIsDropped() {
        val p = connector("""[{"id":"connector_approve","label":"Approve","target":"18"},{"id":"connector_deny","label":"Deny","target":"17"}]""")
        assertEquals(listOf("Deny"), p.ask!!.buttons().map { it.label })
        assertNull(connector(both, id = null).ask)
        assertNull(connector(both.replace("\"17\"", "\"017\""), id = "017").ask)
    }

    /** Only the two connector ids: an ask's id, a bare verb, or an unknown id draws nothing on a connector push. */
    @Test
    fun anythingButTheTwoIdsIsDropped() {
        val p = connector(
            """[{"id":"ask_dismiss","label":"Dismiss","target":"17"},{"id":"approve","label":"Approve","target":"17"},
                {"id":"queue_send_now","label":"Send","target":"17"},{"id":"connector_deny","label":"Deny","target":"17"}]""",
        )
        assertEquals(listOf(ActionId.CONNECTOR_DENY), p.ask!!.actions.map { it.action })
    }

    /** A decision carries no text: an action naming a chip or an inline reply is malformed and dropped. */
    @Test
    fun anActionThatCarriesTextIsDropped() {
        val p = connector(
            """[{"id":"connector_approve","label":"Approve","target":"17","option":0},
                {"id":"connector_approve","label":"Approve","target":"17","input":true},
                {"id":"connector_deny","label":"Deny","target":"17","suggestion":0}]""",
        )
        assertNull(p.ask)
    }

    /** A repeated id is one button; a missing label falls back to the decision's own word. */
    @Test
    fun aRepeatedIdIsOneButtonAndAMissingLabelIsTheDecision() {
        val p = connector(
            """[{"id":"connector_approve","target":"17"},{"id":"connector_approve","label":"Again","target":"17"},{"id":"connector_deny","target":"17"}]""",
        )
        assertEquals(listOf("Approve", "Deny"), p.ask!!.buttons().map { it.label })
    }

    /** The connector ids are not an ask's: on an attention push they draw nothing. */
    @Test
    fun connectorIdsOnAnAskAreDropped() {
        val p = show(
            """{"v":2,"type":"attention","id":"ask-41","tag":"attention-ask-41","title":"chief is asking","body":"Ship it?",""" +
                """"ask":{"id":41,"options":["ship it"]},"actions":[{"id":"connector_approve","label":"Approve","target":"41"},""" +
                """{"id":"ask_answer","target":"41","option":0}]}""",
        )
        assertEquals(listOf(ActionId.ASK_ANSWER), p.ask!!.actions.map { it.action })
    }
}
