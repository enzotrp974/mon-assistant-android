package ch.monassistant.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import ch.monassistant.core.contracts.ScreenContextProvider
import ch.monassistant.core.model.AppContextKind
import ch.monassistant.core.model.InsertionResult
import ch.monassistant.core.model.ScreenContextSnapshot
import ch.monassistant.core.runtime.MonAssistantRuntime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Battery-friendly, 100% event-driven AccessibilityService providing:
 * - Keyboard visibility detection via TYPE_INPUT_METHOD windows
 * - Sensitive screen masking (banking, auth, password fields)
 * - Pre-keyboard RAM context buffer (15s TTL)
 * - Direct text & empty-Subject insertion without ever clicking Send
 */
class AssistantAccessibilityService : AccessibilityService(), ScreenContextProvider {

    private data class UndoRecord(
        val packageName: String,
        val previousBodyText: String,
        val previousSubjectText: String?,
        val hadSubjectInserted: Boolean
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

    override fun onServiceConnected() {
        super.onServiceConnected()
        MonAssistantRuntime.registerScreenProvider(this)
        processScreenUpdate(eventPackage = null, isStateTransition = true)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val type = event?.eventType ?: return
        val isStateTransition = type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            type == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
            type == AccessibilityEvent.TYPE_VIEW_FOCUSED
        val eventPkg = event.packageName?.toString()
        processScreenUpdate(eventPackage = eventPkg, isStateTransition = isStateTransition)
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

    override suspend fun requestInsertText(subject: String?, body: String): InsertionResult {
        if (body.isBlank()) return InsertionResult.FAILED

        return withContext(Dispatchers.Main.immediate) {
            val targetPkg = resolveInsertTargetPackage()
            if (targetPkg.isNullOrBlank() || SensitiveAppGuard.isSensitivePackage(targetPkg)) {
                return@withContext InsertionResult.FAILED
            }

            // If our own app is still foregrounded (Full-Screen mode), bring the target app back first.
            val currentPkg = resolveActivePackageName(null)
            if (currentPkg == packageName) {
                val switched = bringPackageToForegroundAndAwait(targetPkg)
                if (!switched) {
                    copyToClipboard(body)
                    return@withContext InsertionResult.COPIED_ONLY
                }
                delay(120L)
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
            val bodyNode = findTargetBodyNode(nonPasswordEditables, subjectNode)

            if (bodyNode == null) {
                copyToClipboard(body)
                return@withContext InsertionResult.COPIED_ONLY
            }

            val previousBody = readEffectiveNodeText(bodyNode)
            var subjectInserted = false
            var previousSubject: String? = null

            if (!subject.isNullOrBlank() && subjectNode != null) {
                val currentSubj = readEffectiveNodeText(subjectNode)
                if (currentSubj.isBlank()) {
                    previousSubject = currentSubj
                    subjectInserted = insertIntoNode(subjectNode, subject, existingText = currentSubj) != InsertionResult.COPIED_ONLY
                }
            }

            val bodyResult = insertIntoNode(bodyNode, body, existingText = previousBody)
            if (bodyResult == InsertionResult.INSERTED_DIRECTLY || bodyResult == InsertionResult.INSERTED_VIA_PASTE) {
                lastUndoRecord = UndoRecord(
                    packageName = targetPkg,
                    previousBodyText = previousBody,
                    previousSubjectText = previousSubject,
                    hadSubjectInserted = subjectInserted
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

            val targetRoot = findWindowRootForPackage(record.packageName) ?: rootInActiveWindow
            if (targetRoot == null || targetRoot.packageName?.toString() != record.packageName) {
                return@withContext false
            }

            val editableNodes = collectEditableNodes(targetRoot).filter { !it.isPassword }
            val subjectNode = editableNodes.firstOrNull { isSubjectAccessibilityNode(it) }
            val bodyNode = findTargetBodyNode(editableNodes, subjectNode) ?: return@withContext false

            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, record.previousBodyText)
            }
            val bodyRestored = bodyNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

            if (record.hadSubjectInserted && subjectNode != null) {
                val subjArgs = Bundle().apply {
                    putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        record.previousSubjectText.orEmpty()
                    )
                }
                subjectNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, subjArgs)
            }

            if (bodyRestored) {
                lastUndoRecord = null
            }
            bodyRestored
        }
    }

    private fun clearAllState() {
        preKeyboardBuffer.purge()
        lastTargetPackage = null
        lastUndoRecord = null
        pendingTargetWindowWaiter?.second?.cancel()
        pendingTargetWindowWaiter = null
        MonAssistantRuntime.registerScreenProvider(null)
        MonAssistantRuntime.updateKeyboardVisibility(false)
        MonAssistantRuntime.updateSensitiveScreen(false)
        MonAssistantRuntime.updateOwnAppForeground(false)
        _keyboardVisibleFlow.value = false
        _sensitiveScreenFlow.value = false
    }

    private fun processScreenUpdate(eventPackage: String?, isStateTransition: Boolean) {
        val currentWindows = runCatching { windows }.getOrDefault(emptyList())
        val imeVisible = detectKeyboardVisible(currentWindows)
        if (_keyboardVisibleFlow.value != imeVisible) {
            _keyboardVisibleFlow.value = imeVisible
        }
        MonAssistantRuntime.updateKeyboardVisibility(imeVisible)

        val activePkg = resolveActivePackageName(eventPackage, currentWindows) ?: return
        val ownAppForeground = activePkg == packageName
        MonAssistantRuntime.updateOwnAppForeground(ownAppForeground)

        // Wake any pending requestInsertText waiter once the target app is back on top.
        pendingTargetWindowWaiter?.let { (expectedPkg, deferred) ->
            if (activePkg == expectedPkg && !deferred.isCompleted) {
                deferred.complete(true)
            }
        }

        val focusedInputPassword = isFocusedNodePassword(activePkg, currentWindows)
        val isSensitive = SensitiveAppGuard.isSensitiveScreen(activePkg, focusedInputPassword)
        if (isSensitive) {
            handleSensitiveScreen(activePkg)
            return
        }

        if (_sensitiveScreenFlow.value) {
            _sensitiveScreenFlow.value = false
        }
        MonAssistantRuntime.updateSensitiveScreen(false)

        // Keep the captured target context intact while Dad is inside Mon Assistant itself.
        if (ownAppForeground) {
            return
        }

        // Throttle heavy node-tree extraction to >= 600 ms when staying in the same app & keyboard state.
        val nowElapsed = SystemClock.elapsedRealtime()
        val sameContext = activePkg == lastExtractedPackage && imeVisible == lastExtractedKeyboardState
        if (sameContext && (nowElapsed - lastExtractionElapsedMs) < MIN_EXTRACTION_INTERVAL_MS) {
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
            recentNotifications = MonAssistantRuntime.notificationBuffer.recentNotifications(limit = 8)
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

    private fun detectKeyboardVisible(windows: List<AccessibilityWindowInfo>): Boolean {
        val rect = Rect()
        return windows.any { window ->
            if (window.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD) return@any false
            window.getBoundsInScreen(rect)
            rect.width() > 0 && rect.height() >= MIN_IME_HEIGHT_PX
        }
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

    private suspend fun bringPackageToForegroundAndAwait(targetPkg: String): Boolean {
        val launchIntent = packageManager.getLaunchIntentForPackage(targetPkg)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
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
        existingText: String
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

        // Fallback: Clipboard + ACTION_PASTE (select existing draft first so we replace cleanly).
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
        } else {
            InsertionResult.COPIED_ONLY
        }
    }

    private fun copyToClipboard(text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText("Mon Assistant", text))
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
        private const val MIN_EXTRACTION_INTERVAL_MS = 600L
        private const val TARGET_SWITCH_TIMEOUT_MS = 1_500L
        private const val MIN_IME_HEIGHT_PX = 40
        private const val MAX_TREE_DEPTH = 24
        private const val MAX_TRAVERSED_NODES = 300
    }
}
