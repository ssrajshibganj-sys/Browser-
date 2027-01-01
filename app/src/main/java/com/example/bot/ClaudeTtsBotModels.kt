package com.example.bot

/**
 * Sequential workflow stages for the full 3-tab Flowra Automation Bot:
 * Claude -> Google AI Studio (Gemini 3.8 Flash TTS, Algenib, Friendly, Pause & Download WAV)
 * -> Google Gemini ("Srt file", auto-upload WAV, "Do same as before", open & copy JSON).
 */
enum class BotStep(val stepNumber: Int, val label: String) {
    IDLE(0, "Ready"),
    WATCHING_CLAUDE(1, "Watching Claude for Video 1 script"),
    COPYING_SCRIPT(1, "Copying script from Claude"),
    SWITCHING_TO_AI_STUDIO(2, "Switching to AI Studio tab"),
    OPENING_RUN_SETTINGS(3, "Opening Run settings"),
    OPENING_MODEL_SELECTION(4, "Opening Model selection"),
    SELECTING_AUDIO_TAB(5, "Selecting Audio category"),
    SELECTING_TTS_MODEL(5, "Selecting Gemini 3.8 Flash TTS"),
    CREATING_NEW_DIALOG(6, "Tapping Create new dialog"),
    SELECTING_VOICE_ALGENIB(7, "Selecting voice: Algenib"),
    SELECTING_STYLE_FRIENDLY(8, "Selecting style: Friendly"),
    PASTING_SCRIPT(9, "Pasting script into speech box"),
    CLICKING_RUN(10, "Tapping Run button"),
    WAITING_AND_PAUSING_AUDIO(11, "Generating audio (auto-pausing playback)"),
    DOWNLOADING_AUDIO(12, "Downloading generated audio"),
    SWITCHING_TO_GEMINI(13, "Switching to Gemini tab"),
    OPENING_GEMINI_SRT_CHAT(14, "Opening pinned 'Srt file' chat"),
    UPLOADING_AUDIO_TO_GEMINI(15, "Uploading audio & sending prompt"),
    WAITING_FOR_GEMINI_JSON(16, "Waiting for Gemini word-timing JSON"),
    COPYING_GEMINI_JSON(17, "Opening & copying JSON file"),
    COMPLETED_VIDEO_1(17, "Complete! Audio & Word-Timing JSON ready"),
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
    val statusMessage: String = "Open Claude, AI Studio, and Gemini tabs to run the full pipeline.",
    val targetModelName: String = "Gemini 3.8 Flash TTS",
    val targetModelId: String = "gemini-3.8-flash-tts",
    val targetVoiceName: String = "Algenib",
    val targetStyleName: String = "Friendly",
    val geminiChatName: String = "Srt file",
    val geminiPromptText: String = "Do same as before",
    val claudeTabId: Int? = null,
    val aiStudioTabId: Int? = null,
    val geminiTabId: Int? = null,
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
}
