package ikken.shared

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class GridLayoutTest {
    private fun panel(id: String, x: Int, y: Int, w: Int, h: Int) = Panel(id, layout = Layout(x, y, w, h), view = TextView(id))

    private fun List<Panel>.layouts() = associate { it.id to it.layout }

    @Test
    fun `a move to free cells changes only that panel`() {
        val panels = listOf(panel("a", 0, 0, 4, 4), panel("b", 4, 0, 4, 4))
        assertEquals(mapOf("a" to Layout(8, 2, 4, 4), "b" to Layout(4, 0, 4, 4)), GridLayout.move(panels, "a", 8, 2).layouts())
    }

    @Test
    fun `a move is kept inside the columns and above row zero, with the panel's size`() {
        val panels = listOf(panel("a", 0, 0, 4, 4))
        assertEquals(Layout(8, 0, 4, 4), GridLayout.move(panels, "a", 11, -3).single().layout)
        assertEquals(Layout(0, 7, 4, 4), GridLayout.move(panels, "a", -5, 7).single().layout)
    }

    @Test
    fun `covered panels are pushed down, and those they cover in turn, never sideways`() {
        val panels = listOf(panel("a", 0, 0, 6, 4), panel("b", 6, 0, 6, 4), panel("c", 6, 4, 6, 3), panel("d", 0, 4, 6, 3), panel("e", 6, 7, 3, 2))
        // `d` over the top of the right column, where no panel has its size: `b` is pushed below it, `c` below `b`
        // and `e` below `c`, while `a` in the other column is untouched.
        assertEquals(
            mapOf("a" to Layout(0, 0, 6, 4), "b" to Layout(6, 4, 6, 4), "c" to Layout(6, 8, 6, 3), "d" to Layout(6, 1, 6, 3), "e" to Layout(6, 11, 3, 2)),
            GridLayout.move(panels, "d", 6, 1).layouts(),
        )
    }

    @Test
    fun `a panel dragged down changes places with the one below instead of pushing every panel down`() {
        val panels = listOf(panel("a", 0, 0, 12, 6), panel("b", 0, 6, 12, 6), panel("c", 0, 12, 12, 6))
        assertEquals(
            mapOf("a" to Layout(0, 6, 12, 6), "b" to Layout(0, 0, 12, 6), "c" to Layout(0, 12, 12, 6)),
            GridLayout.move(panels, "a", 0, 6).layouts(),
        )
        // Dropped on the last panel: those two change places and the middle one stays.
        assertEquals(
            mapOf("a" to Layout(0, 12, 12, 6), "b" to Layout(0, 6, 12, 6), "c" to Layout(0, 0, 12, 6)),
            GridLayout.move(panels, "a", 0, 12).layouts(),
        )
    }

    @Test
    fun `a panel dropped on another of its own size changes places with it, in any direction`() {
        val side = listOf(panel("left", 0, 0, 6, 6), panel("right", 6, 0, 6, 6), panel("under", 0, 6, 12, 3))
        // Sideways: the two change places and the panel under them stays where it is.
        assertEquals(
            mapOf("left" to Layout(6, 0, 6, 6), "right" to Layout(0, 0, 6, 6), "under" to Layout(0, 6, 12, 3)),
            GridLayout.move(side, "left", 6, 0).layouts(),
        )
        assertEquals(
            mapOf("left" to Layout(6, 0, 6, 6), "right" to Layout(0, 0, 6, 6), "under" to Layout(0, 6, 12, 3)),
            GridLayout.move(side, "right", 0, 0).layouts(),
        )
        // Up and down, over two rows of a column.
        val stacked = listOf(panel("top", 6, 0, 6, 4), panel("bottom", 6, 4, 6, 4), panel("aside", 0, 0, 6, 8))
        assertEquals(
            mapOf("top" to Layout(6, 4, 6, 4), "bottom" to Layout(6, 0, 6, 4), "aside" to Layout(0, 0, 6, 8)),
            GridLayout.move(stacked, "top", 6, 4).layouts(),
        )
        // More than half is enough: the dragged panel snaps onto the other's place, it takes the dragged one's, and
        // the panel beside them is untouched. Half exactly is not enough.
        val half = listOf(panel("left", 0, 0, 6, 6), panel("right", 6, 0, 6, 6))
        assertEquals(
            mapOf("left" to Layout(6, 0, 6, 6), "right" to Layout(0, 0, 6, 6)),
            GridLayout.move(half, "left", 4, 0).layouts(),
        )
        // Half exactly is not enough: it stays beside the other, which is where it already was.
        assertEquals(mapOf("left" to Layout(0, 0, 6, 6), "right" to Layout(6, 0, 6, 6)), GridLayout.move(half, "left", 3, 0).layouts())
        // The same from the other side, and the same the other way round: nothing moves until more than half.
        assertEquals(mapOf("left" to Layout(0, 0, 6, 6), "right" to Layout(6, 0, 6, 6)), GridLayout.move(half, "right", 3, 0).layouts())
        assertEquals(
            mapOf("left" to Layout(6, 0, 6, 6), "right" to Layout(0, 0, 6, 6)),
            GridLayout.move(half, "right", 2, 0).layouts(),
        )
        // Not the same size: no swap, the covered panel goes below and the rest floats up.
        val uneven = listOf(panel("wide", 0, 0, 12, 4), panel("small", 0, 4, 4, 2))
        assertEquals(mapOf("wide" to Layout(0, 4, 12, 4), "small" to Layout(0, 0, 4, 2)), GridLayout.move(uneven, "wide", 0, 4).layouts())
    }

    @Test
    fun `the same drag up and down changes places at the same point, and nothing moves before it`() {
        val top = Layout(6, 0, 6, 4)
        val bottom = Layout(6, 4, 6, 4)
        val panels = listOf(panel("top", 6, 0, 6, 4), panel("bottom", 6, 4, 6, 4), panel("aside", 0, 0, 6, 8))
        val still = mapOf("top" to top, "bottom" to bottom, "aside" to Layout(0, 0, 6, 8))
        val changed = mapOf("top" to bottom, "bottom" to top, "aside" to Layout(0, 0, 6, 8))
        // Down: nothing until three of its four rows are over the other, whatever the panel beside them.
        assertEquals(still, GridLayout.move(panels, "top", 6, 1).layouts())
        assertEquals(still, GridLayout.move(panels, "top", 6, 2).layouts())
        assertEquals(changed, GridLayout.move(panels, "top", 6, 3).layouts())
        // Up: the same three rows of the same drag, from the other side.
        assertEquals(still, GridLayout.move(panels, "bottom", 6, 3).layouts())
        assertEquals(still, GridLayout.move(panels, "bottom", 6, 2).layouts())
        assertEquals(changed, GridLayout.move(panels, "bottom", 6, 1).layouts())
    }

    @Test
    fun `a panel dropped on the middle of another pushes it below itself`() {
        val panels = listOf(panel("top", 0, 0, 12, 4), panel("low", 0, 4, 12, 4))
        assertEquals(mapOf("top" to Layout(0, 4, 12, 4), "low" to Layout(0, 0, 12, 4)), GridLayout.move(panels, "low", 0, 0).layouts())
    }

    @Test
    fun `a resize pushes what the panel grows over and is kept inside the grid`() {
        val panels = listOf(panel("a", 0, 0, 4, 4), panel("b", 4, 0, 4, 4), panel("c", 0, 4, 4, 4))
        assertEquals(mapOf("a" to Layout(0, 0, 6, 6), "b" to Layout(4, 6, 4, 4), "c" to Layout(0, 6, 4, 4)), GridLayout.resize(panels, "a", 6, 6).layouts())
        assertEquals(Layout(4, 0, 8, 1), GridLayout.resize(panels, "b", 40, 0).first { it.id == "b" }.layout)
        assertEquals(Layout(0, 0, 1, 1), GridLayout.resize(panels, "a", 0, -2).first { it.id == "a" }.layout)
    }

    @Test
    fun `nothing changes for the same place, and for a panel that is not there`() {
        val panels = listOf(panel("a", 0, 0, 4, 4), panel("b", 4, 0, 4, 4))
        assertEquals(panels, GridLayout.move(panels, "a", 0, 0))
        assertSame(panels[1], GridLayout.move(panels, "a", 0, 0)[1])
        assertSame(panels, GridLayout.move(panels, "missing", 3, 3))
        assertEquals(panels, GridLayout.resize(panels, "b", 4, 4))
    }

    @Test
    fun `whatever is asked, the result never overlaps, stays in the grid, and leaves no panel room to float up`() {
        val random = Random(20260920)
        repeat(500) {
            // A valid tab: panels are dropped in one by one through the engine itself.
            var panels = emptyList<Panel>()
            repeat(random.nextInt(1, 9)) { index ->
                val w = random.nextInt(1, 13)
                panels = GridLayout.place(panels + panel("p$index", 0, 0, 1, 1), "p$index", Layout(random.nextInt(0, 13 - w), random.nextInt(0, 12), w, random.nextInt(1, 7)))
            }
            assertValid(panels)

            val id = panels[random.nextInt(panels.size)].id
            val result = if (random.nextBoolean()) GridLayout.move(panels, id, random.nextInt(-3, 15), random.nextInt(-3, 20))
            else GridLayout.resize(panels, id, random.nextInt(-1, 15), random.nextInt(-1, 12))
            assertValid(result)
            assertEquals(panels.map { it.id }, result.map { it.id })
            panels.zip(result).filter { it.first.id != id }.forEach { (before, after) ->
                assertEquals(before.layout.copy(y = after.layout.y), after.layout, "only y may change")
                // As high as it fits: a row higher would cover something. The asked panel stays where it was put.
                val higher = after.layout.copy(y = after.layout.y - 1)
                val blocked = after.layout.y == 0 || result.any { it.id != after.id && GridLayout.overlap(it.layout, higher) }
                assertTrue(blocked, "${after.id} of $result could float up")
            }
            assertEquals(result, GridLayout.place(panels, id, result.first { it.id == id }.layout), "deterministic")
        }
    }

    private fun assertValid(panels: List<Panel>) {
        panels.forEach { assertEquals(GridLayout.clamp(it.layout), it.layout, "inside the grid") }
        for ((index, a) in panels.withIndex()) for (b in panels.drop(index + 1)) assertFalse(GridLayout.overlap(a.layout, b.layout), "$a overlaps $b")
    }
}
