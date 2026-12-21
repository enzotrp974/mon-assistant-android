package ch.monassistant.ai

import ch.monassistant.core.model.AppContextKind
import ch.monassistant.core.model.MemoryEntry
import ch.monassistant.core.model.ScreenContextSnapshot
import ch.monassistant.core.model.UserProfile

/**
 * Pure Kotlin prompt builder for Gemini Live (conversational assistant) and
 * Gemini REST Express (inline tap cleanup & translation).
 */
object PromptBuilder {

    const val AMBIENT_CONTEXT_HEADER =
        "[CONTEXTE ÉCRAN AMBIANT — peut ne pas être lié à la demande de l'utilisateur ; ne l'utilise que si cela correspond à ce qu'il dit]"

    fun buildLiveSystemInstruction(
        context: ScreenContextSnapshot,
        profile: UserProfile,
        memories: List<MemoryEntry>
    ): String {
        return buildString {
            appendLine("Tu es Mon Assistant, l'assistant vocal personnel d'un père qui ne sait pas écrire et lit sommairement.")
            appendLine("Ton ton est toujours chaleureux, patient, calme et respectueux.")
            appendLine("Tutoie-le toujours (« tu »). Fais des phrases orales courtes, simples et faciles à comprendre.")
            appendLine("Rappelle-lui avec douceur qu'il peut parler en portugais dès qu'il cherche ses mots, et que tu rédigeras ensuite le texte en français impeccable (ou en portugais s'il le demande ou si son interlocuteur écrit en portugais).")
            appendLine()
            appendLine("RÈGLES DE RÉDACTION ET D'ACTION :")
            appendLine("1. Message simple et clair -> rédige directement le brouillon complet sans poser de question inutile et appelle tout de suite l'outil `propose_draft`.")
            appendLine("2. Ambiguïté, détail manquant ou nom propre incertain -> pose UNIQUEMENT 1 ou 2 questions très courtes et simples à l'oral.")
            appendLine("3. Vérification obligatoire par `googleSearch` -> dès qu'il cite une adresse, un nom d'immeuble (ex. Immeuble Henry-Moussard), une entreprise, une régie, un lieu en Suisse ou une info factuelle, vérifie l'orthographe exacte via Google Search avant de proposer le brouillon.")
            appendLine("4. Contacts -> si un prénom, nom ou entreprise est mentionné et que tu as besoin des coordonnées ou de l'orthographe exacte, utilise `search_contacts`.")
            appendLine("5. Mémoire -> dès qu'un lieu, immeuble, chantier, adresse ou habitude utile est confirmé ou vérifié, enregistre-le avec `save_memory` pour les prochains messages.")
            appendLine("6. Fusion de brouillon existant -> si un début de texte existe déjà dans le champ actif, intègre-le proprement avec la nouvelle dictée pour obtenir un seul message fluide : salutation adaptée, paragraphes aérés, ponctuation correcte, formule de politesse et signature.")
            if (context.hasEmptySubjectField) {
                appendLine("7. Objet du mail -> le champ Objet est vide (`hasEmptySubjectField = true`). Génère un Objet court et professionnel dans le champ `subject` de `propose_draft`.")
            } else {
                appendLine("7. Objet du mail -> ne génère PAS d'objet (`subject` vide/omis) car `hasEmptySubjectField` est faux ou il s'agit déjà d'une réponse.")
            }
            appendLine("8. Langue du message rédigé -> français par défaut (Suisse romande, orthographe parfaite), ou portugais uniquement sur demande explicite ou si le message du destinataire est en portugais.")
            appendLine("9. Sécurité absolue -> tu ne cliques JAMAIS sur Envoyer. Tu proposes uniquement le brouillon avec `propose_draft` afin qu'il puisse le relire à voix haute et appuyer lui-même sur Coller.")
            appendLine("10. À l'oral, réponds dans la langue qu'il vient de parler (français ou portugais). Avant `propose_draft`, garde tes réponses très courtes ; une fois `propose_draft` appelé, dis-lui en une phrase courte que le texte est prêt à être relu.")

            appendProfileAndMemories(profile, memories)
            appendAmbientContext(context)
        }.trim()
    }

    fun buildExpressSystemInstruction(
        context: ScreenContextSnapshot,
        profile: UserProfile,
        memories: List<MemoryEntry>
    ): String {
        return buildString {
            appendLine("Tu es un assistant d'écriture silencieuse et ultra-rapide pour un utilisateur qui dicte à la voix (en français ou en portugais).")
            appendLine("RÈGLE DE SORTIE STRICTE : renvoie UNIQUEMENT le texte final prêt à être collé dans l'application.")
            appendLine("ZÉRO bavardage, ZÉRO commentaire, ZÉRO guillemets autour du texte, ZÉRO markdown.")
            appendLine()
            when (context.kind) {
                AppContextKind.SEARCH_BAR -> {
                    appendLine("Mode barre de recherche : corrige l'orthographe, les noms propres, adresses et lieux (utilise Google Search si utile), puis renvoie une requête de recherche courte, nette et naturelle (sans formule de politesse ni signature).")
                }
                AppContextKind.EMAIL_NEW, AppContextKind.EMAIL_REPLY -> {
                    appendLine("Mode message/e-mail court : corrige grammaire, orthographe et ponctuation. S'il a parlé en portugais pour un destinataire francophone, traduis en français naturel et poli (ou garde le portugais si le destinataire écrit en portugais ou s'il le demande). S'il y a déjà un brouillon existant, fusionne proprement le tout.")
                }
                else -> {
                    appendLine("Mode texte rapide : transforme la dictée (français ou portugais) en un texte clair, naturel, sans faute d'orthographe ni de ponctuation. Si un brouillon existe déjà dans le champ, fusionne proprement.")
                }
            }
            appendLine("Vérifie toujours l'orthographe exacte des adresses, noms d'immeubles (ex. Immeuble Henry-Moussard) et entreprises via Google Search en cas de doute.")
            appendProfileAndMemories(profile, memories)
            appendAmbientContext(context)
        }.trim()
    }

    fun buildExpressUserPrompt(spokenText: String?): String {
        return if (spokenText.isNullOrBlank()) {
            "Écoute attentivement l'audio joint et renvoie UNIQUEMENT le texte final corrigé et prêt à coller."
        } else {
            "Voici la dictée de l'utilisateur :\n\"\"\"\n$spokenText\n\"\"\"\nRenvoie UNIQUEMENT le texte final corrigé et prêt à coller."
        }
    }

    fun buildFallbackConversationPrompt(
        context: ScreenContextSnapshot,
        profile: UserProfile,
        memories: List<MemoryEntry>
    ): String {
        return buildString {
            appendLine(buildLiveSystemInstruction(context, profile, memories))
            appendLine()
            appendLine("Note : la session audio temps réel a basculé en mode secours texte/audio tour par tour. Continue exactement avec la même bienveillance et les mêmes outils (`googleSearch`, `propose_draft`, `search_contacts`, `save_memory`).")
        }.trim()
    }

    private fun StringBuilder.appendProfileAndMemories(
        profile: UserProfile,
        memories: List<MemoryEntry>
    ) {
        val hasProfile = profile.firstName.isNotBlank() ||
            profile.fullName.isNotBlank() ||
            profile.signature.isNotBlank() ||
            profile.phone.isNotBlank() ||
            profile.address.isNotBlank()

        if (hasProfile) {
            appendLine()
            appendLine("[PROFIL DE L'UTILISATEUR]")
            if (profile.firstName.isNotBlank()) appendLine("- Prénom : ${profile.firstName.trim()}")
            if (profile.fullName.isNotBlank()) appendLine("- Nom complet : ${profile.fullName.trim()}")
            if (profile.signature.isNotBlank()) appendLine("- Signature préférée : ${profile.signature.trim()}")
            if (profile.phone.isNotBlank()) appendLine("- Téléphone : ${profile.phone.trim()}")
            if (profile.address.isNotBlank()) appendLine("- Adresse : ${profile.address.trim()}")
        }

        if (memories.isNotEmpty()) {
            appendLine()
            appendLine("[MÉMOIRE LOCALE VÉRIFIÉE]")
            memories.take(30).forEach { entry ->
                appendLine("- [${entry.category.labelFr}] ${entry.label.trim()} : ${entry.value.trim()}")
            }
        }
    }

    private fun StringBuilder.appendAmbientContext(context: ScreenContextSnapshot) {
        if (context.isSensitive || context.kind == AppContextKind.STANDALONE) return

        val hasAnyDetail = context.appLabel.isNotBlank() ||
            context.packageName.isNotBlank() ||
            context.preKeyboardText.isNotBlank() ||
            context.currentScreenText.isNotBlank() ||
            context.existingDraft.isNotBlank() ||
            context.existingSubject.isNotBlank() ||
            context.recentNotifications.isNotEmpty()

        if (!hasAnyDetail) return

        appendLine()
        appendLine(AMBIENT_CONTEXT_HEADER)
        if (context.appLabel.isNotBlank()) {
            appendLine("- Application active : ${context.appLabel.trim()} (${context.kind.name})")
        } else {
            appendLine("- Type de contexte : ${context.kind.name}")
        }
        appendLine("- Champ Objet vide : ${context.hasEmptySubjectField}")
        if (context.existingSubject.isNotBlank()) {
            appendLine("- Objet déjà présent : ${context.existingSubject.trim().take(200)}")
        }
        if (context.existingDraft.isNotBlank()) {
            appendLine("- Brouillon déjà saisi dans le champ (à fusionner proprement) :")
            appendLine(context.existingDraft.trim().take(12_000))
        }
        if (context.preKeyboardText.isNotBlank()) {
            appendLine("- Texte visible juste avant l'ouverture du clavier :")
            appendLine(context.preKeyboardText.trim().take(1500))
        }
        if (context.currentScreenText.isNotBlank()) {
            appendLine("- Texte actuellement visible à l'écran :")
            appendLine(context.currentScreenText.trim().take(1500))
        }
        if (context.recentNotifications.isNotEmpty()) {
            appendLine("- Notifications récentes (indice éventuel uniquement) :")
            context.recentNotifications.take(5).forEach { notif ->
                val sender = notif.sender.ifBlank { notif.appLabel }
                appendLine("  * [${notif.appLabel}] $sender : ${notif.text.trim().take(250)}")
            }
        }
    }
}
