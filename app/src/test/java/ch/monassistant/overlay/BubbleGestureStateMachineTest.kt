package ch.monassistant.overlay

import ch.monassistant.overlay.BubbleGestureStateMachine.GestureOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleGestureStateMachineTest {

    @Test
    fun `tap released before 750ms without drag triggers TAP_TRIGGERED`() {
        val sm = BubbleGestureStateMachine(touchSlopPx = 24f, holdThresholdMs = 750L)

        sm.onDown(100f, 200f, nowMs = 1_000L)
        assertTrue(sm.isPressed)
        assertFalse(sm.isDragging)

        // Small jitter well within touchSlop does not count as drag
        val move = sm.onMove(110f, 208f, nowMs = 1_120L)
        assertFalse(move.isDragging)
        assertFalse(move.holdCanceled)
        assertEquals(0f, move.deltaX, 0.001f)
        assertEquals(0f, move.deltaY, 0.001f)

        assertEquals(GestureOutcome.NONE, sm.onTick(1_400L))
        assertTrue(sm.holdProgress(1_400L) > 0.5f)

        val outcome = sm.onUp(nowMs = 1_450L)
        assertEquals(GestureOutcome.TAP_TRIGGERED, outcome)
        assertFalse(sm.isPressed)
        assertEquals(0f, sm.holdProgress(1_500L), 0.001f)
    }

    @Test
    fun `hold reaching 750ms without drag triggers HOLD_TRIGGERED once`() {
        val sm = BubbleGestureStateMachine(touchSlopPx = 24f, holdThresholdMs = 750L)

        sm.onDown(300f, 500f, nowMs = 2_000L)

        // Just before threshold
        assertEquals(GestureOutcome.NONE, sm.onTick(2_749L))
        assertFalse(sm.holdTriggered)
        assertTrue(sm.holdProgress(2_749L) < 1f)

        // Exactly at 750ms
        assertEquals(GestureOutcome.HOLD_TRIGGERED, sm.onTick(2_750L))
        assertTrue(sm.holdTriggered)
        assertEquals(1f, sm.holdProgress(2_750L), 0.001f)

        // Subsequent ticks and UP must NOT re-trigger hold or tap
        assertEquals(GestureOutcome.NONE, sm.onTick(2_900L))
        assertEquals(GestureOutcome.HOLD_ALREADY_TRIGGERED, sm.onUp(2_950L))
        assertFalse(sm.isPressed)
    }

    @Test
    fun `up at or after 750ms triggers HOLD_TRIGGERED even if tick missed`() {
        val sm = BubbleGestureStateMachine(touchSlopPx = 24f, holdThresholdMs = 750L)

        sm.onDown(300f, 500f, nowMs = 1_000L)
        val outcome = sm.onUp(nowMs = 1_750L)

        assertEquals(GestureOutcome.HOLD_TRIGGERED, outcome)
        assertFalse(sm.isPressed)
    }

    @Test
    fun `drag beyond touchSlop cancels hold and never triggers tap or hold`() {
        val sm = BubbleGestureStateMachine(touchSlopPx = 24f, holdThresholdMs = 750L)

        sm.onDown(100f, 200f, nowMs = 5_000L)
        assertEquals(GestureOutcome.NONE, sm.onTick(5_400L))
        assertTrue(sm.holdProgress(5_400L) > 0f)

        // Move past touchSlop (30px > 24px)
        val firstDrag = sm.onMove(130f, 200f, nowMs = 5_450L)
        assertTrue(firstDrag.isDragging)
        assertTrue(firstDrag.holdCanceled)
        assertEquals(30f, firstDrag.deltaX, 0.001f)
        assertEquals(0f, firstDrag.deltaY, 0.001f)
        assertTrue(sm.isDragging)
        assertEquals(0f, sm.holdProgress(5_500L), 0.001f)

        // Holding past 750ms while dragging must NOT trigger hold
        assertEquals(GestureOutcome.NONE, sm.onTick(6_000L))
        assertFalse(sm.holdTriggered)

        // Subsequent drag delta is incremental
        val nextDrag = sm.onMove(145f, 215f, nowMs = 6_050L)
        assertTrue(nextDrag.isDragging)
        assertFalse(nextDrag.holdCanceled)
        assertEquals(15f, nextDrag.deltaX, 0.001f)
        assertEquals(15f, nextDrag.deltaY, 0.001f)

        val upOutcome = sm.onUp(nowMs = 6_100L)
        assertEquals(GestureOutcome.DRAG_ENDED, upOutcome)
        assertFalse(sm.isPressed)
        assertFalse(sm.isDragging)
    }

    @Test
    fun `cancel during hold resets state and prevents subsequent triggers`() {
        val sm = BubbleGestureStateMachine(touchSlopPx = 24f, holdThresholdMs = 750L)

        sm.onDown(200f, 400f, nowMs = 10_000L)
        assertEquals(GestureOutcome.NONE, sm.onTick(10_500L))
        assertTrue(sm.holdProgress(10_500L) > 0.6f)

        val cancelOutcome = sm.onCancel()
        assertEquals(GestureOutcome.CANCELED, cancelOutcome)
        assertFalse(sm.isPressed)
        assertFalse(sm.isDragging)
        assertFalse(sm.holdTriggered)
        assertEquals(0f, sm.holdProgress(10_600L), 0.001f)

        // Late tick or up after cancel does nothing
        assertEquals(GestureOutcome.NONE, sm.onTick(11_000L))
        assertEquals(GestureOutcome.NONE, sm.onUp(11_050L))
    }
}
