package dev.trafficlight.app.domain

/** Width classes used by Material adaptive guidance; height is classified separately. */
enum class WidthClass { COMPACT, MEDIUM, EXPANDED, LARGE }

enum class HeightClass { COMPACT, MEDIUM, EXPANDED }

enum class FoldAxis { VERTICAL, HORIZONTAL }

enum class FoldState { FLAT, HALF_OPENED }

data class RectDp(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val isEmpty: Boolean get() = width <= 0f || height <= 0f
}

/** Android window bounds already exclude other applications' windows. */
data class FoldObservation(
    val axis: FoldAxis,
    val boundsDp: RectDp,
    val isSeparating: Boolean,
    val state: FoldState,
)

data class WindowFacts(
    val widthDp: Float,
    val heightDp: Float,
    val safeInsets: RectDp,
    /** In window coordinates, as supplied by FoldingFeature.bounds after px-to-dp conversion. */
    val fold: FoldObservation? = null,
) {
    val widthClass: WidthClass
        get() = when {
            widthDp < 600f -> WidthClass.COMPACT
            widthDp < 840f -> WidthClass.MEDIUM
            widthDp < 1200f -> WidthClass.EXPANDED
            else -> WidthClass.LARGE
        }

    val heightClass: HeightClass
        get() = when {
            heightDp < 480f -> HeightClass.COMPACT
            heightDp < 900f -> HeightClass.MEDIUM
            else -> HeightClass.EXPANDED
        }
}

enum class WindowMode { SINGLE, DUAL }

enum class LayoutReason {
    WIDE_FLAT_DUAL,
    WIDE_VERTICAL_FOLD_DUAL,
    BELOW_WIDE_THRESHOLD,
    SHORT_WINDOW,
    PANE_TOO_NARROW,
    HORIZONTAL_FOLD,
    HALF_OPEN_WINDOW,
    UNSAFE_FOLD_BOUNDS,
    PORTRAIT_WINDOW,
    PLANAR_SINGLE,
}

sealed interface WindowLayout {
    val reason: LayoutReason

    data class Single(
        /** Centered single-column reading area inside the safe pane; never includes bars or a separating hinge. */
        val content: RectDp,
        override val reason: LayoutReason,
    ) : WindowLayout

    data class Dual(
        val left: RectDp,
        val right: RectDp,
        /** Separating hinge or breathing gap between the two content panes. */
        val gap: RectDp,
        override val reason: LayoutReason,
    ) : WindowLayout
}

/**
 * The single authoritative presentation decision. Inputs are actual Activity
 * window facts, never display size or orientation alone.
 */
object WindowPolicy {
    const val WIDE_MIN_WIDTH_DP = 840f
    const val DUAL_MIN_HEIGHT_DP = 480f
    const val MIN_PANE_WIDTH_DP = 360f
    const val PANE_GAP_DP = 24f
    /** Expanded portrait remains one readable column instead of stretching a dashboard across the whole window. */
    const val SINGLE_MAX_WIDTH_DP = 600f
    private const val LEFT_FRACTION = 0.56f

    fun decide(facts: WindowFacts, allowDual: Boolean = true): WindowLayout {
        val safeLeft = facts.safeInsets.left.coerceIn(0f, facts.widthDp)
        val safeTop = facts.safeInsets.top.coerceIn(0f, facts.heightDp)
        val safeRight = (facts.widthDp - facts.safeInsets.right).coerceIn(safeLeft, facts.widthDp)
        val safeBottom = (facts.heightDp - facts.safeInsets.bottom).coerceIn(safeTop, facts.heightDp)
        val safe = RectDp(safeLeft, safeTop, safeRight, safeBottom)
        val fold = facts.fold

        if (fold?.state == FoldState.HALF_OPENED) {
            return singleAvoidingFold(safe, fold, LayoutReason.HALF_OPEN_WINDOW)
        }

        if (fold != null && fold.isSeparating) {
            val split = splitAroundFold(safe, fold)
            if (split == null) {
                // With unusable bounds the complete safe band is preferable to
                // trusting a fabricated hinge position.
                return centeredSingle(safe, LayoutReason.UNSAFE_FOLD_BOUNDS)
            }
            val (first, second) = split
            if (facts.widthDp < WIDE_MIN_WIDTH_DP) {
                return largerPane(first, second, LayoutReason.BELOW_WIDE_THRESHOLD)
            }
            if (!allowDual) return largerPane(first, second, LayoutReason.PLANAR_SINGLE)
            if (facts.heightDp < DUAL_MIN_HEIGHT_DP || safe.height < DUAL_MIN_HEIGHT_DP) {
                return largerPane(first, second, LayoutReason.SHORT_WINDOW)
            }
            if (facts.widthDp <= facts.heightDp) {
                return largerPane(first, second, LayoutReason.PORTRAIT_WINDOW)
            }
            if (fold.axis == FoldAxis.HORIZONTAL) {
                return largerPane(first, second, LayoutReason.HORIZONTAL_FOLD)
            }
            if (first.width < MIN_PANE_WIDTH_DP || second.width < MIN_PANE_WIDTH_DP) {
                return largerPane(first, second, LayoutReason.PANE_TOO_NARROW)
            }
            return WindowLayout.Dual(
                left = first,
                right = second,
                gap = RectDp(first.right, safe.top, second.left, safe.bottom),
                reason = LayoutReason.WIDE_VERTICAL_FOLD_DUAL,
            )
        }

        if (facts.widthDp < WIDE_MIN_WIDTH_DP) {
            return centeredSingle(safe, LayoutReason.BELOW_WIDE_THRESHOLD)
        }
        if (!allowDual) return centeredSingle(safe, LayoutReason.PLANAR_SINGLE)
        if (facts.heightDp < DUAL_MIN_HEIGHT_DP || safe.height < DUAL_MIN_HEIGHT_DP) {
            return centeredSingle(safe, LayoutReason.SHORT_WINDOW)
        }
        if (facts.widthDp <= facts.heightDp) {
            return centeredSingle(safe, LayoutReason.PORTRAIT_WINDOW)
        }
        val distributable = safe.width - PANE_GAP_DP
        if (distributable < MIN_PANE_WIDTH_DP * 2f) {
            return centeredSingle(safe, LayoutReason.PANE_TOO_NARROW)
        }
        val rightWidth = maxOf(MIN_PANE_WIDTH_DP, distributable * (1f - LEFT_FRACTION))
            .coerceAtMost(distributable - MIN_PANE_WIDTH_DP)
        val leftWidth = distributable - rightWidth
        val left = RectDp(safe.left, safe.top, safe.left + leftWidth, safe.bottom)
        val right = RectDp(left.right + PANE_GAP_DP, safe.top, safe.right, safe.bottom)
        return WindowLayout.Dual(left, right, RectDp(left.right, safe.top, right.left, safe.bottom), LayoutReason.WIDE_FLAT_DUAL)
    }

    private fun splitAroundFold(safe: RectDp, fold: FoldObservation): Pair<RectDp, RectDp>? {
        val bounds = fold.boundsDp
        // A book-style separating hinge can be reported as a zero-thickness
        // line (left == right) or (top == bottom). It is still a valid cut:
        // treating it as invalid would let one pane draw across the crease.
        if (bounds.right < bounds.left || bounds.bottom < bounds.top) return null
        if (bounds.left < 0f || bounds.top < 0f || bounds.right > Float.MAX_VALUE || bounds.bottom > Float.MAX_VALUE) return null
        return when (fold.axis) {
            FoldAxis.VERTICAL -> {
                if (bounds.height <= 0f) return null
                if (bounds.left < safe.left || bounds.right > safe.right) return null
                if (bounds.top > safe.bottom || bounds.bottom < safe.top) return null
                RectDp(safe.left, safe.top, bounds.left, safe.bottom) to
                    RectDp(bounds.right, safe.top, safe.right, safe.bottom)
            }
            FoldAxis.HORIZONTAL -> {
                if (bounds.width <= 0f) return null
                if (bounds.top < safe.top || bounds.bottom > safe.bottom) return null
                if (bounds.left > safe.right || bounds.right < safe.left) return null
                RectDp(safe.left, safe.top, safe.right, bounds.top) to
                    RectDp(safe.left, bounds.bottom, safe.right, safe.bottom)
            }
        }
    }

    private fun singleAvoidingFold(safe: RectDp, fold: FoldObservation, reason: LayoutReason): WindowLayout {
        if (!fold.isSeparating) return centeredSingle(safe, reason)
        val split = splitAroundFold(safe, fold) ?: return centeredSingle(safe, LayoutReason.UNSAFE_FOLD_BOUNDS)
        return largerPane(split.first, split.second, reason)
    }

    private fun largerPane(first: RectDp, second: RectDp, reason: LayoutReason): WindowLayout {
        val firstArea = first.width.toDouble() * first.height.toDouble()
        val secondArea = second.width.toDouble() * second.height.toDouble()
        return centeredSingle(if (firstArea >= secondArea) first else second, reason)
    }

    private fun centeredSingle(safe: RectDp, reason: LayoutReason): WindowLayout.Single {
        val width = minOf(safe.width, SINGLE_MAX_WIDTH_DP)
        val left = safe.left + (safe.width - width) / 2f
        return WindowLayout.Single(
            content = RectDp(left, safe.top, left + width, safe.bottom),
            reason = reason,
        )
    }
}
