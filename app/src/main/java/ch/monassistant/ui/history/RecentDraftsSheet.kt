package ch.monassistant.ui.history

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ch.monassistant.core.model.DraftMessage
import ch.monassistant.ui.theme.AdaptiveButtonRow
import ch.monassistant.ui.theme.AssistantButton
import ch.monassistant.ui.theme.AssistantButtonRole
import ch.monassistant.ui.theme.MonAssistantColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecentDraftsSheet(
    drafts: List<DraftMessage>,
    onDismiss: () -> Unit,
    onOpenDraft: (DraftMessage) -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var copiedId by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MonAssistantColors.WarmPaper
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Tes derniers messages",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MonAssistantColors.InkDark,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Fermer"
                    )
                }
            }

            if (drafts.isEmpty()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MonAssistantColors.CrispWhite),
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, MonAssistantColors.WarmBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Tes messages apparaîtront ici.",
                        fontSize = 18.sp,
                        color = MonAssistantColors.InkMuted,
                        modifier = Modifier.padding(20.dp)
                    )
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.heightIn(max = 520.dp)
                ) {
                    items(drafts.take(10), key = { it.id }) { draft ->
                        RecentDraftCard(
                            draft = draft,
                            justCopied = copiedId == draft.id,
                            onOpen = { onOpenDraft(draft) },
                            onCopy = {
                                copyDraft(context, draft)
                                copiedId = draft.id
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentDraftCard(
    draft: DraftMessage,
    justCopied: Boolean,
    onOpen: () -> Unit,
    onCopy: () -> Unit
) {
    val formattedDate = remember(draft.createdAtMs) {
        val formatter = SimpleDateFormat("d MMM · HH:mm", Locale.FRENCH)
        formatter.format(Date(draft.createdAtMs))
    }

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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = formattedDate,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MonAssistantColors.InkMuted,
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    color = MonAssistantColors.EmeraldSoft,
                    shape = RoundedCornerShape(50)
                ) {
                    Text(
                        text = draft.language.displayName,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = MonAssistantColors.EmeraldInk,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            if (!draft.subject.isNullOrBlank()) {
                Text(
                    text = draft.subject,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = MonAssistantColors.InkDark,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Text(
                text = draft.body,
                fontSize = 18.sp,
                lineHeight = 25.sp,
                color = MonAssistantColors.InkDark,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )

            AdaptiveButtonRow {
                AssistantButton(
                    text = "Relire",
                    onClick = onOpen,
                    icon = Icons.AutoMirrored.Rounded.VolumeUp,
                    minHeight = 54.dp
                )
                AssistantButton(
                    text = if (justCopied) "Copié !" else "Copier",
                    onClick = onCopy,
                    role = AssistantButtonRole.OUTLINE,
                    icon = if (justCopied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                    minHeight = 54.dp
                )
            }
        }
    }
}

private fun copyDraft(context: Context, draft: DraftMessage) {
    val text = if (!draft.subject.isNullOrBlank()) {
        "${draft.subject}\n\n${draft.body}"
    } else {
        draft.body
    }
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("Brouillon Mon Assistant", text))
}
