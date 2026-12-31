package dev.trafficlight.app.ui

import androidx.lifecycle.SavedStateHandle
import dev.trafficlight.app.data.LedgerLoadRequest
import dev.trafficlight.app.data.LoadedTraffic
import dev.trafficlight.app.data.RefreshResult
import dev.trafficlight.app.data.TrafficRepository
import dev.trafficlight.app.domain.LedgerPage
import dev.trafficlight.ledger.android.HarvestHistoryItem
import dev.trafficlight.ledger.model.LedgerId
import dev.trafficlight.ledger.model.LedgerMeta
import dev.trafficlight.ledger.model.PeriodWindow
import dev.trafficlight.ledger.model.RangeKind
import dev.trafficlight.ledger.model.WeekStart
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LedgerViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var repository: FakeRepository

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        repository = FakeRepository()
    }

    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun noAccessAndNoLedgerShowsExplanationAndDoesNotInitialize() = runTest(dispatcher) {
        repository.granted = false
        val viewModel = LedgerViewModel(repository, SavedStateHandle())
        viewModel.onForeground()
        advanceUntilIdle()
        assertEquals(TrafficScreenState.NeedAccess(false), viewModel.state.value.screen)
        assertEquals(0, repository.initializeCalls)
        assertEquals(0, repository.refreshCalls)

        viewModel.declineOnboarding()
        assertEquals(TrafficScreenState.NeedAccess(true), viewModel.state.value.screen)
        assertEquals(0, repository.initializeCalls)
    }

    @Test fun authorizationSuccessIsTheMomentLedgerAndScheduleAreCreated() = runTest(dispatcher) {
        repository.granted = true
        val viewModel = LedgerViewModel(repository, SavedStateHandle())
        viewModel.onForeground()
        advanceUntilIdle()
        assertEquals(1, repository.initializeCalls)
        assertEquals(Instant.parse("2026-12-31T06:20:00Z"), repository.meta?.enabledAtUtc)
        assertEquals(ZoneOffset.UTC, repository.meta?.zoneId)
        assertEquals(1, repository.scheduleCalls)
        assertEquals(1, repository.refreshCalls)
        assertTrue(viewModel.state.value.screen is TrafficScreenState.Content)
    }

    @Test fun existingLedgerWithRevokedPermissionShowsOldDataAndDoesNotRefresh() = runTest(dispatcher) {
        repository.initialize(Instant.parse("2026-12-30T00:00:00Z"))
        repository.granted = false
        val viewModel = LedgerViewModel(repository, SavedStateHandle())
        viewModel.onForeground()
        advanceUntilIdle()
        val content = viewModel.state.value.screen as TrafficScreenState.Content
        assertTrue(content.accessPaused)
        assertFalse(content.refreshing)
        assertEquals("86.4 GB", content.dashboard.summary.total.fullText)
        assertEquals(0, repository.initializeCalls)
        assertEquals(0, repository.refreshCalls)
        assertEquals(Instant.parse("2026-12-30T00:00:00Z"), repository.meta?.enabledAtUtc)
    }

    @Test fun regrantedPermissionRefreshesAndKeepsPreviousValuesDuringWork() = runTest(dispatcher) {
        repository.initialize(Instant.parse("2026-12-30T00:00:00Z"))
        repository.granted = false
        val viewModel = LedgerViewModel(repository, SavedStateHandle())
        viewModel.onForeground()
        advanceUntilIdle()

        repository.granted = true
        repository.refreshGate = CompletableDeferred()
        viewModel.onForeground()
        dispatcher.scheduler.runCurrent()
        val during = viewModel.state.value.screen as TrafficScreenState.Content
        assertTrue(during.refreshing)
        assertEquals("86.4 GB", during.dashboard.summary.total.fullText)
        assertEquals(1, repository.refreshCalls)

        repository.refreshGate?.complete(Unit)
        advanceUntilIdle()
        val after = viewModel.state.value.screen as TrafficScreenState.Content
        assertFalse(after.refreshing)
        assertFalse(after.accessPaused)
        assertEquals("86.4 GB", after.dashboard.summary.total.fullText)
        assertEquals(0, repository.initializeCalls)
    }

    @Test fun rangeAndSelectedAppStayInViewModelAndCanRestoreAfterRecreation() = runTest(dispatcher) {
        repository.initialize()
        val handle = SavedStateHandle()
        val first = LedgerViewModel(repository, handle)
        first.onForeground()
        advanceUntilIdle()
        first.changeRange(RangeKind.YEAR)
        advanceUntilIdle()
        val yearAnchor = first.state.value.workspace.anchorEpochDay
        assertNotNull(yearAnchor)
        first.saveRankingAnchor("app:preview-video", 23)
        first.openApplication("preview-video")
        advanceUntilIdle()
        assertEquals("preview-video", first.state.value.workspace.selectedSubjectId)
        assertTrue(first.onBack())
        assertEquals(null, first.state.value.workspace.selectedSubjectId)
        assertFalse(first.onBack())

        first.openSettings()
        val restored = LedgerViewModel(repository, handle)
        assertEquals(RangeKind.YEAR, restored.state.value.workspace.rangeKind)
        assertEquals(yearAnchor, restored.state.value.workspace.anchorEpochDay)
        assertEquals(LedgerPage.SETTINGS, restored.state.value.workspace.page)
        assertEquals(23, restored.state.value.workspace.rankingAnchor.offset)
    }

    @Test fun widgetTapFromExistingSettingsOrDetailReturnsToNaturalToday() = runTest(dispatcher) {
        repository.initialize()
        val viewModel = LedgerViewModel(repository, SavedStateHandle())
        viewModel.onForeground()
        advanceUntilIdle()
        viewModel.changeRange(RangeKind.YEAR)
        advanceUntilIdle()
        viewModel.openApplication("preview-video")
        advanceUntilIdle()
        viewModel.openSettings()
        assertEquals(LedgerPage.SETTINGS, viewModel.state.value.workspace.page)
        assertEquals("preview-video", viewModel.state.value.workspace.selectedSubjectId)

        viewModel.onWidgetOpenToday()
        advanceUntilIdle()

        val workspace = viewModel.state.value.workspace
        assertEquals(RangeKind.DAY, workspace.rangeKind)
        assertEquals(java.time.LocalDate.of(2026, 12, 31).toEpochDay(), workspace.anchorEpochDay)
        assertEquals(null, workspace.selectedSubjectId)
        assertEquals(LedgerPage.TRAFFIC, workspace.page)
        assertEquals(null, workspace.rankingAnchor.stableKey)
        assertEquals(RangeKind.DAY, repository.lastLoadRequest?.kind)
        assertTrue(repository.syncWidgetCalls.isNotEmpty())
    }

    @Test fun coldWidgetLaunchOverridesRestoredOldRangeDetailAndSettings() = runTest(dispatcher) {
        repository.initialize()
        val handle = SavedStateHandle(
            mapOf(
                "range_kind" to RangeKind.YEAR.name,
                "page" to LedgerPage.SETTINGS.name,
                "selected_subject_id" to "preview-video",
                "anchor_local_date_epoch_day" to java.time.LocalDate.of(2025, 1, 1).toEpochDay(),
                "ranking_anchor_offset" to 42,
            ),
        )
        val viewModel = LedgerViewModel(repository, handle)
        viewModel.onWidgetOpenToday()
        advanceUntilIdle()
        val workspace = viewModel.state.value.workspace
        assertEquals(RangeKind.DAY, workspace.rangeKind)
        assertEquals(java.time.LocalDate.of(2026, 12, 31).toEpochDay(), workspace.anchorEpochDay)
        assertEquals(null, workspace.selectedSubjectId)
        assertEquals(LedgerPage.TRAFFIC, workspace.page)
        assertEquals(0, workspace.rankingAnchor.offset)
        assertEquals(RangeKind.DAY, repository.lastLoadRequest?.kind)
    }

    @Test fun widgetTapWithoutPermissionKeepsAuthorizationExplanation() = runTest(dispatcher) {
        repository.granted = false
        val viewModel = LedgerViewModel(repository, SavedStateHandle())
        viewModel.onWidgetOpenToday()
        advanceUntilIdle()
        assertEquals(TrafficScreenState.NeedAccess(false), viewModel.state.value.screen)
        assertEquals(0, repository.initializeCalls)
        assertEquals(0, repository.refreshCalls)
        assertTrue(false in repository.syncWidgetCalls)
    }

    private class FakeRepository : TrafficRepository {
        override val clock: Clock = Clock.fixed(Instant.parse("2026-12-31T06:20:00Z"), ZoneOffset.UTC)
        var granted = true
        var meta: LedgerMeta? = null
        var initializeCalls = 0
        var scheduleCalls = 0
        var refreshCalls = 0
        var loadCalls = 0
        var refreshGate: CompletableDeferred<Unit>? = null
        var lastLoadRequest: LedgerLoadRequest? = null
        val syncWidgetCalls = mutableListOf<Boolean>()

        fun initialize(enabledAt: Instant = Instant.parse("2026-12-31T00:00:00Z")) {
            meta = LedgerMeta(LedgerId("primary-ledger"), enabledAt, ZoneOffset.UTC, 1, 2, WeekStart.MONDAY)
        }

        override suspend fun usageAccessGranted(): Boolean = granted
        override suspend fun existingMeta(): LedgerMeta? = meta
        override suspend fun initializeAndSchedule(): LedgerMeta {
            initializeCalls++
            if (meta == null) initialize(clock.instant())
            scheduleCalls++
            return meta!!
        }
        override suspend fun ensurePeriodicSchedule() = Unit
        override suspend fun refresh(): RefreshResult {
            refreshCalls++
            refreshGate?.await()
            return RefreshResult("COMPLETE", granted, null, clock.instant())
        }
        override suspend fun load(request: LedgerLoadRequest, accessPaused: Boolean): LoadedTraffic {
            loadCalls++
            lastLoadRequest = request
            val currentMeta = meta ?: error("not initialized")
            val window = PeriodWindow(
                currentMeta.ledgerId, RangeKind.MONTH, java.time.LocalDate.of(2026, 12, 1), ZoneId.of("UTC"), WeekStart.MONDAY,
                Instant.parse("2026-12-01T00:00:00Z"), Instant.parse("2027-01-01T00:00:00Z"),
                Instant.parse("2026-12-31T06:20:00Z"), Instant.parse("2026-12-31T06:20:00Z"), "2026-12",
            )
            return LoadedTraffic(currentMeta, PreviewSamples.normal(), window)
        }
        override suspend fun recentHistory(): List<HarvestHistoryItem> = emptyList()
        override suspend fun syncWidgetAccessState(granted: Boolean) { syncWidgetCalls += granted }
    }
}
