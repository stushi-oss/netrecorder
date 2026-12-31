package dev.trafficlight.app.domain

import dev.trafficlight.ledger.model.RangeKind

enum class LedgerPage { TRAFFIC, SETTINGS, EXPLANATION }

data class ListAnchor(
    val stableKey: String? = null,
    val offset: Int = 0,
)

/** Small, bundle-safe navigation state. Never contains query rows or bitmaps. */
data class WorkspaceState(
    val ledgerId: String = "primary-ledger",
    val rangeKind: RangeKind = RangeKind.MONTH,
    val anchorEpochDay: Long? = null,
    val selectedSubjectId: String? = null,
    val page: LedgerPage = LedgerPage.TRAFFIC,
    val rankingAnchor: ListAnchor = ListAnchor(),
    val trafficAnchor: ListAnchor = ListAnchor(),
    val detailAnchor: ListAnchor = ListAnchor(),
) {
    fun changeRange(kind: RangeKind, todayEpochDay: Long): WorkspaceState = copy(
        rangeKind = kind,
        anchorEpochDay = todayEpochDay,
        page = LedgerPage.TRAFFIC,
    )

    /** Explicit widget destination: natural today, no stale detail/settings or old scroll anchors. */
    fun openToday(todayEpochDay: Long): WorkspaceState = WorkspaceState(
        ledgerId = ledgerId,
        rangeKind = RangeKind.DAY,
        anchorEpochDay = todayEpochDay,
    )

    fun moveAnchor(epochDay: Long): WorkspaceState = copy(
        anchorEpochDay = epochDay,
        page = LedgerPage.TRAFFIC,
    )

    fun selectApplication(subjectId: String): WorkspaceState = copy(
        selectedSubjectId = subjectId,
        page = LedgerPage.TRAFFIC,
    )

    fun openSettings(): WorkspaceState = copy(page = LedgerPage.SETTINGS)
    fun openExplanation(): WorkspaceState = copy(page = LedgerPage.EXPLANATION)

    /**
     * A presentation is derived from window policy. Compact homes with a
     * selected app are full-page detail; dual windows show ranking/detail on
     * the right. Window changes therefore do not mutate this state.
     */
    val showsDetail: Boolean get() = page == LedgerPage.TRAFFIC && selectedSubjectId != null

    fun back(): WorkspaceState? = when {
        page != LedgerPage.TRAFFIC -> copy(page = LedgerPage.TRAFFIC)
        selectedSubjectId != null -> copy(selectedSubjectId = null)
        else -> null
    }

    fun saveRankingAnchor(anchor: ListAnchor): WorkspaceState = copy(rankingAnchor = anchor)
    fun saveTrafficAnchor(anchor: ListAnchor): WorkspaceState = copy(trafficAnchor = anchor)
    fun saveDetailAnchor(anchor: ListAnchor): WorkspaceState = copy(detailAnchor = anchor)
}
