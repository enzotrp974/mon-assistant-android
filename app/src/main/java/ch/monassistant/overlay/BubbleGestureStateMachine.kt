package ch.monassistant.overlay

import kotlin.math.hypot

/**
 * Pure-Kotlin gesture state machine for the floating bubble.
 *
 * Distinguishes:
 * - DRAG (finger moved > [touchSlopPx]) -> moves bubble and cancels any pending hold
 * - TAP (released before [holdThresholdMs] without drag) -> triggers inline Express mode
 * - HOLD (held >= [holdThresholdMs] without drag) -> triggers haptic + launches full-screen context mode
 */
class BubbleGestureStateMachine(
    private val touchSlopPx: Float = DEFAULT_TOUCH_SLOP_PX,
    private val holdThresholdMs: Long = DEFAULT_HOLD_THRESHOLD_MS
) {
    enum class GestureOutcome {
        NONE,
        TAP_TRIGGERED,
        HOLD_TRIGGERED,
        HOLD_ALREADY_TRIGGERED,
        DRAG_ENDED,
        CANCELED
    }

    data class MoveResult(
        val isDragging: Boolean,
        val deltaX: Float,
        val deltaY: Float,
        val holdCanceled: Boolean
    )

    var isPressed: Boolean = false
        private set
    var isDragging: Boolean = false
        private set
    var holdTriggered: Boolean = false
        private set

    private var downX: Float = 0f
    private var downY: Float = 0f
    private var lastX: Float = 0f
    private var lastY: Float = 0f
    private var downTimeMs: Long = 0L

    fun onDown(rawX: Float, rawY: Float, nowMs: Long) {
        isPressed = true
        isDragging = false
        holdTriggered = false
        downX = rawX
        downY = rawY
        lastX = rawX
        lastY = rawY
        downTimeMs = nowMs
    }

    fun onMove(rawX: Float, rawY: Float, nowMs: Long): MoveResult {
        if (!isPressed || holdTriggered) {
            return MoveResult(
                isDragging = false,
                deltaX = 0f,
                deltaY = 0f,
                holdCanceled = false
            )
        }

        val totalDx = rawX - downX
        val totalDy = rawY - downY
        val distance = hypot(totalDx, totalDy)

        var holdCanceled = false
        if (!isDragging) {
            if (distance <= touchSlopPx) {
                return MoveResult(
                    isDragging = false,
                    deltaX = 0f,
                    deltaY = 0f,
                    holdCanceled = false
                )
            }
            isDragging = true
            holdCanceled = true
        }

        val stepDx = rawX - lastX
        val stepDy = rawY - lastY
        lastX = rawX
        lastY = rawY

        return MoveResult(
            isDragging = true,
            deltaX = stepDx,
            deltaY = stepDy,
            holdCanceled = holdCanceled
        )
    }

    fun onTick(nowMs: Long): GestureOutcome {
        if (!isPressed || isDragging || holdTriggered) {
            return GestureOutcome.NONE
        }
        val elapsed = (nowMs - downTimeMs).coerceAtLeast(0L)
        if (elapsed >= holdThresholdMs) {
            holdTriggered = true
            return GestureOutcome.HOLD_TRIGGERED
        }
        return GestureOutcome.NONE
    }

    fun holdProgress(nowMs: Long): Float {
        if (!isPressed || isDragging) return 0f
        if (holdTriggered) return 1f
        val elapsed = (nowMs - downTimeMs).coerceAtLeast(0L)
        return (elapsed.toFloat() / holdThresholdMs.toFloat()).coerceIn(0f, 1f)
    }

    fun onUp(nowMs: Long): GestureOutcome {
        if (!isPressed) return GestureOutcome.NONE

        val wasDragging = isDragging
        val wasHoldTriggered = holdTriggered
        val elapsed = (nowMs - downTimeMs).coerceAtLeast(0L)

        isPressed = false
        isDragging = false
        holdTriggered = false

        return when {
            wasHoldTriggered -> GestureOutcome.HOLD_ALREADY_TRIGGERED
            wasDragging -> GestureOutcome.DRAG_ENDED
            elapsed >= holdThresholdMs -> GestureOutcome.HOLD_TRIGGERED
            else -> GestureOutcome.TAP_TRIGGERED
        }
    }

    fun onCancel(): GestureOutcome {
        if (!isPressed) return GestureOutcome.NONE
        isPressed = false
        isDragging = false
        holdTriggered = false
        return GestureOutcome.CANCELED
    }

    companion object {
        const val DEFAULT_TOUCH_SLOP_PX = 24f
        const val DEFAULT_HOLD_THRESHOLD_MS = 750L
    }
}
