package ch.monassistant.accessibility

import ch.monassistant.core.model.AppContextKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenContextClassifierTest {

    @Test
    fun `classifies Gmail new email with empty Subject and ignores hint text`() {
        val nodes = listOf(
            ObservedNode(
                text = "À",
                hintText = "À",
                isShowingHintText = true,
                viewIdResourceName = "com.google.android.gm:id/peoplekit_chip_edit_text",
                isEditable = true
            ),
            ObservedNode(
                text = "Objet",
                hintText = "Objet",
                isShowingHintText = true,
                viewIdResourceName = "com.google.android.gm:id/subject",
                isEditable = true
            ),
            ObservedNode(
                text = "Bonjour, je passe demain",
                hintText = "Rédiger un e-mail",
                isShowingHintText = false,
                viewIdResourceName = "com.google.android.gm:id/body",
                isEditable = true,
                isFocused = true
            )
        )

        val result = ScreenContextClassifier.classify(
            packageName = "com.google.android.gm",
            appLabel = "Gmail",
            nodes = nodes
        )

        assertEquals(AppContextKind.EMAIL_NEW, result.kind)
        assertEquals("Gmail", result.appLabel)
        assertTrue(result.hasEmptySubjectField)
        assertEquals("", result.existingSubject)
        assertEquals("Bonjour, je passe demain", result.existingDraft)
    }

    @Test
    fun `classifies Samsung Mail reply by Re prefix and extracts existing draft`() {
        val nodes = listOf(
            ObservedNode(
                text = "Re: Fuite sous évier Immeuble Henry-Moussard",
                hintText = "Objet",
                viewIdResourceName = "com.samsung.android.email.provider:id/edit_subject",
                isEditable = true
            ),
            ObservedNode(
                text = "Bonjour Madame,",
                viewIdResourceName = "com.samsung.android.email.provider:id/compose_body",
                isEditable = true,
                isFocused = true
            ),
            ObservedNode(
                text = "Le 20 déc. à 10:00, Régie Naef a écrit :",
                isEditable = false
            )
        )

        val result = ScreenContextClassifier.classify(
            packageName = "com.samsung.android.email.provider",
            appLabel = "Samsung Email",
            nodes = nodes
        )

        assertEquals(AppContextKind.EMAIL_REPLY, result.kind)
        assertFalse(result.hasEmptySubjectField)
        assertEquals("Re: Fuite sous évier Immeuble Henry-Moussard", result.existingSubject)
        assertEquals("Bonjour Madame,", result.existingDraft)
    }

    @Test
    fun `classifies inline Gmail reply without Subject field using preKeyboardText`() {
        val nodes = listOf(
            ObservedNode(
                text = "Rédiger un e-mail",
                hintText = "Rédiger un e-mail",
                isShowingHintText = true,
                viewIdResourceName = "com.google.android.gm:id/wc_body",
                isEditable = true,
                isFocused = true
            )
        )

        val result = ScreenContextClassifier.classify(
            packageName = "com.google.android.gm",
            appLabel = "Gmail",
            nodes = nodes,
            preKeyboardText = "De: Jean Dupont\nMerci de confirmer votre passage mardi."
        )

        assertEquals(AppContextKind.EMAIL_REPLY, result.kind)
        assertFalse(result.hasEmptySubjectField)
        assertEquals("", result.existingDraft)
    }

    @Test
    fun `does not confuse recipient To field with existing draft when body is empty`() {
        val nodes = listOf(
            ObservedNode(
                text = "regie@naef.ch",
                hintText = "À",
                viewIdResourceName = "com.google.android.gm:id/to",
                isEditable = true,
                isFocused = true
            ),
            ObservedNode(
                text = "",
                hintText = "Objet",
                isShowingHintText = true,
                viewIdResourceName = "com.google.android.gm:id/subject",
                isEditable = true
            ),
            ObservedNode(
                text = "",
                hintText = "Rédiger un e-mail",
                isShowingHintText = true,
                viewIdResourceName = "com.google.android.gm:id/body",
                isEditable = true
            )
        )

        val result = ScreenContextClassifier.classify(
            packageName = "com.google.android.gm",
            appLabel = "Gmail",
            nodes = nodes
        )

        assertEquals("", result.existingDraft)
        assertTrue(result.hasEmptySubjectField)
    }

    @Test
    fun `classifies WhatsApp and SMS apps with existing drafts`() {
        val whatsappNodes = listOf(
            ObservedNode(text = "João Silva", isEditable = false),
            ObservedNode(
                text = "J'arrive dans 10 min",
                viewIdResourceName = "com.whatsapp:id/entry",
                isEditable = true,
                isFocused = true
            )
        )
        val wa = ScreenContextClassifier.classify("com.whatsapp.w4b", "WhatsApp Business", whatsappNodes)
        assertEquals(AppContextKind.WHATSAPP, wa.kind)
        assertEquals("J'arrive dans 10 min", wa.existingDraft)

        val smsNodes = listOf(
            ObservedNode(
                text = "Ok merci",
                viewIdResourceName = "com.samsung.android.messaging:id/message_edit_text",
                isEditable = true,
                isFocused = true
            )
        )
        val sms = ScreenContextClassifier.classify("com.samsung.android.messaging", "Messages", smsNodes)
        assertEquals(AppContextKind.SMS, sms.kind)
        assertEquals("Ok merci", sms.existingDraft)
    }

    @Test
    fun `distinguishes Chrome search bar from Chrome web text area`() {
        val urlBar = listOf(
            ObservedNode(
                text = "",
                hintText = "Rechercher ou saisir une adresse Web",
                isShowingHintText = true,
                viewIdResourceName = "com.android.chrome:id/url_bar",
                isEditable = true,
                isFocused = true
            )
        )
        val searchResult = ScreenContextClassifier.classify("com.android.chrome", "Chrome", urlBar)
        assertEquals(AppContextKind.SEARCH_BAR, searchResult.kind)

        val webForm = listOf(
            ObservedNode(
                text = "Demande de devis",
                viewIdResourceName = "",
                isEditable = true,
                isFocused = true
            )
        )
        val formResult = ScreenContextClassifier.classify("com.android.chrome", "Chrome", webForm)
        assertEquals(AppContextKind.GENERIC_TEXT, formResult.kind)
        assertEquals("Demande de devis", formResult.existingDraft)
    }

    @Test
    fun `classifies own app and empty launcher as STANDALONE`() {
        val own = ScreenContextClassifier.classify(
            packageName = "ch.monassistant",
            appLabel = "Mon Assistant",
            nodes = listOf(ObservedNode(text = "Test", isEditable = true, isFocused = true))
        )
        assertEquals(AppContextKind.STANDALONE, own.kind)
        assertEquals("", own.existingDraft)

        val launcher = ScreenContextClassifier.classify(
            packageName = "com.sec.android.app.launcher",
            appLabel = "One UI Home",
            nodes = listOf(ObservedNode(text = "Gmail", isEditable = false))
        )
        assertEquals(AppContextKind.STANDALONE, launcher.kind)
    }

    @Test
    fun `extractVisibleText excludes passwords hints and consecutive duplicates`() {
        val nodes = listOf(
            ObservedNode(text = "Bonjour"),
            ObservedNode(text = "Bonjour"),
            ObservedNode(text = "secret123", isPassword = true),
            ObservedNode(text = "Tapez ici", isShowingHintText = true),
            ObservedNode(text = "", contentDescription = "Bouton"),
            ObservedNode(text = "Merci beaucoup")
        )

        val visible = ScreenContextClassifier.extractVisibleText(nodes)
        assertEquals("Bonjour\nBouton\nMerci beaucoup", visible)
    }
}
