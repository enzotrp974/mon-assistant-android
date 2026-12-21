package ch.monassistant.core.runtime

import ch.monassistant.core.contracts.ContactsLookup
import ch.monassistant.core.contracts.ExpressAssistantClient
import ch.monassistant.core.contracts.GeminiKeyValidator
import ch.monassistant.core.contracts.KaraokeReader
import ch.monassistant.core.contracts.LiveAssistantSession
import ch.monassistant.core.contracts.MemoryRepository
import ch.monassistant.core.contracts.NotificationBuffer
import ch.monassistant.core.contracts.ScreenContextProvider
import ch.monassistant.core.contracts.SecureKeyStore
import ch.monassistant.core.model.InsertionResult
import ch.monassistant.core.model.NotificationSnippet
import ch.monassistant.core.model.ScreenContextSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList

object LaunchIntents {
    const val EXTRA_LAUNCH_MODE = "extra_launch_mode"
    const val EXTRA_AUTO_START = "extra_auto_start"
    const val MODE_LIVE_CONTEXT = "live_context"
    const val MODE_STANDALONE = "standalone"
}

/**
 * In-memory notification ring buffer shared across NotificationListenerService,
 * AccessibilityService, and UI without persisting sensitive messages on disk.
 */
class InMemoryNotificationBuffer(private val maxItems: Int = 12) : NotificationBuffer {
    private val items = CopyOnWriteArrayList<NotificationSnippet>()

    override fun recentNotifications(limit: Int): List<NotificationSnippet> {
        return items.takeLast(limit).reversed()
    }

    override fun record(snippet: NotificationSnippet) {
        items.add(snippet)
        while (items.size > maxItems) {
            items.removeAt(0)
        }
    }

    override fun clear() {
        items.clear()
    }
}

/**
 * Fallback ScreenContextProvider used when AccessibilityService is not yet enabled.
 */
class DefaultScreenContextProvider : ScreenContextProvider {
    private val _snapshot = MutableStateFlow(ScreenContextSnapshot())
    private val _keyboardVisible = MutableStateFlow(false)
    private val _sensitiveScreen = MutableStateFlow(false)

    override val latestSnapshotFlow: StateFlow<ScreenContextSnapshot> = _snapshot.asStateFlow()
    override val keyboardVisibleFlow: StateFlow<Boolean> = _keyboardVisible.asStateFlow()
    override val sensitiveScreenFlow: StateFlow<Boolean> = _sensitiveScreen.asStateFlow()

    override fun currentSnapshot(): ScreenContextSnapshot = _snapshot.value

    override suspend fun requestInsertText(subject: String?, body: String): InsertionResult {
        return InsertionResult.COPIED_ONLY
    }

    override suspend fun requestUndoLastInsert(): Boolean = false
}

/**
 * Process-wide service locator bridging Android background services and Compose UI.
 * Initialized once in MonAssistantApp.onCreate().
 */
object MonAssistantRuntime {
    @Volatile
    var keyStore: SecureKeyStore? = null

    @Volatile
    var memoryRepository: MemoryRepository? = null

    @Volatile
    var contactsLookup: ContactsLookup? = null

    @Volatile
    var expressClient: ExpressAssistantClient? = null

    @Volatile
    var liveSessionFactory: (() -> LiveAssistantSession)? = null

    @Volatile
    var keyValidator: GeminiKeyValidator? = null

    @Volatile
    var karaokeReader: KaraokeReader? = null

    val notificationBuffer: NotificationBuffer = InMemoryNotificationBuffer()

    private val fallbackScreenProvider = DefaultScreenContextProvider()

    @Volatile
    private var activeScreenProvider: ScreenContextProvider? = null

    private val _overlayKeyboardVisible = MutableStateFlow(false)
    val overlayKeyboardVisible: StateFlow<Boolean> = _overlayKeyboardVisible.asStateFlow()

    private val _overlaySensitiveScreen = MutableStateFlow(false)
    val overlaySensitiveScreen: StateFlow<Boolean> = _overlaySensitiveScreen.asStateFlow()

    private val _overlayOwnAppForeground = MutableStateFlow(false)
    val overlayOwnAppForeground: StateFlow<Boolean> = _overlayOwnAppForeground.asStateFlow()

    private val _latestContextSnapshot = MutableStateFlow(ScreenContextSnapshot())
    val latestContextSnapshot: StateFlow<ScreenContextSnapshot> = _latestContextSnapshot.asStateFlow()

    fun registerScreenProvider(provider: ScreenContextProvider?) {
        activeScreenProvider = provider
    }

    fun screenProvider(): ScreenContextProvider = activeScreenProvider ?: fallbackScreenProvider

    fun updateKeyboardVisibility(visible: Boolean) {
        _overlayKeyboardVisible.value = visible
    }

    fun updateSensitiveScreen(sensitive: Boolean) {
        _overlaySensitiveScreen.value = sensitive
    }

    fun updateOwnAppForeground(foreground: Boolean) {
        _overlayOwnAppForeground.value = foreground
    }

    fun publishContextSnapshot(snapshot: ScreenContextSnapshot) {
        _latestContextSnapshot.value = snapshot
    }
}
