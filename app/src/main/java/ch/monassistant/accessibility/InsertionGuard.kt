package ch.monassistant.accessibility

import ch.monassistant.core.model.PinnedInsertionTarget

/**
 * Pure Kotlin safety checks for target verification, conversation fingerprinting,
 * undo integrity, and long-draft preservation.
 */
object InsertionGuard {
    const val LONG_DRAFT_THRESHOLD_CHARS = 12_000

    private val genericNavLabels = setOf(
        "retour",
        "back",
        "navigate up",
        "revenir en haut",
        "fermer",
        "close",
        "menu",
        "plus d'options",
        "more options",
        "envoyer",
        "send",
        "rechercher",
        "search",
        "recherches récentes",
        "recherches recentes",
        "recent searches",
        "objet",
        "subject",
        "à",
        "to"
    )

    /** « en ligne », « vu à 14:23 », « 3 » : change tout seul pendant qu'il parle, sans changer de conversation. */
    private val volatileLabel = Regex(
        "(?iu)^(en ligne|online|em linha|vue? |last seen|visto|en train d|écrit|typing|a escrever|enregistre|recording|a gravar).*" +
            "|.*\\b\\d{1,2}[:h]\\d{2}\\b.*|^[\\d+]{1,3}$"
    )

    /**
     * Computes a stable conversation/screen fingerprint from non-editable header texts,
     * deliberately excluding editable fields (Search, Subject, Body) and generic nav buttons
     * like "Retour"/"Back" so:
     * 1) two different chats ("Paulo" vs "Régie") never collide on "Retour";
     * 2) pasting into Subject or Search never mutates the fingerprint and never breaks Undo.
     */
    fun computeWindowFingerprint(nodes: List<ObservedNode>): String {
        val headerLines = LinkedHashSet<String>()
        for (node in nodes) {
            if (node.isEditable || node.isPassword) continue
            val candidate = node.text.trim().ifBlank { node.contentDescription.trim() }
            if (candidate.length !in 2..64) continue
            val lower = candidate.lowercase()
            if (lower in genericNavLabels || volatileLabel.matches(candidate)) continue
            headerLines.add(candidate)
            if (headerLines.size >= 3) break
        }
        return headerLines.joinToString("|")
    }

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
     * that exceeded prompt context limits: always appends cleanly so original tail is never lost.
     */
    fun resolveFinalTextToInsert(existingDraft: String, proposedBody: String): String {
        val cleanProposed = proposedBody.trim()
        if (existingDraft.length <= LONG_DRAFT_THRESHOLD_CHARS) {
            return cleanProposed
        }
        if (cleanProposed.isBlank()) return existingDraft
        return "${existingDraft.trimEnd()}\n\n$cleanProposed"
    }
}
