package ch.monassistant.ui.settings

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ch.monassistant.core.model.GeminiModelConfig
import ch.monassistant.core.model.MemoryCategory
import ch.monassistant.core.model.MemoryEntry
import ch.monassistant.core.model.PermissionSnapshot
import ch.monassistant.core.model.UserProfile
import ch.monassistant.ui.MainUiState
import ch.monassistant.ui.PermissionChecker
import ch.monassistant.ui.theme.MonAssistantColors
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HiddenSettingsSheet(
    state: MainUiState,
    onDismiss: () -> Unit,
    onApiKeyChange: (String) -> Unit,
    onValidateKey: () -> Unit,
    onSaveModelConfig: (GeminiModelConfig, Float) -> Unit,
    onSaveProfile: (UserProfile) -> Unit,
    onUpsertMemory: (MemoryEntry) -> Unit,
    onDeleteMemory: (String) -> Unit,
    onRefreshPermissions: (PermissionSnapshot) -> Unit,
    onResetDadOnboarding: () -> Unit,
    onReopenEnzoSetup: () -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var showKeyPlain by remember { mutableStateOf(false) }
    var liveModel by remember(state.modelConfig) { mutableStateOf(state.modelConfig.liveModel) }
    var fastModel by remember(state.modelConfig) { mutableStateOf(state.modelConfig.fastModel) }
    var voiceName by remember(state.modelConfig) { mutableStateOf(state.modelConfig.voiceName) }
    var speechRate by remember(state.profile.preferredSpeechRate) {
        mutableFloatStateOf(state.profile.preferredSpeechRate)
    }

    var firstName by remember(state.profile) { mutableStateOf(state.profile.firstName) }
    var fullName by remember(state.profile) { mutableStateOf(state.profile.fullName) }
    var signature by remember(state.profile) { mutableStateOf(state.profile.signature) }
    var phone by remember(state.profile) { mutableStateOf(state.profile.phone) }
    var address by remember(state.profile) { mutableStateOf(state.profile.address) }

    var editingMemory by remember { mutableStateOf<MemoryEntry?>(null) }
    var showMemoryDialog by remember { mutableStateOf(false) }
    var savedBanner by remember { mutableStateOf<String?>(null) }

    val qrLauncher = rememberLauncherForActivityResult(contract = ScanContract()) { result ->
        val scanned = result.contents?.trim().orEmpty()
        if (scanned.isNotEmpty()) {
            onApiKeyChange(scanned)
            onValidateKey()
        }
    }

    LaunchedEffect(Unit) {
        onRefreshPermissions(PermissionChecker.checkAll(context))
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MonAssistantColors.WarmPaper
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = null,
                        tint = MonAssistantColors.DeepEmerald
                    )
                    Text(
                        text = "Réglages Enzo",
                        style = MaterialTheme.typography.headlineMedium
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Fermer")
                }
            }

            if (savedBanner != null) {
                Surface(
                    color = MonAssistantColors.SuccessSoft,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = savedBanner.orEmpty(),
                        color = MonAssistantColors.SuccessGreen,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            // Section 1: API Key
            SettingsSectionCard(title = "Clé API Gemini") {
                OutlinedTextField(
                    value = state.apiKeyInput,
                    onValueChange = onApiKeyChange,
                    label = { Text("Clé API") },
                    singleLine = true,
                    visualTransformation = if (showKeyPlain) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(onClick = { showKeyPlain = !showKeyPlain }) {
                            Icon(
                                imageVector = if (showKeyPlain) {
                                    Icons.Rounded.VisibilityOff
                                } else {
                                    Icons.Rounded.Visibility
                                },
                                contentDescription = null
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            val clip = clipboard?.primaryClip
                            val pasted = if (clip != null && clip.itemCount > 0) {
                                clip.getItemAt(0).coerceToText(context)?.toString()?.trim()
                            } else {
                                null
                            }
                            if (!pasted.isNullOrBlank()) {
                                onApiKeyChange(pasted)
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Coller")
                    }

                    OutlinedButton(
                        onClick = {
                            val options = ScanOptions().apply {
                                setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                setPrompt("Scanne le QR code de ta clé API Gemini")
                                setBeepEnabled(false)
                            }
                            qrLauncher.launch(options)
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("QR Code")
                    }
                }

                Button(
                    onClick = onValidateKey,
                    enabled = !state.isValidatingKey,
                    colors = ButtonDefaults.buttonColors(containerColor = MonAssistantColors.DeepEmerald),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (state.isValidatingKey) {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text("Tester et enregistrer la clé")
                }

                state.keyValidationResult?.let { result ->
                    Text(
                        text = result.message,
                        color = if (result.isValid) MonAssistantColors.SuccessGreen else MonAssistantColors.ErrorRed,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp
                    )
                }
            }

            // Section 2: Models & Voice
            SettingsSectionCard(title = "Modèles Gemini & Voix") {
                OutlinedTextField(
                    value = liveModel,
                    onValueChange = { liveModel = it },
                    label = { Text("Modèle Live (WebSocket)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = fastModel,
                    onValueChange = { fastModel = it },
                    label = { Text("Modèle Express / Repli (REST)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    text = "Voix de l'assistant",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    GeminiModelConfig.SUPPORTED_VOICES.forEach { voice ->
                        FilterChip(
                            selected = voiceName == voice,
                            onClick = { voiceName = voice },
                            label = { Text(voice) }
                        )
                    }
                }

                Text(
                    text = "Vitesse lecture Karaoké : ${String.format(java.util.Locale.US, "%.2fx", speechRate)}",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp
                )
                Slider(
                    value = speechRate,
                    onValueChange = { speechRate = it },
                    valueRange = 0.75f..1.15f
                )

                Button(
                    onClick = {
                        onSaveModelConfig(
                            GeminiModelConfig(
                                liveModel = liveModel.trim().ifBlank { GeminiModelConfig.DEFAULT_LIVE_MODEL },
                                fastModel = fastModel.trim().ifBlank { GeminiModelConfig.DEFAULT_FAST_MODEL },
                                voiceName = voiceName
                            ),
                            speechRate
                        )
                        savedBanner = "Modèles et voix enregistrés."
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MonAssistantColors.DeepEmerald),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Enregistrer modèles & voix")
                }
            }

            // Section 3: Dad Profile
            SettingsSectionCard(title = "Profil de Papa") {
                OutlinedTextField(
                    value = firstName,
                    onValueChange = { firstName = it },
                    label = { Text("Prénom") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = fullName,
                    onValueChange = { fullName = it },
                    label = { Text("Nom complet") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = signature,
                    onValueChange = { signature = it },
                    label = { Text("Signature") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = phone,
                    onValueChange = { phone = it },
                    label = { Text("Téléphone") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    label = { Text("Adresse") },
                    modifier = Modifier.fillMaxWidth()
                )

                Button(
                    onClick = {
                        onSaveProfile(
                            state.profile.copy(
                                firstName = firstName.trim(),
                                fullName = fullName.trim(),
                                signature = signature.trim(),
                                phone = phone.trim(),
                                address = address.trim()
                            )
                        )
                        savedBanner = "Profil enregistré."
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MonAssistantColors.DeepEmerald),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Enregistrer le profil")
                }
            }

            // Section 4: Local Memory
            SettingsSectionCard(title = "Mémoire locale (${state.memories.size})") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    OutlinedButton(
                        onClick = {
                            editingMemory = null
                            showMemoryDialog = true
                        }
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Ajouter")
                    }
                }

                if (state.memories.isEmpty()) {
                    Text(
                        text = "Aucun souvenir enregistré (chantiers, immeubles, adresses, contacts).",
                        color = MonAssistantColors.InkMuted,
                        fontSize = 14.sp
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.memories.forEach { entry ->
                            Surface(
                                color = MonAssistantColors.WarmPaper,
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, MonAssistantColors.WarmBorder),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "${entry.category.labelFr} · ${entry.label}",
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 14.sp,
                                            color = MonAssistantColors.DeepEmerald
                                        )
                                        Text(
                                            text = entry.value,
                                            fontSize = 15.sp,
                                            color = MonAssistantColors.InkDark
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            editingMemory = entry
                                            showMemoryDialog = true
                                        }
                                    ) {
                                        Icon(Icons.Rounded.Edit, contentDescription = "Modifier")
                                    }
                                    IconButton(onClick = { onDeleteMemory(entry.id) }) {
                                        Icon(
                                            Icons.Rounded.Delete,
                                            contentDescription = "Supprimer",
                                            tint = MonAssistantColors.ErrorRed
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Section 5: Permissions diagnostic
            SettingsSectionCard(title = "Diagnostic permissions") {
                PermissionRow("Microphone", state.permissions.hasMic)
                PermissionRow("Contacts", state.permissions.hasContacts)
                PermissionRow("Bulle au-dessus des applis", state.permissions.hasOverlay) {
                    runCatching { context.startActivity(PermissionChecker.overlaySettingsIntent(context)) }
                }
                PermissionRow("Accessibilité", state.permissions.hasAccessibility) {
                    runCatching { context.startActivity(PermissionChecker.accessibilitySettingsIntent()) }
                }
                PermissionRow("Notifications", state.permissions.hasNotifications) {
                    runCatching { context.startActivity(PermissionChecker.notificationListenerSettingsIntent()) }
                }
                PermissionRow("Batterie non restreinte", state.permissions.isBatteryUnrestricted) {
                    runCatching { context.startActivity(PermissionChecker.batteryOptimizationIntent(context)) }
                }

                OutlinedButton(
                    onClick = { onRefreshPermissions(PermissionChecker.checkAll(context)) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Revérifier les permissions")
                }
            }

            // Section 6: Testing & Reset
            SettingsSectionCard(title = "Zone test") {
                OutlinedButton(
                    onClick = onResetDadOnboarding,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Rejouer l'accueil surprise de Papa")
                }
                OutlinedButton(
                    onClick = onReopenEnzoSetup,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Rouvrir l'assistant de mise en route Enzo")
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }

    if (showMemoryDialog) {
        MemoryEditorDialog(
            initial = editingMemory,
            onDismiss = { showMemoryDialog = false },
            onSave = { entry ->
                onUpsertMemory(entry)
                showMemoryDialog = false
            }
        )
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MonAssistantColors.CrispWhite),
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, MonAssistantColors.WarmBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MonAssistantColors.InkDark
            )
            content()
        }
    }
}

@Composable
private fun PermissionRow(
    label: String,
    granted: Boolean,
    onOpenSettings: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
                contentDescription = null,
                tint = if (granted) MonAssistantColors.SuccessGreen else MonAssistantColors.Terracotta,
                modifier = Modifier.size(20.dp)
            )
            Text(text = label, fontSize = 15.sp, color = MonAssistantColors.InkDark)
        }
        if (!granted && onOpenSettings != null) {
            TextButton(onClick = onOpenSettings) {
                Text("Ouvrir")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MemoryEditorDialog(
    initial: MemoryEntry?,
    onDismiss: () -> Unit,
    onSave: (MemoryEntry) -> Unit
) {
    var category by remember(initial) { mutableStateOf(initial?.category ?: MemoryCategory.BUILDING) }
    var label by remember(initial) { mutableStateOf(initial?.label.orEmpty()) }
    var value by remember(initial) { mutableStateOf(initial?.value.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (initial == null) "Nouveau souvenir" else "Modifier le souvenir")
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    MemoryCategory.entries.forEach { cat ->
                        FilterChip(
                            selected = category == cat,
                            onClick = { category = cat },
                            label = { Text(cat.labelFr) }
                        )
                    }
                }
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Nom / Titre (ex. Immeuble Moussard)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = { Text("Détail exact (adresse, téléphone...)") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (label.isNotBlank() && value.isNotBlank()) {
                        onSave(
                            MemoryEntry(
                                id = initial?.id ?: UUID.randomUUID().toString(),
                                category = category,
                                label = label.trim(),
                                value = value.trim(),
                                updatedAtMs = System.currentTimeMillis()
                            )
                        )
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = MonAssistantColors.DeepEmerald)
            ) {
                Text("Enregistrer")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Annuler")
            }
        }
    )
}
