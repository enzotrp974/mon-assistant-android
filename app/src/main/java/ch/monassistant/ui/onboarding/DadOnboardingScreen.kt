package ch.monassistant.ui.onboarding

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ch.monassistant.core.model.DraftLanguage
import ch.monassistant.core.model.KaraokeState
import ch.monassistant.ui.assistant.KaraokeTextCard
import ch.monassistant.ui.theme.MonAssistantColors

const val DAD_WELCOME_MESSAGE =
    "Bonjour ! Je suis ton assistant pour écrire tes messages sans faute. " +
        "Tu peux même me parler en portugais si tu cherches tes mots, je l'écris en français parfait."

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
    var firstName by remember(initialFirstName) { mutableStateOf(initialFirstName) }
    var signature by remember(initialSignature) { mutableStateOf(initialSignature) }

    LaunchedEffect(Unit) {
        onSpeakWelcome(DAD_WELCOME_MESSAGE)
    }

    val isReadingWelcome = karaokeState.isSpeaking && karaokeState.text == DAD_WELCOME_MESSAGE

    Scaffold(
        containerColor = MonAssistantColors.WarmPaper
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            // Top bar with gentle sound toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Bienvenue",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MonAssistantColors.InkDark
                )

                Surface(
                    onClick = onToggleSound,
                    color = if (isSoundEnabled) MonAssistantColors.EmeraldSoft else MonAssistantColors.TerracottaSoft,
                    shape = RoundedCornerShape(50)
                ) {
                    Row(
                        modifier = Modifier
                            .heightIn(min = 52.dp)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = if (isSoundEnabled) {
                                Icons.AutoMirrored.Rounded.VolumeUp
                            } else {
                                Icons.AutoMirrored.Rounded.VolumeOff
                            },
                            contentDescription = null,
                            tint = if (isSoundEnabled) {
                                MonAssistantColors.DeepEmerald
                            } else {
                                MonAssistantColors.Terracotta
                            }
                        )
                        Text(
                            text = if (isSoundEnabled) "Son activé" else "Son coupé",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isSoundEnabled) {
                                MonAssistantColors.EmeraldInk
                            } else {
                                MonAssistantColors.Terracotta
                            }
                        )
                    }
                }
            }

            // Warm greeting card with Karaoke highlight
            KaraokeTextCard(
                text = DAD_WELCOME_MESSAGE,
                language = DraftLanguage.FRENCH,
                karaokeState = karaokeState,
                maxTextHeight = 280.dp
            )

            FilledTonalButton(
                onClick = { onToggleWelcomePlayback(DAD_WELCOME_MESSAGE) },
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = if (isReadingWelcome) {
                        MonAssistantColors.TerracottaSoft
                    } else {
                        MonAssistantColors.EmeraldSoft
                    },
                    contentColor = if (isReadingWelcome) {
                        MonAssistantColors.Terracotta
                    } else {
                        MonAssistantColors.EmeraldInk
                    }
                ),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
            ) {
                Icon(
                    imageVector = if (isReadingWelcome) {
                        Icons.Rounded.Stop
                    } else {
                        Icons.AutoMirrored.Rounded.VolumeUp
                    },
                    contentDescription = null
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = if (isReadingWelcome) "Arrêter la lecture" else "Réécouter le message",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            // Simple optional profile card
            Card(
                colors = CardDefaults.cardColors(containerColor = MonAssistantColors.CrispWhite),
                shape = RoundedCornerShape(24.dp),
                border = BorderStroke(1.dp, MonAssistantColors.WarmBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text(
                        text = "Pour signer tes messages (facultatif)",
                        style = MaterialTheme.typography.titleLarge,
                        color = MonAssistantColors.InkDark
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Ton prénom",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MonAssistantColors.InkDark
                        )
                        OutlinedTextField(
                            value = firstName,
                            onValueChange = { firstName = it },
                            placeholder = {
                                Text("Ex. Carlos", fontSize = 20.sp, color = MonAssistantColors.InkMuted)
                            },
                            textStyle = TextStyle(fontSize = 22.sp, color = MonAssistantColors.InkDark),
                            singleLine = true,
                            shape = RoundedCornerShape(16.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = MonAssistantColors.DeepEmerald,
                                unfocusedBorderColor = MonAssistantColors.WarmBorder
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 64.dp)
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Ta signature à la fin des messages",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MonAssistantColors.InkDark
                        )
                        OutlinedTextField(
                            value = signature,
                            onValueChange = { signature = it },
                            placeholder = {
                                Text(
                                    "Ex. Cordialement,\nCarlos",
                                    fontSize = 19.sp,
                                    color = MonAssistantColors.InkMuted
                                )
                            },
                            textStyle = TextStyle(fontSize = 20.sp, color = MonAssistantColors.InkDark),
                            minLines = 2,
                            maxLines = 3,
                            shape = RoundedCornerShape(16.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = MonAssistantColors.DeepEmerald,
                                unfocusedBorderColor = MonAssistantColors.WarmBorder
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (firstName.isNotBlank() && signature.isBlank()) {
                            OutlinedButton(
                                onClick = {
                                    signature = "Cordialement,\n${firstName.trim()}"
                                },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.heightIn(min = 50.dp)
                            ) {
                                Text(
                                    text = "Utiliser « Cordialement, ${firstName.trim()} »",
                                    fontSize = 16.sp
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Button(
                onClick = { onFinishOnboarding(firstName, signature) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MonAssistantColors.DeepEmerald,
                    contentColor = Color.White
                ),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(66.dp)
            ) {
                Text(
                    text = "C'est parti !",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
        }
    }
}
