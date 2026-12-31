package dev.trafficlight.ledger.model

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IdentityAndRetentionTest {
    @Test
    fun `raw uid reuse resolves each historical epoch to its own subject`() {
        val oldSubject = SubjectId("old")
        val newSubject = SubjectId("new")
        val identities = mapOf(
            oldSubject to AppIdentity.application(oldSubject, 0, "example.old"),
            newSubject to AppIdentity.application(newSubject, 0, "example.new"),
        )
        val epochs = listOf(
            InstallationEpoch(EpochId("old-epoch"), oldSubject, 0, 10_042, Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2026-01-05T00:00:00Z"), 1),
            InstallationEpoch(EpochId("new-epoch"), newSubject, 0, 10_042, Instant.parse("2026-01-05T00:00:00Z"), null, 2),
        )
        val observation = RawUidObservation(10_042, 0, listOf(oldSubject))

        assertEquals(oldSubject, IdentityResolver.resolve(observation, identities, epochs, Instant.parse("2026-01-04T23:59:59Z")).subjectId)
        assertEquals(newSubject, IdentityResolver.resolve(observation, identities, epochs, Instant.parse("2026-01-05T00:00:00Z")).subjectId)
    }

    @Test
    fun `multi user identities share package but never subject or uid history`() {
        val personal = AppIdentity.application(SubjectId("personal"), 0, "example.app")
        val work = AppIdentity.application(SubjectId("work"), 10, "example.app")

        assertTrue(personal.subjectId != work.subjectId)
        assertTrue(personal.stableKey != work.stableKey)
        assertTrue(personal.stableKey.startsWith("0:"))
        assertTrue(work.stableKey.startsWith("10:"))
    }

    @Test
    fun `reinstall keeps package subject while a fresh epoch separates UID ownership`() {
        val subject = SubjectId("reinstalled")
        val identity = AppIdentity.application(subject, 0, "example.reinstalled")
        val first = InstallationEpoch(EpochId("install-1"), subject, 0, 10_077, Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2026-01-03T00:00:00Z"), 1)
        val second = InstallationEpoch(EpochId("install-2"), subject, 0, 10_077, Instant.parse("2026-01-03T00:00:00Z"), null, 2)
        val observation = RawUidObservation(10_077, 0, listOf(subject))

        assertTrue(first.epochId != second.epochId)
        assertEquals(subject, IdentityResolver.resolve(observation, mapOf(subject to identity), listOf(first, second), Instant.parse("2026-01-02T00:00:00Z")).subjectId)
        assertEquals(subject, IdentityResolver.resolve(observation, mapOf(subject to identity), listOf(first, second), Instant.parse("2026-01-04T00:00:00Z")).subjectId)
        assertFalse(first.contains(Instant.parse("2026-01-03T00:00:00Z")))
        assertTrue(second.contains(Instant.parse("2026-01-03T00:00:00Z")))
    }

    @Test
    fun `shared and ambiguous uids are not split proportionally`() {
        val shared = IdentityResolver.resolve(
            RawUidObservation(10_050, 0, listOf(SubjectId("a"), SubjectId("b"))),
            emptyMap(),
            emptyList(),
            Instant.parse("2026-01-01T00:00:00Z"),
        )
        val hotspot = IdentityResolver.resolve(
            RawUidObservation(UidClassifier.UID_TETHERING, null, emptyList()),
            emptyMap(), emptyList(), Instant.parse("2026-01-01T00:00:00Z"),
        )
        val unmapped = IdentityResolver.resolve(
            RawUidObservation(10_099, 0, emptyList()),
            emptyMap(), emptyList(), Instant.parse("2026-01-01T00:00:00Z"),
        )

        assertEquals(AttributionKind.UNRESOLVED, shared.kind)
        assertEquals(AttributionStatus.SHARED_UID, shared.status)
        assertNull(shared.subjectId)
        assertEquals(AttributionKind.HOTSPOT, hotspot.kind)
        assertEquals(AttributionStatus.UNMAPPED, unmapped.status)
    }

    @Test
    fun `rename snapshots preserve historical labels and icon keys`() {
        val subject = SubjectId("app")
        val old = PresentationSnapshot(SnapshotId("one"), subject, Instant.parse("2026-01-01T00:00:00Z"), "Old name", "icon-hash-a")
        val renamed = PresentationSnapshot(SnapshotId("two"), subject, Instant.parse("2026-02-01T00:00:00Z"), "New name", "icon-hash-b")

        val historical = PresentationSelection.at(subject, listOf(renamed, old), Instant.parse("2026-01-15T00:00:00Z"))
        val latest = PresentationSelection.at(subject, listOf(old, renamed), Instant.parse("2026-02-15T00:00:00Z"))
        assertEquals("Old name", historical.label)
        assertEquals("icon-hash-a", historical.iconKey)
        assertEquals("New name", latest.label)
        assertEquals("icon-hash-b", latest.iconKey)
    }

    @Test
    fun `fingerprint ignores collection order and timing but includes gaps and attribution`() {
        val base = submissionWithAttributions(
            LocalDate.of(2026, 1, 5), RawBytes(15, 0),
            listOf(RawComponent(10_002, RawBytes(5, 0)), RawComponent(10_001, RawBytes(10, 0))),
            listOf(AttributionResolution.unmapped(10_001), AttributionResolution.unmapped(10_002)),
        )
        val reordered = base.copy(
            components = base.components!!.reversed(),
            observedAtUtc = Instant.parse("2026-03-02T02:00:00Z"),
            trigger = Trigger.MANUAL,
            durationMs = 999,
        )
        val gap = CoverageGap(GapId("g"), UTC_LEDGER, base.key.startUtc, base.key.startUtc.plusSeconds(60), Transport.CELLULAR, "retention", false, base.observedAtUtc)

        assertEquals(base.fingerprint, reordered.fingerprint)
        assertTrue(base.fingerprint != base.copy(
            observedWindow = ObservedWindow.tracking(base.key, base.key.startUtc.plusSeconds(3_600)),
        ).fingerprint)
        assertTrue(base.fingerprint != base.copy(gaps = listOf(gap)).fingerprint)
        assertTrue(base.fingerprint != base.copy(attributions = listOf(AttributionResolution.app(10_001, SubjectId("a")), AttributionResolution.unmapped(10_002))).fingerprint)
    }

    @Test
    fun `full natural fingerprint stays compatible with schema v1 while partial coverage is distinct`() {
        val full = submission(LocalDate.of(2026, 1, 5), RawBytes(10, 20), emptyList())
        assertEquals("01a4609e40997fd2d2f3b84dc51669ffa9697abb6a01c87bcb922c3cc3139054", full.fingerprint)
        assertTrue(full.fingerprint != full.copy(
            observedWindow = ObservedWindow.tracking(full.key, full.key.startUtc.plusMillis(1)),
        ).fingerprint)
    }

    @Test
    fun `retention compresses only old complete days and respects DST hour count`() {
        val zone = ZoneId.of("America/New_York")
        val meta = testMeta(zone)
        val date = LocalDate.of(2024, 11, 3)
        val now = Instant.parse("2025-06-01T00:00:00Z")
        val day = submission(date, RawBytes.ZERO, emptyList(), zone = zone, observedAt = now).accepted("day")
        val hours = hourWindows(date, zone).mapIndexed { index, (start, end) ->
            val base = submission(date, RawBytes.ZERO, emptyList(), grain = Grain.HOUR, zone = zone, observedAt = now)
            val key = CellKey(UTC_LEDGER, Grain.HOUR, start, end, Transport.CELLULAR)
            base.copy(key = key, observedWindow = ObservedWindow.natural(key)).accepted("h$index")
        }

        val plan = RetentionPlanner.plan(meta, listOf(day) + hours, emptyList(), now)
        assertEquals(1, plan.size)
        assertEquals(25, (plan.single() as RetentionAction.CompressHourly).hourRevisionIds.size)
        assertTrue(RetentionPlanner.plan(meta, listOf(day) + hours.dropLast(1), emptyList(), now).none { it is RetentionAction.CompressHourly })
        assertTrue(RetentionPlanner.plan(meta, listOf(day) + hours, emptyList(), Instant.parse("2024-12-01T00:00:00Z")).isEmpty())
        val partialDay = day.copy(
            observedWindow = ObservedWindow.tracking(day.key, day.key.startUtc.plusSeconds(3_600)),
            revisionId = RevisionId("partial-day"),
        )
        assertTrue(RetentionPlanner.plan(meta, listOf(partialDay) + hours, emptyList(), now).none { it is RetentionAction.CompressHourly })
        val olderConflict = day.copy(revisionId = RevisionId("conflict"), state = RevisionState.CONFLICT, observedAtUtc = Instant.parse("2025-05-01T00:00:00Z"))
        assertTrue(RetentionPlanner.plan(meta, emptyList(), listOf(olderConflict), now).single() is RetentionAction.ClearExpiredConflictBodies)
    }
}
