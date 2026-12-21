package ch.monassistant.accessibility

import ch.monassistant.core.model.PinnedInsertionTarget
import ch.monassistant.core.runtime.MonAssistantRuntime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CouncilRemediationGuardsTest {

    @Test
    fun `NotificationFilter blocks OTP 2FA codes and banking alerts while keeping normal messages`() {
        assertTrue(
            NotificationFilter.shouldIgnoreNotification(
                packageName = "com.google.android.apps.messaging",
                sender = "UBS",
                text = "Votre code de vérification UBS est 482910. Ne le partagez jamais."
            )
        )
        assertTrue(
            NotificationFilter.shouldIgnoreNotification(
                packageName = "com.samsung.android.messaging",
                sender = "SMS",
                text = "Código de verificação: 993142"
            )
        )
        assertTrue(
            NotificationFilter.shouldIgnoreNotification(
                packageName = "ch.twint.payment",
                sender = "TWINT",
                text = "Paiement reçu 40 CHF"
            )
        )
        assertFalse(
            NotificationFilter.shouldIgnoreNotification(
                packageName = "com.whatsapp",
                sender = "Paulo",
                text = "Salut, on se retrouve devant l'immeuble Henry-Moussard à 8h30 ?"
            )
        )
    }

    @Test
    fun `InsertionGuard rejects target mismatch when user switches app or conversation`() {
        val pinned = PinnedInsertionTarget(
            packageName = "com.whatsapp",
            fieldViewId = "com.whatsapp:id/entry",
            initialDraftText = "Bonjour",
            windowFingerprint = "Paulo"
        )

        assertTrue(
            InsertionGuard.isPinnedTargetStillValid(
                pinned = pinned,
                currentPackage = "com.whatsapp",
                currentFieldViewId = "com.whatsapp:id/entry",
                currentFieldText = "Bonjour",
                currentWindowFingerprint = "Paulo"
            )
        )
        // Switched app
        assertFalse(
            InsertionGuard.isPinnedTargetStillValid(
                pinned = pinned,
                currentPackage = "com.google.android.gm",
                currentFieldViewId = "com.whatsapp:id/entry",
                currentFieldText = "Bonjour",
                currentWindowFingerprint = "Paulo"
            )
        )
        // Switched WhatsApp chat (different header fingerprint)
        assertFalse(
            InsertionGuard.isPinnedTargetStillValid(
                pinned = pinned,
                currentPackage = "com.whatsapp",
                currentFieldViewId = "com.whatsapp:id/entry",
                currentFieldText = "Bonjour",
                currentWindowFingerprint = "Régie Immo"
            )
        )
        // User manually typed something else while waiting
        assertFalse(
            InsertionGuard.isPinnedTargetStillValid(
                pinned = pinned,
                currentPackage = "com.whatsapp",
                currentFieldViewId = "com.whatsapp:id/entry",
                currentFieldText = "Finalement j'annule",
                currentWindowFingerprint = "Paulo"
            )
        )
    }

    @Test
    fun `InsertionGuard canSafelyUndo only allows undo when exact inserted text is still present`() {
        assertTrue(
            InsertionGuard.canSafelyUndo(
                recordPackage = "com.whatsapp",
                currentPackage = "com.whatsapp",
                insertedText = "J'arrive dans 10 minutes.",
                currentFieldText = "J'arrive dans 10 minutes."
            )
        )
        assertFalse(
            InsertionGuard.canSafelyUndo(
                recordPackage = "com.whatsapp",
                currentPackage = "com.whatsapp",
                insertedText = "J'arrive dans 10 minutes.",
                currentFieldText = "Texte modifié manuellement"
            )
        )
        assertFalse(
            InsertionGuard.canSafelyUndo(
                recordPackage = "com.whatsapp",
                currentPackage = "com.google.android.gm",
                insertedText = "J'arrive dans 10 minutes.",
                currentFieldText = "J'arrive dans 10 minutes."
            )
        )
    }

    @Test
    fun `InsertionGuard appends instead of clobbering very long existing drafts`() {
        val longDraft = "A".repeat(InsertionGuard.LONG_DRAFT_THRESHOLD_CHARS + 50)
        val result = InsertionGuard.resolveFinalTextToInsert(longDraft, "Merci beaucoup, cordialement.")
        assertTrue(result.startsWith(longDraft))
        assertTrue(result.endsWith("Merci beaucoup, cordialement."))

        assertEquals(
            "Bonjour Madame, merci.",
            InsertionGuard.resolveFinalTextToInsert("bonjour madame", "Bonjour Madame, merci.")
        )
    }

    @Test
    fun `Internal launch token is single-use and rejects untrusted external callers`() {
        assertFalse(MonAssistantRuntime.consumeInternalLaunchToken(null))
        assertFalse(MonAssistantRuntime.consumeInternalLaunchToken("forged-external-token"))

        val token = MonAssistantRuntime.issueInternalLaunchToken(
            PinnedInsertionTarget(packageName = "com.whatsapp")
        )
        assertTrue(MonAssistantRuntime.consumeInternalLaunchToken(token))
        // Second consumption must fail (single-use nonce)
        assertFalse(MonAssistantRuntime.consumeInternalLaunchToken(token))
        assertEquals("com.whatsapp", MonAssistantRuntime.consumePendingPinnedTarget()?.packageName)
        assertEquals(null, MonAssistantRuntime.consumePendingPinnedTarget())
    }
}
