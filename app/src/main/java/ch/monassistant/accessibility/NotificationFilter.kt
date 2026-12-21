package ch.monassistant.accessibility

import java.text.Normalizer

/**
 * Pure Kotlin filter excluding sensitive notifications, OTP/2FA verification codes,
 * and banking alerts before they ever enter the in-memory notification buffer.
 */
object NotificationFilter {

    private val otpCodeRegex = Regex("""(?<!\d)\d{4,8}(?!\d)""")

    private val sensitiveKeywords = listOf(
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
    )

    fun shouldIgnoreNotification(
        packageName: String,
        sender: String,
        text: String
    ): Boolean {
        if (packageName.isBlank()) return true
        if (SensitiveAppGuard.isSensitivePackage(packageName)) return true

        val combined = normalize("$sender $text")
        if (combined.isBlank()) return true

        val hasDigitCode = otpCodeRegex.containsMatchIn(combined)
        val hasSensitiveKeyword = sensitiveKeywords.any { keyword -> combined.contains(keyword) }

        // Block any 4-8 digit OTP/PIN/2FA code alongside a security/code keyword,
        // or explicit "do not share" / password / banking alert phrasing.
        if (hasDigitCode && hasSensitiveKeyword) return true
        if (combined.contains("mot de passe") ||
            combined.contains("password") ||
            combined.contains("passcode") ||
            combined.contains("ne le partagez") ||
            combined.contains("ne partagez jamais") ||
            combined.contains("nao partilhe") ||
            combined.contains("do not share")
        ) {
            return true
        }
        return false
    }

    private fun normalize(raw: String): String {
        val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .lowercase()
            .trim()
    }
}
