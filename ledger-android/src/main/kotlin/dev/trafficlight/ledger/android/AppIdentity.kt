package dev.trafficlight.ledger.android

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Process
import dev.trafficlight.ledger.data.RoomLedgerRepository
import dev.trafficlight.ledger.model.AppIdentity
import dev.trafficlight.ledger.model.AttributionResolution
import dev.trafficlight.ledger.model.EpochId
import dev.trafficlight.ledger.model.InstallationEpoch
import dev.trafficlight.ledger.model.PresentationSnapshot
import dev.trafficlight.ledger.model.SnapshotId
import dev.trafficlight.ledger.model.SubjectId
import dev.trafficlight.ledger.model.UidClassifier
import java.security.MessageDigest
import java.time.Instant

data class VisibleApp(
    val androidUserId: Int,
    val packageName: String,
    val uid: Int,
    val label: String,
    val iconKey: String,
    val versionName: String,
    val firstInstallUtc: Instant,
    val lastUpdateUtc: Instant,
    val platformPackagesForUid: List<String>,
)

data class AppInventoryObservation(
    val observedAtUtc: Instant,
    val currentAndroidUser: Int,
    val apps: List<VisibleApp>,
    val scanSucceeded: Boolean,
    val error: String?,
    val ownerLookupFailures: Int,
) {
    companion object {
        fun unavailable(observedAt: Instant, reason: String) = AppInventoryObservation(
            observedAtUtc = observedAt,
            currentAndroidUser = Process.myUid() / 100_000,
            apps = emptyList(),
            scanSucceeded = false,
            error = reason,
            ownerLookupFailures = 0,
        )
    }
}

/** A verified period in which one visible package owned a raw UID. */
data class UidOwnership(
    val rawUid: Int,
    val androidUserId: Int,
    val subjectId: SubjectId,
    val packageName: String,
    val validFromUtc: Instant,
    val validUntilUtcExclusive: Instant?,
) {
    fun covers(startUtc: Instant, endUtcExclusive: Instant): Boolean =
        !validFromUtc.isAfter(startUtc) &&
            (validUntilUtcExclusive == null || !validUntilUtcExclusive.isBefore(endUtcExclusive))
}

data class ResolvedInventory(
    val observation: AppInventoryObservation,
    val ownership: Map<Int, UidOwnership>,
    val identitiesRecorded: Int,
    val epochsRecorded: Int,
    val epochsRotated: Int,
    val sharedUids: Set<Int>,
)

fun interface InventoryCollector {
    suspend fun collect(observedAt: Instant): ResolvedInventory
}

interface PlatformPackageReader {
    fun observe(observedAt: Instant): AppInventoryObservation
}

interface InstallationDirectory {
    suspend fun epochsForUid(rawUid: Int): List<InstallationEpoch>
    suspend fun recordIdentity(identity: AppIdentity)
    suspend fun recordEpoch(epoch: InstallationEpoch)
    suspend fun rotateEpoch(previousEpochId: EpochId, replacement: InstallationEpoch)
    suspend fun recordPresentation(snapshot: PresentationSnapshot)
}

class RoomInstallationDirectory(
    private val repository: RoomLedgerRepository,
) : InstallationDirectory {
    override suspend fun epochsForUid(rawUid: Int): List<InstallationEpoch> = repository.epochsForUid(rawUid)
    override suspend fun recordIdentity(identity: AppIdentity) = repository.recordIdentity(identity)
    override suspend fun recordEpoch(epoch: InstallationEpoch) = repository.recordEpoch(epoch)
    override suspend fun rotateEpoch(previousEpochId: EpochId, replacement: InstallationEpoch) =
        repository.rotateEpoch(previousEpochId, replacement)
    override suspend fun recordPresentation(snapshot: PresentationSnapshot) {
        val latest = repository.presentationSnapshots(snapshot.subjectId)
            .maxWithOrNull(compareBy<PresentationSnapshot> { it.observedAtUtc }.thenBy { it.snapshotId.value })
        if (latest?.label == snapshot.label && latest.iconKey == snapshot.iconKey) return
        repository.recordPresentation(snapshot)
    }
}

/**
 * Uses only public PackageManager APIs. The production library declares the
 * owner-approved QUERY_ALL_PACKAGES permission so ordinary installed apps,
 * including silent/service-only apps, are not dropped by the default or
 * launcher visibility filters. Android users, protected/disabled components,
 * and platform-specific policy exclusions can still differ from a shell
 * inventory, so the result is never a claim to have enumerated every package
 * on the device or in other Android users. The permission is sensitive and is
 * not evidence of Play, privacy, or release approval.
 */
class AndroidPackageReader(context: Context) : PlatformPackageReader {
    private val packageManager = context.applicationContext.packageManager

    override fun observe(observedAt: Instant): AppInventoryObservation {
        val currentUser = Process.myUid() / 100_000
        return try {
            @Suppress("DEPRECATION")
            val applications = packageManager.getInstalledApplications(0)
                .sortedBy { it.packageName }
            var lookupFailures = 0
            val apps = applications.mapNotNull { info -> observeApplication(info, observedAt, currentUser, onFailure = { lookupFailures += 1 }) }
            AppInventoryObservation(
                observedAtUtc = observedAt,
                currentAndroidUser = currentUser,
                apps = apps,
                scanSucceeded = true,
                error = null,
                ownerLookupFailures = lookupFailures,
            )
        } catch (error: Exception) {
            AppInventoryObservation.unavailable(observedAt, error.describe())
        }
    }

    @Suppress("DEPRECATION")
    private fun observeApplication(
        info: ApplicationInfo,
        observedAt: Instant,
        currentUser: Int,
        onFailure: () -> Unit,
    ): VisibleApp? = try {
        val packageInfo = packageManager.getPackageInfo(info.packageName, 0)
        val owners = packageManager.getPackagesForUid(info.uid)?.toList().orEmpty()
        if (owners.isEmpty()) onFailure()
        val label = runCatching { info.loadLabel(packageManager).toString().trim() }
            .getOrNull().orEmpty().ifBlank { info.packageName }.take(256)
        val firstInstall = packageInfo.firstInstallTime.takeIf { it > 0L }?.let(Instant::ofEpochMilli) ?: observedAt
        val lastUpdate = packageInfo.lastUpdateTime.takeIf { it > 0L }?.let(Instant::ofEpochMilli) ?: firstInstall
        val versionName = packageInfo.versionName.orEmpty().take(128)
        val material = listOf(currentUser, info.packageName, versionName, lastUpdate.toEpochMilli())
            .joinToString("|")
        VisibleApp(
            androidUserId = currentUser,
            packageName = info.packageName,
            uid = info.uid,
            label = label,
            // UI icon-content capture is deliberately deferred. This opaque
            // key identifies the observed version without inventing content.
            iconKey = "pending-icon-content:${sha256(material).take(40)}",
            versionName = versionName,
            firstInstallUtc = firstInstall,
            lastUpdateUtc = lastUpdate,
            platformPackagesForUid = owners.distinct().sorted(),
        )
    } catch (_: Exception) {
        onFailure()
        null
    }
}

class IdentitySynchronizer(private val directory: InstallationDirectory) {
    suspend fun synchronize(observation: AppInventoryObservation): ResolvedInventory {
        val ownership = linkedMapOf<Int, UidOwnership>()
        val shared = linkedSetOf<Int>()
        var identities = 0
        var epochs = 0
        var rotations = 0
        observation.apps.sortedWith(compareBy<VisibleApp> { it.uid }.thenBy { it.packageName }).forEach { app ->
            val subject = subjectId(app.androidUserId, app.packageName)
            directory.recordIdentity(AppIdentity.application(subject, app.androidUserId, app.packageName))
            identities += 1
            directory.recordPresentation(
                PresentationSnapshot(
                    snapshotId = SnapshotId("pres-${sha256("${subject.value}|${app.label}|${app.iconKey}|${observation.observedAtUtc.toEpochMilli()}").take(32)}"),
                    subjectId = subject,
                    observedAtUtc = observation.observedAtUtc,
                    label = app.label,
                    iconKey = app.iconKey,
                ),
            )
        }

        observation.apps.groupBy { it.uid }.toSortedMap().forEach { (rawUid, apps) ->
            val platformOwners = apps.flatMap { it.platformPackagesForUid }.distinct()
            val knownShared = apps.size > 1 || platformOwners.size > 1
            if (knownShared) {
                shared += rawUid
                return@forEach
            }
            val app = apps.singleOrNull() ?: return@forEach
            // An empty PackageManager ownership result is missing evidence,
            // so it cannot create an exclusive application epoch.
            if (app.platformPackagesForUid.isEmpty()) return@forEach
            val subject = subjectId(app.androidUserId, app.packageName)
            val existing = directory.epochsForUid(rawUid)
            val active = existing.filter { it.validUntilUtcExclusive == null }
            val same = existing.firstOrNull {
                it.subjectId == subject && it.validFromUtc == app.firstInstallUtc && it.validUntilUtcExclusive == null
            }
            when {
                same != null -> {
                    ownership[rawUid] = UidOwnership(rawUid, app.androidUserId, subject, app.packageName, same.validFromUtc, null)
                }
                active.size > 1 -> {
                    shared += rawUid
                }
                active.size == 1 -> {
                    val previous = active.single()
                    val earliest = maxOf(app.firstInstallUtc, previous.validFromUtc.plusMillis(1))
                    if (!earliest.isAfter(observation.observedAtUtc)) {
                        val replacement = InstallationEpoch(
                            epochId = epochId(rawUid, subject, earliest),
                            subjectId = subject,
                            androidUserId = app.androidUserId,
                            rawUid = rawUid,
                            validFromUtc = earliest,
                            validUntilUtcExclusive = null,
                            mappingRevision = previous.mappingRevision + 1,
                        )
                        directory.rotateEpoch(previous.epochId, replacement)
                        rotations += 1
                        epochs += 1
                        ownership[rawUid] = UidOwnership(rawUid, app.androidUserId, subject, app.packageName, earliest, null)
                    }
                }
                else -> {
                    // If an earlier epoch with the same install boundary was
                    // rotated closed, a fresh observation boundary is needed.
                    val reusedBoundary = existing.any { it.subjectId == subject && it.validFromUtc == app.firstInstallUtc }
                    val start = if (reusedBoundary) observation.observedAtUtc else app.firstInstallUtc
                    val epoch = InstallationEpoch(
                        epochId = epochId(rawUid, subject, start),
                        subjectId = subject,
                        androidUserId = app.androidUserId,
                        rawUid = rawUid,
                        validFromUtc = start,
                        validUntilUtcExclusive = null,
                        mappingRevision = (existing.maxOfOrNull { it.mappingRevision } ?: 0) + 1,
                    )
                    directory.recordEpoch(epoch)
                    epochs += 1
                    ownership[rawUid] = UidOwnership(rawUid, app.androidUserId, subject, app.packageName, start, null)
                }
            }
        }
        return ResolvedInventory(observation, ownership, identities, epochs, rotations, shared)
    }

    companion object {
        fun subjectId(androidUserId: Int, packageName: String): SubjectId =
            SubjectId("app-${sha256("$androidUserId|$packageName").take(32)}")

        private fun epochId(rawUid: Int, subjectId: SubjectId, from: Instant): EpochId =
            EpochId("uid-${sha256("$rawUid|${subjectId.value}|${from.toEpochMilli()}").take(36)}")
    }
}

class AppInventoryCollector(
    private val reader: PlatformPackageReader,
    private val synchronizer: IdentitySynchronizer,
) : InventoryCollector {
    override suspend fun collect(observedAt: Instant): ResolvedInventory =
        synchronizer.synchronize(reader.observe(observedAt))
}

/** Resolves a raw UID for one whole cell without extrapolating current owners backwards. */
class WindowAttributionResolver(private val inventory: ResolvedInventory) {
    fun resolve(rawUid: Int, startUtc: Instant, endUtcExclusive: Instant): AttributionResolution {
        if (rawUid < UidClassifier.FIRST_APPLICATION_UID) {
            return UidClassifier.classifyWithoutApplication(rawUid)
        }
        val androidUser = rawUid / 100_000
        if (androidUser != inventory.observation.currentAndroidUser) {
            return AttributionResolution.otherUser(rawUid, "not visible to the current Android user")
        }
        val owned = inventory.ownership[rawUid]
        if (owned != null) {
            return if (owned.covers(startUtc, endUtcExclusive)) {
                AttributionResolution.app(rawUid, owned.subjectId)
            } else {
                AttributionResolution.ambiguous(rawUid, "ownership epoch does not cover the complete cell")
            }
        }
        val apps = inventory.observation.apps.filter { it.uid == rawUid }
        val platformOwners = apps.flatMap { it.platformPackagesForUid }.distinct()
        return when {
            apps.size > 1 || platformOwners.size > 1 || rawUid in inventory.sharedUids ->
                AttributionResolution.shared(rawUid, "UID is shared by multiple visible packages")
            !inventory.observation.scanSucceeded ->
                AttributionResolution.unmapped(rawUid).copy(detail = "package visibility scan failed")
            apps.isEmpty() ->
                AttributionResolution.unmapped(rawUid).copy(detail = "package is not visible to the capture app")
            else ->
                AttributionResolution.ambiguous(rawUid, "unique visible ownership epoch was not established")
        }
    }
}

internal fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8))
    .joinToString("") { "%02x".format(it.toInt() and 0xff) }

private fun Exception.describe(): String = "${javaClass.simpleName}: ${message.orEmpty().take(240)}"
