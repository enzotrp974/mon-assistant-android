package ch.monassistant.accessibility

import java.text.Normalizer

/**
 * Pure Kotlin filter excluding sensitive notifications, OTP/2FA verification codes
 * (contiguous or spaced/hyphenated like 123-456 / 123 456), and banking alerts
 * before they ever enter the in-memory notification buffer.
 */
object NotificationFilter {

    // Matches 4-8 contiguous digits OR grouped 2FA codes like "123 456", "123-456", "12 34 56", "1234-5678".
    private val otpCodeRegex = Regex(
        """(?<!\d)(?:\d{4,8}|\d{3}[\s-]\d{3}|\d{4}[\s-]\d{4}|\d{2}[\s-]\d{2}[\s-]\d{2})(?!\d)"""
    )

    private val sensitiveKeywordPatterns: List<Regex> = listOf(
        "code",
        "codigo",
        "otp",
        "2fa",
        "verification",
        "verificacao",
        "authentification",
        "autenticacao",
        "validation",
        "connexion",
        "securite",
        "seguranca",
        "mot de passe",
        "password",
        "passcode",
        "pin",
        "tan",
        "mtan",
        "twint",
        "ubs",
        "postfinance",
        "raiffeisen",
        "bcge",
        "banque",
        "banco",
        "carte bancaire",
        "cartao",
        "virement",
        "paiement",
        "ne le partagez",
        "ne partagez jamais",
        "nao partilhe",
        "do not share"
    ).map { kw ->
        Regex("""(?<![\p{L}\p{Nd}])${Regex.escape(kw)}(?![\p{L}\p{Nd}])""")
    }

    private val unconditionalSecretPatterns: List<Regex> = listOf(
        "mot de passe",
        "password",
        "passcode",
        "ne le partagez",
        "ne partagez jamais",
        "nao partilhe",
        "do not share"
    ).map { kw ->
        Regex("""(?<![\p{L}\p{Nd}])${Regex.escape(kw)}(?![\p{L}\p{Nd}])""")
    }

    private val bareOtpBodyRegex = Regex(
        """^(?:\d{4,8}|\d{3}[\s-]\d{3}|\d{4}[\s-]\d{4}|\d{2}[\s-]\d{2}[\s-]\d{2})$"""
    )

    fun shouldIgnoreNotification(
        packageName: String,
        sender: String,
        text: String
    ): Boolean {
        if (packageName.isBlank()) return true
        if (SensitiveAppGuard.isSensitivePackage(packageName)) return true

        val normalizedText = normalize(text)
        if (bareOtpBodyRegex.matches(normalizedText)) {
            return true
        }

        val combined = normalize("$sender $text")
        if (combined.isBlank()) return true

        if (unconditionalSecretPatterns.any { it.containsMatchIn(combined) }) {
            return true
        }

        val hasDigitCode = otpCodeRegex.containsMatchIn(combined)
        if (hasDigitCode && sensitiveKeywordPatterns.any { it.containsMatchIn(combined) }) {
            return true
        }
        return false
    }

    /** Même règle que pour les notifications, mais on garde le reste de la phrase. */
    fun maskCodes(line: String, replacement: String): String {
        val normalized = normalize(line)
        val looksSecret = bareOtpBodyRegex.matches(normalized) ||
            sensitiveKeywordPatterns.any { it.containsMatchIn(normalized) }
        return if (looksSecret) otpCodeRegex.replace(line, replacement) else line
    }

    private fun normalize(raw: String): String {
        val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .lowercase()
            .trim()
    }
}
