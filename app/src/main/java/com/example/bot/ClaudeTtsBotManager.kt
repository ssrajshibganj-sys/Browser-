package com.example.bot

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.webkit.WebView
import com.example.WebViewManager
import kotlinx.coroutines.CancellationException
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
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume

/**
 * Orchestrates the custom multi-tab workflow bot inside Flowra:
 * 1. Watches or reads the Claude tab (claude.ai) after the user sends PDF + TXT files.
 * 2. Copies the generated Video 1 script cleanly (and writes it to Android Clipboard).
 * 3. Switches to the Google AI Studio tab (aistudio.google.com).
 * 4. Opens top-right Run settings -> Model selection -> Audio -> Gemini 3.8 Flash TTS.
 * 5. Taps "Create new dialog" -> pastes the copied script -> taps bottom-right "Run".
 * 6. Leaves a clean "Video 2" continuation hook for future workflow steps.
 */
class ClaudeTtsBotManager private constructor(private val appContext: Context) {

    private val botScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var activeJob: Job? = null

    private val _state = MutableStateFlow(ClaudeTtsBotState())
    val state: StateFlow<ClaudeTtsBotState> = _state.asStateFlow()

    @Volatile
    private var cachedBotJs: String? = null

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    companion object {
        const val CLAUDE_DEFAULT_URL = "https://claude.ai/new"
        const val AI_STUDIO_DEFAULT_URL = "https://aistudio.google.com/prompts/new_chat"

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
        return tabId == current.claudeTabId || tabId == current.aiStudioTabId
    }

    fun refreshDetectedTabs(webViewManager: WebViewManager) {
        val tabs = webViewManager.tabsState.value
        val claudeTab = tabs.firstOrNull { isClaudeUrl(it.url) }
        val aiStudioTab = tabs.firstOrNull { isAiStudioUrl(it.url) }
        _state.update {
            it.copy(
                claudeTabId = claudeTab?.id,
                aiStudioTabId = aiStudioTab?.id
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
        if (!isClaudeUrl(url) && !isAiStudioUrl(url)) return
        val js = loadBotAssetJs()
        if (js.isNotBlank()) {
            try {
                webView.evaluateJavascript(js, null)
            } catch (_: Exception) {
            }
        }
    }

    fun stopBot() {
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
        activeJob?.cancel()
        activeJob = null
        _state.update {
            ClaudeTtsBotState(
                targetModelName = it.targetModelName,
                targetModelId = it.targetModelId,
                claudeTabId = it.claudeTabId,
                aiStudioTabId = it.aiStudioTabId
            )
        }
    }

    /**
     * Auto-Watch Mode:
     * Watches the Claude tab while the user attaches PDF + TXT and waits for Claude's Video 1 reply.
     * As soon as Claude finishes streaming a new response, copies it and runs the AI Studio TTS flow.
     */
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
                appendLog("Watching Claude tab (#$claudeTabId) for Video 1 script...")

                var sawStreamingOrGrowth = false
                var stableTicks = 0
                var lastSeenScript = ""

                // Poll Claude up to ~10 minutes while user attaches files and Claude generates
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
                            it.copy(
                                statusMessage = "Claude is generating script (${script.length} chars)..."
                            )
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
                            executeAiStudioTtsPipeline(webViewManager, script)
                            return@launch
                        }
                    }
                }

                failBot("Timed out waiting for Claude response. Tap 'Copy & Run Now' once ready.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failBot("Watch failed: ${e.message ?: "Unknown error"}")
            }
        }
    }

    /**
     * Instant Mode:
     * Immediately copies the latest script already shown in the Claude tab and sends it to AI Studio TTS.
     */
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
                // If Claude is still mid-stream, wait briefly until it finishes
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

                executeAiStudioTtsPipeline(webViewManager, extractedScript)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failBot("Copy failed: ${e.message ?: "Unknown error"}")
            }
        }
    }

    /**
     * Runs only the AI Studio TTS steps using a script already captured (or edited by user).
     */
    fun runAiStudioWithScript(webViewManager: WebViewManager, scriptText: String) {
        val clean = scriptText.trim()
        if (clean.isEmpty()) {
            failBot("Script is empty. Copy a script from Claude first.")
            return
        }
        activeJob?.cancel()
        activeJob = botScope.launch {
            try {
                executeAiStudioTtsPipeline(webViewManager, clean)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failBot("AI Studio run failed: ${e.message ?: "Unknown error"}")
            }
        }
    }

    private suspend fun executeAiStudioTtsPipeline(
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

        // Step 2: Switch to AI Studio tab (or open it if missing)
        updateStep(BotStep.SWITCHING_TO_AI_STUDIO, "Switching to Google AI Studio tab...")
        var aiTabId = webViewManager.tabsState.value.firstOrNull { isAiStudioUrl(it.url) }?.id
        if (aiTabId == null) {
            appendLog("AI Studio tab not found — opening $AI_STUDIO_DEFAULT_URL in a new tab.")
            webViewManager.openNewTab(AI_STUDIO_DEFAULT_URL, isIncognito = false)
            delay(600L)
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

        // Wait for AI Studio page to finish initial loading
        waitForAiStudioReady(aiWebView)
        val initialScreen = inspectAiStudioScreen(aiWebView)
        appendLog("AI Studio screen detected: $initialScreen")

        // If NOT already in Dialog Editor or Speech Landing, walk through:
        // Run settings -> Model selection -> Audio -> Gemini 3.8 Flash TTS
        if (initialScreen != "DIALOG_EDITOR" && initialScreen != "SPEECH_LANDING") {
            if (initialScreen != "MODEL_SELECTION") {
                // Step 3: Tap top-right Run settings sliders icon
                if (initialScreen != "RUN_SETTINGS_OPEN") {
                    updateStep(BotStep.OPENING_RUN_SETTINGS, "Tapping top-right Run settings icon...")
                    val openedSettings = retryUntilSuccess(maxAttempts = 15, delayMs = 650L) {
                        ensureBotScriptInjected(aiWebView)
                        val res = evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioClickRunSettings()")
                        res?.optBoolean("ok", false) == true || inspectAiStudioScreen(aiWebView) == "RUN_SETTINGS_OPEN"
                    }
                    if (!openedSettings) {
                        failBot("Could not find the top-right Run settings icon in AI Studio.")
                        return
                    }
                    appendLog("Opened Run settings drawer.")
                    delay(500L)
                }

                // Step 4: Tap the Model selector card inside Run settings
                updateStep(BotStep.OPENING_MODEL_SELECTION, "Opening Model selection...")
                val openedModels = retryUntilSuccess(maxAttempts = 15, delayMs = 650L) {
                    ensureBotScriptInjected(aiWebView)
                    val res = evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioClickModelSelectorCard()")
                    res?.optBoolean("ok", false) == true || inspectAiStudioScreen(aiWebView) == "MODEL_SELECTION"
                }
                if (!openedModels) {
                    failBot("Could not open Model selection from Run settings.")
                    return
                }
                appendLog("Opened Model selection modal.")
                delay(650L)
            }

            // Step 5a: Click Audio filter chip
            updateStep(BotStep.SELECTING_AUDIO_TAB, "Selecting Audio category...")
            val selectedAudio = retryUntilSuccess(maxAttempts = 12, delayMs = 600L) {
                ensureBotScriptInjected(aiWebView)
                val res = evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioSelectAudioCategory()")
                res?.optBoolean("ok", false) == true
            }
            if (selectedAudio) {
                appendLog("Selected Audio category chip.")
                delay(600L)
            } else {
                appendLog("Audio chip not tapped directly — using model search fallback.")
            }

            // Step 5b: Select Gemini 3.8 Flash TTS (gemini-3.8-flash-tts)
            val modelName = _state.value.targetModelName
            val modelId = _state.value.targetModelId
            updateStep(BotStep.SELECTING_TTS_MODEL, "Selecting $modelName...")
            val safeName = JSONObject.quote(modelName)
            val safeId = JSONObject.quote(modelId)
            val selectedModel = retryUntilSuccess(maxAttempts = 16, delayMs = 700L) {
                ensureBotScriptInjected(aiWebView)
                val res = evalBotJson(
                    aiWebView,
                    "window.__FlowraTtsBot.aiStudioSelectTtsModel($safeName, $safeId)"
                )
                res?.optBoolean("ok", false) == true
            }
            if (!selectedModel) {
                failBot("Could not select $modelName ($modelId) in Model selection.")
                return
            }
            appendLog("Selected model: $modelName ($modelId).")
            delay(1000L)
        }

        // Step 6: Tap "Create new dialog"
        if (inspectAiStudioScreen(aiWebView) != "DIALOG_EDITOR") {
            updateStep(BotStep.CREATING_NEW_DIALOG, "Tapping Create new dialog...")
            val createdDialog = retryUntilSuccess(maxAttempts = 20, delayMs = 700L) {
                ensureBotScriptInjected(aiWebView)
                val res = evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioClickCreateNewDialog()")
                res?.optBoolean("ok", false) == true || inspectAiStudioScreen(aiWebView) == "DIALOG_EDITOR"
            }
            if (!createdDialog) {
                failBot("Could not find 'Create new dialog' button in Speech Playground.")
                return
            }
            appendLog("Clicked Create new dialog.")
            delay(850L)
        }

        // Step 7: Paste copied script into speech text box
        updateStep(BotStep.PASTING_SCRIPT, "Pasting Video ${_state.value.videoNumber} script into speech box...")
        val quotedScript = JSONObject.quote(script)
        val pasted = retryUntilSuccess(maxAttempts = 18, delayMs = 650L) {
            ensureBotScriptInjected(aiWebView)
            val res = evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioPasteScript($quotedScript)")
            res?.optBoolean("ok", false) == true
        }
        if (!pasted) {
            failBot("Could not paste script into the speech dialog text box.")
            return
        }
        appendLog("Pasted script (${script.length} chars) into speech block.")
        delay(600L)

        // Step 8: Click bottom-right "Run" button
        updateStep(BotStep.CLICKING_RUN, "Tapping bottom-right Run button...")
        val clickedRun = retryUntilSuccess(maxAttempts = 18, delayMs = 650L) {
            ensureBotScriptInjected(aiWebView)
            val res = evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioClickRunButton()")
            res?.optBoolean("ok", false) == true
        }
        if (!clickedRun) {
            failBot("Script pasted, but bottom-right Run button stayed disabled or was not found.")
            return
        }

        appendLog("Clicked Run! Gemini 3.8 Flash TTS audio generation started.")
        _state.update {
            it.copy(
                isRunning = false,
                isWatchingClaude = false,
                currentStep = BotStep.COMPLETED_VIDEO_1,
                completedCount = it.completedCount + 1,
                statusMessage = "Done! Video ${it.videoNumber} script pasted & Run clicked in AI Studio. Ready for Video 2 later.",
                errorMessage = null
            )
        }
        webViewManager.reapplyActiveTabVisibility()
    }

    private fun findOrFailClaudeTab(webViewManager: WebViewManager): Int? {
        val claudeTab = webViewManager.tabsState.value.firstOrNull { isClaudeUrl(it.url) }
        if (claudeTab == null) {
            failBot("No Claude tab found. Tap 'Open Claude' first, upload your PDF & TXT, then run the bot.")
            return null
        }
        _state.update { it.copy(claudeTabId = claudeTab.id) }
        return claudeTab.id
    }

    private suspend fun waitForAiStudioReady(webView: WebView) {
        for (i in 0 until 20) {
            val ready = evaluateRawJs(webView, "document.readyState")
            if (ready.contains("complete") || ready.contains("interactive")) {
                val url = webView.url.orEmpty()
                if (isAiStudioUrl(url)) {
                    ensureBotScriptInjected(webView)
                    delay(500L)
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
        val exists = evaluateRawJs(webView, "typeof window.__FlowraTtsBot")
        if (!exists.contains("object")) {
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

    private suspend fun retryUntilSuccess(
        maxAttempts: Int,
        delayMs: Long,
        block: suspend () -> Boolean
    ): Boolean {
        for (attempt in 0 until maxAttempts) {
            if (block()) return true
            delay(delayMs)
        }
        return false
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
            current.copy(logs = (listOf(entry) + current.logs).take(30))
        }
    }

    private fun copyToAndroidClipboard(text: String) {
        try {
            val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText("Flowra Claude Script", text))
        } catch (_: Exception) {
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

    internal fun sanitizeScriptText(raw: String): String {
        return raw
            .replace("\u200b", "")
            .replace("\r\n", "\n")
            .trim()
    }

    internal fun parseJsJsonResult(raw: String?): JSONObject? {
        if (raw.isNullOrBlank() || raw == "null" || raw == "undefined") return null
        return try {
            // evaluateJavascript double-encodes string returns as JSON strings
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
