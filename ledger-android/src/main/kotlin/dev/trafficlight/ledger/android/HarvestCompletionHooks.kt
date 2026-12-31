package dev.trafficlight.ledger.android

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One in-process completion observer. The production app registers a snapshot
 * publisher; ledger-android never knows about Glance or widget classes.
 */
object HarvestCompletionHooks {
    private val mutex = Mutex()
    private var lastRunId: String? = null

    @Volatile
    private var observer: (suspend (HarvestReport) -> Unit)? = null

    fun install(observer: suspend (HarvestReport) -> Unit) {
        this.observer = observer
    }

    fun clearForTests() {
        observer = null
        lastRunId = null
    }

    /** Duplicate notifications from the same immutable run are ignored. */
    suspend fun notifyCompleted(report: HarvestReport) {
        val listener = mutex.withLock {
            if (lastRunId == report.runId) return
            lastRunId = report.runId
            observer
        }
        listener?.invoke(report)
    }
}
