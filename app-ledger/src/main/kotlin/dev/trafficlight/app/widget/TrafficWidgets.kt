package dev.trafficlight.app.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.AppWidgetId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import dev.trafficlight.app.MainActivity
import dev.trafficlight.app.R
import dev.trafficlight.app.ui.TrafficLedgerPalette
import dev.trafficlight.ledger.model.ByteFormatter
import dev.trafficlight.ledger.model.WidgetSnapshotCodec
import java.io.File
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The single explicit destination shared by every widget instance. */
object WidgetTodayIntent {
    private const val ACTION_OPEN_TODAY_SUFFIX = ".action.OPEN_TODAY"
    const val EXTRA_DESTINATION = "widget_destination"
    const val DESTINATION_TODAY = "today"
    const val EXTRA_RANGE = "range_kind"
    const val EXTRA_ANCHOR_TODAY = "anchor_today"

    fun actionForPackage(packageName: String): String = packageName + ACTION_OPEN_TODAY_SUFFIX

    fun create(context: Context): Intent = Intent(context.applicationContext, MainActivity::class.java).apply {
        action = actionForPackage(context.packageName)
        putExtra(EXTRA_DESTINATION, DESTINATION_TODAY)
        putExtra(EXTRA_RANGE, "DAY")
        putExtra(EXTRA_ANCHOR_TODAY, true)
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
    }
}

data class WidgetPalette(
    val surface: ColorProvider,
    val onSurface: ColorProvider,
    val onSurfaceVariant: ColorProvider,
    val primary: ColorProvider,
    val error: ColorProvider,
    val cellular: ColorProvider,
    val wifi: ColorProvider,
)

object WidgetThemeResolver {
    /** Same resolver as the Compose app; Glance receives plain Material role colors. */
    fun resolve(context: Context, forceDark: Boolean? = null): WidgetPalette {
        val dark = forceDark ?: (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES)
        val scheme = TrafficLedgerPalette.colorScheme(context, darkTheme = dark, dynamicColor = true)
        val data = TrafficLedgerPalette.dataColors(dark)
        return WidgetPalette(
            surface = ColorProvider(scheme.surfaceContainer),
            onSurface = ColorProvider(scheme.onSurface),
            onSurfaceVariant = ColorProvider(scheme.onSurfaceVariant),
            primary = ColorProvider(scheme.primary),
            error = ColorProvider(scheme.error),
            cellular = ColorProvider(data.cellular),
            wifi = ColorProvider(data.wifi),
        )
    }
}

abstract class TrafficWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val store = WidgetSnapshotStore(File(context.applicationContext.filesDir, WidgetSnapshotCoordinator.STATE_DIR))
        val snapshot = withContext(Dispatchers.IO) { store.read() }
        val systemDark = context.applicationContext.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        // Reconcile even if the process was started by a config change and
        // therefore missed Application.onConfigurationChanged.
        withContext(Dispatchers.IO) {
            updateAppWidgetState(context.applicationContext, id) { preferences ->
                preferences[WIDGET_DARK_KEY] = systemDark
            }
        }
        val palette = WidgetThemeResolver.resolve(context)
        val launchIntent = WidgetTodayIntent.create(context)
        val brandName = context.getString(R.string.app_name)
        // provideContent owns the long-lived Glance composition, so it must not
        // be followed by refresh work. Capture the old snapshot above, start
        // the production refresh on an application-process scope, then render
        // that old snapshot immediately.
        WidgetRefreshDispatcher.request(context)
        provideContent {
            // Glance's per-widget Preferences state makes the live session
            // observe updates. Merely calling update() while a session is
            // already active can reuse its last composition.
            val state = currentState<Preferences>()[WIDGET_SNAPSHOT_KEY]
                ?.let(WidgetSnapshotCodec::decode)
            val observed = state ?: snapshot
            val stateDark = currentState<Preferences>()[WIDGET_DARK_KEY]
            val observedPalette = if (stateDark == null) palette else WidgetThemeResolver.resolve(context, stateDark)
            val size = LocalSize.current
            val model = WidgetPresentation.map(
                snapshot = observed,
                nowUtc = Instant.now(),
                widthDp = size.width.value,
                heightDp = size.height.value,
                brandName = brandName,
            )
            TrafficWidgetContent(model, observedPalette, launchIntent)
        }
    }
}

internal val WIDGET_SNAPSHOT_KEY = stringPreferencesKey("widget_snapshot_v1")
internal val WIDGET_DARK_KEY = booleanPreferencesKey("widget_dark")

private object WidgetRefreshDispatcher {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun request(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            // The persisted short gate coalesces the redraw caused by a
            // publish with the request that originated it.
            runCatching { WidgetSnapshotCoordinator(appContext).onWidgetRequested() }
        }
    }
}

// Three distinct entry classes are intentional. Phase 0 proved that one
// shared Glance class behind three receivers can leave a resized provider stale.
class TrafficWidget2x2 : TrafficWidget()
class TrafficWidget4x2 : TrafficWidget()
class TrafficWidget4x4 : TrafficWidget()

class TrafficWidget2x2Receiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TrafficWidget2x2()
}

class TrafficWidget4x2Receiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TrafficWidget4x2()
}

class TrafficWidget4x4Receiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TrafficWidget4x4()
}

/** Enumerates every registered id for every concrete provider, including duplicates. */
suspend fun updateAllTrafficWidgets(context: Context) {
    val glanceManager = GlanceAppWidgetManager(context.applicationContext)
    val appWidgetManager = AppWidgetManager.getInstance(context.applicationContext)
    val dark = context.applicationContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
        Configuration.UI_MODE_NIGHT_YES
    val encoded = withContext(Dispatchers.IO) {
        WidgetSnapshotStore(File(context.applicationContext.filesDir, WidgetSnapshotCoordinator.STATE_DIR))
            .read()?.let(WidgetSnapshotCodec::encode)
    }
    val receivers = listOf(
        TrafficWidget2x2Receiver(),
        TrafficWidget4x2Receiver(),
        TrafficWidget4x4Receiver(),
    )
    for (receiver in receivers) {
        val glanceIds = runCatching {
            glanceManager.getGlanceIds(receiver.glanceAppWidget.javaClass)
        }.getOrElse {
            appWidgetManager.getAppWidgetIds(ComponentName(context, receiver.javaClass))
                .map(::AppWidgetId)
        }
        for (glanceId in glanceIds) {
            updateAppWidgetState(context.applicationContext, glanceId) { preferences ->
                if (encoded == null) preferences.remove(WIDGET_SNAPSHOT_KEY)
                else preferences[WIDGET_SNAPSHOT_KEY] = encoded
                preferences[WIDGET_DARK_KEY] = dark
            }
            receiver.glanceAppWidget.update(context, glanceId)
        }
    }
}

@Composable
private fun TrafficWidgetContent(model: WidgetPresentationModel, palette: WidgetPalette, launch: Intent) {
    val statusColor = when {
        model.statusLine.contains("失败") || model.statusLine.contains("异常") -> palette.error
        model.statusLine.contains("暂停") || model.statusLine.contains("尚未") || model.statusLine.contains("等待") -> palette.primary
        else -> palette.onSurfaceVariant
    }
    Column(
        modifier = GlanceModifier.fillMaxSize()
            .background(palette.surface)
            .clickable(actionStartActivity(launch))
            .semantics { contentDescription = model.spokenSummary }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = if (model.layout == WidgetLayout.LARGE) Alignment.CenterVertically else Alignment.Top,
        horizontalAlignment = Alignment.Start,
    ) {
        when (model.layout) {
            WidgetLayout.COMPACT -> CompactWidget(model, palette, statusColor)
            WidgetLayout.WIDE -> WideWidget(model, palette, statusColor)
            WidgetLayout.LARGE -> LargeWidget(model, palette, statusColor)
        }
    }
}

@Composable
private fun CompactWidget(model: WidgetPresentationModel, palette: WidgetPalette, statusColor: ColorProvider) {
    WidgetTitle(model, palette, 12)
    Text(
        model.total.fullText,
        style = WidgetTextStyles.total(palette.onSurface, 25),
        maxLines = 1,
    )
    MetricLine("蜂窝", model.cellular.fullText, "蜂窝", palette.cellular, palette.onSurface, 12)
    MetricLine("Wi‑Fi", model.wifi.fullText, "Wi‑Fi", palette.wifi, palette.onSurface, 12)
    StatusLines(model, palette, statusColor, 10)
}

@Composable
private fun WideWidget(model: WidgetPresentationModel, palette: WidgetPalette, statusColor: ColorProvider) {
    Row(
        modifier = GlanceModifier.fillMaxSize(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.Start,
    ) {
        Column(
            modifier = GlanceModifier.defaultWeight().padding(end = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalAlignment = Alignment.Start,
        ) {
            WidgetTitle(model, palette, 13)
            Text(model.total.fullText, style = WidgetTextStyles.total(palette.onSurface, 28), maxLines = 1)
            StatusLines(model, palette, statusColor, 10)
        }
        Column(
            modifier = GlanceModifier.defaultWeight(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalAlignment = Alignment.Start,
        ) {
            MetricLine("蜂窝", model.cellular.fullText, "蜂窝", palette.cellular, palette.onSurface, 13)
            Spacer(GlanceModifier.height(4.dp))
            MetricLine("Wi‑Fi", model.wifi.fullText, "Wi‑Fi", palette.wifi, palette.onSurface, 13)
            Spacer(GlanceModifier.height(4.dp))
            Text(model.detailLine, style = WidgetTextStyles.body(palette.onSurfaceVariant, 10), maxLines = 2)
        }
    }
}

@Composable
private fun LargeWidget(model: WidgetPresentationModel, palette: WidgetPalette, statusColor: ColorProvider) {
    WidgetTitle(model, palette, 15)
    Text(model.total.fullText, style = WidgetTextStyles.total(palette.onSurface, 36), maxLines = 1)
    Spacer(GlanceModifier.height(8.dp))
    MetricLine("蜂窝", model.cellular.fullText, "蜂窝", palette.cellular, palette.onSurface, 16)
    Spacer(GlanceModifier.height(6.dp))
    MetricLine("Wi‑Fi", model.wifi.fullText, "Wi‑Fi", palette.wifi, palette.onSurface, 16)
    Spacer(GlanceModifier.height(10.dp))
    StatusLines(model, palette, statusColor, 12)
}

@Composable
private fun WidgetTitle(model: WidgetPresentationModel, palette: WidgetPalette, size: Int) {
    Text(
        model.title,
        style = WidgetTextStyles.title(palette.primary, size),
        maxLines = 1,
    )
}

@Composable
private fun MetricLine(
    label: String,
    amount: String,
    spokenLabel: String,
    labelColor: ColorProvider,
    amountColor: ColorProvider,
    size: Int,
) {
    Row(
        modifier = GlanceModifier.fillMaxWidth().semantics { contentDescription = "$spokenLabel $amount" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.Start,
    ) {
        Text(label, style = TextStyle(color = labelColor, fontSize = size.sp, fontWeight = FontWeight.Bold), maxLines = 1)
        Spacer(GlanceModifier.width(7.dp))
        Text(amount, style = WidgetTextStyles.body(amountColor, size, FontWeight.Medium), maxLines = 1)
    }
}

@Composable
private fun StatusLines(model: WidgetPresentationModel, palette: WidgetPalette, statusColor: ColorProvider, size: Int) {
    Text(model.statusLine, style = WidgetTextStyles.body(statusColor, size, FontWeight.Medium), maxLines = 2)
    Text(model.detailLine, style = WidgetTextStyles.body(palette.onSurfaceVariant, size), maxLines = 1)
}

private object WidgetTextStyles {
    fun title(color: ColorProvider, size: Int) = TextStyle(color = color, fontSize = size.sp, fontWeight = FontWeight.Bold)
    fun total(color: ColorProvider, size: Int) = TextStyle(color = color, fontSize = size.sp, fontWeight = FontWeight.Bold)
    fun body(color: ColorProvider, size: Int, weight: FontWeight = FontWeight.Normal) =
        TextStyle(color = color, fontSize = size.sp, fontWeight = weight)
}
