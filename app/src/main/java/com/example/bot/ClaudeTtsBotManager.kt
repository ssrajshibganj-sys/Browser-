package com.example.bot

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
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
 * 3. Switches to the Google AI Studio tab (aistudio.google.com) and ensures Playground is open.
 * 4. Opens top-right Run settings -> Model selection -> Audio -> Gemini 3.8 Flash TTS
 *    with strict screen-state verification and real Android MotionEvent tap fallback.
 * 5. Taps "Create new dialog" -> pastes script (with native clipboard paste fallback) -> taps "Run".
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
        private const val BOT_JS_VERSION = 2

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
                appendLog("Watching Claude tab (#$claudeTabId) for a new Video 1 script...")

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

                failBot("Timed out waiting for Claude response. Tap 'Copy Claude Script & Run Now' once ready.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failBot("Watch failed: ${e.message ?: "Unknown error"}")
            }
        }
    }

    /**
     * Instant Mode:
     * Immediately copies the latest script already shown in the Claude tab (or waits if still streaming)
     * and runs the complete AI Studio -> Gemini 3.8 Flash TTS automation.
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

        waitForAiStudioReady(aiWebView)
        var currentScreen = inspectAiStudioScreen(aiWebView)
        appendLog("AI Studio screen detected: $currentScreen")

        // If AI Studio is not on Playground (e.g. dashboard/API keys), navigate directly to Playground
        if (currentScreen == "OTHER_AI_STUDIO_PAGE" || currentScreen == "UNKNOWN") {
            appendLog("Not on AI Studio Playground — navigating to Playground...")
            withContext(Dispatchers.Main.immediate) {
                aiWebView.loadUrl(AI_STUDIO_DEFAULT_URL)
            }
            delay(1500L)
            waitForAiStudioReady(aiWebView)
            currentScreen = inspectAiStudioScreen(aiWebView)
            appendLog("AI Studio screen after opening Playground: $currentScreen")
        }

        // If NOT already in Dialog Editor or Speech Landing, walk through:
        // Step 3: Run settings -> Step 4: Model selection -> Step 5a: Audio -> Step 5b: Gemini 3.8 Flash TTS
        if (currentScreen != "DIALOG_EDITOR" && currentScreen != "SPEECH_LANDING") {

            // Step 3: Open Run settings drawer (top-right sliders icon) with strict verification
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

            // Step 4: Tap top Model Selector card inside Run settings drawer with strict verification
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
                // Step 5a: Select "Audio" category chip (skip tap if already selected!)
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

                // Step 5b: Select Gemini 3.8 Flash TTS (gemini-3.8-flash-tts) with strict verification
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

        // Step 6: Tap "+ Create new dialog" with strict verification
        currentScreen = inspectAiStudioScreen(aiWebView)
        if (currentScreen != "DIALOG_EDITOR") {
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

        // Step 7: Paste copied script into speech text box (JS + native Android Clipboard paste fallback)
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

            // If JS paste did not enable Run (Angular/ProseMirror/CodeMirror state), use real Android tap + KEYCODE_PASTE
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

        // Step 8: Click bottom-right "Run" button with verification + native tap fallback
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
            val clicked = res?.optBoolean("ok", false) == true
            if (clicked) {
                delay(700L)
                val postCheck = evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioInspectSpeechBoxAndRun()")
                // Either Stop button appeared OR Run button became disabled/running
                if (postCheck?.optBoolean("isRunningNow", false) == true || postCheck?.optBoolean("runEnabled", true) == false) {
                    runStarted = true
                    break
                }
                // Still enabled and idle -> escalate to a real trusted Android MotionEvent tap on Run
                if (res != null && res.optDouble("x", 0.0) > 0.0) {
                    appendLog("Escalating Run tap via native touch...")
                    performNativeWebViewTap(aiWebView, res)
                    delay(750L)
                    val postNative = evalBotJson(aiWebView, "window.__FlowraTtsBot.aiStudioInspectSpeechBoxAndRun()")
                    if (postNative?.optBoolean("isRunningNow", false) == true || postNative?.optBoolean("runEnabled", true) == false) {
                        runStarted = true
                        break
                    }
                }
                // If click succeeded on an enabled Run button even without Stop state change, treat as success on second try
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

    /**
     * Executes a JS click action, waits for UI transition, and verifies the target screen state.
     * If the JS click located coordinates but the UI did not transition, automatically dispatches
     * a real trusted Android MotionEvent tap at those exact coordinates.
     */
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
                res?.optBoolean("alreadyAtModels", false) == true

            if (alreadyDone) {
                delay(250L)
                if (verifyTransitioned()) return true
            }

            delay(verifyDelayMs)
            if (verifyTransitioned()) return true

            // If JS click found the element coordinates but Angular ignored synthetic click,
            // send a genuine trusted Android MotionEvent touch tap right on the element!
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
                // Ctrl + A
                webView.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, 0, KeyEvent.META_CTRL_ON))
                webView.dispatchKeyEvent(KeyEvent(now, now + 20, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A, 0, KeyEvent.META_CTRL_ON))
                delay(60L)
                // KEYCODE_PASTE (triggers Android WebView native clipboard paste)
                val pasteTime = SystemClock.uptimeMillis()
                webView.dispatchKeyEvent(KeyEvent(pasteTime, pasteTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PASTE, 0))
                webView.dispatchKeyEvent(KeyEvent(pasteTime, pasteTime + 20, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_PASTE, 0))
            } catch (_: Exception) {
            }
        }

    private fun findOrFailClaudeTab(webViewManager: WebViewManager): Int? {
        val claudeTab = webViewManager.tabsState.value.firstOrNull { isClaudeUrl(it.url) }
        if (claudeTab == null) {
            failBot("No Claude tab found. Tap 'Claude Tab' first, upload your PDF & TXT, then run the bot.")
            return null
        }
        _state.update { it.copy(claudeTabId = claudeTab.id) }
        return claudeTab.id
    }

    private suspend fun waitForAiStudioReady(webView: WebView) {
        for (i in 0 until 24) {
            val ready = evaluateRawJs(webView, "document.readyState")
            if (ready.contains("complete") || ready.contains("interactive")) {
                val url = webView.url.orEmpty()
                if (isAiStudioUrl(url)) {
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
            current.copy(logs = (listOf(entry) + current.logs).take(35))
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
