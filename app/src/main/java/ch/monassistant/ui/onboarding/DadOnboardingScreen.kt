package ch.monassistant.ui.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ch.monassistant.core.model.KaraokeState
import ch.monassistant.core.model.VoiceSessionState
import ch.monassistant.ui.assistant.KaraokeTextCard
import ch.monassistant.ui.assistant.VoiceOrb
import ch.monassistant.ui.theme.AssistantButton
import ch.monassistant.ui.theme.AssistantButtonRole
import ch.monassistant.ui.theme.AssistantHeader
import ch.monassistant.ui.theme.MonAssistantColors
import ch.monassistant.ui.theme.MonAssistantTextStyles

const val DAD_WELCOME_MESSAGE =
    "Bonjour ! Je suis ton assistant pour écrire tes messages sans faute. " +
        "Tu peux même me parler en portugais si tu cherches tes mots, je l'écris en français parfait."

/**
 * L'accueil surprise 100 % vocal : aucun champ clavier pour un père qui n'écrit pas.
 * L'assistant apprend son prénom et sa signature naturellement au fil des premiers messages.
 */
@Composable
fun DadOnboardingScreen(
    initialFirstName: String,
    initialSignature: String,
    isSoundEnabled: Boolean,
    karaokeState: KaraokeState,
    onToggleSound: () -> Unit,
    onSpeakWelcome: (String) -> Unit,
    onToggleWelcomePlayback: (String) -> Unit,
    onFinishOnboarding: (firstName: String, signature: String) -> Unit
) {
    LaunchedEffect(Unit) {
        onSpeakWelcome(DAD_WELCOME_MESSAGE)
    }

    val isReadingWelcome = karaokeState.isSpeaking && karaokeState.text == DAD_WELCOME_MESSAGE

    Scaffold(containerColor = MonAssistantColors.WarmPaper) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            AssistantHeader(
                title = if (initialFirstName.isBlank()) "Bienvenue" else "Bonjour ${initialFirstName.trim()}",
                isSoundEnabled = isSoundEnabled,
                onToggleSound = onToggleSound
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically)
            ) {
                VoiceOrb(
                    sessionState = if (isReadingWelcome) VoiceSessionState.SPEAKING else VoiceSessionState.IDLE,
                    audioLevel = 0f,
                    coreSize = 76.dp,
                    onClick = { onToggleWelcomePlayback(DAD_WELCOME_MESSAGE) }
                )

                Text(
                    text = "Ton assistant est prêt.\nTu parles, il écrit.",
                    style = MonAssistantTextStyles.StatusHero,
                    color = MonAssistantColors.InkDark,
                    textAlign = TextAlign.Center
                )

                KaraokeTextCard(
                    text = DAD_WELCOME_MESSAGE,
                    karaokeState = karaokeState,
                    modifier = Modifier.padding(2.dp)
                )

                AssistantButton(
                    text = if (isReadingWelcome) "Arrêter la lecture" else "Réécouter le message",
                    onClick = { onToggleWelcomePlayback(DAD_WELCOME_MESSAGE) },
                    role = if (isReadingWelcome) AssistantButtonRole.STOP else AssistantButtonRole.SOFT,
                    icon = if (isReadingWelcome) Icons.Rounded.Stop else Icons.AutoMirrored.Rounded.VolumeUp,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            AssistantButton(
                text = "C'est parti !",
                onClick = { onFinishOnboarding(initialFirstName, initialSignature) },
                trailingIcon = Icons.AutoMirrored.Rounded.ArrowForward,
                minHeight = 76.dp,
                textStyle = MonAssistantTextStyles.BigButtonLabel.copy(fontSize = 24.sp, lineHeight = 30.sp),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
