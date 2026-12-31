import React, { useMemo, useRef, useState } from 'react';
import {
  AppWindow,
  AudioLines,
  Bookmark,
  Bot,
  Check,
  CheckCircle2,
  ChevronRight,
  Copy,
  Download,
  EyeOff,
  FileArchive,
  FileText,
  Globe,
  History,
  Home,
  Lock,
  Monitor,
  MoreVertical,
  Play,
  Plus,
  RotateCcw,
  Search,
  Settings,
  ShieldCheck,
  SlidersHorizontal,
  Smartphone,
  Square,
  Star,
  Trash2,
  X,
} from 'lucide-react';
import { FlowraLogo } from './FlowraLogo';
import {
  ActiveSheet,
  NEW_TAB_URL,
  PreviewBookmark,
  PreviewBrowserSettings,
  PreviewDownloadItem,
  PreviewHistoryItem,
  PreviewPwaItem,
  PreviewTab,
} from '../types/browser';

interface FlowraBrowserSimulatorProps {
  tabs: PreviewTab[];
  activeTabId: string;
  settings: PreviewBrowserSettings;
  bookmarks: PreviewBookmark[];
  history: PreviewHistoryItem[];
  downloads: PreviewDownloadItem[];
  installedPwas: PreviewPwaItem[];
  recentlyClosedCount: number;
  onSelectTab: (id: string) => void;
  onOpenNewTab: (url?: string, isIncognito?: boolean) => string;
  onCloseTab: (id: string) => void;
  onReopenClosedTab: () => void;
  onNavigateActiveTab: (rawInput: string) => void;
  onToggleDesktopMode: () => void;
  onToggleBookmark: (title: string, url: string) => void;
  onDeleteBookmark: (id: string) => void;
  onClearHistory: () => void;
  onCreatePwa: (item: Omit<PreviewPwaItem, 'pwaId' | 'profileName'>) => void;
  onRemovePwa: (pwaId: string) => void;
  onUpdateSettings: (patch: Partial<PreviewBrowserSettings>) => void;
  onBotStateChange: (running: boolean, step: number) => void;
}

type AiStudioScreen =
  | 'PLAYGROUND'
  | 'RUN_SETTINGS'
  | 'MODEL_SELECTION'
  | 'SPEECH_LANDING'
  | 'DIALOG_EDITOR'
  | 'RUNNING_TTS';

const BADGE_COLORS = ['#1A73E8', '#188038', '#9334E6', '#D93025', '#E37400', '#007B83'];

const SAMPLE_CLAUDE_VIDEO_1_SCRIPT =
  "Welcome back! Today we're breaking down the key insights from your PDF report in under ninety seconds. First, let's look at the core breakthrough that changes how creators produce audio stories faster than ever before.";

function getDomainLabel(url: string): string {
  if (url === NEW_TAB_URL) return '';
  try {
    const parsed = new URL(url);
    return parsed.hostname.replace(/^www\./, '');
  } catch {
    return url;
  }
}

export function FlowraBrowserSimulator({
  tabs,
  activeTabId,
  settings,
  bookmarks,
  history,
  downloads,
  installedPwas,
  recentlyClosedCount,
  onSelectTab,
  onOpenNewTab,
  onCloseTab,
  onReopenClosedTab,
  onNavigateActiveTab,
  onToggleDesktopMode,
  onToggleBookmark,
  onDeleteBookmark,
  onClearHistory,
  onCreatePwa,
  onRemovePwa,
  onUpdateSettings,
  onBotStateChange,
}: FlowraBrowserSimulatorProps) {
  const activeTab = useMemo(
    () => tabs.find((t) => t.id === activeTabId) ?? tabs[0],
    [tabs, activeTabId]
  );

  const [activeSheet, setActiveSheet] = useState<ActiveSheet>(null);
  const [omniboxValue, setOmniboxValue] = useState('');
  const [omniboxFocused, setOmniboxFocused] = useState(false);
  const [ntpSearch, setNtpSearch] = useState('');
  const [findVisible, setFindVisible] = useState(false);
  const [findQuery, setFindQuery] = useState('');
  const [downloadFilter, setDownloadFilter] = useState<'ALL' | 'ACTIVE' | 'COMPLETED'>('ALL');
  const [toastMessage, setToastMessage] = useState<string | null>(null);

  // Interactive Bot Simulation State
  const [botRunning, setBotRunning] = useState(false);
  const [botStep, setBotStep] = useState(0);
  const [botStatusText, setBotStatusText] = useState(
    'Ready — opens Claude tab, copies Video 1 script, then runs Gemini 3.8 Flash TTS in AI Studio.'
  );
  const [copiedScript, setCopiedScript] = useState('');
  const [aiStudioScreen, setAiStudioScreen] = useState<AiStudioScreen>('PLAYGROUND');
  const [modelCategory, setModelCategory] = useState<'All' | 'Audio'>('All');
  const [speechBoxText, setSpeechBoxText] = useState('');
  const botTimersRef = useRef<number[]>([]);

  // PWA creator state
  const [pwaName, setPwaName] = useState('Google AI Studio');
  const [pwaUrl, setPwaUrl] = useState('https://aistudio.google.com');
  const [pwaStandalone, setPwaStandalone] = useState(true);
  const [pwaIsolated, setPwaIsolated] = useState(true);
  const [pwaBadgeColor, setPwaBadgeColor] = useState(BADGE_COLORS[0]);
  const [pwaBadgeTag, setPwaBadgeTag] = useState('1');

  const isIncognito = activeTab.isIncognito;
  const isDark = isIncognito || settings.themeMode === 'DARK';
  const isStartPage = activeTab.url === NEW_TAB_URL;
  const isClaudePage = activeTab.url.toLowerCase().includes('claude.ai');
  const isAiStudioPage = activeTab.url.toLowerCase().includes('aistudio.google.com');
  const isBookmarked = bookmarks.some((b) => b.url === activeTab.url);

  const claudeTab = tabs.find((t) => t.url.toLowerCase().includes('claude.ai'));
  const aiStudioTab = tabs.find((t) => t.url.toLowerCase().includes('aistudio.google.com'));

  const showToast = (msg: string) => {
    setToastMessage(msg);
    window.setTimeout(() => {
      setToastMessage((prev) => (prev === msg ? null : prev));
    }, 2200);
  };

  const clearBotTimers = () => {
    botTimersRef.current.forEach((id) => window.clearTimeout(id));
    botTimersRef.current = [];
  };

  const stopBotDemo = () => {
    clearBotTimers();
    setBotRunning(false);
    setBotStep(0);
    setBotStatusText('Bot stopped.');
    onBotStateChange(false, 0);
  };

  const startBotDemo = () => {
    clearBotTimers();
    setActiveSheet(null);
    setBotRunning(true);
    setBotStep(1);
    onBotStateChange(true, 1);

    // Ensure Claude tab exists & focus it first
    const claudeId = claudeTab ? claudeTab.id : onOpenNewTab('https://claude.ai/new', false);
    onSelectTab(claudeId);
    setBotStatusText('Step 1/8 · Copying Video 1 script from Claude...');

    const schedule = (ms: number, fn: () => void) => {
      const id = window.setTimeout(fn, ms);
      botTimersRef.current.push(id);
    };

    schedule(1100, () => {
      setCopiedScript(SAMPLE_CLAUDE_VIDEO_1_SCRIPT);
      setBotStep(2);
      onBotStateChange(true, 2);
      setBotStatusText('Step 2/8 · Switching from Claude to AI Studio tab...');
      const aiId = aiStudioTab
        ? aiStudioTab.id
        : onOpenNewTab('https://aistudio.google.com/prompts/new_chat', false);
      onSelectTab(aiId);
      setAiStudioScreen('PLAYGROUND');
      setModelCategory('All');
      setSpeechBoxText('');
    });

    schedule(2200, () => {
      setBotStep(3);
      onBotStateChange(true, 3);
      setBotStatusText('Step 3/8 · Clicking top-right Run settings icon...');
      setAiStudioScreen('RUN_SETTINGS');
    });

    schedule(3300, () => {
      setBotStep(4);
      onBotStateChange(true, 4);
      setBotStatusText('Step 4/8 · Clicking model card -> Model selection...');
      setAiStudioScreen('MODEL_SELECTION');
      setModelCategory('All');
    });

    schedule(4400, () => {
      setBotStep(5);
      onBotStateChange(true, 5);
      setBotStatusText('Step 5/8 · Filtering Audio -> Selecting Gemini 3.8 Flash TTS...');
      setModelCategory('Audio');
    });

    schedule(5600, () => {
      setBotStep(6);
      onBotStateChange(true, 6);
      setBotStatusText('Step 6/8 · Clicking Create new dialog...');
      setAiStudioScreen('SPEECH_LANDING');
    });

    schedule(6800, () => {
      setBotStep(7);
      onBotStateChange(true, 7);
      setBotStatusText('Step 7/8 · Pasting copied script into speech text box...');
      setAiStudioScreen('DIALOG_EDITOR');
      setSpeechBoxText(SAMPLE_CLAUDE_VIDEO_1_SCRIPT);
    });

    schedule(8000, () => {
      setBotStep(8);
      onBotStateChange(true, 8);
      setBotStatusText('Step 8/8 · Clicking bottom-right Run button...');
      setAiStudioScreen('RUNNING_TTS');
    });

    schedule(9200, () => {
      setBotRunning(false);
      setBotStep(9);
      onBotStateChange(false, 9);
      setBotStatusText('Done! Video 1 TTS started in AI Studio. Ready for Video 2 next.');
      showToast('Video 1 TTS Run clicked!');
    });
  };

  // Authentic Flowra Material You surface tokens from Color.kt
  const bgCanvas = isIncognito
    ? 'bg-[#1A1A1D] text-[#E8EAED]'
    : isDark
    ? 'bg-[#1F2023] text-[#E8EAED]'
    : 'bg-[#FFFFFF] text-[#1F2023]';

  const bgSurface = isIncognito
    ? 'bg-[#292A2E]'
    : isDark
    ? 'bg-[#28292D]'
    : 'bg-[#F8F9FA]';

  const bgContainer = isIncognito
    ? 'bg-[#35363A]'
    : isDark
    ? 'bg-[#33353A]'
    : 'bg-[#EDF2FA]';

  const borderHairline = isDark ? 'border-white/10' : 'border-slate-200';
  const mutedText = isDark ? 'text-[#9AA0A6]' : 'text-[#5F6368]';
  const accentText = isIncognito
    ? 'text-[#A8C7FA]'
    : isDark
    ? 'text-[#8AB4F8]'
    : 'text-[#1A73E8]';

  const handleOmniboxSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    const value = omniboxValue.trim();
    if (!value) return;
    onNavigateActiveTab(value);
    setOmniboxFocused(false);
  };

  const handleNtpSearchSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    const value = ntpSearch.trim();
    if (!value) return;
    onNavigateActiveTab(value);
    setNtpSearch('');
  };

  const openPwaCreatorForCurrent = () => {
    const targetUrl = isStartPage ? 'https://aistudio.google.com' : activeTab.url;
    const targetName = isStartPage ? 'Google AI Studio' : activeTab.title;
    setPwaUrl(targetUrl);
    setPwaName(targetName);
    setPwaBadgeTag(String(installedPwas.length + 1));
    setActiveSheet('PWA_CREATOR');
  };

  const filteredDownloads = downloads.filter((d) => {
    if (downloadFilter === 'ALL') return true;
    return d.status === downloadFilter;
  });

  return (
    <div
      className={`relative flex flex-col w-full h-full min-h-[620px] lg:min-h-[700px] rounded-2xl overflow-hidden border ${borderHairline} shadow-lg ${bgCanvas}`}
    >
      {/* Optional Compact Top Tab Strip */}
      {settings.showTabStrip && (
        <div
          className={`flex items-center gap-1.5 px-2.5 py-1.5 border-b ${borderHairline} ${bgSurface} overflow-x-auto no-scrollbar`}
        >
          {tabs.map((tab) => {
            const selected = tab.id === activeTab.id;
            return (
              <div
                key={tab.id}
                className={`flex items-center gap-1.5 pl-2.5 pr-1 py-1 rounded-lg text-xs max-w-[140px] shrink-0 transition-colors ${
                  selected
                    ? isDark
                      ? 'bg-[#3C4043] text-white font-medium'
                      : 'bg-white text-slate-900 font-medium shadow-xs'
                    : isDark
                    ? 'bg-[#232428] text-[#9AA0A6] hover:text-white'
                    : 'bg-slate-200/70 text-slate-600 hover:text-slate-900'
                }`}
              >
                <button
                  type="button"
                  onClick={() => onSelectTab(tab.id)}
                  className="flex items-center gap-1.5 truncate text-left"
                >
                  {tab.isIncognito ? (
                    <EyeOff className="w-3 h-3 shrink-0" />
                  ) : (
                    <Globe className="w-3 h-3 shrink-0" />
                  )}
                  <span className="truncate">{tab.title}</span>
                </button>
                <button
                  type="button"
                  onClick={() => onCloseTab(tab.id)}
                  aria-label={`Close ${tab.title}`}
                  className="p-0.5 rounded hover:bg-black/15 shrink-0"
                >
                  <X className="w-3 h-3" />
                </button>
              </div>
            );
          })}
          <button
            type="button"
            onClick={() => onOpenNewTab(NEW_TAB_URL, false)}
            aria-label="New tab"
            className={`p-1.5 rounded-lg shrink-0 ${mutedText} hover:opacity-100`}
          >
            <Plus className="w-3.5 h-3.5" />
          </button>
        </div>
      )}

      {/* Chrome Top Toolbar (with Claude -> AI Studio TTS Bot button!) */}
      <div
        className={`flex items-center gap-1 px-2 py-2 border-b ${borderHairline} ${bgSurface}`}
      >
        <button
          type="button"
          onClick={() => onNavigateActiveTab(NEW_TAB_URL)}
          aria-label="Home"
          className={`min-h-[40px] min-w-[38px] flex items-center justify-center rounded-full transition-colors ${
            isDark ? 'hover:bg-white/10' : 'hover:bg-slate-200/70'
          }`}
        >
          <Home className="w-[18px] h-[18px]" />
        </button>

        {/* Omnibox Input */}
        <form onSubmit={handleOmniboxSubmit} className="flex-1 min-w-0">
          <div
            className={`flex items-center gap-2 h-10 px-3 rounded-full ${bgContainer} transition-colors`}
          >
            {isIncognito ? (
              <EyeOff className="w-4 h-4 shrink-0 text-[#A8C7FA]" />
            ) : isStartPage ? (
              <Search className={`w-4 h-4 shrink-0 ${mutedText}`} />
            ) : (
              <Lock className="w-3.5 h-3.5 shrink-0 text-[#34A853]" />
            )}
            <input
              type="text"
              value={omniboxFocused ? omniboxValue : isStartPage ? '' : getDomainLabel(activeTab.url)}
              onFocus={() => {
                setOmniboxFocused(true);
                setOmniboxValue(isStartPage ? '' : activeTab.url);
              }}
              onBlur={() => setOmniboxFocused(false)}
              onChange={(e) => setOmniboxValue(e.target.value)}
              placeholder="Search or type web address"
              aria-label="Address bar"
              className="w-full bg-transparent text-sm outline-none placeholder:text-[#9AA0A6] truncate"
            />
            {!isStartPage && !omniboxFocused && (
              <button
                type="button"
                onClick={() => {
                  onToggleBookmark(activeTab.title, activeTab.url);
                  showToast(isBookmarked ? 'Bookmark removed' : 'Bookmarked in Room DB');
                }}
                aria-label="Toggle bookmark"
                className="p-1 shrink-0"
              >
                <Star
                  className={`w-4 h-4 ${
                    isBookmarked ? 'fill-[#FBBC04] text-[#FBBC04]' : mutedText
                  }`}
                />
              </button>
            )}
          </div>
        </form>

        {/* Claude -> AI Studio TTS Bot Toolbar Trigger (ChromeTopBar.kt) */}
        <button
          type="button"
          onClick={() => setActiveSheet('BOT')}
          aria-label="Claude to AI Studio TTS Bot"
          className={`min-h-[40px] min-w-[38px] flex items-center justify-center rounded-full transition-colors ${
            botRunning
              ? 'text-[#34A853] bg-[#34A853]/15'
              : isDark
              ? 'hover:bg-white/10'
              : 'hover:bg-slate-200/70'
          }`}
        >
          <Bot className="w-[19px] h-[19px]" />
        </button>

        {/* Tab Counter Switcher */}
        <button
          type="button"
          onClick={() => setActiveSheet('TABS')}
          aria-label="Switch tabs"
          className={`min-h-[40px] min-w-[38px] flex items-center justify-center rounded-full transition-colors ${
            isDark ? 'hover:bg-white/10' : 'hover:bg-slate-200/70'
          }`}
        >
          <span
            className={`w-[22px] h-[22px] rounded-[6px] border-[1.75px] flex items-center justify-center text-[11px] font-bold tabular-nums ${
              isDark ? 'border-[#E8EAED]' : 'border-[#3C4043]'
            }`}
          >
            {tabs.length}
          </span>
        </button>

        {/* Overflow Menu */}
        <button
          type="button"
          onClick={() => setActiveSheet('MENU')}
          aria-label="More options"
          className={`min-h-[40px] min-w-[38px] flex items-center justify-center rounded-full transition-colors ${
            isDark ? 'hover:bg-white/10' : 'hover:bg-slate-200/70'
          }`}
        >
          <MoreVertical className="w-[18px] h-[18px]" />
        </button>
      </div>

      {/* Find in Page Bar */}
      {findVisible && (
        <div
          className={`flex items-center gap-2 px-3 py-2 border-b ${borderHairline} ${bgSurface}`}
        >
          <Search className={`w-4 h-4 shrink-0 ${mutedText}`} />
          <input
            type="text"
            value={findQuery}
            onChange={(e) => setFindQuery(e.target.value)}
            placeholder="Find in page..."
            className="flex-1 bg-transparent text-sm outline-none"
            autoFocus
          />
          {findQuery && <span className={`text-xs tabular-nums ${mutedText}`}>1 / 1</span>}
          <button
            type="button"
            onClick={() => {
              setFindVisible(false);
              setFindQuery('');
            }}
            aria-label="Close find in page"
            className="p-1.5 rounded-full hover:bg-black/10"
          >
            <X className="w-4 h-4" />
          </button>
        </div>
      )}

      {/* Main Viewport Area */}
      <div className="relative flex-1 overflow-y-auto">
        {isIncognito && isStartPage ? (
          <div className="px-6 py-10 max-w-md mx-auto">
            <div className="w-14 h-14 rounded-2xl bg-[#292A2E] flex items-center justify-center mb-5">
              <EyeOff className="w-7 h-7 text-[#A8C7FA]" />
            </div>
            <h2 className="text-xl font-semibold tracking-tight mb-2">You&apos;ve gone Incognito</h2>
            <p className="text-sm text-[#9AA0A6] leading-relaxed mb-6">
              Pages opened here are excluded from Flowra&apos;s offline Room history and cookies.
            </p>
            <form onSubmit={handleNtpSearchSubmit}>
              <div className="flex items-center gap-2.5 px-4 h-12 rounded-full bg-[#35363A]">
                <Search className="w-4 h-4 text-[#9AA0A6] shrink-0" />
                <input
                  type="text"
                  value={ntpSearch}
                  onChange={(e) => setNtpSearch(e.target.value)}
                  placeholder="Search privately or enter URL"
                  className="flex-1 bg-transparent text-sm text-white outline-none placeholder:text-[#9AA0A6]"
                />
              </div>
            </form>
          </div>
        ) : isStartPage ? (
          /* Start Page */
          <div className="px-5 py-6 max-w-md mx-auto">
            <div className="flex flex-col items-center text-center mb-5">
              <FlowraLogo size={52} className="mb-2.5 drop-shadow-sm" />
              <h1 className="text-2xl font-bold tracking-tight">Flowra</h1>
              <div className={`flex items-center gap-2 mt-1 text-xs ${mutedText}`}>
                <span>
                  {settings.frameRateMode === 'ADAPTIVE_MAX' ? '90–120Hz Adaptive' : '60 FPS Smooth'}
                </span>
                <span aria-hidden="true">·</span>
                <button
                  type="button"
                  onClick={() => setActiveSheet('BOT')}
                  className={`font-medium hover:underline ${accentText}`}
                >
                  Claude TTS Bot Ready
                </button>
              </div>
            </div>

            <form onSubmit={handleNtpSearchSubmit} className="mb-6">
              <div
                className={`flex items-center gap-3 px-4 h-11 rounded-full ${bgContainer} border ${borderHairline}`}
              >
                <Search className={`w-4 h-4 shrink-0 ${mutedText}`} />
                <input
                  type="text"
                  value={ntpSearch}
                  onChange={(e) => setNtpSearch(e.target.value)}
                  placeholder={`Search ${settings.searchEngine.toLowerCase()} or type URL`}
                  className="flex-1 bg-transparent text-sm outline-none placeholder:text-[#9AA0A6]"
                />
              </div>
            </form>

            {/* Speed Dial Grid */}
            <div className="grid grid-cols-4 gap-y-4 gap-x-2 mb-6">
              {bookmarks
                .filter((b) => b.isSpeedDial)
                .slice(0, 7)
                .map((item) => (
                  <button
                    key={item.id}
                    type="button"
                    onClick={() => onNavigateActiveTab(item.url)}
                    className="flex flex-col items-center gap-1.5 group min-h-[44px]"
                  >
                    <div
                      className="w-12 h-12 rounded-2xl flex items-center justify-center text-white text-sm font-semibold transition-transform group-hover:scale-105 group-active:scale-95"
                      style={{ backgroundColor: item.accent }}
                    >
                      {item.monogram}
                    </div>
                    <span className="text-[11px] font-medium truncate max-w-[68px]">
                      {item.title}
                    </span>
                  </button>
                ))}
              <button
                type="button"
                onClick={openPwaCreatorForCurrent}
                className="flex flex-col items-center gap-1.5 group min-h-[44px]"
              >
                <div
                  className={`w-12 h-12 rounded-2xl flex items-center justify-center border border-dashed ${borderHairline} ${bgSurface} transition-transform group-hover:scale-105`}
                >
                  <Plus className="w-5 h-5" />
                </div>
                <span className="text-[11px] font-medium truncate max-w-[68px]">Add PWA</span>
              </button>
            </div>

            {/* Quick Bot Launch Card */}
            <div className={`p-4 rounded-2xl ${bgSurface} border ${borderHairline}`}>
              <div className="flex items-center justify-between gap-2 mb-2">
                <div className="flex items-center gap-2">
                  <Bot className={`w-4 h-4 ${accentText}`} />
                  <span className="text-sm font-semibold">Claude &rarr; AI Studio TTS Bot</span>
                </div>
                <button
                  type="button"
                  onClick={() => setActiveSheet('BOT')}
                  className={`text-xs font-medium ${accentText} hover:underline`}
                >
                  Configure
                </button>
              </div>
              <p className={`text-xs leading-relaxed ${mutedText} mb-3`}>
                Copies Video 1 script from your Claude tab, switches to AI Studio, selects Gemini
                3.8 Flash TTS under Audio, creates a new dialog, pastes the script, and clicks Run.
              </p>
              <button
                type="button"
                onClick={startBotDemo}
                className="w-full py-2.5 rounded-xl bg-[#1A73E8] text-white text-xs font-semibold flex items-center justify-center gap-1.5 hover:opacity-95"
              >
                <Play className="w-3.5 h-3.5 fill-current" />
                Run Live 8-Step Bot Demo
              </button>
            </div>
          </div>
        ) : isClaudePage ? (
          /* Interactive Claude Tab Simulation */
          <div className="p-4 max-w-md mx-auto space-y-4">
            <div className="flex items-center justify-between">
              <span className="text-sm font-semibold">Claude · Video 1 Script</span>
              <span className={`text-xs ${mutedText}`}>claude.ai</span>
            </div>

            {/* User uploaded PDF + TXT bubble */}
            <div className={`p-3.5 rounded-2xl ${bgSurface} border ${borderHairline} space-y-2`}>
              <p className={`text-[11px] font-medium ${mutedText}`}>Attached Files</p>
              <div className="flex flex-wrap gap-2">
                <div className={`flex items-center gap-1.5 px-2.5 py-1.5 rounded-lg text-xs ${bgContainer}`}>
                  <FileText className="w-3.5 h-3.5 text-[#F28B82]" />
                  <span>source_document.pdf</span>
                </div>
                <div className={`flex items-center gap-1.5 px-2.5 py-1.5 rounded-lg text-xs ${bgContainer}`}>
                  <FileText className="w-3.5 h-3.5 text-[#8AB4F8]" />
                  <span>prompt_notes.txt</span>
                </div>
              </div>
            </div>

            {/* Claude Assistant Script Reply */}
            <div
              className={`p-4 rounded-2xl border transition-colors ${
                botRunning && botStep === 1
                  ? 'border-[#34A853] ring-1 ring-[#34A853]/40'
                  : borderHairline
              } ${bgSurface}`}
            >
              <div className="flex items-center justify-between mb-2">
                <span className="text-xs font-semibold">Video 1 Script Output</span>
                <button
                  type="button"
                  onClick={() => {
                    setCopiedScript(SAMPLE_CLAUDE_VIDEO_1_SCRIPT);
                    showToast('Copied Video 1 script');
                  }}
                  className={`flex items-center gap-1 text-xs ${accentText}`}
                >
                  <Copy className="w-3.5 h-3.5" />
                  Copy
                </button>
              </div>
              <p className="text-xs leading-relaxed">{SAMPLE_CLAUDE_VIDEO_1_SCRIPT}</p>
            </div>

            <button
              type="button"
              onClick={startBotDemo}
              className="w-full py-2.5 rounded-xl bg-[#1A73E8] text-white text-xs font-semibold flex items-center justify-center gap-1.5"
            >
              <Bot className="w-4 h-4" />
              Copy Script &amp; Send to AI Studio TTS
            </button>
          </div>
        ) : isAiStudioPage ? (
          /* Interactive AI Studio 5-Screen Simulation matching the user's screenshots! */
          <div className="h-full flex flex-col bg-[#141414] text-[#E8EAED]">
            {/* AI Studio Header */}
            <div className="flex items-center justify-between px-4 py-3 border-b border-white/10">
              <span className="text-sm font-semibold">Playground</span>
              <div className="flex items-center gap-2">
                <button
                  type="button"
                  onClick={() => setAiStudioScreen('PLAYGROUND')}
                  className="p-1.5 rounded-full hover:bg-white/10"
                  aria-label="New prompt"
                >
                  <Plus className="w-4 h-4" />
                </button>
                <button
                  type="button"
                  onClick={() => setAiStudioScreen('RUN_SETTINGS')}
                  aria-label="Run settings"
                  className={`p-2 rounded-full transition-all ${
                    botStep === 3
                      ? 'bg-[#EA580C] text-white ring-2 ring-orange-400'
                      : 'bg-white/10 hover:bg-white/20'
                  }`}
                >
                  <SlidersHorizontal className="w-4 h-4" />
                </button>
              </div>
            </div>

            <div className="relative flex-1 p-4 overflow-y-auto flex flex-col">
              {aiStudioScreen === 'PLAYGROUND' && (
                <div className="my-auto space-y-3 max-w-sm mx-auto text-left">
                  <h2 className="text-2xl font-semibold tracking-tight">
                    Build with Gemini Hydrogen
                  </h2>
                  <p className="text-xs text-[#9AA0A6] leading-relaxed">
                    Tap the top-right Run settings sliders icon (or run the Bot) to switch to Audio
                    &rarr; Gemini 3.8 Flash TTS.
                  </p>
                </div>
              )}

              {aiStudioScreen === 'RUN_SETTINGS' && (
                <div className="space-y-3">
                  <div className="flex items-center justify-between">
                    <span className="text-sm font-semibold">Run settings</span>
                    <button
                      type="button"
                      onClick={() => setAiStudioScreen('PLAYGROUND')}
                      className="p-1 rounded-full hover:bg-white/10"
                    >
                      <X className="w-4 h-4" />
                    </button>
                  </div>
                  <button
                    type="button"
                    onClick={() => setAiStudioScreen('MODEL_SELECTION')}
                    className={`w-full p-3.5 rounded-2xl border text-left transition-all ${
                      botStep === 4
                        ? 'border-orange-400 bg-orange-500/15'
                        : 'border-white/15 bg-[#1F1F22]'
                    }`}
                  >
                    <div className="flex items-center justify-between">
                      <span className="text-sm font-semibold">Gemini Hydrogen</span>
                      <ChevronRight className="w-4 h-4 text-[#9AA0A6]" />
                    </div>
                    <p className="text-xs font-mono text-[#9AA0A6] mt-0.5">gemini-4-hydrogen</p>
                    <p className="text-[11px] text-[#9AA0A6] mt-1">
                      Tap to open Model selection
                    </p>
                  </button>
                  <div className="p-3.5 rounded-2xl border border-white/10 bg-[#1F1F22]">
                    <p className="text-xs font-medium">System instructions</p>
                    <p className="text-[11px] text-[#9AA0A6] mt-0.5">
                      Optional tone and style instructions
                    </p>
                  </div>
                </div>
              )}

              {aiStudioScreen === 'MODEL_SELECTION' && (
                <div className="space-y-3">
                  <div className="flex items-center justify-between">
                    <span className="text-sm font-semibold">Model selection</span>
                    <button
                      type="button"
                      onClick={() => setAiStudioScreen('RUN_SETTINGS')}
                      className="p-1 rounded-full hover:bg-white/10"
                    >
                      <X className="w-4 h-4" />
                    </button>
                  </div>

                  {/* Category Chips */}
                  <div className="flex flex-wrap gap-1.5">
                    {(['All', 'Audio'] as const).map((cat) => (
                      <button
                        key={cat}
                        type="button"
                        onClick={() => setModelCategory(cat)}
                        className={`px-3 py-1 rounded-lg text-xs font-medium border transition-colors ${
                          modelCategory === cat
                            ? 'border-[#8AB4F8] bg-[#8AB4F8]/15 text-white'
                            : 'border-white/10 bg-[#1F1F22] text-[#9AA0A6]'
                        }`}
                      >
                        {cat}
                      </button>
                    ))}
                  </div>

                  {/* Target Gemini 3.8 Flash TTS Card */}
                  <button
                    type="button"
                    onClick={() => setAiStudioScreen('SPEECH_LANDING')}
                    className={`w-full p-3.5 rounded-2xl border text-left transition-all ${
                      botStep === 5 && modelCategory === 'Audio'
                        ? 'border-orange-400 bg-orange-500/15'
                        : 'border-white/15 bg-[#1F1F22]'
                    }`}
                  >
                    <div className="flex items-center gap-2.5">
                      <div className="w-8 h-8 rounded-lg bg-[#282B36] flex items-center justify-center">
                        <AudioLines className="w-4 h-4 text-[#8AB4F8]" />
                      </div>
                      <div>
                        <p className="text-sm font-semibold">Gemini 3.8 Flash TTS</p>
                        <p className="text-xs font-mono text-[#9AA0A6]">gemini-3.8-flash-tts</p>
                      </div>
                    </div>
                    <p className="text-[11px] text-[#9AA0A6] mt-2 leading-relaxed">
                      Flagship TTS model for Voice Design and dual-speaker screenplay control.
                    </p>
                  </button>
                </div>
              )}

              {aiStudioScreen === 'SPEECH_LANDING' && (
                <div className="space-y-4">
                  <h2 className="text-xl font-semibold tracking-tight">
                    Turn text into natural-sounding speech
                  </h2>
                  <p className="text-xs text-[#9AA0A6]">Explore Text to speech</p>
                  <button
                    type="button"
                    onClick={() => setAiStudioScreen('DIALOG_EDITOR')}
                    className={`w-full py-8 px-4 rounded-2xl border border-dashed flex flex-col items-center justify-center gap-2 transition-all ${
                      botStep === 6
                        ? 'border-orange-400 bg-orange-500/15'
                        : 'border-white/25 bg-[#1C1C1F]'
                    }`}
                  >
                    <div className="w-8 h-8 rounded-full bg-white/10 flex items-center justify-center">
                      <Plus className="w-4 h-4" />
                    </div>
                    <span className="text-sm font-medium">Create new dialog</span>
                  </button>
                </div>
              )}

              {(aiStudioScreen === 'DIALOG_EDITOR' || aiStudioScreen === 'RUNNING_TTS') && (
                <div className="flex-1 flex flex-col justify-between gap-4">
                  <div className="p-3.5 rounded-2xl border border-white/15 bg-[#1C1C1F] space-y-3">
                    <div className="flex items-center justify-between text-xs text-[#9AA0A6]">
                      <span>Speaker 1 - Fola</span>
                      <span>Style</span>
                    </div>
                    <textarea
                      value={speechBoxText}
                      onChange={(e) => setSpeechBoxText(e.target.value)}
                      rows={5}
                      placeholder="<gasp> That's a great idea! <laugh> (Type '<' for tags)"
                      className={`w-full rounded-xl p-2.5 bg-[#141414] text-xs text-white outline-none border ${
                        botStep === 7 ? 'border-orange-400' : 'border-white/10'
                      }`}
                    />
                  </div>

                  {aiStudioScreen === 'RUNNING_TTS' && (
                    <div className="p-3 rounded-xl bg-[#34A853]/15 border border-[#34A853]/40 flex items-center gap-2.5 text-xs text-[#81C995]">
                      <CheckCircle2 className="w-4 h-4 shrink-0" />
                      <span>Gemini 3.8 Flash TTS Run triggered! Generating Video 1 audio...</span>
                    </div>
                  )}

                  <div className="flex justify-end pt-2 border-t border-white/10">
                    <button
                      type="button"
                      disabled={!speechBoxText.trim()}
                      onClick={() => setAiStudioScreen('RUNNING_TTS')}
                      className={`px-5 py-2 rounded-xl text-xs font-semibold transition-colors ${
                        speechBoxText.trim()
                          ? 'bg-[#8AB4F8] text-[#111317]'
                          : 'bg-white/10 text-[#9AA0A6]'
                      }`}
                    >
                      Run
                    </button>
                  </div>
                </div>
              )}
            </div>
          </div>
        ) : (
          /* Generic Loaded Page */
          <div
            className="p-5 max-w-md mx-auto space-y-4"
            style={{ fontSize: `${Math.round((settings.textZoomPercent / 100) * 14)}px` }}
          >
            <div className={`p-5 rounded-2xl ${bgSurface} border ${borderHairline}`}>
              <div className="flex items-center justify-between gap-2 mb-3">
                <span className={`text-xs font-mono truncate ${mutedText}`}>{activeTab.url}</span>
                <span className={`text-xs shrink-0 ${mutedText}`}>
                  {activeTab.isDesktopMode ? 'Desktop UA' : 'Mobile UA'}
                </span>
              </div>
              <h2 className="text-lg font-semibold mb-2">{activeTab.title}</h2>
              <p className={`text-sm leading-relaxed ${mutedText} mb-4`}>
                Interactive web preview of Flowra&apos;s unthrottled Chromium WebView tab.
              </p>
              <div className="flex flex-wrap gap-2">
                <button
                  type="button"
                  onClick={onToggleDesktopMode}
                  className={`px-3.5 py-2 rounded-lg text-xs font-medium ${bgContainer}`}
                >
                  {activeTab.isDesktopMode ? 'Switch to Mobile Site' : 'Request Desktop Site'}
                </button>
                <button
                  type="button"
                  onClick={() => setActiveSheet('BOT')}
                  className={`px-3.5 py-2 rounded-lg text-xs font-medium ${bgContainer}`}
                >
                  Open TTS Bot
                </button>
              </div>
            </div>
          </div>
        )}

        {/* Live Floating Bot Progress HUD (matches ClaudeTtsBotFloatingHud) */}
        {botRunning && (
          <div
            onClick={() => setActiveSheet('BOT')}
            className="absolute bottom-3 left-3 right-3 z-20 p-3 rounded-2xl bg-[#1E2025]/95 border border-white/15 text-white shadow-xl flex items-center gap-2.5 cursor-pointer"
          >
            <Bot className="w-4 h-4 text-[#34A853] shrink-0" />
            <div className="min-w-0 flex-1">
              <p className="text-xs font-semibold truncate">{botStatusText}</p>
            </div>
            <button
              type="button"
              onClick={(e) => {
                e.stopPropagation();
                stopBotDemo();
              }}
              aria-label="Stop bot"
              className="p-1.5 rounded-full bg-[#F28B82]/20 text-[#F28B82] shrink-0"
            >
              <Square className="w-3.5 h-3.5 fill-current" />
            </button>
          </div>
        )}

        {/* Transient Toast */}
        {toastMessage && (
          <div className="absolute top-3 left-1/2 -translate-x-1/2 z-40 px-4 py-2 rounded-full bg-[#111317] text-white text-xs font-medium shadow-lg whitespace-nowrap">
            {toastMessage}
          </div>
        )}
      </div>

      {/* Bottom Sheets */}
      {activeSheet && (
        <div
          className="absolute inset-0 z-30 bg-black/55 backdrop-blur-[2px] flex items-end justify-center"
          onClick={() => setActiveSheet(null)}
        >
          <div
            className={`w-full max-h-[86%] rounded-t-3xl ${bgSurface} border-t ${borderHairline} flex flex-col overflow-hidden`}
            onClick={(e) => e.stopPropagation()}
          >
            <div className="pt-2.5 pb-1 flex justify-center">
              <div className={`w-10 h-1 rounded-full ${isDark ? 'bg-white/20' : 'bg-slate-300'}`} />
            </div>

            {/* BOT SHEET */}
            {activeSheet === 'BOT' && (
              <div className="flex flex-col flex-1 overflow-hidden">
                <div className={`flex items-center justify-between px-4 py-3 border-b ${borderHairline}`}>
                  <div className="flex items-center gap-2">
                    <Bot className={`w-5 h-5 ${accentText}`} />
                    <div>
                      <h3 className="text-sm font-semibold">Claude &rarr; AI Studio TTS Bot</h3>
                      <p className={`text-[11px] ${mutedText}`}>Video 1 · Gemini 3.8 Flash TTS</p>
                    </div>
                  </div>
                  <button
                    type="button"
                    onClick={() => setActiveSheet(null)}
                    className="p-1.5 rounded-full hover:bg-black/10"
                    aria-label="Close bot sheet"
                  >
                    <X className="w-4 h-4" />
                  </button>
                </div>

                <div className="p-4 space-y-3.5 overflow-y-auto">
                  <div className={`p-3 rounded-xl ${bgCanvas} border ${borderHairline} text-xs`}>
                    <p className="font-medium mb-0.5">Status</p>
                    <p className={mutedText}>{botStatusText}</p>
                  </div>

                  {/* Quick Tab Openers */}
                  <div className="grid grid-cols-2 gap-2.5">
                    <button
                      type="button"
                      onClick={() => {
                        const id = claudeTab
                          ? claudeTab.id
                          : onOpenNewTab('https://claude.ai/new', false);
                        onSelectTab(id);
                        setActiveSheet(null);
                      }}
                      className={`p-3 rounded-xl border text-left ${bgCanvas} ${
                        claudeTab ? 'border-[#34A853]/60' : borderHairline
                      }`}
                    >
                      <p className="text-xs font-semibold">Claude Tab</p>
                      <p className={`text-[11px] ${claudeTab ? 'text-[#34A853]' : mutedText}`}>
                        {claudeTab ? 'Connected' : 'Tap to open'}
                      </p>
                    </button>
                    <button
                      type="button"
                      onClick={() => {
                        const id = aiStudioTab
                          ? aiStudioTab.id
                          : onOpenNewTab('https://aistudio.google.com/prompts/new_chat', false);
                        onSelectTab(id);
                        setActiveSheet(null);
                      }}
                      className={`p-3 rounded-xl border text-left ${bgCanvas} ${
                        aiStudioTab ? 'border-[#34A853]/60' : borderHairline
                      }`}
                    >
                      <p className="text-xs font-semibold">AI Studio Tab</p>
                      <p className={`text-[11px] ${aiStudioTab ? 'text-[#34A853]' : mutedText}`}>
                        {aiStudioTab ? 'Connected' : 'Tap to open'}
                      </p>
                    </button>
                  </div>

                  {botRunning ? (
                    <button
                      type="button"
                      onClick={stopBotDemo}
                      className="w-full py-2.5 rounded-xl bg-[#D93025] text-white text-xs font-semibold"
                    >
                      Stop Running Bot
                    </button>
                  ) : (
                    <button
                      type="button"
                      onClick={startBotDemo}
                      className="w-full py-2.5 rounded-xl bg-[#1A73E8] text-white text-xs font-semibold flex items-center justify-center gap-1.5"
                    >
                      <Play className="w-3.5 h-3.5 fill-current" />
                      Run Video 1 Automation (Claude &rarr; TTS)
                    </button>
                  )}

                  {copiedScript && (
                    <div className={`p-3 rounded-xl ${bgCanvas} border ${borderHairline} space-y-1`}>
                      <p className="text-xs font-semibold">Captured Video 1 Script</p>
                      <p className={`text-[11px] leading-relaxed ${mutedText}`}>{copiedScript}</p>
                    </div>
                  )}

                  <div className={`p-3 rounded-xl ${bgContainer} text-xs`}>
                    <p className="font-semibold">Video 2 Step — Reserved</p>
                    <p className={`text-[11px] mt-0.5 ${mutedText}`}>
                      Ready to plug in your Video 2 button flow once Video 1 is tested.
                    </p>
                  </div>
                </div>
              </div>
            )}

            {/* TAB SWITCHER SHEET */}
            {activeSheet === 'TABS' && (
              <div className="flex flex-col flex-1 overflow-hidden">
                <div className={`flex items-center justify-between px-4 py-2.5 border-b ${borderHairline}`}>
                  <h3 className="text-base font-semibold">Tabs ({tabs.length})</h3>
                  <div className="flex items-center gap-1">
                    {recentlyClosedCount > 0 && (
                      <button
                        type="button"
                        onClick={() => {
                          onReopenClosedTab();
                          showToast('Reopened closed tab');
                        }}
                        className={`px-2.5 py-1.5 rounded-lg text-xs font-medium ${accentText} flex items-center gap-1`}
                      >
                        <RotateCcw className="w-3.5 h-3.5" />
                        Reopen
                      </button>
                    )}
                    <button
                      type="button"
                      onClick={() => {
                        onOpenNewTab(NEW_TAB_URL, false);
                        setActiveSheet(null);
                      }}
                      className="px-3 py-1.5 rounded-lg bg-[#1A73E8] text-white text-xs font-medium flex items-center gap-1"
                    >
                      <Plus className="w-3.5 h-3.5" />
                      New tab
                    </button>
                  </div>
                </div>
                <div className="p-4 grid grid-cols-2 gap-3 overflow-y-auto">
                  {tabs.map((tab) => {
                    const selected = tab.id === activeTab.id;
                    return (
                      <div
                        key={tab.id}
                        className={`rounded-2xl border p-3 flex flex-col justify-between min-h-[104px] ${
                          selected
                            ? 'border-[#1A73E8] ring-1 ring-[#1A73E8]/40'
                            : borderHairline
                        } ${tab.isIncognito ? 'bg-[#1A1A1D] text-white' : bgCanvas}`}
                      >
                        <div className="flex items-start justify-between gap-1">
                          <button
                            type="button"
                            onClick={() => {
                              onSelectTab(tab.id);
                              setActiveSheet(null);
                            }}
                            className="flex items-center gap-1.5 min-w-0 text-left flex-1"
                          >
                            {tab.isIncognito ? (
                              <EyeOff className="w-3.5 h-3.5 shrink-0 text-[#A8C7FA]" />
                            ) : (
                              <Globe className={`w-3.5 h-3.5 shrink-0 ${accentText}`} />
                            )}
                            <span className="text-xs font-semibold truncate">{tab.title}</span>
                          </button>
                          <button
                            type="button"
                            onClick={() => onCloseTab(tab.id)}
                            aria-label={`Close ${tab.title}`}
                            className="p-1 rounded-full hover:bg-black/15 shrink-0"
                          >
                            <X className="w-3.5 h-3.5" />
                          </button>
                        </div>
                        <button
                          type="button"
                          onClick={() => {
                            onSelectTab(tab.id);
                            setActiveSheet(null);
                          }}
                          className={`text-[11px] truncate text-left mt-3 ${mutedText}`}
                        >
                          {tab.url === NEW_TAB_URL ? 'Start Page' : getDomainLabel(tab.url)}
                        </button>
                      </div>
                    );
                  })}
                </div>
              </div>
            )}

            {/* OVERFLOW MENU */}
            {activeSheet === 'MENU' && (
              <div className="p-3 overflow-y-auto space-y-1">
                {[
                  {
                    label: 'Claude -> AI Studio TTS Bot',
                    icon: Bot,
                    action: () => setActiveSheet('BOT'),
                  },
                  {
                    label: 'New tab',
                    icon: Plus,
                    action: () => {
                      onOpenNewTab(NEW_TAB_URL, false);
                      setActiveSheet(null);
                    },
                  },
                  {
                    label: 'New Incognito tab',
                    icon: EyeOff,
                    action: () => {
                      onOpenNewTab(NEW_TAB_URL, true);
                      setActiveSheet(null);
                    },
                  },
                  { label: 'History', icon: History, action: () => setActiveSheet('HISTORY') },
                  { label: 'Downloads', icon: Download, action: () => setActiveSheet('DOWNLOADS') },
                  { label: 'Bookmarks', icon: Bookmark, action: () => setActiveSheet('BOOKMARKS') },
                  {
                    label: 'Find in page',
                    icon: Search,
                    action: () => {
                      setFindVisible(true);
                      setActiveSheet(null);
                    },
                  },
                  {
                    label: activeTab.isDesktopMode ? 'Desktop site (On)' : 'Desktop site',
                    icon: Monitor,
                    action: () => {
                      onToggleDesktopMode();
                      setActiveSheet(null);
                    },
                  },
                  {
                    label: 'Add to Home screen / PWA',
                    icon: Smartphone,
                    action: openPwaCreatorForCurrent,
                  },
                  {
                    label: `Installed PWAs (${installedPwas.length})`,
                    icon: AppWindow,
                    action: () => setActiveSheet('INSTALLED_PWAS'),
                  },
                  {
                    label: 'Battery & 120Hz Shield',
                    icon: ShieldCheck,
                    action: () => setActiveSheet('SHIELD'),
                  },
                  { label: 'Settings', icon: Settings, action: () => setActiveSheet('SETTINGS') },
                ].map((item) => {
                  const Icon = item.icon;
                  return (
                    <button
                      key={item.label}
                      type="button"
                      onClick={item.action}
                      className={`w-full flex items-center gap-3 px-3.5 py-2.5 rounded-xl text-sm text-left transition-colors ${
                        isDark ? 'hover:bg-white/10' : 'hover:bg-slate-200/70'
                      }`}
                    >
                      <Icon className="w-4 h-4 shrink-0" />
                      <span>{item.label}</span>
                    </button>
                  );
                })}
              </div>
            )}

            {/* BOOKMARKS SHEET */}
            {activeSheet === 'BOOKMARKS' && (
              <div className="flex flex-col flex-1 overflow-hidden">
                <div className={`flex items-center justify-between px-4 py-3 border-b ${borderHairline}`}>
                  <h3 className="text-base font-semibold">Bookmarks</h3>
                  <button
                    type="button"
                    onClick={() => setActiveSheet(null)}
                    className="p-1.5 rounded-full hover:bg-black/10"
                  >
                    <X className="w-4 h-4" />
                  </button>
                </div>
                <div className="p-3 space-y-1.5 overflow-y-auto">
                  {bookmarks.map((bm) => (
                    <div
                      key={bm.id}
                      className={`flex items-center gap-3 p-2.5 rounded-xl ${bgCanvas} border ${borderHairline}`}
                    >
                      <div
                        className="w-8 h-8 rounded-lg flex items-center justify-center text-white text-xs font-bold shrink-0"
                        style={{ backgroundColor: bm.accent }}
                      >
                        {bm.monogram}
                      </div>
                      <button
                        type="button"
                        onClick={() => {
                          onNavigateActiveTab(bm.url);
                          setActiveSheet(null);
                        }}
                        className="min-w-0 flex-1 text-left"
                      >
                        <p className="text-sm font-medium truncate">{bm.title}</p>
                        <p className={`text-xs truncate ${mutedText}`}>{bm.url}</p>
                      </button>
                      <button
                        type="button"
                        onClick={() => onDeleteBookmark(bm.id)}
                        className={`p-1.5 rounded-lg ${mutedText} hover:text-[#F28B82]`}
                      >
                        <Trash2 className="w-4 h-4" />
                      </button>
                    </div>
                  ))}
                </div>
              </div>
            )}

            {/* HISTORY SHEET */}
            {activeSheet === 'HISTORY' && (
              <div className="flex flex-col flex-1 overflow-hidden">
                <div className={`flex items-center justify-between px-4 py-3 border-b ${borderHairline}`}>
                  <h3 className="text-base font-semibold">History</h3>
                  <div className="flex items-center gap-2">
                    <button
                      type="button"
                      onClick={() => {
                        onClearHistory();
                        showToast('Browsing history cleared');
                      }}
                      className="text-xs font-medium text-[#F28B82] hover:underline"
                    >
                      Clear data
                    </button>
                    <button
                      type="button"
                      onClick={() => setActiveSheet(null)}
                      className="p-1.5 rounded-full hover:bg-black/10"
                    >
                      <X className="w-4 h-4" />
                    </button>
                  </div>
                </div>
                <div className="p-3 space-y-1.5 overflow-y-auto">
                  {history.length === 0 ? (
                    <p className={`text-sm text-center py-8 ${mutedText}`}>No browsing history</p>
                  ) : (
                    history.map((item) => (
                      <button
                        key={item.id}
                        type="button"
                        onClick={() => {
                          onNavigateActiveTab(item.url);
                          setActiveSheet(null);
                        }}
                        className={`w-full flex items-center justify-between gap-3 p-2.5 rounded-xl text-left ${bgCanvas} border ${borderHairline}`}
                      >
                        <div className="min-w-0">
                          <p className="text-sm font-medium truncate">{item.title}</p>
                          <p className={`text-xs truncate ${mutedText}`}>{item.url}</p>
                        </div>
                        <span className={`text-[11px] shrink-0 tabular-nums ${mutedText}`}>
                          {item.visitedAt}
                        </span>
                      </button>
                    ))
                  )}
                </div>
              </div>
            )}

            {/* DOWNLOADS SHEET */}
            {activeSheet === 'DOWNLOADS' && (
              <div className="flex flex-col flex-1 overflow-hidden">
                <div className={`flex items-center justify-between px-4 py-3 border-b ${borderHairline}`}>
                  <h3 className="text-base font-semibold">Downloads</h3>
                  <button
                    type="button"
                    onClick={() => setActiveSheet(null)}
                    className="p-1.5 rounded-full hover:bg-black/10"
                  >
                    <X className="w-4 h-4" />
                  </button>
                </div>
                <div className="px-4 pt-3 flex items-center gap-1.5">
                  {(['ALL', 'ACTIVE', 'COMPLETED'] as const).map((tab) => (
                    <button
                      key={tab}
                      type="button"
                      onClick={() => setDownloadFilter(tab)}
                      className={`px-3 py-1.5 rounded-lg text-xs font-medium ${
                        downloadFilter === tab
                          ? 'bg-[#1A73E8] text-white'
                          : `${bgContainer} ${mutedText}`
                      }`}
                    >
                      {tab === 'ALL' ? 'All' : tab === 'ACTIVE' ? 'Active' : 'Completed'}
                    </button>
                  ))}
                </div>
                <div className="p-4 space-y-2.5 overflow-y-auto">
                  {filteredDownloads.map((dl) => (
                    <div
                      key={dl.id}
                      className={`p-3 rounded-xl ${bgCanvas} border ${borderHairline} flex items-center gap-3`}
                    >
                      <div className={`w-9 h-9 rounded-lg ${bgContainer} flex items-center justify-center shrink-0`}>
                        <FileArchive className={`w-4 h-4 ${accentText}`} />
                      </div>
                      <div className="min-w-0 flex-1">
                        <p className="text-sm font-medium truncate">{dl.fileName}</p>
                        <p className={`text-xs ${mutedText} tabular-nums`}>
                          {dl.sizeLabel} · {dl.destination}
                        </p>
                      </div>
                    </div>
                  ))}
                </div>
              </div>
            )}

            {/* PWA CREATOR */}
            {activeSheet === 'PWA_CREATOR' && (
              <div className="flex flex-col flex-1 overflow-hidden">
                <div className={`flex items-center justify-between px-4 py-3 border-b ${borderHairline}`}>
                  <h3 className="text-base font-semibold">Create PWA or Shortcut</h3>
                  <button
                    type="button"
                    onClick={() => setActiveSheet(null)}
                    className="p-1.5 rounded-full hover:bg-black/10"
                  >
                    <X className="w-4 h-4" />
                  </button>
                </div>
                <div className="p-4 space-y-4 overflow-y-auto">
                  <div className="grid grid-cols-2 gap-2.5">
                    <button
                      type="button"
                      onClick={() => setPwaStandalone(true)}
                      className={`p-3 rounded-xl border text-left ${
                        pwaStandalone ? 'border-[#1A73E8] bg-[#1A73E8]/10' : borderHairline
                      }`}
                    >
                      <p className="text-xs font-semibold">Standalone PWA</p>
                      <p className={`text-[11px] mt-0.5 ${mutedText}`}>Own task &amp; profile</p>
                    </button>
                    <button
                      type="button"
                      onClick={() => setPwaStandalone(false)}
                      className={`p-3 rounded-xl border text-left ${
                        !pwaStandalone ? 'border-[#1A73E8] bg-[#1A73E8]/10' : borderHairline
                      }`}
                    >
                      <p className="text-xs font-semibold">Website Shortcut</p>
                      <p className={`text-[11px] mt-0.5 ${mutedText}`}>Opens browser tab</p>
                    </button>
                  </div>
                  <input
                    type="text"
                    value={pwaName}
                    onChange={(e) => setPwaName(e.target.value)}
                    placeholder="App Name"
                    className={`w-full px-3 py-2 rounded-xl text-sm border ${borderHairline} ${bgCanvas} outline-none`}
                  />
                  <input
                    type="text"
                    value={pwaUrl}
                    onChange={(e) => setPwaUrl(e.target.value)}
                    placeholder="Target URL"
                    className={`w-full px-3 py-2 rounded-xl text-sm border ${borderHairline} ${bgCanvas} outline-none`}
                  />
                  <div className="flex items-center justify-between">
                    <span className="text-xs font-medium">Badge Color</span>
                    <div className="flex items-center gap-2">
                      {BADGE_COLORS.map((hex) => (
                        <button
                          key={hex}
                          type="button"
                          onClick={() => setPwaBadgeColor(hex)}
                          className={`w-6 h-6 rounded-full flex items-center justify-center ${
                            pwaBadgeColor === hex ? 'ring-2 ring-offset-2 ring-[#1A73E8]' : ''
                          }`}
                          style={{ backgroundColor: hex }}
                        >
                          {pwaBadgeColor === hex && <Check className="w-3.5 h-3.5 text-white" />}
                        </button>
                      ))}
                    </div>
                  </div>
                  <button
                    type="button"
                    onClick={() => {
                      if (!pwaName.trim() || !pwaUrl.trim()) return;
                      onCreatePwa({
                        name: pwaName.trim(),
                        url: pwaUrl.trim(),
                        isStandalonePwa: pwaStandalone,
                        isolatedProfile: pwaIsolated,
                        badgeColorHex: pwaBadgeColor,
                        badgeTag: pwaBadgeTag || '1',
                      });
                      setActiveSheet('INSTALLED_PWAS');
                    }}
                    className="w-full py-2.5 rounded-xl bg-[#1A73E8] text-white text-sm font-medium"
                  >
                    Create &amp; Save App
                  </button>
                </div>
              </div>
            )}

            {/* INSTALLED PWAS */}
            {activeSheet === 'INSTALLED_PWAS' && (
              <div className="flex flex-col flex-1 overflow-hidden">
                <div className={`flex items-center justify-between px-4 py-3 border-b ${borderHairline}`}>
                  <h3 className="text-base font-semibold">Installed PWAs &amp; Shortcuts</h3>
                  <button
                    type="button"
                    onClick={() => setActiveSheet(null)}
                    className="p-1.5 rounded-full hover:bg-black/10"
                  >
                    <X className="w-4 h-4" />
                  </button>
                </div>
                <div className="p-4 space-y-2.5 overflow-y-auto">
                  {installedPwas.map((pwa) => (
                    <div
                      key={pwa.pwaId}
                      className={`p-3 rounded-xl ${bgCanvas} border ${borderHairline} flex items-center gap-3`}
                    >
                      <div
                        className="w-9 h-9 rounded-xl flex items-center justify-center text-white text-xs font-bold shrink-0"
                        style={{ backgroundColor: pwa.badgeColorHex }}
                      >
                        {pwa.badgeTag}
                      </div>
                      <button
                        type="button"
                        onClick={() => {
                          onOpenNewTab(pwa.url, false);
                          setActiveSheet(null);
                        }}
                        className="min-w-0 flex-1 text-left"
                      >
                        <p className="text-sm font-medium truncate">{pwa.name}</p>
                        <p className={`text-xs truncate ${mutedText}`}>{pwa.profileName}</p>
                      </button>
                      <button
                        type="button"
                        onClick={() => onRemovePwa(pwa.pwaId)}
                        className={`p-1.5 rounded-lg ${mutedText} hover:text-[#F28B82]`}
                      >
                        <Trash2 className="w-4 h-4" />
                      </button>
                    </div>
                  ))}
                </div>
              </div>
            )}

            {/* SHIELD */}
            {activeSheet === 'SHIELD' && (
              <div className="p-4 space-y-4 overflow-y-auto">
                <div className="flex items-center justify-between">
                  <h3 className="text-base font-semibold">Performance &amp; Battery Shield</h3>
                  <button
                    type="button"
                    onClick={() => setActiveSheet(null)}
                    className="p-1.5 rounded-full hover:bg-black/10"
                  >
                    <X className="w-4 h-4" />
                  </button>
                </div>
                <div className={`p-3.5 rounded-xl ${bgCanvas} border ${borderHairline} text-xs`}>
                  <p className="font-semibold text-sm mb-1">120Hz Adaptive Frame Pacing</p>
                  <p className={mutedText}>
                    Keeps active Claude &amp; AI Studio bot tabs unthrottled while keeping idle
                    battery usage low.
                  </p>
                </div>
                <button
                  type="button"
                  onClick={() => setActiveSheet(null)}
                  className="w-full py-2.5 rounded-xl bg-[#1A73E8] text-white text-sm font-medium"
                >
                  Done
                </button>
              </div>
            )}

            {/* SETTINGS */}
            {activeSheet === 'SETTINGS' && (
              <div className="flex flex-col flex-1 overflow-hidden">
                <div className={`flex items-center justify-between px-4 py-3 border-b ${borderHairline}`}>
                  <h3 className="text-base font-semibold">Settings</h3>
                  <button
                    type="button"
                    onClick={() => setActiveSheet(null)}
                    className="p-1.5 rounded-full hover:bg-black/10"
                  >
                    <X className="w-4 h-4" />
                  </button>
                </div>
                <div className="p-4 space-y-4 overflow-y-auto text-sm">
                  <div className="flex items-center justify-between">
                    <span>Theme</span>
                    <div className={`flex p-1 rounded-lg ${bgContainer} gap-1`}>
                      {(['DARK', 'LIGHT'] as const).map((mode) => (
                        <button
                          key={mode}
                          type="button"
                          onClick={() => onUpdateSettings({ themeMode: mode })}
                          className={`px-3 py-1 rounded-md text-xs font-medium ${
                            settings.themeMode === mode ? 'bg-[#1A73E8] text-white' : mutedText
                          }`}
                        >
                          {mode === 'DARK' ? 'Dark' : 'Light'}
                        </button>
                      ))}
                    </div>
                  </div>
                  <label className="flex items-center justify-between gap-3 cursor-pointer">
                    <div>
                      <p className="font-medium text-sm">Show Top Tab Strip</p>
                      <p className={`text-xs ${mutedText}`}>Switch quickly between Claude &amp; AI Studio</p>
                    </div>
                    <input
                      type="checkbox"
                      checked={settings.showTabStrip}
                      onChange={(e) => onUpdateSettings({ showTabStrip: e.target.checked })}
                      className="accent-[#1A73E8] w-4 h-4"
                    />
                  </label>
                  <label className="flex items-center justify-between gap-3 cursor-pointer">
                    <div>
                      <p className="font-medium text-sm">Ad &amp; Tracker Shield</p>
                      <p className={`text-xs ${mutedText}`}>Host filtering inside WebViewClient</p>
                    </div>
                    <input
                      type="checkbox"
                      checked={settings.adBlockEnabled}
                      onChange={(e) => onUpdateSettings({ adBlockEnabled: e.target.checked })}
                      className="accent-[#1A73E8] w-4 h-4"
                    />
                  </label>
                </div>
              </div>
            )}
          </div>
        </div>
      )}
    </div>
  );
}
