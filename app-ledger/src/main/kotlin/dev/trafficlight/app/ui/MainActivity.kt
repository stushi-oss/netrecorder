package dev.trafficlight.app

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import dev.trafficlight.app.domain.FoldAxis
import dev.trafficlight.app.domain.FoldObservation
import dev.trafficlight.app.domain.FoldState
import dev.trafficlight.app.domain.RectDp
import dev.trafficlight.app.platform.AppIconResolver
import dev.trafficlight.app.ui.LedgerViewModel
import dev.trafficlight.app.ui.LedgerViewModelFactory
import dev.trafficlight.app.ui.TrafficRoot
import dev.trafficlight.app.widget.WidgetTodayIntent
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val viewModel: LedgerViewModel by viewModels { LedgerViewModelFactory(application) }
    private val foldObservation = MutableStateFlow<FoldObservation?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val icons = AppIconResolver(this)
        observeWindowLayout()
        observeMinuteChanges()
        setContent {
            val fold by foldObservation.collectAsState()
            TrafficRoot(
                viewModel = viewModel,
                foldObservation = fold,
                icons = icons,
                onExit = ::finish,
                onOpenUsageSettings = ::openUsageAccessSettings,
            )
        }
        handleWidgetIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleWidgetIntent(intent)
    }

    private fun handleWidgetIntent(intent: Intent?) {
        if (intent?.action != WidgetTodayIntent.actionForPackage(packageName)) return
        if (intent.getStringExtra(WidgetTodayIntent.EXTRA_DESTINATION) != WidgetTodayIntent.DESTINATION_TODAY) return
        if (intent.getStringExtra(WidgetTodayIntent.EXTRA_RANGE) != "DAY" ||
            !intent.getBooleanExtra(WidgetTodayIntent.EXTRA_ANCHOR_TODAY, false)
        ) return
        viewModel.onWidgetOpenToday()
    }

    override fun onResume() {
        super.onResume()
        // Returning from the system usage-access page always rechecks AppOps.
        viewModel.onForeground()
    }

    private fun observeWindowLayout() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                WindowInfoTracker.getOrCreate(this@MainActivity)
                    .windowLayoutInfo(this@MainActivity)
                    .collect { layout ->
                        val density = resources.displayMetrics.density.coerceAtLeast(1f)
                        val features = layout.displayFeatures.filterIsInstance<FoldingFeature>()
                        val selected = features.firstOrNull { it.isSeparating }
                            ?: features.firstOrNull { it.state == FoldingFeature.State.HALF_OPENED }
                        foldObservation.value = selected?.let { feature ->
                            val b = feature.bounds
                            FoldObservation(
                                axis = if (feature.orientation == FoldingFeature.Orientation.VERTICAL) FoldAxis.VERTICAL else FoldAxis.HORIZONTAL,
                                boundsDp = RectDp(b.left / density, b.top / density, b.right / density, b.bottom / density),
                                isSeparating = feature.isSeparating,
                                state = if (feature.state == FoldingFeature.State.HALF_OPENED) FoldState.HALF_OPENED else FoldState.FLAT,
                            )
                        }
                    }
            }
        }
    }

    private fun observeMinuteChanges() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    val now = System.currentTimeMillis()
                    delay(60_000L - (now % 60_000L) + 350L)
                    viewModel.onMinuteTick()
                }
            }
        }
    }

    private fun openUsageAccessSettings() {
        // This is the only authorization action. It never toggles AppOps or any
        // other system setting from inside the application.
        val packageIntent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:$packageName"))
        try {
            startActivity(packageIntent)
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        Log.i("TrafficLedgerUi", "opened system usage-access settings")
    }
}
