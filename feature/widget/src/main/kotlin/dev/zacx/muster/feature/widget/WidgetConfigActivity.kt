package dev.zacx.muster.feature.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import dev.zacx.muster.core.auth.Tenants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Which of this phone's servers a widget shows, and which tab it opens on:
 * opened by the launcher when a widget is added and when it is reconfigured,
 * and by a widget whose server was removed. With no server there is nothing to
 * choose and it closes at once. It changes only what THIS widget shows.
 */
class WidgetConfigActivity : ComponentActivity() {
    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        overWidgetTheme()
        super.onCreate(savedInstanceState)
        appWidgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        // Backing out while adding a widget must not leave one behind.
        setResult(Activity.RESULT_CANCELED, result())
        val center = WidgetCenter.from(this)
        // Exported for launchers: anything but a widget of this app is refused.
        if (center == null || appWidgetId !in center.bindings.placed()) {
            finish()
            return
        }
        lifecycleScope.launch {
            val tenants = center.tenantsNow()
            if (tenants.all.isEmpty()) return@launch done(null, null)
            val server = center.bindings.tenantOf(appWidgetId, tenants) ?: tenants.active?.id ?: tenants.all.first().id
            val tab = center.bindings.tab(appWidgetId)
            setContent { WidgetTheme { WidgetChoice(tenants, server, tab) { s, t -> done(s, t) } } }
        }
    }

    private fun result() = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)

    private fun done(tenant: String?, tab: WidgetTab?) {
        val center = WidgetCenter.from(this) ?: return finish()
        if (tenant != null) center.bindings.choose(appWidgetId, tenant)
        if (tab != null) center.bindings.showTab(appWidgetId, tab)
        // The launcher sends no update after a configuration: draw and read it from here.
        CoroutineScope(Dispatchers.Default).launch { runCatching { center.onWidgetsChanged() } }
        setResult(Activity.RESULT_OK, result())
        finish()
    }
}

/** muster's own look for the widget's two screens: dark only, as muster is. */
@Composable
internal fun WidgetTheme(content: @Composable () -> Unit) {
    val muster = darkColorScheme(
        primary = colorResource(R.color.widget_accent), onPrimary = colorResource(R.color.widget_on_accent),
        background = colorResource(R.color.widget_bg), onBackground = colorResource(R.color.widget_fg),
        surface = colorResource(R.color.widget_bg), onSurface = colorResource(R.color.widget_fg),
        onSurfaceVariant = colorResource(R.color.widget_fg2), outline = colorResource(R.color.widget_edge), error = colorResource(R.color.widget_error),
    )
    MaterialTheme(colorScheme = muster, content = content)
}

/** The system's bars over [WidgetTheme]: light icons, whatever the phone's own mode. */
internal fun ComponentActivity.overWidgetTheme() =
    enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))

const val TAG_CONFIG_DONE = "widget-config-done"

@Composable
internal fun WidgetChoice(tenants: Tenants, server: String, tab: WidgetTab, onDone: (String, WidgetTab) -> Unit) {
    var chosen by rememberSaveable { mutableStateOf(server) }
    var opens by rememberSaveable { mutableStateOf(tab) }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().padding(24.dp)) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.widget_config_title), style = MaterialTheme.typography.headlineSmall)
                if (tenants.all.size > 1) {
                    Question(R.string.widget_config_server)
                    Column(Modifier.selectableGroup()) {
                        tenants.all.forEach { t ->
                            Choice(t.label, stringResource(R.string.widget_config_not_paired).takeIf { !t.device.paired }, t.id == chosen) { chosen = t.id }
                        }
                    }
                }
                Question(R.string.widget_config_tab)
                Column(Modifier.selectableGroup()) {
                    val words = WidgetWords(LocalContext.current)
                    WidgetTab.entries.forEach { t -> Choice(words.tab(t), null, t == opens) { opens = t } }
                }
                Text(stringResource(R.string.widget_config_tab_hint), Modifier.padding(top = 8.dp), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            Button(onClick = { onDone(chosen, opens) }, Modifier.fillMaxWidth().padding(top = 16.dp).heightIn(min = 48.dp).testTag(TAG_CONFIG_DONE), shape = RoundedCornerShape(8.dp)) {
                Text(stringResource(R.string.widget_config_done))
            }
        }
    }
}

@Composable
private fun Question(id: Int) = Text(stringResource(id), Modifier.padding(top = 24.dp, bottom = 4.dp), style = MaterialTheme.typography.titleMedium)

@Composable
private fun Choice(label: String, under: String?, selected: Boolean, onChoose: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected, role = Role.RadioButton, onClick = onChoose),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick = null)
        Column(Modifier.padding(start = 12.dp)) {
            Text(label)
            if (under != null) Text(under, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
    }
}
