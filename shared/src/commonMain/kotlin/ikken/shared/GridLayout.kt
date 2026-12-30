package ikken.shared

import kotlin.math.abs

/**
 * Moving and resizing a panel on the [GRID_COLUMNS]-column grid of one tab (ADR 0022). The changed panel goes where
 * it is asked to, snapped to whole cells and kept inside the columns — except over a panel of its own size, which it
 * stays beside until it covers **more than half** of it; then it takes that one's place and that one takes the
 * dragged panel's: they **change places**, in any direction — left, right, up or down, and at the same point in every
 * direction (owner, 2026-09-20). Otherwise the panels it
 * covers are pushed below it, and the rest keep their order and their columns and float **up** as far as they fit, so
 * that the room it leaves is taken by the panels under it instead of every panel moving further down. Nothing moves
 * sideways of its own accord and the result never overlaps.
 */
object GridLayout {
    /** [panels] with the panel [id] at column [x], row [y]; unchanged when there is no such panel. */
    fun move(panels: List<Panel>, id: String, x: Int, y: Int): List<Panel> =
        place(panels, id) { it.copy(x = x, y = y) }

    /**
     * [panels] with the panel [id] [w] columns wide and [h] rows high, its corner staying where it is: the width ends
     * at the last column. Unchanged when there is no such panel.
     */
    fun resize(panels: List<Panel>, id: String, w: Int, h: Int): List<Panel> =
        place(panels, id) { it.copy(w = w.coerceAtMost(GRID_COLUMNS - it.x.coerceIn(0, GRID_COLUMNS - 1)), h = h) }

    /** [panels] with the panel [id] at [layout], brought inside the grid first. */
    fun place(panels: List<Panel>, id: String, layout: Layout): List<Panel> = place(panels, id) { layout }

    /**
     * [layout] inside the grid: the size first (`w` 1–[GRID_COLUMNS], `h` ≥ 1), then the position, so that a panel
     * dragged past the right edge stops there with its width.
     */
    fun clamp(layout: Layout): Layout {
        val w = layout.w.coerceIn(1, GRID_COLUMNS)
        return Layout(x = layout.x.coerceIn(0, GRID_COLUMNS - w), y = layout.y.coerceAtLeast(0), w = w, h = layout.h.coerceAtLeast(1))
    }

    fun overlap(a: Layout, b: Layout): Boolean = a.x < b.x + b.w && b.x < a.x + a.w && a.y < b.y + b.h && b.y < a.y + a.h

    /** Cells [a] and [b] have in common. */
    fun overlapArea(a: Layout, b: Layout): Int {
        val columns = minOf(a.x + a.w, b.x + b.w) - maxOf(a.x, b.x)
        val rows = minOf(a.y + a.h, b.y + b.h) - maxOf(a.y, b.y)
        return if (columns > 0 && rows > 0) columns * rows else 0
    }

    /** [target] off [other]'s cells, the shortest way out; down or up before sideways when they are as far. */
    private fun beside(target: Layout, other: Layout): Layout =
        listOf(
            target.copy(y = other.y - target.h),
            target.copy(y = other.y + other.h),
            target.copy(x = other.x - target.w),
            target.copy(x = other.x + other.w),
        ).filter { it.y >= 0 && it.x >= 0 && it.x + it.w <= GRID_COLUMNS }
            .minByOrNull { abs(it.x - target.x) + abs(it.y - target.y) } ?: target

    private fun place(panels: List<Panel>, id: String, change: (Layout) -> Layout): List<Panel> {
        val changed = panels.find { it.id == id } ?: return panels
        val target = clamp(change(changed.layout))
        // The changed panel is settled first; the others follow in their order, each as high as the settled ones
        // allow. A panel only ever goes down from the top row, to just below a settled one, so this ends and nothing
        // overlaps; the panels keep their order, because a later one can never end up above an earlier one.
        // The panel of its own size it covers most. Over more than half of it, the two change places and nothing else
        // moves; under that it is not taken as moved onto it at all and stays beside it, so that the two answer the
        // same way whichever side it comes from. A resize never does this — its size is no longer the one that was
        // there.
        val sameSize = target.w == changed.layout.w && target.h == changed.layout.h
        val candidate = panels
            .filter { it.id != id && sameSize && it.layout.w == target.w && it.layout.h == target.h && overlap(it.layout, target) }
            .maxByOrNull { overlapArea(it.layout, target) }
        val swapped = candidate?.takeIf { overlapArea(it.layout, target) * 2 > target.w * target.h }
        val settled = LinkedHashMap<String, Layout>()
        settled[id] = when {
            swapped != null -> swapped.layout
            candidate != null -> beside(target, candidate.layout)
            else -> target
        }
        if (swapped != null) settled[swapped.id] = changed.layout
        panels.filter { it.id != id && it.id != swapped?.id }.sortedWith(compareBy({ it.layout.y }, { it.layout.x }, { it.id })).forEach { panel ->
            var layout = panel.layout.copy(y = 0)
            while (true) {
                val below = settled.values.filter { overlap(it, layout) }.maxOfOrNull { it.y + it.h } ?: break
                layout = layout.copy(y = below)
            }
            settled[panel.id] = layout
        }
        return panels.map { panel -> settled.getValue(panel.id).let { if (it == panel.layout) panel else panel.copy(layout = it) } }
    }
}
