package com.example.bot

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import com.example.BrowserService
import com.example.PwaWebViewPool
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

    private val prefs = appContext.getSharedPreferences(BOT_PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(
        ClaudeTtsBotState(
            claudePromptScript = prefs.getString(KEY_CLAUDE_PROMPT_SCRIPT, "") ?: "",
            arenaMainPrompt = prefs.getString(KEY_ARENA_MAIN_PROMPT, "") ?: "",
            arenaAutoSend = prefs.getBoolean(KEY_ARENA_AUTO_SEND, true),
            arenaPageImages = BotPdfPageHelper.loadSavedArenaPageImages(appContext)
        )
    )
    val state: StateFlow<ClaudeTtsBotState> = _state.asStateFlow()

    @Volatile
    private var cachedBotJs: String? = null

    @Volatile
    private var awaitingAudioDownload: Boolean = false

    @Volatile
    private var audioDownloadDeferred: CompletableDeferred<BotCompletedDownload>? = null

    private val pendingAutoUploadLock = Any()
    private val pendingAutoUploadQueue = ArrayDeque<Uri>()

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    companion object {
        const val CLAUDE_DEFAULT_URL = "https://claude.ai/new"
        const val AI_STUDIO_DEFAULT_URL = "https://aistudio.google.com/prompts/new_chat"
        const val GEMINI_DEFAULT_URL = "https://gemini.google.com/app"
        const val ARENA_DEFAULT_URL = "https://arena.ai"
        private const val BOT_JS_VERSION = 12
        private const val BOT_PREFS_NAME = "flowra_bot_prefs"
        private const val KEY_CLAUDE_PROMPT_SCRIPT = "claude_prompt_script"
        private const val KEY_ARENA_MAIN_PROMPT = "arena_main_prompt"
        private const val KEY_ARENA_AUTO_SEND = "arena_auto_send"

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
        return tabId == current.claudeTabId ||
            tabId == current.aiStudioTabId ||
            tabId == current.geminiTabId ||
            tabId == current.arenaTabId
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
     * Called by WebViewManager.handleShowFileChooser() so Claude, Gemini, and Arena.ai receive
     * the queued file(s) automatically with zero manual file-picker interaction.
     * Supports both multi-select inputs (delivers all queued images at once) and single-select
     * inputs (delivers one image at a time while leaving the rest queued for the next '+' tap).
     */
    fun consumePendingAutoUploadUris(allowMultiple: Boolean = true): Array<Uri>? {
        synchronized(pendingAutoUploadLock) {
            if (pendingAutoUploadQueue.isEmpty()) return null
            if (allowMultiple || pendingAutoUploadQueue.size == 1) {
                val all = pendingAutoUploadQueue.toTypedArray()
                pendingAutoUploadQueue.clear()
                return all
            }
            val next = pendingAutoUploadQueue.removeFirst()
            return arrayOf(next)
        }
    }

    fun consumePendingAutoUploadUri(): Uri? {
        return consumePendingAutoUploadUris(allowMultiple = false)?.firstOrNull()
    }

    internal fun armPendingAutoUploadUri(uri: Uri?) {
        synchronized(pendingAutoUploadLock) {
            pendingAutoUploadQueue.clear()
            if (uri != null) {
                pendingAutoUploadQueue.addLast(uri)
            }
        }
    }

    internal fun armPendingAutoUploadUris(uris: List<Uri>) {
        synchronized(pendingAutoUploadLock) {
            pendingAutoUploadQueue.clear()
            uris.forEach { pendingAutoUploadQueue.addLast(it) }
        }
    }

    private fun clearPendingAutoUploadUris() {
        synchronized(pendingAutoUploadLock) {
            pendingAutoUploadQueue.clear()
        }
    }

    private fun pendingAutoUploadCount(): Int {
        synchronized(pendingAutoUploadLock) {
            return pendingAutoUploadQueue.size
        }
    }

    fun refreshDetectedTabs(webViewManager: WebViewManager) {
        val tabs = webViewManager.tabsState.value
        val claudeTab = tabs.firstOrNull { isClaudeUrl(it.url) }
        val aiStudioTab = tabs.firstOrNull { isAiStudioUrl(it.url) }
        val geminiTab = tabs.firstOrNull { isGeminiUrl(it.url) }
        val arenaTab = tabs.firstOrNull { isArenaUrl(it.url) }
        _state.update {
            it.copy(
                claudeTabId = claudeTab?.id,
                aiStudioTabId = aiStudioTab?.id,
                geminiTabId = geminiTab?.id,
                arenaTabId = arenaTab?.id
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

    fun openOrFocusArenaTab(webViewManager: WebViewManager): Int? {
        val existing = webViewManager.tabsState.value.firstOrNull { isArenaUrl(it.url) }
        if (existing != null) {
            webViewManager.selectTab(existing.id)
            refreshDetectedTabs(webViewManager)
            return existing.id
        }
        webViewManager.openNewTab(ARENA_DEFAULT_URL, isIncognito = false)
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
        if (!isClaudeUrl(url) && !isAiStudioUrl(url) && !isGeminiUrl(url) && !isArenaUrl(url)) return
        val js = loadBotAssetJs()
        if (js.isNotBlank()) {
            try {
                webView.evaluateJavascript(js, null)
            } catch (_: Exception) {
            }
        }
    }

    private fun syncBackgroundKeepAlive(webViewManager: WebViewManager? = null) {
        try {
            val tabCount = webViewManager?.tabsState?.value?.size
                ?: WebViewManager.getInstanceIfCreated()?.tabsState?.value?.size
                ?: 1
            BrowserService.startKeepAliveService(
                context = appContext,
                tabCount = tabCount.coerceAtLeast(1),
                pwaCount = PwaWebViewPool.liveCount()
            )
        } catch (_: Exception) {
        }
    }

    private fun ensureTabFocusedForTouch(webViewManager: WebViewManager, tabId: Int) {
        if (webViewManager.activeTabId.value != tabId) {
            webViewManager.selectTab(tabId)
            webViewManager.reapplyActiveTabVisibility()
        }
    }

    fun stopBot() {
        awaitingAudioDownload = false
        audioDownloadDeferred?.cancel()
        audioDownloadDeferred = null
        clearPendingAutoUploadUris()
        activeJob?.cancel()
        activeJob = null
        val prev = _state.value
        val pausedLabel = if (prev.currentStep != BotStep.IDLE && prev.currentStep != BotStep.ERROR) {
            prev.currentStep.label
        } else {
            prev.pausedAtStepLabel
        }
        val resumeHint = if (prev.resumeCheckpoint != BotCheckpoint.NONE) {
            "Paused (${prev.resumeCheckpoint.shortLabel}). Tap 'Resume Bot' to continue."
        } else {
            "Bot stopped by user."
        }
        _state.update {
            it.copy(
                isRunning = false,
                isWatchingClaude = false,
                currentStep = BotStep.IDLE,
                pausedAtStepLabel = pausedLabel,
                statusMessage = resumeHint,
                errorMessage = null
            )
        }
        appendLog("Bot stopped. ${if (prev.resumeCheckpoint != BotCheckpoint.NONE) "Saved resume point: ${prev.resumeCheckpoint.shortLabel}" else ""}".trim())
        syncBackgroundKeepAlive()
    }

    fun setSelectedPdf(uri: Uri, displayName: String, sizeBytes: Long) {
        val safeName = displayName.trim().ifBlank { "document.pdf" }
        _state.update {
            it.copy(
                selectedPdfName = safeName,
                selectedPdfUri = uri.toString(),
                selectedPdfSizeBytes = sizeBytes.coerceAtLeast(0L),
                arenaImagesPreparedForSpec = "",
                statusMessage = "PDF ready ($safeName). Tap 'Run Full Bot' to start from Step 1.",
                errorMessage = null
            )
        }
        appendLog("PDF selected in PDF Folder: $safeName (${(sizeBytes / 1024L).coerceAtLeast(1L)} KB)")
    }

    fun clearSelectedPdf() {
        _state.update {
            it.copy(
                selectedPdfName = "",
                selectedPdfUri = "",
                selectedPdfSizeBytes = 0L,
                arenaImagesPreparedForSpec = ""
            )
        }
    }

    fun updateClaudePromptScript(text: String) {
        prefs.edit().putString(KEY_CLAUDE_PROMPT_SCRIPT, text).apply()
        _state.update { it.copy(claudePromptScript = text) }
    }

    fun updateArenaMainPrompt(text: String) {
        prefs.edit().putString(KEY_ARENA_MAIN_PROMPT, text).apply()
        _state.update { it.copy(arenaMainPrompt = text) }
    }

    fun updateArenaAutoSend(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ARENA_AUTO_SEND, enabled).apply()
        _state.update { it.copy(arenaAutoSend = enabled) }
    }

    fun updateDetectedVideoPagesSpec(spec: String) {
        _state.update { it.copy(detectedVideoPagesSpec = spec) }
    }

    fun updateCapturedScript(text: String) {
        val words = text.trim().split(Regex("\\s+")).count { it.isNotBlank() }
        _state.update { it.copy(capturedScript = text, scriptWordCount = words) }
    }

    /**
     * Immediately extracts the pages listed in [detectedVideoPagesSpec] from the selected PDF
     * into the persistent Arena Page Images folder so they are visible & ready in the Bot Sheet.
     */
    fun prepareArenaPageImagesNow() {
        val current = _state.value
        val pages = BotPdfPageHelper.parsePageSpec(current.detectedVideoPagesSpec)
        if (!current.hasSelectedPdf || pages.isEmpty()) {
            appendLog("Select a PDF and enter page numbers (e.g. 1-4) to extract page images.")
            return
        }
        val pdfUri = try {
            Uri.parse(current.selectedPdfUri)
        } catch (_: Exception) {
            null
        } ?: return

        botScope.launch {
            val saved = BotPdfPageHelper.extractPagesToPersistentImages(
                context = appContext,
                sourcePdfUri = pdfUri,
                requestedPages = pages,
                videoNumber = current.videoNumber
            )
            val normalizedSpec = BotPdfPageHelper.formatPageList(pages)
            val summary = if (saved.isNotEmpty()) {
                "${saved.size} JPG image${if (saved.size == 1) "" else "s"} ready (pages $normalizedSpec)"
            } else {
                ""
            }
            _state.update {
                it.copy(
                    arenaPageImages = saved,
                    arenaImagesPreparedForSpec = if (saved.isNotEmpty()) normalizedSpec else "",
                    lastSlicedPdfName = summary
                )
            }
            if (saved.isNotEmpty()) {
                appendLog("Saved $summary inside Arena Page Images folder.")
            } else {
                appendLog("Could not extract pages ($normalizedSpec) from PDF (check page range).", isError = true)
            }
        }
    }

    fun addManualArenaPageImages(uris: List<Uri>) {
        if (uris.isEmpty()) return
        botScope.launch {
            val updated = BotPdfPageHelper.importManualImagesToArenaFolder(appContext, uris)
            _state.update {
                it.copy(
                    arenaPageImages = updated,
                    lastSlicedPdfName = "${updated.size} image${if (updated.size == 1) "" else "s"} in folder"
                )
            }
            appendLog("Added ${uris.size} image(s) to Arena Page Images folder (${updated.size} total).")
        }
    }

    fun removeArenaPageImage(filePath: String) {
        val updated = BotPdfPageHelper.deleteArenaPageImage(appContext, filePath)
        _state.update {
            it.copy(
                arenaPageImages = updated,
                lastSlicedPdfName = if (updated.isNotEmpty()) "${updated.size} image(s) in folder" else ""
            )
        }
    }

    fun clearArenaPageImages() {
        val updated = BotPdfPageHelper.clearArenaPageImagesFolder(appContext)
        _state.update {
            it.copy(
                arenaPageImages = updated,
                arenaImagesPreparedForSpec = "",
                lastSlicedPdfName = ""
            )
        }
        appendLog("Cleared Arena Page Images folder.")
    }

    internal fun captureVideoPagesFromClaudeText(fullMessageText: String, fallbackScript: String = "") {
        val videoNum = _state.value.videoNumber
        val detected = BotPdfPageHelper.extractPagesFromClaudeResponse(fullMessageText, videoNum)
            .ifEmpty { BotPdfPageHelper.extractPagesFromClaudeResponse(fallbackScript, videoNum) }
        if (detected.isNotEmpty()) {
            val formatted = BotPdfPageHelper.formatPageList(detected)
            _state.update { it.copy(detectedVideoPagesSpec = formatted) }
            appendLog("Noted PDF pages for Video $videoNum from Claude: $formatted (${detected.size} page${if (detected.size == 1) "" else "s"})")

            // Immediately pre-extract these pages into the persistent Arena Page Images folder in background!
            val current = _state.value
            if (current.hasSelectedPdf) {
                val pdfUri = try {
                    Uri.parse(current.selectedPdfUri)
                } catch (_: Exception) {
                    null
                }
                if (pdfUri != null) {
                    botScope.launch {
                        val saved = BotPdfPageHelper.extractPagesToPersistentImages(
                            context = appContext,
                            sourcePdfUri = pdfUri,
                            requestedPages = detected,
                            videoNumber = videoNum
                        )
                        if (saved.isNotEmpty()) {
                            _state.update {
                                it.copy(
                                    arenaPageImages = saved,
                                    arenaImagesPreparedForSpec = formatted,
                                    lastSlicedPdfName = "${saved.size} JPG image${if (saved.size == 1) "" else "s"} ready (pages $formatted)"
                                )
                            }
                            appendLog("Pre-saved ${saved.size} JPG page image(s) into Arena Page Images folder!")
                        }
                    }
                }
            }
        } else {
            appendLog("No explicit PDF page numbers detected in Claude response for Video $videoNum.")
        }
    }

    fun runArenaStageWithLastOutput(webViewManager: WebViewManager) {
        val srtText = _state.value.geminiOutputText.trim()
        val title = _state.value.geminiOutputTitle.ifBlank { "WORD_TIMING.json" }
        if (srtText.isBlank()) {
            failBot("No copied SRT/JSON output yet. Run Gemini first or paste output.")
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
                syncBackgroundKeepAlive(webViewManager)
                executeArenaStage(webViewManager, srtText, title)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failBot("Arena.ai step failed: ${e.message ?: "Unknown error"}")
            }
        }
    }

    fun resetBot() {
        awaitingAudioDownload = false
        audioDownloadDeferred?.cancel()
        audioDownloadDeferred = null
        clearPendingAutoUploadUris()
        activeJob?.cancel()
        activeJob = null
        val existingImages = BotPdfPageHelper.loadSavedArenaPageImages(appContext)
        _state.update {
            ClaudeTtsBotState(
                targetModelName = it.targetModelName,
                targetModelId = it.targetModelId,
                targetVoiceName = it.targetVoiceName,
                targetStyleName = it.targetStyleName,
                geminiChatName = it.geminiChatName,
                geminiPromptText = it.geminiPromptText,
                arenaTargetModel = it.arenaTargetModel,
                arenaTargetModality = it.arenaTargetModality,
                selectedPdfName = it.selectedPdfName,
                selectedPdfUri = it.selectedPdfUri,
                selectedPdfSizeBytes = it.selectedPdfSizeBytes,
                claudePromptScript = it.claudePromptScript,
                arenaMainPrompt = it.arenaMainPrompt,
                arenaAutoSend = it.arenaAutoSend,
                arenaPageImages = existingImages,
                claudeTabId = it.claudeTabId,
                aiStudioTabId = it.aiStudioTabId,
                geminiTabId = it.geminiTabId,
                arenaTabId = it.arenaTabId
            )
        }
        syncBackgroundKeepAlive()
    }

    /**
     * Single-select starting stage (1..12) from the Full Automation Pipeline circles.
     * Selecting any stage automatically deselects the previous stage and clears any old
     * pause checkpoint so tapping Run starts cleanly from that exact stage through Stage 12.
     */
    fun selectStartStage(stage: Int) {
        val clamped = stage.coerceIn(1, 12)
        _state.update {
            it.copy(
                selectedStartStage = clamped,
                resumeCheckpoint = BotCheckpoint.NONE,
                pausedAtStepLabel = ""
            )
        }
    }

    /**
     * Single unified entry point for the ONE "Run Full Bot" / "Run From Step N" / "Resume Bot" button:
     * - If forceRestartFromStep1 == true: resets selectedStartStage to 1 and runs from Step 1.
     * - If user selected a specific pipeline circle (selectedStartStage in 2..12): starts directly
     *   from that stage and runs all remaining stages through Step 12.
     * - Else if stopped/paused mid-way at a saved checkpoint: resumes seamlessly from that checkpoint.
     * - Otherwise starts fresh from Step 1.
     */
    fun runFullBot(webViewManager: WebViewManager, forceRestartFromStep1: Boolean = false) {
        if (forceRestartFromStep1) {
            _state.update {
                it.copy(
                    selectedStartStage = 1,
                    resumeCheckpoint = BotCheckpoint.NONE,
                    pausedAtStepLabel = ""
                )
            }
        }
        val current = _state.value

        if (!forceRestartFromStep1 && current.selectedStartStage > 1) {
            startFromPipelineStage(webViewManager, current.selectedStartStage)
            return
        }

        // Resume directly from exact saved checkpoint if paused mid-pipeline!
        if (!forceRestartFromStep1 && current.resumeCheckpoint != BotCheckpoint.NONE) {
            when (current.resumeCheckpoint) {
                BotCheckpoint.GEMINI_JSON_COPIED -> {
                    if (current.geminiOutputText.isNotBlank()) {
                        appendLog("Resuming bot from ${current.resumeCheckpoint.shortLabel}...")
                        runArenaStageWithLastOutput(webViewManager)
                        return
                    }
                }
                BotCheckpoint.AUDIO_DOWNLOADED -> {
                    if (current.downloadedAudioUri.isNotBlank()) {
                        appendLog("Resuming bot from ${current.resumeCheckpoint.shortLabel}...")
                        runGeminiStageWithLastAudio(webViewManager)
                        return
                    }
                }
                BotCheckpoint.SCRIPT_CAPTURED -> {
                    if (current.capturedScript.isNotBlank()) {
                        appendLog("Resuming bot from ${current.resumeCheckpoint.shortLabel}...")
                        runAiStudioWithScript(webViewManager, current.capturedScript)
                        return
                    }
                }
                BotCheckpoint.CLAUDE_SENT -> {
                    appendLog("Resuming bot from ${current.resumeCheckpoint.shortLabel}...")
                    resumeFromClaudeReplyWait(webViewManager)
                    return
                }
                BotCheckpoint.NONE -> Unit
            }
        }

        if (current.hasSelectedPdf || current.claudePromptScript.trim().isNotBlank()) {
            startPdfFullAutomation(webViewManager)
            return
        }

        // No PDF & no Claude Script configured: inspect Claude tab and either copy immediately or auto-watch
        activeJob?.cancel()
        activeJob = botScope.launch {
            try {
                _state.update {
                    it.copy(
                        isRunning = true,
                        isWatchingClaude = false,
                        currentStep = BotStep.WATCHING_CLAUDE,
                        statusMessage = "Opening Claude tab & checking for script...",
                        errorMessage = null
                    )
                }
                syncBackgroundKeepAlive(webViewManager)
                refreshDetectedTabs(webViewManager)
                val claudeTabId = openOrFocusClaudeTab(webViewManager)
                if (claudeTabId == null) {
                    failBot("Could not open Claude tab.")
                    return@launch
                }
                webViewManager.selectTab(claudeTabId)
                webViewManager.reapplyActiveTabVisibility()
                val claudeWebView = webViewManager.getWebViewForTab(claudeTabId)
                if (claudeWebView == null) {
                    failBot("Claude WebView is not ready yet.")
                    return@launch
                }
                ensureBotScriptInjected(claudeWebView)
                delay(250L)
                val snapshot = inspectClaude(claudeWebView)
                val hasResponse = snapshot?.optBoolean("hasResponse", false) == true
                val isStreaming = snapshot?.optBoolean("isStreaming", false) == true
                if (hasResponse && !isStreaming) {
                    val script = snapshot?.optString("fullScript", "")?.trim().orEmpty()
                    val fullMsg = snapshot?.optString("fullMessageText", "")?.trim().orEmpty()
                    if (script.length >= 20) {
                        captureVideoPagesFromClaudeText(fullMsg, script)
                        executeFullAutomationPipeline(webViewManager, script)
                        return@launch
                    }
                }
                startAutoWatchClaudeAndRun(webViewManager)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failBot("Bot start failed: ${e.message ?: "Unknown error"}")
            }
        }
    }

    /**
     * Launches the automation pipeline starting at ANY user-selected circle (1..12) and
     * sequentially runs all remaining stages through Step 12.
     */
    fun startFromPipelineStage(webViewManager: WebViewManager, stage: Int) {
        val targetStage = stage.coerceIn(1, 12)
        appendLog("Starting automation directly from Pipeline Step $targetStage -> Step 12...")
        when (targetStage) {
            1 -> startPdfFullAutomation(webViewManager)
            2 -> copyFromClaudeAndRunNow(webViewManager)
            in 3..7 -> {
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
                        syncBackgroundKeepAlive(webViewManager)
                        var scriptToUse = _state.value.capturedScript.trim()
                        if (targetStage < 7 && scriptToUse.isBlank()) {
                            // Try reading latest script automatically from open Claude tab or clipboard
                            val claudeTabId = webViewManager.tabsState.value.firstOrNull { isClaudeUrl(it.url) }?.id
                            val claudeWv = claudeTabId?.let { webViewManager.getWebViewForTab(it) }
                            if (claudeWv != null) {
                                ensureBotScriptInjected(claudeWv)
                                val snap = inspectClaude(claudeWv)
                                val pulled = snap?.optString("fullScript", "")?.trim().orEmpty()
                                val fullMsg = snap?.optString("fullMessageText", "")?.trim().orEmpty()
                                if (pulled.length >= 15) {
                                    scriptToUse = pulled
                                    captureVideoPagesFromClaudeText(fullMsg, pulled)
                                    appendLog("Auto-loaded latest script (${pulled.length} chars) from Claude tab for Step $targetStage.")
                                }
                            }
                            if (scriptToUse.isBlank()) {
                                val clip = readAndroidClipboard().trim()
                                if (clip.length >= 15) {
                                    scriptToUse = clip
                                    appendLog("Using script from clipboard (${clip.length} chars) for Step $targetStage.")
                                }
                            }
                        }
                        if (targetStage < 7 && scriptToUse.isBlank()) {
                            failBot("No script available for Step $targetStage. Select Step 2 to copy from Claude, or paste a script first.")
                            return@launch
                        }
                        if (scriptToUse.isNotBlank() && _state.value.detectedVideoPagesSpec.isBlank()) {
                            captureVideoPagesFromClaudeText(scriptToUse, scriptToUse)
                        }
                        executeFullAutomationPipeline(
                            webViewManager = webViewManager,
                            rawScript = scriptToUse,
                            startAtStage = targetStage
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failBot("Pipeline Step $targetStage failed: ${e.message ?: "Unknown error"}")
                    }
                }
            }
            in 8..10 -> {
                val audioDownload: BotCompletedDownload? = if (targetStage < 10) {
                    val uriStr = _state.value.downloadedAudioUri
                    val name = _state.value.downloadedAudioName.ifBlank { "generated_audio.wav" }
                    if (uriStr.isBlank()) {
                        failBot("No downloaded WAV audio yet for Step $targetStage. Select Step 7 to download audio from AI Studio first.")
                        return
                    }
                    val parsed = try {
                        Uri.parse(uriStr)
                    } catch (_: Exception) {
                        null
                    }
                    if (parsed == null) {
                        failBot("Saved audio URI is invalid. Please re-run from Step 7.")
                        return
                    }
                    BotCompletedDownload(name, "audio/wav", parsed, 0L)
                } else {
                    null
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
                        syncBackgroundKeepAlive(webViewManager)
                        executeGeminiSrtStage(
                            webViewManager = webViewManager,
                            audioDownload = audioDownload,
                            startAtStage = targetStage
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failBot("Pipeline Step $targetStage failed: ${e.message ?: "Unknown error"}")
                    }
                }
            }
            in 11..12 -> {
                var srtText = _state.value.geminiOutputText.trim()
                val title = _state.value.geminiOutputTitle.ifBlank { "WORD_TIMING.json" }
                if (srtText.isBlank()) {
                    val clip = readAndroidClipboard().trim()
                    if (clip.length >= 20) {
                        srtText = clip
                        appendLog("Using SRT/JSON from clipboard (${clip.length} chars) for Arena.ai Step $targetStage.")
                    }
                }
                if (srtText.isBlank()) {
                    failBot("No copied SRT/JSON output yet for Step $targetStage. Select Step 10 to copy from Gemini first.")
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
                        syncBackgroundKeepAlive(webViewManager)
                        executeArenaStage(
                            webViewManager = webViewManager,
                            srtOrJsonText = srtText,
                            outputTitle = title,
                            startAtStage = targetStage
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failBot("Pipeline Step $targetStage failed: ${e.message ?: "Unknown error"}")
                    }
                }
            }
        }
    }

    private fun resumeFromClaudeReplyWait(webViewManager: WebViewManager) {
        activeJob?.cancel()
        activeJob = botScope.launch {
            try {
                _state.update {
                    it.copy(
                        isRunning = true,
                        isWatchingClaude = true,
                        currentStep = BotStep.WATCHING_CLAUDE,
                        statusMessage = "Resumed: checking Claude reply...",
                        errorMessage = null
                    )
                }
                syncBackgroundKeepAlive(webViewManager)
                refreshDetectedTabs(webViewManager)
                val claudeTabId = openOrFocusClaudeTab(webViewManager)
                if (claudeTabId == null) {
                    failBot("Could not find Claude tab to resume.")
                    return@launch
                }
                webViewManager.reapplyActiveTabVisibility()
                val claudeWebView = webViewManager.getWebViewForTab(claudeTabId)
                if (claudeWebView == null) {
                    failBot("Claude WebView is not ready yet.")
                    return@launch
                }

                var stableTicks = 0
                var lastSeenScript = ""
                for (tick in 0 until 600) {
                    val wv = webViewManager.getWebViewForTab(claudeTabId) ?: continue
                    ensureBotScriptInjected(wv)
                    val snapshot = inspectClaude(wv)
                    val isStreaming = snapshot?.optBoolean("isStreaming", false) == true
                    val script = snapshot?.optString("fullScript", "")?.trim().orEmpty()

                    if (isStreaming) {
                        stableTicks = 0
                        lastSeenScript = script
                        if (tick % 4 == 0) {
                            _state.update {
                                it.copy(statusMessage = "Claude generating script (${script.length} chars)...")
                            }
                        }
                        delay(1000L)
                        continue
                    }

                    if (script.length >= 25) {
                        if (script == lastSeenScript) stableTicks++ else {
                            lastSeenScript = script
                            stableTicks = 1
                        }
                        if (stableTicks >= 2) {
                            val fullMsg = snapshot?.optString("fullMessageText", "")?.trim().orEmpty()
                            captureVideoPagesFromClaudeText(fullMsg, script)
                            appendLog("Resumed Claude script ready (${script.length} chars)! Continuing to AI Studio -> Gemini -> Arena...")
                            executeFullAutomationPipeline(webViewManager, script)
                            return@launch
                        }
                    }
                    delay(1000L)
                }
                failBot("Timed out waiting for Claude reply after resume.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failBot("Resume failed: ${e.message ?: "Unknown error"}")
            }
        }
    }

    /**
     * Full hands-free PDF + Claude Script -> Claude -> AI Studio TTS -> Gemini SRT/JSON -> Arena.ai automation:
     * 1. Switches to Claude tab & silently uploads the PDF from PDF Folder (if selected).
     * 2. Pastes the custom "Claude Script" prompt text & clicks the Send arrow icon.
     * 3. Waits for Claude's new reply to finish, copies the script, and runs the entire
     *    AI Studio (Algenib + Friendly + Auto-Pause + WAV Download), Gemini (Srt file), & Arena.ai pipeline.
     */
    fun startPdfFullAutomation(webViewManager: WebViewManager) {
        val current = _state.value
        val hasPdf = current.hasSelectedPdf
        val customPrompt = current.claudePromptScript.trim()
        if (!hasPdf && customPrompt.isBlank()) {
            failBot("Please upload a PDF in PDF Folder or paste a Claude Script first.")
            return
        }
        val pdfUri: Uri? = if (hasPdf) {
            try {
                Uri.parse(current.selectedPdfUri)
            } catch (_: Exception) {
                failBot("Selected PDF file URI is invalid. Please pick the PDF again.")
                return
            }
        } else {
            null
        }
        val pdfName = current.selectedPdfName.ifBlank { "document.pdf" }

        activeJob?.cancel()
        activeJob = botScope.launch {
            try {
                // CRITICAL: Immediately mark bot as running so top-bar Robot turns GREEN,
                // floating draggable HUD appears, and BrowserService keep-alive activates!
                _state.update {
                    it.copy(
                        isRunning = true,
                        isWatchingClaude = false,
                        currentStep = if (hasPdf) BotStep.UPLOADING_PDF_TO_CLAUDE else BotStep.SENDING_CLAUDE_PROMPT,
                        statusMessage = if (hasPdf) "Opening Claude & uploading $pdfName..." else "Opening Claude & pasting Claude Script...",
                        errorMessage = null
                    )
                }
                syncBackgroundKeepAlive(webViewManager)
                refreshDetectedTabs(webViewManager)
                val claudeTabId = openOrFocusClaudeTab(webViewManager)
                if (claudeTabId == null) {
                    failBot("Could not open Claude tab.")
                    return@launch
                }
                webViewManager.selectTab(claudeTabId)
                webViewManager.reapplyActiveTabVisibility()

                val claudeWebView = webViewManager.getWebViewForTab(claudeTabId)
                if (claudeWebView == null) {
                    failBot("Claude WebView is not ready yet.")
                    return@launch
                }

                waitForPageReady(claudeWebView) { isClaudeUrl(it) }
                delay(700L)

                // Wait for Claude's prompt composer to be mounted (up to 15s)
                var composerReady = false
                var baselinePathname = ""
                for (waitTick in 0 until 20) {
                    ensureBotScriptInjected(claudeWebView)
                    val comp = evalBotJson(claudeWebView, "window.__FlowraTtsBot.claudeInspectComposer(${JSONObject.quote(pdfName)})")
                    if (comp?.optBoolean("hasInput", false) == true) {
                        composerReady = true
                        baselinePathname = comp.optString("pathname", "")
                        break
                    }
                    delay(750L)
                }
                if (!composerReady) {
                    failBot("Claude chat input was not found. Make sure you are signed in to claude.ai.")
                    return@launch
                }

                // Capture Claude baseline BEFORE uploading/sending so we wait for the NEW reply!
                val baseline = inspectClaude(claudeWebView)
                val baselineMsgCount = baseline?.optInt("messageCount", 0) ?: 0
                val baselineLength = baseline?.optInt("scriptLength", 0) ?: 0
                val baselineLastSig = baseline?.optString("lastSignature", "") ?: ""
                val quotedPdfName = JSONObject.quote(pdfName)

                // Step 1: Silently auto-upload the picked PDF into Claude via WebView file-chooser hook (if selected)
                if (pdfUri != null) {
                    appendLog("Auto-uploading PDF ($pdfName) to Claude...")
                    armPendingAutoUploadUri(pdfUri)
                    var pdfAttached = false
                    try {
                        for (attempt in 0 until 7) {
                            if (pendingAutoUploadCount() == 0) {
                                pdfAttached = true
                                break
                            }
                            ensureBotScriptInjected(claudeWebView)
                            // Attempt 0 tries direct PDF-compatible <input type="file">; retries open '+' menu with real user gesture
                            val skipDirect = attempt >= 1
                            val trigRes = evalBotJson(claudeWebView, "window.__FlowraTtsBot.claudeTriggerFileUpload($skipDirect)")
                            delay(650L)
                            if (pendingAutoUploadCount() == 0) {
                                pdfAttached = true
                                break
                            }
                            if (trigRes != null && trigRes.optBoolean("clickedAttachButton", false) && trigRes.optDouble("x", 0.0) > 0.0) {
                                performNativeWebViewTap(claudeWebView, trigRes)
                                delay(650L)
                            }
                            if (pendingAutoUploadCount() == 0) {
                                pdfAttached = true
                                break
                            }
                            val menuRes = evalBotJson(claudeWebView, "window.__FlowraTtsBot.claudeClickUploadFileMenuItem()")
                            delay(700L)
                            if (pendingAutoUploadCount() == 0) {
                                pdfAttached = true
                                break
                            }
                            if (menuRes != null && menuRes.optDouble("x", 0.0) > 0.0) {
                                appendLog("Retrying Claude upload menu with native touch tap...")
                                performNativeWebViewTap(claudeWebView, menuRes)
                                delay(850L)
                                if (pendingAutoUploadCount() == 0) {
                                    pdfAttached = true
                                    break
                                }
                            }
                            delay(500L)
                        }
                    } finally {
                        if (!pdfAttached) {
                            clearPendingAutoUploadUris()
                        }
                    }

                    if (!pdfAttached) {
                        failBot("Could not upload $pdfName into Claude automatically.")
                        return@launch
                    }
                    appendLog("PDF attached to Claude! Waiting for Claude to finish processing PDF...")

                    // Wait for attachment chip to appear (large 20+ MB PDFs can take several seconds)
                    for (attTick in 0 until 24) {
                        delay(600L)
                        val comp = evalBotJson(claudeWebView, "window.__FlowraTtsBot.claudeInspectComposer($quotedPdfName)")
                        if (comp?.optBoolean("hasAttachment", false) == true && comp.optBoolean("isUploading", false) == false) {
                            break
                        }
                    }
                    delay(800L)
                }

                // Step 2: Paste custom "Claude Script" prompt (if provided) & click upward Send arrow icon
                updateStep(
                    BotStep.SENDING_CLAUDE_PROMPT,
                    if (customPrompt.isNotBlank()) "Pasting Claude Script & tapping Send arrow..." else "Tapping Send arrow in Claude..."
                )

                if (customPrompt.isNotBlank()) {
                    var typedOk = false
                    for (attempt in 0 until 6) {
                        ensureBotScriptInjected(claudeWebView)
                        val typeRes = if (customPrompt.length > 8000) {
                            sendPayloadToJsBuffer(claudeWebView, "claude_prompt", customPrompt)
                            evalBotJson(claudeWebView, "window.__FlowraTtsBot.claudeTypePromptFromBuffer()")
                        } else {
                            val quotedPrompt = JSONObject.quote(customPrompt)
                            evalBotJson(claudeWebView, "window.__FlowraTtsBot.claudeTypePrompt($quotedPrompt)")
                        }
                        if (typeRes?.optBoolean("ok", false) == true) {
                            delay(300L)
                            val verifyComp = evalBotJson(claudeWebView, "window.__FlowraTtsBot.claudeInspectComposer($quotedPdfName)")
                            if ((verifyComp?.optInt("promptLength", 0) ?: 0) >= customPrompt.length.coerceAtMost(6)) {
                                typedOk = true
                                break
                            }
                        }
                        if (typeRes != null && typeRes.optDouble("x", 0.0) > 0.0 && attempt >= 1) {
                            copyToAndroidClipboard(customPrompt)
                            ensureTabFocusedForTouch(webViewManager, claudeTabId)
                            performNativeWebViewTap(claudeWebView, typeRes)
                            delay(250L)
                            performNativeSelectAllAndPaste(claudeWebView)
                            delay(450L)
                            val verifyNative = evalBotJson(claudeWebView, "window.__FlowraTtsBot.claudeInspectComposer($quotedPdfName)")
                            if ((verifyNative?.optInt("promptLength", 0) ?: 0) >= customPrompt.length.coerceAtMost(6)) {
                                typedOk = true
                                break
                            }
                        }
                        delay(500L)
                    }
                    if (!typedOk) {
                        failBot("Could not paste Claude Script text into Claude prompt box.")
                        return@launch
                    }
                    appendLog("Pasted Claude Script (${customPrompt.length} chars) into Claude.")
                    // Verify ProseMirror actually rendered/enabled the orange Send button; wake EditorState if needed!
                    val postTypeComp = evalBotJson(claudeWebView, "window.__FlowraTtsBot.claudeInspectComposer($quotedPdfName)")
                    if (postTypeComp?.optBoolean("hasSendButton", false) != true) {
                        appendLog("Waking Claude editor state so orange Send arrow appears...")
                        evalBotJson(claudeWebView, "window.__FlowraTtsBot.claudeWakeComposer()")
                        delay(450L)
                    }
                    // Dismiss soft keyboard cleanly so the orange Send arrow button is unobstructed & settled
                    evalBotJson(claudeWebView, "window.__FlowraTtsBot.claudeBlurKeyboard()")
                    hideSoftKeyboard(claudeWebView)
                    delay(450L)
                }

                // Wait for Claude's orange upward-arrow (↑) Send button to become enabled & click it (ZERO Enter/Backspace spam!)
                var sentOk = false
                var uploadWaitTicks = 0
                var loggedOrangeButtonOnce = false
                var loggedDiagnosticsOnce = false
                for (attempt in 0 until 95) {
                    ensureBotScriptInjected(claudeWebView)
                    val preComp = evalBotJson(claudeWebView, "window.__FlowraTtsBot.claudeInspectComposer($quotedPdfName)")
                    val isUploadingNow = preComp?.optBoolean("isUploading", false) == true
                    val hasAttNow = preComp?.optBoolean("hasAttachment", false) == true
                    val hasSendNow = preComp?.optBoolean("hasSendButton", false) == true
                    val sendEnabledNow = preComp?.optBoolean("sendEnabled", false) == true
                    val alreadyStreamingNow = preComp?.optBoolean("isStreaming", false) == true
                    val prePath = preComp?.optString("pathname", "") ?: ""
                    if (alreadyStreamingNow || (baselinePathname.contains("/new") && prePath.contains("/chat/"))) {
                        sentOk = true
                        break
                    }

                    // Large 20+ MB PDFs on slow mobile networks can take 30-90s to upload before Claude enables Send
                    if ((isUploadingNow || (hasPdf && hasAttNow && !sendEnabledNow)) && uploadWaitTicks < 90) {
                        uploadWaitTicks++
                        if (uploadWaitTicks % 5 == 1) {
                            _state.update {
                                it.copy(statusMessage = "Uploading $pdfName to Claude... (${uploadWaitTicks}s)")
                            }
                        }
                        if (!hasSendNow && uploadWaitTicks % 6 == 3 && customPrompt.isNotBlank()) {
                            evalBotJson(claudeWebView, "window.__FlowraTtsBot.claudeWakeComposer()")
                        }
                        delay(1000L)
                        continue
                    }

                    if (!hasSendNow && customPrompt.isNotBlank() && attempt % 3 == 1) {
                        evalBotJson(claudeWebView, "window.__FlowraTtsBot.claudeWakeComposer()")
                        delay(350L)
                    }

                    // Always blur + hide soft keyboard BEFORE measuring/clicking so coordinates NEVER shift!
                    evalBotJson(claudeWebView, "window.__FlowraTtsBot.claudeBlurKeyboard()")
                    hideSoftKeyboard(claudeWebView)
                    delay(300L)

                    val sendRes = evalBotJson(claudeWebView, "window.__FlowraTtsBot.claudeClickSendButton()")
                    if (sendRes?.optBoolean("isStop", false) == true) {
                        sentOk = true
                        break
                    }
                    val clickedSend = sendRes?.optBoolean("ok", false) == true
                    if (sendRes != null && !loggedOrangeButtonOnce && sendRes.optDouble("x", 0.0) > 0.0) {
                        loggedOrangeButtonOnce = true
                        val colorTag = if (sendRes.optBoolean("isOrange", false)) "orange ↑" else "Send"
                        appendLog("Located Claude $colorTag button at (${sendRes.optDouble("x", 0.0).toInt()}, ${sendRes.optDouble("y", 0.0).toInt()}) [disabled=${sendRes.optBoolean("disabled", false)}].")
                    }

                    if (clickedSend) {
                        // Give Claude 1.6s to transition from /new -> /chat/ or show Stop button (large PDFs take a moment)
                        delay(1600L)
                        val postState = inspectClaude(claudeWebView)
                        val postComp = evalBotJson(claudeWebView, "window.__FlowraTtsBot.claudeInspectComposer($quotedPdfName)")
                        val startedStreaming = postState?.optBoolean("isStreaming", false) == true ||
                            postComp?.optBoolean("isStreaming", false) == true ||
                            postComp?.optBoolean("hasStopButton", false) == true
                        val sendDisappeared = postComp?.optBoolean("hasSendButton", true) == false
                        val promptCleared = customPrompt.isNotBlank() && (postComp?.optInt("promptLength", 1) ?: 1) == 0
                        val msgIncreased = (postState?.optInt("messageCount", 0) ?: 0) > baselineMsgCount
                        val postPath = postComp?.optString("pathname", "") ?: ""
                        val urlChangedToChat = baselinePathname.contains("/new") && postPath.contains("/chat/")
                        if (startedStreaming || sendDisappeared || promptCleared || msgIncreased || urlChangedToChat) {
                            sentOk = true
                            break
                        }

                        // Escalate with a SINGLE native Android touch tap at FRESH post-blur coordinates!
                        ensureTabFocusedForTouch(webViewManager, claudeTabId)
                        evalBotJson(claudeWebView, "window.__FlowraTtsBot.claudeBlurKeyboard()")
                        hideSoftKeyboard(claudeWebView)
                        delay(350L)
                        val freshCoords = evalBotJson(claudeWebView, "window.__FlowraTtsBot.claudeGetSendButtonCoords()")
                        if (freshCoords?.optBoolean("isStop", false) == true) {
                            sentOk = true
                            break
                        }
                        if (freshCoords?.optBoolean("ok", false) == true && freshCoords.optDouble("x", 0.0) > 0.0) {
                            appendLog("Tapping Claude orange Send button directly at fresh (${freshCoords.optDouble("x", 0.0).toInt()}, ${freshCoords.optDouble("y", 0.0).toInt()})...")
                            performNativeWebViewTap(claudeWebView, freshCoords)
                            delay(1600L)
                            val postNative = inspectClaude(claudeWebView)
                            val postNativeComp = evalBotJson(claudeWebView, "window.__FlowraTtsBot.claudeInspectComposer($quotedPdfName)")
                            val nativePath = postNativeComp?.optString("pathname", "") ?: ""
                            if (postNative?.optBoolean("isStreaming", false) == true ||
                                postNativeComp?.optBoolean("isStreaming", false) == true ||
                                postNativeComp?.optBoolean("hasStopButton", false) == true ||
                                postNativeComp?.optBoolean("hasSendButton", true) == false ||
                                (customPrompt.isNotBlank() && (postNativeComp?.optInt("promptLength", 1) ?: 1) == 0) ||
                                (postNative?.optInt("messageCount", 0) ?: 0) > baselineMsgCount ||
                                (baselinePathname.contains("/new") && nativePath.contains("/chat/"))
                            ) {
                                sentOk = true
                                break
                            }
                        }
                    }

                    if (!loggedDiagnosticsOnce && attempt >= 3) {
                        loggedDiagnosticsOnce = true
                        val diag = evalBotJson(claudeWebView, "window.__FlowraTtsBot.claudeInspectSendDiagnostics()")
                        val summary = diag?.optString("summary", "") ?: ""
                        if (summary.isNotBlank()) {
                            appendLog("Claude Send check: $summary")
                        }
                    }
                    delay(1000L)
                }

                if (!sentOk) {
                    val diag = evalBotJson(claudeWebView, "window.__FlowraTtsBot.claudeInspectSendDiagnostics()")
                    val summary = diag?.optString("summary", "") ?: ""
                    if (summary.isNotBlank()) {
                        appendLog("Claude Send diagnostics: $summary", isError = true)
                    }
                    failBot("Uploaded PDF & prompt to Claude, but could not trigger the orange Send arrow button.")
                    return@launch
                }
                _state.update { it.copy(resumeCheckpoint = BotCheckpoint.CLAUDE_SENT) }
                appendLog("Sent to Claude! Waiting for Claude to finish generating script...")

                // Step 3: Wait for Claude's NEW response to finish streaming -> copy -> run full AI Studio + Gemini + Arena pipeline!
                updateStep(BotStep.WATCHING_CLAUDE, "Waiting for Claude to generate your script...")
                var sawStreamingOrGrowth = false
                var stableTicks = 0
                var lastSeenScript = ""

                for (tick in 0 until 600) {
                    delay(1000L)
                    val wv = webViewManager.getWebViewForTab(claudeTabId) ?: continue
                    ensureBotScriptInjected(wv)
                    val snapshot = inspectClaude(wv) ?: continue
                    val isStreaming = snapshot.optBoolean("isStreaming", false)
                    val msgCount = snapshot.optInt("messageCount", 0)
                    val lastSig = snapshot.optString("lastSignature", "")
                    val script = snapshot.optString("fullScript", "").trim()

                    val hasNewReply =
                        msgCount > baselineMsgCount ||
                            (lastSig.isNotEmpty() && lastSig != baselineLastSig && script.length >= 25) ||
                            (script.length > baselineLength + 30 && script.length >= 40)

                    if (isStreaming || hasNewReply) {
                        sawStreamingOrGrowth = true
                    }

                    if (isStreaming) {
                        stableTicks = 0
                        lastSeenScript = script
                        if (tick % 4 == 0) {
                            _state.update {
                                it.copy(statusMessage = "Claude generating script (${script.length} chars)...")
                            }
                        }
                        continue
                    }

                    if (sawStreamingOrGrowth && hasNewReply && script.length >= 25) {
                        if (script == lastSeenScript) {
                            stableTicks++
                        } else {
                            lastSeenScript = script
                            stableTicks = 1
                        }
                        if (stableTicks >= 2) {
                            val fullMsg = snapshot.optString("fullMessageText", "").trim()
                            captureVideoPagesFromClaudeText(fullMsg, script)
                            appendLog("Claude finished generating script (${script.length} chars)! Starting AI Studio -> Gemini -> Arena...")
                            executeFullAutomationPipeline(webViewManager, script)
                            return@launch
                        }
                    }
                }

                failBot("Timed out waiting for Claude to finish generating the script.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failBot("Full bot automation failed: ${e.message ?: "Unknown error"}")
            }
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
                syncBackgroundKeepAlive(webViewManager)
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
                            val fullMsg = snapshot.optString("fullMessageText", "").trim()
                            captureVideoPagesFromClaudeText(fullMsg, script)
                            appendLog("Claude finished generating script (${script.length} chars).")
                            executeFullAutomationPipeline(webViewManager, script)
                            return@launch
                        }
                    }
                }

                failBot("Timed out waiting for Claude response. Tap 'Run Full Bot' once ready.")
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
                syncBackgroundKeepAlive(webViewManager)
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
                val fullMsg = snapshot?.optString("fullMessageText", "")?.trim().orEmpty()
                if (extractedScript.length < 15) {
                    failBot("No script response found on the Claude tab yet. Make sure Claude has replied.")
                    return@launch
                }

                captureVideoPagesFromClaudeText(fullMsg, extractedScript)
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
                if (_state.value.detectedVideoPagesSpec.isBlank()) {
                    captureVideoPagesFromClaudeText(clean, clean)
                }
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
                syncBackgroundKeepAlive(webViewManager)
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
        rawScript: String,
        startAtStage: Int = 3
    ) {
        val script = sanitizeScriptText(rawScript)
        if (script.isNotBlank()) {
            copyToAndroidClipboard(script)
            val words = script.split(Regex("\\s+")).count { it.isNotBlank() }
            _state.update {
                it.copy(
                    isRunning = true,
                    isWatchingClaude = false,
                    currentStep = BotStep.COPYING_SCRIPT,
                    resumeCheckpoint = BotCheckpoint.SCRIPT_CAPTURED,
                    capturedScript = script,
                    scriptWordCount = words,
                    statusMessage = "Copied Video ${it.videoNumber} script ($words words). Switching to AI Studio...",
                    errorMessage = null
                )
            }
            appendLog("Copied script ($words words / ${script.length} chars) to clipboard.")
        } else {
            _state.update {
                it.copy(
                    isRunning = true,
                    isWatchingClaude = false,
                    errorMessage = null
                )
            }
        }
        syncBackgroundKeepAlive(webViewManager)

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
        appendLog("AI Studio screen detected: $currentScreen (starting at Pipeline Step $startAtStage)")

        if (startAtStage <= 3 && (currentScreen == "OTHER_AI_STUDIO_PAGE" || currentScreen == "UNKNOWN")) {
            appendLog("Not on AI Studio Playground — navigating to Playground...")
            withContext(Dispatchers.Main.immediate) {
                aiWebView.loadUrl(AI_STUDIO_DEFAULT_URL)
            }
            delay(1500L)
            waitForPageReady(aiWebView) { isAiStudioUrl(it) }
            currentScreen = inspectAiStudioScreen(aiWebView)
            appendLog("AI Studio screen after opening Playground: $currentScreen")
        }

        // Pipeline Step 3: Select Gemini 3.8 Flash TTS if starting at Stage <= 3
        if (startAtStage <= 3 && currentScreen != "DIALOG_EDITOR" && currentScreen != "SPEECH_LANDING" && currentScreen != "SPEAKER_SETTINGS") {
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

        // Pipeline Step 4: Tap "+ Create new dialog"
        currentScreen = inspectAiStudioScreen(aiWebView)
        if (startAtStage <= 4 && currentScreen != "DIALOG_EDITOR" && currentScreen != "SPEAKER_SETTINGS") {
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

        // Pipeline Step 5: Change Speaker 1 Voice -> "Algenib" & Style -> "Friendly"
        if (startAtStage <= 5) {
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
        } // end startAtStage <= 5

        // Pipeline Step 6: Paste copied script & click bottom-right "Run" button
        if (startAtStage <= 6) {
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

        // Step 10: Snapshot pre-Run audio state & click bottom-right "Run" button
        updateStep(BotStep.CLICKING_RUN, "Tapping bottom-right Run button...")
        ensureBotScriptInjected(aiWebView)
        evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioResetBeforeRun()")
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
                delay(750L)
                val postCheck = evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioInspectSpeechBoxAndRun()")
                if (postCheck?.optBoolean("isRunningNow", false) == true || postCheck?.optBoolean("runEnabled", true) == false) {
                    runStarted = true
                    break
                }
                if (res.optDouble("x", 0.0) > 0.0) {
                    appendLog("Escalating Run tap via native touch...")
                    ensureTabFocusedForTouch(webViewManager, aiTabId)
                    performNativeWebViewTap(aiWebView, res)
                    delay(800L)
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
        appendLog("Clicked Run! Waiting for FULL voice generation & active Download button...")
        } // end startAtStage <= 6

        // Pipeline Step 7: Auto-pause playback silently & WAIT until full voice synthesis finishes AND Download (↓) is ACTIVE!
        updateStep(BotStep.WAITING_AND_PAUSING_AUDIO, "Generating full voice (auto-pausing playback, waiting for Download button)...")
        var sawGenerating = false
        var sawFreshOrPaused = startAtStage >= 7
        var readyStableTicks = 0
        var lastDurationSec = 0
        var lastDurationText = "0:00"
        var loggedPauseOnce = false
        var audioFullyReady = false

        // Wait up to ~8 minutes for long scripts to finish full TTS synthesis
        for (tick in 0 until 600) {
            delay(800L)
            ensureBotScriptInjected(aiWebView)
            val audioState = evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioInspectAudioAndPause()") ?: continue
            val pausedNow = audioState.optBoolean("pausedNow", false)
            val isGenerating = audioState.optBoolean("isGenerating", false)
            val downloadReady = audioState.optBoolean("downloadReady", false)
            val downloadEnabled = audioState.optBoolean("downloadEnabled", false)
            val durationSec = audioState.optInt("durationSeconds", 0)
            val durationText = audioState.optString("durationText", "0:00")
            val hasFreshAudio = audioState.optBoolean("hasFreshAudio", false)

            if (pausedNow) {
                sawFreshOrPaused = true
                if (!loggedPauseOnce) {
                    loggedPauseOnce = true
                    appendLog("Auto-paused TTS audio playback silently — waiting for full voice & active Download button...")
                }
            }
            if (hasFreshAudio) {
                sawFreshOrPaused = true
            }

            if (isGenerating) {
                sawGenerating = true
                readyStableTicks = 0
                lastDurationSec = durationSec
                lastDurationText = durationText
                if (tick % 8 == 0) {
                    val durHint = if (durationSec > 0) " · $durationText" else ""
                    _state.update {
                        it.copy(statusMessage = "Generating Algenib voice$durHint... (${(tick * 800) / 1000}s)")
                    }
                }
                continue
            }

            // NEVER proceed unless:
            // 1. Not generating (!isGenerating — Stop turned back into Run)
            // 2. Circled bottom-left Download (↓) button is genuinely ENABLED (downloadEnabled == true)
            // 3. Duration > 0:00 AND stopped growing for 4 consecutive checks (~3.2s)
            // 4. We observed generating/fresh-audio/pause OR at least 10 seconds (tick >= 12) elapsed after Run!
            val readyGate = downloadReady && downloadEnabled && durationSec > 0 &&
                (sawGenerating || sawFreshOrPaused || tick >= 12)

            if (readyGate) {
                if (durationSec == lastDurationSec) {
                    readyStableTicks++
                } else {
                    lastDurationSec = durationSec
                    lastDurationText = durationText
                    readyStableTicks = 1
                }
                if (readyStableTicks >= 4) {
                    audioFullyReady = true
                    appendLog("Full voice ready ($lastDurationText) & Download button is active! Clicking Download...")
                    break
                }
            } else {
                readyStableTicks = 0
                if (durationSec > 0) {
                    lastDurationSec = durationSec
                    lastDurationText = durationText
                }
                if (tick % 8 == 4) {
                    _state.update {
                        it.copy(statusMessage = "Waiting for voice to finish & Download button to activate... (${(tick * 800) / 1000}s)")
                    }
                }
            }
        }

        if (!audioFullyReady) {
            failBot("Timed out waiting for AI Studio voice generation to finish and activate the Download button.")
            return
        }

        // Step 12: Click the active bottom-left Download (↓) button & wait until WAV download 100% finishes BEFORE switching to Gemini!
        updateStep(BotStep.DOWNLOADING_AUDIO, "Clicking Download button & waiting for WAV to finish saving...")
        val deferred = CompletableDeferred<BotCompletedDownload>()
        audioDownloadDeferred = deferred
        awaitingAudioDownload = true

        var completedDownload: BotCompletedDownload? = null
        try {
            var downloadTriggered = false
            var triedDirectBlobExport = false
            for (attempt in 0 until 6) {
                if (deferred.isCompleted) {
                    completedDownload = deferred.getCompleted()
                    break
                }
                ensureBotScriptInjected(aiWebView)
                // Keep playback paused before downloading
                evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioInspectAudioAndPause()")
                val dlRes = evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioClickDownloadAudio()")
                if (dlRes?.optBoolean("ok", false) == true) {
                    downloadTriggered = true
                    val result = withTimeoutOrNull(5500L) { deferred.await() }
                    if (result != null) {
                        completedDownload = result
                        break
                    }
                    // Check if clicking Download opened a submenu ("Download WAV")
                    val subRes = evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioClickDownloadAudio()")
                    if (subRes?.optBoolean("clickedSubmenu", false) == true) {
                        val subWait = withTimeoutOrNull(5500L) { deferred.await() }
                        if (subWait != null) {
                            completedDownload = subWait
                            break
                        }
                    }
                }

                // Native touch tap directly on the circled Download (↓) button
                if (dlRes != null && dlRes.optDouble("x", 0.0) > 0.0) {
                    appendLog("Tapping AI Studio Download button via native touch...")
                    ensureTabFocusedForTouch(webViewManager, aiTabId)
                    performNativeWebViewTap(aiWebView, dlRes)
                    val resultNative = withTimeoutOrNull(7500L) { deferred.await() }
                    if (resultNative != null) {
                        completedDownload = resultNative
                        break
                    }
                }

                // Fallback AFTER real Download button attempts: export ONLY fresh post-Run <audio>/Blob via StudioDownloadBridge
                if (attempt >= 1 && (!triedDirectBlobExport || attempt == 3)) {
                    triedDirectBlobExport = true
                    val directRes = evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioDirectExportAudioBlob()")
                    if (directRes?.optBoolean("ok", false) == true) {
                        downloadTriggered = true
                        appendLog("Exporting fresh TTS audio (${directRes.optString("mode", "blob")}) via Flowra DownloadBridge...")
                        val directWait = withTimeoutOrNull(16000L) { deferred.await() }
                        if (directWait != null) {
                            completedDownload = directWait
                            break
                        }
                    }
                }
                delay(800L)
            }

            if (completedDownload == null && downloadTriggered) {
                completedDownload = withTimeoutOrNull(30000L) { deferred.await() }
            }
        } finally {
            awaitingAudioDownload = false
            audioDownloadDeferred = null
        }

        if (completedDownload == null) {
            failBot("Voice finished generating, but could not save the WAV file from AI Studio's Download button.")
            return
        }

        _state.update { it.copy(resumeCheckpoint = BotCheckpoint.AUDIO_DOWNLOADED) }
        appendLog("Audio downloaded: ${completedDownload.fileName} (${(completedDownload.sizeBytes / 1024L).coerceAtLeast(1L)} KB). Now switching to Gemini...")

        // =====================================================================
        // STAGE B: GOOGLE GEMINI (gemini.google.com) -> "Srt file" -> UPLOAD WAV -> JSON COPY
        // =====================================================================
        executeGeminiSrtStage(webViewManager, completedDownload)
    }

    private suspend fun executeGeminiSrtStage(
        webViewManager: WebViewManager,
        audioDownload: BotCompletedDownload?,
        startAtStage: Int = 8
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

        // Pipeline Step 8: Open top-left sidebar menu (=) -> tap pinned "Srt file" chat
        val chatName = _state.value.geminiChatName
        val safeChatName = JSONObject.quote(chatName)
        if (startAtStage <= 8) {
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
        }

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

        var detectedHasNewCard = false
        var detectedViewerOpen = false
        var detectedHasNewInlineCode = false

        // Pipeline Step 9: Upload WAV & send "Do same as before" -> wait for Gemini SRT/JSON
        if (startAtStage <= 9) {
            if (audioDownload == null) {
                failBot("No downloaded audio file available to upload to Gemini.")
                return
            }
            updateStep(BotStep.UPLOADING_AUDIO_TO_GEMINI, "Uploading ${audioDownload.fileName} to Gemini...")
            armPendingAutoUploadUri(audioDownload.uri)

        var fileUploaded = false
        try {
            for (attempt in 0 until 6) {
                if (pendingAutoUploadCount() == 0) {
                    fileUploaded = true
                    break
                }
                ensureBotScriptInjected(geminiWebView)
                val plusRes = evalBotJson(geminiWebView, "window.__FlowraTtsBot.geminiClickPlusButton()")
                delay(550L)
                if (pendingAutoUploadCount() == 0) {
                    fileUploaded = true
                    break
                }
                if (plusRes != null && plusRes.optBoolean("menuAlreadyOpen", false) != true && plusRes.optDouble("x", 0.0) > 0.0 && attempt >= 1) {
                    performNativeWebViewTap(geminiWebView, plusRes)
                    delay(550L)
                }

                val uploadRes = evalBotJson(geminiWebView, "window.__FlowraTtsBot.geminiClickUploadFilesItem()")
                delay(700L)
                if (pendingAutoUploadCount() == 0) {
                    fileUploaded = true
                    break
                }
                if (uploadRes != null && uploadRes.optDouble("x", 0.0) > 0.0) {
                    appendLog("Retrying 'Upload files' with native touch tap...")
                    performNativeWebViewTap(geminiWebView, uploadRes)
                    delay(800L)
                    if (pendingAutoUploadCount() == 0) {
                        fileUploaded = true
                        break
                    }
                }
                delay(500L)
            }
        } finally {
            if (!fileUploaded) {
                clearPendingAutoUploadUris()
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
        } else {
            // Pipeline Step 10 direct start: if Gemini is currently still generating, wait cleanly for it to stop!
            var waitGuard = 0
            while (waitGuard < 180) {
                ensureBotScriptInjected(geminiWebView)
                val st = evalBotJson(geminiWebView, "window.__FlowraTtsBot.geminiInspectChatState()")
                if (st?.optBoolean("isGenerating", false) != true) break
                _state.update { it.copy(statusMessage = "Waiting for Gemini to finish before copying...") }
                delay(1200L)
                waitGuard++
            }
        }

        // Pipeline Step 10: Open the latest file card (if not already open or inline) & copy COMPLETE untruncated content!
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

        // Save full SRT/JSON to Android Clipboard AND inside the Bot Sheet's dedicated Gemini Output section!
        copyToAndroidClipboard(extractedContent)
        val lines = extractedContent.lines().size
        appendLog("Copied complete $extractedTitle ($lines lines / ${extractedContent.length} chars) into Bot section & clipboard! Switching to Arena.ai...")

        _state.update {
            it.copy(
                resumeCheckpoint = BotCheckpoint.GEMINI_JSON_COPIED,
                geminiOutputTitle = extractedTitle,
                geminiOutputText = extractedContent
            )
        }

        // =====================================================================
        // STAGE C: ARENA.AI (arena.ai) -> NEW CHAT -> CODE (</>) + claude-sonnet-5.6 -> SRT + MAIN PROMPT
        // =====================================================================
        executeArenaStage(webViewManager, extractedContent, extractedTitle)
    }

    private suspend fun executeArenaStage(
        webViewManager: WebViewManager,
        srtOrJsonText: String,
        outputTitle: String,
        startAtStage: Int = 11
    ) {
        val targetModel = _state.value.arenaTargetModel.ifBlank { "claude-sonnet-5.6" }
        val safeModel = JSONObject.quote(targetModel)

        // Step 20: Switch to Arena.ai tab (or open https://arena.ai if not already open)
        updateStep(BotStep.SWITCHING_TO_ARENA, "Switching to Arena.ai tab...")
        var arenaTabId = webViewManager.tabsState.value.firstOrNull { isArenaUrl(it.url) }?.id
        if (arenaTabId == null) {
            appendLog("Arena.ai tab not found — opening $ARENA_DEFAULT_URL in a new tab.")
            webViewManager.openNewTab(ARENA_DEFAULT_URL, isIncognito = false)
            delay(900L)
            arenaTabId = webViewManager.activeTabId.value
        } else {
            webViewManager.selectTab(arenaTabId)
        }

        _state.update { it.copy(arenaTabId = arenaTabId) }
        webViewManager.reapplyActiveTabVisibility()

        val arenaWebView = webViewManager.getWebViewForTab(arenaTabId)
        if (arenaWebView == null) {
            failBot("Could not access Arena.ai WebView.")
            return
        }

        waitForPageReady(arenaWebView) { isArenaUrl(it) }
        delay(700L)

        // Pipeline Step 11: Fresh New Chat + Code (</>) + claude-sonnet-5.6 (skipped when starting directly at Step 12!)
        if (startAtStage <= 11) {
        // Step 21: Always ensure a fresh "New Chat" before selecting model & pasting SRT/JSON!
        updateStep(BotStep.OPENING_ARENA_NEW_CHAT, "Opening fresh New Chat on Arena.ai...")
        ensureBotScriptInjected(arenaWebView)
        val initialArena = evalBotJson(arenaWebView, "window.__FlowraTtsBot.arenaInspectState($safeModel)")
        if (initialArena?.optBoolean("isNewChat", false) != true) {
            val startedNewChat = runActionWithVerifiedTransition(
                webView = arenaWebView,
                jsAction = "window.__FlowraTtsBot.arenaStartNewChat()",
                stepLabel = "Arena New Chat",
                maxAttempts = 6,
                verifyDelayMs = 700L
            ) {
                evalBotJson(arenaWebView, "window.__FlowraTtsBot.arenaInspectState($safeModel)")?.optBoolean("isNewChat", false) == true
            }
            if (!startedNewChat) {
                appendLog("Loading $ARENA_DEFAULT_URL directly for a clean New Chat...")
                arenaWebView.loadUrl(ARENA_DEFAULT_URL)
                delay(1200L)
                waitForPageReady(arenaWebView) { isArenaUrl(it) }
                delay(600L)
            }
        }
        appendLog("Arena.ai is ready on a fresh New Chat.")

        // Step 22: Always select Code (</>) tab -> claude-sonnet-5.6, and verify Code modality is checked!
        updateStep(BotStep.SELECTING_ARENA_MODEL, "Selecting Code (</>) & $targetModel on Arena.ai...")
        ensureBotScriptInjected(arenaWebView)
        val preModelState = evalBotJson(arenaWebView, "window.__FlowraTtsBot.arenaInspectState($safeModel)")
        val alreadyRightModelAndCode =
            preModelState?.optBoolean("isTargetModelActive", false) == true &&
                preModelState.optBoolean("isCodeModalityActive", false)

        if (!alreadyRightModelAndCode) {
            val openedPicker = runActionWithVerifiedTransition(
                webView = arenaWebView,
                jsAction = "window.__FlowraTtsBot.arenaOpenModelPicker($safeModel)",
                stepLabel = "Arena model picker",
                maxAttempts = 8,
                verifyDelayMs = 650L
            ) {
                evalBotJson(arenaWebView, "window.__FlowraTtsBot.arenaInspectState($safeModel)")?.optBoolean("isModelPickerOpen", false) == true
            }
            if (!openedPicker) {
                failBot("Could not open Model picker on Arena.ai.")
                return
            }
            delay(400L)

            val selectedCodeTab = runActionWithVerifiedTransition(
                webView = arenaWebView,
                jsAction = "window.__FlowraTtsBot.arenaSelectCodeTabInPicker()",
                stepLabel = "Arena Code (</>) tab",
                maxAttempts = 6,
                verifyDelayMs = 600L
            ) {
                evalBotJson(arenaWebView, "window.__FlowraTtsBot.arenaInspectState($safeModel)")?.optBoolean("isCodeTabActiveInPicker", false) == true
            }
            if (selectedCodeTab) {
                appendLog("Selected Code (</>) category in Arena model picker.")
            } else {
                appendLog("Proceeding to search '$targetModel' directly in Arena model picker...")
            }
            delay(350L)

            val selectedModel = runActionWithVerifiedTransition(
                webView = arenaWebView,
                jsAction = "window.__FlowraTtsBot.arenaSelectModelInPicker($safeModel)",
                stepLabel = "Arena model $targetModel",
                maxAttempts = 10,
                verifyDelayMs = 700L
            ) {
                val st = evalBotJson(arenaWebView, "window.__FlowraTtsBot.arenaInspectState($safeModel)")
                st?.optBoolean("isTargetModelActive", false) == true && st.optBoolean("isModelPickerOpen", true) == false
            }
            if (!selectedModel) {
                failBot("Could not select '$targetModel' in Arena.ai model picker.")
                return
            }
            appendLog("Selected model '$targetModel' on Arena.ai!")
            delay(450L)
        }

        // Verify Code modality (</>) is definitely selected (as demonstrated at 01:58 in video)
        val ensuredCodeModality = runActionWithVerifiedTransition(
            webView = arenaWebView,
            jsAction = "window.__FlowraTtsBot.arenaEnsureCodeModality()",
            stepLabel = "Arena Code modality",
            maxAttempts = 6,
            verifyDelayMs = 550L
        ) {
            val st = evalBotJson(arenaWebView, "window.__FlowraTtsBot.arenaInspectState($safeModel)")
            st?.optBoolean("isCodeModalityActive", false) == true && st.optBoolean("isModalityMenuOpen", true) == false
        }
        if (ensuredCodeModality) {
            appendLog("Verified Code (</>) modality is active on Arena.ai.")
        }
        delay(450L)
        } // end startAtStage <= 11

        // Pipeline Step 12: Paste full SRT/JSON immediately followed by the user's Main Prompt via CHUNKED JS transfer (never stalls on 80KB-200KB SRTs!)
        val mainPrompt = _state.value.arenaMainPrompt.trim()
        val combinedArenaText = if (mainPrompt.isNotBlank()) {
            "${srtOrJsonText.trim()}\n\n$mainPrompt"
        } else {
            srtOrJsonText.trim()
        }
        updateStep(
            BotStep.PASTING_ARENA_PROMPT,
            if (mainPrompt.isNotBlank()) "Pasting SRT/JSON + Main Prompt into Arena.ai..." else "Pasting SRT/JSON into Arena.ai..."
        )
        appendLog("Transferring ${combinedArenaText.length} chars (SRT/JSON + Main Prompt) to Arena.ai in safe chunks...")

        var pastedOk = false
        val minExpectedLen = combinedArenaText.length.coerceAtMost(200)
        for (attempt in 0 until 6) {
            ensureBotScriptInjected(arenaWebView)
            val pasteRes = if (combinedArenaText.length > 8000) {
                sendPayloadToJsBuffer(arenaWebView, "arena_prompt", combinedArenaText)
                evalBotJson(arenaWebView, "window.__FlowraTtsBot.arenaPastePromptFromBuffer()")
            } else {
                val quotedCombined = JSONObject.quote(combinedArenaText)
                evalBotJson(arenaWebView, "window.__FlowraTtsBot.arenaPastePrompt($quotedCombined)")
            }
            if (pasteRes?.optBoolean("ok", false) == true) {
                // Wait 400ms so React settles & verify React did NOT clear the controlled <textarea>
                delay(400L)
                val verifySt = evalBotJson(arenaWebView, "window.__FlowraTtsBot.arenaInspectState($safeModel)")
                if ((verifySt?.optInt("promptLength", 0) ?: 0) >= minExpectedLen) {
                    pastedOk = true
                    break
                }
            }
            if (pasteRes != null && pasteRes.optDouble("x", 0.0) > 0.0) {
                appendLog("Using native Android clipboard paste fallback into Arena.ai composer...")
                copyToAndroidClipboard(combinedArenaText)
                ensureTabFocusedForTouch(webViewManager, arenaTabId)
                performNativeWebViewTap(arenaWebView, pasteRes)
                delay(300L)
                performNativeSelectAllAndPaste(arenaWebView)
                delay(650L)
                val verifyNative = evalBotJson(arenaWebView, "window.__FlowraTtsBot.arenaInspectState($safeModel)")
                if ((verifyNative?.optInt("promptLength", 0) ?: 0) >= minExpectedLen) {
                    pastedOk = true
                    break
                }
            }
            delay(550L)
        }

        if (!pastedOk) {
            failBot("Selected $targetModel (Code) on Arena.ai, but could not paste SRT/JSON + Main Prompt.")
            return
        }
        appendLog("Pasted $outputTitle + Main Prompt (${combinedArenaText.length} chars) into Arena.ai!")
        delay(500L)

        // Step 24: Prepare persistent Arena Page Images folder & upload ALL images via Dual-Engine (Direct JS + '+' Fallback)!
        var uploadedImagesSummary = ""
        val currentState = _state.value
        val requestedPages = BotPdfPageHelper.parsePageSpec(currentState.detectedVideoPagesSpec)
        val normalizedPagesSpec = BotPdfPageHelper.formatPageList(requestedPages)

        var readyImages = BotPdfPageHelper.loadSavedArenaPageImages(appContext)
        val needsFreshExtraction =
            currentState.hasSelectedPdf &&
                requestedPages.isNotEmpty() &&
                (readyImages.isEmpty() || currentState.arenaImagesPreparedForSpec != normalizedPagesSpec)

        if (needsFreshExtraction) {
            updateStep(
                BotStep.UPLOADING_ARENA_PDF_PAGES,
                "Saving PDF pages ($normalizedPagesSpec) as JPGs into Arena Page Images folder..."
            )
            appendLog("Extracting PDF pages ($normalizedPagesSpec) from ${currentState.selectedPdfName} into Arena Page Images folder...")
            val sourcePdfUri = try {
                Uri.parse(currentState.selectedPdfUri)
            } catch (_: Exception) {
                null
            }
            if (sourcePdfUri != null) {
                readyImages = BotPdfPageHelper.extractPagesToPersistentImages(
                    context = appContext,
                    sourcePdfUri = sourcePdfUri,
                    requestedPages = requestedPages,
                    videoNumber = currentState.videoNumber
                )
                if (readyImages.isNotEmpty()) {
                    _state.update {
                        it.copy(
                            arenaPageImages = readyImages,
                            arenaImagesPreparedForSpec = normalizedPagesSpec,
                            lastSlicedPdfName = "${readyImages.size} JPG image${if (readyImages.size == 1) "" else "s"} ready (pages $normalizedPagesSpec)"
                        )
                    }
                }
            }
        }

        if (readyImages.isNotEmpty()) {
            val imgCount = readyImages.size
            val totalKb = (readyImages.sumOf { it.sizeBytes } / 1024L).coerceAtLeast(1L)
            val exportSummaryLabel = "$imgCount page image${if (imgCount == 1) "" else "s"}"
            updateStep(
                BotStep.UPLOADING_ARENA_PDF_PAGES,
                "Uploading $exportSummaryLabel from Arena Page Images folder..."
            )
            appendLog("Uploading $exportSummaryLabel ($totalKb KB) from Arena Page Images folder to Arena.ai...")

            val quotedFirstName = JSONObject.quote(readyImages.first().fileName)
            var attachedOk = false

            // Engine 1 (Zero file-picker, 100% reliable): Chunked Base64 DataTransfer -> <input type="file"> & Paste/Drop
            val base64Json = BotPdfPageHelper.buildBase64JsonForArenaImages(readyImages)
            if (!base64Json.isNullOrBlank()) {
                ensureBotScriptInjected(arenaWebView)
                sendPayloadToJsBuffer(arenaWebView, "arena_images", base64Json)
                val directFiRes = evalBotJson(
                    arenaWebView,
                    "window.__FlowraTtsBot.arenaAttachImagesFromBuffer('file_input')"
                )
                if (directFiRes?.optBoolean("ok", false) == true) {
                    appendLog("Injected $imgCount image(s) directly (${directFiRes.optString("method", "file_input")}). Checking Arena previews...")
                    for (checkTick in 0 until 6) {
                        delay(550L)
                        val st = evalBotJson(arenaWebView, "window.__FlowraTtsBot.arenaInspectAttachment($quotedFirstName)")
                        val previews = st?.optInt("imagePreviewCount", 0) ?: 0
                        val hasAtt = st?.optBoolean("hasAttachment", false) == true
                        if (previews >= imgCount || (hasAtt && checkTick >= 2)) {
                            attachedOk = true
                            break
                        }
                    }
                }
                if (!attachedOk) {
                    ensureBotScriptInjected(arenaWebView)
                    sendPayloadToJsBuffer(arenaWebView, "arena_images", base64Json)
                    val pasteDropRes = evalBotJson(
                        arenaWebView,
                        "window.__FlowraTtsBot.arenaAttachImagesFromBuffer('paste_drop')"
                    )
                    if (pasteDropRes?.optBoolean("ok", false) == true) {
                        appendLog("Tried direct image paste/drop into Arena composer (${pasteDropRes.optString("method", "paste")})...")
                        for (checkTick in 0 until 6) {
                            delay(550L)
                            val st = evalBotJson(arenaWebView, "window.__FlowraTtsBot.arenaInspectAttachment($quotedFirstName)")
                            val previews = st?.optInt("imagePreviewCount", 0) ?: 0
                            val hasAtt = st?.optBoolean("hasAttachment", false) == true
                            if (previews >= imgCount || (hasAtt && checkTick >= 2)) {
                                attachedOk = true
                                break
                            }
                        }
                    }
                }
            }

            // Engine 2 Fallback: Arena.ai bottom-left '+' button + WebView onShowFileChooser FileProvider URI queue
            if (!attachedOk) {
                appendLog("Switching to Arena.ai + button auto-upload fallback with saved FileProvider URIs...")
                val uris = readyImages.mapNotNull {
                    try { Uri.parse(it.contentUri) } catch (_: Exception) { null }
                }
                if (uris.isNotEmpty()) {
                    armPendingAutoUploadUris(uris)
                    try {
                        var attemptsWithoutProgress = 0
                        val maxTotalRounds = (uris.size * 5).coerceAtLeast(7)
                        for (round in 0 until maxTotalRounds) {
                            val beforeCount = pendingAutoUploadCount()
                            if (beforeCount == 0) {
                                attachedOk = true
                                break
                            }
                            if (attemptsWithoutProgress >= 6) break

                            ensureBotScriptInjected(arenaWebView)
                            val skipDirect = attemptsWithoutProgress >= 1
                            val trigRes = evalBotJson(arenaWebView, "window.__FlowraTtsBot.arenaTriggerFileUpload($skipDirect)")
                            delay(700L)

                            if (pendingAutoUploadCount() < beforeCount) {
                                attemptsWithoutProgress = 0
                                if (pendingAutoUploadCount() == 0) {
                                    attachedOk = true
                                    break
                                }
                                delay(850L)
                                continue
                            }

                            if (trigRes != null && trigRes.optBoolean("clickedPlusButton", false) && trigRes.optDouble("x", 0.0) > 0.0) {
                                ensureTabFocusedForTouch(webViewManager, arenaTabId)
                                performNativeWebViewTap(arenaWebView, trigRes)
                                delay(700L)
                            }
                            if (pendingAutoUploadCount() < beforeCount) {
                                attemptsWithoutProgress = 0
                                if (pendingAutoUploadCount() == 0) {
                                    attachedOk = true
                                    break
                                }
                                delay(850L)
                                continue
                            }

                            val menuRes = evalBotJson(arenaWebView, "window.__FlowraTtsBot.arenaClickUploadMenuOption()")
                            delay(750L)
                            if (pendingAutoUploadCount() < beforeCount) {
                                attemptsWithoutProgress = 0
                                if (pendingAutoUploadCount() == 0) {
                                    attachedOk = true
                                    break
                                }
                                delay(850L)
                                continue
                            }

                            if (menuRes != null && menuRes.optDouble("x", 0.0) > 0.0) {
                                ensureTabFocusedForTouch(webViewManager, arenaTabId)
                                performNativeWebViewTap(arenaWebView, menuRes)
                                delay(850L)
                                if (pendingAutoUploadCount() < beforeCount) {
                                    attemptsWithoutProgress = 0
                                    if (pendingAutoUploadCount() == 0) {
                                        attachedOk = true
                                        break
                                    }
                                    delay(850L)
                                    continue
                                }
                            }

                            attemptsWithoutProgress++
                            delay(500L)
                        }
                        if (pendingAutoUploadCount() == 0) {
                            attachedOk = true
                        }
                    } finally {
                        if (!attachedOk) {
                            clearPendingAutoUploadUris()
                        }
                    }
                }
            }

            if (!attachedOk) {
                failBot("Saved $exportSummaryLabel in Arena Page Images folder, but Arena.ai did not accept the image upload.")
                return
            }

            appendLog("All $imgCount page image(s) attached to Arena.ai! Waiting for upload previews to stabilize...")
            for (attTick in 0 until 28) {
                delay(750L)
                val attSt = evalBotJson(arenaWebView, "window.__FlowraTtsBot.arenaInspectAttachment($quotedFirstName)")
                val previewCount = attSt?.optInt("imagePreviewCount", 0) ?: 0
                val hasAtt = attSt?.optBoolean("hasAttachment", false) == true
                val isUploading = attSt?.optBoolean("isUploading", false) == true
                if (!isUploading && (previewCount >= imgCount || (hasAtt && attTick >= 3))) {
                    break
                }
                if (!isUploading && attTick >= 6) {
                    break
                }
            }
            delay(750L)
            uploadedImagesSummary = " + $exportSummaryLabel"
            appendLog("Uploaded $exportSummaryLabel cleanly to Arena.ai!")
        } else if (currentState.hasSelectedPdf) {
            appendLog("No PDF page numbers noted and Arena Page Images folder is empty; continuing without page images.")
        }

        // Step 25: Tap Send in Arena.ai once pasting & page image uploads are complete
        var arenaSent = false
        if (_state.value.arenaAutoSend) {
            updateStep(BotStep.SENDING_ARENA_PROMPT, "Sending prompt$uploadedImagesSummary on Arena.ai...")
            for (attempt in 0 until 15) {
                ensureBotScriptInjected(arenaWebView)
                val sendRes = evalBotJson(arenaWebView, "window.__FlowraTtsBot.arenaClickSendButton()")
                if (sendRes?.optBoolean("ok", false) == true) {
                    delay(800L)
                    val postSt = evalBotJson(arenaWebView, "window.__FlowraTtsBot.arenaInspectState($safeModel)")
                    if (postSt?.optBoolean("isNewChat", true) == false || (postSt?.optInt("promptLength", 1) ?: 1) == 0) {
                        arenaSent = true
                        break
                    }
                    if (sendRes.optDouble("x", 0.0) > 0.0) {
                        ensureTabFocusedForTouch(webViewManager, arenaTabId)
                        performNativeWebViewTap(arenaWebView, sendRes)
                        delay(800L)
                        val postNative = evalBotJson(arenaWebView, "window.__FlowraTtsBot.arenaInspectState($safeModel)")
                        if (postNative?.optBoolean("isNewChat", true) == false || (postNative?.optInt("promptLength", 1) ?: 1) == 0) {
                            arenaSent = true
                            break
                        }
                    }
                }
                delay(900L)
            }
        }

        val finalSummary = if (arenaSent) {
            "All done! $outputTitle + Main Prompt$uploadedImagesSummary sent to $targetModel (Code) on Arena.ai."
        } else {
            "All done! $outputTitle + Main Prompt$uploadedImagesSummary ready in $targetModel (Code) on Arena.ai."
        }
        appendLog(finalSummary)

        _state.update {
            it.copy(
                isRunning = false,
                isWatchingClaude = false,
                currentStep = BotStep.COMPLETED_VIDEO_1,
                selectedStartStage = 1,
                resumeCheckpoint = BotCheckpoint.NONE,
                pausedAtStepLabel = "",
                completedCount = it.completedCount + 1,
                statusMessage = finalSummary,
                errorMessage = null
            )
        }
        webViewManager.reapplyActiveTabVisibility()
        syncBackgroundKeepAlive(webViewManager)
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
                delay(70L)
                val pasteTime = SystemClock.uptimeMillis()
                webView.dispatchKeyEvent(KeyEvent(pasteTime, pasteTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PASTE, 0))
                webView.dispatchKeyEvent(KeyEvent(pasteTime, pasteTime + 20, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_PASTE, 0))
                delay(90L)
                // Also try Ctrl+V in case KEYCODE_PASTE was ignored by Chromium textarea
                val ctrlVTime = SystemClock.uptimeMillis()
                webView.dispatchKeyEvent(KeyEvent(ctrlVTime, ctrlVTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_V, 0, KeyEvent.META_CTRL_ON))
                webView.dispatchKeyEvent(KeyEvent(ctrlVTime, ctrlVTime + 20, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_V, 0, KeyEvent.META_CTRL_ON))
            } catch (_: Exception) {
            }
        }

    private suspend fun hideSoftKeyboard(webView: WebView) =
        withContext(Dispatchers.Main.immediate) {
            try {
                val imm = appContext.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.hideSoftInputFromWindow(webView.windowToken, 0)
            } catch (_: Exception) {
            }
        }

    private suspend fun sendPayloadToJsBuffer(webView: WebView, bufferKey: String, payload: String) {
        val safeKey = JSONObject.quote(bufferKey)
        evaluateRawJs(webView, "window.__FlowraTtsBot.payloadBufferReset($safeKey)")
        val chunkSize = 12_000
        var idx = 0
        while (idx < payload.length) {
            val end = (idx + chunkSize).coerceAtMost(payload.length)
            val safeChunk = JSONObject.quote(payload.substring(idx, end))
            evaluateRawJs(webView, "window.__FlowraTtsBot.payloadBufferAppend($safeKey, $safeChunk)")
            idx = end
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
        withTimeoutOrNull(12_000L) {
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
        } ?: "null"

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
        clearPendingAutoUploadUris()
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
        syncBackgroundKeepAlive()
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

    internal fun isArenaUrl(url: String?): Boolean {
        val lower = url?.lowercase().orEmpty()
        return lower.contains("arena.ai") || lower.contains("lmarena.ai")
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
