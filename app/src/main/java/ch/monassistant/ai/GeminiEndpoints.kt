package ch.monassistant.ai

import ch.monassistant.BuildConfig

/**
 * Adresses de l'API Gemini. La base vient de BuildConfig : toujours Google, sauf pour un APK de test
 * compilé exprès avec `-PgeminiBase=...` (faux serveur local, voir tools/faux-gemini).
 */
internal object GeminiEndpoints {
    private val base = BuildConfig.GEMINI_BASE.trimEnd('/')

    val models = "$base/v1beta/models"

    val live = base.replaceFirst("http", "ws") +
        "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

    fun generateContent(model: String): String =
        "$models/${model.trim().removePrefix("models/")}:generateContent"
}
