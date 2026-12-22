package ch.monassistant.overlay

import android.Manifest
import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import ch.monassistant.MainActivity
import ch.monassistant.R
import ch.monassistant.core.model.DraftLanguage
import ch.monassistant.core.model.DraftMessage
import ch.monassistant.core.model.OverlayMode
import ch.monassistant.core.model.UserProfile
import ch.monassistant.core.runtime.LaunchIntents
import ch.monassistant.core.runtime.MonAssistantRuntime
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground overlay service displaying the floating mic bubble ONLY when the keyboard is open
 * on a non-sensitive screen outside our own app.
 */
class FloatingOverlayService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var windowManager: WindowManager
    private var mode: OverlayMode = OverlayMode.HIDDEN
    private var latestCanShowBubble: Boolean = false

    private var bubbleView: FloatingBubbleView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var isBubbleAttached: Boolean = false
    private var dragFloatX: Float = 0f
    private var dragFloatY: Float = 0f
    private var snapAnimator: ValueAnimator? = null

    private var savedIsRightEdge: Boolean = true
    private var savedY: Int? = null

    private var expressBarView: View? = null
    private var expressBarParams: WindowManager.LayoutParams? = null
    private var isExpressBarAttached: Boolean = false

    private var expressRecorder: ExpressAudioRecorder? = null
    private var expressJob: Job? = null
    private var undoTimeoutJob: Job? = null
    private var isReadingPastedText: Boolean = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WindowManager::class.java)
        createSilentNotificationChannel()
        ensureForeground(withMicrophone = false)
        observeRuntimeState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureForeground(withMicrophone = false)
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        cancelExpressSession(restoreForegroundType = false)
        snapAnimator?.cancel()
        snapAnimator = null
        removeBubbleView()
        removeExpressBarView()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun observeRuntimeState() {
        serviceScope.launch {
            combine(
                MonAssistantRuntime.overlayKeyboardVisible,
                MonAssistantRuntime.overlaySensitiveScreen,
                MonAssistantRuntime.overlayOwnAppForeground
            ) { keyboardVisible, sensitiveScreen, ownAppForeground ->
                Triple(keyboardVisible, sensitiveScreen, ownAppForeground)
            }.collect { (keyboardVisible, sensitiveScreen, ownAppForeground) ->
                val hasOverlayPermission = Settings.canDrawOverlays(this@FloatingOverlayService)
                val securityBlocked = sensitiveScreen || ownAppForeground || !hasOverlayPermission
                latestCanShowBubble = keyboardVisible && !securityBlocked

                if (securityBlocked) {
                    cancelExpressSession()
                    hideAllOverlays()
                } else {
                    when (mode) {
                        OverlayMode.HIDDEN,
                        OverlayMode.BUBBLE,
                        OverlayMode.HOLDING -> {
                            if (latestCanShowBubble) {
                                showBubble()
                            } else {
                                hideBubble()
                            }
                        }

                        OverlayMode.EXPRESS_LISTENING,
                        OverlayMode.EXPRESS_PROCESSING,
                        OverlayMode.EXPRESS_UNDO -> {
                            // Keep active Express flow or the listen/undo chip visible until it finishes or is canceled.
                        }
                    }
                }
            }
        }

        // Dynamically reposition bubble or Express bar whenever Samsung keyboard resizes/animates.
        serviceScope.launch {
            MonAssistantRuntime.overlayImeTopPx.collect { imeTop ->
                if (imeTop <= 0) return@collect
                repositionForImeHeight()
            }
        }
    }

    private fun repositionForImeHeight() {
        val metrics = screenBounds()
        if (isBubbleAttached) {
            val bubble = bubbleView ?: return
            val params = bubbleParams ?: return
            val bubbleSize = bubbleSizePx()
            val minY = topSafeY(metrics)
            val maxY = maxAboveKeyboardBubbleY(metrics, bubbleSize)
            val clampedY = params.y.coerceIn(minY, maxY)
            if (clampedY != params.y || savedY == null) {
                params.y = if (savedY == null) maxY else clampedY
                dragFloatY = params.y.toFloat()
                runCatching { windowManager.updateViewLayout(bubble, params) }
            }
        }
        if (isExpressBarAttached) {
            val bar = expressBarView ?: return
            val params = expressBarParams ?: return
            val newY = maxAboveKeyboardBubbleY(metrics, dpToPx(76))
            if (params.y != newY) {
                params.y = newY
                runCatching { windowManager.updateViewLayout(bar, params) }
            }
        }
    }

    private fun showBubble() {
        if (!Settings.canDrawOverlays(this)) return
        removeExpressBarView()

        val bubble = bubbleView ?: createBubbleView().also { bubbleView = it }
        val params = bubbleParams ?: createBubbleLayoutParams().also { bubbleParams = it }

        val metrics = screenBounds()
        val bubbleSize = bubbleSizePx()
        val edgeMargin = dpToPx(EDGE_MARGIN_DP)
        val minX = edgeMargin
        val maxX = (metrics.width - bubbleSize - edgeMargin).coerceAtLeast(minX)
        val minY = topSafeY(metrics)
        val maxY = maxAboveKeyboardBubbleY(metrics, bubbleSize)

        params.x = if (savedIsRightEdge) maxX else minX
        params.y = (savedY ?: maxY).coerceIn(minY, maxY)
        dragFloatX = params.x.toFloat()
        dragFloatY = params.y.toFloat()

        if (!isBubbleAttached) {
            try {
                windowManager.addView(bubble, params)
                isBubbleAttached = true
            } catch (_: Throwable) {
                isBubbleAttached = false
            }
        } else {
            try {
                windowManager.updateViewLayout(bubble, params)
            } catch (_: Throwable) {
            }
        }
        mode = OverlayMode.BUBBLE
    }

    private fun hideBubble() {
        snapAnimator?.cancel()
        bubbleView?.cancelActiveGesture()
        removeBubbleView()
        if (mode == OverlayMode.BUBBLE || mode == OverlayMode.HOLDING) {
            mode = OverlayMode.HIDDEN
        }
    }

    private fun hideAllOverlays() {
        snapAnimator?.cancel()
        bubbleView?.cancelActiveGesture()
        removeBubbleView()
        removeExpressBarView()
        mode = OverlayMode.HIDDEN
    }

    private fun createBubbleView(): FloatingBubbleView {
        return FloatingBubbleView(this).apply {
            onTap = {
                startExpressFlow()
            }
            onHoldTriggered = {
                triggerHoldFeedbackAndLaunchMain()
            }
            onDragDelta = { dx, dy ->
                handleBubbleDrag(dx, dy)
            }
            onDragEnded = {
                snapBubbleToNearestEdge()
            }
        }
    }

    private fun createBubbleLayoutParams(): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
    }

    private fun handleBubbleDrag(dx: Float, dy: Float) {
        val bubble = bubbleView ?: return
        val params = bubbleParams ?: return
        if (!isBubbleAttached) return

        snapAnimator?.cancel()
        val metrics = screenBounds()
        val bubbleSize = bubbleSizePx()
        val edgeMargin = dpToPx(EDGE_MARGIN_DP)
        val minX = edgeMargin.toFloat()
        val maxX = (metrics.width - bubbleSize - edgeMargin).coerceAtLeast(edgeMargin).toFloat()
        val minY = topSafeY(metrics).toFloat()
        val maxY = maxAboveKeyboardBubbleY(metrics, bubbleSize).toFloat()

        dragFloatX = (dragFloatX + dx).coerceIn(minX, maxX)
        dragFloatY = (dragFloatY + dy).coerceIn(minY, maxY)

        params.x = dragFloatX.toInt()
        params.y = dragFloatY.toInt()
        savedY = params.y

        try {
            windowManager.updateViewLayout(bubble, params)
        } catch (_: Throwable) {
        }
    }

    private fun snapBubbleToNearestEdge() {
        val bubble = bubbleView ?: return
        val params = bubbleParams ?: return
        if (!isBubbleAttached) return

        val metrics = screenBounds()
        val bubbleSize = bubbleSizePx()
        val edgeMargin = dpToPx(EDGE_MARGIN_DP)
        val leftX = edgeMargin
        val rightX = (metrics.width - bubbleSize - edgeMargin).coerceAtLeast(leftX)
        val centerX = params.x + bubbleSize / 2
        val targetIsRight = centerX >= metrics.width / 2
        val targetX = if (targetIsRight) rightX else leftX

        savedIsRightEdge = targetIsRight
        savedY = params.y

        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofInt(params.x, targetX).apply {
            duration = EDGE_SNAP_DURATION_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                if (!isBubbleAttached) return@addUpdateListener
                val nextX = anim.animatedValue as Int
                params.x = nextX
                dragFloatX = nextX.toFloat()
                try {
                    windowManager.updateViewLayout(bubble, params)
                } catch (_: Throwable) {
                }
            }
            start()
        }
    }

    private fun triggerHoldFeedbackAndLaunchMain() {
        mode = OverlayMode.HOLDING
        vibrateHoldFeedback()

        val screenProvider = MonAssistantRuntime.screenProvider()
        screenProvider.refreshCurrentSnapshot()
        val pinnedTarget = screenProvider.pinCurrentTarget(preferFocusedFieldOnly = false)
        val launchToken = MonAssistantRuntime.issueInternalLaunchToken(pinnedTarget)

        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(LaunchIntents.EXTRA_LAUNCH_MODE, LaunchIntents.MODE_LIVE_CONTEXT)
            putExtra(LaunchIntents.EXTRA_AUTO_START, true)
            putExtra(LaunchIntents.EXTRA_INTERNAL_LAUNCH_TOKEN, launchToken)
        }
        try {
            startActivity(intent)
        } catch (_: Throwable) {
        }
    }

    private fun vibrateHoldFeedback() {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Vibrator::class.java)
            } ?: return

            if (!vibrator.hasVibrator()) return

            val effect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
            } else {
                VibrationEffect.createOneShot(45L, VibrationEffect.DEFAULT_AMPLITUDE)
            }
            vibrator.vibrate(effect)
        } catch (_: Throwable) {
        }
    }

    private fun startExpressFlow() {
        if (!Settings.canDrawOverlays(this)) return

        cancelExpressSession()
        removeBubbleView()
        showExpressBar()

        mode = OverlayMode.EXPRESS_LISTENING
        renderExpressListeningState()

        // Overlay bar is now visible on screen -> valid Android 14+ foreground exemption to promote microphone FGS.
        ensureForeground(withMicrophone = hasRecordAudioPermission())

        val screenProvider = MonAssistantRuntime.screenProvider()
        val initialSnapshot = screenProvider.refreshCurrentSnapshot()
        val pinnedTarget = screenProvider.pinCurrentTarget(preferFocusedFieldOnly = true)

        val recorder = ExpressAudioRecorder(this)
        expressRecorder = recorder

        expressJob = serviceScope.launch {
            try {
                val capture = recorder.record { audioLevel ->
                    expressBarView?.post {
                        updateExpressPulse(audioLevel)
                    }
                }

                ensureForeground(withMicrophone = false)
                if (!isActive) return@launch

                when (capture) {
                    is ExpressAudioRecorder.CaptureResult.Canceled -> {
                        finishExpressToBubbleOrHidden()
                    }

                    is ExpressAudioRecorder.CaptureResult.PermissionMissing -> {
                        showTransientExpressMessage("Micro non autorisé", 1_800L)
                    }

                    is ExpressAudioRecorder.CaptureResult.Error -> {
                        showTransientExpressMessage("Micro indisponible", 1_800L)
                    }

                    is ExpressAudioRecorder.CaptureResult.Success -> {
                        if (!capture.hadSpeech || capture.pcm16kBytes.isEmpty()) {
                            showTransientExpressMessage("Je n'ai rien entendu", 1_600L)
                            return@launch
                        }
                        processCapturedAudio(capture.pcm16kBytes, initialSnapshot, pinnedTarget)
                    }
                }
            } catch (_: CancellationException) {
                ensureForeground(withMicrophone = false)
            }
        }
    }

    private suspend fun processCapturedAudio(
        pcm16kBytes: ByteArray,
        snapshot: ch.monassistant.core.model.ScreenContextSnapshot,
        pinnedTarget: ch.monassistant.core.model.PinnedInsertionTarget?
    ) {
        mode = OverlayMode.EXPRESS_PROCESSING
        renderExpressProcessingState()

        val client = MonAssistantRuntime.expressClient
        if (client == null) {
            showTransientExpressMessage("Je ne suis pas encore prêt", 1_800L)
            return
        }

        val screenProvider = MonAssistantRuntime.screenProvider()
        val profile = MonAssistantRuntime.memoryRepository?.getProfile() ?: UserProfile()
        val memories = MonAssistantRuntime.memoryRepository?.getMemories() ?: emptyList()

        val result = client.transformAudio(
            pcm16kBytes = pcm16kBytes,
            context = snapshot,
            profile = profile,
            memories = memories
        )

        if (result.isFailure) {
            showTransientExpressMessage(classifyExpressError(result.exceptionOrNull()), 2_200L)
            return
        }
        val cleanText = result.getOrNull()?.trim().orEmpty()
        if (cleanText.isBlank()) {
            showTransientExpressMessage("Je n'ai rien compris", 1_600L)
            return
        }

        // Insert corrected text into the exact pinned target field without ever clicking Send.
        val insertionResult = screenProvider.requestInsertText(
            subject = null,
            body = cleanText,
            pinnedTarget = pinnedTarget,
            preferFocusedFieldOnly = true
        )
        when (insertionResult) {
            ch.monassistant.core.model.InsertionResult.INSERTED_DIRECTLY,
            ch.monassistant.core.model.InsertionResult.INSERTED_VIA_PASTE -> {
                MonAssistantRuntime.autoLearner?.learnInBackground(
                    validatedDraft = DraftMessage(
                        id = "express-${UUID.randomUUID()}",
                        body = cleanText,
                        language = DraftLanguage.guess(cleanText),
                        targetPackage = snapshot.packageName
                    ),
                    context = snapshot,
                    profile = profile
                )
                showPastedChip(cleanText)
            }
            ch.monassistant.core.model.InsertionResult.COPIED_ONLY ->
                showTransientExpressMessage("Copié. Reste appuyé, puis Coller", 2_200L)
            ch.monassistant.core.model.InsertionResult.FAILED ->
                showTransientExpressMessage("Je n'ai pas pu le coller", 2_000L)
        }
    }

    private fun classifyExpressError(error: Throwable?): String {
        val msg = error?.message?.lowercase().orEmpty()
        return when {
            msg.contains("clé") || msg.contains("401") || msg.contains("403") || msg.contains("api key") ->
                "Ma clé ne marche plus"
            msg.contains("429") || msg.contains("quota") ->
                "Attends une minute, puis réessaie"
            else -> "Pas d'internet, réessaie"
        }
    }

    /** Texte collé sans relecture : il peut l'écouter d'un geste, ou l'annuler. */
    private fun showPastedChip(pastedText: String) {
        mode = OverlayMode.EXPRESS_UNDO
        val root = expressBarView ?: return
        root.findViewById<View>(R.id.express_active_container).visibility = View.GONE
        root.findViewById<View>(R.id.express_undo_container).visibility = View.VISIBLE
        root.findViewById<TextView>(R.id.express_listen_text).text = LISTEN_LABEL

        root.findViewById<View>(R.id.express_btn_listen).setOnClickListener { togglePastedReading(pastedText) }
        root.findViewById<View>(R.id.express_undo_text).setOnClickListener {
            undoTimeoutJob?.cancel()
            undoTimeoutJob = null
            stopPastedReading()
            serviceScope.launch {
                val undone = MonAssistantRuntime.screenProvider().requestUndoLastInsert()
                if (undone) {
                    finishExpressToBubbleOrHidden()
                } else {
                    showTransientExpressMessage("Je n'ai pas pu annuler", 1_600L)
                }
            }
        }
        liftAbovePastedText(root)
        closePastedChipAfter(PASTED_CHIP_DURATION_MS)
    }

    /** Le champ grandit avec le texte collé : la pastille remonte pour ne pas cacher ses premiers mots. */
    private fun liftAbovePastedText(root: View) {
        val params = expressBarParams ?: return
        params.y = (params.y - dpToPx(PASTED_CHIP_LIFT_DP)).coerceAtLeast(0)
        runCatching { windowManager.updateViewLayout(root, params) }
    }

    private fun togglePastedReading(text: String) {
        val reader = MonAssistantRuntime.karaokeReader ?: return
        val label = expressBarView?.findViewById<TextView>(R.id.express_listen_text) ?: return
        if (isReadingPastedText) {
            stopPastedReading()
            label.text = LISTEN_LABEL
            closePastedChipAfter(PASTED_CHIP_DURATION_MS)
            return
        }
        isReadingPastedText = true
        label.text = "Arrêter"
        undoTimeoutJob?.cancel()
        undoTimeoutJob = serviceScope.launch {
            val rate = MonAssistantRuntime.memoryRepository?.getProfile()?.preferredSpeechRate
                ?: UserProfile().preferredSpeechRate
            reader.speak(text, DraftLanguage.guess(text), rate)
            // Le bouton Annuler reste là pendant toute l'écoute, puis encore un moment.
            reader.stateFlow.first { !it.isSpeaking }
            isReadingPastedText = false
            label.text = LISTEN_LABEL
            delay(PASTED_CHIP_DURATION_MS)
            finishExpressToBubbleOrHidden()
        }
    }

    private fun stopPastedReading() {
        if (!isReadingPastedText) return
        isReadingPastedText = false
        MonAssistantRuntime.karaokeReader?.stop()
    }

    private fun closePastedChipAfter(durationMs: Long) {
        undoTimeoutJob?.cancel()
        undoTimeoutJob = serviceScope.launch {
            delay(durationMs)
            finishExpressToBubbleOrHidden()
        }
    }

    private suspend fun showTransientExpressMessage(message: String, durationMs: Long) {
        val root = expressBarView
        if (root != null) {
            root.findViewById<View>(R.id.express_active_container).visibility = View.VISIBLE
            root.findViewById<View>(R.id.express_undo_container).visibility = View.GONE
            root.findViewById<View>(R.id.express_pulse_container).visibility = View.GONE
            root.findViewById<ProgressBar>(R.id.express_progress).visibility = View.GONE
            root.findViewById<View>(R.id.express_btn_expand).visibility = View.GONE
            root.findViewById<View>(R.id.express_btn_stop).visibility = View.GONE
            root.findViewById<TextView>(R.id.express_status_text).text = message
        }
        delay(durationMs)
        finishExpressToBubbleOrHidden()
    }

    private fun finishExpressToBubbleOrHidden() {
        cancelExpressSession()
        removeExpressBarView()
        if (latestCanShowBubble && Settings.canDrawOverlays(this)) {
            showBubble()
        } else {
            mode = OverlayMode.HIDDEN
        }
    }

    private fun cancelExpressSession(restoreForegroundType: Boolean = true) {
        undoTimeoutJob?.cancel()
        undoTimeoutJob = null
        stopPastedReading()
        expressRecorder?.cancel()
        expressRecorder = null
        expressJob?.cancel()
        expressJob = null
        if (restoreForegroundType) {
            ensureForeground(withMicrophone = false)
        }
    }

    private fun showExpressBar() {
        val root = expressBarView ?: LayoutInflater.from(this)
            .inflate(R.layout.overlay_express_bar, null)
            .also { inflated ->
                inflated.findViewById<ImageButton>(R.id.express_btn_cancel).setOnClickListener {
                    finishExpressToBubbleOrHidden()
                }
                inflated.findViewById<View>(R.id.express_btn_expand).setOnClickListener {
                    cancelExpressSession()
                    removeExpressBarView()
                    triggerHoldFeedbackAndLaunchMain()
                }
                inflated.findViewById<View>(R.id.express_btn_stop).setOnClickListener {
                    expressRecorder?.stopAndFinish()
                }
                expressBarView = inflated
            }

        val metrics = screenBounds()
        val barEstimatedHeight = dpToPx(76)
        val params = expressBarParams ?: WindowManager.LayoutParams(
            metrics.width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        }.also { expressBarParams = it }

        params.width = metrics.width
        params.y = maxAboveKeyboardBubbleY(metrics, barEstimatedHeight)

        if (!isExpressBarAttached) {
            try {
                windowManager.addView(root, params)
                isExpressBarAttached = true
            } catch (_: Throwable) {
                isExpressBarAttached = false
            }
        } else {
            try {
                windowManager.updateViewLayout(root, params)
            } catch (_: Throwable) {
            }
        }
    }

    private fun renderExpressListeningState() {
        val root = expressBarView ?: return
        root.findViewById<View>(R.id.express_active_container).visibility = View.VISIBLE
        root.findViewById<View>(R.id.express_undo_container).visibility = View.GONE
        root.findViewById<View>(R.id.express_pulse_container).visibility = View.VISIBLE
        root.findViewById<ProgressBar>(R.id.express_progress).visibility = View.GONE
        root.findViewById<View>(R.id.express_btn_expand).visibility = View.VISIBLE
        root.findViewById<View>(R.id.express_btn_stop).visibility = View.VISIBLE
        root.findViewById<TextView>(R.id.express_status_text).text = "Je t'écoute..."
    }

    private fun renderExpressProcessingState() {
        val root = expressBarView ?: return
        root.findViewById<View>(R.id.express_active_container).visibility = View.VISIBLE
        root.findViewById<View>(R.id.express_undo_container).visibility = View.GONE
        root.findViewById<View>(R.id.express_pulse_container).visibility = View.GONE
        root.findViewById<ProgressBar>(R.id.express_progress).visibility = View.VISIBLE
        root.findViewById<View>(R.id.express_btn_expand).visibility = View.GONE
        root.findViewById<View>(R.id.express_btn_stop).visibility = View.GONE
        root.findViewById<TextView>(R.id.express_status_text).text = "J'écris ton message..."
    }

    private fun updateExpressPulse(audioLevel: Float) {
        val root = expressBarView ?: return
        if (!isExpressBarAttached || mode != OverlayMode.EXPRESS_LISTENING) return
        val halo = root.findViewById<View>(R.id.express_pulse_halo)
        val dot = root.findViewById<View>(R.id.express_pulse_dot)
        val clamped = audioLevel.coerceIn(0f, 1f)
        val haloScale = 0.85f + clamped * 0.75f
        val dotScale = 0.95f + clamped * 0.25f
        halo.scaleX = haloScale
        halo.scaleY = haloScale
        halo.alpha = 0.18f + clamped * 0.38f
        dot.scaleX = dotScale
        dot.scaleY = dotScale
    }

    private fun removeBubbleView() {
        val view = bubbleView ?: return
        if (isBubbleAttached) {
            try {
                windowManager.removeViewImmediate(view)
            } catch (_: Throwable) {
            }
            isBubbleAttached = false
        }
    }

    private fun removeExpressBarView() {
        val view = expressBarView ?: return
        if (isExpressBarAttached) {
            try {
                windowManager.removeViewImmediate(view)
            } catch (_: Throwable) {
            }
            isExpressBarAttached = false
        }
    }

    private fun createSilentNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            getString(R.string.overlay_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        manager.createNotificationChannel(channel)
    }

    private fun ensureForeground(withMicrophone: Boolean) {
        val notification = buildOverlayNotification()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (withMicrophone && hasRecordAudioPermission()) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
        } else {
            0
        }

        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
        } catch (_: Throwable) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && withMicrophone) {
                runCatching {
                    ServiceCompat.startForeground(
                        this,
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    )
                }
            }
        }
    }

    private fun buildOverlayNotification(): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.overlay_notification_title))
            .setContentText(getString(R.string.overlay_notification_text))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setSilent(true)
            .setOngoing(true)
            .setShowWhen(false)
            .setContentIntent(pendingIntent)
            .build()
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private data class ScreenBounds(
        val width: Int,
        val height: Int,
        val topInset: Int
    )

    private fun screenBounds(): ScreenBounds {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.currentWindowMetrics
            val bounds = metrics.bounds
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                android.view.WindowInsets.Type.statusBars() or
                    android.view.WindowInsets.Type.displayCutout()
            )
            ScreenBounds(
                width = bounds.width(),
                height = bounds.height(),
                topInset = insets.top
            )
        } else {
            val dm = resources.displayMetrics
            ScreenBounds(
                width = dm.widthPixels,
                height = dm.heightPixels,
                topInset = dpToPx(28)
            )
        }
    }

    private fun topSafeY(bounds: ScreenBounds): Int = bounds.topInset + dpToPx(12)

    private fun maxAboveKeyboardBubbleY(bounds: ScreenBounds, viewHeightPx: Int): Int {
        val measuredImeTop = MonAssistantRuntime.overlayImeTopPx.value
        val keyboardTop = if (measuredImeTop in (bounds.height / 4)..(bounds.height - dpToPx(80))) {
            measuredImeTop
        } else {
            (bounds.height * KEYBOARD_TOP_RATIO).toInt()
        }
        val minY = topSafeY(bounds)
        // Leave clear breathing room above the chat compose/Send bar (WhatsApp, Messages, Gmail)
        // so the bubble and Express bar never obscure the Send button or typed draft.
        return (keyboardTop - viewHeightPx - dpToPx(COMPOSE_BAR_CLEARANCE_DP)).coerceAtLeast(minY)
    }

    private fun bubbleSizePx(): Int = dpToPx(68)

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

    companion object {
        private const val NOTIFICATION_CHANNEL_ID = "mon_assistant_overlay_channel"
        private const val NOTIFICATION_ID = 4101
        private const val EDGE_MARGIN_DP = 12
        private const val COMPOSE_BAR_CLEARANCE_DP = 78
        private const val EDGE_SNAP_DURATION_MS = 220L
        private const val PASTED_CHIP_DURATION_MS = 8_000L
        private const val PASTED_CHIP_LIFT_DP = 48
        private const val LISTEN_LABEL = "Écouter"
        private const val KEYBOARD_TOP_RATIO = 0.56f

        fun start(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            val intent = Intent(context, FloatingOverlayService::class.java)
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingOverlayService::class.java))
        }
    }
}
