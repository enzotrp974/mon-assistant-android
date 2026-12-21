package ch.monassistant.ui.setup

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import ch.monassistant.core.model.ApiKeyValidationResult
import ch.monassistant.core.model.GeminiModelConfig
import ch.monassistant.core.model.PermissionSnapshot
import ch.monassistant.ui.PermissionChecker
import ch.monassistant.ui.theme.MonAssistantColors
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

@Composable
fun EnzoSetupScreen(
    apiKeyInput: String,
    hasSavedApiKey: Boolean,
    isValidatingKey: Boolean,
    keyValidationResult: ApiKeyValidationResult?,
    modelConfig: GeminiModelConfig,
    permissions: PermissionSnapshot,
    onApiKeyChange: (String) -> Unit,
    onValidateKey: () -> Unit,
    onRefreshPermissions: (PermissionSnapshot) -> Unit,
    onCompleteSetup: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var showKeyPlain by remember { mutableStateOf(false) }
    var clipboardFeedback by remember { mutableStateOf<String?>(null) }

    val refreshNow = {
        onRefreshPermissions(PermissionChecker.checkAll(context))
    }

    LaunchedEffect(Unit) {
        refreshNow()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshNow()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val micLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { refreshNow() }

    val contactsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { refreshNow() }

    val postNotificationsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        refreshNow()
    }

    val qrLauncher = rememberLauncherForActivityResult(contract = ScanContract()) { result ->
        val scanned = result.contents?.trim().orEmpty()
        if (scanned.isNotEmpty()) {
            clipboardFeedback = null
            onApiKeyChange(scanned)
            onValidateKey()
        }
    }

    val grantedCount = listOf(
        permissions.hasMic,
        permissions.hasContacts,
        permissions.hasOverlay,
        permissions.hasAccessibility,
        permissions.hasNotifications,
        permissions.isBatteryUnrestricted
    ).count { it }

    Scaffold(
        containerColor = MonAssistantColors.WarmPaper
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            // Header
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Surface(
                    color = MonAssistantColors.EmeraldSoft,
                    shape = RoundedCornerShape(50)
                ) {
                    Text(
                        text = "INSTALLATION · 1 MINUTE",
                        color = MonAssistantColors.EmeraldInk,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
                Text(
                    text = "Mise en route Enzo",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MonAssistantColors.InkDark
                )
                Text(
                    text = "Prépare le téléphone avant de le confier à ton père. L'écran disparaîtra ensuite.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MonAssistantColors.InkMuted
                )
            }

            // STEP 1: Gemini API Key
            Card(
                colors = CardDefaults.cardColors(containerColor = MonAssistantColors.CrispWhite),
                shape = RoundedCornerShape(22.dp),
                border = BorderStroke(1.dp, MonAssistantColors.WarmBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "1. Clé API Gemini",
                        style = MaterialTheme.typography.titleLarge
                    )
                    Text(
                        text = "Stockée uniquement dans le coffre chiffré de ce téléphone.",
                        style = MaterialTheme.typography.bodyMedium
                    )

                    OutlinedTextField(
                        value = apiKeyInput,
                        onValueChange = {
                            clipboardFeedback = null
                            onApiKeyChange(it)
                        },
                        label = { Text("Clé API Gemini (AIza...)") },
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
                                    contentDescription = if (showKeyPlain) "Masquer" else "Afficher"
                                )
                            }
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MonAssistantColors.DeepEmerald,
                            unfocusedBorderColor = MonAssistantColors.WarmBorder
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                val pasted = readClipboardText(context)
                                if (pasted.isNullOrBlank()) {
                                    clipboardFeedback = "Presse-papiers vide."
                                } else {
                                    clipboardFeedback = null
                                    onApiKeyChange(pasted.trim())
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 56.dp),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ContentPaste,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Coller")
                        }

                        OutlinedButton(
                            onClick = {
                                val options = ScanOptions().apply {
                                    setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                    setPrompt("Scanne le QR code de ta clé API Gemini")
                                    setBeepEnabled(false)
                                    setOrientationLocked(true)
                                }
                                qrLauncher.launch(options)
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 56.dp),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.QrCodeScanner,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Scanner QR")
                        }
                    }

                    if (clipboardFeedback != null) {
                        Text(
                            text = clipboardFeedback.orEmpty(),
                            color = MonAssistantColors.Terracotta,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }

                    Button(
                        onClick = onValidateKey,
                        enabled = !isValidatingKey,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MonAssistantColors.DeepEmerald,
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                    ) {
                        if (isValidatingKey) {
                            CircularProgressIndicator(
                                color = Color.White,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text("Vérification en cours...")
                        } else {
                            Text("Tester la clé", fontWeight = FontWeight.Bold)
                        }
                    }

                    if (keyValidationResult != null) {
                        val isOk = keyValidationResult.isValid
                        Surface(
                            color = if (isOk) MonAssistantColors.SuccessSoft else MonAssistantColors.ErrorSoft,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = keyValidationResult.message,
                                    color = if (isOk) MonAssistantColors.SuccessGreen else MonAssistantColors.ErrorRed,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp
                                )
                                if (isOk) {
                                    Text(
                                        text = "Live : ${modelConfig.liveModel}\nExpress : ${modelConfig.fastModel}",
                                        color = MonAssistantColors.InkDark,
                                        fontSize = 13.sp
                                    )
                                }
                            }
                        }
                    } else if (hasSavedApiKey) {
                        Surface(
                            color = MonAssistantColors.SuccessSoft,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "Clé déjà enregistrée · Live : ${modelConfig.liveModel}",
                                color = MonAssistantColors.SuccessGreen,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }
            }

            // STEP 2: 6 Samsung Permissions
            Card(
                colors = CardDefaults.cardColors(containerColor = MonAssistantColors.CrispWhite),
                shape = RoundedCornerShape(22.dp),
                border = BorderStroke(1.dp, MonAssistantColors.WarmBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "2. Permissions Samsung",
                            style = MaterialTheme.typography.titleLarge
                        )
                        Surface(
                            color = if (grantedCount == 6) {
                                MonAssistantColors.SuccessSoft
                            } else {
                                MonAssistantColors.WarmSurfaceVariant
                            },
                            shape = RoundedCornerShape(50)
                        ) {
                            Text(
                                text = "$grantedCount / 6",
                                fontWeight = FontWeight.Bold,
                                color = if (grantedCount == 6) {
                                    MonAssistantColors.SuccessGreen
                                } else {
                                    MonAssistantColors.InkDark
                                },
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }

                    PermissionGuideCard(
                        title = "Microphone",
                        description = "Écoute la voix en français ou en portugais.",
                        isGranted = permissions.hasMic,
                        actionLabel = "Autoriser",
                        onAction = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }
                    )

                    PermissionGuideCard(
                        title = "Contacts",
                        description = "Vérifie localement l'orthographe des noms et entreprises.",
                        isGranted = permissions.hasContacts,
                        actionLabel = "Autoriser",
                        onAction = { contactsLauncher.launch(Manifest.permission.READ_CONTACTS) }
                    )

                    PermissionGuideCard(
                        title = "Bulle au-dessus des applis",
                        description = "Affiche la petite bulle discrète quand le clavier s'ouvre.",
                        isGranted = permissions.hasOverlay,
                        actionLabel = "Activer",
                        onAction = {
                            runCatching {
                                context.startActivity(PermissionChecker.overlaySettingsIntent(context))
                            }
                        }
                    )

                    PermissionGuideCard(
                        title = "Service d'accessibilité",
                        description = "Détecte le clavier, lit le contexte et colle sans jamais envoyer.",
                        isGranted = permissions.hasAccessibility,
                        actionLabel = "Ouvrir",
                        onAction = {
                            runCatching {
                                context.startActivity(PermissionChecker.accessibilitySettingsIntent())
                            }
                        }
                    )

                    val hasPostNotif = PermissionChecker.hasPostNotifications(context)
                    val hasNotifListener = PermissionChecker.isNotificationListenerEnabled(context)
                    val notifDescription = when {
                        permissions.hasNotifications -> "Statut bulle et lecture des messages reçus activés."
                        !hasPostNotif -> "Étape 1/2 : autorise les notifications système."
                        !hasNotifListener -> "Étape 2/2 : active l'accès aux messages reçus (WhatsApp/SMS)."
                        else -> "Lit les derniers messages reçus pour comprendre à qui répondre."
                    }
                    PermissionGuideCard(
                        title = "Notifications",
                        description = notifDescription,
                        isGranted = permissions.hasNotifications,
                        actionLabel = if (!hasPostNotif && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            "Autoriser"
                        } else {
                            "Ouvrir"
                        },
                        onAction = {
                            if (!hasPostNotif && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                postNotificationsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                runCatching {
                                    context.startActivity(PermissionChecker.notificationListenerSettingsIntent())
                                }
                            }
                        }
                    )

                    PermissionGuideCard(
                        title = "Batterie « Non restreinte »",
                        description = "Indispensable sur Samsung One UI pour garder la bulle active.",
                        isGranted = permissions.isBatteryUnrestricted,
                        actionLabel = "Désactiver limite",
                        onAction = {
                            val opened = runCatching {
                                context.startActivity(PermissionChecker.batteryOptimizationIntent(context))
                                true
                            }.getOrDefault(false)
                            if (!opened) {
                                runCatching {
                                    context.startActivity(PermissionChecker.fallbackBatterySettingsIntent())
                                }
                            }
                        }
                    )
                }
            }

            if (!hasSavedApiKey || !permissions.requiredReady) {
                Surface(
                    color = MonAssistantColors.TerracottaSoft,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Warning,
                            contentDescription = null,
                            tint = MonAssistantColors.Terracotta
                        )
                        Text(
                            text = "Pour une expérience complète, teste la clé API et active au moins Micro, Bulle et Accessibilité.",
                            color = MonAssistantColors.InkDark,
                            fontSize = 14.sp
                        )
                    }
                }
            }

            // STEP 3: Ready for Dad
            Button(
                onClick = {
                    PermissionChecker.startOverlayServiceIfPermitted(context)
                    onCompleteSetup()
                },
                enabled = !isValidatingKey,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MonAssistantColors.DeepEmerald,
                    contentColor = Color.White
                ),
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
            ) {
                Text(
                    text = "Prêt pour mon père",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.width(10.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                    contentDescription = null
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun PermissionGuideCard(
    title: String,
    description: String,
    isGranted: Boolean,
    actionLabel: String,
    onAction: () -> Unit
) {
    Surface(
        color = if (isGranted) MonAssistantColors.SuccessSoft.copy(alpha = 0.55f) else MonAssistantColors.WarmPaper,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(
            width = 1.dp,
            color = if (isGranted) MonAssistantColors.SuccessGreen.copy(alpha = 0.35f) else MonAssistantColors.WarmBorder
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                    color = MonAssistantColors.InkDark
                )
                Text(
                    text = description,
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                    color = MonAssistantColors.InkMuted
                )
            }

            if (isGranted) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = "Activé",
                    tint = MonAssistantColors.SuccessGreen,
                    modifier = Modifier.size(32.dp)
                )
            } else {
                OutlinedButton(
                    onClick = onAction,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(actionLabel, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

private fun readClipboardText(context: Context): String? {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        ?: return null
    val clip = clipboard.primaryClip ?: return null
    if (clip.itemCount <= 0) return null
    return clip.getItemAt(0).coerceToText(context)?.toString()
}
