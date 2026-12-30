package ikken.shared

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * A row of a table drawn as a tree (contract 02 §5.3). [parent] is the index of the row it is under, [depth] the
 * number of rows above it in the tree (what the table indents by), [children] the indices of the rows right under it,
 * in query order.
 */
class TreeRow(val parent: Int?, val depth: Int, val children: List<Int>)

/**
 * The tree of [levels], one per row in query order: a row's children are the rows after it with a higher level, up
 * to the next row at its level or lower. A jump of more than one level (0 → 2) is still a child of the row before.
 */
fun treeRows(levels: List<Int>): List<TreeRow> {
    val parents = arrayOfNulls<Int>(levels.size)
    val depths = IntArray(levels.size)
    val children = List(levels.size) { mutableListOf<Int>() }
    // The rows a later row may be under, the nearest last.
    val open = ArrayDeque<Int>()
    levels.forEachIndexed { at, level ->
        while (open.isNotEmpty() && levels[open.last()] >= level) open.removeLast()
        open.lastOrNull()?.let { parent ->
            parents[at] = parent
            depths[at] = depths[parent] + 1
            children[parent] += at
        }
        open.addLast(at)
    }
    return levels.indices.map { TreeRow(parents[it], depths[it], children[it]) }
}

/** The level of every row of [result] from its column [levelColumn]: none, or one below 0, is 0. */
fun treeLevels(result: QueryResult, levelColumn: Int): List<Int> =
    result.rows.map { row -> ((row[levelColumn] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toIntOrNull() ?: 0).coerceAtLeast(0) }

/**
 * The rows shown, in the order shown: every top row and, under each row in [open], its children, depth first. Each
 * set of siblings goes through [sortSiblings] (the identity keeps query order), so a sorted row takes its rows with it.
 * A stack, not recursion: a level column that only climbs makes a tree as deep as the result is long.
 */
fun visibleTreeRows(tree: List<TreeRow>, open: Set<Int>, sortSiblings: (List<Int>) -> List<Int> = { it }): List<Int> {
    val shown = ArrayList<Int>(tree.size)
    val next = ArrayDeque<Int>()
    fun push(rows: List<Int>) = sortSiblings(rows).asReversed().forEach(next::addLast)
    push(tree.indices.filter { tree[it].parent == null })
    while (next.isNotEmpty()) {
        val row = next.removeLast()
        shown += row
        if (row in open) push(tree[row].children)
    }
    return shown
}

/** The rows open when the panel loads: those with children whose depth is under [expanded]. */
fun initiallyOpen(tree: List<TreeRow>, expanded: Int): Set<Int> =
    tree.indices.filter { tree[it].children.isNotEmpty() && tree[it].depth < expanded }.toSet()

/** The row [row] and every row under it, in query order, so closing a row also closes what was open under it. */
fun subtree(tree: List<TreeRow>, row: Int): List<Int> {
    val rows = mutableListOf<Int>()
    val next = ArrayDeque(listOf(row))
    while (next.isNotEmpty()) {
        val at = next.removeLast()
        rows += at
        tree[at].children.asReversed().forEach(next::addLast)
    }
    return rows
}

/**
 * A name for every row that a new result of the same query gives the same row: the values of [keyColumn] from its top
 * row down to it, so the rows open stay open when the panel refreshes. Null [keyColumn]: the row's place in the result.
 * Two siblings with the same value share a name, and open and close together.
 */
fun treeKeys(tree: List<TreeRow>, result: QueryResult, keyColumn: Int?): List<String> {
    val keys = ArrayList<String>(tree.size)
    tree.forEachIndexed { at, row ->
        val own = keyColumn?.let { result.rows[at][it].toString() } ?: at.toString()
        // A parent always comes before its children, so its name is already there.
        keys += row.parent?.let { keys[it] + KEY_SEPARATOR + own } ?: own
    }
    return keys
}

private const val KEY_SEPARATOR = "\u0000"
