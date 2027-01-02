package io.github.lordofpolls.shellwave.terminal

import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lordofpolls.shellwave.MainActivity
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TerminalGesturesDragTest {
    private var dragged = 0f
    private var longPresses = 0
    private val extendedTo = mutableListOf<Float>()

    @Test
    fun dragScrollsWhenTheSystemSlopIsSmallerThanOurs() {
        gesture { send ->
            send(MotionEvent.ACTION_DOWN, 0f)
            for (step in 1..20) send(MotionEvent.ACTION_MOVE, step * 10f)
            send(MotionEvent.ACTION_UP, 200f)
        }
        // 200px of travel, less the 30px it takes to pass our own slop in 10px steps.
        assertEquals(170f, dragged, 0.5f)
        assertEquals(0, longPresses)
    }

    @Test
    fun dragAfterALongPressExtendsOncePastTheSlop() {
        gesture { send ->
            send(MotionEvent.ACTION_DOWN, 0f)
            Thread.sleep(800)
            for (y in listOf(10f, 20f, 30f, 60f, 5f)) send(MotionEvent.ACTION_MOVE, y)
            send(MotionEvent.ACTION_UP, 5f)
        }
        assertEquals(1, longPresses)
        assertEquals(listOf(30f, 60f, 5f), extendedTo)
        assertEquals(0f, dragged, 0f)
    }

    /** [block] gets a function sending one event at a y offset from the middle of the screen. */
    private fun gesture(block: (send: (action: Int, dy: Float) -> Unit) -> Unit) {
        val focusRequester = FocusRequester()
        val laidOut = CountDownLatch(1)
        var middle = 0f
        var top = 0f
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    val base = LocalViewConfiguration.current
                    val smallSlop = object : ViewConfiguration by base {
                        override val touchSlop = 8f
                    }
                    CompositionLocalProvider(LocalViewConfiguration provides smallSlop) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .onGloballyPositioned {
                                    top = it.positionInWindow().y
                                    laidOut.countDown()
                                }
                                .terminalGestures(
                                    onDrag = { dragged += it },
                                    onPinch = {},
                                    onTap = {},
                                    onLongPress = { longPresses++ },
                                    onLongPressDrag = { extendedTo += it.y + top - middle },
                                ),
                        ) {
                            TerminalInputCapture(
                                focusRequester = focusRequester,
                                resetKey = null,
                                onText = {},
                                onBackspace = {},
                                accessibilityLabel = "",
                                screenText = "",
                                modifier = Modifier.matchParentSize(),
                            )
                        }
                    }
                }
            }
            assertTrue(laidOut.await(10, TimeUnit.SECONDS))
            val downTime = SystemClock.uptimeMillis()
            block { action, dy ->
                scenario.onActivity { activity ->
                    val view = activity.window.decorView
                    middle = (view.height / 2).toFloat()
                    val event = MotionEvent.obtain(
                        downTime, SystemClock.uptimeMillis(), action,
                        view.width / 2f, middle + dy, 0,
                    )
                    view.dispatchTouchEvent(event)
                    event.recycle()
                }
            }
        }
    }
}
