package dev.zacx.muster.feature.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import dev.zacx.muster.core.auth.Tenants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Which of this phone's servers a widget shows: opened by the launcher when a
 * widget is added and when it is reconfigured, and by a widget whose server
 * was removed. With one server (or none) there is nothing to choose and it
 * closes at once. It changes only which server THIS widget shows.
 */
class WidgetConfigActivity : ComponentActivity() {
    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge() // the bars' icons follow light or dark, as WidgetTheme does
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
            when (tenants.all.size) {
                0 -> done(null)
                1 -> done(tenants.all.single().id)
                else -> setContent { WidgetTheme { ServerChoice(tenants) { done(it) } } }
            }
        }
    }

    private fun result() = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)

    private fun done(tenant: String?) {
        val center = WidgetCenter.from(this) ?: return finish()
        if (tenant != null) center.bindings.choose(appWidgetId, tenant)
        // The launcher sends no update after a configuration: draw and read it from here.
        CoroutineScope(Dispatchers.Default).launch { runCatching { center.onWidgetsChanged() } }
        setResult(Activity.RESULT_OK, result())
        finish()
    }
}

/** The app's own look for the widget's two screens. */
@Composable
internal fun WidgetTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme(), content = content)

@Composable
internal fun ServerChoice(tenants: Tenants, onChoose: (String) -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().padding(24.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(R.string.widget_config_title), style = MaterialTheme.typography.headlineSmall)
            tenants.all.forEach { t ->
                Column(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button) { onChoose(t.id) }.padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(t.label, style = MaterialTheme.typography.titleMedium)
                    if (!t.device.paired) Text(stringResource(R.string.widget_config_not_paired), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
