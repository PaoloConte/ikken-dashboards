package ikken.shared

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

class TableTreeRowsTest {
    // FLINT > EMBER > ES, DE; FLINT > BLUE > NO; MAPLE > ETA
    private val levels = listOf(0, 1, 2, 2, 1, 2, 0, 1)
    private val tree = treeRows(levels)

    @Test
    fun aRowsChildrenAreTheRowsAfterItWithAHigherLevelUpToTheNextAtItsLevelOrLower() {
        assertEquals(listOf(null, 0, 1, 1, 0, 4, null, 6), tree.map { it.parent })
        assertEquals(listOf(0, 1, 2, 2, 1, 2, 0, 1), tree.map { it.depth })
        assertEquals(listOf(listOf(1, 4), listOf(2, 3), emptyList(), emptyList(), listOf(5), emptyList(), listOf(7), emptyList()), tree.map { it.children })
    }

    @Test
    fun aJumpOfMoreThanOneLevelIsStillAChildOfTheRowBefore() {
        val jump = treeRows(listOf(0, 2, 1, 0))
        assertEquals(listOf(null, 0, 0, null), jump.map { it.parent })
        assertEquals(listOf(0, 1, 1, 0), jump.map { it.depth })
    }

    @Test
    fun onlyTheTopRowsAndTheChildrenOfOpenRowsAreShown() {
        assertEquals(listOf(0, 6), visibleTreeRows(tree, emptySet()))
        assertEquals(listOf(0, 1, 4, 6), visibleTreeRows(tree, setOf(0)))
        assertEquals(listOf(0, 1, 2, 3, 4, 6), visibleTreeRows(tree, setOf(0, 1)))
        // An open row under a closed one stays hidden.
        assertEquals(listOf(0, 6), visibleTreeRows(tree, setOf(1, 4)))
    }

    @Test
    fun sortingOrdersSiblingsAndARowTakesItsRowsWithIt() {
        val reversed = visibleTreeRows(tree, setOf(0, 1, 4, 6)) { it.reversed() }
        assertEquals(listOf(6, 7, 0, 4, 5, 1, 3, 2), reversed)
    }

    @Test
    fun expandedOpensTheRowsWithChildrenAboveThatDepth() {
        assertEquals(emptySet(), initiallyOpen(tree, 0))
        assertEquals(setOf(0, 6), initiallyOpen(tree, 1))
        assertEquals(setOf(0, 1, 4, 6), initiallyOpen(tree, 5))
        assertEquals(listOf(0, 1, 2, 3, 4, 5), subtree(tree, 0))
    }

    @Test
    fun aMissingOrNegativeLevelIsZero() {
        val result = QueryResult(
            listOf(QueryColumn("level", ColumnType.INT)),
            listOf<JsonElement>(JsonPrimitive(1), JsonNull, JsonPrimitive(-3), JsonPrimitive("2")).map { listOf(it) },
            truncated = false,
            durationMs = 1,
        )
        assertEquals(listOf(1, 0, 0, 2), treeLevels(result, 0))
    }

    @Test
    fun aTreeAsDeepAsTheResultIsLongIsWalkedWithoutRecursion() {
        val chain = treeRows(List(100_000) { it })
        val all = chain.indices.toSet()
        assertEquals(100_000, visibleTreeRows(chain, all).size)
        assertEquals(100_000, subtree(chain, 0).size)
    }

    @Test
    fun aRowIsNamedByTheValuesFromItsTopRowDown() {
        val names = listOf("FLINT", "EMBER", "ES", "DE", "BLUE", "NO", "MAPLE", "ETA")
        val result = QueryResult(listOf(QueryColumn("name", ColumnType.STRING)), names.map { listOf(JsonPrimitive(it)) }, truncated = false, durationMs = 1)
        val keys = treeKeys(tree, result, 0)
        assertEquals(keys[1], keys[0] + "\u0000" + "\"EMBER\"")
        assertEquals(keys.size, keys.toSet().size)
        // The same rows in a new result, one more at the top: the names do not move with the indices.
        val longer = treeRows(listOf(0) + levels)
        val moved = QueryResult(result.columns, listOf(listOf(JsonPrimitive("AAA"))) + result.rows, truncated = false, durationMs = 1)
        assertEquals(keys, treeKeys(longer, moved, 0).drop(1))
        assertEquals(listOf("0", "0\u00001"), treeKeys(treeRows(listOf(0, 1)), result, null))
    }
}
