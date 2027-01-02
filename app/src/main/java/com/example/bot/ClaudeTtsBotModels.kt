package com.example.bot

const val TOTAL_BOT_STEPS = 25

/**
 * Persistent milestone checkpoints so if the user taps Stop at any point,
 * tapping "Resume Bot" / "Run Full Bot" continues cleanly from the exact stage
 * where it left off without losing any step or repeating completed stages.
 */
enum class BotCheckpoint(val shortLabel: String) {
    NONE("Step 1 · Start"),
    CLAUDE_SENT("Step 3 · Claude Reply"),
    SCRIPT_CAPTURED("Step 4 · AI Studio TTS"),
    AUDIO_DOWNLOADED("Step 15 · Gemini SRT"),
    GEMINI_JSON_COPIED("Step 20 · Arena.ai")
}

/**
 * A prepared JPG/PNG image stored inside the app's persistent Arena Page Images folder,
 * ready to be previewed in the Bot Sheet and uploaded automatically to Arena.ai.
 */
data class ArenaPageImageItem(
    val pageNumber: Int,
    val fileName: String,
    val filePath: String,
    val contentUri: String,
    val sizeBytes: Long
)

/**
 * Sequential workflow stages for the full 4-tab Flowra Automation Bot:
 * PDF Folder + Claude Script -> Claude (auto-upload PDF, paste prompt, tap send arrow, copy reply & note page numbers)
 * -> Google AI Studio (Gemini 3.8 Flash TTS, Algenib, Friendly, Pause & Download WAV)
 * -> Google Gemini ("Srt file", auto-upload WAV, "Do same as before", open & copy SRT/JSON)
 * -> Arena.ai (New Chat, Code </> + claude-sonnet-5.6, paste SRT/JSON + Main Prompt, upload Page Images & Send).
 */
enum class BotStep(val stepNumber: Int, val label: String) {
    IDLE(0, "Ready"),
    UPLOADING_PDF_TO_CLAUDE(1, "Uploading PDF to Claude"),
    SENDING_CLAUDE_PROMPT(2, "Pasting script & sending to Claude"),
    WATCHING_CLAUDE(3, "Waiting for Claude script reply"),
    COPYING_SCRIPT(3, "Copying script & page numbers"),
    SWITCHING_TO_AI_STUDIO(4, "Switching to AI Studio tab"),
    OPENING_RUN_SETTINGS(5, "Opening Run settings"),
    OPENING_MODEL_SELECTION(6, "Opening Model selection"),
    SELECTING_AUDIO_TAB(7, "Selecting Audio category"),
    SELECTING_TTS_MODEL(7, "Selecting Gemini 3.8 Flash TTS"),
    CREATING_NEW_DIALOG(8, "Tapping Create new dialog"),
    SELECTING_VOICE_ALGENIB(9, "Selecting voice: Algenib"),
    SELECTING_STYLE_FRIENDLY(10, "Selecting style: Friendly"),
    PASTING_SCRIPT(11, "Pasting script into speech box"),
    CLICKING_RUN(12, "Tapping Run button"),
    WAITING_AND_PAUSING_AUDIO(13, "Generating audio (auto-pausing playback)"),
    DOWNLOADING_AUDIO(14, "Downloading generated audio"),
    SWITCHING_TO_GEMINI(15, "Switching to Gemini tab"),
    OPENING_GEMINI_SRT_CHAT(16, "Opening pinned 'Srt file' chat"),
    UPLOADING_AUDIO_TO_GEMINI(17, "Uploading audio & sending prompt"),
    WAITING_FOR_GEMINI_JSON(18, "Waiting for Gemini SRT/JSON"),
    COPYING_GEMINI_JSON(19, "Opening & copying SRT/JSON file"),
    SWITCHING_TO_ARENA(20, "Switching to Arena.ai tab"),
    OPENING_ARENA_NEW_CHAT(21, "Opening New Chat in Arena.ai"),
    SELECTING_ARENA_MODEL(22, "Selecting claude-sonnet-5.6 (Code)"),
    PASTING_ARENA_PROMPT(23, "Pasting SRT/JSON + Main Prompt"),
    UPLOADING_ARENA_PDF_PAGES(24, "Uploading Page Images to Arena.ai"),
    SENDING_ARENA_PROMPT(25, "Sending prompt in Arena.ai"),
    COMPLETED_VIDEO_1(25, "Complete! Claude -> AI Studio -> Gemini -> Arena done"),
    ERROR(0, "Stopped with error")
}

data class BotLogEntry(
    val id: Long = System.nanoTime(),
    val timestampLabel: String,
    val message: String,
    val isError: Boolean = false
)

data class ClaudeTtsBotState(
    val isRunning: Boolean = false,
    val isWatchingClaude: Boolean = false,
    val currentStep: BotStep = BotStep.IDLE,
    val selectedStartStage: Int = 1,
    val resumeCheckpoint: BotCheckpoint = BotCheckpoint.NONE,
    val pausedAtStepLabel: String = "",
    val statusMessage: String = "Upload a PDF in PDF Folder & tap Run Full Bot.",
    val targetModelName: String = "Gemini 3.8 Flash TTS",
    val targetModelId: String = "gemini-3.8-flash-tts",
    val targetVoiceName: String = "Algenib",
    val targetStyleName: String = "Friendly",
    val geminiChatName: String = "Srt file",
    val geminiPromptText: String = "Do same as before",
    val arenaTargetModel: String = "claude-sonnet-5.6",
    val arenaTargetModality: String = "Code",
    val selectedPdfName: String = "",
    val selectedPdfUri: String = "",
    val selectedPdfSizeBytes: Long = 0L,
    val claudePromptScript: String = "",
    val arenaMainPrompt: String = "",
    val arenaAutoSend: Boolean = true,
    val detectedVideoPagesSpec: String = "",
    val lastSlicedPdfName: String = "",
    val arenaPageImages: List<ArenaPageImageItem> = emptyList(),
    val arenaImagesPreparedForSpec: String = "",
    val claudeTabId: Int? = null,
    val aiStudioTabId: Int? = null,
    val geminiTabId: Int? = null,
    val arenaTabId: Int? = null,
    val capturedScript: String = "",
    val scriptWordCount: Int = 0,
    val downloadedAudioName: String = "",
    val downloadedAudioUri: String = "",
    val geminiOutputTitle: String = "",
    val geminiOutputText: String = "",
    val videoNumber: Int = 1,
    val completedCount: Int = 0,
    val logs: List<BotLogEntry> = emptyList(),
    val errorMessage: String? = null
) {
    val isBusy: Boolean
        get() = isRunning || isWatchingClaude

    val hasSelectedPdf: Boolean
        get() = selectedPdfUri.isNotBlank()

    val hasResumeCheckpoint: Boolean
        get() = resumeCheckpoint != BotCheckpoint.NONE
}
