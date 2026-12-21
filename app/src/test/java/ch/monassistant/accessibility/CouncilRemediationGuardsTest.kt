package ch.monassistant.accessibility

import ch.monassistant.core.model.PinnedInsertionTarget
import ch.monassistant.core.runtime.MonAssistantRuntime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CouncilRemediationGuardsTest {

    @Test
    fun `NotificationFilter blocks contiguous and spaced or hyphenated OTP codes without false positives`() {
        assertTrue(
            NotificationFilter.shouldIgnoreNotification(
                packageName = "com.google.android.apps.messaging",
                sender = "UBS",
                text = "Votre code de vérification UBS est 482910. Ne le partagez jamais."
            )
        )
        assertTrue(
            NotificationFilter.shouldIgnoreNotification(
                packageName = "com.whatsapp",
                sender = "WhatsApp",
                text = "Votre code de connexion est 123-456"
            )
        )
        assertTrue(
            NotificationFilter.shouldIgnoreNotification(
                packageName = "com.samsung.android.messaging",
                sender = "SMS",
                text = "Votre code de connexion est 123 456"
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
        // Must NOT false-positive on "Important" (contains substring "tan") + postal code 1202!
        assertFalse(
            NotificationFilter.shouldIgnoreNotification(
                packageName = "com.google.android.gm",
                sender = "Régie",
                text = "Important : livraison chantier 1202 Genève demain matin"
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
    fun `InsertionGuard rejects target mismatch including empty-to-typed draft and missing fingerprint`() {
        val pinned = PinnedInsertionTarget(
            packageName = "com.whatsapp",
            fieldViewId = "com.whatsapp:id/entry",
            initialDraftText = "",
            windowFingerprint = "Paulo"
        )

        assertTrue(
            InsertionGuard.isPinnedTargetStillValid(
                pinned = pinned,
                currentPackage = "com.whatsapp",
                currentFieldViewId = "com.whatsapp:id/entry",
                currentFieldText = "",
                currentWindowFingerprint = "Paulo"
            )
        )
        // Null pinned target rejected
        assertFalse(
            InsertionGuard.isPinnedTargetStillValid(
                pinned = null,
                currentPackage = "com.whatsapp",
                currentFieldViewId = "com.whatsapp:id/entry",
                currentFieldText = "",
                currentWindowFingerprint = "Paulo"
            )
        )
        // User typed into previously empty field while waiting -> reject overwrite!
        assertFalse(
            InsertionGuard.isPinnedTargetStillValid(
                pinned = pinned,
                currentPackage = "com.whatsapp",
                currentFieldViewId = "com.whatsapp:id/entry",
                currentFieldText = "Finalement non",
                currentWindowFingerprint = "Paulo"
            )
        )
        // Switched app
        assertFalse(
            InsertionGuard.isPinnedTargetStillValid(
                pinned = pinned,
                currentPackage = "com.google.android.gm",
                currentFieldViewId = "com.whatsapp:id/entry",
                currentFieldText = "",
                currentWindowFingerprint = "Paulo"
            )
        )
        // Switched WhatsApp chat or fingerprint became blank
        assertFalse(
            InsertionGuard.isPinnedTargetStillValid(
                pinned = pinned,
                currentPackage = "com.whatsapp",
                currentFieldViewId = "com.whatsapp:id/entry",
                currentFieldText = "",
                currentWindowFingerprint = "Régie Immo"
            )
        )
        assertFalse(
            InsertionGuard.isPinnedTargetStillValid(
                pinned = pinned,
                currentPackage = "com.whatsapp",
                currentFieldViewId = "com.whatsapp:id/entry",
                currentFieldText = "",
                currentWindowFingerprint = ""
            )
        )
        // Focused field viewId changed (e.g. To vs Body mismatch)
        assertFalse(
            InsertionGuard.isPinnedTargetStillValid(
                pinned = pinned,
                currentPackage = "com.whatsapp",
                currentFieldViewId = "com.whatsapp:id/subject",
                currentFieldText = "",
                currentWindowFingerprint = "Paulo"
            )
        )
    }

    @Test
    fun `InsertionGuard canSafelyUndo checks exact text, field id, and conversation fingerprint`() {
        assertTrue(
            InsertionGuard.canSafelyUndo(
                recordPackage = "com.whatsapp",
                currentPackage = "com.whatsapp",
                insertedText = "J'arrive dans 10 minutes.",
                currentFieldText = "J'arrive dans 10 minutes.",
                recordFieldViewId = "com.whatsapp:id/entry",
                currentFieldViewId = "com.whatsapp:id/entry",
                recordWindowFingerprint = "Paulo",
                currentWindowFingerprint = "Paulo"
            )
        )
        // Different conversation in the same app containing identical text -> reject!
        assertFalse(
            InsertionGuard.canSafelyUndo(
                recordPackage = "com.whatsapp",
                currentPackage = "com.whatsapp",
                insertedText = "J'arrive dans 10 minutes.",
                currentFieldText = "J'arrive dans 10 minutes.",
                recordFieldViewId = "com.whatsapp:id/entry",
                currentFieldViewId = "com.whatsapp:id/entry",
                recordWindowFingerprint = "Paulo",
                currentWindowFingerprint = "Marc"
            )
        )
        // Manually modified text -> reject!
        assertFalse(
            InsertionGuard.canSafelyUndo(
                recordPackage = "com.whatsapp",
                currentPackage = "com.whatsapp",
                insertedText = "J'arrive dans 10 minutes.",
                currentFieldText = "Texte modifié manuellement"
            )
        )
    }

    @Test
    fun `InsertionGuard preserves long draft tail even when AI returns matching prefix but truncated tail`() {
        val longDraft = "Debut identique du tres long mail professionnel. " +
            "A".repeat(InsertionGuard.LONG_DRAFT_THRESHOLD_CHARS + 50) +
            " FIN_A_NE_JAMAIS_PERDRE"
        val truncatedProposal = longDraft.take(3_000) + "\nMerci beaucoup."

        val result = InsertionGuard.resolveFinalTextToInsert(longDraft, truncatedProposal)
        assertTrue(result.contains("FIN_A_NE_JAMAIS_PERDRE"))
        assertTrue(result.endsWith("Merci beaucoup."))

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
        assertFalse(MonAssistantRuntime.consumeInternalLaunchToken(token))
        assertEquals("com.whatsapp", MonAssistantRuntime.consumePendingPinnedTarget()?.packageName)
        assertEquals(null, MonAssistantRuntime.consumePendingPinnedTarget())
    }
}
