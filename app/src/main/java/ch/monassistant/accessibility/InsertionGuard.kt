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
        if (pinned == null) return true
        if (pinned.packageName.isBlank()) return false
        if (pinned.packageName != currentPackage) return false

        // If the pinned field had an explicit resource ID and current focused field has a different one, reject.
        if (pinned.fieldViewId.isNotBlank() &&
            currentFieldViewId.isNotBlank() &&
            pinned.fieldViewId != currentFieldViewId
        ) {
            return false
        }

        // If a conversation header / window fingerprint was captured and changed (e.g. switched WhatsApp chat), reject.
        if (pinned.windowFingerprint.isNotBlank() &&
            currentWindowFingerprint.isNotBlank() &&
            pinned.windowFingerprint != currentWindowFingerprint
        ) {
            return false
        }

        // If user manually typed something completely different into the field while waiting, do not overwrite silently.
        if (pinned.initialDraftText.isNotBlank() &&
            currentFieldText.isNotBlank() &&
            currentFieldText != pinned.initialDraftText
        ) {
            return false
        }

        return true
    }

    /**
     * Verifies undo will only overwrite text if the field still contains the exact text we inserted.
     */
    fun canSafelyUndo(
        recordPackage: String,
        currentPackage: String,
        insertedText: String,
        currentFieldText: String
    ): Boolean {
        if (recordPackage.isBlank() || recordPackage != currentPackage) return false
        if (insertedText.isBlank()) return false
        return currentFieldText.trim() == insertedText.trim()
    }

    /**
     * Prevents destroying the tail of an unusually long pre-existing draft (> 12 000 chars)
     * that exceeded prompt context limits: appends cleanly instead of replacing.
     */
    fun resolveFinalTextToInsert(existingDraft: String, proposedBody: String): String {
        val cleanProposed = proposedBody.trim()
        if (existingDraft.length <= LONG_DRAFT_THRESHOLD_CHARS) {
            return cleanProposed
        }
        if (cleanProposed.isBlank()) return existingDraft
        if (cleanProposed.startsWith(existingDraft.take(200))) {
            return cleanProposed
        }
        return "${existingDraft.trimEnd()}\n\n$cleanProposed"
    }
}
