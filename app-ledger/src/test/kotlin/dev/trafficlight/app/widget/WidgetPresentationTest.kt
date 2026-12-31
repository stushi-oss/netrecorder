package dev.trafficlight.app.widget

import dev.trafficlight.ledger.model.BigBytes
import dev.trafficlight.ledger.model.Consistency
import dev.trafficlight.ledger.model.CoverageStatus
import dev.trafficlight.ledger.model.RawBytes
import dev.trafficlight.ledger.model.SourceStatus
import dev.trafficlight.ledger.model.WidgetQuality
import dev.trafficlight.ledger.model.WidgetRefreshAttempt
import dev.trafficlight.ledger.model.WidgetRefreshOutcome
import dev.trafficlight.ledger.model.WidgetSnapshot
import dev.trafficlight.ledger.model.WidgetUsageSnapshot
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetPresentationTest {
    private val day = LocalDate.of(2026, 12, 31)
    private val now = Instant.parse("2026-12-31T02:30:00Z") // 10:30 in Asia/Shanghai

    @Test
    fun `formal brand is shown in the live widget title and spoken summary`() {
        val branded = WidgetPresentation.map(null, now, 160f, 160f, brandName = "netrecorder")
        assertEquals("netrecorder · 今日流量", branded.title)
        assertTrue(branded.spokenSummary.startsWith("netrecorder · 今日流量 未知"))
    }

    @Test
    fun `accepted and provisional are summed for display while both remain labelled`() {
        val snapshot = snapshot(
            cellular = usage(100, 5, provisionalFlag = true),
            wifi = usage(200, 20, provisionalFlag = true),
            lastSuccess = now,
        )
        val model = WidgetPresentation.map(snapshot, now.plusSeconds(30), 320f, 150f)
        assertEquals(WidgetLayout.WIDE, model.layout)
        assertEquals("325 B", model.total.fullText)
        assertEquals("105 B", model.cellular.fullText)
        assertEquals("220 B", model.wifi.fullText)
        assertEquals("含今日临时", model.statusLine)
        assertEquals("更新于 10:30", model.detailLine)
        assertTrue(model.hasData)
        assertTrue(model.spokenSummary.contains("点按打开今日总览"))
    }

    @Test
    fun `only provisional and first partial never pretend complete accepted data`() {
        val onlyProvisional = WidgetPresentation.map(
            snapshot(cellular = usage(null, 40, provisionalFlag = true), wifi = usage(null, null), firstPartial = true),
            now, 160f, 160f,
        )
        assertEquals(WidgetLayout.COMPACT, onlyProvisional.layout)
        assertEquals("40 B", onlyProvisional.total.fullText)
        assertEquals("—", onlyProvisional.wifi.value)
        assertEquals("含今日临时 · 部分覆盖", onlyProvisional.statusLine)
    }

    @Test
    fun `partial gap and conflict have explicit text while real device amounts remain`() {
        val partial = WidgetPresentation.map(
            snapshot(cellular = usage(100, null, good().copy(sourceStatus = SourceStatus.PARTIAL)), wifi = usage(0, null)),
            now, 320f, 150f,
        )
        assertEquals("部分数据", partial.statusLine)
        assertEquals("0 B", partial.wifi.fullText)

        val gap = WidgetPresentation.map(
            snapshot(cellular = usage(100, null, good().copy(gapCount = 1)), wifi = usage(0, null)),
            now, 320f, 150f,
        )
        assertEquals("数据不完整", gap.statusLine)
        assertEquals("100 B", gap.total.fullText)

        val conflict = WidgetPresentation.map(
            snapshot(cellular = usage(100, null, good().copy(consistency = Consistency.UID_GREATER_CONFLICT)), wifi = usage(0, null)),
            now, 320f, 150f,
        )
        assertEquals("数据不完整", conflict.statusLine)
        assertEquals("100 B", conflict.cellular.fullText)
    }

    @Test
    fun `denied retains old values or shows authorization prompt without fake zero and recovery restores normal`() {
        val old = snapshot(cellular = usage(123, null), wifi = usage(0, null), accessPaused = true, lastSuccess = now)
        val paused = WidgetPresentation.map(old, now.plusSeconds(300), 320f, 320f)
        assertEquals(WidgetLayout.LARGE, paused.layout)
        assertEquals("123 B", paused.total.fullText)
        assertEquals("已暂停更新", paused.statusLine)
        assertEquals("上次 10:30", paused.detailLine)

        val noOld = WidgetPresentation.map(
            snapshot(cellular = WidgetUsageSnapshot.UNKNOWN, wifi = WidgetUsageSnapshot.UNKNOWN, accessPaused = true, lastSuccess = null),
            now, 160f, 160f,
        )
        assertFalse(noOld.hasData)
        assertEquals("—", noOld.total.value)
        assertEquals("尚未授权", noOld.statusLine)
        assertFalse(noOld.spokenSummary.contains("0 B"))

        val recovered = WidgetPresentation.map(
            snapshot(cellular = usage(123, null), wifi = usage(0, null), accessPaused = false, lastSuccess = now.plusSeconds(300)),
            now.plusSeconds(300), 320f, 150f,
        )
        assertEquals("123 B", recovered.total.fullText)
        assertEquals("今日用量", recovered.statusLine)
        assertEquals("更新于 10:35", recovered.detailLine)
    }

    @Test
    fun `error preserves prior amounts and last success while unknown has no success`() {
        val prior = snapshot(cellular = usage(80, null), wifi = usage(0, null), lastSuccess = now)
        val error = prior.copy(
            generatedAtUtc = now.plusSeconds(180),
            latestAttempt = WidgetRefreshAttempt(WidgetRefreshOutcome.ERROR, now.plusSeconds(180)),
        )
        val withData = WidgetPresentation.map(error, now.plusSeconds(180), 320f, 150f)
        assertEquals("80 B", withData.total.fullText)
        assertEquals("更新失败", withData.statusLine)
        assertEquals("上次 10:30", withData.detailLine)

        val unknown = WidgetPresentation.map(
            snapshot(cellular = WidgetUsageSnapshot.UNKNOWN, wifi = WidgetUsageSnapshot.UNKNOWN)
                .copy(latestAttempt = WidgetRefreshAttempt(WidgetRefreshOutcome.ERROR, now)),
            now, 160f, 160f,
        )
        assertEquals("—", unknown.total.value)
        assertEquals("等待首次更新", unknown.detailLine)
    }

    @Test
    fun `stale ledger day hides yesterday values across midnight and fresh day restores them`() {
        val yesterday = snapshot(cellular = usage(999, null), wifi = usage(0, null))
        val afterLocalMidnight = Instant.parse("2026-12-31T16:01:00Z") // Jan 1 00:01 in Shanghai
        val stale = WidgetPresentation.map(yesterday, afterLocalMidnight, 320f, 150f)
        assertFalse(stale.hasData)
        assertEquals("—", stale.total.value)
        assertEquals("—", stale.cellular.value)
        assertEquals("等待刷新", stale.statusLine)
        assertEquals("日期已变化", stale.detailLine)

        val fresh = snapshot(
            cellular = usage(999, null), wifi = usage(0, null), day = LocalDate.of(2027, 1, 1),
            generatedAt = afterLocalMidnight, lastSuccess = afterLocalMidnight,
        )
        val normal = WidgetPresentation.map(fresh, afterLocalMidnight.plusSeconds(1), 320f, 150f)
        assertEquals("999 B", normal.total.fullText)
        assertEquals("今日用量", normal.statusLine)
    }

    @Test
    fun `unknown is dash and known zero is explicit zero B`() {
        val unknown = WidgetPresentation.map(null, now, 160f, 160f)
        assertEquals("—", unknown.total.value)
        assertEquals("—", unknown.cellular.value)
        assertEquals("—", unknown.wifi.value)
        assertFalse(unknown.spokenSummary.contains("0 B"))

        val zero = WidgetPresentation.map(snapshot(cellular = usage(0, null), wifi = usage(0, null)), now, 160f, 160f)
        assertEquals("0 B", zero.total.fullText)
        assertEquals("0 B", zero.cellular.fullText)
        assertEquals("0 B", zero.wifi.fullText)
        assertEquals("今日用量", zero.statusLine)
    }

    @Test
    fun `actual size policy handles compact wide large and unusual tall narrow spans`() {
        assertEquals(WidgetLayout.COMPACT, WidgetLayoutPolicy.classify(110f, 110f))
        assertEquals(WidgetLayout.WIDE, WidgetLayoutPolicy.classify(250f, 110f))
        assertEquals(WidgetLayout.LARGE, WidgetLayoutPolicy.classify(250f, 240f))
        assertEquals(WidgetLayout.WIDE, WidgetLayoutPolicy.classify(500f, 140f))
        assertEquals(WidgetLayout.COMPACT, WidgetLayoutPolicy.classify(180f, 420f))
        assertEquals(WidgetLayout.COMPACT, WidgetLayoutPolicy.classify(0f, 0f))
    }

    private fun good() = WidgetQuality(SourceStatus.OK, CoverageStatus.REPORTED, Consistency.MATCHED, 0, false)

    private fun usage(accepted: Long?, provisional: Long?, quality: WidgetQuality = good(), provisionalFlag: Boolean = false) =
        WidgetUsageSnapshot(
            acceptedBytes = accepted?.let { BigBytes.of(RawBytes(it, 0)) },
            provisionalBytes = provisional?.let { BigBytes.of(RawBytes(it, 0)) },
            quality = quality.copy(hasProvisionalValue = provisionalFlag || provisional != null),
        )

    private fun snapshot(
        cellular: WidgetUsageSnapshot,
        wifi: WidgetUsageSnapshot,
        firstPartial: Boolean = false,
        accessPaused: Boolean = false,
        lastSuccess: Instant? = null,
        day: LocalDate = this.day,
        generatedAt: Instant = now,
    ) = WidgetSnapshot(
        generation = 1,
        ledgerId = "primary-ledger",
        zoneId = "Asia/Shanghai",
        ledgerDay = day,
        generatedAtUtc = generatedAt,
        cellular = cellular,
        wifi = wifi,
        firstPartial = firstPartial,
        accessPaused = accessPaused,
        lastSuccessAtUtc = lastSuccess,
        latestAttempt = if (accessPaused) WidgetRefreshAttempt(WidgetRefreshOutcome.DENIED, generatedAt)
        else lastSuccess?.let { WidgetRefreshAttempt(WidgetRefreshOutcome.SUCCESS, it) },
    )
}
