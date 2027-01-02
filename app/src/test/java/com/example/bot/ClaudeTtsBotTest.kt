package com.example.bot

import android.content.Context
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.MainActivity
import com.example.WebViewManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClaudeTtsBotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun `verify Claude, AI Studio, Gemini, and Arena URL detection, auto-upload hook, and tab pairing`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bot = ClaudeTtsBotManager.getInstance(context)
        val webViewManager = WebViewManager.getInstance(context)

        assertTrue(bot.isClaudeUrl("https://claude.ai/chat/abc-123"))
        assertFalse(bot.isClaudeUrl("https://aistudio.google.com/prompts/new_chat"))
        assertTrue(bot.isAiStudioUrl("https://aistudio.google.com/prompts/new_chat"))
        assertFalse(bot.isAiStudioUrl("https://gemini.google.com/app"))
        assertTrue(bot.isGeminiUrl("https://gemini.google.com/app/abc"))
        assertFalse(bot.isGeminiUrl("https://claude.ai/new"))
        assertTrue(bot.isArenaUrl("https://arena.ai/c/019dc9b2"))
        assertTrue(bot.isArenaUrl("https://lmarena.ai/"))
        assertFalse(bot.isArenaUrl("https://gemini.google.com/app"))

        val cleaned = bot.sanitizeScriptText("\u200bHello world\r\nLine 2  ")
        assertEquals("Hello world\nLine 2", cleaned)

        val parsed = bot.parseJsJsonResult("\"{\\\"ok\\\":true,\\\"screen\\\":\\\"DIALOG_EDITOR\\\"}\"")
        assertNotNull(parsed)
        assertTrue(parsed!!.optBoolean("ok"))
        assertEquals("DIALOG_EDITOR", parsed.optString("screen"))

        val testUri = Uri.parse("content://media/external/downloads/123")
        bot.armPendingAutoUploadUri(testUri)
        assertEquals(testUri, bot.consumePendingAutoUploadUri())
        assertNull(bot.consumePendingAutoUploadUri())

        val img1 = Uri.parse("content://com.example.fileprovider/cache_files/video_1_page_1.jpg")
        val img2 = Uri.parse("content://com.example.fileprovider/cache_files/video_1_page_2.jpg")
        bot.armPendingAutoUploadUris(listOf(img1, img2))
        val multiConsumed = bot.consumePendingAutoUploadUris(allowMultiple = true)
        assertNotNull(multiConsumed)
        assertEquals(listOf(img1, img2), multiConsumed!!.toList())
        assertNull(bot.consumePendingAutoUploadUris(allowMultiple = true))

        bot.armPendingAutoUploadUris(listOf(img1, img2))
        assertEquals(listOf(img1), bot.consumePendingAutoUploadUris(allowMultiple = false)?.toList())
        assertEquals(listOf(img2), bot.consumePendingAutoUploadUris(allowMultiple = false)?.toList())
        assertNull(bot.consumePendingAutoUploadUris(allowMultiple = false))

        webViewManager.closeAllTabsAndResetToStartPage()
        val claudeTabId = bot.openOrFocusClaudeTab(webViewManager)
        val aiStudioTabId = bot.openOrFocusAiStudioTab(webViewManager)
        val geminiTabId = bot.openOrFocusGeminiTab(webViewManager)
        val arenaTabId = bot.openOrFocusArenaTab(webViewManager)
        assertNotNull(claudeTabId)
        assertNotNull(aiStudioTabId)
        assertNotNull(geminiTabId)
        assertNotNull(arenaTabId)
        assertEquals(claudeTabId, bot.state.value.claudeTabId)
        assertEquals(aiStudioTabId, bot.state.value.aiStudioTabId)
        assertEquals(geminiTabId, bot.state.value.geminiTabId)
        assertEquals(arenaTabId, bot.state.value.arenaTabId)
        assertEquals("Gemini 3.8 Flash TTS", bot.state.value.targetModelName)
        assertEquals("gemini-3.8-flash-tts", bot.state.value.targetModelId)
        assertEquals("Algenib", bot.state.value.targetVoiceName)
        assertEquals("Friendly", bot.state.value.targetStyleName)
        assertEquals("Srt file", bot.state.value.geminiChatName)
        assertEquals("Do same as before", bot.state.value.geminiPromptText)
        assertEquals("claude-sonnet-5.6", bot.state.value.arenaTargetModel)
        assertEquals("Code", bot.state.value.arenaTargetModality)

        val testPdfUri = Uri.parse("content://com.android.providers.downloads.documents/document/42")
        bot.setSelectedPdf(testPdfUri, "story_chapter_1.pdf", 204800L)
        bot.updateClaudePromptScript("Write a 600-word Bangla script based on this PDF.")
        bot.updateArenaMainPrompt("Build an interactive animated storyboard website using the SRT timings above.")
        bot.updateArenaAutoSend(false)
        assertTrue(bot.state.value.hasSelectedPdf)
        assertEquals("story_chapter_1.pdf", bot.state.value.selectedPdfName)
        assertEquals("Write a 600-word Bangla script based on this PDF.", bot.state.value.claudePromptScript)
        assertEquals("Build an interactive animated storyboard website using the SRT timings above.", bot.state.value.arenaMainPrompt)
        assertFalse(bot.state.value.arenaAutoSend)
        bot.updateArenaAutoSend(true)
        assertTrue(bot.state.value.arenaAutoSend)
        bot.clearSelectedPdf()
        assertFalse(bot.state.value.hasSelectedPdf)

        // Verify English & Bengali page-number detection from Claude scripts
        val multiVideoClaude = """
            Video 1 (Pages 1-4): Introduction to Mechanics
            Video 2 (Pages 5, 7-9): Laws of Motion
        """.trimIndent()
        assertEquals(listOf(1, 2, 3, 4), BotPdfPageHelper.extractPagesFromClaudeResponse(multiVideoClaude, videoNumber = 1))
        assertEquals(listOf(5, 7, 8, 9), BotPdfPageHelper.extractPagesFromClaudeResponse(multiVideoClaude, videoNumber = 2))
        val banglaClaude = "ভিডিও ১ — পৃষ্ঠা নম্বর: ২ থেকে ৫, ৮\nভাবো তো, তুমি সাইকেল চালাচ্ছো..."
        assertEquals(listOf(2, 3, 4, 5, 8), BotPdfPageHelper.extractPagesFromClaudeResponse(banglaClaude, videoNumber = 1))
        assertEquals("2-5, 8", BotPdfPageHelper.formatPageList(listOf(8, 2, 3, 4, 5, 3)))

        bot.captureVideoPagesFromClaudeText(multiVideoClaude)
        assertEquals("1-4", bot.state.value.detectedVideoPagesSpec)
        bot.updateDetectedVideoPagesSpec("2-3, 6")
        assertEquals("2-3, 6", bot.state.value.detectedVideoPagesSpec)

        // Verify captured script editing & checkpoint preservation on stopBot() vs clearing on resetBot()
        bot.updateCapturedScript("Hello physics learners, welcome to Video 1.")
        assertEquals(7, bot.state.value.scriptWordCount)
        assertEquals(BotCheckpoint.SCRIPT_CAPTURED, bot.state.value.resumeCheckpoint)
        assertTrue(bot.state.value.hasResumeCheckpoint)
        bot.stopBot()
        assertFalse(bot.state.value.isBusy)
        assertEquals(BotCheckpoint.SCRIPT_CAPTURED, bot.state.value.resumeCheckpoint)
        assertTrue(bot.state.value.hasResumeCheckpoint)

        bot.resetBot()
        assertEquals(BotCheckpoint.NONE, bot.state.value.resumeCheckpoint)
        assertFalse(bot.state.value.hasResumeCheckpoint)
        assertEquals(1, bot.state.value.selectedStartStage)

        // Verify single-select starting pipeline stage (1..12) & auto-deselection of previous stage
        bot.selectStartStage(2)
        assertEquals(2, bot.state.value.selectedStartStage)
        bot.selectStartStage(7)
        assertEquals(7, bot.state.value.selectedStartStage)
        bot.selectStartStage(99)
        assertEquals(12, bot.state.value.selectedStartStage)
        bot.selectStartStage(0)
        assertEquals(1, bot.state.value.selectedStartStage)
        bot.selectStartStage(5)
        assertEquals(5, bot.state.value.selectedStartStage)
        bot.resetBot()
        assertEquals(1, bot.state.value.selectedStartStage)
        webViewManager.closeAllTabsAndResetToStartPage()
    }

    @Test
    fun `verify bot toolbar button opens 4-tab automation sheet with PDF Folder, Main Prompt, Arena Page Images Folder, and Gemini JSON sections`() {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("claude_tts_bot_toolbar_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("claude_tts_bot_sheet").assertIsDisplayed()
        composeRule.onNodeWithText("Claude -> AI Studio -> Gemini -> Arena").assertIsDisplayed()
        composeRule.onNodeWithTag("pdf_folder_section").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("claude_script_prompt_input").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("arena_main_prompt_section").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("arena_main_prompt_input").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("arena_page_images_section").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("arena_video_pages_input").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bot_run_full_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("gemini_json_output_section").performScrollTo().assertIsDisplayed()

        // Verify single-select pipeline circles update Run button & auto-deselect previous circle
        composeRule.onNodeWithTag("pipeline_stage_2").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Start: #2").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Run From Step 2").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("pipeline_stage_7").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Start: #7").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Run From Step 7").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("pipeline_stage_1").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Start: #1").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("close_bot_sheet_button").performClick()
        composeRule.waitForIdle()
    }
}
