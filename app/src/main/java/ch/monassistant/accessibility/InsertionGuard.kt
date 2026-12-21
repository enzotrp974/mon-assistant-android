package ch.monassistant.accessibility

import ch.monassistant.core.model.PinnedInsertionTarget

/**
 * Pure Kotlin safety checks for target verification, undo integrity, and long-draft preservation.
 */
object InsertionGuard {
    const val LONG_DRAFT_THRESHOLD_CHARS = 12_000

    /**
     * Verifies the currently visible window & field still match the pinned target
     * captured before voice processing started.
     */
    fun isPinnedTargetStillValid(
        pinned: PinnedInsertionTarget?,
        currentPackage: String,
        currentFieldViewId: String,
        currentFieldText: String,
        currentWindowFingerprint: String
    ): Boolean {
        if (pinned == null) return false
        if (pinned.packageName.isBlank() || pinned.packageName != currentPackage) return false

        // If the pinned field had an explicit resource ID, the target field must still match it.
        if (pinned.fieldViewId.isNotBlank() && currentFieldViewId != pinned.fieldViewId) {
            return false
        }

        // If a conversation header / window fingerprint was captured, it must still match (even if now blank).
        if (pinned.windowFingerprint.isNotBlank() && currentWindowFingerprint != pinned.windowFingerprint) {
            return false
        }

        // If the user typed or modified text in the field while waiting (including from blank -> non-blank),
        // never overwrite their manual input silently.
        if (currentFieldText.trim() != pinned.initialDraftText.trim()) {
            return false
        }

        return true
    }

    /**
     * Verifies undo will only overwrite text if the same app, field, conversation fingerprint,
     * and exact inserted text are still present.
     */
    fun canSafelyUndo(
        recordPackage: String,
        currentPackage: String,
        insertedText: String,
        currentFieldText: String,
        recordFieldViewId: String = "",
        currentFieldViewId: String = "",
        recordWindowFingerprint: String = "",
        currentWindowFingerprint: String = ""
    ): Boolean {
        if (recordPackage.isBlank() || recordPackage != currentPackage) return false
        if (insertedText.isBlank()) return false
        if (recordFieldViewId.isNotBlank() && currentFieldViewId != recordFieldViewId) return false
        if (recordWindowFingerprint.isNotBlank() && currentWindowFingerprint != recordWindowFingerprint) return false
        return currentFieldText.trim() == insertedText.trim()
    }

    /**
     * Prevents destroying the tail of an unusually long pre-existing draft (> 12 000 chars)
     * that exceeded prompt context limits: only replaces when proposed text preserves full length;
     * otherwise appends cleanly.
     */
    fun resolveFinalTextToInsert(existingDraft: String, proposedBody: String): String {
        val cleanProposed = proposedBody.trim()
        if (existingDraft.length <= LONG_DRAFT_THRESHOLD_CHARS) {
            return cleanProposed
        }
        if (cleanProposed.isBlank()) return existingDraft
        if (cleanProposed.length >= existingDraft.length &&
            cleanProposed.startsWith(existingDraft.take(200))
        ) {
            return cleanProposed
        }
        return "${existingDraft.trimEnd()}\n\n$cleanProposed"
    }
}
