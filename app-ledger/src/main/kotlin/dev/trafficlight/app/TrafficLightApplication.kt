package dev.trafficlight.app

import android.app.Application
import android.content.res.Configuration
import dev.trafficlight.app.widget.WidgetSnapshotCoordinator
import dev.trafficlight.app.widget.updateAllTrafficWidgets
import dev.trafficlight.ledger.android.HarvestCompletionHooks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Registers the single production snapshot observer before WorkManager can run. */
class TrafficLightApplication : Application() {
    private val redrawScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var lastNightMode: Boolean? = null

    override fun onCreate() {
        super.onCreate()
        lastNightMode = isNight(resources.configuration)
        val coordinator by lazy { WidgetSnapshotCoordinator(this) }
        HarvestCompletionHooks.install { report -> coordinator.onHarvestCompleted(report) }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val night = isNight(newConfig)
        if (lastNightMode != null && lastNightMode != night) {
            // Glance content observes this role switch through widget state;
            // no additional alarm, service or scheduler is involved.
            redrawScope.launch { updateAllTrafficWidgets(this@TrafficLightApplication) }
        }
        lastNightMode = night
    }

    private fun isNight(configuration: Configuration): Boolean =
        configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
}
