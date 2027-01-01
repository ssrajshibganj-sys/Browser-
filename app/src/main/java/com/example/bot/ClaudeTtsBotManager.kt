package com.example.bot

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.webkit.WebView
import com.example.WebViewManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

data class BotCompletedDownload(
    val fileName: String,
    val mimeType: String,
    val uri: Uri,
    val sizeBytes: Long
)

/**
 * Orchestrates the full 3-tab Flowra Automation Bot:
 * 1. Claude (claude.ai): Copy latest Video 1 script (auto-watch or instant).
 * 2. Google AI Studio (aistudio.google.com):
 *    - Playground -> Run settings -> Model selection -> Audio -> Gemini 3.8 Flash TTS
 *    - Create new dialog -> Speaker 1 voice "Algenib" -> Style "Friendly"
 *    - Paste script -> Run -> Auto-pause playback -> Wait for audio -> Download WAV
 * 3. Google Gemini (gemini.google.com):
 *    - Switch automatically once WAV download completes
 *    - Open top-left menu -> Pinned "Srt file" chat
 *    - Silently auto-upload downloaded WAV via WebView file-chooser hook -> Send "Do same as before"
 *    - Wait for response -> Open latest JSON file card -> Copy full untruncated JSON to Bot section & Clipboard
 */
class ClaudeTtsBotManager private constructor(private val appContext: Context) {

    private val botScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var activeJob: Job? = null

    private val _state = MutableStateFlow(ClaudeTtsBotState())
    val state: StateFlow<ClaudeTtsBotState> = _state.asStateFlow()

    @Volatile
    private var cachedBotJs: String? = null

    @Volatile
    private var awaitingAudioDownload: Boolean = false

    @Volatile
    private var audioDownloadDeferred: CompletableDeferred<BotCompletedDownload>? = null

    private val pendingAutoUploadUriRef = AtomicReference<Uri?>(null)

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    companion object {
        const val CLAUDE_DEFAULT_URL = "https://claude.ai/new"
        const val AI_STUDIO_DEFAULT_URL = "https://aistudio.google.com/prompts/new_chat"
        const val GEMINI_DEFAULT_URL = "https://gemini.google.com/app"
        private const val BOT_JS_VERSION = 3

        @Volatile
        private var instance: ClaudeTtsBotManager? = null

        fun getInstance(context: Context): ClaudeTtsBotManager {
            return instance ?: synchronized(this) {
                instance ?: ClaudeTtsBotManager(context.applicationContext).also { instance = it }
            }
        }
    }

    fun isTabKeptAliveByBot(tabId: Int): Boolean {
        val current = _state.value
        if (!current.isBusy) return false
        return tabId == current.claudeTabId || tabId == current.aiStudioTabId || tabId == current.geminiTabId
    }

    /**
     * Called by WebViewManager when a download starts: skips the "Ask before download" dialog
     * while the bot is automatically downloading the generated AI Studio TTS audio.
     */
    fun shouldAutoConfirmBotDownload(): Boolean = awaitingAudioDownload

    /**
     * Called by DownloadBridge when any download finishes saving to storage.
     */
    fun onDownloadCompleted(fileName: String, mimeType: String, savedUri: Uri, sizeBytes: Long) {
        if (!awaitingAudioDownload) return
        val lowerName = fileName.lowercase(Locale.US)
        val lowerMime = mimeType.lowercase(Locale.US)
        val isLikelyAudio = lowerMime.startsWith("audio/") ||
            lowerName.endsWith(".wav") ||
            lowerName.endsWith(".mp3") ||
            lowerName.endsWith(".ogg") ||
            lowerName.endsWith(".m4a") ||
            lowerName.endsWith(".flac") ||
            lowerName.endsWith(".aac") ||
            sizeBytes > 1024L
        if (!isLikelyAudio) return

        val completed = BotCompletedDownload(
            fileName = fileName,
            mimeType = mimeType,
            uri = savedUri,
            sizeBytes = sizeBytes
        )
        _state.update {
            it.copy(
                downloadedAudioName = fileName,
                downloadedAudioUri = savedUri.toString()
            )
        }
        audioDownloadDeferred?.complete(completed)
    }

    /**
     * Called by WebViewManager.handleShowFileChooser() so Gemini's file upload receives
     * the freshly downloaded WAV file automatically with zero manual file-picker interaction.
     */
    fun consumePendingAutoUploadUri(): Uri? = pendingAutoUploadUriRef.getAndSet(null)

    internal fun armPendingAutoUploadUri(uri: Uri?) {
        pendingAutoUploadUriRef.set(uri)
    }

    fun refreshDetectedTabs(webViewManager: WebViewManager) {
        val tabs = webViewManager.tabsState.value
        val claudeTab = tabs.firstOrNull { isClaudeUrl(it.url) }
        val aiStudioTab = tabs.firstOrNull { isAiStudioUrl(it.url) }
        val geminiTab = tabs.firstOrNull { isGeminiUrl(it.url) }
        _state.update {
            it.copy(
                claudeTabId = claudeTab?.id,
                aiStudioTabId = aiStudioTab?.id,
                geminiTabId = geminiTab?.id
            )
        }
    }

    fun openOrFocusClaudeTab(webViewManager: WebViewManager): Int? {
        val existing = webViewManager.tabsState.value.firstOrNull { isClaudeUrl(it.url) }
        if (existing != null) {
            webViewManager.selectTab(existing.id)
            refreshDetectedTabs(webViewManager)
            return existing.id
        }
        val active = webViewManager.tabsState.value.firstOrNull { it.id == webViewManager.activeTabId.value }
        if (active != null && active.url == WebViewManager.NEW_TAB_URL && !active.isIncognito) {
            webViewManager.loadUrlInActiveTab(CLAUDE_DEFAULT_URL)
        } else {
            webViewManager.openNewTab(CLAUDE_DEFAULT_URL, isIncognito = false)
        }
        refreshDetectedTabs(webViewManager)
        return webViewManager.activeTabId.value
    }

    fun openOrFocusAiStudioTab(webViewManager: WebViewManager): Int? {
        val existing = webViewManager.tabsState.value.firstOrNull { isAiStudioUrl(it.url) }
        if (existing != null) {
            webViewManager.selectTab(existing.id)
            refreshDetectedTabs(webViewManager)
            return existing.id
        }
        webViewManager.openNewTab(AI_STUDIO_DEFAULT_URL, isIncognito = false)
        refreshDetectedTabs(webViewManager)
        return webViewManager.activeTabId.value
    }

    fun openOrFocusGeminiTab(webViewManager: WebViewManager): Int? {
        val existing = webViewManager.tabsState.value.firstOrNull { isGeminiUrl(it.url) }
        if (existing != null) {
            webViewManager.selectTab(existing.id)
            refreshDetectedTabs(webViewManager)
            return existing.id
        }
        webViewManager.openNewTab(GEMINI_DEFAULT_URL, isIncognito = false)
        refreshDetectedTabs(webViewManager)
        return webViewManager.activeTabId.value
    }

    fun updateTargetModel(modelName: String, modelId: String) {
        _state.update {
            it.copy(
                targetModelName = modelName.trim().ifBlank { "Gemini 3.8 Flash TTS" },
                targetModelId = modelId.trim().ifBlank { "gemini-3.8-flash-tts" }
            )
        }
    }

    fun injectBotScriptIfApplicable(webView: WebView, url: String?) {
        if (url.isNullOrBlank()) return
        if (!isClaudeUrl(url) && !isAiStudioUrl(url) && !isGeminiUrl(url)) return
        val js = loadBotAssetJs()
        if (js.isNotBlank()) {
            try {
                webView.evaluateJavascript(js, null)
            } catch (_: Exception) {
            }
        }
    }

    fun stopBot() {
        awaitingAudioDownload = false
        audioDownloadDeferred?.cancel()
        audioDownloadDeferred = null
        pendingAutoUploadUriRef.set(null)
        activeJob?.cancel()
        activeJob = null
        _state.update {
            it.copy(
                isRunning = false,
                isWatchingClaude = false,
                currentStep = BotStep.IDLE,
                statusMessage = "Bot stopped by user.",
                errorMessage = null
            )
        }
        appendLog("Bot stopped.")
    }

    fun resetBot() {
        awaitingAudioDownload = false
        audioDownloadDeferred?.cancel()
        audioDownloadDeferred = null
        pendingAutoUploadUriRef.set(null)
        activeJob?.cancel()
        activeJob = null
        _state.update {
            ClaudeTtsBotState(
                targetModelName = it.targetModelName,
                targetModelId = it.targetModelId,
                targetVoiceName = it.targetVoiceName,
                targetStyleName = it.targetStyleName,
                geminiChatName = it.geminiChatName,
                geminiPromptText = it.geminiPromptText,
                claudeTabId = it.claudeTabId,
                aiStudioTabId = it.aiStudioTabId,
                geminiTabId = it.geminiTabId
            )
        }
    }

    fun startAutoWatchClaudeAndRun(webViewManager: WebViewManager) {
        activeJob?.cancel()
        activeJob = botScope.launch {
            try {
                refreshDetectedTabs(webViewManager)
                val claudeTabId = findOrFailClaudeTab(webViewManager) ?: return@launch
                webViewManager.selectTab(claudeTabId)
                webViewManager.reapplyActiveTabVisibility()

                val claudeWebView = webViewManager.getWebViewForTab(claudeTabId)
                if (claudeWebView == null) {
                    failBot("Claude WebView is not ready yet.")
                    return@launch
                }

                ensureBotScriptInjected(claudeWebView)
                val baseline = inspectClaude(claudeWebView)
                val baselineMsgCount = baseline?.optInt("messageCount", 0) ?: 0
                val baselineLength = baseline?.optInt("scriptLength", 0) ?: 0

                _state.update {
                    it.copy(
                        isWatchingClaude = true,
                        isRunning = false,
                        currentStep = BotStep.WATCHING_CLAUDE,
                        statusMessage = "Upload PDF & TXT in Claude and send. Bot will auto-copy once Claude finishes...",
                        errorMessage = null
                    )
                }
                appendLog("Watching Claude tab (#$claudeTabId) for a new Video 1 script...")

                var sawStreamingOrGrowth = false
                var stableTicks = 0
                var lastSeenScript = ""

                for (attempt in 0 until 600) {
                    delay(1000L)
                    val wv = webViewManager.getWebViewForTab(claudeTabId) ?: continue
                    ensureBotScriptInjected(wv)
                    val snapshot = inspectClaude(wv) ?: continue
                    val isStreaming = snapshot.optBoolean("isStreaming", false)
                    val msgCount = snapshot.optInt("messageCount", 0)
                    val script = snapshot.optString("fullScript", "").trim()

                    val hasNewReply =
                        msgCount > baselineMsgCount ||
                            (script.length > baselineLength + 30 && script.length >= 40)

                    if (isStreaming || hasNewReply) {
                        sawStreamingOrGrowth = true
                    }

                    if (isStreaming) {
                        stableTicks = 0
                        lastSeenScript = script
                        _state.update {
                            it.copy(statusMessage = "Claude is generating script (${script.length} chars)...")
                        }
                        continue
                    }

                    if (sawStreamingOrGrowth && script.length >= 25) {
                        if (script == lastSeenScript) {
                            stableTicks++
                        } else {
                            lastSeenScript = script
                            stableTicks = 1
                        }
                        if (stableTicks >= 2) {
                            appendLog("Claude finished generating script (${script.length} chars).")
                            executeFullAutomationPipeline(webViewManager, script)
                            return@launch
                        }
                    }
                }

                failBot("Timed out waiting for Claude response. Tap 'Copy Claude Script & Run Now' once ready.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failBot("Watch failed: ${e.message ?: "Unknown error"}")
            }
        }
    }

    fun copyFromClaudeAndRunNow(webViewManager: WebViewManager) {
        activeJob?.cancel()
        activeJob = botScope.launch {
            try {
                refreshDetectedTabs(webViewManager)
                val claudeTabId = findOrFailClaudeTab(webViewManager) ?: return@launch
                val claudeWebView = webViewManager.getWebViewForTab(claudeTabId)
                if (claudeWebView == null) {
                    failBot("Claude WebView is not available.")
                    return@launch
                }

                _state.update {
                    it.copy(
                        isRunning = true,
                        isWatchingClaude = false,
                        currentStep = BotStep.COPYING_SCRIPT,
                        statusMessage = "Reading latest script from Claude tab...",
                        errorMessage = null
                    )
                }
                appendLog("Extracting latest script from Claude tab (#$claudeTabId)...")

                ensureBotScriptInjected(claudeWebView)
                delay(250L)

                var snapshot = inspectClaude(claudeWebView)
                var waitGuard = 0
                while (snapshot?.optBoolean("isStreaming", false) == true && waitGuard < 120) {
                    _state.update {
                        it.copy(statusMessage = "Waiting for Claude to finish streaming...")
                    }
                    delay(1000L)
                    snapshot = inspectClaude(claudeWebView)
                    waitGuard++
                }

                val extractedScript = snapshot?.optString("fullScript", "")?.trim().orEmpty()
                if (extractedScript.length < 15) {
                    failBot("No script response found on the Claude tab yet. Make sure Claude has replied.")
                    return@launch
                }

                executeFullAutomationPipeline(webViewManager, extractedScript)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failBot("Copy failed: ${e.message ?: "Unknown error"}")
            }
        }
    }

    fun runAiStudioWithScript(webViewManager: WebViewManager, scriptText: String) {
        val clean = scriptText.trim()
        if (clean.isEmpty()) {
            failBot("Script is empty. Copy a script from Claude first.")
            return
        }
        activeJob?.cancel()
        activeJob = botScope.launch {
            try {
                executeFullAutomationPipeline(webViewManager, clean)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failBot("Automation failed: ${e.message ?: "Unknown error"}")
            }
        }
    }

    fun runGeminiStageWithLastAudio(webViewManager: WebViewManager) {
        val uriStr = _state.value.downloadedAudioUri
        val name = _state.value.downloadedAudioName.ifBlank { "generated_audio.wav" }
        if (uriStr.isBlank()) {
            failBot("No downloaded audio file yet. Run the AI Studio TTS pipeline first.")
            return
        }
        val audioUri = try {
            Uri.parse(uriStr)
        } catch (_: Exception) {
            failBot("Saved audio URI is invalid.")
            return
        }
        activeJob?.cancel()
        activeJob = botScope.launch {
            try {
                _state.update {
                    it.copy(
                        isRunning = true,
                        isWatchingClaude = false,
                        errorMessage = null
                    )
                }
                executeGeminiSrtStage(
                    webViewManager = webViewManager,
                    audioDownload = BotCompletedDownload(name, "audio/wav", audioUri, 0L)
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failBot("Gemini SRT step failed: ${e.message ?: "Unknown error"}")
            }
        }
    }

    private suspend fun executeFullAutomationPipeline(
        webViewManager: WebViewManager,
        rawScript: String
    ) {
        val script = sanitizeScriptText(rawScript)
        copyToAndroidClipboard(script)

        val words = script.split(Regex("\\s+")).count { it.isNotBlank() }
        _state.update {
            it.copy(
                isRunning = true,
                isWatchingClaude = false,
                currentStep = BotStep.COPYING_SCRIPT,
                capturedScript = script,
                scriptWordCount = words,
                statusMessage = "Copied Video ${it.videoNumber} script ($words words). Switching to AI Studio...",
                errorMessage = null
            )
        }
        appendLog("Copied script ($words words / ${script.length} chars) to clipboard.")

        // =====================================================================
        // STAGE A: GOOGLE AI STUDIO -> MODEL -> VOICE -> STYLE -> RUN -> PAUSE -> DOWNLOAD
        // =====================================================================
        updateStep(BotStep.SWITCHING_TO_AI_STUDIO, "Switching to Google AI Studio tab...")
        var aiTabId = webViewManager.tabsState.value.firstOrNull { isAiStudioUrl(it.url) }?.id
        if (aiTabId == null) {
            appendLog("AI Studio tab not found — opening $AI_STUDIO_DEFAULT_URL in a new tab.")
            webViewManager.openNewTab(AI_STUDIO_DEFAULT_URL, isIncognito = false)
            delay(700L)
            aiTabId = webViewManager.activeTabId.value
        } else {
            webViewManager.selectTab(aiTabId)
        }

        _state.update { it.copy(aiStudioTabId = aiTabId) }
        webViewManager.reapplyActiveTabVisibility()

        val aiWebView = webViewManager.getWebViewForTab(aiTabId)
        if (aiWebView == null) {
            failBot("Could not access AI Studio WebView.")
            return
        }

        waitForPageReady(aiWebView) { isAiStudioUrl(it) }
        var currentScreen = inspectAiStudioScreen(aiWebView)
        appendLog("AI Studio screen detected: $currentScreen")

        if (currentScreen == "OTHER_AI_STUDIO_PAGE" || currentScreen == "UNKNOWN") {
            appendLog("Not on AI Studio Playground — navigating to Playground...")
            withContext(Dispatchers.Main.immediate) {
                aiWebView.loadUrl(AI_STUDIO_DEFAULT_URL)
            }
            delay(1500L)
            waitForPageReady(aiWebView) { isAiStudioUrl(it) }
            currentScreen = inspectAiStudioScreen(aiWebView)
            appendLog("AI Studio screen after opening Playground: $currentScreen")
        }

        // Steps 3-5: Select Gemini 3.8 Flash TTS if not already in Speech Landing / Dialog Editor
        if (currentScreen != "DIALOG_EDITOR" && currentScreen != "SPEECH_LANDING" && currentScreen != "SPEAKER_SETTINGS") {
            if (currentScreen != "MODEL_SELECTION" && currentScreen != "RUN_SETTINGS_OPEN") {
                updateStep(BotStep.OPENING_RUN_SETTINGS, "Tapping top-right Run settings icon...")
                val openedSettings = runActionWithVerifiedTransition(
                    webView = aiWebView,
                    jsAction = "window.__FlowraTtsBot.aiStudioClickRunSettings()",
                    stepLabel = "Run settings",
                    maxAttempts = 10,
                    verifyDelayMs = 600L
                ) {
                    val scr = inspectAiStudioScreen(aiWebView)
                    scr == "RUN_SETTINGS_OPEN" || scr == "MODEL_SELECTION" || scr == "SPEECH_LANDING" || scr == "DIALOG_EDITOR"
                }
                if (!openedSettings) {
                    failBot("Could not open Run settings drawer from the top-right sliders icon.")
                    return
                }
                appendLog("Verified: Run settings drawer is open.")
                delay(350L)
            }

            currentScreen = inspectAiStudioScreen(aiWebView)

            if (currentScreen == "RUN_SETTINGS_OPEN") {
                updateStep(BotStep.OPENING_MODEL_SELECTION, "Tapping model card to open Model selection...")
                val openedModels = runActionWithVerifiedTransition(
                    webView = aiWebView,
                    jsAction = "window.__FlowraTtsBot.aiStudioClickModelSelectorCard()",
                    stepLabel = "Model selector card",
                    maxAttempts = 12,
                    verifyDelayMs = 650L
                ) {
                    val scr = inspectAiStudioScreen(aiWebView)
                    scr == "MODEL_SELECTION" || scr == "SPEECH_LANDING" || scr == "DIALOG_EDITOR"
                }
                if (!openedModels) {
                    failBot("Could not open Model selection from the Run settings model card.")
                    return
                }
                appendLog("Verified: Model selection modal is open.")
                delay(450L)
            }

            currentScreen = inspectAiStudioScreen(aiWebView)
            val modelName = _state.value.targetModelName
            val modelId = _state.value.targetModelId
            val safeName = JSONObject.quote(modelName)
            val safeId = JSONObject.quote(modelId)

            if (currentScreen == "MODEL_SELECTION") {
                updateStep(BotStep.SELECTING_AUDIO_TAB, "Checking / selecting Audio category...")
                val selectedAudio = runActionWithVerifiedTransition(
                    webView = aiWebView,
                    jsAction = "window.__FlowraTtsBot.aiStudioSelectAudioCategory($safeName, $safeId)",
                    stepLabel = "Audio category chip",
                    maxAttempts = 8,
                    verifyDelayMs = 600L
                ) {
                    val check = evalBotJson(
                        aiWebView,
                        "window.__FlowraTtsBot.aiStudioIsAudioSelectedOrModelVisible($safeName, $safeId)"
                    )
                    check?.optBoolean("ok", false) == true || inspectAiStudioScreen(aiWebView) != "MODEL_SELECTION"
                }
                if (selectedAudio) {
                    appendLog("Verified: Audio category active / TTS model visible.")
                    delay(450L)
                } else {
                    appendLog("Audio chip did not confirm — using model search box fallback.")
                }

                updateStep(BotStep.SELECTING_TTS_MODEL, "Selecting $modelName...")
                val selectedModel = runActionWithVerifiedTransition(
                    webView = aiWebView,
                    jsAction = "window.__FlowraTtsBot.aiStudioSelectTtsModel($safeName, $safeId)",
                    stepLabel = modelName,
                    maxAttempts = 12,
                    verifyDelayMs = 750L
                ) {
                    val scr = inspectAiStudioScreen(aiWebView)
                    scr == "SPEECH_LANDING" || scr == "DIALOG_EDITOR" || scr != "MODEL_SELECTION"
                }
                if (!selectedModel) {
                    failBot("Could not select $modelName ($modelId) inside Model selection.")
                    return
                }
                appendLog("Verified: Selected $modelName ($modelId).")
                delay(900L)
            }
        }

        // Step 6: Tap "+ Create new dialog"
        currentScreen = inspectAiStudioScreen(aiWebView)
        if (currentScreen != "DIALOG_EDITOR" && currentScreen != "SPEAKER_SETTINGS") {
            updateStep(BotStep.CREATING_NEW_DIALOG, "Tapping Create new dialog...")
            val createdDialog = runActionWithVerifiedTransition(
                webView = aiWebView,
                jsAction = "window.__FlowraTtsBot.aiStudioClickCreateNewDialog()",
                stepLabel = "Create new dialog",
                maxAttempts = 16,
                verifyDelayMs = 750L
            ) {
                inspectAiStudioScreen(aiWebView) == "DIALOG_EDITOR"
            }
            if (!createdDialog) {
                failBot("Could not open Speech dialog editor via 'Create new dialog'.")
                return
            }
            appendLog("Verified: Speech dialog editor is open.")
            delay(700L)
        }

        // Step 7: Change Speaker 1 Voice -> "Algenib" (before pasting!)
        val voiceName = _state.value.targetVoiceName
        val safeVoice = JSONObject.quote(voiceName)
        val voiceAlreadyOk = evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioIsVoiceActive($safeVoice)")?.optBoolean("ok", false) == true
        if (!voiceAlreadyOk) {
            updateStep(BotStep.SELECTING_VOICE_ALGENIB, "Opening Speaker 1 settings to select $voiceName...")
            val openedSpeaker = runActionWithVerifiedTransition(
                webView = aiWebView,
                jsAction = "window.__FlowraTtsBot.aiStudioOpenSpeakerSettings($safeVoice)",
                stepLabel = "Speaker 1 pill",
                maxAttempts = 8,
                verifyDelayMs = 600L
            ) {
                inspectAiStudioScreen(aiWebView) == "SPEAKER_SETTINGS" ||
                    evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioIsVoiceActive($safeVoice)")?.optBoolean("ok", false) == true
            }
            if (!openedSpeaker) {
                failBot("Could not open Speaker 1 settings to change voice to $voiceName.")
                return
            }

            if (inspectAiStudioScreen(aiWebView) == "SPEAKER_SETTINGS") {
                updateStep(BotStep.SELECTING_VOICE_ALGENIB, "Selecting voice: $voiceName...")
                val pickedVoice = runActionWithVerifiedTransition(
                    webView = aiWebView,
                    jsAction = "window.__FlowraTtsBot.aiStudioPickVoiceInSpeakerSettings($safeVoice)",
                    stepLabel = "Voice $voiceName",
                    maxAttempts = 12,
                    verifyDelayMs = 650L
                ) {
                    evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioIsVoicePickedInModal($safeVoice)")?.optBoolean("ok", false) == true
                }
                if (!pickedVoice) {
                    failBot("Could not select voice '$voiceName' in Speaker settings.")
                    return
                }
                appendLog("Verified: Selected voice '$voiceName'.")
                delay(350L)

                // Close Speaker settings (X button)
                val closedModal = runActionWithVerifiedTransition(
                    webView = aiWebView,
                    jsAction = "window.__FlowraTtsBot.aiStudioCloseSpeakerSettings()",
                    stepLabel = "Close Speaker settings",
                    maxAttempts = 8,
                    verifyDelayMs = 550L
                ) {
                    inspectAiStudioScreen(aiWebView) != "SPEAKER_SETTINGS"
                }
                if (!closedModal) {
                    failBot("Selected '$voiceName' but could not close Speaker settings modal.")
                    return
                }
                appendLog("Closed Speaker settings — Speaker 1 is now $voiceName.")
                delay(450L)
            }
        } else {
            appendLog("Speaker 1 voice is already '$voiceName'.")
        }

        // Step 8: Change Style -> "Friendly" (before pasting!)
        val styleName = _state.value.targetStyleName
        val safeStyle = JSONObject.quote(styleName)
        val styleAlreadyOk = evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioIsStyleActive($safeStyle)")?.optBoolean("ok", false) == true
        if (!styleAlreadyOk) {
            updateStep(BotStep.SELECTING_STYLE_FRIENDLY, "Opening Style menu to select $styleName...")
            val openedStyle = runActionWithVerifiedTransition(
                webView = aiWebView,
                jsAction = "window.__FlowraTtsBot.aiStudioOpenStyleMenu($safeStyle)",
                stepLabel = "Style menu",
                maxAttempts = 8,
                verifyDelayMs = 550L
            ) {
                val st = evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioIsStyleActive($safeStyle)")
                st?.optBoolean("dropdownOpen", false) == true || st?.optBoolean("ok", false) == true
            }
            if (!openedStyle) {
                failBot("Could not open Style menu in Speech Playground.")
                return
            }

            if (evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioIsStyleActive($safeStyle)")?.optBoolean("ok", false) != true) {
                updateStep(BotStep.SELECTING_STYLE_FRIENDLY, "Selecting style: $styleName...")
                val pickedStyle = runActionWithVerifiedTransition(
                    webView = aiWebView,
                    jsAction = "window.__FlowraTtsBot.aiStudioPickStyleOption($safeStyle)",
                    stepLabel = "Style $styleName",
                    maxAttempts = 8,
                    verifyDelayMs = 550L
                ) {
                    evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioIsStyleActive($safeStyle)")?.optBoolean("ok", false) == true
                }
                if (!pickedStyle) {
                    failBot("Could not select '$styleName' style option.")
                    return
                }
            }
            appendLog("Verified: Voice style set to '$styleName'.")
            delay(400L)
        } else {
            appendLog("Voice style is already '$styleName'.")
        }

        // Step 9: Paste copied script into speech text box
        updateStep(BotStep.PASTING_SCRIPT, "Pasting Video ${_state.value.videoNumber} script into speech box...")
        val quotedScript = JSONObject.quote(script)
        var pastedAndReady = false
        var lastBoxCoords: JSONObject? = null

        for (attempt in 0 until 8) {
            ensureBotScriptInjected(aiWebView)
            val res = evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioPasteScript($quotedScript)")
            if (res != null && res.optDouble("x", 0.0) > 0.0) {
                lastBoxCoords = res
            }
            delay(450L)

            val check = evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioInspectSpeechBoxAndRun()")
            val boxLen = check?.optInt("boxLength", 0) ?: 0
            val runEnabled = check?.optBoolean("runEnabled", false) == true
            if (boxLen >= 10 && runEnabled) {
                pastedAndReady = true
                break
            }

            if (lastBoxCoords != null && attempt >= 1) {
                appendLog("Using native Android paste fallback into speech box...")
                copyToAndroidClipboard(script)
                performNativeWebViewTap(aiWebView, lastBoxCoords)
                delay(280L)
                performNativeSelectAllAndPaste(aiWebView)
                delay(550L)

                val afterNative = evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioInspectSpeechBoxAndRun()")
                if ((afterNative?.optInt("boxLength", 0) ?: 0) >= 10 || afterNative?.optBoolean("runEnabled", false) == true) {
                    pastedAndReady = true
                    break
                }
            }
            delay(450L)
        }

        if (!pastedAndReady) {
            failBot("Could not paste script into the speech dialog text box.")
            return
        }
        appendLog("Verified: Script (${script.length} chars) pasted into speech block.")
        delay(500L)

        // Step 10: Click bottom-right "Run" button
        updateStep(BotStep.CLICKING_RUN, "Tapping bottom-right Run button...")
        var runStarted = false
        for (attempt in 0 until 12) {
            ensureBotScriptInjected(aiWebView)
            val preCheck = evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioInspectSpeechBoxAndRun()")
            if (preCheck?.optBoolean("isRunningNow", false) == true) {
                runStarted = true
                break
            }

            val res = evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioClickRunButton()")
            if (res?.optBoolean("alreadyRunning", false) == true) {
                runStarted = true
                break
            }
            if (res?.optBoolean("ok", false) == true) {
                delay(700L)
                val postCheck = evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioInspectSpeechBoxAndRun()")
                if (postCheck?.optBoolean("isRunningNow", false) == true || postCheck?.optBoolean("runEnabled", true) == false) {
                    runStarted = true
                    break
                }
                if (res.optDouble("x", 0.0) > 0.0) {
                    appendLog("Escalating Run tap via native touch...")
                    performNativeWebViewTap(aiWebView, res)
                    delay(750L)
                    val postNative = evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioInspectSpeechBoxAndRun()")
                    if (postNative?.optBoolean("isRunningNow", false) == true || postNative?.optBoolean("runEnabled", true) == false) {
                        runStarted = true
                        break
                    }
                }
                if (attempt >= 2) {
                    runStarted = true
                    break
                }
            }
            delay(550L)
        }

        if (!runStarted) {
            failBot("Script pasted, but bottom-right Run button stayed disabled or was not found.")
            return
        }
        appendLog("Clicked Run! Monitoring TTS audio generation and auto-pausing playback...")

        // Step 11: Wait for audio generation to finish while immediately pausing auto-play sound!
        updateStep(BotStep.WAITING_AND_PAUSING_AUDIO, "Generating voice (auto-pausing audio playback)...")
        var sawGenerating = false
        var readyStableTicks = 0
        var loggedPauseOnce = false

        // Wait up to ~7 minutes for long scripts to finish TTS synthesis
        for (tick in 0 until 600) {
            delay(700L)
            ensureBotScriptInjected(aiWebView)
            val audioState = evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioInspectAudioAndPause()") ?: continue
            val pausedNow = audioState.optBoolean("pausedNow", false)
            val isGenerating = audioState.optBoolean("isGenerating", false)
            val downloadReady = audioState.optBoolean("downloadReady", false)

            if (pausedNow && !loggedPauseOnce) {
                loggedPauseOnce = true
                appendLog("Auto-paused TTS audio playback silently.")
            }
            if (isGenerating) {
                sawGenerating = true
                readyStableTicks = 0
                if (tick % 10 == 0) {
                    _state.update {
                        it.copy(statusMessage = "Generating Algenib (Friendly) voice... (${(tick * 700) / 1000}s)")
                    }
                }
                continue
            }

            // Generation finished once downloadReady is true for 2 ticks (after generating or after initial 3s grace)
            if (downloadReady && (sawGenerating || tick >= 4)) {
                readyStableTicks++
                if (readyStableTicks >= 2) {
                    appendLog("TTS audio ready! Triggering Download button...")
                    break
                }
            } else {
                readyStableTicks = 0
            }
        }

        // Step 12: Click bottom-left Download button & wait for Flowra DownloadBridge to save the WAV file!
        updateStep(BotStep.DOWNLOADING_AUDIO, "Downloading generated audio file...")
        val deferred = CompletableDeferred<BotCompletedDownload>()
        audioDownloadDeferred = deferred
        awaitingAudioDownload = true

        var completedDownload: BotCompletedDownload? = null
        try {
            var downloadTriggered = false
            for (attempt in 0 until 6) {
                if (deferred.isCompleted) break
                ensureBotScriptInjected(aiWebView)
                // Keep playback paused before downloading
                evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioInspectAudioAndPause()")
                val dlRes = evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioClickDownloadAudio()")
                if (dlRes?.optBoolean("ok", false) == true) {
                    downloadTriggered = true
                    // Wait up to 8s per attempt for DownloadBridge to finish writing the WAV
                    val result = withTimeoutOrNull(8000L) { deferred.await() }
                    if (result != null) {
                        completedDownload = result
                        break
                    }
                    // If DownloadBridge didn't fire from JS click, retry with native Android MotionEvent tap
                    if (dlRes.optDouble("x", 0.0) > 0.0) {
                        appendLog("Retrying Download button with native touch tap...")
                        performNativeWebViewTap(aiWebView, dlRes)
                        val resultNative = withTimeoutOrNull(12000L) { deferred.await() }
                        if (resultNative != null) {
                            completedDownload = resultNative
                            break
                        }
                    }
                }
                delay(800L)
            }

            if (completedDownload == null && downloadTriggered) {
                // Allow extra time for large WAV files to finish streaming chunks to MediaStore
                completedDownload = withTimeoutOrNull(35000L) { deferred.await() }
            }
        } finally {
            awaitingAudioDownload = false
            audioDownloadDeferred = null
        }

        if (completedDownload == null) {
            failBot("Clicked Download in AI Studio, but could not confirm saved audio file.")
            return
        }

        appendLog("Audio downloaded: ${completedDownload.fileName} (${completedDownload.sizeBytes / 1024} KB). Switching to Gemini...")

        // =====================================================================
        // STAGE B: GOOGLE GEMINI (gemini.google.com) -> "Srt file" -> UPLOAD WAV -> JSON COPY
        // =====================================================================
        executeGeminiSrtStage(webViewManager, completedDownload)
    }

    private suspend fun executeGeminiSrtStage(
        webViewManager: WebViewManager,
        audioDownload: BotCompletedDownload
    ) {
        // Step 13: Switch to Gemini tab (or open gemini.google.com if not open)
        updateStep(BotStep.SWITCHING_TO_GEMINI, "Switching to Gemini tab...")
        var geminiTabId = webViewManager.tabsState.value.firstOrNull { isGeminiUrl(it.url) }?.id
        if (geminiTabId == null) {
            appendLog("Gemini tab not found — opening $GEMINI_DEFAULT_URL in a new tab.")
            webViewManager.openNewTab(GEMINI_DEFAULT_URL, isIncognito = false)
            delay(800L)
            geminiTabId = webViewManager.activeTabId.value
        } else {
            webViewManager.selectTab(geminiTabId)
        }

        _state.update { it.copy(geminiTabId = geminiTabId) }
        webViewManager.reapplyActiveTabVisibility()

        val geminiWebView = webViewManager.getWebViewForTab(geminiTabId)
        if (geminiWebView == null) {
            failBot("Could not access Gemini WebView.")
            return
        }

        waitForPageReady(geminiWebView) { isGeminiUrl(it) }
        delay(600L)

        // Step 14: Open top-left sidebar menu (=) -> tap pinned "Srt file" chat
        val chatName = _state.value.geminiChatName
        val safeChatName = JSONObject.quote(chatName)
        updateStep(BotStep.OPENING_GEMINI_SRT_CHAT, "Opening Gemini menu & pinned '$chatName' chat...")

        val openedSidebar = runActionWithVerifiedTransition(
            webView = geminiWebView,
            jsAction = "window.__FlowraTtsBot.geminiClickSidebarMenu()",
            stepLabel = "Gemini sidebar menu",
            maxAttempts = 8,
            verifyDelayMs = 650L
        ) {
            evalBotJson(geminiWebView, "window.__FlowraTtsBot.geminiInspectScreen()")?.optBoolean("sidebarOpen", false) == true
        }
        if (!openedSidebar) {
            failBot("Could not open Gemini left sidebar menu.")
            return
        }
        appendLog("Opened Gemini sidebar menu.")
        delay(450L)

        val openedChat = runActionWithVerifiedTransition(
            webView = geminiWebView,
            jsAction = "window.__FlowraTtsBot.geminiClickPinnedChat($safeChatName)",
            stepLabel = "Pinned '$chatName' chat",
            maxAttempts = 8,
            verifyDelayMs = 750L
        ) {
            evalBotJson(geminiWebView, "window.__FlowraTtsBot.geminiInspectScreen()")?.optBoolean("sidebarOpen", true) == false
        }
        if (!openedChat) {
            failBot("Could not find or open pinned chat '$chatName' in Gemini sidebar.")
            return
        }
        appendLog("Opened pinned Gemini chat '$chatName'.")
        delay(1400L) // Let chat history load cleanly

        // Record full DOM baseline before uploading & sending so we reliably detect the NEW output even when old turns scroll out of view!
        ensureBotScriptInjected(geminiWebView)
        evalBotJson(geminiWebView, "window.__FlowraTtsBot.geminiScrollChatToBottom()")
        delay(300L)
        val baselineChat = evalBotJson(geminiWebView, "window.__FlowraTtsBot.geminiInspectChatState()")
        val baselineResponses = baselineChat?.optInt("responseCount", 0) ?: 0
        val baselineOpenCards = baselineChat?.optInt("openCardCount", 0) ?: 0
        val baselineInlineCodes = baselineChat?.optInt("inlineCodeCount", 0) ?: 0
        val baselineLastTurnSig = baselineChat?.optString("lastTurnSignature", "") ?: ""
        val baselineLastCardSig = baselineChat?.optString("lastCardSignature", "") ?: ""
        val baselineLastCodeSig = baselineChat?.optString("lastCodeSignature", "") ?: ""

        // Step 15: Silently auto-upload the downloaded audio file via WebView file-chooser hook!
        updateStep(BotStep.UPLOADING_AUDIO_TO_GEMINI, "Uploading ${audioDownload.fileName} to Gemini...")
        armPendingAutoUploadUri(audioDownload.uri)

        var fileUploaded = false
        try {
            for (attempt in 0 until 6) {
                if (pendingAutoUploadUriRef.get() == null) {
                    fileUploaded = true
                    break
                }
                ensureBotScriptInjected(geminiWebView)
                val plusRes = evalBotJson(geminiWebView, "window.__FlowraTtsBot.geminiClickPlusButton()")
                delay(550L)
                if (pendingAutoUploadUriRef.get() == null) {
                    fileUploaded = true
                    break
                }
                if (plusRes != null && plusRes.optBoolean("menuAlreadyOpen", false) != true && plusRes.optDouble("x", 0.0) > 0.0 && attempt >= 1) {
                    performNativeWebViewTap(geminiWebView, plusRes)
                    delay(550L)
                }

                val uploadRes = evalBotJson(geminiWebView, "window.__FlowraTtsBot.geminiClickUploadFilesItem()")
                delay(700L)
                if (pendingAutoUploadUriRef.get() == null) {
                    fileUploaded = true
                    break
                }
                if (uploadRes != null && uploadRes.optDouble("x", 0.0) > 0.0) {
                    appendLog("Retrying 'Upload files' with native touch tap...")
                    performNativeWebViewTap(geminiWebView, uploadRes)
                    delay(800L)
                    if (pendingAutoUploadUriRef.get() == null) {
                        fileUploaded = true
                        break
                    }
                }
                delay(500L)
            }
        } finally {
            if (!fileUploaded) {
                pendingAutoUploadUriRef.set(null)
            }
        }

        if (!fileUploaded) {
            failBot("Could not trigger Gemini file upload for ${audioDownload.fileName}.")
            return
        }
        appendLog("Audio file attached automatically to Gemini! Waiting for upload to finish...")
        delay(2500L) // Allow Gemini to finish uploading the audio attachment

        // Type "Do same as before" into Gemini prompt box and tap Send
        val promptText = _state.value.geminiPromptText
        val safePrompt = JSONObject.quote(promptText)
        updateStep(BotStep.UPLOADING_AUDIO_TO_GEMINI, "Typing '$promptText' & sending to Gemini...")

        var typedOk = false
        for (attempt in 0 until 6) {
            ensureBotScriptInjected(geminiWebView)
            val typeRes = evalBotJson(geminiWebView, "window.__FlowraTtsBot.geminiTypePrompt($safePrompt)")
            if (typeRes?.optBoolean("ok", false) == true) {
                typedOk = true
                break
            }
            if (typeRes != null && typeRes.optDouble("x", 0.0) > 0.0 && attempt >= 2) {
                copyToAndroidClipboard(promptText)
                performNativeWebViewTap(geminiWebView, typeRes)
                delay(250L)
                performNativeSelectAllAndPaste(geminiWebView)
                delay(400L)
                typedOk = true
                break
            }
            delay(500L)
        }
        if (!typedOk) {
            failBot("Audio attached, but could not type '$promptText' in Gemini prompt box.")
            return
        }
        delay(600L)

        // Wait until Send button becomes enabled (audio upload finished) and click Send
        var sentPrompt = false
        for (attempt in 0 until 30) {
            ensureBotScriptInjected(geminiWebView)
            val sendRes = evalBotJson(geminiWebView, "window.__FlowraTtsBot.geminiClickSendButton()")
            if (sendRes?.optBoolean("ok", false) == true) {
                delay(700L)
                val postChat = evalBotJson(geminiWebView, "window.__FlowraTtsBot.geminiInspectChatState()")
                if (postChat?.optBoolean("isGenerating", false) == true ||
                    (postChat?.optInt("responseCount", 0) ?: 0) > baselineResponses ||
                    (postChat?.optString("lastTurnSignature", "") ?: "") != baselineLastTurnSig
                ) {
                    sentPrompt = true
                    break
                }
                if (sendRes.optDouble("x", 0.0) > 0.0) {
                    performNativeWebViewTap(geminiWebView, sendRes)
                    delay(750L)
                    sentPrompt = true
                    break
                }
            }
            delay(1000L)
        }
        if (!sentPrompt) {
            failBot("Could not tap Send in Gemini (audio upload may still be pending).")
            return
        }
        appendLog("Sent audio + '$promptText' to Gemini! Waiting for SRT/JSON...")

        // Step 16: Wait for Gemini to finish transcribing audio and creating the new SRT/JSON output
        updateStep(BotStep.WAITING_FOR_GEMINI_JSON, "Waiting for Gemini to finish SRT/JSON...")
        var sawGeminiWorking = false
        var stableCompleteTicks = 0
        var unchangedSnapshotTicks = 0
        var lastSnapshotKey = ""
        var detectedHasNewCard = false
        var detectedViewerOpen = false
        var detectedHasNewInlineCode = false

        // Poll up to ~8 minutes (transcribing 5+ min audio takes ~30-180s)
        for (tick in 0 until 400) {
            delay(1200L)
            ensureBotScriptInjected(geminiWebView)
            if (tick % 4 == 2 && !detectedViewerOpen) {
                evalBotJson(geminiWebView, "window.__FlowraTtsBot.geminiScrollChatToBottom()")
            }
            val chatState = evalBotJson(geminiWebView, "window.__FlowraTtsBot.geminiInspectChatState()") ?: continue
            val isGenerating = chatState.optBoolean("isGenerating", false)
            val composerIdle = chatState.optBoolean("composerIdle", false)
            val respCount = chatState.optInt("responseCount", 0)
            val cardCount = chatState.optInt("openCardCount", 0)
            val codeCount = chatState.optInt("inlineCodeCount", 0)
            val latestTurnHasActionBar = chatState.optBoolean("latestTurnHasActionBar", false)
            val lastTurnSig = chatState.optString("lastTurnSignature", "")
            val lastCardSig = chatState.optString("lastCardSignature", "")
            val lastCodeSig = chatState.optString("lastCodeSignature", "")
            val viewerOpen = chatState.optBoolean("viewerOpen", false)
            val viewerLen = chatState.optInt("viewerContentLength", 0)

            val hasNewTurn = respCount > baselineResponses || (lastTurnSig.isNotEmpty() && lastTurnSig != baselineLastTurnSig)
            val hasNewCard = cardCount > baselineOpenCards || (lastCardSig.isNotEmpty() && lastCardSig != baselineLastCardSig && cardCount > 0)
            val hasNewCode = codeCount > baselineInlineCodes || (lastCodeSig.isNotEmpty() && lastCodeSig != baselineLastCodeSig && codeCount > 0)
            val hasNewViewerContent = viewerOpen && viewerLen >= 25
            val hasNewOutput = hasNewCard || hasNewCode || hasNewViewerContent || hasNewTurn

            detectedHasNewCard = hasNewCard
            detectedViewerOpen = viewerOpen
            detectedHasNewInlineCode = hasNewCode

            if (isGenerating || hasNewOutput) {
                sawGeminiWorking = true
            }

            val snapshotKey = "$lastTurnSig|$lastCardSig|$lastCodeSig|$viewerOpen:$viewerLen"
            if (snapshotKey == lastSnapshotKey && hasNewOutput) {
                unchangedSnapshotTicks++
            } else {
                lastSnapshotKey = snapshotKey
                unchangedSnapshotTicks = 0
            }

            // Anti-stuck failsafe: if a new finished card/viewer/code/actionBar has been completely static for ~10s,
            // don't stay stuck forever even if an unrelated element kept isGenerating=true.
            val strongFinishSignal = hasNewCard || hasNewViewerContent || hasNewCode || latestTurnHasActionBar
            if (hasNewOutput && strongFinishSignal && unchangedSnapshotTicks >= 8 && (composerIdle || latestTurnHasActionBar || hasNewViewerContent)) {
                appendLog("Gemini output stabilized (card=$hasNewCard, viewer=$viewerOpen, code=$hasNewCode, actionBar=$latestTurnHasActionBar) — copying now!")
                break
            }

            if (isGenerating) {
                stableCompleteTicks = 0
                if (tick % 8 == 0) {
                    _state.update {
                        it.copy(statusMessage = "Gemini creating SRT/JSON... (${(tick * 12) / 10}s)")
                    }
                }
                continue
            }

            if (sawGeminiWorking && hasNewOutput && unchangedSnapshotTicks >= 1) {
                stableCompleteTicks++
                val requiredTicks = if (hasNewCard || hasNewViewerContent || hasNewCode || latestTurnHasActionBar) 2 else 3
                if (stableCompleteTicks >= requiredTicks) {
                    appendLog("Gemini finished generating SRT/JSON! (card=$hasNewCard, viewer=$viewerOpen, code=$hasNewCode)")
                    break
                }
            } else {
                stableCompleteTicks = 0
            }
        }

        // Step 17: Open the latest file card (if not already open or inline) & copy COMPLETE untruncated content!
        updateStep(BotStep.COPYING_GEMINI_JSON, "Opening & copying full SRT/JSON from Gemini...")
        ensureBotScriptInjected(geminiWebView)
        var currentState = evalBotJson(geminiWebView, "window.__FlowraTtsBot.geminiInspectChatState()")
        var viewerAlreadyOpen = currentState?.optBoolean("viewerOpen", false) == true
        val hasAnyOpenCard = (currentState?.optInt("openCardCount", 0) ?: 0) > 0 || detectedHasNewCard

        var openedViewer = viewerAlreadyOpen
        if (!openedViewer && hasAnyOpenCard) {
            openedViewer = runActionWithVerifiedTransition(
                webView = geminiWebView,
                jsAction = "window.__FlowraTtsBot.geminiClickLatestOpenCard()",
                stepLabel = "Gemini SRT/JSON Open button",
                maxAttempts = 8,
                verifyDelayMs = 800L
            ) {
                evalBotJson(geminiWebView, "window.__FlowraTtsBot.geminiInspectChatState()")?.optBoolean("viewerOpen", false) == true
            }
        }

        var extractedTitle = "WORD_TIMING.json"
        var extractedContent = ""

        if (openedViewer) {
            appendLog("Gemini file viewer open — extracting complete content...")
            delay(800L)

            for (attempt in 0 until 6) {
                ensureBotScriptInjected(geminiWebView)
                val extractRes = evalBotJson(geminiWebView, "window.__FlowraTtsBot.geminiExtractOpenedFileContent()")
                if (extractRes?.optBoolean("ok", false) == true) {
                    val content = extractRes.optString("content", "").trim()
                    val title = extractRes.optString("title", "").trim()
                    val looksTruncated = extractRes.optBoolean("looksTruncated", false)
                    val fromCmDoc = extractRes.optBoolean("fromCmDoc", false)
                    if (title.isNotBlank()) extractedTitle = title
                    if (content.length > extractedContent.length) {
                        extractedContent = content
                    }
                    if ((fromCmDoc || !looksTruncated) && extractedContent.length >= 20) {
                        break
                    }

                    // If CodeMirror virtualized/truncated the DOM view, click Copy or Export -> Copy contents for 100% via Clipboard!
                    if (looksTruncated) {
                        appendLog("File looks virtualized — clicking Copy / Export -> Copy contents...")
                        val clipBefore = readAndroidClipboard()
                        val expRes = evalBotJson(geminiWebView, "window.__FlowraTtsBot.geminiClickViewerCopyOrExport()")
                        delay(600L)
                        if (expRes?.optBoolean("openedExport", false) == true) {
                            val copyRes = evalBotJson(geminiWebView, "window.__FlowraTtsBot.geminiClickViewerCopyOrExport()")
                            delay(600L)
                            if (copyRes != null && copyRes.optDouble("x", 0.0) > 0.0 && readAndroidClipboard() == clipBefore) {
                                performNativeWebViewTap(geminiWebView, copyRes)
                                delay(600L)
                            }
                        } else if (expRes != null && expRes.optDouble("x", 0.0) > 0.0 && readAndroidClipboard() == clipBefore) {
                            performNativeWebViewTap(geminiWebView, expRes)
                            delay(600L)
                        }
                        val clipAfter = readAndroidClipboard()
                        if (clipAfter.isNotBlank() && clipAfter != clipBefore && clipAfter.length >= extractedContent.length) {
                            extractedContent = clipAfter.trim()
                            break
                        }
                    }
                }
                delay(700L)
            }
        }

        // Fallback: if viewer wasn't used (or Gemini emitted an inline SRT/JSON code block right in chat!), extract it directly!
        if (extractedContent.length < 20) {
            appendLog("Checking inline SRT/JSON code block in Gemini response...")
            for (attempt in 0 until 4) {
                ensureBotScriptInjected(geminiWebView)
                val inlineRes = evalBotJson(geminiWebView, "window.__FlowraTtsBot.geminiExtractInlineResponseCode()")
                if (inlineRes?.optBoolean("ok", false) == true) {
                    val content = inlineRes.optString("content", "").trim()
                    val title = inlineRes.optString("title", "").trim()
                    if (title.isNotBlank()) extractedTitle = title
                    if (content.length > extractedContent.length) {
                        extractedContent = content
                    }
                    if (extractedContent.length >= 20) break
                }
                delay(600L)
            }
        }

        if (extractedContent.length < 15) {
            failBot("Gemini finished, but could not read the SRT/JSON text content.")
            return
        }

        // Save full JSON to Android Clipboard AND inside the Bot Sheet's dedicated Gemini Output section!
        copyToAndroidClipboard(extractedContent)
        val lines = extractedContent.lines().size
        appendLog("Copied complete $extractedTitle ($lines lines / ${extractedContent.length} chars) into Bot section & clipboard!")

        _state.update {
            it.copy(
                isRunning = false,
                isWatchingClaude = false,
                currentStep = BotStep.COMPLETED_VIDEO_1,
                geminiOutputTitle = extractedTitle,
                geminiOutputText = extractedContent,
                completedCount = it.completedCount + 1,
                statusMessage = "All done! Audio downloaded & $extractedTitle ($lines lines) copied into Bot section.",
                errorMessage = null
            )
        }
        webViewManager.reapplyActiveTabVisibility()
    }

    private suspend fun runActionWithVerifiedTransition(
        webView: WebView,
        jsAction: String,
        stepLabel: String,
        maxAttempts: Int,
        verifyDelayMs: Long,
        verifyTransitioned: suspend () -> Boolean
    ): Boolean {
        for (attempt in 0 until maxAttempts) {
            if (verifyTransitioned()) return true

            ensureBotScriptInjected(webView)
            val res = evalBotJson(webView, jsAction)
            val hasCoords = res != null && res.optDouble("x", 0.0) > 0.0 && res.optDouble("y", 0.0) > 0.0
            val alreadyDone = res?.optBoolean("alreadyOpen", false) == true ||
                res?.optBoolean("alreadySelected", false) == true ||
                res?.optBoolean("alreadyInEditor", false) == true ||
                res?.optBoolean("alreadyAtModels", false) == true ||
                res?.optBoolean("alreadyClosed", false) == true ||
                res?.optBoolean("voiceSelected", false) == true

            if (alreadyDone) {
                delay(250L)
                if (verifyTransitioned()) return true
            }

            delay(verifyDelayMs)
            if (verifyTransitioned()) return true

            if (hasCoords && res != null) {
                appendLog("Retrying $stepLabel with native touch tap...")
                performNativeWebViewTap(webView, res)
                delay(verifyDelayMs + 150L)
                if (verifyTransitioned()) return true
            }

            delay(350L)
        }
        return verifyTransitioned()
    }

    private suspend fun performNativeWebViewTap(webView: WebView, coordsJson: JSONObject) =
        withContext(Dispatchers.Main.immediate) {
            try {
                val cssX = coordsJson.optDouble("x", -1.0)
                val cssY = coordsJson.optDouble("y", -1.0)
                val vw = coordsJson.optDouble("vw", 0.0)
                val vh = coordsJson.optDouble("vh", 0.0)
                val viewW = webView.width
                val viewH = webView.height
                if (cssX <= 0.0 || cssY <= 0.0 || vw <= 0.0 || vh <= 0.0 || viewW <= 4 || viewH <= 4) {
                    return@withContext
                }
                val tapX = ((cssX / vw) * viewW).toFloat().coerceIn(2f, (viewW - 2).toFloat())
                val tapY = ((cssY / vh) * viewH).toFloat().coerceIn(2f, (viewH - 2).toFloat())

                val downTime = SystemClock.uptimeMillis()
                val downEvent = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, tapX, tapY, 0)
                webView.dispatchTouchEvent(downEvent)
                downEvent.recycle()

                delay(55L)

                val upTime = SystemClock.uptimeMillis()
                val upEvent = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, tapX, tapY, 0)
                webView.dispatchTouchEvent(upEvent)
                upEvent.recycle()
            } catch (_: Exception) {
            }
        }

    private suspend fun performNativeSelectAllAndPaste(webView: WebView) =
        withContext(Dispatchers.Main.immediate) {
            try {
                val now = SystemClock.uptimeMillis()
                webView.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, 0, KeyEvent.META_CTRL_ON))
                webView.dispatchKeyEvent(KeyEvent(now, now + 20, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A, 0, KeyEvent.META_CTRL_ON))
                delay(60L)
                val pasteTime = SystemClock.uptimeMillis()
                webView.dispatchKeyEvent(KeyEvent(pasteTime, pasteTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PASTE, 0))
                webView.dispatchKeyEvent(KeyEvent(pasteTime, pasteTime + 20, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_PASTE, 0))
            } catch (_: Exception) {
            }
        }

    private fun findOrFailClaudeTab(webViewManager: WebViewManager): Int? {
        val claudeTab = webViewManager.tabsState.value.firstOrNull { isClaudeUrl(it.url) }
        if (claudeTab == null) {
            failBot("No Claude tab found. Tap 'Claude' first, upload your PDF & TXT, then run the bot.")
            return null
        }
        _state.update { it.copy(claudeTabId = claudeTab.id) }
        return claudeTab.id
    }

    private suspend fun waitForPageReady(webView: WebView, urlMatcher: (String) -> Boolean) {
        for (i in 0 until 24) {
            val ready = evaluateRawJs(webView, "document.readyState")
            if (ready.contains("complete") || ready.contains("interactive")) {
                val url = webView.url.orEmpty()
                if (urlMatcher(url)) {
                    ensureBotScriptInjected(webView)
                    delay(550L)
                    return
                }
            }
            delay(500L)
        }
        ensureBotScriptInjected(webView)
    }

    private suspend fun inspectClaude(webView: WebView): JSONObject? {
        return evalBotJson(webView, "window.__FlowraTtsBot.inspectClaudeState()")
    }

    private suspend fun inspectAiStudioScreen(webView: WebView): String {
        ensureBotScriptInjected(webView)
        val obj = evalBotJson(webView, "window.__FlowraTtsBot.inspectAiStudioScreen()")
        return obj?.optString("screen", "UNKNOWN") ?: "UNKNOWN"
    }

    private suspend fun ensureBotScriptInjected(webView: WebView) {
        val versionCheck = evaluateRawJs(webView, "window.__FlowraTtsBot ? window.__FlowraTtsBot.__version : 0")
        if (versionCheck.trim() != BOT_JS_VERSION.toString()) {
            val js = loadBotAssetJs()
            if (js.isNotBlank()) {
                evaluateRawJs(webView, js)
            }
        }
    }

    private suspend fun evalBotJson(webView: WebView, expression: String): JSONObject? {
        val raw = evaluateRawJs(webView, expression)
        return parseJsJsonResult(raw)
    }

    private suspend fun evaluateRawJs(webView: WebView, script: String): String =
        withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine { cont ->
                try {
                    webView.evaluateJavascript(script) { value ->
                        if (cont.isActive) {
                            cont.resume(value ?: "null")
                        }
                    }
                } catch (_: Exception) {
                    if (cont.isActive) {
                        cont.resume("null")
                    }
                }
            }
        }

    private fun updateStep(step: BotStep, message: String) {
        _state.update {
            it.copy(
                currentStep = step,
                statusMessage = message
            )
        }
    }

    private fun failBot(reason: String) {
        awaitingAudioDownload = false
        audioDownloadDeferred?.cancel()
        audioDownloadDeferred = null
        pendingAutoUploadUriRef.set(null)
        appendLog(reason, isError = true)
        _state.update {
            it.copy(
                isRunning = false,
                isWatchingClaude = false,
                currentStep = BotStep.ERROR,
                statusMessage = reason,
                errorMessage = reason
            )
        }
    }

    private fun appendLog(message: String, isError: Boolean = false) {
        val entry = BotLogEntry(
            timestampLabel = timeFormat.format(Date()),
            message = message,
            isError = isError
        )
        _state.update { current ->
            current.copy(logs = (listOf(entry) + current.logs).take(40))
        }
    }

    private fun copyToAndroidClipboard(text: String) {
        try {
            val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText("Flowra Bot Output", text))
        } catch (_: Exception) {
        }
    }

    private fun readAndroidClipboard(): String {
        return try {
            val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = clipboard?.primaryClip
            if (clip != null && clip.itemCount > 0) {
                clip.getItemAt(0).coerceToText(appContext)?.toString().orEmpty()
            } else {
                ""
            }
        } catch (_: Exception) {
            ""
        }
    }

    private fun loadBotAssetJs(): String {
        cachedBotJs?.let { return it }
        return try {
            appContext.assets.open("claude_tts_bot.js").bufferedReader().use { it.readText() }
                .also { cachedBotJs = it }
        } catch (_: Exception) {
            ""
        }
    }

    internal fun isClaudeUrl(url: String?): Boolean {
        val lower = url?.lowercase().orEmpty()
        return lower.contains("claude.ai")
    }

    internal fun isAiStudioUrl(url: String?): Boolean {
        val lower = url?.lowercase().orEmpty()
        return lower.contains("aistudio.google.com")
    }

    internal fun isGeminiUrl(url: String?): Boolean {
        val lower = url?.lowercase().orEmpty()
        return lower.contains("gemini.google.com")
    }

    internal fun sanitizeScriptText(raw: String): String {
        return raw
            .replace("\u200b", "")
            .replace("\r\n", "\n")
            .trim()
    }

    internal fun parseJsJsonResult(raw: String?): JSONObject? {
        if (raw.isNullOrBlank() || raw == "null" || raw == "undefined") return null
        return try {
            val unwrapped = if (raw.startsWith("\"") && raw.endsWith("\"")) {
                JSONObject("{\"v\":$raw}").getString("v")
            } else {
                raw
            }
            JSONObject(unwrapped)
        } catch (_: Exception) {
            null
        }
    }
}
