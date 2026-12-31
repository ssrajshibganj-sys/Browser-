package com.example.bot

import android.content.Context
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
    fun `verify Claude and AI Studio URL detection, JSON result parsing, and tab pairing`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bot = ClaudeTtsBotManager.getInstance(context)
        val webViewManager = WebViewManager.getInstance(context)

        assertTrue(bot.isClaudeUrl("https://claude.ai/chat/abc-123"))
        assertFalse(bot.isClaudeUrl("https://aistudio.google.com/prompts/new_chat"))
        assertTrue(bot.isAiStudioUrl("https://aistudio.google.com/prompts/new_chat"))
        assertFalse(bot.isAiStudioUrl("https://claude.ai/new"))

        val cleaned = bot.sanitizeScriptText("\u200bHello world\r\nLine 2  ")
        assertEquals("Hello world\nLine 2", cleaned)

        val parsed = bot.parseJsJsonResult("\"{\\\"ok\\\":true,\\\"screen\\\":\\\"DIALOG_EDITOR\\\"}\"")
        assertNotNull(parsed)
        assertTrue(parsed!!.optBoolean("ok"))
        assertEquals("DIALOG_EDITOR", parsed.optString("screen"))

        webViewManager.closeAllTabsAndResetToStartPage()
        val claudeTabId = bot.openOrFocusClaudeTab(webViewManager)
        val aiStudioTabId = bot.openOrFocusAiStudioTab(webViewManager)
        assertNotNull(claudeTabId)
        assertNotNull(aiStudioTabId)
        assertEquals(claudeTabId, bot.state.value.claudeTabId)
        assertEquals(aiStudioTabId, bot.state.value.aiStudioTabId)
        assertEquals("Gemini 3.8 Flash TTS", bot.state.value.targetModelName)
        assertEquals("gemini-3.8-flash-tts", bot.state.value.targetModelId)

        bot.resetBot()
        webViewManager.closeAllTabsAndResetToStartPage()
    }

    @Test
    fun `verify bot toolbar button opens Claude to AI Studio TTS sheet`() {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("claude_tts_bot_toolbar_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("claude_tts_bot_sheet").assertIsDisplayed()
        composeRule.onNodeWithText("Claude -> AI Studio TTS Bot").assertIsDisplayed()
        composeRule.onNodeWithTag("bot_auto_watch_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bot_copy_and_run_now_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("close_bot_sheet_button").performClick()
        composeRule.waitForIdle()
    }
}
