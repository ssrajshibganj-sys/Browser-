package com.example.bot

/**
 * Sequential workflow stages for the Claude -> Google AI Studio (Gemini 3.8 Flash TTS) Bot.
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
    PASTING_SCRIPT(7, "Pasting script into speech box"),
    CLICKING_RUN(8, "Tapping Run button"),
    COMPLETED_VIDEO_1(8, "Video 1 TTS started — Ready for Video 2"),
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
    val statusMessage: String = "Open Claude in one tab and AI Studio in another tab to begin.",
    val targetModelName: String = "Gemini 3.8 Flash TTS",
    val targetModelId: String = "gemini-3.8-flash-tts",
    val claudeTabId: Int? = null,
    val aiStudioTabId: Int? = null,
    val capturedScript: String = "",
    val scriptWordCount: Int = 0,
    val videoNumber: Int = 1,
    val completedCount: Int = 0,
    val logs: List<BotLogEntry> = emptyList(),
    val errorMessage: String? = null
) {
    val isBusy: Boolean
        get() = isRunning || isWatchingClaude
}
