package dev.zacx.muster.feature.widget

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.glance.GlanceId
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import dev.zacx.muster.core.model.ActionId
import dev.zacx.muster.core.model.PhoneSummary
import dev.zacx.muster.core.net.AskRequest
import dev.zacx.muster.feature.stepup.StepUpActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Every tap a widget has. 🔴 There are two kinds and no third:
 * - it starts an ACTIVITY of this app, straight from the tap. One that changes
 *   something starts [StepUpActivity], which prompts before anything is sent;
 * - [refresh], a callback in the background, which only READS.
 *
 * A widget's callbacks and broadcasts may run on a locked phone, so none may
 * ever change anything. WidgetContentTest walks every size in every state for it.
 */
internal interface WidgetActions {
    /** A screen of muster at [path] (null: its home page). */
    fun open(path: String?): Action?

    fun answer(d: PhoneSummary.Decision, option: String): Action?

    fun newTask(): Action?

    fun refresh(): Action?

    /** Which server this widget shows. */
    fun choose(): Action?

    /** The picker's preview: nothing to tap. */
    object None : WidgetActions {
        override fun open(path: String?): Action? = null
        override fun answer(d: PhoneSummary.Decision, option: String): Action? = null
        override fun newTask(): Action? = null
        override fun refresh(): Action? = null
        override fun choose(): Action? = null
    }
}

internal class RealActions(
    private val context: Context,
    private val tenant: String?,
    /** Its name when the phone has several: the confirmation says whose question it is. */
    private val server: String?,
    private val appWidgetId: Int,
    private val openIntent: (tenant: String?, path: String?) -> Intent,
) : WidgetActions {
    override fun open(path: String?): Action = actionStartActivity(openIntent(tenant, path))

    override fun answer(d: PhoneSummary.Decision, option: String): Action? {
        val t = tenant ?: return null
        val a = d.answer ?: return null
        if (option !in a.options) return null
        val request = AskRequest(ActionId.ASK_ANSWER, a.ask.toString(), option)
        // The question is the prompt's subtitle: who confirms sees what they are
        // answering, and where. With a reason, all of it is shown in full first.
        val title = listOfNotNull(server, d.line).joinToString(" · ")
        return actionStartActivity(StepUpActivity.inAppIntent(context, t, AnswerKey.of(a.ask), title, d.path, request, reason = d.context))
    }

    override fun newTask(): Action? = tenant?.let { actionStartActivity(NewTaskActivity.intent(context, it)) }

    override fun refresh(): Action = actionRunCallback<RefreshCallback>()

    override fun choose(): Action = actionStartActivity(
        Intent(context, WidgetConfigActivity::class.java)
            .setData(Uri.fromParts("muster-widget", appWidgetId.toString(), null))
            .putExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}

/** The refresh button: one read, nothing else. */
class RefreshCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val center = WidgetCenter.from(context) ?: return
        val id = GlanceAppWidgetManager(context).getAppWidgetId(glanceId)
        // A broadcast has about ten seconds; a slow server may take longer, and
        // the read then goes on for as long as Android keeps the process.
        val job = CoroutineScope(Dispatchers.Default).launch {
            runCatching { center.refreshAsked(id) }.onFailure { Log.w("MusterWidget", "refresh failed: ${it::class.simpleName}") }
        }
        withTimeoutOrNull(8_000) { job.join() }
    }
}
