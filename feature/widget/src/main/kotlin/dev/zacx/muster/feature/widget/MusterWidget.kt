package dev.zacx.muster.feature.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.collection.intSetOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.edit
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.LocalAppWidgetOptions
import androidx.glance.appwidget.PreviewSizeMode
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** muster's one home screen widget: a number or a question where it is small, tabs over everything from four cells by two. */
class MusterWidget : GlanceAppWidget(errorUiLayout = R.layout.widget_error) {
    override val sizeMode: SizeMode = SizeMode.Responsive(WidgetPlan.SIZES)

    override val previewSizeMode: PreviewSizeMode = SizeMode.Responsive(setOf(WidgetPlan.STRIP, WidgetPlan.CARD, WidgetPlan.LIST))

    /** What a widget shows is kept by [WidgetCenter], sealed; Glance's own store holds nothing. */
    override val stateDefinition = null

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val center = WidgetCenter.from(context)
        if (center == null) {
            provideContent { WidgetContent(WidgetView(WidgetView.State.LOADING), WidgetActions.None) }
        }
        val first = center.view(appWidgetId)
        // Glance does not run this function again while its session lives, so the content follows the changes itself.
        val views = center.views(appWidgetId)
        provideContent {
            val held by views.collectAsState(first)
            // Up to Android 12 Glance draws a new size by itself: that one drawing has it from here, and needs no second.
            val sizes = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S) center.bindings.sizes(LocalAppWidgetOptions.current) else emptyList()
            val v = if (sizes.isEmpty()) held else held.copy(sizes = sizes)
            WidgetContent(v, RealActions(context, v.tenant, v.server, appWidgetId, center::openIntent))
        }
    }

    override suspend fun providePreview(context: Context, widgetCategory: Int) {
        val v = SampleView.of(context, System.currentTimeMillis())
        provideContent { WidgetContent(v, WidgetActions.None) }
    }

    override fun onCompositionError(context: Context, glanceId: GlanceId, appWidgetId: Int, throwable: Throwable) {
        // The kind of error only: its message may quote what was being drawn.
        Log.e("MusterWidget", "widget $appWidgetId could not be drawn: ${throwable::class.simpleName}")
        super.onCompositionError(context, glanceId, appWidgetId, throwable)
    }

    companion object {
        internal suspend fun redraw(context: Context, appWidgetIds: List<Int>) {
            val manager = GlanceAppWidgetManager(context)
            appWidgetIds.forEach { id -> runCatching { MusterWidget().update(context, manager.getGlanceIdBy(id)) } }
        }

        /** Whether this launcher lets an app offer its widget. */
        fun canOffer(context: Context): Boolean = AppWidgetManager.getInstance(context).isRequestPinAppWidgetSupported

        /** Asks the launcher to offer the widget, showing [tenant]. The person confirms it there. */
        suspend fun offer(context: Context, tenant: String): Boolean {
            val done = PendingIntent.getBroadcast(
                context, 0,
                Intent(context, WidgetPinnedReceiver::class.java)
                    .setData(Uri.fromParts("muster-widget-for", tenant, null)).putExtra(WidgetPinnedReceiver.EXTRA_TENANT, tenant),
                // Mutable: the launcher's answer adds the new widget's id. It is explicit and to this app only.
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            return GlanceAppWidgetManager(context).requestPinGlanceAppWidget(MusterWidgetReceiver::class.java, successCallback = done)
        }

        /**
         * Android 15 and later: the picker shows the widget as it is drawn now,
         * with example data. Android allows about two an hour, so once per
         * version of the app; a refused one is tried at the next open.
         */
        suspend fun publishPreview(context: Context, appVersion: Long) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
            val prefs = context.getSharedPreferences("muster-widget-preview", Context.MODE_PRIVATE)
            if (prefs.getLong("version", -1) == appVersion) return
            val r = runCatching {
                GlanceAppWidgetManager(context).setWidgetPreviews(
                    MusterWidgetReceiver::class, intSetOf(AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN),
                )
            }.getOrNull()
            if (r == GlanceAppWidgetManager.SET_WIDGET_PREVIEWS_RESULT_SUCCESS) prefs.edit { putLong("version", appVersion) }
        }
    }
}

/** 🔴 Placed widgets are bound to this class's NAME: never rename or move it. */
class MusterWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = MusterWidget()

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        // Newly placed, or the phone restarted: what it shows may be old or not there.
        later(context) { it.onWidgetsChanged() }
    }

    /** The launcher gave it another size: the layouts are planned for the size it really has ([WidgetPlan]). */
    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        later(context) { it.onResized(appWidgetId) }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        later(context) {
            it.bindings.forget(appWidgetIds.toList())
            it.onWidgetsChanged(read = false)
        }
    }

    /** Beside Glance's own work for this broadcast, which holds the process (its goAsync, its session's job). */
    private fun later(context: Context, f: suspend (WidgetCenter) -> Unit) {
        val center = WidgetCenter.from(context) ?: return
        CoroutineScope(Dispatchers.Default).launch {
            runCatching { f(center) }.onFailure { Log.w("MusterWidget", "after a widget change: ${it::class.simpleName}") }
        }
    }
}

/** The clock or the time zone was set: what the widgets say about time is drawn again ([WidgetCenter.onClockSet]). */
class WidgetClockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_TIME_CHANGED && intent.action != Intent.ACTION_TIMEZONE_CHANGED) return
        val center = WidgetCenter.from(context) ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                runCatching { center.onClockSet() }
            } finally {
                pending.finish()
            }
        }
    }
}

/** A widget offered from the app's settings was placed: it shows the server it was offered for. */
class WidgetPinnedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val center = WidgetCenter.from(context) ?: return
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val tenant = intent.getStringExtra(EXTRA_TENANT) ?: return
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                center.bindings.choose(id, tenant)
                center.redrawWidgets()
            } finally {
                pending.finish()
            }
            runCatching { center.onWidgetsChanged() }
        }
    }

    internal companion object {
        const val EXTRA_TENANT = "dev.zacx.muster.widget.TENANT"
    }
}
