package dev.trafficlight.app.domain

import dev.trafficlight.ledger.model.RangeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceStateTest {
    @Test fun defaultWorkspaceIsCurrentMonthHome() {
        val value = WorkspaceState()
        assertEquals("primary-ledger", value.ledgerId)
        assertEquals(RangeKind.MONTH, value.rangeKind)
        assertEquals(LedgerPage.TRAFFIC, value.page)
        assertNull(value.selectedSubjectId)
        assertFalse(value.showsDetail)
    }

    @Test fun switchingRangeKeepsAppButMovesToCurrentAnchor() {
        val detail = WorkspaceState().selectApplication("app-1")
        val changed = detail.changeRange(RangeKind.YEAR, 12345L)
        assertEquals(RangeKind.YEAR, changed.rangeKind)
        assertEquals(12345L, changed.anchorEpochDay)
        assertEquals("app-1", changed.selectedSubjectId)
        assertTrue(changed.showsDetail)
    }

    @Test fun windowModeDoesNotOwnSelectionSoCompactIsDetailAndWideIsRightPane() {
        val selected = WorkspaceState().selectApplication("app-1")
        // Both presentations consume the same selectedSubjectId; no window
        // field or navigation stack mutation is needed.
        assertTrue(selected.showsDetail)
        val compactLayout = WindowPolicy.decide(WindowFacts(460f, 676f, RectDp(0f, 0f, 0f, 0f)))
        val wideLayout = WindowPolicy.decide(WindowFacts(920f, 650.7f, RectDp(0f, 0f, 0f, 0f)))
        assertTrue(compactLayout is WindowLayout.Single)
        assertTrue(wideLayout is WindowLayout.Dual)
        assertEquals("app-1", selected.selectedSubjectId)
        assertEquals(selected, selected.selectApplication("app-1"))
    }

    @Test fun systemBackLeavesSettingsThenDetailThenHome() {
        val detail = WorkspaceState().selectApplication("app-1")
        val settings = detail.openSettings()
        val afterSettings = settings.back()
        assertEquals(LedgerPage.TRAFFIC, afterSettings?.page)
        assertEquals("app-1", afterSettings?.selectedSubjectId)
        val afterDetail = afterSettings?.back()
        assertNull(afterDetail?.selectedSubjectId)
        assertNull(afterDetail?.back())
    }

    @Test fun explanationKeepsUnderlyingDetailAndScrollAnchors() {
        val state = WorkspaceState()
            .selectApplication("app-1")
            .saveRankingAnchor(ListAnchor("rank-app-2", 37))
            .saveTrafficAnchor(ListAnchor("trend", 18))
            .saveDetailAnchor(ListAnchor("detail-composition", 12))
            .openExplanation()
        val returned = state.back() ?: error("explanation should return")
        assertEquals(LedgerPage.TRAFFIC, returned.page)
        assertEquals("app-1", returned.selectedSubjectId)
        assertEquals(ListAnchor("rank-app-2", 37), returned.rankingAnchor)
        assertEquals(ListAnchor("trend", 18), returned.trafficAnchor)
        assertEquals(ListAnchor("detail-composition", 12), returned.detailAnchor)
    }
}
