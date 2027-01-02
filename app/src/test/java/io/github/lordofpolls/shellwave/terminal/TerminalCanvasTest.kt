package io.github.lordofpolls.shellwave.terminal

import androidx.compose.ui.geometry.Offset
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalOutput
import com.termux.terminal.TerminalSessionClient
import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalCanvasTest {
    @Test
    fun `columns use the fractional cell width so the last one stays on screen`() {
        // The truncated width 21 would give 51 columns, two more than fit.
        assertEquals(49, terminalColumns(1080, 21.7f))
        // The truncated width 16 would give 67.
        assertEquals(66, terminalColumns(1080, 16.2f))
    }

    @Test
    fun `a box narrower than one cell still has a column`() {
        assertEquals(1, terminalColumns(5, 21.7f))
    }

    @Test
    fun `selection stays under the finger at the far right of the row`() {
        val emulator = TerminalEmulator(NoopOutput(), 49, 4, 0, 0, 100, NoopClient())
        val line = " ".repeat(44) + "x"
        emulator.append(line.toByteArray(), line.length)
        val state = TerminalSelectionState()

        state.selectWord(emulator, 21.7f, 40, 0, Offset(44.5f * 21.7f, 10f))
        assertEquals(TerminalSelection(44, 0, 44, 0), state.selection)

        state.beginHandleDrag()
        state.dragHandle(emulator, 21.7f, 40, isStart = true, dx = -30.5f * 21.7f, dy = 0f)
        assertEquals(14, state.selection?.startCol)
    }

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
}
