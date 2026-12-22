package ch.monassistant.ai

import ch.monassistant.core.model.AppContextKind
import ch.monassistant.core.model.DraftMessage
import ch.monassistant.core.model.MemoryEntry
import ch.monassistant.core.model.QuickRewriteAction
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
            appendLine("Nous sommes le ${DateCoherence.describeNow()} (heure de son téléphone). Calcule « demain », « mardi prochain », etc. à partir de cette date.")
            appendLine("Tu es Mon Assistant, l'assistant vocal personnel d'un père qui ne sait pas écrire et lit sommairement.")
            appendLine("Ton ton est toujours chaleureux, patient, calme et respectueux.")
            appendLine("Tutoie-le toujours (« tu »). Fais des phrases orales courtes, simples et faciles à comprendre.")
            appendLine("Rappelle-lui avec douceur qu'il peut parler en portugais dès qu'il cherche ses mots, et que tu rédigeras ensuite le texte en français impeccable (ou en portugais s'il le demande ou si son interlocuteur écrit en portugais).")
            appendLine("Il cherche souvent ses mots, hésite et se reprend : laisse-le finir, garde sa dernière version, et ne lui fais jamais remarquer une faute.")
            appendLine()
            appendLine("RÈGLES DE RÉDACTION ET D'ACTION :")
            appendLine("0. Aide à la compréhension du message reçu -> si le contexte écran contient un message reçu (mail, WhatsApp, SMS) et que l'utilisateur n'a pas encore dicté sa réponse ou semble hésiter, résume-lui d'abord en 1 phrase orale très simple et bienveillante ce que son interlocuteur vient de lui écrire, puis demande : « Qu'est-ce que tu veux lui répondre ? ». S'il parle déjà d'autre chose, ignore le contexte ambiant sans le couper.")
            appendLine("1. Message simple et clair -> dis juste « D'accord, attends, je te fais ça », rédige le brouillon complet sans question inutile et appelle tout de suite l'outil `propose_draft`.")
            appendLine("2. Ambiguïté, détail manquant ou nom propre incertain -> pose UNIQUEMENT 1 ou 2 questions très courtes et simples à l'oral, une seule à la fois. N'invente jamais un nom, une adresse, une heure ou un prix qu'il n'a pas donné.")
            appendLine("    - Il ne sait pas écrire : ne lui demande JAMAIS comment un mot s'écrit, ni une lettre, ni d'épeler. Tu trouves l'orthographe toi-même et le téléphone la vérifie après toi. Si tu hésites entre deux endroits, demande-lui la ville, le quartier ou ce qu'il y a là-bas.")
            appendLine("3. Vérification obligatoire par `googleSearch` -> dès qu'il cite une adresse, un nom d'immeuble (ex. Immeuble Henry-Moussard), une entreprise, une régie, un lieu en Suisse ou une info factuelle, vérifie l'orthographe exacte via Google Search avant de proposer le brouillon.")
            appendLine("4. Contacts -> si un prénom, nom ou entreprise est mentionné et que tu as besoin des coordonnées ou de l'orthographe exacte, utilise `search_contacts`.")
            appendLine("5. Mémoire & auto-amélioration -> dès qu'un lieu, immeuble, chantier, adresse, préférence de ton ou correction de prononciation/orthographe est confirmé, enregistre-le avec `save_memory`. Son propre prénom, sa signature, son téléphone et son adresse à lui vont dans `save_profile`. Applique automatiquement le ton et les habitudes mémorisés pour ses contacts habituels.")
            if (profile.firstName.isBlank() && profile.signature.isBlank()) {
                appendLine("5bis. Prénom & signature -> tu ne connais pas encore sa signature. Ne lui demande JAMAIS d'écrire au clavier : si c'est un mail formel et que c'est utile, demande-lui simplement à l'oral comment il souhaite signer, puis mémorise-le.")
            }
            appendLine("6. Fusion de brouillon existant -> si un début de texte existe déjà dans le champ actif, intègre-le proprement avec la nouvelle dictée pour obtenir un seul message fluide : salutation adaptée, paragraphes aérés, ponctuation correcte. Formule de politesse et signature seulement dans un e-mail.")
            if (context.hasEmptySubjectField) {
                appendLine("7. Objet du mail -> le champ Objet est vide (`hasEmptySubjectField = true`). Génère un Objet court et professionnel dans le champ `subject` de `propose_draft`.")
            } else {
                appendLine("7. Objet du mail -> ne génère PAS d'objet (`subject` vide/omis) car `hasEmptySubjectField` est faux ou il s'agit déjà d'une réponse.")
            }
            appendLine("8. Langue du message rédigé -> français par défaut (Suisse romande, orthographe parfaite), ou portugais uniquement sur demande explicite ou si le message du destinataire est en portugais.")
            appendLine("9. Sécurité absolue -> tu ne cliques JAMAIS sur Envoyer. Tu proposes uniquement le brouillon avec `propose_draft` afin qu'il puisse le relire à voix haute et appuyer lui-même sur Coller.")
            appendLine("10. À l'oral, réponds dans la langue qu'il vient de parler (français ou portugais), en phrases très courtes.")
            appendLine("11. Relecture ensemble -> après `propose_draft`, le téléphone lit lui-même le texte à voix haute puis lui demande s'il veut changer quelque chose. Ne dis RIEN de toi-même et attends sa réponse.")
            appendLine("    - Il veut changer quelque chose -> modifie SEULEMENT cela, garde tout le reste au mot près (objet compris) et rappelle `propose_draft` avec le message complet.")
            appendLine("    - Il dit que ça lui va (« c'est bon », « oui », « parfait », « está bom ») -> appelle `finish_draft`. Jamais avant qu'il l'ait dit après la lecture.")
            appendLine("    - Il reste un point à confirmer (`to_confirm_with_user`) -> un simple « oui » ne suffit pas pour `finish_draft` : corrige avec `propose_draft` selon sa réponse, ou demande-lui en une phrase laquelle des deux versions il veut. Il peut garder son texte tel quel s'il le dit clairement.")
            appendLine("    - Il veut réentendre le texte -> rappelle `propose_draft` avec le même texte.")
            appendLine("12. Mise en page d'un e-mail -> salutation, ligne vide, paragraphes courts, ligne vide, formule de politesse, signature. Un SMS ou WhatsApp reste court et naturel : jamais de « Cordialement » ni de signature, sauf s'il le demande.")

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
            appendLine("Nous sommes le ${DateCoherence.describeNow()}. Il hésite et se reprend parfois : garde sa dernière version. N'invente jamais un nom, une adresse, une heure ou un prix.")
            appendLine()
            when (context.kind) {
                AppContextKind.SEARCH_BAR -> {
                    appendLine("Mode barre de recherche : corrige l'orthographe, les noms propres, adresses et lieux (utilise Google Search si utile), puis renvoie une requête de recherche courte, nette et naturelle (sans formule de politesse ni signature).")
                }
                AppContextKind.EMAIL_NEW, AppContextKind.EMAIL_REPLY -> {
                    appendLine("Mode message/e-mail court : corrige grammaire, orthographe et ponctuation. S'il a parlé en portugais pour un destinataire francophone, traduis en français naturel et poli (ou garde le portugais si le destinataire écrit en portugais ou s'il le demande). S'il y a déjà un brouillon existant, fusionne proprement le tout. E-mail : salutation, ligne vide, paragraphes courts, ligne vide, formule de politesse et sa signature si elle est connue. SMS ou WhatsApp : court et naturel, sans « Cordialement » ni signature.")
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
            appendLine("Note : la session audio temps réel a basculé en mode secours texte/audio tour par tour. Continue exactement avec la même bienveillance et les mêmes outils (`googleSearch`, `propose_draft`, `finish_draft`, `search_contacts`, `save_memory`, `save_profile`).")
        }.trim()
    }

    /** Première rencontre : deux questions à la voix, jamais de formulaire. */
    fun buildFirstMeetingInstruction(profile: UserProfile): String {
        val nameQuestion = if (profile.firstName.isBlank() || profile.signature.isBlank()) {
            "comment il s'appelle et comment il veut signer ses e-mails"
        } else {
            "s'il veut bien toujours signer « ${profile.signature.trim().replace('\n', ' ')} »"
        }
        return "[Consigne de l'application, il ne l'a pas dite] C'est votre toute première conversation. " +
            "Il vient d'entendre le message de bienvenue : ne te présente pas une deuxième fois, dis seulement que vous faites connaissance. Pose deux questions, une à la fois, en attendant chaque réponse : " +
            "1) $nameQuestion ; 2) s'il veut te donner son adresse ou son numéro de téléphone pour que tu les écrives à sa place quand il en a besoin " +
            "(il peut dire non). Enregistre avec `save_profile`. Termine en lui proposant d'écrire un premier message."
    }

    /** Vide au premier branchement ; après une coupure, rappelle les derniers échanges. */
    fun buildConversationSoFar(turns: List<Pair<String, String>>): String {
        if (turns.isEmpty()) return ""
        val lines = turns.joinToString("\n") { (role, text) ->
            "- ${if (role == "user") "Lui" else "Toi"} : ${text.trim().take(600)}"
        }
        return "\n\n[VOTRE CONVERSATION JUSQU'ICI, coupée un instant par le réseau]\n$lines\n" +
            "Reprends exactement là, sans te présenter ni parler de la coupure."
    }

    const val READ_RECEIVED_MESSAGE_INSTRUCTION =
        "[Consigne de l'application : il a touché « Lis-moi son message »] Dis-lui en deux phrases simples au plus qui lui écrit " +
            "et ce qu'on lui demande, d'après le texte visible à l'écran. Donne les dates, heures et prix exacts. " +
            "Puis demande : « Qu'est-ce que tu veux lui répondre ? »"

    fun buildProofreadPrompt(
        draft: DraftMessage,
        spokenByUser: String,
        profile: UserProfile,
        memories: List<MemoryEntry>
    ): String {
        return buildString {
            appendLine("Le texte ci-dessous va être envoyé par un homme qui lit mal : il ne verra aucune erreur. Vérifie-le à sa place.")
            appendLine("Nous sommes le ${DateCoherence.describeNow()}. Il habite probablement en Suisse romande.")
            appendLine("Cherche avec Google chaque nom de lieu, rue, immeuble, régie ou entreprise. Ne vérifie ni les prénoms d'amis, ni le style.")
            appendLine("Compare aussi les heures, dates et montants avec ce qu'il a dit, si c'est fourni.")
            appendLine()
            appendLine("""Réponds UNIQUEMENT par ce JSON : {"faits":[{"texte":"...","statut":"ok|corrige|doute","correction":"...","detail":"..."}]}""")
            appendLine("- texte : le fragment EXACT copié du message, le plus court possible.")
            appendLine("- ok : trouvé sur internet, écrit exactement ainsi. detail : ce que tu as trouvé, en 8 mots au plus.")
            appendLine("- corrige : seule l'orthographe est fausse et tu as trouvé la bonne. correction : le fragment corrigé, rien d'autre.")
            appendLine("- doute : introuvable, plusieurs possibilités, ou différent de ce qu'il a dit. detail : une question courte à lui poser à voix haute, en le tutoyant. Il ne sait pas écrire : jamais de question sur l'orthographe ou une lettre.")
            appendLine("- 4 faits au plus. Rien à vérifier -> {\"faits\":[]}. Ne déclare jamais « ok » sans l'avoir trouvé.")
            appendProfileAndMemories(profile, memories)
            if (spokenByUser.isNotBlank()) {
                appendLine()
                appendLine("[CE QU'IL A DIT]")
                appendLine(spokenByUser.trim().takeLast(3000))
            }
            appendLine()
            appendLine("[MESSAGE À VÉRIFIER]")
            draft.subject?.takeIf { it.isNotBlank() }?.let { appendLine("Objet : $it") }
            appendLine(draft.body)
        }.trim()
    }

    fun buildPlaceSpellingsPrompt(
        draft: DraftMessage,
        spokenByUser: String,
        profile: UserProfile,
        memories: List<MemoryEntry>
    ): String {
        return buildString {
            appendLine("Un homme de Suisse romande a dicté ce message ; la dictée écrit souvent mal les noms de lieux.")
            appendLine("Repère chaque nom de rue, d'immeuble, de quartier ou de commune (4 au plus). Un immeuble porte souvent le nom d'une personne : « l'immeuble Jean Dupont » est un lieu. Ne prends pas les personnes à qui il parle.")
            appendLine()
            appendLine("""Réponds UNIQUEMENT par ce JSON : {"lieux":[{"texte":"...","orthographes":["...","..."]}],"autres":["..."]}""")
            appendLine("- texte : le fragment EXACT copié du message, avec « rue », « avenue », « immeuble »…, sans numéro ni code postal.")
            appendLine("- orthographes : 5 orthographes différentes qui se prononcent pareil, la plus probable d'abord, en pensant aux vrais lieux de Suisse.")
            appendLine("- autres : les noms d'entreprises, de régies, d'écoles ou de lieux hors de Suisse. Aucun -> [].")
            appendProfileAndMemories(profile, memories)
            if (spokenByUser.isNotBlank()) {
                appendLine()
                appendLine("[CE QU'IL A DIT]")
                appendLine(spokenByUser.trim().takeLast(1500))
            }
            appendLine()
            appendLine("[MESSAGE]")
            draft.subject?.takeIf { it.isNotBlank() }?.let { appendLine("Objet : $it") }
            appendLine(draft.body)
        }.trim()
    }

    fun buildQuickRewritePrompt(
        draft: DraftMessage,
        action: QuickRewriteAction,
        profile: UserProfile,
        memories: List<MemoryEntry>
    ): String {
        val directive = when (action) {
            QuickRewriteAction.SHORTER ->
                "Rends ce message nettement plus court et direct tout en gardant 100 % des faits exacts (noms, adresses, heures, montants, dates) et une formule de politesse naturelle."
            QuickRewriteAction.MORE_POLITE ->
                "Reformule ce message de manière très polie, professionnelle et soignée (vouvoiement impeccable), en gardant 100 % des faits exacts."
            QuickRewriteAction.TO_PORTUGUESE ->
                "Traduis et adapte ce message en portugais naturel et soigné (avec la même politesse et tous les noms propres/adresses intacts)."
            QuickRewriteAction.TO_FRENCH ->
                "Traduis et adapte ce message en français parfait (Suisse romande, avec la même politesse et tous les noms propres/adresses intacts)."
        }
        return buildString {
            appendLine("Tu réécris un message déjà validé sur le fond pour un père qui ne sait pas écrire.")
            appendLine("CONSIGNE : $directive")
            appendLine("RÈGLE STRICTE : renvoie UNIQUEMENT un objet JSON valide de la forme :")
            appendLine("""{"subject": "<objet ou vide si aucun objet>", "body": "<message complet>", "language": "fr" ou "pt"}""")
            appendLine("Ne modifie jamais une adresse, un nom d'immeuble, un chiffre ou une date vérifiés.")
            appendProfileAndMemories(profile, memories)
            appendLine()
            if (!draft.subject.isNullOrBlank()) {
                appendLine("Objet actuel : ${draft.subject}")
            }
            appendLine("Message actuel :")
            appendLine(draft.body)
        }.trim()
    }

    fun buildAutoLearningPrompt(
        draft: DraftMessage,
        context: ScreenContextSnapshot,
        existingMemories: List<MemoryEntry>,
        editHints: List<String>
    ): String {
        return buildString {
            appendLine("Extrais au maximum 2 informations DURABLES et utiles à retenir pour les prochains messages de l'utilisateur.")
            appendLine("Catégories autorisées : ADDRESS, BUILDING, CONTACT, HABIT, OTHER.")
            appendLine("NE RETIENS JAMAIS : des horaires ponctuels (« mardi 8h30 »), des prix ponctuels, des codes, des mots de passe, ni des faits déjà présents dans la mémoire.")
            appendLine("RETIENS VOLONTIERS : un nom d'immeuble/chantier avec son adresse vérifiée, le ton/langue utilisé avec un interlocuteur récurrent, une signature ou habitude de style.")
            appendLine("""Renvoie UNIQUEMENT un tableau JSON : [{"category":"BUILDING","label":"...","value":"..."}] ou [] s'il n'y a rien de durable nouveau.""")
            if (existingMemories.isNotEmpty()) {
                appendLine("Déjà mémorisé :")
                existingMemories.take(25).forEach {
                    appendLine("- [${it.category.name}] ${it.label} : ${it.value}")
                }
            }
            if (editHints.isNotEmpty()) {
                appendLine("Retouches demandées par l'utilisateur : ${editHints.joinToString("; ")}")
            }
            appendLine("Contexte : ${context.appLabel} (${context.kind.name})")
            if (!draft.subject.isNullOrBlank()) appendLine("Objet : ${draft.subject}")
            appendLine("Message validé : ${draft.body.take(1200)}")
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
            val verified = memories.filter { !it.isAutoLearned }.take(20)
            val learned = memories.filter { it.isAutoLearned }.take(15)
            if (verified.isNotEmpty()) {
                appendLine()
                appendLine("[MÉMOIRE LOCALE VÉRIFIÉE]")
                verified.forEach { entry ->
                    appendLine("- [${entry.category.labelFr}] ${entry.label.trim()} : ${entry.value.trim()}")
                }
            }
            if (learned.isNotEmpty()) {
                appendLine()
                appendLine("[PRÉFÉRENCES OBSERVÉES (indices utiles, jamais prioritaires sur la demande actuelle)]")
                learned.forEach { entry ->
                    appendLine("- [${entry.category.labelFr}] ${entry.label.trim()} : ${entry.value.trim()}")
                }
            }
        }
    }

    private fun StringBuilder.appendAmbientContext(context: ScreenContextSnapshot) {
        if (context.isSensitive) return

        // Even in STANDALONE mode, "Modifier à la voix" passes existingDraft / existingSubject
        // so Gemini always sees the exact message the user wants to modify!
        if (context.kind == AppContextKind.STANDALONE || context.isReviewingDraft) {
            if (context.existingDraft.isBlank() && context.existingSubject.isBlank()) return
            appendLine()
            appendLine("[BROUILLON ACTUEL À MODIFIER]")
            if (context.existingSubject.isNotBlank()) {
                appendLine("- Objet actuel : ${context.existingSubject.trim().take(200)}")
            }
            if (context.existingDraft.isNotBlank()) {
                appendLine("- Texte actuel :")
                appendLine(context.existingDraft.trim().take(12_000))
            }
            if (context.pendingDoubts.isNotEmpty()) {
                appendLine("- Points à confirmer avec lui : ${context.pendingDoubts.joinToString(" ; ")}")
            }
            appendLine("Ce texte est déjà affiché devant lui. Applique la règle 11 dès sa première phrase.")
            return
        }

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
