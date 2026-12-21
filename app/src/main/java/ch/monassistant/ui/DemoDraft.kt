package ch.monassistant.ui

import ch.monassistant.core.model.DraftLanguage
import ch.monassistant.core.model.DraftMessage

/**
 * Exemple affiché depuis les Réglages Enzo pour voir la relecture Karaoké sans clé API.
 * Contenu inventé, jamais enregistré dans l'historique.
 */
internal val DEMO_DRAFT = DraftMessage(
    id = "demo-relecture-karaoke",
    subject = "Immeuble Henry-Moussard\u00A0: passage mardi matin",
    body = "Bonjour Madame,\n\n" +
        "Merci pour votre message. Je passerai mardi matin à 8\u00A0h\u00A030 à l'immeuble Henry-Moussard " +
        "pour contrôler la fuite au troisième étage.\n\n" +
        "Pouvez-vous prévenir les locataires que l'eau sera coupée pendant environ une heure\u00A0?\n\n" +
        "Je vous enverrai des photos dès que la réparation sera terminée.\n\n" +
        "Avec mes meilleures salutations",
    language = DraftLanguage.FRENCH
)
