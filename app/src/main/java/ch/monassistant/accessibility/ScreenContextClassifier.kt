package ch.monassistant.accessibility

import ch.monassistant.core.model.AppContextKind

data class ObservedNode(
    val text: String = "",
    val hintText: String = "",
    val isShowingHintText: Boolean = false,
    val contentDescription: String = "",
    val viewIdResourceName: String = "",
    val className: String = "",
    val isEditable: Boolean = false,
    val isFocused: Boolean = false,
    val isPassword: Boolean = false
) {
    val effectiveText: String
        get() = if (isShowingHintText) "" else text

    val normalizedId: String
        get() = viewIdResourceName.trim().lowercase()

    val normalizedHint: String
        get() = hintText.trim().lowercase()
}

data class ScreenClassification(
    val kind: AppContextKind,
    val appLabel: String,
    val existingDraft: String,
    val existingSubject: String,
    val hasEmptySubjectField: Boolean
)

/**
 * Classifies the active foreground screen into an [AppContextKind], extracts any
 * existing draft in the active editable field, and detects empty Subject fields
 * in email composers such as Gmail and Samsung Mail.
 */
object ScreenContextClassifier {

    private val emailPackages = setOf(
        "com.google.android.gm",
        "com.google.android.gm.lite",
        "com.samsung.android.email.provider",
        "com.samsung.android.email.ui",
        "com.android.email",
        "com.microsoft.office.outlook",
        "com.yahoo.mobile.client.android.mail",
        "ch.protonmail.android",
        "com.fsck.k9",
        "net.thunderbird.android",
        "com.readdle.spark",
        "me.bluemail.mail",
        "com.infomaniak.mail"
    )

    private val whatsappPackages = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b"
    )

    private val smsPackages = setOf(
        "com.samsung.android.messaging",
        "com.google.android.apps.messaging",
        "com.android.mms",
        "com.textra",
        "com.jb.gosms",
        "xyz.klinker.messenger"
    )

    private val pureSearchPackages = setOf(
        "com.google.android.googlequicksearchbox",
        "com.google.android.apps.maps",
        "com.waze",
        "com.android.vending",
        "com.google.android.youtube"
    )

    private val browserPackages = setOf(
        "com.android.chrome",
        "com.chrome.beta",
        "com.sec.android.app.sbrowser",
        "org.mozilla.firefox",
        "com.brave.browser",
        "com.microsoft.emmx",
        "com.duckduckgo.mobile.android"
    )

    private val launcherPackages = setOf(
        "com.sec.android.app.launcher",
        "com.google.android.apps.nexuslauncher",
        "com.android.launcher3",
        "com.android.launcher"
    )

    private val subjectHints = listOf(
        "objet",
        "subject",
        "assunto",
        "betreff",
        "sujet"
    )

    private val recipientHints = listOf(
        "à",
        "to",
        "cc",
        "cci",
        "bcc",
        "destinataire",
        "para"
    )

    private val searchIdTokens = listOf(
        "search",
        "url_bar",
        "omnibox",
        "location_bar",
        "address_bar",
        "query"
    )

    private val searchHintTokens = listOf(
        "rechercher",
        "search",
        "pesquisar",
        "suchen",
        "adresse web",
        "saisir une adresse",
        "itinéraire"
    )

    private val replySubjectPrefixes = listOf(
        "re:",
        "re :",
        "fwd:",
        "fw:",
        "tr:",
        "aw:",
        "rép:",
        "rep:",
        "enc:"
    )

    private val replyTextMarkers = listOf(
        "répondre",
        "répondre à tous",
        "reply",
        "reply all",
        "responder",
        "responder a todos",
        "antworten",
        "a écrit :",
        "wrote:",
        "escreveu:"
    )

    private val replyIdMarkers = listOf(
        "quoted_text",
        "respond_inline",
        "wc_body",
        "reply",
        "show_quoted",
        "conversation_container"
    )

    fun classify(
        packageName: String,
        appLabel: String,
        nodes: List<ObservedNode>,
        preKeyboardText: String = "",
        ownPackageName: String = "ch.monassistant"
    ): ScreenClassification {
        val pkg = packageName.trim().lowercase()
        val label = appLabel.ifBlank { packageName }

        if (pkg.isEmpty() || pkg == ownPackageName.lowercase()) {
            return ScreenClassification(
                kind = AppContextKind.STANDALONE,
                appLabel = label,
                existingDraft = "",
                existingSubject = "",
                hasEmptySubjectField = false
            )
        }

        val editableNodes = nodes.filter { it.isEditable && !it.isPassword }
        if (pkg in launcherPackages && editableNodes.isEmpty()) {
            return ScreenClassification(
                kind = AppContextKind.STANDALONE,
                appLabel = label,
                existingDraft = "",
                existingSubject = "",
                hasEmptySubjectField = false
            )
        }

        val subjectNode = if (pkg in emailPackages) {
            editableNodes.firstOrNull { isSubjectNode(it) }
        } else {
            null
        }
        val existingSubject = subjectNode?.effectiveText?.trim().orEmpty()
        val hasEmptySubjectField = subjectNode != null && existingSubject.isBlank()

        val bodyNode = findBodyEditableNode(editableNodes, subjectNode)
        val existingDraft = bodyNode?.effectiveText?.trim().orEmpty()

        val kind = when {
            pkg in whatsappPackages -> AppContextKind.WHATSAPP
            pkg in smsPackages -> AppContextKind.SMS
            pkg in emailPackages -> classifyEmailKind(
                nodes = nodes,
                subjectNode = subjectNode,
                existingSubject = existingSubject,
                preKeyboardText = preKeyboardText
            )
            isSearchContext(pkg, bodyNode ?: editableNodes.firstOrNull()) -> AppContextKind.SEARCH_BAR
            else -> AppContextKind.GENERIC_TEXT
        }

        return ScreenClassification(
            kind = kind,
            appLabel = label,
            existingDraft = existingDraft,
            existingSubject = existingSubject,
            hasEmptySubjectField = hasEmptySubjectField
        )
    }

    fun isSubjectNode(node: ObservedNode): Boolean {
        val id = node.normalizedId
        if (id.endsWith(":id/subject") ||
            id.endsWith(":id/subject_content") ||
            id.endsWith(":id/compose_subject") ||
            id.endsWith(":id/edit_subject") ||
            id.endsWith(":id/compose_subject_text") ||
            id.contains("subject_field")
        ) {
            return true
        }
        val hint = node.normalizedHint
        val desc = node.contentDescription.trim().lowercase()
        return subjectHints.any { token ->
            hint == token ||
                hint.startsWith("$token ") ||
                hint.startsWith("$token:") ||
                desc == token ||
                desc.startsWith("$token ")
        }
    }

    fun isRecipientNode(node: ObservedNode): Boolean {
        val id = node.normalizedId
        if (id.endsWith(":id/to") ||
            id.endsWith(":id/cc") ||
            id.endsWith(":id/bcc") ||
            id.contains("recipient") ||
            id.contains("peoplekit")
        ) {
            return true
        }
        val hint = node.normalizedHint
        return recipientHints.any { token ->
            hint == token || hint.startsWith("$token ") || hint.startsWith("$token:")
        }
    }

    fun isBodyNodeCandidate(node: ObservedNode): Boolean {
        if (!node.isEditable || node.isPassword || isSubjectNode(node) || isRecipientNode(node)) return false
        val id = node.normalizedId
        return id.contains("body") ||
            id.contains("compose") ||
            id.contains("message") ||
            id.contains("entry") ||
            id.contains("editor") ||
            id.contains("input")
    }

    fun extractVisibleText(nodes: List<ObservedNode>, maxChars: Int = 3_500): String {
        if (nodes.isEmpty() || maxChars <= 0) return ""
        val lines = ArrayList<String>(nodes.size.coerceAtMost(64))
        var lastLine: String? = null
        var totalLength = 0

        for (node in nodes) {
            if (node.isPassword) continue
            val shown = node.effectiveText.trim().ifEmpty {
                val desc = node.contentDescription.trim()
                if (desc.length >= 2) desc else ""
            }
            val raw = SecretMasking.mask(shown)
            if (raw.isEmpty() || raw == lastLine) continue

            val separatorLen = if (lines.isEmpty()) 0 else 1
            if (totalLength + separatorLen + raw.length > maxChars) {
                val remaining = maxChars - totalLength - separatorLen
                if (remaining > 16) {
                    lines.add(raw.take(remaining))
                }
                break
            }
            lines.add(raw)
            lastLine = raw
            totalLength += separatorLen + raw.length
        }

        return lines.joinToString("\n")
    }

    private fun findBodyEditableNode(
        editableNodes: List<ObservedNode>,
        subjectNode: ObservedNode?
    ): ObservedNode? {
        val nonMeta = editableNodes.filter {
            it !== subjectNode && !isSubjectNode(it) && !isRecipientNode(it)
        }
        return nonMeta.firstOrNull { it.isFocused }
            ?: nonMeta.firstOrNull { isBodyNodeCandidate(it) }
            ?: nonMeta.lastOrNull()
    }

    private fun classifyEmailKind(
        nodes: List<ObservedNode>,
        subjectNode: ObservedNode?,
        existingSubject: String,
        preKeyboardText: String
    ): AppContextKind {
        val lowerSubject = existingSubject.lowercase()
        if (replySubjectPrefixes.any { lowerSubject.startsWith(it) }) {
            return AppContextKind.EMAIL_REPLY
        }

        val hasReplyMarkers = nodes.any { node ->
            val id = node.normalizedId
            if (replyIdMarkers.any { id.contains(it) }) return@any true
            val text = node.effectiveText.trim().lowercase()
            if (replySubjectPrefixes.any { text.startsWith(it) }) return@any true
            if (replyTextMarkers.any { text.contains(it) }) return@any true
            val desc = node.contentDescription.trim().lowercase()
            replyTextMarkers.any { desc.contains(it) }
        }
        if (hasReplyMarkers) {
            return AppContextKind.EMAIL_REPLY
        }

        // Gmail inline reply often opens without an editable Subject field while pre-keyboard text holds the email.
        if (subjectNode == null && preKeyboardText.isNotBlank()) {
            return AppContextKind.EMAIL_REPLY
        }

        return AppContextKind.EMAIL_NEW
    }

    private fun isSearchContext(pkg: String, focusedNode: ObservedNode?): Boolean {
        if (focusedNode != null) {
            val id = focusedNode.normalizedId
            val hint = focusedNode.normalizedHint
            val desc = focusedNode.contentDescription.trim().lowercase()
            if (searchIdTokens.any { id.contains(it) }) return true
            if (searchHintTokens.any { hint.contains(it) || desc.contains(it) }) return true
            if (pkg in pureSearchPackages) return true
            // In browsers, an editable node without search/url ID is typically a web form (<textarea>/<input>).
            if (pkg in browserPackages) return false
        }
        return pkg in pureSearchPackages
    }
}
