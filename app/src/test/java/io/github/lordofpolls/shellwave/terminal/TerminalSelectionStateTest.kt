package io.github.lordofpolls.shellwave.terminal

import androidx.compose.ui.geometry.Offset
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalOutput
import com.termux.terminal.TerminalSessionClient
import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalSelectionStateTest {

    private class NoopOutput : TerminalOutput() {
        override fun write(data: ByteArray, offset: Int, count: Int) {}
        override fun titleChanged(oldTitle: String?, newTitle: String?) {}
        override fun onCopyTextToClipboard(text: String?) {}
        override fun onPasteTextFromClipboard() {}
        override fun onBell() {}
        override fun onColorsChanged() {}
    }

    private class NoopClient : TerminalSessionClient {
        override fun onTerminalCursorStateChange(state: Boolean) {}
        override fun getTerminalCursorStyle(): Int? = null
        override fun logError(tag: String, message: String) {}
        override fun logWarn(tag: String, message: String) {}
        override fun logInfo(tag: String, message: String) {}
        override fun logDebug(tag: String, message: String) {}
        override fun logVerbose(tag: String, message: String) {}
    }

    private val emulator =
        TerminalEmulator(NoopOutput(), 20, 4, 0, 0, 100, NoopClient()).apply {
            val text = "one two\r\nthree four\r\nfive six\r\nseven".toByteArray()
            append(text, text.size)
        }
    private val state = TerminalSelectionState()

    private fun cell(col: Int, row: Int) = Offset(col * 10f + 5f, row * 20f + 10f)
    private fun press(col: Int, row: Int) = state.selectWord(emulator, 10f, 20, 0, cell(col, row))
    private fun drag(col: Int, row: Int) = state.extendTo(emulator, 10f, 20, 0, cell(col, row))

    @Test
    fun `dragging forward on the same row keeps the anchor word`() {
        press(1, 1)
        drag(7, 1)
        assertEquals(TerminalSelection(0, 1, 9, 1), state.selection)
    }

    @Test
    fun `dragging down to a later row keeps the anchor word`() {
        press(7, 1)
        drag(1, 2)
        assertEquals(TerminalSelection(6, 1, 3, 2), state.selection)
    }

    @Test
    fun `dragging up to an earlier row keeps the anchor word`() {
        press(1, 1)
        drag(5, 0)
        assertEquals(TerminalSelection(4, 0, 4, 1), state.selection)
    }

    @Test
    fun `dragging out and back restores just the anchor word`() {
        press(1, 1)
        drag(6, 2)
        drag(2, 1)
        assertEquals(TerminalSelection(0, 1, 4, 1), state.selection)
    }

    @Test
    fun `extending after a scroll unions with the shifted anchor`() {
        press(1, 1)
        emulator.append("\r\n".toByteArray(), 2)
        state.shiftForScroll(1)
        drag(1, 2)
        assertEquals(TerminalSelection(0, 0, 4, 2), state.selection)
    }

    private fun dragEndHandle(cols: Int, rows: Int) =
        state.dragHandle(emulator, 10f, 20, isStart = false, dx = cols * 10f, dy = rows * 20f)

    private fun showWide(text: String) {
        val bytes = "\u001B[2J\u001B[H$text".toByteArray()
        emulator.append(bytes, bytes.size)
    }

    @Test
    fun `a handle dragged past the other one and back returns to where it started`() {
        press(1, 2)
        state.beginHandleDrag()
        dragEndHandle(0, -2)
        assertEquals(2, state.selection?.endRow)
        dragEndHandle(0, 0)
        assertEquals(TerminalSelection(0, 2, 3, 2), state.selection)
    }

    @Test
    fun `a handle dragged one cell at a time passes wide characters`() {
        showWide("ab 你好世界 cd")
        press(0, 0)
        drag(12, 0)
        assertEquals(13, state.selection?.endCol)
        state.beginHandleDrag()
        for (step in 1..12) dragEndHandle(-step, 0)
        assertEquals(1, state.selection?.endCol)
    }

    @Test
    fun `the end handle lands on the last cell of a wide character`() {
        showWide("你好 cd")
        press(0, 0)
        state.beginHandleDrag()
        dragEndHandle(0, 0)
        assertEquals(3, state.selection?.endCol)
        dragEndHandle(-2, 0)
        assertEquals(1, state.selection?.endCol)
        dragEndHandle(30, 0)
        assertEquals(19, state.selection?.endCol)
    }

    @Test
    fun `a handle drag follows the text when output scrolls it`() {
        press(1, 2)
        state.beginHandleDrag()
        state.shiftForScroll(1)
        dragEndHandle(0, 1)
        assertEquals(TerminalSelection(0, 1, 3, 2), state.selection)
    }

    @Test
    fun `either half of a wide character selects its whole word`() {
        showWide("你好 cd")
        press(2, 0)
        val word = state.selection
        press(3, 0)
        assertEquals(word, state.selection)
        assertEquals("你好", state.selectedText(emulator))
    }

    @Test
    fun `clear and select all stop a held press from extending`() {
        press(1, 1)
        state.clear()
        drag(1, 2)
        assertEquals(null, state.selection)

        press(1, 1)
        state.selectAll(emulator)
        val all = state.selection
        drag(1, 2)
        assertEquals(all, state.selection)
    }
}
