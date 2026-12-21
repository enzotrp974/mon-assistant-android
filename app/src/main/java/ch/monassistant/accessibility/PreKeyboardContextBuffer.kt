package ch.monassistant.accessibility

/**
 * Volatile RAM-only buffer that remembers non-sensitive visible text right before
 * the soft keyboard opens (crucial for Gmail / Samsung Mail replies when the
 * original message scrolls off-screen).
 */
class PreKeyboardContextBuffer(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private data class Entry(
        val packageName: String,
        val text: String,
        val capturedAtMs: Long
    )

    @Volatile
    private var current: Entry? = null

    @Synchronized
    fun record(packageName: String, text: String, nowMs: Long = clock()) {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) {
            current = null
            return
        }
        val cleaned = text.trim()
        if (cleaned.isEmpty()) {
            // Drop stale context from a previous app, but preserve same-app text across brief empty transitions.
            if (current?.packageName != pkg) {
                current = null
            }
            return
        }
        current = Entry(
            packageName = pkg,
            text = cleaned.take(MAX_TEXT_LENGTH),
            capturedAtMs = nowMs
        )
    }

    @Synchronized
    fun getForPackage(packageName: String, nowMs: Long = clock()): String {
        val entry = current ?: return ""
        val pkg = packageName.trim()
        if (pkg.isEmpty() || entry.packageName != pkg) {
            return ""
        }
        val ageMs = nowMs - entry.capturedAtMs
        if (ageMs < 0L || ageMs > ttlMs) {
            current = null
            return ""
        }
        return entry.text
    }

    @Synchronized
    fun purge() {
        current = null
    }

    @Synchronized
    fun isEmpty(nowMs: Long = clock()): Boolean {
        val entry = current ?: return true
        val ageMs = nowMs - entry.capturedAtMs
        if (ageMs < 0L || ageMs > ttlMs) {
            current = null
            return true
        }
        return false
    }

    companion object {
        const val DEFAULT_TTL_MS: Long = 15_000L
        private const val MAX_TEXT_LENGTH: Int = 4_000
    }
}
