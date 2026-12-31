package dev.trafficlight.ledger.android

import android.app.AppOpsManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Process
import android.os.SystemClock
import dev.trafficlight.ledger.model.RawBytes
import dev.trafficlight.ledger.model.RawComponent
import dev.trafficlight.ledger.model.Transport
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A platform answer. Missing evidence is never represented as numeric zero. */
sealed interface QueryOutcome<out T> {
    data class Present<T>(val value: T) : QueryOutcome<T>
    data object Denied : QueryOutcome<Nothing>
    data class Error<T>(val reason: String, val partial: T? = null) : QueryOutcome<T>
}

data class UidSample(
    val components: List<RawComponent>,
    val bucketCount: Int,
)

data class NetworkQuery(
    val transport: Transport,
    val startUtc: Instant,
    val endUtcExclusive: Instant,
) {
    init {
        require(startUtc.isBefore(endUtcExclusive)) { "network query must be a non-empty half-open window" }
        require(startUtc.toEpochMilli() < endUtcExclusive.toEpochMilli()) { "window has no millisecond duration" }
    }
}

data class TransportObservation(
    val query: NetworkQuery,
    val subscriberId: String? = null,
    val device: QueryOutcome<RawBytes>,
    val deviceElapsedMs: Long,
    val uid: QueryOutcome<UidSample>,
    val uidElapsedMs: Long,
) {
    val totalElapsedMs: Long get() = deviceElapsedMs + uidElapsedMs
}

fun interface UsageAccess {
    suspend fun isGranted(): Boolean
}

/** Production boundary implemented by the Android NetworkStats gateway. */
fun interface NetworkStatsGateway {
    suspend fun query(query: NetworkQuery): TransportObservation
}

class AndroidUsageAccess(context: Context) : UsageAccess {
    private val appContext = context.applicationContext
    private val appOps = appContext.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager

    override suspend fun isGranted(): Boolean {
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                appContext.packageName,
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                appContext.packageName,
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }
}

/**
 * Queries only public NetworkStatsManager APIs for the two supported
 * transports. {@code null} is deliberately and explicitly used as the public
 * subscriber id path; no subscriber or hidden telephony API is consulted.
 */
class AndroidNetworkStatsGateway(context: Context) : NetworkStatsGateway {
    private val manager = context.applicationContext
        .getSystemService(Context.NETWORK_STATS_SERVICE) as NetworkStatsManager

    override suspend fun query(query: NetworkQuery): TransportObservation = withContext(Dispatchers.IO) {
        val networkType = when (query.transport) {
            Transport.CELLULAR -> NetworkCapabilities.TRANSPORT_CELLULAR
            Transport.WIFI -> NetworkCapabilities.TRANSPORT_WIFI
        }
        val deviceStart = SystemClock.elapsedRealtimeNanos()
        val device = queryDevice(networkType, query)
        val deviceElapsed = elapsedMillis(deviceStart)
        val uidStart = SystemClock.elapsedRealtimeNanos()
        val uid = queryUids(networkType, query)
        val uidElapsed = elapsedMillis(uidStart)
        TransportObservation(
            query = query,
            subscriberId = null,
            device = device,
            deviceElapsedMs = deviceElapsed,
            uid = uid,
            uidElapsedMs = uidElapsed,
        )
    }

    @Suppress("DEPRECATION")
    private fun queryDevice(networkType: Int, query: NetworkQuery): QueryOutcome<RawBytes> = try {
        val bucket = manager.querySummaryForDevice(
            networkType,
            null,
            query.startUtc.toEpochMilli(),
            query.endUtcExclusive.toEpochMilli(),
        ) ?: return QueryOutcome.Error("querySummaryForDevice returned null")
        if (bucket.txBytes < 0L || bucket.rxBytes < 0L) {
            QueryOutcome.Error("negative device counter: tx=${bucket.txBytes} rx=${bucket.rxBytes}")
        } else {
            QueryOutcome.Present(RawBytes(bucket.txBytes, bucket.rxBytes))
        }
    } catch (denied: SecurityException) {
        QueryOutcome.Denied
    } catch (error: Exception) {
        QueryOutcome.Error(error.describe())
    }

    @Suppress("DEPRECATION")
    private fun queryUids(networkType: Int, query: NetworkQuery): QueryOutcome<UidSample> {
        val totals = linkedMapOf<Int, LongArray>()
        var bucketCount = 0
        fun partial() = UidSample(
            totals.entries.sortedBy { it.key }.map { (uid, bytes) ->
                RawComponent(uid, RawBytes(bytes[0], bytes[1]))
            },
            bucketCount,
        )
        return try {
            manager.querySummary(
                networkType,
                null,
                query.startUtc.toEpochMilli(),
                query.endUtcExclusive.toEpochMilli(),
            ).use { summary ->
                val bucket = NetworkStats.Bucket()
                while (summary.hasNextBucket()) {
                    summary.getNextBucket(bucket)
                    if (bucket.txBytes < 0L || bucket.rxBytes < 0L) {
                        throw IllegalArgumentException(
                            "negative UID counter for ${bucket.uid}: tx=${bucket.txBytes} rx=${bucket.rxBytes}",
                        )
                    }
                    val current = totals[bucket.uid] ?: longArrayOf(0L, 0L)
                    val tx = Math.addExact(current[0], bucket.txBytes)
                    val rx = Math.addExact(current[1], bucket.rxBytes)
                    current[0] = tx
                    current[1] = rx
                    totals[bucket.uid] = current
                    bucketCount += 1
                }
                QueryOutcome.Present(partial())
            }
        } catch (denied: SecurityException) {
            QueryOutcome.Denied
        } catch (error: Exception) {
            QueryOutcome.Error(
                reason = error.describe(),
                partial = partial().takeIf { it.bucketCount > 0 },
            )
        }
    }

    private fun elapsedMillis(startedNanos: Long): Long =
        ((SystemClock.elapsedRealtimeNanos() - startedNanos).coerceAtLeast(0L) / 1_000_000L)

    private fun Exception.describe(): String =
        "${javaClass.simpleName}: ${message.orEmpty().take(240)}"
}
