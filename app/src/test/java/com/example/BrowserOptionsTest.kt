package com.example

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.provider.MediaStore
import android.view.View
import android.view.WindowManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.data.BrowserDatabase
import com.example.data.BrowserPreferences
import com.example.data.BrowserRepository
import com.example.data.FrameRateMode
import com.example.data.HomepageMode
import com.example.data.SearchEngine
import com.example.data.ThemeMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BrowserOptionsTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun `verify 120hz adaptive frame rate mode and all BrowserPreferences options persist`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = BrowserPreferences(context)

        // Default frame rate mode should be ADAPTIVE_MAX (90-120Hz)
        val initial = prefs.settingsFlow.first()
        assertEquals(FrameRateMode.ADAPTIVE_MAX, initial.frameRateMode)
        assertEquals(120f, initial.frameRateMode.targetFps, 0.01f)

        // Test toggling all preference options
        prefs.setFrameRateMode(FrameRateMode.SMOOTH_60)
        prefs.setSearchEngine(SearchEngine.DUCKDUCKGO)
        prefs.setThemeMode(ThemeMode.DARK)
        prefs.setHomepageMode(HomepageMode.GOOGLE_AI_STUDIO)
        prefs.setShowTabStrip(true)
        prefs.setAskBeforeDownload(false)
        prefs.setAdBlockEnabled(false)
        prefs.setJavaScriptEnabled(false)
        prefs.setDarkWebPages(true)
        prefs.setKeepPwasAliveInRam(false)
        prefs.setTextZoomPercent(135)
        prefs.setDownloadDestination(DownloadFolderPreset.STUDIO_DOWNLOADS.name)

        val updated = prefs.settingsFlow.first()
        assertEquals(FrameRateMode.SMOOTH_60, updated.frameRateMode)
        assertEquals(SearchEngine.DUCKDUCKGO, updated.searchEngine)
        assertEquals(ThemeMode.DARK, updated.themeMode)
        assertEquals(HomepageMode.GOOGLE_AI_STUDIO, updated.homepageMode)
        assertTrue(updated.showTabStrip)
        assertFalse(updated.askBeforeDownload)
        assertFalse(updated.adBlockEnabled)
        assertFalse(updated.javaScriptEnabled)
        assertTrue(updated.darkWebPages)
        assertFalse(updated.keepPwasAliveInRam)
        assertEquals(135, updated.textZoomPercent)
        assertEquals(DownloadFolderPreset.STUDIO_DOWNLOADS.name, updated.downloadFolderPreset)

        // Verify zoom clamping bounds (75..160)
        prefs.setTextZoomPercent(300)
        assertEquals(160, prefs.settingsFlow.first().textZoomPercent)

        // Restore defaults cleanly
        prefs.setFrameRateMode(FrameRateMode.ADAPTIVE_MAX)
        prefs.setSearchEngine(SearchEngine.GOOGLE)
        prefs.setThemeMode(ThemeMode.SYSTEM)
        prefs.setHomepageMode(HomepageMode.CHROME_START_PAGE)
        prefs.setShowTabStrip(false)
        prefs.setAskBeforeDownload(true)
        prefs.setAdBlockEnabled(true)
        prefs.setJavaScriptEnabled(true)
        prefs.setDarkWebPages(false)
        prefs.setKeepPwasAliveInRam(true)
        prefs.setTextZoomPercent(100)
        prefs.setDownloadDestination(DownloadFolderPreset.DOWNLOADS.name)

        // Verify all SearchEngine URL templates
        SearchEngine.entries.forEach { engine ->
            val built = engine.buildSearchUrl("compose 60fps")
            assertTrue(built.startsWith(engine.searchUrlTemplate))
            assertTrue(built.contains("compose"))
        }
    }

    @Test
    fun `verify Chrome File Manager chooser ACTION_GET_CONTENT, Camera & Camcorder capture, and all runtime permissions`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadowApp = Shadows.shadowOf(app)

        // Grant all runtime permissions in Robolectric shadow
        shadowApp.grantPermissions(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS
        )

        val status = DeviceAccessHelper.getPermissionsStatus(app)
        assertTrue(status.cameraGranted)
        assertTrue(status.microphoneGranted)
        assertTrue(status.locationGranted)
        assertTrue(status.notificationsGranted)
        assertTrue(status.fileManagerAndSafReady)
        assertTrue(status.allGranted)

        // Build Chrome-grade file chooser session
        val session = DeviceAccessHelper.createChromeFileChooserSession(app, null)
        assertEquals(Intent.ACTION_CHOOSER, session.chooserIntent.action)

        @Suppress("DEPRECATION")
        val targetIntent = session.chooserIntent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull(targetIntent)
        // Primary intent MUST be ACTION_GET_CONTENT + CATEGORY_OPENABLE + "*/*" so Phone File Manager, ZArchiver, MEGA, Photos, Recorder show in "Open from"
        assertEquals(Intent.ACTION_GET_CONTENT, targetIntent?.action)
        assertEquals("*/*", targetIntent?.type)
        assertTrue(targetIntent?.hasCategory(Intent.CATEGORY_OPENABLE) == true)
        assertTrue(targetIntent?.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false) == true)

        @Suppress("DEPRECATION")
        val initialIntents = session.chooserIntent.getParcelableArrayExtra(Intent.EXTRA_INITIAL_INTENTS)
        assertNotNull(initialIntents)
        val actions = initialIntents!!.mapNotNull { (it as? Intent)?.action }
        assertTrue(actions.contains(MediaStore.ACTION_IMAGE_CAPTURE))
        assertTrue(actions.contains(MediaStore.ACTION_VIDEO_CAPTURE))
        assertTrue(actions.contains(MediaStore.Audio.Media.RECORD_SOUND_ACTION))

        // Verify Camera & Camcorder output FileProvider URIs are created and resolved when Camera returns null data Intent
        assertNotNull(session.photoUri)
        assertNotNull(session.photoFile)
        session.photoFile!!.writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()))
        val resolvedUris = DeviceAccessHelper.resolveFileChooserResult(
            context = app,
            resultCode = Activity.RESULT_OK,
            data = null,
            session = session
        )
        assertNotNull(resolvedUris)
        assertEquals(1, resolvedUris!!.size)
        assertEquals(session.photoUri, resolvedUris[0])

        // Verify Geolocation permission auto-grants when location is granted
        var grantedOrigin: String? = null
        var grantedAllow = false
        DeviceAccessHelper.handleGeolocationPermissionRequest(
            context = app,
            origin = "https://aistudio.google.com",
            callback = { origin, allow, _ ->
                grantedOrigin = origin
                grantedAllow = allow
            },
            onRequestRuntimePermissions = { _, onDone -> onDone(true) }
        )
        assertEquals("https://aistudio.google.com", grantedOrigin)
        assertTrue(grantedAllow)
    }

    @Test
    fun `verify WebViewManager tab switching, persistent session, desktop mode, find in page, download prompt, and 60fps pipeline`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = WebViewManager.getInstance(context)
        manager.closeAllTabsAndResetToStartPage()

        // Verify Window frame pacing does NOT force FLAG_KEEP_SCREEN_ON during idle browsing
        // and that setKeepScreenOn toggles FLAG_KEEP_SCREEN_ON cleanly on demand
        FramePacingHelper.applyWindowFramePacing(composeRule.activity, FrameRateMode.ADAPTIVE_MAX)
        assertEquals(0, composeRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        FramePacingHelper.setKeepScreenOn(composeRule.activity.window, true)
        assertTrue((composeRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0)
        FramePacingHelper.setKeepScreenOn(composeRule.activity.window, false)
        assertEquals(0, composeRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // Open a second tab so we have 2 tabs to test delta navigation
        assertTrue(manager.openNewTab("https://developer.android.com", isIncognito = false))
        val tabs = manager.tabsState.value
        assertEquals(2, tabs.size)
        val firstTabId = tabs[0].id
        val secondTabId = tabs[1].id
        manager.selectTab(firstTabId)

        // Verify lightweight 60fps anti-throttle JS has no heavy MutationObserver
        assertFalse(WebViewManager.PAGE_VISIBILITY_OVERRIDE_JS.contains("MutationObserver"))
        assertTrue(WebViewManager.PAGE_VISIBILITY_OVERRIDE_JS.contains("loadstart"))

        // Tab delta navigation
        assertEquals(firstTabId, manager.activeTabId.value)
        manager.switchTabByDelta(1)
        assertEquals(secondTabId, manager.activeTabId.value)
        manager.switchTabByDelta(-1)
        assertEquals(firstTabId, manager.activeTabId.value)

        // Desktop mode toggle
        assertFalse(manager.tabsState.value.first { it.id == firstTabId }.isDesktopMode)
        manager.toggleDesktopModeForActiveTab()
        assertTrue(manager.tabsState.value.first { it.id == firstTabId }.isDesktopMode)
        manager.toggleDesktopModeForActiveTab()
        assertFalse(manager.tabsState.value.first { it.id == firstTabId }.isDesktopMode)

        // Find in page state lifecycle
        manager.showFindInPage()
        assertTrue(manager.findInPageState.value.isVisible)
        manager.updateFindQuery("Gemini")
        assertEquals("Gemini", manager.findInPageState.value.query)
        manager.clearFindInPage()
        assertFalse(manager.findInPageState.value.isVisible)
        assertEquals("", manager.findInPageState.value.query)

        // Download prompt & dismiss
        manager.preferences.setAskBeforeDownload(true)
        manager.triggerDirectDownload("https://example.com/model.bin", "application/octet-stream")
        assertNotNull(manager.pendingDownload.value)
        assertEquals("model.bin", manager.pendingDownload.value?.suggestedFileName)
        manager.dismissPendingDownload()
        assertNull(manager.pendingDownload.value)

        // about:blank & about:newtab normalization
        assertEquals("about:blank", manager.normalizeUrlOrSearchQuery("about:blank"))
        assertEquals(WebViewManager.NEW_TAB_URL, manager.normalizeUrlOrSearchQuery(WebViewManager.NEW_TAB_URL))

        // Verify all open WebViews remain View.VISIBLE and LAYER_TYPE_NONE for smooth HWUI rendering
        for (i in 0 until manager.persistentContainer.childCount) {
            val child = manager.persistentContainer.getChildAt(i)
            assertEquals(View.VISIBLE, child.visibility)
            assertEquals(View.LAYER_TYPE_NONE, child.layerType)
        }
        manager.closeAllTabsAndResetToStartPage()
    }

    @Test
    fun `verify Overflow Menu, Settings 60fps picker, Device Permissions card, and all Settings toggles`() {
        composeRule.waitForIdle()

        // 1. Verify Top Toolbar essentials
        composeRule.onNodeWithTag("nav_home_button").assertIsDisplayed()
        composeRule.onNodeWithTag("omnibox_input").assertIsDisplayed()
        composeRule.onNodeWithTag("tab_switcher_button").assertIsDisplayed()
        composeRule.onNodeWithTag("chrome_menu_button").assertIsDisplayed()

        // 2. Open Overflow Menu & verify all menu options exist
        composeRule.onNodeWithTag("chrome_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chrome_overflow_menu_panel").assertIsDisplayed()
        composeRule.onNodeWithTag("menu_new_tab_button").assertIsDisplayed()
        composeRule.onNodeWithTag("menu_incognito_tab_button").assertIsDisplayed()
        composeRule.onNodeWithTag("menu_history_button").assertIsDisplayed()
        composeRule.onNodeWithTag("menu_downloads_button").assertIsDisplayed()
        composeRule.onNodeWithTag("menu_bookmarks_button").assertIsDisplayed()

        // Scrollable lower menu items
        composeRule.onNodeWithTag("menu_find_in_page_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("menu_share_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("menu_copy_link_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("menu_print_pdf_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("menu_desktop_site_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("menu_add_pwa_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("menu_installed_pwas_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("menu_shield_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("menu_settings_button").performScrollTo().assertIsDisplayed()

        // 3. Open Settings & verify Device Permissions & File Manager Access + Frame Rate 60 FPS picker
        composeRule.onNodeWithTag("menu_settings_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Settings").assertIsDisplayed()
        composeRule.onNodeWithText("CHROME CHOOSER ACTIVE").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("grant_all_permissions_button").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("settings_frame_rate_row").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("settings_frame_rate_row").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("frame_rate_option_ADAPTIVE_MAX").assertIsDisplayed()
        composeRule.onNodeWithTag("frame_rate_option_SMOOTH_60").assertIsDisplayed()
        // Switch to Smooth 60 FPS then back to Adaptive Max Hz
        composeRule.onNodeWithTag("frame_rate_option_SMOOTH_60").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Smooth 60 FPS (Consistent)").assertIsDisplayed()

        composeRule.onNodeWithTag("settings_frame_rate_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("frame_rate_option_ADAPTIVE_MAX").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Adaptive Max Hz (90-120 FPS)").assertIsDisplayed()

        // 4. Verify remaining Settings switches and toggle Top Tab Strip ON -> check outside dialog -> restore OFF
        composeRule.onNodeWithTag("settings_ask_download_row").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("settings_ad_block_row").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("settings_javascript_row").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("settings_dark_web_row").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("settings_keep_pwas_alive_row").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("settings_show_tab_strip_row").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Close settings").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("compact_tab_strip_bar").assertIsDisplayed()

        // Restore Top Tab Strip OFF cleanly
        composeRule.onNodeWithTag("chrome_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("menu_settings_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_show_tab_strip_row").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Close settings").performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun `verify Start Page, Shield, PWA Creator, Installed PWAs, Site Info, Incognito, History, Downloads, and Bookmarks`() {
        composeRule.waitForIdle()

        // 1. Open Tab Switcher & switch to a New Tab (Start Page)
        composeRule.onNodeWithTag("tab_switcher_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("New tab").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // Start Page (ChromeNewTabPage) visible with smooth 60fps Speed Dial
        composeRule.onNodeWithTag("ntp_google_chip").assertIsDisplayed()
        composeRule.onNodeWithTag("ntp_shield_chip").assertIsDisplayed()
        composeRule.onNodeWithTag("ntp_search_input").assertIsDisplayed()
        composeRule.onNodeWithText("AI Studio").assertIsDisplayed()

        // 2. Open Battery Shield from Start Page chip & verify 120Hz Adaptive Frame Pacing telemetry
        composeRule.onNodeWithTag("ntp_shield_chip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("120Hz Adaptive Frame Pacing").assertIsDisplayed()
        composeRule.onNodeWithText("SMOOTH ACTIVE").assertIsDisplayed()
        composeRule.onNodeWithText("Done").performScrollTo().performClick()
        composeRule.waitForIdle()

        // 3. Open PWA / Shortcut Creator from Start Page
        composeRule.onNodeWithTag("ntp_add_pwa_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("mode_pwa_card").assertIsDisplayed()
        composeRule.onNodeWithTag("mode_shortcut_card").assertIsDisplayed()
        composeRule.onNodeWithTag("pwa_name_input").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("pin_to_home_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("create_and_open_pwa_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").performScrollTo().performClick()
        composeRule.waitForIdle()

        // 4. Open Find in Page from Overflow Menu and close it
        composeRule.onNodeWithTag("chrome_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("menu_find_in_page_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("find_in_page_input").assertIsDisplayed()
        composeRule.onNodeWithTag("find_in_page_close").performClick()
        composeRule.waitForIdle()

        // 5. Open Site Info Dialog from Overflow Menu & test Desktop site mode toggle + File Manager permission row
        composeRule.onNodeWithTag("chrome_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("menu_site_info_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("File Manager, Camera, Mic & GPS").assertIsDisplayed()
        composeRule.onNodeWithText("Desktop site mode").assertIsDisplayed()
        composeRule.onNodeWithText("Clear cookies & site storage").assertIsDisplayed()
        composeRule.onNodeWithText("Desktop site mode").performClick()
        composeRule.waitForIdle()

        // 6. Open Installed PWAs & Apps Sheet
        composeRule.onNodeWithTag("chrome_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("menu_installed_pwas_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Installed PWAs & Shortcuts").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Close PWAs list").performClick()
        composeRule.waitForIdle()

        // 7. Open Downloads Sheet & verify filter chips + Decompress Phone .ZIP / APK button
        composeRule.onNodeWithTag("chrome_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("menu_downloads_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Downloads").assertIsDisplayed()
        composeRule.onNodeWithText("Active").performClick()
        composeRule.onNodeWithText("Completed").performClick()
        composeRule.onNodeWithText("All").performClick()
        composeRule.onNodeWithTag("decompress_phone_zip_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Close downloads").performClick()
        composeRule.waitForIdle()

        // 8. Open History Sheet & Clear Browsing Data Dialog
        composeRule.onNodeWithTag("chrome_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("menu_history_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("History").assertIsDisplayed()
        composeRule.onNodeWithText("Clear data...").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Clear browsing data").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Close history").performClick()
        composeRule.waitForIdle()

        // 9. Open Bookmarks Sheet & verify starter offline bookmarks
        composeRule.onNodeWithTag("chrome_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("menu_bookmarks_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Bookmarks").assertIsDisplayed()
        composeRule.onAllNodesWithText("AI Studio")[0].assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Close bookmarks").performClick()
        composeRule.waitForIdle()

        // 10. Open Incognito Tab & verify Incognito Landing Page
        composeRule.onNodeWithTag("chrome_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("menu_incognito_tab_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("You've gone Incognito").assertIsDisplayed()

        // 11. Verify ZipArchiveHelper normalizes & extracts streaming and non-standard ZIPs containing app-debug.apk
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bos = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(bos).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("app-debug.apk"))
            zos.write("PK\u0003\u0004AndroidManifest.xml_test_payload".toByteArray())
            zos.closeEntry()
        }
        val rawZip = bos.toByteArray()
        val normalizedZip = ZipArchiveHelper.normalizeZipBytes(rawZip)
        val parsedEntries = ZipArchiveHelper.parseEntriesTolerant(normalizedZip)
        assertEquals(1, parsedEntries.size)
        assertEquals("app-debug.apk", parsedEntries[0].name)
        assertTrue(String(parsedEntries[0].data).contains("AndroidManifest.xml"))

        // Reset tabs back to default 5 tabs so repository state stays clean
        val repo = BrowserRepository(BrowserDatabase.getInstance(context))
        runBlocking {
            assertTrue(repo.allBookmarks.first().isNotEmpty())
            WebViewManager.getInstance(context).resetToDefaultFiveTabs()
        }
    }

    @Test
    fun `verify WAV audio, MP3, and ZIP magic-byte detection and pre-staged Blob download resilience`() {
        // 1. WAV header ("RIFF....WAVEfmt ") mis-sniffed as text/plain (.txt) by Chromium BlobUrlLoader
        val wavHeader = byteArrayOf(
            'R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte(),
            0x24, 0x08, 0x00, 0x00,
            'W'.code.toByte(), 'A'.code.toByte(), 'V'.code.toByte(), 'E'.code.toByte(),
            'f'.code.toByte(), 'm'.code.toByte(), 't'.code.toByte(), ' '.code.toByte()
        )
        val wavHex = wavHeader.joinToString("") { "%02x".format(it) }
        val detectedWav = DownloadHelper.detectMimeAndExtFromMagicHex(wavHex)
        assertNotNull(detectedWav)
        assertEquals("audio/wav", detectedWav?.first)
        assertEquals("wav", detectedWav?.second)

        // Verify studio_export_1794722725794.txt is automatically corrected to .wav when audio/wav is detected
        val correctedWavName = DownloadHelper.applyDetectedExtensionIfNeeded(
            "studio_export_1794722725794.txt",
            "audio/wav"
        )
        assertEquals("studio_export_1794722725794.wav", correctedWavName)

        // Verify guessName with registeredBlobMeta containing WAV magicHex & generate-speech referer
        val blobMeta = RegisteredBlobMetadata(
            blobUrl = "blob:https://aistudio.google.com/c81a24e1-991b-4c00-a111-001122334455",
            mimeType = "text/plain",
            sizeBytes = 1984512L,
            magicHex = wavHex,
            suggestedName = ""
        )
        val guessedSpeechName = DownloadHelper.guessName(
            url = "blob:https://aistudio.google.com/c81a24e1-991b-4c00-a111-001122334455",
            contentDisposition = null,
            mimeType = "text/plain",
            registeredBlobName = null,
            registeredBlobMeta = blobMeta,
            refererUrl = "https://aistudio.google.com/generate-speech"
        )
        assertTrue(guessedSpeechName.endsWith(".wav"))

        // 2. ZIP header ("PK\x03\x04") mis-sniffed as application/octet-stream (.bin)
        val zipHeader = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00)
        val detectedZip = DownloadHelper.detectMimeAndExtFromBytes(zipHeader, zipHeader.size)
        assertNotNull(detectedZip)
        assertEquals("application/zip", detectedZip?.first)
        assertEquals("zip", detectedZip?.second)
        assertEquals(
            "project_export.zip",
            DownloadHelper.applyDetectedExtensionIfNeeded("project_export.bin", "application/zip")
        )

        // 3. MP3 ID3 header ("ID3")
        val mp3Header = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 0x04, 0x00)
        val detectedMp3 = DownloadHelper.detectMimeAndExtFromBytes(mp3Header, mp3Header.size)
        assertNotNull(detectedMp3)
        assertEquals("audio/mpeg", detectedMp3?.first)
        assertEquals("mp3", detectedMp3?.second)
    }
}
