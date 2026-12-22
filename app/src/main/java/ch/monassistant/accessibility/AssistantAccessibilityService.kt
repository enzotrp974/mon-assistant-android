package ch.monassistant.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import ch.monassistant.core.contracts.ScreenContextProvider
import ch.monassistant.core.model.AppContextKind
import ch.monassistant.core.model.InsertionResult
import ch.monassistant.core.model.PinnedInsertionTarget
import ch.monassistant.core.model.ScreenContextSnapshot
import ch.monassistant.core.runtime.MonAssistantRuntime
import ch.monassistant.overlay.FloatingOverlayService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Battery-friendly, 100% event-driven AccessibilityService providing:
 * - Keyboard visibility & real IME top-edge detection via TYPE_INPUT_METHOD windows
 * - Sensitive screen masking (banking, auth, password fields)
 * - Pre-keyboard RAM context buffer (15s TTL)
 * - Pinned-target direct text & empty-Subject insertion + verified undo without ever clicking Send
 */
class AssistantAccessibilityService : AccessibilityService(), ScreenContextProvider {

    private data class UndoRecord(
        val packageName: String,
        val fieldViewId: String,
        val windowFingerprint: String,
        val insertedBodyText: String,
        val previousBodyText: String,
        val insertedSubjectText: String?,
        val previousSubjectText: String?,
        val hadSubjectInserted: Boolean,
        val preferFocusedFieldOnly: Boolean
    )

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val preKeyboardBuffer = PreKeyboardContextBuffer()

    private val _latestSnapshotFlow = MutableStateFlow(ScreenContextSnapshot())
    override val latestSnapshotFlow: StateFlow<ScreenContextSnapshot> = _latestSnapshotFlow.asStateFlow()

    private val _keyboardVisibleFlow = MutableStateFlow(false)
    override val keyboardVisibleFlow: StateFlow<Boolean> = _keyboardVisibleFlow.asStateFlow()

    private val _sensitiveScreenFlow = MutableStateFlow(false)
    override val sensitiveScreenFlow: StateFlow<Boolean> = _sensitiveScreenFlow.asStateFlow()

    @Volatile
    private var lastTargetPackage: String? = null

    @Volatile
    private var lastUndoRecord: UndoRecord? = null

    @Volatile
    private var lastExtractionElapsedMs: Long = -MIN_EXTRACTION_INTERVAL_MS

    @Volatile
    private var lastExtractedPackage: String = ""

    @Volatile
    private var lastExtractedKeyboardState: Boolean? = null

    @Volatile
    private var pendingTargetWindowWaiter: Pair<String, CompletableDeferred<Boolean>>? = null

    @Volatile
    private var overlayStartAttempted = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        MonAssistantRuntime.registerScreenProvider(this)
        ensureOverlayServiceRunning()
        processScreenUpdate(eventPackage = null, isStateTransition = true, forceExtract = true)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val type = event?.eventType ?: return
        val isStateTransition = type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            type == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
            type == AccessibilityEvent.TYPE_VIEW_FOCUSED
        val eventPkg = event.packageName?.toString()
        processScreenUpdate(eventPackage = eventPkg, isStateTransition = isStateTransition, forceExtract = false)
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        clearAllState()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clearAllState()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun currentSnapshot(): ScreenContextSnapshot = _latestSnapshotFlow.value

    override fun refreshCurrentSnapshot(): ScreenContextSnapshot {
        processScreenUpdate(eventPackage = null, isStateTransition = true, forceExtract = true)
        return _latestSnapshotFlow.value
    }

    override fun pinCurrentTarget(preferFocusedFieldOnly: Boolean): PinnedInsertionTarget? {
        val snapshot = refreshCurrentSnapshot()
        if (snapshot.isSensitive || !snapshot.hasTargetField) return null

        val targetPkg = snapshot.packageName
        val root = findWindowRootForPackage(targetPkg) ?: rootInActiveWindow ?: return null
        if (root.packageName?.toString() != targetPkg) return null

        val editableNodes = collectEditableNodes(root).filter { !it.isPassword }
        val subjectNode = editableNodes.firstOrNull { isSubjectAccessibilityNode(it) }
        val targetNode = if (preferFocusedFieldOnly) {
            editableNodes.firstOrNull { it.isFocused }
                ?: findTargetBodyNode(editableNodes, subjectNode)
        } else {
            findTargetBodyNode(editableNodes, subjectNode)
        }

        val fieldViewId = targetNode?.viewIdResourceName.orEmpty()
        val fieldHintOrDesc = targetNode?.hintText?.toString()
            ?: targetNode?.contentDescription?.toString().orEmpty()
        val initialDraft = targetNode?.let(::readEffectiveNodeText).orEmpty()
        val observedNodes = collectObservedNodes(root)
        val fingerprint = InsertionGuard.computeWindowFingerprint(observedNodes)

        return PinnedInsertionTarget(
            packageName = targetPkg,
            fieldViewId = fieldViewId,
            fieldHintOrDesc = fieldHintOrDesc,
            initialDraftText = initialDraft,
            windowFingerprint = fingerprint,
            capturedAtMs = System.currentTimeMillis()
        )
    }

    override fun scheduleInsertAfterBackground(
        subject: String?,
        body: String,
        pinnedTarget: PinnedInsertionTarget?,
        onResult: (InsertionResult) -> Unit
    ) {
        serviceScope.launch {
            val targetPkg = pinnedTarget?.packageName?.takeIf { it.isNotBlank() }
                ?: resolveInsertTargetPackage()

            if (targetPkg.isNullOrBlank() || SensitiveAppGuard.isSensitivePackage(targetPkg)) {
                copyToClipboard(body)
                showOverlayToast("Texte copié — appuie longuement pour coller")
                MonAssistantRuntime.publishInsertionResult(InsertionResult.COPIED_ONLY)
                onResult(InsertionResult.COPIED_ONLY)
                return@launch
            }

            // Wait naturally for the underlying compose screen to resurface after moveTaskToBack(true).
            // Never force-relaunch the launcher activity (which could reset Gmail to the inbox).
            val resurfaced = awaitTargetWindow(targetPkg, NATURAL_RESURFACE_TIMEOUT_MS)
            if (!resurfaced) {
                copyToClipboard(body)
                showOverlayToast("Texte copié — appuie longuement pour coller")
                MonAssistantRuntime.publishInsertionResult(InsertionResult.COPIED_ONLY)
                onResult(InsertionResult.COPIED_ONLY)
                return@launch
            }
            delay(140L)

            val result = requestInsertText(
                subject = subject,
                body = body,
                pinnedTarget = pinnedTarget,
                preferFocusedFieldOnly = false
            )
            when (result) {
                InsertionResult.COPIED_ONLY ->
                    showOverlayToast("Texte copié — appuie longuement pour coller")
                InsertionResult.FAILED ->
                    showOverlayToast("Collage impossible ici — texte disponible dans Mon Assistant")
                InsertionResult.INSERTED_DIRECTLY,
                InsertionResult.INSERTED_VIA_PASTE -> Unit
            }
            MonAssistantRuntime.publishInsertionResult(result)
            onResult(result)
        }
    }

    override suspend fun requestInsertText(
        subject: String?,
        body: String,
        pinnedTarget: PinnedInsertionTarget?,
        preferFocusedFieldOnly: Boolean
    ): InsertionResult {
        lastUndoRecord = null
        if (body.isBlank()) return InsertionResult.FAILED

        return withContext(Dispatchers.Main.immediate) {
            val targetPkg = pinnedTarget?.packageName?.takeIf { it.isNotBlank() }
                ?: resolveInsertTargetPackage()
            if (targetPkg.isNullOrBlank() || SensitiveAppGuard.isSensitivePackage(targetPkg)) {
                return@withContext InsertionResult.FAILED
            }

            val currentPkg = resolveActivePackageName(null)
            if (currentPkg == packageName) {
                val switched = awaitTargetWindow(targetPkg, NATURAL_RESURFACE_TIMEOUT_MS) ||
                    bringPackageToForegroundAndAwait(targetPkg)
                if (!switched) {
                    copyToClipboard(body)
                    return@withContext InsertionResult.COPIED_ONLY
                }
                delay(120L)
            } else if (pinnedTarget != null && currentPkg != null && currentPkg != targetPkg) {
                // User switched to a different app while Express was processing: never paste into wrong app.
                copyToClipboard(body)
                return@withContext InsertionResult.COPIED_ONLY
            }

            val targetRoot = findWindowRootForPackage(targetPkg) ?: rootInActiveWindow
            if (targetRoot == null || targetRoot.packageName?.toString() != targetPkg) {
                copyToClipboard(body)
                return@withContext InsertionResult.COPIED_ONLY
            }

            val editableNodes = collectEditableNodes(targetRoot)
            if (editableNodes.any { it.isPassword && it.isFocused }) {
                return@withContext InsertionResult.FAILED
            }

            val nonPasswordEditables = editableNodes.filter { !it.isPassword }
            val subjectNode = nonPasswordEditables.firstOrNull { isSubjectAccessibilityNode(it) }
            val targetNode = if (preferFocusedFieldOnly) {
                nonPasswordEditables.firstOrNull { it.isFocused }
                    ?: findTargetBodyNode(nonPasswordEditables, subjectNode)
            } else {
                findTargetBodyNode(nonPasswordEditables, subjectNode)
            }

            if (targetNode == null) {
                copyToClipboard(body)
                return@withContext InsertionResult.COPIED_ONLY
            }

            val currentBodyText = readEffectiveNodeText(targetNode)
            val observedNow = collectObservedNodes(targetRoot)
            val currentSubjText = subjectNode?.let(::readEffectiveNodeText).orEmpty()
            val currentFingerprint = InsertionGuard.computeWindowFingerprint(observedNow)

            if (!InsertionGuard.isPinnedTargetStillValid(
                    pinned = pinnedTarget,
                    currentPackage = targetPkg,
                    currentFieldViewId = targetNode.viewIdResourceName.orEmpty(),
                    currentFieldText = currentBodyText,
                    currentWindowFingerprint = currentFingerprint
                )
            ) {
                copyToClipboard(body)
                return@withContext InsertionResult.COPIED_ONLY
            }

            var subjectInserted = false
            var previousSubject: String? = null
            var insertedSubjectValue: String? = null

            if (!preferFocusedFieldOnly && !subject.isNullOrBlank() && subjectNode != null && subjectNode != targetNode) {
                if (currentSubjText.isBlank()) {
                    previousSubject = currentSubjText
                    val subjRes = insertIntoNode(subjectNode, subject, existingText = currentSubjText)
                    if (subjRes == InsertionResult.INSERTED_DIRECTLY || subjRes == InsertionResult.INSERTED_VIA_PASTE) {
                        subjectInserted = true
                        insertedSubjectValue = subject
                    }
                }
            }

            val finalBodyText = InsertionGuard.resolveFinalTextToInsert(currentBodyText, body)
            val bodyResult = insertIntoNode(targetNode, finalBodyText, existingText = currentBodyText)
            if (bodyResult == InsertionResult.INSERTED_DIRECTLY || bodyResult == InsertionResult.INSERTED_VIA_PASTE) {
                lastUndoRecord = UndoRecord(
                    packageName = targetPkg,
                    fieldViewId = targetNode.viewIdResourceName.orEmpty(),
                    windowFingerprint = currentFingerprint,
                    insertedBodyText = finalBodyText,
                    previousBodyText = currentBodyText,
                    insertedSubjectText = insertedSubjectValue,
                    previousSubjectText = previousSubject,
                    hadSubjectInserted = subjectInserted,
                    preferFocusedFieldOnly = preferFocusedFieldOnly
                )
            }
            bodyResult
        }
    }

    override suspend fun requestUndoLastInsert(): Boolean {
        val record = lastUndoRecord ?: return false
        return withContext(Dispatchers.Main.immediate) {
            if (SensitiveAppGuard.isSensitivePackage(record.packageName)) {
                lastUndoRecord = null
                return@withContext false
            }

            val currentPkg = resolveActivePackageName(null).orEmpty()
            val targetRoot = findWindowRootForPackage(record.packageName) ?: rootInActiveWindow
            val rootPkg = targetRoot?.packageName?.toString().orEmpty()
            if (targetRoot == null || rootPkg != record.packageName || currentPkg != record.packageName) {
                return@withContext false
            }

            val editableNodes = collectEditableNodes(targetRoot).filter { !it.isPassword }
            val subjectNode = editableNodes.firstOrNull { isSubjectAccessibilityNode(it) }
            val targetNode = if (record.preferFocusedFieldOnly) {
                editableNodes.firstOrNull { it.isFocused }
                    ?: findTargetBodyNode(editableNodes, subjectNode)
            } else {
                findTargetBodyNode(editableNodes, subjectNode)
            } ?: return@withContext false

            val currentText = readEffectiveNodeText(targetNode)
            val observedNow = collectObservedNodes(targetRoot)
            val currentFingerprint = InsertionGuard.computeWindowFingerprint(observedNow)

            if (!InsertionGuard.canSafelyUndo(
                    recordPackage = record.packageName,
                    currentPackage = rootPkg,
                    insertedText = record.insertedBodyText,
                    currentFieldText = currentText,
                    recordFieldViewId = record.fieldViewId,
                    currentFieldViewId = targetNode.viewIdResourceName.orEmpty(),
                    recordWindowFingerprint = record.windowFingerprint,
                    currentWindowFingerprint = currentFingerprint
                )
            ) {
                lastUndoRecord = null
                return@withContext false
            }

            val bodyRestoreResult = insertIntoNode(
                node = targetNode,
                text = record.previousBodyText,
                existingText = currentText,
                allowEmptyPaste = true
            )
            val bodyRestored = bodyRestoreResult == InsertionResult.INSERTED_DIRECTLY ||
                bodyRestoreResult == InsertionResult.INSERTED_VIA_PASTE

            if (bodyRestored && record.hadSubjectInserted && subjectNode != null) {
                val curSubj = readEffectiveNodeText(subjectNode)
                if (record.insertedSubjectText != null && curSubj.trim() == record.insertedSubjectText.trim()) {
                    insertIntoNode(
                        node = subjectNode,
                        text = record.previousSubjectText.orEmpty(),
                        existingText = curSubj,
                        allowEmptyPaste = true
                    )
                }
            }

            if (bodyRestored) {
                lastUndoRecord = null
            }
            bodyRestored
        }
    }

    private fun ensureOverlayServiceRunning() {
        if (!Settings.canDrawOverlays(this)) return
        try {
            FloatingOverlayService.start(this)
            overlayStartAttempted = true
        } catch (_: Throwable) {
        }
    }

    private fun clearAllState() {
        preKeyboardBuffer.purge()
        lastTargetPackage = null
        lastUndoRecord = null
        overlayStartAttempted = false
        pendingTargetWindowWaiter?.second?.cancel()
        pendingTargetWindowWaiter = null
        MonAssistantRuntime.registerScreenProvider(null)
        MonAssistantRuntime.updateKeyboardVisibility(false)
        MonAssistantRuntime.updateSensitiveScreen(false)
        MonAssistantRuntime.updateOwnAppForeground(false)
        _keyboardVisibleFlow.value = false
        _sensitiveScreenFlow.value = false
    }

    private fun publishKeyboardVisibility(isVisible: Boolean) {
        _keyboardVisibleFlow.value = isVisible
        MonAssistantRuntime.updateKeyboardVisibility(isVisible)
        if (isVisible && !overlayStartAttempted) ensureOverlayServiceRunning()
    }

    private fun processScreenUpdate(
        eventPackage: String?,
        isStateTransition: Boolean,
        forceExtract: Boolean
    ) {
        val currentWindows = runCatching { windows }.getOrDefault(emptyList())
        val imeTopPx = detectKeyboardTopPx(currentWindows)
        val imeVisible = imeTopPx != null
        // Publish real keyboard top BEFORE visibility=true so overlay positions accurately on first frame.
        if (imeTopPx != null) {
            MonAssistantRuntime.updateImeTopPx(imeTopPx)
        }
        val keyboardJustOpened = imeVisible && !_keyboardVisibleFlow.value
        // À l'ouverture, on sait d'abord si l'écran est sensible : la bulle n'apparaît jamais sur un mot de passe.
        if (!keyboardJustOpened) publishKeyboardVisibility(imeVisible)

        val activePkg = resolveActivePackageName(eventPackage, currentWindows)
        if (activePkg == null) {
            publishKeyboardVisibility(imeVisible)
            return
        }
        val ownAppForeground = activePkg == packageName
        MonAssistantRuntime.updateOwnAppForeground(ownAppForeground)

        // Wake any pending insertion waiter once the target app is back on top.
        pendingTargetWindowWaiter?.let { (expectedPkg, deferred) ->
            if (activePkg == expectedPkg && !deferred.isCompleted) {
                deferred.complete(true)
            }
        }

        val focusedInputPassword = isFocusedNodePassword(activePkg, currentWindows)
        val isSensitive = SensitiveAppGuard.isSensitiveScreen(activePkg, focusedInputPassword)
        if (isSensitive) {
            handleSensitiveScreen(activePkg)
            publishKeyboardVisibility(imeVisible)
            return
        }

        if (_sensitiveScreenFlow.value) {
            _sensitiveScreenFlow.value = false
        }
        MonAssistantRuntime.updateSensitiveScreen(false)
        publishKeyboardVisibility(imeVisible)

        // Keep the captured target context intact while Dad is inside Mon Assistant itself.
        if (ownAppForeground) {
            return
        }

        // La bulle se dessine d'abord : lire tout l'écran pendant que le clavier s'anime la retardait d'une demi-seconde.
        if (keyboardJustOpened && !forceExtract) {
            serviceScope.launch {
                delay(BUBBLE_FIRST_DELAY_MS)
                processScreenUpdate(eventPackage = null, isStateTransition = isStateTransition, forceExtract = false)
            }
            return
        }

        // Throttle heavy node-tree extraction to >= 600 ms only for content updates in same state;
        // state/focus transitions and explicit refresh calls bypass the throttle.
        val nowElapsed = SystemClock.elapsedRealtime()
        val sameContext = activePkg == lastExtractedPackage && imeVisible == lastExtractedKeyboardState
        if (!forceExtract && !isStateTransition && sameContext &&
            (nowElapsed - lastExtractionElapsedMs) < MIN_EXTRACTION_INTERVAL_MS
        ) {
            return
        }

        val root = findWindowRootForPackage(activePkg, currentWindows) ?: rootInActiveWindow ?: return
        if (root.packageName?.toString() != activePkg) {
            return
        }

        lastExtractionElapsedMs = nowElapsed
        lastExtractedPackage = activePkg
        lastExtractedKeyboardState = imeVisible

        val observedNodes = collectObservedNodes(root)
        if (observedNodes.any { it.isPassword && it.isFocused }) {
            handleSensitiveScreen(activePkg)
            return
        }

        val visibleText = ScreenContextClassifier.extractVisibleText(observedNodes)
        val nowMs = System.currentTimeMillis()
        if (!imeVisible) {
            preKeyboardBuffer.record(activePkg, visibleText, nowMs)
        }
        val preKeyboardText = if (imeVisible) {
            preKeyboardBuffer.getForPackage(activePkg, nowMs)
        } else {
            ""
        }

        val appLabel = resolveAppLabel(activePkg)
        val classification = ScreenContextClassifier.classify(
            packageName = activePkg,
            appLabel = appLabel,
            nodes = observedNodes,
            preKeyboardText = preKeyboardText,
            ownPackageName = packageName
        )

        if (classification.kind != AppContextKind.STANDALONE) {
            lastTargetPackage = activePkg
        } else {
            lastTargetPackage = null
        }

        val relevantNotifs = MonAssistantRuntime.notificationBuffer
            .recentNotifications(limit = 8)
            .filter { it.packageName == activePkg }

        val snapshot = ScreenContextSnapshot(
            packageName = activePkg,
            appLabel = classification.appLabel,
            kind = classification.kind,
            preKeyboardText = preKeyboardText,
            currentScreenText = visibleText,
            existingDraft = classification.existingDraft,
            existingSubject = classification.existingSubject,
            hasEmptySubjectField = classification.hasEmptySubjectField,
            isSensitive = false,
            capturedAtMs = nowMs,
            recentNotifications = relevantNotifs
        )
        _latestSnapshotFlow.value = snapshot
        MonAssistantRuntime.publishContextSnapshot(snapshot)
    }

    private fun handleSensitiveScreen(packageName: String) {
        preKeyboardBuffer.purge()
        lastTargetPackage = null
        lastUndoRecord = null
        if (!_sensitiveScreenFlow.value) {
            _sensitiveScreenFlow.value = true
        }
        MonAssistantRuntime.updateSensitiveScreen(true)

        val sensitiveSnapshot = ScreenContextSnapshot(
            packageName = packageName,
            appLabel = resolveAppLabel(packageName),
            kind = AppContextKind.STANDALONE,
            preKeyboardText = "",
            currentScreenText = "",
            existingDraft = "",
            existingSubject = "",
            hasEmptySubjectField = false,
            isSensitive = true,
            capturedAtMs = System.currentTimeMillis(),
            recentNotifications = emptyList()
        )
        _latestSnapshotFlow.value = sensitiveSnapshot
        MonAssistantRuntime.publishContextSnapshot(sensitiveSnapshot)
    }

    private fun detectKeyboardTopPx(windows: List<AccessibilityWindowInfo>): Int? {
        val rect = Rect()
        for (window in windows) {
            if (window.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue
            window.getBoundsInScreen(rect)
            if (rect.width() > 0 && rect.height() >= MIN_IME_HEIGHT_PX) {
                return rect.top.coerceAtLeast(0)
            }
        }
        return null
    }

    private fun resolveActivePackageName(
        eventPackage: String?,
        windows: List<AccessibilityWindowInfo> = runCatching { this.windows }.getOrDefault(emptyList())
    ): String? {
        val focusedAppPkg = windows
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .sortedByDescending { if (it.isFocused) 2 else if (it.isActive) 1 else 0 }
            .firstNotNullOfOrNull { window -> window.root?.packageName?.toString() }

        return focusedAppPkg
            ?: rootInActiveWindow?.packageName?.toString()
            ?: eventPackage
    }

    private fun findWindowRootForPackage(
        targetPackage: String,
        windows: List<AccessibilityWindowInfo> = runCatching { this.windows }.getOrDefault(emptyList())
    ): AccessibilityNodeInfo? {
        val matchingWindow = windows.firstOrNull { window ->
            window.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                window.root?.packageName?.toString() == targetPackage
        }
        return matchingWindow?.root ?: rootInActiveWindow?.takeIf {
            it.packageName?.toString() == targetPackage
        }
    }

    private fun isFocusedNodePassword(
        activePkg: String,
        windows: List<AccessibilityWindowInfo>
    ): Boolean {
        val root = findWindowRootForPackage(activePkg, windows) ?: rootInActiveWindow ?: return false
        return root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.isPassword == true
    }

    private fun resolveInsertTargetPackage(): String? {
        val snapshotPkg = _latestSnapshotFlow.value.takeIf { it.hasTargetField }?.packageName
        return snapshotPkg ?: lastTargetPackage
    }

    private suspend fun awaitTargetWindow(targetPkg: String, timeoutMs: Long): Boolean {
        if (resolveActivePackageName(null) == targetPkg) return true
        val waiter = CompletableDeferred<Boolean>()
        pendingTargetWindowWaiter = targetPkg to waiter
        return try {
            withTimeoutOrNull(timeoutMs) { waiter.await() } == true ||
                resolveActivePackageName(null) == targetPkg
        } finally {
            if (pendingTargetWindowWaiter?.second === waiter) {
                pendingTargetWindowWaiter = null
            }
        }
    }

    private suspend fun bringPackageToForegroundAndAwait(targetPkg: String): Boolean {
        val launchIntent = packageManager.getLaunchIntentForPackage(targetPkg)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        } ?: return false

        val waiter = CompletableDeferred<Boolean>()
        pendingTargetWindowWaiter = targetPkg to waiter
        return try {
            startActivity(launchIntent)
            withTimeoutOrNull(TARGET_SWITCH_TIMEOUT_MS) { waiter.await() } == true
        } catch (_: Exception) {
            false
        } finally {
            if (pendingTargetWindowWaiter?.second === waiter) {
                pendingTargetWindowWaiter = null
            }
        }
    }

    private fun insertIntoNode(
        node: AccessibilityNodeInfo,
        text: String,
        existingText: String,
        allowEmptyPaste: Boolean = false
    ): InsertionResult {
        if (!node.isFocused) {
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        }

        val setTextArgs = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setTextArgs)) {
            return InsertionResult.INSERTED_DIRECTLY
        }

        if (text.isEmpty() && !allowEmptyPaste) {
            return InsertionResult.FAILED
        }

        // Fallback: select existing text + Clipboard + ACTION_PASTE.
        copyToClipboard(text)
        if (existingText.isNotEmpty()) {
            val selectArgs = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, existingText.length)
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selectArgs)
        }
        return if (node.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
            InsertionResult.INSERTED_VIA_PASTE
        } else if (text.isNotEmpty()) {
            InsertionResult.COPIED_ONLY
        } else {
            InsertionResult.FAILED
        }
    }

    private fun copyToClipboard(text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText("Mon Assistant", text))
    }

    private fun showOverlayToast(message: String) {
        runCatching {
            Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun collectObservedNodes(root: AccessibilityNodeInfo): List<ObservedNode> {
        val result = ArrayList<ObservedNode>(64)
        traverseNodes(root, depth = 0) { node ->
            result.add(node.toObservedNode())
            result.size < MAX_TRAVERSED_NODES
        }
        return result
    }

    private fun collectEditableNodes(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val result = ArrayList<AccessibilityNodeInfo>(8)
        var visited = 0
        traverseNodes(root, depth = 0) { node ->
            visited++
            if (node.isEditable) {
                result.add(node)
            }
            visited < MAX_TRAVERSED_NODES
        }
        return result
    }

    private fun traverseNodes(
        node: AccessibilityNodeInfo,
        depth: Int,
        visitor: (AccessibilityNodeInfo) -> Boolean
    ): Boolean {
        if (depth > MAX_TREE_DEPTH) return true
        if (!visitor(node)) return false
        val childCount = node.childCount
        for (i in 0 until childCount) {
            val child = node.getChild(i) ?: continue
            if (!traverseNodes(child, depth + 1, visitor)) {
                return false
            }
        }
        return true
    }

    private fun findTargetBodyNode(
        nonPasswordEditables: List<AccessibilityNodeInfo>,
        subjectNode: AccessibilityNodeInfo?
    ): AccessibilityNodeInfo? {
        val candidates = nonPasswordEditables.filter {
            if (it == subjectNode) return@filter false
            val observed = it.toObservedNode()
            !ScreenContextClassifier.isSubjectNode(observed) &&
                !ScreenContextClassifier.isRecipientNode(observed)
        }
        return candidates.firstOrNull { it.isFocused }
            ?: candidates.firstOrNull { ScreenContextClassifier.isBodyNodeCandidate(it.toObservedNode()) }
            ?: candidates.lastOrNull()
    }

    private fun isSubjectAccessibilityNode(node: AccessibilityNodeInfo): Boolean {
        return ScreenContextClassifier.isSubjectNode(node.toObservedNode())
    }

    private fun readEffectiveNodeText(node: AccessibilityNodeInfo): String {
        if (node.isShowingHintText) return ""
        return node.text?.toString().orEmpty()
    }

    private fun AccessibilityNodeInfo.toObservedNode(): ObservedNode {
        return ObservedNode(
            text = text?.toString().orEmpty(),
            hintText = hintText?.toString().orEmpty(),
            isShowingHintText = isShowingHintText,
            contentDescription = contentDescription?.toString().orEmpty(),
            viewIdResourceName = viewIdResourceName.orEmpty(),
            className = className?.toString().orEmpty(),
            isEditable = isEditable,
            isFocused = isFocused,
            isPassword = isPassword
        )
    }

    private fun resolveAppLabel(pkg: String): String {
        return runCatching {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(pkg)
    }

    companion object {
        private const val BUBBLE_FIRST_DELAY_MS = 120L
        private const val MIN_EXTRACTION_INTERVAL_MS = 600L
        private const val NATURAL_RESURFACE_TIMEOUT_MS = 1_200L
        private const val TARGET_SWITCH_TIMEOUT_MS = 1_500L
        private const val MIN_IME_HEIGHT_PX = 40
        private const val MAX_TREE_DEPTH = 24
        private const val MAX_TRAVERSED_NODES = 300
    }
}
