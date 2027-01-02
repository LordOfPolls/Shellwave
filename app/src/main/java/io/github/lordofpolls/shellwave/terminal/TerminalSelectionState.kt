package io.github.lordofpolls.shellwave.terminal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import com.termux.terminal.TerminalEmulator

/** Coordinates throughout are [TerminalSelection]'s external row system, same as `topRow`. */
class TerminalSelectionState {
    var selection by mutableStateOf<TerminalSelection?>(null)
        private set

    private var anchor: TerminalSelection? = null

    private var handleDragOrigin: TerminalSelection? = null

    fun clear() {
        selection = null
        anchor = null
    }

    fun selectWord(
        emulator: TerminalEmulator,
        cellWidth: Float,
        cellHeightPx: Int,
        topRow: Int,
        offset: Offset
    ) {
        anchor = wordAt(emulator, cellWidth, cellHeightPx, topRow, offset)
        selection = anchor
    }

    fun extendTo(
        emulator: TerminalEmulator,
        cellWidth: Float,
        cellHeightPx: Int,
        topRow: Int,
        offset: Offset
    ) {
        val pressed = anchor ?: return
        selection = pressed.union(wordAt(emulator, cellWidth, cellHeightPx, topRow, offset))
    }

    private fun wordAt(
        emulator: TerminalEmulator,
        cellWidth: Float,
        cellHeightPx: Int,
        topRow: Int,
        offset: Offset
    ): TerminalSelection {
        val col = (offset.x / cellWidth).toInt().coerceIn(0, emulator.mColumns - 1)
        val screenRow = (offset.y / cellHeightPx).toInt().coerceIn(0, emulator.mRows - 1)
        return wordSelectionAt(emulator, col, screenRow + topRow)
    }

    fun selectAll(emulator: TerminalEmulator) {
        anchor = null
        selection = TerminalSelection(
            0,
            -emulator.screen.activeTranscriptRows,
            emulator.mColumns - 1,
            emulator.mRows - 1
        )
    }

    fun shiftForScroll(scrolled: Int) {
        selection = selection?.shifted(scrolled)
        anchor = anchor?.shifted(scrolled)
        handleDragOrigin = handleDragOrigin?.shifted(scrolled)
    }

    private fun TerminalSelection.shifted(scrolled: Int) =
        copy(startRow = startRow - scrolled, endRow = endRow - scrolled)

    fun selectedText(emulator: TerminalEmulator): String? {
        val sel = selection?.normalized() ?: return null
        return emulator.getSelectedText(sel.startCol, sel.startRow, sel.endCol, sel.endRow)
    }

    fun beginHandleDrag() {
        handleDragOrigin = selection
    }

    /**
     * [dx] and [dy] are the finger's whole travel since [beginHandleDrag], so travel lost to clamping
     * or to [validColumn] on one event is not missing from the next.
     *
     * A handle is clamped so it cannot cross the other: dragging start past end holds it at end's
     * position instead of swapping which handle is "start". [validColumn] then snaps the landing column
     * off the trailing half of a wide character.
     */
    fun dragHandle(
        emulator: TerminalEmulator,
        cellWidth: Float,
        cellHeightPx: Int,
        isStart: Boolean,
        dx: Float,
        dy: Float
    ) {
        val sel = selection ?: return
        val origin = handleDragOrigin ?: return
        val colDelta = (dx / cellWidth).toInt()
        val rowDelta = (dy / cellHeightPx).toInt()

        val minRow = -emulator.screen.activeTranscriptRows
        val maxRow = emulator.mRows - 1
        val maxCol = emulator.mColumns - 1

        selection =
            if (isStart) {
                var row = (origin.startRow + rowDelta).coerceIn(minRow, maxRow)
                var col = (origin.startCol + colDelta).coerceIn(0, maxCol)
                if (row > sel.endRow) row = sel.endRow
                if (row == sel.endRow && col > sel.endCol) col = sel.endCol
                sel.copy(startRow = row, startCol = validColumn(emulator, row, col))
            } else {
                var row = (origin.endRow + rowDelta).coerceIn(minRow, maxRow)
                var col = (origin.endCol + colDelta).coerceIn(0, maxCol)
                if (row < sel.startRow) row = sel.startRow
                if (row == sel.startRow && col < sel.startCol) col = sel.startCol
                sel.copy(endRow = row, endCol = validColumn(emulator, row, col + 1) - 1)
            }
    }
}

@Composable
fun rememberTerminalSelectionState(): TerminalSelectionState = remember { TerminalSelectionState() }
