package com.nuvio.app.core.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInWindow
import kotlin.math.abs

/**
 * Where a page's composed shelves sit, so Up and Down can land on the card visually above or below the focused one
 * instead of the one at the same index. A landscape Continue Watching card is about twice a poster's width: by
 * index, Down from its third card went to the third poster, a card's width to the left of it (upstream's cards
 * get the visual landing from Compose's own focus search; Home moves focus itself).
 *
 * Rows register while composed and unregister on dispose, so nothing here outlives a row's layout.
 */
class ShelfRowGeometry {
    private class Row(val state: LazyListState) {
        var coordinates: LayoutCoordinates? = null
    }

    private val rows = HashMap<Int, Row>()
    private val slots = HashMap<Int, ShelfRowGeometrySlot>()

    /** The same slot object for a row each time, so providing it does not recompose the row. */
    fun slot(rowIndex: Int): ShelfRowGeometrySlot = slots.getOrPut(rowIndex) { ShelfRowGeometrySlot(this, rowIndex) }

    internal fun register(rowIndex: Int, state: LazyListState) {
        if (rows[rowIndex]?.state !== state) rows[rowIndex] = Row(state)
    }

    internal fun unregister(rowIndex: Int, state: LazyListState) {
        if (rows[rowIndex]?.state === state) rows.remove(rowIndex)
    }

    internal fun place(rowIndex: Int, state: LazyListState, coordinates: LayoutCoordinates) {
        // Layout can come before the row's registering effect has run.
        val row = rows[rowIndex]?.takeIf { it.state === state } ?: Row(state).also { rows[rowIndex] = it }
        row.coordinates = coordinates
    }

    private class Card(val index: Int, val left: Float, val width: Int)

    private fun visibleCards(rowIndex: Int): List<Card>? {
        val row = rows[rowIndex] ?: return null
        val coordinates = row.coordinates?.takeIf { it.isAttached } ?: return null
        val rowLeft = coordinates.positionInWindow().x
        val layout = row.state.layoutInfo
        // An item's offset counts from after the leading content padding; viewportStartOffset is minus that padding.
        return layout.visibleItemsInfo.map { Card(it.index, rowLeft + it.offset - layout.viewportStartOffset, it.size) }
    }

    /**
     * The card of row [toRow] under (or over) card [fromItem] of row [fromRow], or null to keep the index: either
     * row is not composed or laid out, or both rows' cards are the same width (same-shape rows keep the index, as
     * they always have, so a row scrolled further than its neighbour still carries the column across).
     */
    fun alignedIndex(fromRow: Int, fromItem: Int, toRow: Int): Int? {
        val from = visibleCards(fromRow)?.firstOrNull { it.index == fromItem } ?: return null
        val targets = visibleCards(toRow)?.takeIf { it.isNotEmpty() } ?: return null
        if (!differentShape(from.width, targets.first().width)) return null
        return nearestCard(from.left + from.width / 2f, targets.map { Triple(it.index, it.left, it.width) })
    }

    companion object {
        /** Widths within a few percent are the same card shape (rounding, a highlighted card's own size). */
        internal fun differentShape(a: Int, b: Int): Boolean = abs(a - b) > maxOf(a, b) * 0.08f

        /** The card ([index], left, width) whose centre is nearest [centerX]; null for none. */
        internal fun nearestCard(centerX: Float, cards: List<Triple<Int, Float, Int>>): Int? =
            cards.minByOrNull { (_, left, width) -> abs(left + width / 2f - centerX) }?.first
    }
}

/** The page's [ShelfRowGeometry] and this shelf's row number in it; null where nothing navigates by position. */
class ShelfRowGeometrySlot(val geometry: ShelfRowGeometry, val rowIndex: Int)

val LocalShelfRowGeometrySlot = staticCompositionLocalOf<ShelfRowGeometrySlot?> { null }
