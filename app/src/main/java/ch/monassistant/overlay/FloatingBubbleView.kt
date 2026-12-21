package ch.monassistant.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.content.ContextCompat
import ch.monassistant.R

/**
 * High-contrast, semi-transparent (~0.84 alpha) circular emerald/cream mic orb (58 dp)
 * with subtle border, soft elevation shadow, and a smooth 360-degree circular progress ring
 * animated over 750 ms while held down.
 */
@SuppressLint("ViewConstructor")
class FloatingBubbleView(
    context: Context
) : View(context) {

    var onTap: (() -> Unit)? = null
    var onHoldTriggered: (() -> Unit)? = null
    var onDragDelta: ((dx: Float, dy: Float) -> Unit)? = null
    var onDragEnded: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val orbDiameterPx = 58f * density
    private val viewSizePx = (68f * density).toInt()
    private val micSizePx = (26f * density).toInt()

    private val stateMachine = BubbleGestureStateMachine(
        touchSlopPx = ViewConfiguration.get(context).scaledTouchSlop.toFloat(),
        holdThresholdMs = BubbleGestureStateMachine.DEFAULT_HOLD_THRESHOLD_MS
    )

    private var holdProgress: Float = 0f

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        val center = viewSizePx / 2f
        val radius = center
        val edge = (orbDiameterPx / 2f - 2f * density) / radius
        shader = RadialGradient(
            center,
            center + SHADOW_OFFSET_DP * density,
            radius,
            intArrayOf(Color.argb(90, 11, 59, 48), Color.argb(90, 11, 59, 48), Color.TRANSPARENT),
            floatArrayOf(0f, edge, 1f),
            Shader.TileMode.CLAMP
        )
    }

    private val orbFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.emerald)
    }

    private val orbBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = ContextCompat.getColor(context, R.color.paper)
    }

    private val ringTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f * density
        // Piste foncée : l'anneau jaune reste visible même sur un clavier clair.
        color = ContextCompat.getColor(context, R.color.emerald_ink)
    }

    private val ringProgressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * density
        strokeCap = Paint.Cap.ROUND
        color = ContextCompat.getColor(context, R.color.marker)
    }

    private val ringBounds = RectF()
    private val micDrawable: Drawable? = ContextCompat.getDrawable(context, R.drawable.overlay_ic_mic)?.mutate()

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!stateMachine.isPressed || stateMachine.isDragging || stateMachine.holdTriggered) {
                return
            }
            val now = SystemClock.uptimeMillis()
            val outcome = stateMachine.onTick(now)
            holdProgress = stateMachine.holdProgress(now)
            invalidate()

            if (outcome == BubbleGestureStateMachine.GestureOutcome.HOLD_TRIGGERED) {
                onHoldTriggered?.invoke()
            } else {
                postOnAnimation(this)
            }
        }
    }

    init {
        alpha = REST_ALPHA
        contentDescription = "Mon Assistant"
        isClickable = true
        isFocusable = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(viewSizePx, viewSizePx)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val orbRadius = orbDiameterPx / 2f

        // Subtle soft shadow under orb
        canvas.drawCircle(cx, cy + SHADOW_OFFSET_DP * density, width / 2f, shadowPaint)

        // Emerald circle + warm cream border
        canvas.drawCircle(cx, cy, orbRadius, orbFillPaint)
        canvas.drawCircle(cx, cy, orbRadius - orbBorderPaint.strokeWidth / 2f, orbBorderPaint)

        // 360° circular progress ring over 750ms while held
        if (holdProgress > 0f) {
            val inset = orbRadius + 1.5f * density
            ringBounds.set(cx - inset, cy - inset, cx + inset, cy + inset)
            canvas.drawOval(ringBounds, ringTrackPaint)
            canvas.drawArc(ringBounds, -90f, 360f * holdProgress, false, ringProgressPaint)
        }

        // Crisp centered microphone icon
        micDrawable?.let { icon ->
            val half = micSizePx / 2
            icon.setBounds(
                (cx - half).toInt(),
                (cy - half).toInt(),
                (cx + half).toInt(),
                (cy + half).toInt()
            )
            icon.draw(canvas)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val now = SystemClock.uptimeMillis()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stateMachine.onDown(event.rawX, event.rawY, now)
                holdProgress = 0f
                animatePressedState(pressed = true)
                removeCallbacks(tickRunnable)
                postOnAnimation(tickRunnable)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val move = stateMachine.onMove(event.rawX, event.rawY, now)
                if (move.holdCanceled) {
                    removeCallbacks(tickRunnable)
                    holdProgress = 0f
                    invalidate()
                }
                if (move.isDragging && (move.deltaX != 0f || move.deltaY != 0f)) {
                    onDragDelta?.invoke(move.deltaX, move.deltaY)
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                removeCallbacks(tickRunnable)
                val outcome = stateMachine.onUp(now)
                holdProgress = 0f
                animatePressedState(pressed = false)
                invalidate()

                when (outcome) {
                    BubbleGestureStateMachine.GestureOutcome.TAP_TRIGGERED -> onTap?.invoke()
                    BubbleGestureStateMachine.GestureOutcome.HOLD_TRIGGERED -> onHoldTriggered?.invoke()
                    BubbleGestureStateMachine.GestureOutcome.DRAG_ENDED -> onDragEnded?.invoke()
                    BubbleGestureStateMachine.GestureOutcome.HOLD_ALREADY_TRIGGERED,
                    BubbleGestureStateMachine.GestureOutcome.CANCELED,
                    BubbleGestureStateMachine.GestureOutcome.NONE -> Unit
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                cancelActiveGesture()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    fun cancelActiveGesture() {
        removeCallbacks(tickRunnable)
        stateMachine.onCancel()
        holdProgress = 0f
        animatePressedState(pressed = false)
        invalidate()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tickRunnable)
        stateMachine.onCancel()
        holdProgress = 0f
        super.onDetachedFromWindow()
    }

    private fun animatePressedState(pressed: Boolean) {
        val targetScale = if (pressed) 1.06f else 1f
        val targetAlpha = if (pressed) ACTIVE_ALPHA else REST_ALPHA
        animate()
            .scaleX(targetScale)
            .scaleY(targetScale)
            .alpha(targetAlpha)
            .setDuration(110L)
            .start()
    }

    companion object {
        const val REST_ALPHA = 0.84f
        const val ACTIVE_ALPHA = 0.98f
        private const val SHADOW_OFFSET_DP = 1.5f
    }
}
