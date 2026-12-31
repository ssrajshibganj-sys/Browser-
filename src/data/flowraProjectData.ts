export interface ProjectFileItem {
  path: string;
  layer: 'gradle' | 'data' | 'bot' | 'engine' | 'ui' | 'tests';
  summary: string;
}

export interface WorkflowPipelineStage {
  step: number;
  title: string;
  detail: string;
  target: 'Claude Tab' | 'AI Studio Tab' | 'Future Slot';
}

export const PROJECT_LAYERS: { id: 'all' | ProjectFileItem['layer']; label: string }[] = [
  { id: 'all', label: 'All' },
  { id: 'bot', label: 'TTS Bot' },
  { id: 'engine', label: 'Core Engines' },
  { id: 'ui', label: 'Compose UI' },
  { id: 'data', label: 'Data & Theme' },
  { id: 'gradle', label: 'Gradle & Res' },
  { id: 'tests', label: 'Tests & CI' },
];

export const BOT_PIPELINE_STAGES: WorkflowPipelineStage[] = [
  {
    step: 1,
    title: 'Watch & Copy Video 1 Script from Claude',
    detail: 'Reads the finished Claude reply after PDF + TXT upload and copies it to clipboard.',
    target: 'Claude Tab',
  },
  {
    step: 2,
    title: 'Switch to Google AI Studio Tab',
    detail: 'Leaves Claude tab and focuses (or opens) aistudio.google.com while keeping both tabs unthrottled.',
    target: 'AI Studio Tab',
  },
  {
    step: 3,
    title: 'Tap Top-Right Run Settings Icon',
    detail: 'Clicks the circular sliders/tune button in the Playground header.',
    target: 'AI Studio Tab',
  },
  {
    step: 4,
    title: 'Open Model Selection',
    detail: 'Clicks the top model card inside the Run settings drawer.',
    target: 'AI Studio Tab',
  },
  {
    step: 5,
    title: 'Select Audio -> Gemini 3.8 Flash TTS',
    detail: 'Taps the Audio filter chip and picks Gemini 3.8 Flash TTS (gemini-3.8-flash-tts).',
    target: 'AI Studio Tab',
  },
  {
    step: 6,
    title: 'Tap Create New Dialog',
    detail: 'Clicks "+ Create new dialog" on the Speech Playground landing screen.',
    target: 'AI Studio Tab',
  },
  {
    step: 7,
    title: 'Paste Script into Speech Text Box',
    detail: 'Injects the copied Claude script into the speech block box with native input events.',
    target: 'AI Studio Tab',
  },
  {
    step: 8,
    title: 'Tap Bottom-Right Run Button',
    detail: 'Waits for Run to enable and taps it to start TTS audio generation.',
    target: 'AI Studio Tab',
  },
  {
    step: 9,
    title: 'Video 2 Continuation Slot (Reserved)',
    detail: 'Ready to wire your Video 2 button flow next whenever you specify it.',
    target: 'Future Slot',
  },
];

export const PROJECT_FILES: ProjectFileItem[] = [
  {
    path: 'app/src/main/assets/claude_tts_bot.js',
    layer: 'bot',
    summary: 'Injected DOM automation script for Claude extraction and AI Studio Gemini 3.8 Flash TTS.',
  },
  {
    path: 'app/src/main/java/com/example/bot/ClaudeTtsBotManager.kt',
    layer: 'bot',
    summary: 'Multi-tab coroutine state machine with Auto-Watch Claude mode, retry loops, and clipboard sync.',
  },
  {
    path: 'app/src/main/java/com/example/bot/ClaudeTtsBotModels.kt',
    layer: 'bot',
    summary: 'Immutable workflow step enum, activity logs, and bot UI state models.',
  },
  {
    path: 'app/src/main/java/com/example/ui/ClaudeTtsBotSheet.kt',
    layer: 'bot',
    summary: 'Material 3 bot control sheet, 8-step live checklist, script editor, and floating active HUD.',
  },
  {
    path: 'app/src/test/java/com/example/bot/ClaudeTtsBotTest.kt',
    layer: 'tests',
    summary: 'Robolectric & Compose UI tests for Claude/AI Studio tab pairing and bot toolbar sheet.',
  },
  {
    path: 'app/build.gradle.kts',
    layer: 'gradle',
    summary: 'Compile/target SDK 36, Compose, Room KSP, Secrets plugin, safe local debug/release signing.',
  },
  {
    path: 'gradle/libs.versions.toml',
    layer: 'gradle',
    summary: 'Centralized Gradle version catalog (AGP, Kotlin, Compose BOM, Room, WebKit, Robolectric).',
  },
  {
    path: 'app/src/main/AndroidManifest.xml',
    layer: 'gradle',
    summary: 'MainActivity, multi-task PwaActivity, BrowserService, FileProvider, runtime permissions.',
  },
  {
    path: 'app/src/main/res/drawable/flowra_brand_logo.xml',
    layer: 'gradle',
    summary: 'Material Vector Drawable brand emblem and adaptive launcher icons (zero missing PNGs).',
  },
  {
    path: 'app/src/main/java/com/example/data/BrowserDatabase.kt',
    layer: 'data',
    summary: 'Room v4 database with Bookmarks, History, Downloads, Saved Tabs, and Installed PWAs.',
  },
  {
    path: 'app/src/main/java/com/example/data/BrowserPreferences.kt',
    layer: 'data',
    summary: 'DataStore preferences for 120Hz frame pacing, theme, search engine, ad shield, and zoom.',
  },
  {
    path: 'app/src/main/java/com/example/ui/theme/Type.kt',
    layer: 'data',
    summary: 'Material 3 typography using system SansSerif & Monospace fallbacks for clean builds.',
  },
  {
    path: 'app/src/main/java/com/example/WebViewManager.kt',
    layer: 'engine',
    summary: 'Multi-session unthrottled Chromium WebView engine wired with bot keep-alive & script injection.',
  },
  {
    path: 'app/src/main/java/com/example/DownloadBridge.kt',
    layer: 'engine',
    summary: 'Brave-style streaming & Blob download bridge with WAV/MP3/ZIP magic-byte detection.',
  },
  {
    path: 'app/src/main/java/com/example/PwaManager.kt',
    layer: 'engine',
    summary: 'RAM-adaptive isolated WebView pool and home screen shortcut/PWA pinning helper.',
  },
  {
    path: 'app/src/main/java/com/example/PwaActivity.kt',
    layer: 'engine',
    summary: 'Standalone multi-task Activity host for installed PWAs with isolated profiles.',
  },
  {
    path: 'app/src/main/java/com/example/BrowserService.kt',
    layer: 'engine',
    summary: 'On-demand foreground download & session keep-alive service without idle wake locks.',
  },
  {
    path: 'app/src/main/java/com/example/MainActivity.kt',
    layer: 'engine',
    summary: 'Edge-to-edge Compose host, intent routing, permission & Chrome file chooser launchers.',
  },
  {
    path: 'app/src/main/java/com/example/BrowserScreen.kt',
    layer: 'engine',
    summary: 'Primary Compose screen wiring persistent WebView container, Start Page, Bot HUD, and sheets.',
  },
  {
    path: 'app/src/main/java/com/example/ui/ChromeTopBar.kt',
    layer: 'ui',
    summary: 'Chrome-style Omnibox, Bot trigger button, tab counter, optional tab strip, and overflow menu.',
  },
  {
    path: 'app/src/main/java/com/example/ui/ChromeNewTabPage.kt',
    layer: 'ui',
    summary: 'Start Page with Speed Dial shortcuts, search box, shield status, and PWA shortcut button.',
  },
  {
    path: 'app/src/main/java/com/example/ui/BrowserSheets.kt',
    layer: 'ui',
    summary: 'Tab Switcher, Bookmarks, History, Downloads, and Site Info Compose sheets.',
  },
  {
    path: 'app/src/main/java/com/example/ui/PwaSheets.kt',
    layer: 'ui',
    summary: 'PWA / Website Shortcut creator and Installed PWAs manager sheets.',
  },
  {
    path: 'app/src/main/java/com/example/ui/SettingsAndShieldSheets.kt',
    layer: 'ui',
    summary: 'Settings dialog (60/120Hz picker, permissions, toggles) and Battery Shield panel.',
  },
  {
    path: 'app/src/test/java/com/example/BrowserOptionsTest.kt',
    layer: 'tests',
    summary: 'Robolectric + Compose UI tests for settings, file chooser, tabs, PWAs, and blob sniffing.',
  },
  {
    path: 'app/src/test/java/com/example/ExampleRobolectricTest.kt',
    layer: 'tests',
    summary: 'Integration tests for RAM PWA budgets, Room persistence, and multi-tab lifecycle.',
  },
  {
    path: '.github/workflows/build-release-apk.yml',
    layer: 'tests',
    summary: 'Zero-setup signed release APK GitHub Actions workflow with keystore backup export.',
  },
];
