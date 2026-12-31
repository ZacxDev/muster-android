package dev.zacx.muster.feature.widget

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import dev.zacx.muster.core.model.ActionId
import dev.zacx.muster.core.model.AskOutcome
import dev.zacx.muster.core.net.AskRequest
import dev.zacx.muster.feature.stepup.StepUpActivity
import dev.zacx.muster.feature.stepup.StepUpStep
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Type a task (or speak it, with the keyboard's own dictation) and send it to
 * the chief of ONE server. Send opens the step-up screen: nothing leaves the
 * phone before the fingerprint, and the signature covers the exact text. What
 * was typed stays until muster has it.
 */
class NewTaskActivity : ComponentActivity() {
    internal var text by mutableStateOf("")
        private set

    /** The attempt at the step-up screen, or null: nothing is on its way. */
    private var key by mutableStateOf<String?>(null)
    private var problem by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge() // the bars' icons follow light or dark, as WidgetTheme does
        super.onCreate(savedInstanceState)
        // What is typed is for the chief only: not for a screenshot, or the picture in Recents.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        val center = WidgetCenter.from(this)
        val tenant = intent.getStringExtra(EXTRA_TENANT)
        if (center == null || tenant == null) {
            finish()
            return
        }
        text = savedInstanceState?.getString(STATE_TEXT) ?: center.drafts[tenant].orEmpty()
        key = savedInstanceState?.getString(STATE_KEY)
        // The app was killed while a message was on its way: whether it arrived is not known here.
        if (key != null && savedInstanceState?.getInt(STATE_PROCESS) != android.os.Process.myPid()) {
            key = null
            problem = getString(R.string.new_task_unknown)
        }
        lifecycleScope.launch {
            val tenants = center.tenantsNow()
            val rec = tenants.byId(tenant)
            // Looked up now, not when the widget was drawn: the pairing or the server may have changed since.
            val can = rec != null && rec.device.paired && rec.device.keyAlias != null && rec.device.servesChiefMessage == true
            setContent {
                WidgetTheme {
                    val steps by center.messages.collectAsState()
                    val step = key?.let { steps[it] }
                    LaunchedEffect(key, step) { settle(center, tenant, step) }
                    NewTaskScreen(
                        to = rec?.label.takeIf { tenants.all.size > 1 },
                        text = text, onText = { typed(center, tenant, it) },
                        problem = if (can) problem else getString(R.string.new_task_unavailable),
                        enabled = can && key == null,
                        sending = key != null,
                        onSend = { send(tenant, rec?.label.takeIf { tenants.all.size > 1 }) },
                        // Cancel throws it away; Back, or leaving, keeps it for the next time.
                        onCancel = { center.drafts.remove(tenant); finish() },
                    )
                }
            }
        }
    }

    internal fun typed(center: WidgetCenter, tenant: String, s: String) {
        text = s
        problem = null
        center.drafts[tenant] = s
    }

    private fun send(tenant: String, server: String?) {
        if (key != null || !NewTask.sendable(text)) return
        val k = "chief:" + UUID.randomUUID()
        key = k
        problem = null
        val request = AskRequest(ActionId.CHIEF_MESSAGE, ActionId.CHIEF_TARGET, text)
        startActivity(StepUpActivity.inAppIntent(this, tenant, k, listOfNotNull(server, getString(R.string.new_task_prompt)).joinToString(" · "), null, request))
    }

    private fun settle(center: WidgetCenter, tenant: String, step: StepUpStep?) {
        val k = key ?: return
        when (step) {
            null, StepUpStep.Sending -> return
            StepUpStep.Cancelled -> key = null
            is StepUpStep.Ended -> {
                key = null
                when (val o = step.outcome) {
                    AskOutcome.Done -> {
                        center.drafts.remove(tenant)
                        Toast.makeText(this, R.string.new_task_sent, Toast.LENGTH_SHORT).show()
                        finish()
                    }
                    is AskOutcome.Gone -> problem = o.message
                    is AskOutcome.Failed -> problem = o.message
                }
            }
        }
        center.messageSeen(k)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_TEXT, text)
        outState.putString(STATE_KEY, key)
        outState.putInt(STATE_PROCESS, android.os.Process.myPid())
    }

    companion object {
        private const val EXTRA_TENANT = "dev.zacx.muster.newtask.TENANT"
        private const val STATE_TEXT = "text"
        private const val STATE_KEY = "key"
        private const val STATE_PROCESS = "process"

        /** For server [tenant]. No text can be handed in: only what the person types here is ever sent. */
        fun intent(context: Context, tenant: String): Intent =
            Intent(context, NewTaskActivity::class.java)
                .setData(Uri.fromParts("muster-new-task", tenant, null))
                .putExtra(EXTRA_TENANT, tenant)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

internal object NewTask {
    fun length(text: String): Int = text.codePointCount(0, text.length)

    fun sendable(text: String): Boolean = text.isNotBlank() && length(text) <= AskRequest.MAX_MESSAGE
}

const val TAG_TASK_TEXT = "new-task-text"
const val TAG_TASK_SEND = "new-task-send"

@Composable
internal fun NewTaskScreen(
    to: String?,
    text: String,
    onText: (String) -> Unit,
    problem: String?,
    enabled: Boolean,
    sending: Boolean,
    onSend: () -> Unit,
    onCancel: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val length = NewTask.length(text)
    val tooLong = length > AskRequest.MAX_MESSAGE
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().imePadding().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.new_task_title), style = MaterialTheme.typography.headlineSmall)
            if (to != null) Text(stringResource(R.string.new_task_to, to), style = MaterialTheme.typography.bodyMedium)
            OutlinedTextField(
                value = text, onValueChange = onText, enabled = !sending, isError = tooLong,
                placeholder = { Text(stringResource(R.string.new_task_hint)) },
                supportingText = if (tooLong) ({ Text(stringResource(R.string.new_task_too_long, length, AskRequest.MAX_MESSAGE)) }) else null,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth().weight(1f, fill = false).focusRequester(focus).testTag(TAG_TASK_TEXT), minLines = 4,
            )
            if (problem != null) {
                Text(problem, color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onSend, enabled = enabled && NewTask.sendable(text), modifier = Modifier.testTag(TAG_TASK_SEND)) {
                    Text(stringResource(if (sending) R.string.widget_sending else R.string.new_task_send))
                }
                TextButton(onClick = onCancel) { Text(stringResource(R.string.new_task_cancel)) }
            }
        }
    }
}
