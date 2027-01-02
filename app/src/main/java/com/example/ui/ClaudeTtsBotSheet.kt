package com.example.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.bot.ArenaPageImageItem
import com.example.bot.BotStep
import com.example.bot.ClaudeTtsBotState
import com.example.bot.TOTAL_BOT_STEPS
import com.example.ui.theme.ChromeEmeraldShield
import com.example.ui.theme.ChromeErrorRed
import com.example.ui.theme.JetBrainsMonoFont
import java.io.File
import kotlin.math.roundToInt

private data class PipelineStepDisplay(
    val stageNumber: Int,
    val minStepNumber: Int,
    val maxStepNumber: Int,
    val title: String,
    val detail: String
)

private val FULL_PIPELINE_STEPS = listOf(
    PipelineStepDisplay(1, 1, 2, "1. PDF Folder + Claude Script -> Send", "Auto-uploads PDF, pastes prompt & taps Send arrow in Claude"),
    PipelineStepDisplay(2, 3, 3, "2. Copy script from Claude", "Waits for Claude reply & copies generated script"),
    PipelineStepDisplay(3, 4, 7, "3. AI Studio -> Gemini 3.8 Flash TTS", "Playground -> Run settings -> Audio -> gemini-3.8-flash-tts"),
    PipelineStepDisplay(4, 8, 8, "4. Create new dialog", "Opens Speech Dialog editor"),
    PipelineStepDisplay(5, 9, 10, "5. Voice: Algenib · Style: Friendly", "Changes Speaker 1 from Fola to Algenib & sets Friendly style"),
    PipelineStepDisplay(6, 11, 12, "6. Paste script & Run", "Pastes script into speech box & taps Run"),
    PipelineStepDisplay(7, 13, 14, "7. Auto-Pause & Download WAV", "Silences auto-play audio & downloads finished voice file"),
    PipelineStepDisplay(8, 15, 16, "8. Gemini -> Pinned 'Srt file' chat", "Switches to gemini.google.com & opens 'Srt file'"),
    PipelineStepDisplay(9, 17, 18, "9. Upload WAV & 'Do same as before'", "Auto-uploads audio, sends prompt & waits for SRT/JSON"),
    PipelineStepDisplay(10, 19, 19, "10. Open & Copy full SRT/JSON", "Opens WORD_TIMING/SRT & saves it in Bot section below"),
    PipelineStepDisplay(11, 20, 22, "11. Arena.ai -> New Chat + claude-sonnet-5.6", "Opens fresh New Chat & selects </> Code + claude-sonnet-5.6"),
    PipelineStepDisplay(12, 23, 25, "12. Paste SRT/JSON + Main Prompt + Page Images", "Pastes SRT/JSON + Main Prompt, uploads JPGs from Arena Page Images Folder & sends")
)

private const val BOT_HUD_PREFS = "flowra_bot_hud_prefs"
private const val BOT_HUD_KEY_X_FRAC = "hud_x_frac"
private const val BOT_HUD_KEY_Y_FRAC = "hud_y_frac"

/**
 * Compact, freely draggable floating Bot HUD pill shown over the browser viewport while the bot
 * is running. Shows completed task count & current step number, and remembers wherever the user drags it.
 */
@Composable
fun ClaudeTtsBotFloatingHud(
    state: ClaudeTtsBotState,
    onOpenSheet: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!state.isBusy) return

    val context = LocalContext.current
    val density = LocalDensity.current
    val prefs = remember(context) {
        context.getSharedPreferences(BOT_HUD_PREFS, Context.MODE_PRIVATE)
    }

    BoxWithConstraints(modifier = modifier) {
        val parentWidthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val parentHeightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val marginPx = with(density) { 8.dp.toPx() }

        var hudWidthPx by remember { mutableIntStateOf(0) }
        var hudHeightPx by remember { mutableIntStateOf(0) }
        var initialized by remember { mutableStateOf(false) }
        var isDragging by remember { mutableStateOf(false) }

        var offsetX by remember { mutableFloatStateOf(marginPx) }
        var offsetY by remember { mutableFloatStateOf(marginPx) }

        val maxX = (parentWidthPx - hudWidthPx - marginPx).coerceAtLeast(marginPx)
        val maxY = (parentHeightPx - hudHeightPx - marginPx).coerceAtLeast(marginPx)
        val latestMaxX by rememberUpdatedState(maxX)
        val latestMaxY by rememberUpdatedState(maxY)

        LaunchedEffect(hudWidthPx, hudHeightPx, parentWidthPx, parentHeightPx) {
            if (hudWidthPx > 0 && hudHeightPx > 0) {
                if (!initialized) {
                    val savedXFrac = prefs.getFloat(BOT_HUD_KEY_X_FRAC, 0.96f).coerceIn(0f, 1f)
                    val savedYFrac = prefs.getFloat(BOT_HUD_KEY_Y_FRAC, 0.14f).coerceIn(0f, 1f)
                    offsetX = (marginPx + (maxX - marginPx) * savedXFrac).coerceIn(marginPx, maxX)
                    offsetY = (marginPx + (maxY - marginPx) * savedYFrac).coerceIn(marginPx, maxY)
                    initialized = true
                } else {
                    offsetX = offsetX.coerceIn(marginPx, maxX)
                    offsetY = offsetY.coerceIn(marginPx, maxY)
                }
            }
        }

        val currentStepNum = state.currentStep.stepNumber.coerceIn(1, TOTAL_BOT_STEPS)
        val completedSteps = (currentStepNum - 1).coerceAtLeast(0)
        val compactCounterLabel = if (state.isWatchingClaude && state.currentStep == BotStep.WATCHING_CLAUDE) {
            "Done $completedSteps · #$currentStepNum/$TOTAL_BOT_STEPS"
        } else {
            "Done $completedSteps · #$currentStepNum/$TOTAL_BOT_STEPS"
        }

        Surface(
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
            tonalElevation = if (isDragging) 10.dp else 6.dp,
            shadowElevation = if (isDragging) 12.dp else 6.dp,
            modifier = Modifier
                .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
                .onSizeChanged { size ->
                    hudWidthPx = size.width
                    hudHeightPx = size.height
                }
                .wrapContentWidth()
                .widthIn(min = 132.dp, max = 216.dp)
                .border(
                    width = 1.dp,
                    color = if (isDragging) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        ChromeEmeraldShield.copy(alpha = 0.55f)
                    },
                    shape = RoundedCornerShape(22.dp)
                )
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { isDragging = true },
                        onDragEnd = {
                            isDragging = false
                            val spanX = (latestMaxX - marginPx).coerceAtLeast(1f)
                            val spanY = (latestMaxY - marginPx).coerceAtLeast(1f)
                            prefs.edit()
                                .putFloat(BOT_HUD_KEY_X_FRAC, ((offsetX - marginPx) / spanX).coerceIn(0f, 1f))
                                .putFloat(BOT_HUD_KEY_Y_FRAC, ((offsetY - marginPx) / spanY).coerceIn(0f, 1f))
                                .apply()
                        },
                        onDragCancel = { isDragging = false },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            offsetX = (offsetX + dragAmount.x).coerceIn(marginPx, latestMaxX)
                            offsetY = (offsetY + dragAmount.y).coerceIn(marginPx, latestMaxY)
                        }
                    )
                }
                .clickable(onClick = onOpenSheet)
                .testTag("claude_tts_bot_hud")
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 5.dp, bottom = 5.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.DragIndicator,
                    contentDescription = "Drag bot status",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(3.dp))
                CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    color = ChromeEmeraldShield,
                    modifier = Modifier.size(13.dp)
                )
                Spacer(modifier = Modifier.width(7.dp))
                Column(modifier = Modifier.weight(1f, fill = false)) {
                    Text(
                        text = compactCounterLabel,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            lineHeight = 13.sp
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = state.currentStep.label,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 9.5.sp,
                            lineHeight = 11.sp
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(ChromeErrorRed.copy(alpha = 0.16f))
                        .clickable(onClick = onStop)
                ) {
                    Icon(
                        imageVector = Icons.Default.Stop,
                        contentDescription = "Stop bot",
                        tint = ChromeErrorRed,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun ClaudeTtsBotSheet(
    state: ClaudeTtsBotState,
    onPickPdf: () -> Unit,
    onClearPdf: () -> Unit,
    onClaudePromptScriptChange: (String) -> Unit,
    onOpenClaudeTab: () -> Unit,
    onOpenAiStudioTab: () -> Unit,
    onOpenGeminiTab: () -> Unit,
    onOpenArenaTab: () -> Unit,
    onArenaMainPromptChange: (String) -> Unit,
    onDetectedVideoPagesSpecChange: (String) -> Unit,
    onArenaAutoSendChange: (Boolean) -> Unit,
    onPrepareArenaImages: () -> Unit,
    onAddManualArenaImages: () -> Unit,
    onRemoveArenaImage: (String) -> Unit,
    onClearArenaImages: () -> Unit,
    onRunFullBot: (forceRestartFromStep1: Boolean) -> Unit,
    onSelectStartStage: (Int) -> Unit,
    onCapturedScriptChange: (String) -> Unit,
    onStopBot: () -> Unit,
    onResetBot: () -> Unit,
    onCopyText: (label: String, text: String) -> Unit,
    onDismiss: () -> Unit
) {
    var editableScript by remember(state.capturedScript) {
        mutableStateOf(state.capturedScript)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 4.dp,
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .testTag("claude_tts_bot_sheet")
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Header
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 14.dp)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (state.isBusy) {
                                    ChromeEmeraldShield.copy(alpha = 0.2f)
                                } else {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                                }
                            )
                    ) {
                        Icon(
                            imageVector = Icons.Default.SmartToy,
                            contentDescription = null,
                            tint = if (state.isBusy) ChromeEmeraldShield else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Claude -> AI Studio -> Gemini -> Arena",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Video ${state.videoNumber} · ${state.targetVoiceName} · ${state.arenaTargetModel} · v12",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("close_bot_sheet_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close bot sheet"
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Column(
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 18.dp, vertical = 16.dp)
                ) {
                    // 1. Live Status Banner
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = when {
                            state.currentStep == BotStep.ERROR -> ChromeErrorRed.copy(alpha = 0.12f)
                            state.currentStep == BotStep.COMPLETED_VIDEO_1 -> ChromeEmeraldShield.copy(alpha = 0.12f)
                            else -> MaterialTheme.colorScheme.surfaceContainerHighest
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(14.dp)
                        ) {
                            when {
                                state.isBusy -> CircularProgressIndicator(
                                    strokeWidth = 2.4.dp,
                                    modifier = Modifier.size(20.dp)
                                )
                                state.currentStep == BotStep.ERROR -> Icon(
                                    imageVector = Icons.Default.ErrorOutline,
                                    contentDescription = null,
                                    tint = ChromeErrorRed,
                                    modifier = Modifier.size(22.dp)
                                )
                                state.currentStep == BotStep.COMPLETED_VIDEO_1 -> Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = ChromeEmeraldShield,
                                    modifier = Modifier.size(22.dp)
                                )
                                else -> Icon(
                                    imageVector = Icons.Default.SmartToy,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = state.currentStep.label,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = state.statusMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    // 1.5. PDF Folder + Claude Script Automation Section (top-priority hands-free launcher)
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (state.hasSelectedPdf) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                width = 1.dp,
                                color = if (state.hasSelectedPdf) {
                                    ChromeEmeraldShield.copy(alpha = 0.65f)
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant
                                },
                                shape = RoundedCornerShape(16.dp)
                            )
                            .testTag("pdf_folder_section")
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(14.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.FolderOpen,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "PDF Folder",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                    )
                                }
                                Text(
                                    text = if (state.hasSelectedPdf) "PDF Ready" else "Upload PDF",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (state.hasSelectedPdf) ChromeEmeraldShield else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            if (state.hasSelectedPdf) {
                                val sizeLabel = remember(state.selectedPdfSizeBytes) {
                                    val bytes = state.selectedPdfSizeBytes
                                    when {
                                        bytes >= 1024L * 1024L -> String.format("%.2f MB", bytes / (1024.0 * 1024.0))
                                        bytes >= 1024L -> "${bytes / 1024L} KB"
                                        bytes > 0L -> "$bytes B"
                                        else -> "PDF Document"
                                    }
                                }
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .border(
                                            width = 1.dp,
                                            color = ChromeEmeraldShield.copy(alpha = 0.45f),
                                            shape = RoundedCornerShape(12.dp)
                                        )
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.PictureAsPdf,
                                            contentDescription = null,
                                            tint = ChromeErrorRed,
                                            modifier = Modifier.size(22.dp)
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = state.selectedPdfName.ifBlank { "document.pdf" },
                                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = sizeLabel,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Text(
                                            text = "Change",
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier
                                                .clickable(enabled = !state.isBusy, onClick = onPickPdf)
                                                .padding(horizontal = 6.dp, vertical = 4.dp)
                                        )
                                        IconButton(
                                            onClick = onClearPdf,
                                            enabled = !state.isBusy,
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = "Remove PDF",
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            } else {
                                OutlinedButton(
                                    onClick = onPickPdf,
                                    enabled = !state.isBusy,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(46.dp)
                                        .testTag("bot_upload_pdf_button")
                                ) {
                                    Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Upload PDF to Folder", fontWeight = FontWeight.SemiBold)
                                }
                            }

                            // Directly below PDF upload: "Claude Script" custom prompt text box
                            Text(
                                text = "Claude Script",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                            )
                            OutlinedTextField(
                                value = state.claudePromptScript,
                                onValueChange = onClaudePromptScriptChange,
                                enabled = !state.isBusy,
                                placeholder = {
                                    Text("Paste your prompt/instructions to send with the PDF into Claude...")
                                },
                                minLines = 3,
                                maxLines = 5,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("claude_script_prompt_input")
                            )
                        }
                    }

                    // 1.75. Arena.ai Main Prompt Section (pasted right after SRT/JSON in New Chat)
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (state.arenaMainPrompt.isNotBlank()) {
                            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.22f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                width = 1.dp,
                                color = if (state.arenaMainPrompt.isNotBlank()) {
                                    ChromeEmeraldShield.copy(alpha = 0.55f)
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant
                                },
                                shape = RoundedCornerShape(16.dp)
                            )
                            .testTag("arena_main_prompt_section")
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(14.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.Code,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Column {
                                        Text(
                                            text = "Main Prompt",
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                        )
                                        Text(
                                            text = "Arena.ai · ${state.arenaTargetModel} · ${state.arenaTargetModality} (</>)",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Text(
                                    text = if (state.arenaMainPrompt.isNotBlank()) "Saved" else "Optional",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (state.arenaMainPrompt.isNotBlank()) {
                                        ChromeEmeraldShield
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }

                            OutlinedTextField(
                                value = state.arenaMainPrompt,
                                onValueChange = onArenaMainPromptChange,
                                enabled = !state.isBusy,
                                placeholder = {
                                    Text("Paste your Main Prompt here (auto-pasted right after SRT/JSON in Arena.ai New Chat)...")
                                },
                                minLines = 3,
                                maxLines = 6,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("arena_main_prompt_input")
                            )

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Auto-send in Arena.ai",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
                                    )
                                    Text(
                                        text = "Automatically tap Send after pasting SRT/JSON + Main Prompt + Page Images",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Switch(
                                    checked = state.arenaAutoSend,
                                    onCheckedChange = onArenaAutoSendChange,
                                    enabled = !state.isBusy,
                                    modifier = Modifier.testTag("arena_auto_send_switch")
                                )
                            }
                        }
                    }

                    // 1.85. Dedicated Arena Page Images Folder (stores converted PDF page JPGs & uploads them directly to Arena.ai)
                    val arenaImagesCount = state.arenaPageImages.size
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (arenaImagesCount > 0) {
                            ChromeEmeraldShield.copy(alpha = 0.08f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                width = 1.dp,
                                color = if (arenaImagesCount > 0) {
                                    ChromeEmeraldShield.copy(alpha = 0.55f)
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant
                                },
                                shape = RoundedCornerShape(16.dp)
                            )
                            .testTag("arena_page_images_section")
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(14.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Image,
                                        contentDescription = null,
                                        tint = if (arenaImagesCount > 0) ChromeEmeraldShield else MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Column {
                                        Text(
                                            text = "Arena Page Images Folder",
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                        )
                                        Text(
                                            text = "PDF pages saved here as JPGs & auto-uploaded to Arena.ai",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (arenaImagesCount > 0) "$arenaImagesCount JPG Ready" else "Auto / Empty",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (arenaImagesCount > 0) {
                                        ChromeEmeraldShield
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }

                            OutlinedTextField(
                                value = state.detectedVideoPagesSpec,
                                onValueChange = onDetectedVideoPagesSpecChange,
                                enabled = !state.isBusy,
                                singleLine = true,
                                label = { Text("PDF Page Numbers (Auto-noted from Claude)") },
                                placeholder = {
                                    Text("e.g. 1-4 or 2, 5-7")
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("arena_video_pages_input")
                            )

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                OutlinedButton(
                                    onClick = onPrepareArenaImages,
                                    enabled = state.hasSelectedPdf &&
                                        state.detectedVideoPagesSpec.isNotBlank() &&
                                        !state.isBusy,
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(38.dp)
                                        .testTag("bot_extract_arena_images_button")
                                ) {
                                    Icon(Icons.Default.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text("Extract JPGs", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                                }
                                OutlinedButton(
                                    onClick = onAddManualArenaImages,
                                    enabled = !state.isBusy,
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(38.dp)
                                        .testTag("bot_add_arena_images_button")
                                ) {
                                    Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text("Add Image", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                                }
                                if (arenaImagesCount > 0) {
                                    IconButton(
                                        onClick = onClearArenaImages,
                                        enabled = !state.isBusy,
                                        modifier = Modifier
                                            .size(38.dp)
                                            .testTag("bot_clear_arena_images_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.DeleteSweep,
                                            contentDescription = "Clear Arena images",
                                            tint = ChromeErrorRed,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }

                            if (state.arenaPageImages.isNotEmpty()) {
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    items(
                                        items = state.arenaPageImages,
                                        key = { it.filePath }
                                    ) { imageItem ->
                                        ArenaPageImageThumbCard(
                                            item = imageItem,
                                            enabled = !state.isBusy,
                                            onRemove = { onRemoveArenaImage(imageItem.filePath) }
                                        )
                                    }
                                }
                            } else {
                                Text(
                                    text = "When Claude lists page numbers for Video ${state.videoNumber}, the bot automatically saves those PDF pages here as JPG images and uploads them directly into Arena.ai.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    // 2. ONE Single Unified Primary Action: Run Full Bot / Run From Step N / Resume Bot / Stop Bot
                    if (state.isBusy) {
                        Button(
                            onClick = onStopBot,
                            colors = ButtonDefaults.buttonColors(containerColor = ChromeErrorRed),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                                .testTag("bot_stop_button")
                        ) {
                            Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Stop Running Bot", fontWeight = FontWeight.Bold)
                        }
                    } else if (state.selectedStartStage > 1) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Button(
                                onClick = {
                                    onRunFullBot(false)
                                    onDismiss()
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = ChromeEmeraldShield),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp)
                                    .testTag("bot_run_full_button")
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Run From Step ${state.selectedStartStage}",
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "Selected start: Step ${state.selectedStartStage} -> Step 12",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ChromeEmeraldShield,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                OutlinedButton(
                                    onClick = { onSelectStartStage(1) },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier
                                        .height(34.dp)
                                        .testTag("bot_reset_start_step_button")
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Reset Step 1", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    } else if (state.hasResumeCheckpoint) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Button(
                                onClick = {
                                    onRunFullBot(false)
                                    onDismiss()
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = ChromeEmeraldShield),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp)
                                    .testTag("bot_run_full_button")
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Resume Bot (${state.resumeCheckpoint.shortLabel})",
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "Saved checkpoint: ${state.pausedAtStepLabel.ifBlank { state.resumeCheckpoint.shortLabel }}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                OutlinedButton(
                                    onClick = {
                                        onRunFullBot(true)
                                        onDismiss()
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier
                                        .height(34.dp)
                                        .testTag("bot_restart_step1_button")
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Start Step 1", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    } else {
                        Button(
                            onClick = {
                                onRunFullBot(false)
                                onDismiss()
                            },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                                .testTag("bot_run_full_button")
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Run Full Bot", fontWeight = FontWeight.Bold)
                        }
                    }

                    // 3. Paired Browser Tabs (Claude + AI Studio + Gemini + Arena.ai)
                    Text(
                        text = "Connected Browser Tabs (4)",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            TabLinkCard(
                                title = "Claude",
                                subtitle = if (state.claudeTabId != null) "#${state.claudeTabId}" else "Open",
                                isReady = state.claudeTabId != null,
                                onClick = {
                                    onOpenClaudeTab()
                                    onDismiss()
                                },
                                modifier = Modifier.weight(1f)
                            )
                            TabLinkCard(
                                title = "AI Studio",
                                subtitle = if (state.aiStudioTabId != null) "#${state.aiStudioTabId}" else "Auto",
                                isReady = state.aiStudioTabId != null,
                                onClick = {
                                    onOpenAiStudioTab()
                                    onDismiss()
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            TabLinkCard(
                                title = "Gemini",
                                subtitle = if (state.geminiTabId != null) "#${state.geminiTabId}" else "Auto",
                                isReady = state.geminiTabId != null,
                                onClick = {
                                    onOpenGeminiTab()
                                    onDismiss()
                                },
                                modifier = Modifier.weight(1f)
                            )
                            TabLinkCard(
                                title = "Arena.ai",
                                subtitle = if (state.arenaTabId != null) "#${state.arenaTabId}" else "Auto",
                                isReady = state.arenaTabId != null,
                                onClick = {
                                    onOpenArenaTab()
                                    onDismiss()
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    // 4. Dedicated Section: Gemini Word-Timing JSON / SRT Output
                    val jsonLines = remember(state.geminiOutputText) {
                        if (state.geminiOutputText.isBlank()) 0 else state.geminiOutputText.lines().size
                    }
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (state.geminiOutputText.isNotBlank()) {
                            ChromeEmeraldShield.copy(alpha = 0.08f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                width = 1.dp,
                                color = if (state.geminiOutputText.isNotBlank()) {
                                    ChromeEmeraldShield.copy(alpha = 0.55f)
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant
                                },
                                shape = RoundedCornerShape(16.dp)
                            )
                            .testTag("gemini_json_output_section")
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(14.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Gemini Word-Timing JSON Output",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                    )
                                    Text(
                                        text = if (state.geminiOutputText.isNotBlank()) {
                                            "${state.geminiOutputTitle.ifBlank { "WORD_TIMING.json" }} · $jsonLines lines · ${state.geminiOutputText.length} chars"
                                        } else if (state.downloadedAudioName.isNotBlank()) {
                                            "Audio saved: ${state.downloadedAudioName}"
                                        } else {
                                            "Copied JSON from Gemini ('${state.geminiChatName}') will be stored here."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            if (state.geminiOutputText.isNotBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .border(
                                            width = 1.dp,
                                            color = MaterialTheme.colorScheme.outlineVariant,
                                            shape = RoundedCornerShape(10.dp)
                                        )
                                ) {
                                    Text(
                                        text = state.geminiOutputText.take(650) +
                                            if (state.geminiOutputText.length > 650) "\n... (${state.geminiOutputText.length} total chars)" else "",
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = JetBrainsMonoFont,
                                            fontSize = 11.sp
                                        ),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.padding(10.dp)
                                    )
                                }
                            }

                            Button(
                                onClick = { onCopyText("Word-Timing JSON", state.geminiOutputText) },
                                enabled = state.geminiOutputText.isNotBlank(),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Copy JSON")
                            }
                        }
                    }

                    // 5. Full Automation Pipeline Steps (Single-Select Starting Circles 1..12)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Full Automation Pipeline",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                            )
                            Text(
                                text = "Tap any circle to start automation from that step",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Start: #${state.selectedStartStage}",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = ChromeEmeraldShield,
                            modifier = Modifier.testTag("pipeline_selected_start_label")
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                width = 1.dp,
                                color = MaterialTheme.colorScheme.outlineVariant,
                                shape = RoundedCornerShape(16.dp)
                            )
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            FULL_PIPELINE_STEPS.forEachIndexed { index, stepItem ->
                                val isCompleted =
                                    state.currentStep == BotStep.COMPLETED_VIDEO_1 ||
                                        (state.isBusy && state.currentStep.stepNumber > stepItem.maxStepNumber)
                                val isActive =
                                    state.isBusy &&
                                        state.currentStep.stepNumber in stepItem.minStepNumber..stepItem.maxStepNumber
                                val isSelectedStart = !state.isBusy && state.selectedStartStage == stepItem.stageNumber
                                val isSkippedBeforeStart = !state.isBusy && stepItem.stageNumber < state.selectedStartStage

                                Row(
                                    verticalAlignment = Alignment.Top,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            if (isSelectedStart) {
                                                ChromeEmeraldShield.copy(alpha = 0.13f)
                                            } else {
                                                Color.Transparent
                                            }
                                        )
                                        .clickable(
                                            enabled = !state.isBusy,
                                            onClick = { onSelectStartStage(stepItem.stageNumber) }
                                        )
                                        .padding(horizontal = 6.dp, vertical = 6.dp)
                                        .testTag("pipeline_stage_${stepItem.stageNumber}")
                                ) {
                                    when {
                                        isCompleted -> Icon(
                                            imageVector = Icons.Default.CheckCircle,
                                            contentDescription = "Step ${stepItem.stageNumber} completed",
                                            tint = ChromeEmeraldShield,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        isActive -> CircularProgressIndicator(
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        isSelectedStart -> Icon(
                                            imageVector = Icons.Default.RadioButtonChecked,
                                            contentDescription = "Start from step ${stepItem.stageNumber}",
                                            tint = ChromeEmeraldShield,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        else -> Icon(
                                            imageVector = Icons.Default.RadioButtonUnchecked,
                                            contentDescription = "Select step ${stepItem.stageNumber}",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                                                alpha = if (isSkippedBeforeStart) 0.35f else 0.65f
                                            ),
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text(
                                                text = stepItem.title,
                                                style = MaterialTheme.typography.bodyMedium.copy(
                                                    fontWeight = if (isActive || isCompleted || isSelectedStart) FontWeight.SemiBold else FontWeight.Normal
                                                ),
                                                color = if (isSkippedBeforeStart) {
                                                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.52f)
                                                } else {
                                                    MaterialTheme.colorScheme.onSurface
                                                },
                                                modifier = Modifier.weight(1f)
                                            )
                                            if (isSelectedStart) {
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text(
                                                    text = "START",
                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                        fontWeight = FontWeight.Bold,
                                                        fontSize = 10.sp
                                                    ),
                                                    color = ChromeEmeraldShield
                                                )
                                            }
                                        }
                                        Text(
                                            text = stepItem.detail,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                                                alpha = if (isSkippedBeforeStart) 0.55f else 1f
                                            )
                                        )
                                    }
                                }
                                if (index < FULL_PIPELINE_STEPS.lastIndex) {
                                    HorizontalDivider(
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                                        modifier = Modifier.padding(vertical = 2.dp)
                                    )
                                }
                            }
                        }
                    }

                    // 6. Captured Script Preview (used automatically by the single Run/Resume Full Bot button)
                    Text(
                        text = "Captured Claude Script (${state.scriptWordCount} words)",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                    )
                    OutlinedTextField(
                        value = editableScript,
                        onValueChange = {
                            editableScript = it
                            onCapturedScriptChange(it)
                        },
                        enabled = !state.isBusy,
                        placeholder = {
                            Text("Script copied from Claude will appear here (saved automatically for Resume).")
                        },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        onClick = { onCopyText("Script", editableScript) },
                        enabled = editableScript.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Copy Script")
                    }

                    // 7. Reserved Video 2 Trigger Slot
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.65f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = "Video 2 Step — Reserved",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Ready for your next Video 2 automation step whenever you'd like to add it.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    // 8. Activity Log
                    if (state.logs.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "Activity Log",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                            )
                            Text(
                                text = "Reset",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.clickable(onClick = onResetBot)
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLowest,
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(
                                    width = 1.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                    shape = RoundedCornerShape(12.dp)
                                )
                        ) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(12.dp)
                            ) {
                                state.logs.take(16).forEach { entry ->
                                    Text(
                                        text = "[${entry.timestampLabel}] ${entry.message}",
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = JetBrainsMonoFont,
                                            fontSize = 11.sp
                                        ),
                                        color = if (entry.isError) ChromeErrorRed else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TabLinkCard(
    title: String,
    subtitle: String,
    isReady: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier
            .border(
                width = 1.dp,
                color = if (isReady) ChromeEmeraldShield.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outlineVariant,
                shape = RoundedCornerShape(14.dp)
            )
            .clickable(onClick = onClick)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isReady) ChromeEmeraldShield else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = Icons.Default.OpenInNew,
                contentDescription = "Open $title",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

@Composable
private fun ArenaPageImageThumbCard(
    item: ArenaPageImageItem,
    enabled: Boolean,
    onRemove: () -> Unit
) {
    val thumbBitmap: Bitmap? = remember(item.filePath, item.sizeBytes) {
        decodeThumbBitmap(item.filePath, reqSizePx = 220)
    }
    val sizeKb = ((item.sizeBytes + 1023L) / 1024L).coerceAtLeast(1L)
    val badgeText = if (item.pageNumber > 0) "P${item.pageNumber}" else "IMG"

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .width(82.dp)
            .border(
                width = 1.dp,
                color = ChromeEmeraldShield.copy(alpha = 0.45f),
                shape = RoundedCornerShape(12.dp)
            )
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(82.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            ) {
                if (thumbBitmap != null) {
                    Image(
                        bitmap = thumbBitmap.asImageBitmap(),
                        contentDescription = item.fileName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Image,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .size(28.dp)
                            .align(Alignment.Center)
                    )
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(4.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 5.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = Color.White
                    )
                }
                if (enabled) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(3.dp)
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.72f))
                            .clickable(onClick = onRemove)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Remove image",
                            tint = Color.White,
                            modifier = Modifier.size(12.dp)
                        )
                    }
                }
            }
            Text(
                text = "${sizeKb}KB",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
            )
        }
    }
}

private fun decodeThumbBitmap(filePath: String, reqSizePx: Int): Bitmap? {
    val file = File(filePath)
    if (!file.exists() || !file.isFile || file.length() <= 0L) return null
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(filePath, bounds)
        val maxDim = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
        var sample = 1
        while (maxDim / (sample * 2) >= reqSizePx) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        BitmapFactory.decodeFile(filePath, opts)
    } catch (_: Exception) {
        null
    }
}
