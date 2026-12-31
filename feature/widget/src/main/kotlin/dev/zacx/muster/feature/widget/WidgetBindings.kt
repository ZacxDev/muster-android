package dev.zacx.muster.feature.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import androidx.core.content.edit
import dev.zacx.muster.core.auth.Tenants

/**
 * Which server each placed widget shows. Only the widget's number and this
 * phone's own id for the server (never sent anywhere, no address, no name)
 * are kept, so this is a plain preferences file.
 *
 * What is PLACED is asked of Android every time, never remembered: a launcher
 * that drops widgets without telling the app must not leave the app reading.
 */
class WidgetBindings(private val context: Context) {
    private val prefs by lazy { context.getSharedPreferences("muster-widget", Context.MODE_PRIVATE) }

    /** The ids of every muster widget on a home screen now. */
    fun placed(): List<Int> =
        runCatching {
            AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, MusterWidgetReceiver::class.java)).toList()
        }.getOrDefault(emptyList())

    fun chosen(appWidgetId: Int): String? = prefs.getString(key(appWidgetId), null)

    fun choose(appWidgetId: Int, tenant: String) = prefs.edit(commit = true) { putString(key(appWidgetId), tenant) }

    fun forget(appWidgetIds: Iterable<Int>) = prefs.edit(commit = true) { appWidgetIds.forEach { remove(key(it)) } }

    /**
     * The server widget [appWidgetId] shows: the one chosen for it, or, when
     * none was chosen, the only one there is. A chosen server that is gone is
     * null and never replaced by another: the widget asks which to show.
     */
    fun tenantOf(appWidgetId: Int, tenants: Tenants): String? =
        when (val c = chosen(appWidgetId)) {
            null -> tenants.all.singleOrNull()?.id
            else -> tenants.byId(c)?.id
        }

    /** The servers some placed widget shows: the only ones that are ever read. */
    fun tenantsShown(tenants: Tenants): Set<String> = placed().mapNotNull { tenantOf(it, tenants) }.toSet()

    /** The placed widgets that show [tenant]. */
    fun widgetsOf(tenant: String, tenants: Tenants): List<Int> = placed().filter { tenantOf(it, tenants) == tenant }

    private fun key(id: Int) = "w$id"
}
