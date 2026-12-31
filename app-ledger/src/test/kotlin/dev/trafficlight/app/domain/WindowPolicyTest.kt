package dev.trafficlight.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowPolicyTest {
    private fun facts(
        width: Float,
        height: Float,
        left: Float = 0f,
        top: Float = 0f,
        right: Float = 0f,
        bottom: Float = 0f,
        fold: FoldObservation? = null,
    ) = WindowFacts(width, height, RectDp(left, top, right, bottom), fold)

    private fun verticalHinge(center: Float, width: Float = 16f, state: FoldState = FoldState.FLAT, separating: Boolean = true) =
        FoldObservation(FoldAxis.VERTICAL, RectDp(center - width / 2, 0f, center + width / 2, 1000f), separating, state)

    private fun horizontalHinge(center: Float, state: FoldState = FoldState.FLAT, separating: Boolean = true) =
        FoldObservation(FoldAxis.HORIZONTAL, RectDp(0f, center - 8f, 1000f, center + 8f), separating, state)

    @Test fun widthClassesUseMaterialBreakpoints() {
        val expected = mapOf(
            599f to WidthClass.COMPACT,
            600f to WidthClass.MEDIUM,
            839f to WidthClass.MEDIUM,
            840f to WidthClass.EXPANDED,
            1199f to WidthClass.EXPANDED,
            1200f to WidthClass.LARGE,
        )
        expected.forEach { (width, size) -> assertEquals(size, facts(width, 800f).widthClass) }
        assertEquals(HeightClass.COMPACT, facts(900f, 479f).heightClass)
        assertEquals(HeightClass.MEDIUM, facts(900f, 480f).heightClass)
        assertEquals(HeightClass.EXPANDED, facts(900f, 900f).heightClass)
    }

    @Test fun compactAndMediumAreAlwaysSingle() {
        for (width in listOf(360f, 460f, 599f, 600f, 676f, 650.7f, 839f)) {
            val layout = WindowPolicy.decide(facts(width, 920f))
            assertTrue("width=$width was $layout", layout is WindowLayout.Single)
        }
    }

    @Test fun approvedFoldDimensionsSelectTheRightPresentation() {
        assertTrue(WindowPolicy.decide(facts(460f, 676f)) is WindowLayout.Single)
        assertTrue(WindowPolicy.decide(facts(676f, 460f)) is WindowLayout.Single)
        assertTrue(WindowPolicy.decide(facts(650.7f, 920f)) is WindowLayout.Single)
        val wide = WindowPolicy.decide(facts(920f, 650.7f)) as WindowLayout.Dual
        assertEquals(LayoutReason.WIDE_FLAT_DUAL, wide.reason)
        assertEquals(501.76f, wide.left.width, .05f)
        assertEquals(394.24f, wide.right.width, .05f)
        assertEquals(24f, wide.gap.width, .001f)
    }

    @Test fun unfoldedPortraitStaysCenteredSingleAndRotatedLandscapeCanUseDual() {
        val portrait = WindowPolicy.decide(facts(851.69f, 882.87f)) as WindowLayout.Single
        assertEquals(LayoutReason.PORTRAIT_WINDOW, portrait.reason)
        assertEquals(WindowPolicy.SINGLE_MAX_WIDTH_DP, portrait.content.width, .001f)
        assertEquals(600f, portrait.content.width, .001f)
        assertEquals((851.69f - 600f) / 2f, portrait.content.left, .01f)
        assertEquals((851.69f + 600f) / 2f, portrait.content.right, .01f)
        assertEquals(882.87f, portrait.content.height, .001f)

        val landscape = WindowPolicy.decide(facts(882.87f, 851.69f)) as WindowLayout.Dual
        assertEquals(LayoutReason.WIDE_FLAT_DUAL, landscape.reason)
        assertEquals(480.97f, landscape.left.width, .02f)
        assertEquals(377.90f, landscape.right.width, .02f)
        assertEquals(24f, landscape.gap.width, .001f)
        assertTrue(landscape.left.width >= 360f && landscape.right.width >= 360f)

        // Rotating the same window back is a presentation decision only.
        assertEquals(LayoutReason.PORTRAIT_WINDOW, WindowPolicy.decide(facts(851.69f, 882.87f)).reason)
        assertEquals(LayoutReason.WIDE_FLAT_DUAL, WindowPolicy.decide(facts(882.87f, 851.69f)).reason)
    }

    @Test fun squareWindowIsNotTreatedAsLandscape() {
        val square = WindowPolicy.decide(facts(920f, 920f)) as WindowLayout.Single
        assertEquals(LayoutReason.PORTRAIT_WINDOW, square.reason)
        assertEquals(600f, square.content.width, .001f)
    }

    @Test fun flatCreaseAndHingeRotationRespectWindowDirection() {
        // The real unfolded portrait reports a non-separating vertical crease.
        val portraitCrease = FoldObservation(FoldAxis.VERTICAL, RectDp(1038f / 2.4375f, 0f, 1038f / 2.4375f, 882.87f), false, FoldState.FLAT)
        val portrait = WindowPolicy.decide(facts(851.69f, 882.87f, fold = portraitCrease)) as WindowLayout.Single
        assertEquals(LayoutReason.PORTRAIT_WINDOW, portrait.reason)
        assertEquals(600f, portrait.content.width, .001f)

        // Once rotated, the non-separating feature is horizontal and does not make a hole.
        val rotatedCrease = FoldObservation(FoldAxis.HORIZONTAL, RectDp(0f, 425.845f, 882.87f, 425.845f), false, FoldState.FLAT)
        val landscape = WindowPolicy.decide(facts(882.87f, 851.69f, fold = rotatedCrease)) as WindowLayout.Dual
        assertEquals(LayoutReason.WIDE_FLAT_DUAL, landscape.reason)
        assertEquals(24f, landscape.gap.width, .001f)
    }

    @Test fun separatingVerticalHingeOnlyDualsWhenWindowIsLandscape() {
        val portraitFold = verticalHinge(425.845f, width = 10f)
        val portrait = WindowPolicy.decide(facts(851.69f, 882.87f, fold = portraitFold)) as WindowLayout.Single
        assertEquals(LayoutReason.PORTRAIT_WINDOW, portrait.reason)
        assertTrue(portrait.content.left >= 0f)
        assertTrue(portrait.content.right <= portraitFold.boundsDp.left + .001f)

        val landscapeFold = verticalHinge(441.435f, width = 10f)
        val landscape = WindowPolicy.decide(facts(882.87f, 851.69f, fold = landscapeFold)) as WindowLayout.Dual
        assertEquals(LayoutReason.WIDE_VERTICAL_FOLD_DUAL, landscape.reason)
        assertTrue(landscape.left.right <= landscape.gap.left)
        assertTrue(landscape.right.left >= landscape.gap.right)

        val halfOpenPortrait = WindowPolicy.decide(
            facts(851.69f, 882.87f, fold = verticalHinge(425.845f, width = 10f, state = FoldState.HALF_OPENED)),
        ) as WindowLayout.Single
        assertEquals(LayoutReason.HALF_OPEN_WINDOW, halfOpenPortrait.reason)
        assertTrue(halfOpenPortrait.content.right <= 420.845f + .001f)
    }

    @Test fun expandedBoundaryRequiresRoomForBothPanesAndHeight() {
        assertTrue(WindowPolicy.decide(facts(839f, 700f)) is WindowLayout.Single)
        val exact = WindowPolicy.decide(facts(840f, 600f)) as WindowLayout.Dual
        assertEquals(456f, exact.left.width, .01f)
        assertEquals(360f, exact.right.width, .01f)
        assertEquals(24f, exact.gap.width, .01f)
        assertTrue(WindowPolicy.decide(facts(840f, 479f)) is WindowLayout.Single)
        assertEquals(LayoutReason.SHORT_WINDOW, (WindowPolicy.decide(facts(1200f, 479f)) as WindowLayout.Single).reason)
        assertTrue(WindowPolicy.decide(facts(1200f, 900f)) is WindowLayout.Dual)
    }

    @Test fun insetsAreRemovedBeforeWidthAndPaneChecks() {
        val inset = WindowPolicy.decide(facts(920f, 650.7f, left = 20f, top = 24f, right = 12f, bottom = 20f)) as WindowLayout.Dual
        assertEquals(20f, inset.left.left, .001f)
        assertEquals(920f - 12f, inset.right.right, .001f)
        assertEquals(24f, inset.left.top, .001f)
        assertEquals(650.7f - 20f, inset.right.bottom, .001f)

        val tooNarrow = WindowPolicy.decide(facts(840f, 650f, left = 100f, right = 100f))
        assertTrue(tooNarrow is WindowLayout.Single)
        assertEquals(LayoutReason.PANE_TOO_NARROW, tooNarrow.reason)
    }

    @Test fun separatingVerticalHingeCreatesTwoSafePanesWithoutContentInGap() {
        val layout = WindowPolicy.decide(facts(920f, 650.7f, fold = verticalHinge(510f)))
        assertTrue(layout is WindowLayout.Dual)
        layout as WindowLayout.Dual
        assertEquals(LayoutReason.WIDE_VERTICAL_FOLD_DUAL, layout.reason)
        assertEquals(0f, layout.left.left, .001f)
        assertEquals(502f, layout.left.right, .001f)
        assertEquals(518f, layout.right.left, .001f)
        assertEquals(920f, layout.right.right, .001f)
        assertEquals(RectDp(502f, 0f, 518f, 650.7f), layout.gap)
        assertTrue(layout.left.right <= layout.gap.left && layout.right.left >= layout.gap.right)
    }

    @Test fun hingeNearEitherEdgeFallsBackToLargerSafePane() {
        val left = WindowPolicy.decide(facts(920f, 650.7f, fold = verticalHinge(350f, width = 20f)))
        assertTrue(left is WindowLayout.Single)
        left as WindowLayout.Single
        assertEquals(LayoutReason.PANE_TOO_NARROW, left.reason)
        assertEquals(360f, left.content.left, .001f)
        assertEquals(920f, left.content.right, .001f)

        val right = WindowPolicy.decide(facts(920f, 650.7f, fold = verticalHinge(570f, width = 20f)))
        assertTrue(right is WindowLayout.Single)
        right as WindowLayout.Single
        assertEquals(0f, right.content.left, .001f)
        assertEquals(560f, right.content.right, .001f)
    }

    @Test fun horizontalHingeAlwaysUsesLargerSafeBandAndNeverCrossesIt() {
        val hingeAt310 = horizontalHinge(310f)
        val layout = WindowPolicy.decide(facts(920f, 650.7f, fold = hingeAt310)) as WindowLayout.Single
        assertEquals(LayoutReason.HORIZONTAL_FOLD, layout.reason)
        assertEquals(318f, layout.content.top, .001f)
        assertEquals(650.7f, layout.content.bottom, .001f)

        val lower = WindowPolicy.decide(facts(920f, 650.7f, fold = horizontalHinge(390f))) as WindowLayout.Single
        assertEquals(0f, lower.content.top, .001f)
        assertEquals(382f, lower.content.bottom, .001f)
    }

    @Test fun halfOpenAlwaysFallsBackEvenWhenPlatformDoesNotSeparate() {
        val separating = WindowPolicy.decide(facts(920f, 650.7f, fold = verticalHinge(510f, state = FoldState.HALF_OPENED))) as WindowLayout.Single
        assertEquals(LayoutReason.HALF_OPEN_WINDOW, separating.reason)
        assertEquals(0f, separating.content.left, .001f)
        assertEquals(502f, separating.content.right, .001f)

        val nonSeparating = WindowPolicy.decide(
            facts(920f, 650.7f, fold = verticalHinge(510f, state = FoldState.HALF_OPENED, separating = false)),
        ) as WindowLayout.Single
        assertEquals(LayoutReason.HALF_OPEN_WINDOW, nonSeparating.reason)
        assertEquals(160f, nonSeparating.content.left, .001f)
        assertEquals(600f, nonSeparating.content.width, .001f)
    }

    @Test fun zeroThicknessSeparatingHingeIsAValidCutNotAnUnsafeBoundsFallback() {
        val realPortraitX = 1038f / 2.4375f
        val portraitLine = FoldObservation(
            FoldAxis.VERTICAL,
            RectDp(realPortraitX, 0f, realPortraitX, 2152f / 2.4375f),
            true,
            FoldState.HALF_OPENED,
        )
        val portrait = WindowPolicy.decide(facts(2076f / 2.4375f, 2152f / 2.4375f, fold = portraitLine)) as WindowLayout.Single
        assertEquals(LayoutReason.HALF_OPEN_WINDOW, portrait.reason)
        assertEquals(0f, portrait.content.left, .001f)
        assertEquals(realPortraitX, portrait.content.right, .01f)
        assertTrue(portrait.content.right <= realPortraitX + .001f)

        // After rotation the same physical hinge reports a zero-height
        // horizontal line. Half-open places the full column in one safe band.
        val realLandscapeY = 1038f / 2.4375f
        val landscapeLine = FoldObservation(
            FoldAxis.HORIZONTAL,
            RectDp(0f, realLandscapeY, 2152f / 2.4375f, realLandscapeY),
            true,
            FoldState.HALF_OPENED,
        )
        val landscape = WindowPolicy.decide(facts(2152f / 2.4375f, 2076f / 2.4375f, fold = landscapeLine)) as WindowLayout.Single
        assertEquals(LayoutReason.HALF_OPEN_WINDOW, landscape.reason)
        assertEquals(0f, landscape.content.top, .001f)
        assertEquals(realLandscapeY, landscape.content.bottom, .01f)
        assertEquals(600f, landscape.content.width, .001f)
    }

    @Test fun zeroThicknessFlatVerticalHingeStillRespectsPortraitRule() {
        val x = 851.69f / 2f
        val line = FoldObservation(FoldAxis.VERTICAL, RectDp(x, 0f, x, 882.87f), true, FoldState.FLAT)
        val portrait = WindowPolicy.decide(facts(851.69f, 882.87f, fold = line)) as WindowLayout.Single
        assertEquals(LayoutReason.PORTRAIT_WINDOW, portrait.reason)
        assertTrue(portrait.content.right <= x + .001f)
    }

    @Test fun nonSeparatingFlatCreaseDoesNotCreateAHole() {
        val fold = verticalHinge(510f, separating = false)
        val layout = WindowPolicy.decide(facts(920f, 650.7f, fold = fold)) as WindowLayout.Dual
        assertEquals(LayoutReason.WIDE_FLAT_DUAL, layout.reason)
        assertEquals(24f, layout.gap.width, .001f)
    }

    @Test fun invalidHingeOutsideSafePanesIsNotTrustedAsDual() {
        val fold = FoldObservation(FoldAxis.VERTICAL, RectDp(930f, 0f, 940f, 650f), true, FoldState.FLAT)
        val layout = WindowPolicy.decide(facts(920f, 650.7f, fold = fold))
        assertTrue(layout is WindowLayout.Single)
        assertEquals(LayoutReason.UNSAFE_FOLD_BOUNDS, layout.reason)
    }

    @Test fun forceSingleHonorsHingeButNeverBuildsTwoColumns() {
        val layout = WindowPolicy.decide(facts(920f, 650.7f), allowDual = false) as WindowLayout.Single
        assertEquals(LayoutReason.PLANAR_SINGLE, layout.reason)
        assertEquals(600f, layout.content.width, .001f)
        assertEquals(160f, layout.content.left, .001f)
        val atHinge = WindowPolicy.decide(facts(920f, 650.7f, fold = verticalHinge(510f)), allowDual = false) as WindowLayout.Single
        assertEquals(0f, atHinge.content.left, .001f)
        assertEquals(502f, atHinge.content.right, .001f)
    }
}
