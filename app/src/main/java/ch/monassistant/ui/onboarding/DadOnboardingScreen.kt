package ch.monassistant.ui.onboarding

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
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
 * L'accueil surprise. Papa n'a rien à lire ni à écrire : le message est lu à voix haute et
 * « C'est parti ! » reste toujours visible en bas. Le profil, réservé à Enzo, est replié.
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
    var firstName by rememberSaveable(initialFirstName) { mutableStateOf(initialFirstName) }
    var signature by rememberSaveable(initialSignature) { mutableStateOf(initialSignature) }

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
                .imePadding()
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
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                VoiceOrb(
                    sessionState = if (isReadingWelcome) VoiceSessionState.SPEAKING else VoiceSessionState.IDLE,
                    audioLevel = 0f,
                    coreSize = 68.dp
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

                OptionalProfile(
                    firstName = firstName,
                    signature = signature,
                    onFirstNameChange = { firstName = it },
                    onSignatureChange = { signature = it }
                )
            }

            AssistantButton(
                text = "C'est parti !",
                onClick = { onFinishOnboarding(firstName, signature) },
                trailingIcon = Icons.AutoMirrored.Rounded.ArrowForward,
                minHeight = 76.dp,
                textStyle = MonAssistantTextStyles.BigButtonLabel.copy(fontSize = 24.sp, lineHeight = 30.sp),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun OptionalProfile(
    firstName: String,
    signature: String,
    onFirstNameChange: (String) -> Unit,
    onSignatureChange: (String) -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Surface(
            onClick = { expanded = !expanded },
            color = Color.Transparent,
            contentColor = MonAssistantColors.InkMuted,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .semantics { stateDescription = if (expanded) "Ouvert" else "Fermé" }
        ) {
            Row(
                modifier = Modifier
                    .heightIn(min = 52.dp)
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Optionnel · à remplir avec Enzo plus tard",
                    fontSize = 16.sp,
                    lineHeight = 22.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Icon(
                    imageVector = if (expanded) {
                        Icons.Rounded.KeyboardArrowUp
                    } else {
                        Icons.Rounded.KeyboardArrowDown
                    },
                    contentDescription = null
                )
            }
        }

        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier.padding(top = 8.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = firstName,
                    onValueChange = onFirstNameChange,
                    label = { Text("Prénom") },
                    textStyle = TextStyle(fontSize = 20.sp),
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = signature,
                    onValueChange = onSignatureChange,
                    label = { Text("Signature à la fin des messages") },
                    textStyle = TextStyle(fontSize = 20.sp, lineHeight = 28.sp),
                    minLines = 2,
                    maxLines = 3,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                if (firstName.isNotBlank() && signature.isBlank()) {
                    AssistantButton(
                        text = "Utiliser «\u00A0Cordialement, ${firstName.trim()}\u00A0»",
                        onClick = { onSignatureChange("Cordialement,\n${firstName.trim()}") },
                        role = AssistantButtonRole.OUTLINE,
                        minHeight = 52.dp,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}
