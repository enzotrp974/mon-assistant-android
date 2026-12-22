package ch.monassistant.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class AppContextKind {
    EMAIL_REPLY,
    EMAIL_NEW,
    WHATSAPP,
    SMS,
    SEARCH_BAR,
    GENERIC_TEXT,
    STANDALONE
}

@Serializable
enum class DraftLanguage(val bcp47: String, val displayName: String) {
    FRENCH("fr-CH", "Français"),
    PORTUGUESE("pt-PT", "Português");

    companion object {
        fun fromCode(code: String?): DraftLanguage {
            val normalized = code?.trim()?.lowercase().orEmpty()
            return if (normalized.startsWith("pt") || normalized.contains("portug")) {
                PORTUGUESE
            } else {
                FRENCH
            }
        }

        private val portugueseWords = setOf(
            "não", "nao", "você", "olá", "obrigado", "obrigada", "muito", "está", "estou", "uma", "para", "com",
            "amanhã", "quero", "posso", "queres", "bom", "boa", "dia", "isso", "mensagem", "escrever", "hoje",
            "ele", "ela", "que", "eu", "por", "os", "do", "da"
        )
        private val frenchWords = setOf(
            "je", "tu", "le", "la", "les", "est", "bonjour", "pour", "une", "des", "vous", "avec", "dans", "sur",
            "que", "et", "c", "j", "merci", "pas", "on", "il", "elle", "mon", "ma"
        )

        /** Français par défaut : il n'écrit en portugais que rarement. */
        fun guess(text: String): DraftLanguage {
            val words = text.lowercase().split(Regex("[^\\p{L}]+"))
            return if (words.count { it in portugueseWords } > words.count { it in frenchWords }) {
                PORTUGUESE
            } else {
                FRENCH
            }
        }
    }
}

@Serializable
data class NotificationSnippet(
    val packageName: String,
    val appLabel: String,
    val sender: String,
    val text: String,
    val timestampMs: Long
)

@Serializable
data class ScreenContextSnapshot(
    val packageName: String = "",
    val appLabel: String = "",
    val kind: AppContextKind = AppContextKind.STANDALONE,
    val preKeyboardText: String = "",
    val currentScreenText: String = "",
    val existingDraft: String = "",
    val existingSubject: String = "",
    val hasEmptySubjectField: Boolean = false,
    val isSensitive: Boolean = false,
    val capturedAtMs: Long = 0L,
    val recentNotifications: List<NotificationSnippet> = emptyList(),
    /** Vrai quand [existingDraft] est le message affiché à l'écran, que l'utilisateur veut retoucher. */
    val isReviewingDraft: Boolean = false,
    /** Noms ou dates de ce message qu'il n'a pas encore confirmés. */
    val pendingDoubts: List<String> = emptyList()
) {
    val hasTargetField: Boolean
        get() = packageName.isNotBlank() && kind != AppContextKind.STANDALONE && !isSensitive
}

@Serializable
data class DraftMessage(
    val id: String,
    val subject: String? = null,
    val body: String,
    val language: DraftLanguage = DraftLanguage.FRENCH,
    val spokenSummary: String? = null,
    val targetPackage: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    val checks: List<DraftCheck> = emptyList()
) {
    /** Ce qu'il faut encore lui demander, en clair : « mardi 14 janvier : le 14 janvier est un jeudi ». */
    val doubts: List<String>
        get() = checks.filter { it.status == DraftCheckStatus.TO_CONFIRM }.map { "${it.label} : ${it.detail}" }
}

@Serializable
enum class DraftCheckStatus {
    /** Retrouvé tel quel par une vraie recherche internet. */
    VERIFIED,

    /** Orthographe corrigée dans le texte d'après une vraie recherche internet. */
    CORRECTED,

    /** L'assistant a un doute : à faire confirmer à voix haute. */
    TO_CONFIRM,

    /** La vérification n'a pas pu se faire (pas de réseau, réponse trop lente). */
    NOT_CHECKED
}

/** Un nom, une adresse ou une date du message, avec ce que l'assistant en sait vraiment. */
@Serializable
data class DraftCheck(
    val label: String,
    val status: DraftCheckStatus,
    val detail: String = ""
)

@Serializable
enum class MemoryCategory(val labelFr: String) {
    ADDRESS("Adresse"),
    BUILDING("Immeuble / Chantier"),
    CONTACT("Contact"),
    HABIT("Habitude"),
    OTHER("Autre")
}

@Serializable
data class MemoryEntry(
    val id: String,
    val category: MemoryCategory,
    val label: String,
    val value: String,
    val updatedAtMs: Long = System.currentTimeMillis(),
    val usageCount: Int = 1,
    val isAutoLearned: Boolean = false
)

@Serializable
data class UserProfile(
    val firstName: String = "",
    val fullName: String = "",
    val signature: String = "",
    val phone: String = "",
    val address: String = "",
    val preferredVoiceName: String = "Aoede",
    val preferredSpeechRate: Float = 0.94f,
    val enzoSetupCompleted: Boolean = false,
    val dadOnboardingCompleted: Boolean = false
)

@Serializable
data class ContactMatch(
    val displayName: String,
    val phoneNumbers: List<String> = emptyList(),
    val emails: List<String> = emptyList(),
    val company: String = ""
)

enum class VoiceSessionState {
    IDLE,
    CONNECTING,
    LISTENING,
    THINKING,
    SPEAKING,
    PAUSED,
    ERROR
}

sealed interface VoiceUiEvent {
    data class TranscriptUser(val text: String) : VoiceUiEvent
    data class TranscriptAssistant(val text: String) : VoiceUiEvent
    data class DraftProposed(val draft: DraftMessage) : VoiceUiEvent
    data class WebVerificationStarted(val query: String) : VoiceUiEvent
    data class ConnectionFallback(val reason: String) : VoiceUiEvent
    data class SessionError(val message: String) : VoiceUiEvent

    /** Le brouillon est écrit ; ses noms, adresses et dates sont en cours de vérification. */
    data object ProofreadingStarted : VoiceUiEvent

    /** Gemini a retiré son brouillon avant la fin de la vérification : rien ne va s'afficher. */
    data object ProofreadingCancelled : VoiceUiEvent

    /** L'utilisateur a dit à voix haute que le message lui convient. */
    data object DraftAccepted : VoiceUiEvent
}

data class KaraokeState(
    val isSpeaking: Boolean = false,
    val text: String = "",
    val language: DraftLanguage = DraftLanguage.FRENCH,
    val highlightStart: Int = -1,
    val highlightEnd: Int = -1,
    /** Vrai seulement si la voix est allée jusqu'au bout, sans être coupée ni échouer. */
    val completedNaturally: Boolean = false
)

@Serializable
data class PinnedInsertionTarget(
    val packageName: String,
    val fieldViewId: String = "",
    val fieldHintOrDesc: String = "",
    val initialDraftText: String = "",
    val windowFingerprint: String = "",
    val capturedAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class GeminiModelConfig(
    val liveModel: String = DEFAULT_LIVE_MODEL,
    val fastModel: String = DEFAULT_FAST_MODEL,
    val voiceName: String = DEFAULT_VOICE_NAME,
    val lastModelRefreshMs: Long = 0L
) {
    companion object {
        const val DEFAULT_LIVE_MODEL = "models/gemini-live-1"
        const val DEFAULT_FAST_MODEL = "gemini-3.8-flash"
        const val DEFAULT_VOICE_NAME = "Aoede"

        /** Nom tenu à jour par Google : modèle léger, rarement saturé, avec son propre quota. */
        const val BACKUP_FAST_MODEL = "gemini-flash-lite-latest"

        /** Modèles arrêtés ou sur le départ chez Google, encore présents dans d'anciennes installations. */
        private val RETIRED_MODEL_PREFIXES = listOf("gemini-1.5", "gemini-2.0", "gemini-2.5")

        fun isRetired(model: String): Boolean {
            val short = model.trim().removePrefix("models/").lowercase()
            return RETIRED_MODEL_PREFIXES.any { short.startsWith(it) }
        }

        val SUPPORTED_VOICES = listOf("Aoede", "Kore", "Puck", "Charon", "Fenrir")
    }
}

enum class QuickRewriteAction(val labelFr: String) {
    SHORTER("Plus court"),
    MORE_POLITE("Plus poli"),
    TO_PORTUGUESE("En portugais"),
    TO_FRENCH("En français")
}

data class UpdateCheckResult(
    val hasUpdate: Boolean,
    val latestVersion: String = "",
    val downloadUrl: String = "",
    val message: String
)

data class ApiKeyValidationResult(
    val isValid: Boolean,
    val detectedLiveModel: String = GeminiModelConfig.DEFAULT_LIVE_MODEL,
    val detectedFastModel: String = GeminiModelConfig.DEFAULT_FAST_MODEL,
    val message: String
)

enum class InsertionResult {
    INSERTED_DIRECTLY,
    INSERTED_VIA_PASTE,
    COPIED_ONLY,
    FAILED
}

enum class OverlayMode {
    HIDDEN,
    BUBBLE,
    HOLDING,
    EXPRESS_LISTENING,
    EXPRESS_PROCESSING,
    EXPRESS_UNDO
}

data class PermissionSnapshot(
    val hasMic: Boolean = false,
    val hasContacts: Boolean = false,
    val hasOverlay: Boolean = false,
    val hasAccessibility: Boolean = false,
    val hasNotifications: Boolean = false,
    val isBatteryUnrestricted: Boolean = false
) {
    val requiredReady: Boolean
        get() = hasMic && hasOverlay && hasAccessibility
}
