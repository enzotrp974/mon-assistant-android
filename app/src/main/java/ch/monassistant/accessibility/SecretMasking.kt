package ch.monassistant.accessibility

/** Codes reçus par SMS, mots de passe et IBAN visibles à l'écran : ils ne partent jamais vers Gemini. */
internal object SecretMasking {

    private const val HIDDEN = "[masqué]"
    private val iban = Regex("(?i)(?<![A-Z0-9])[A-Z]{2}\\d{2}(?:\\s?[A-Z0-9]{4}){3,7}(?:\\s?[A-Z0-9]{1,3})?(?![A-Z0-9])")
    private val cardNumber = Regex("(?<!\\d)\\d{4}(?:[\\s-]?\\d{4}){3}(?!\\d)")
    private val afterPassword = Regex("(?iu)(mot de passe|password|passcode|palavra-passe|senha)(\\s*(?:est|is|é)?\\s*[:=]?\\s*)\\S+")

    fun mask(text: String): String {
        if (text.isBlank()) return text
        val withoutAccounts = cardNumber.replace(iban.replace(text, HIDDEN), HIDDEN)
        return withoutAccounts.lines().joinToString("\n") { line ->
            val withoutPassword = afterPassword.replace(line) { "${it.groupValues[1]}${it.groupValues[2]}$HIDDEN" }
            NotificationFilter.maskCodes(withoutPassword, HIDDEN)
        }
    }
}
