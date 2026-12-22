package ch.monassistant.ui

import ch.monassistant.core.model.DraftCheck
import ch.monassistant.core.model.DraftCheckStatus
import ch.monassistant.core.model.DraftLanguage
import ch.monassistant.core.model.DraftMessage

/** Où en est la relecture à deux d'un brouillon. */
enum class ReviewPhase {
    /** Rien d'automatique : il lit, touche les boutons, à son rythme. */
    OFF,

    /** Le message est lu en entier, micro fermé. */
    READING,

    /** L'assistant demande si c'est bon, micro fermé. */
    ASKING,

    /** Micro ouvert : « c'est bon », ou ce qu'il veut changer. */
    LISTENING,

    /** Il a dit que c'est bon : le texte part dans sa conversation, sans être envoyé. */
    PASTING
}

/** Ce que l'assistant dit autour du message. Phrases courtes : elles sont entendues, jamais lues. */
internal object ReviewSpeech {

    fun closingQuestion(draft: DraftMessage, language: DraftLanguage): String {
        val doubts = draft.checks.filter { it.status == DraftCheckStatus.TO_CONFIRM }
        val corrected = draft.checks.filter { it.status == DraftCheckStatus.CORRECTED }
        val notChecked = draft.checks.any { it.status == DraftCheckStatus.NOT_CHECKED }
        return if (language == DraftLanguage.PORTUGUESE) {
            buildList {
                if (corrected.isNotEmpty()) add("Corrigi ${corrected.joinToString(" e ") { it.label }}.")
                doubts.take(MAX_SPOKEN_DOUBTS).forEach { add("Tenho uma dúvida: ${spoken(it)}") }
                if (notChecked) add("Não consegui verificar os nomes na internet.")
                add(if (doubts.isEmpty()) "Queres mudar alguma coisa, ou está bom assim?" else "O que é que ponho?")
            }
        } else {
            buildList {
                if (corrected.isNotEmpty()) add("J'ai corrigé ${corrected.joinToString(" et ") { it.label }}.")
                doubts.take(MAX_SPOKEN_DOUBTS).forEach { add("J'ai un doute : ${spoken(it)}") }
                if (notChecked) add("Je n'ai pas pu vérifier les noms sur internet.")
                add(
                    if (doubts.isEmpty()) {
                        "Tu veux changer quelque chose, ou c'est bon comme ça ?"
                    } else {
                        "Dis-moi ce que je mets, ou dis « c'est bon »."
                    }
                )
            }
        }.joinToString(" ")
    }

    fun accepted(willPaste: Boolean, language: DraftLanguage): String = when {
        language == DraftLanguage.PORTUGUESE && willPaste -> "Perfeito, vou colar. Depois és tu que envias."
        language == DraftLanguage.PORTUGUESE -> "Perfeito, está copiado."
        willPaste -> "Parfait, je le colle. C'est toi qui l'envoies."
        else -> "Parfait, c'est copié."
    }

    private fun spoken(check: DraftCheck): String {
        val sentence = if (check.detail.isBlank()) check.label else "${check.label}, ${check.detail}"
        return if (sentence.last() in ".?!") sentence else "$sentence."
    }

    private const val MAX_SPOKEN_DOUBTS = 2
}
