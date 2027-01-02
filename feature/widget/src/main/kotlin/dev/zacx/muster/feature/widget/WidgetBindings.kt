package dev.zacx.muster.feature.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import dev.zacx.muster.core.auth.Tenants

/**
 * Which server each placed widget shows, and which tab it is on. Only the
 * widget's number, this phone's own id for the server (never sent anywhere, no
 * address, no name) and the tab's name are kept, so this is a plain
 * preferences file.
 *
 * What is PLACED is asked of Android every time, never remembered: a launcher
 * that drops widgets without telling the app must not leave the app reading.
 */
class WidgetBindings(private val context: Context) {
    private val prefs by lazy { context.getSharedPreferences("muster-widget", Context.MODE_PRIVATE) }

    /**
     * The sizes the launcher says widget [appWidgetId] has now (upright and on
     * its side, folded and not), dp; none when it does not say.
     */
    fun sizes(appWidgetId: Int): List<DpSize> =
        runCatching { AppWidgetManager.getInstance(context).getAppWidgetOptions(appWidgetId) }.getOrNull()?.let(::sizes).orEmpty()

    /** The same, of a widget's options [o]. */
    fun sizes(o: Bundle): List<DpSize> = runCatching {
        val exact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            @Suppress("DEPRECATION") // the typed form is from Android 13
            o.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES).orEmpty().map { DpSize(it.width.dp, it.height.dp) }
        } else {
            emptyList()
        }
        exact.ifEmpty {
            fun dp(k: String) = o.getInt(k, 0).dp
            listOf(
                DpSize(dp(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH), dp(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)),
                DpSize(dp(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH), dp(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)),
            )
        }.filter { it.width > 0.dp && it.height > 0.dp }.distinct()
    }.getOrDefault(emptyList())

    /** The ids of every muster widget on a home screen now. */
    fun placed(): List<Int> = askPlaced().getOrDefault(emptyList())

    private fun askPlaced() = runCatching {
        AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, MusterWidgetReceiver::class.java)).toList()
    }

    /**
     * Keeps nothing of a widget that is gone, also of one that went without a
     * word from the launcher. 🔴 When Android does not say what is placed, that
     * is not "none": everything stays.
     */
    fun prune() {
        val placed = askPlaced().getOrNull() ?: return
        val keep = placed.flatMap { listOf(key(it), tabKey(it)) }.toSet()
        val gone = prefs.all.keys - keep
        if (gone.isNotEmpty()) prefs.edit(commit = true) { gone.forEach { remove(it) } }
    }

    fun chosen(appWidgetId: Int): String? = prefs.getString(key(appWidgetId), null)

    fun choose(appWidgetId: Int, tenant: String) = prefs.edit(commit = true) { putString(key(appWidgetId), tenant) }

    fun forget(appWidgetIds: Iterable<Int>) = prefs.edit(commit = true) { appWidgetIds.forEach { remove(key(it)).remove(tabKey(it)) } }

    /** The tab widget [appWidgetId] was left on, through a restart of the launcher or the phone and an update of the app. */
    fun tab(appWidgetId: Int): WidgetTab = WidgetTab.of(prefs.getString(tabKey(appWidgetId), null)) ?: WidgetTab.OVERVIEW

    fun showTab(appWidgetId: Int, tab: WidgetTab) = prefs.edit(commit = true) { putString(tabKey(appWidgetId), tab.key) }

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

    private fun tabKey(id: Int) = "tab$id"
}
