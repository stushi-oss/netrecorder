package dev.trafficlight.ledger.model

import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate

/** Compact, serializable subset of [DataQuality]; detailed windows stay in the ledger. */
data class WidgetQuality(
    val sourceStatus: SourceStatus,
    val coverageStatus: CoverageStatus,
    val consistency: Consistency,
    val gapCount: Int,
    val hasProvisionalValue: Boolean,
) {
    init {
        require(gapCount >= 0) { "gap count must be non-negative" }
    }

    companion object {
        val UNKNOWN = WidgetQuality(
            SourceStatus.UNKNOWN,
            CoverageStatus.UNKNOWN,
            Consistency.NOT_ASSESSABLE,
            gapCount = 0,
            hasProvisionalValue = false,
        )
    }
}

fun DataQuality.toWidgetQuality(): WidgetQuality = WidgetQuality(
    sourceStatus = sourceStatus,
    coverageStatus = coverageStatus,
    consistency = consistency,
    gapCount = gapCount,
    hasProvisionalValue = hasProvisionalValue,
)

data class WidgetUsageSnapshot(
    val acceptedBytes: BigBytes?,
    val provisionalBytes: BigBytes?,
    val quality: WidgetQuality,
) {
    val observedBytes: BigBytes?
        get() {
            val parts = listOfNotNull(acceptedBytes, provisionalBytes)
            return if (parts.isEmpty()) null else parts.drop(1).fold(parts.first(), BigBytes::plus)
        }

    val hasAccepted: Boolean get() = acceptedBytes != null
    val hasProvisional: Boolean get() = provisionalBytes != null

    companion object {
        val UNKNOWN = WidgetUsageSnapshot(null, null, WidgetQuality.UNKNOWN)
    }
}

enum class WidgetRefreshOutcome { SUCCESS, DENIED, ERROR, CLOCK_REGRESSION }

data class WidgetRefreshAttempt(val outcome: WidgetRefreshOutcome, val occurredAtUtc: Instant)

/**
 * Versioned immutable today snapshot. Null bytes mean unknown; known zero is
 * [BigBytes.ZERO]. [generation] is claimed before asynchronous work and makes
 * publication monotonic, so a slow old computation cannot replace newer data.
 */
data class WidgetSnapshot(
    val schemaVersion: Int = SCHEMA_VERSION,
    val generation: Long,
    val ledgerId: String?,
    val zoneId: String?,
    val ledgerDay: LocalDate?,
    val generatedAtUtc: Instant,
    val cellular: WidgetUsageSnapshot,
    val wifi: WidgetUsageSnapshot,
    val firstPartial: Boolean,
    val accessPaused: Boolean,
    val lastSuccessAtUtc: Instant?,
    val latestAttempt: WidgetRefreshAttempt?,
) {
    init {
        require(schemaVersion == SCHEMA_VERSION) { "unsupported widget snapshot schema" }
        require(generation > 0) { "widget snapshot generation must be positive" }
        require((zoneId == null) == (ledgerDay == null)) { "zone and ledger day must be known together" }
    }

    val hasAnyObservedBytes: Boolean get() = cellular.observedBytes != null || wifi.observedBytes != null

    companion object {
        const val SCHEMA_VERSION = 1

        fun unknown(
            generation: Long,
            generatedAtUtc: Instant,
            accessPaused: Boolean,
            attempt: WidgetRefreshAttempt?,
        ) = WidgetSnapshot(
            generation = generation,
            ledgerId = null,
            zoneId = null,
            ledgerDay = null,
            generatedAtUtc = generatedAtUtc,
            cellular = WidgetUsageSnapshot.UNKNOWN,
            wifi = WidgetUsageSnapshot.UNKNOWN,
            firstPartial = false,
            accessPaused = accessPaused,
            lastSuccessAtUtc = null,
            latestAttempt = attempt,
        )
    }
}

/**
 * Versioned private-file representation. Unknown values and explicit zero are
 * encoded differently; malformed or future-version files are rejected whole.
 */
object WidgetSnapshotCodec {
    private const val HEADER = "traffic-light-widget-snapshot"
    private const val NULL = "-"

    fun encode(snapshot: WidgetSnapshot): String = buildString {
        require(snapshot.schemaVersion == WidgetSnapshot.SCHEMA_VERSION)
        appendLine(HEADER)
        appendLine("schema=${snapshot.schemaVersion}")
        appendLine("generation=${snapshot.generation}")
        appendLine("ledger=${snapshot.ledgerId.encodedNullable()}")
        appendLine("zone=${snapshot.zoneId.encodedNullable()}")
        appendLine("day=${snapshot.ledgerDay?.toEpochDay() ?: NULL}")
        appendLine("generated=${snapshot.generatedAtUtc.toEpochMilli()}")
        appendLine("success=${snapshot.lastSuccessAtUtc?.toEpochMilli() ?: NULL}")
        appendLine("firstPartial=${snapshot.firstPartial}")
        appendLine("paused=${snapshot.accessPaused}")
        appendLine("attempt=${encodeAttempt(snapshot.latestAttempt)}")
        appendLine("cellular=${encodeUsage(snapshot.cellular)}")
        appendLine("wifi=${encodeUsage(snapshot.wifi)}")
    }

    fun decode(raw: String): WidgetSnapshot? = runCatching {
        val lines = raw.trimEnd().lines()
        require(lines.firstOrNull() == HEADER)
        val values = lines.drop(1).associate { line ->
            val index = line.indexOf('=')
            require(index > 0)
            line.substring(0, index) to line.substring(index + 1)
        }
        require(values["schema"]?.toIntOrNull() == WidgetSnapshot.SCHEMA_VERSION)
        WidgetSnapshot(
            schemaVersion = values.getValue("schema").toInt(),
            generation = values.getValue("generation").toLong().also { require(it > 0) },
            ledgerId = values.getValue("ledger").decodedNullable(),
            zoneId = values.getValue("zone").decodedNullable(),
            ledgerDay = values.getValue("day").let { if (it == NULL) null else LocalDate.ofEpochDay(it.toLong()) },
            generatedAtUtc = Instant.ofEpochMilli(values.getValue("generated").toLong()),
            cellular = decodeUsage(values.getValue("cellular")),
            wifi = decodeUsage(values.getValue("wifi")),
            firstPartial = values.getValue("firstPartial").toBooleanStrict(),
            accessPaused = values.getValue("paused").toBooleanStrict(),
            lastSuccessAtUtc = values.getValue("success").let {
                if (it == NULL) null else Instant.ofEpochMilli(it.toLong())
            },
            latestAttempt = decodeAttempt(values.getValue("attempt")),
        )
    }.getOrNull()

    private fun encodeUsage(usage: WidgetUsageSnapshot): String = listOf(
        encodeBytes(usage.acceptedBytes),
        encodeBytes(usage.provisionalBytes),
        usage.quality.sourceStatus.name,
        usage.quality.coverageStatus.name,
        usage.quality.consistency.name,
        usage.quality.gapCount.toString(),
        usage.quality.hasProvisionalValue.toString(),
    ).joinToString("|")

    private fun decodeUsage(raw: String): WidgetUsageSnapshot {
        val parts = raw.split('|')
        require(parts.size == 7)
        return WidgetUsageSnapshot(
            acceptedBytes = decodeBytes(parts[0]),
            provisionalBytes = decodeBytes(parts[1]),
            quality = WidgetQuality(
                sourceStatus = SourceStatus.valueOf(parts[2]),
                coverageStatus = CoverageStatus.valueOf(parts[3]),
                consistency = Consistency.valueOf(parts[4]),
                gapCount = parts[5].toInt(),
                hasProvisionalValue = parts[6].toBooleanStrict(),
            ),
        )
    }

    private fun encodeBytes(bytes: BigBytes?): String =
        if (bytes == null) NULL else "${bytes.txBytes},${bytes.rxBytes}"

    private fun decodeBytes(raw: String): BigBytes? {
        if (raw == NULL) return null
        val parts = raw.split(',')
        require(parts.size == 2)
        return BigBytes(BigInteger(parts[0]), BigInteger(parts[1]))
    }

    private fun encodeAttempt(attempt: WidgetRefreshAttempt?): String =
        if (attempt == null) NULL else "${attempt.outcome.name},${attempt.occurredAtUtc.toEpochMilli()}"

    private fun decodeAttempt(raw: String): WidgetRefreshAttempt? {
        if (raw == NULL) return null
        val parts = raw.split(',')
        require(parts.size == 2)
        return WidgetRefreshAttempt(WidgetRefreshOutcome.valueOf(parts[0]), Instant.ofEpochMilli(parts[1].toLong()))
    }

    private fun String?.encodedNullable(): String = this ?: NULL
    private fun String.decodedNullable(): String? = takeUnless { it == NULL }
}

/** Builds today's snapshot through the sole query engine; no aggregation is reimplemented here. */
object WidgetSnapshotFactory {
    suspend fun build(
        meta: LedgerMeta?,
        store: LedgerReadStore,
        nowUtc: Instant,
        accessPaused: Boolean,
        generation: Long,
        previous: WidgetSnapshot?,
        attempt: WidgetRefreshAttempt? = null,
        markSuccess: Boolean = false,
    ): WidgetSnapshot {
        val now = Instant.ofEpochMilli(nowUtc.toEpochMilli())
        if (meta == null) {
            val carried = previous?.takeIf { it.ledgerId == null && it.zoneId == null && it.ledgerDay == null }
            return WidgetSnapshot.unknown(
                generation = generation,
                generatedAtUtc = now,
                accessPaused = accessPaused,
                attempt = attempt ?: carried?.latestAttempt,
            ).copy(lastSuccessAtUtc = carried?.lastSuccessAtUtc)
        }
        val engine = LedgerQueryEngine(store) { now }
        val today = now.atZone(meta.zoneId).toLocalDate()
        val window = engine.resolve(PeriodRequest(RangeKind.DAY, today, meta.ledgerId))
        val overview = engine.overview(window)
        val qualities = listOf(overview.cellular.quality, overview.wifi.quality)
        val previousForLedger = previous?.takeIf {
            it.schemaVersion == WidgetSnapshot.SCHEMA_VERSION && it.ledgerId == meta.ledgerId.value
        }
        return WidgetSnapshot(
            generation = generation,
            ledgerId = meta.ledgerId.value,
            zoneId = meta.zoneId.id,
            ledgerDay = today,
            generatedAtUtc = now,
            cellular = WidgetUsageSnapshot(
                acceptedBytes = overview.cellular.acceptedBytes,
                provisionalBytes = overview.cellular.provisionalBytes,
                quality = overview.cellular.quality.toWidgetQuality(),
            ),
            wifi = WidgetUsageSnapshot(
                acceptedBytes = overview.wifi.acceptedBytes,
                provisionalBytes = overview.wifi.provisionalBytes,
                quality = overview.wifi.quality.toWidgetQuality(),
            ),
            firstPartial = TrafficQualitySemantics.isFirstPartial(meta, window, qualities),
            accessPaused = accessPaused,
            lastSuccessAtUtc = if (markSuccess) now else previousForLedger?.lastSuccessAtUtc,
            latestAttempt = attempt ?: previousForLedger?.latestAttempt,
        )
    }
}
