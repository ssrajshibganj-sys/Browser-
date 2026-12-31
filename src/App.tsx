import { useEffect, useState } from 'react';
import { Moon, Sun } from 'lucide-react';
import { FlowraLogo } from './components/FlowraLogo';
import { FlowraBrowserSimulator } from './components/FlowraBrowserSimulator';
import { ProjectInspector } from './components/ProjectInspector';
import {
  NEW_TAB_URL,
  PreviewBookmark,
  PreviewBrowserSettings,
  PreviewDownloadItem,
  PreviewHistoryItem,
  PreviewPwaItem,
  PreviewTab,
} from './types/browser';

const INITIAL_BOOKMARKS: PreviewBookmark[] = [
  {
    id: 'bm-claude',
    title: 'Claude',
    url: 'https://claude.ai/new',
    isSpeedDial: true,
    accent: '#C15F3C',
    monogram: 'Cl',
  },
  {
    id: 'bm-1',
    title: 'AI Studio',
    url: 'https://aistudio.google.com/prompts/new_chat',
    isSpeedDial: true,
    accent: '#1A73E8',
    monogram: 'AI',
  },
  {
    id: 'bm-2',
    title: 'Gemini',
    url: 'https://gemini.google.com',
    isSpeedDial: true,
    accent: '#4F46E5',
    monogram: 'G',
  },
  {
    id: 'bm-3',
    title: 'GitHub',
    url: 'https://github.com',
    isSpeedDial: true,
    accent: '#24292F',
    monogram: 'GH',
  },
  {
    id: 'bm-4',
    title: 'YouTube',
    url: 'https://www.youtube.com',
    isSpeedDial: true,
    accent: '#D93025',
    monogram: 'YT',
  },
  {
    id: 'bm-5',
    title: 'Android',
    url: 'https://developer.android.com',
    isSpeedDial: true,
    accent: '#188038',
    monogram: 'AD',
  },
  {
    id: 'bm-7',
    title: 'Google',
    url: 'https://www.google.com',
    isSpeedDial: true,
    accent: '#0B57D0',
    monogram: 'Go',
  },
];

const INITIAL_DOWNLOADS: PreviewDownloadItem[] = [
  {
    id: 'dl-1',
    fileName: 'Flowra-Release.apk',
    mimeType: 'application/vnd.android.package-archive',
    sizeLabel: '14.8 MB',
    destination: '/Downloads/Flowra',
    status: 'COMPLETED',
    progress: 100,
  },
  {
    id: 'dl-2',
    fileName: 'video1_gemini_3_8_tts.wav',
    mimeType: 'audio/wav',
    sizeLabel: '1.9 MB',
    destination: '/Downloads/Flowra',
    status: 'COMPLETED',
    progress: 100,
  },
];

const INITIAL_PWAS: PreviewPwaItem[] = [
  {
    pwaId: 'pwa-aistudio-1',
    name: 'Google AI Studio',
    url: 'https://aistudio.google.com/prompts/new_chat',
    isStandalonePwa: true,
    isolatedProfile: true,
    profileName: 'pwa_profile_aistudio_1',
    badgeColorHex: '#1A73E8',
    badgeTag: '1',
  },
];

function normalizeInputToUrl(raw: string, searchEngine: PreviewBrowserSettings['searchEngine']): string {
  const trimmed = raw.trim();
  if (!trimmed || trimmed === NEW_TAB_URL) return NEW_TAB_URL;
  if (/^https?:\/\//i.test(trimmed)) return trimmed;
  if (!trimmed.includes(' ') && trimmed.includes('.')) {
    return `https://${trimmed}`;
  }
  const encoded = encodeURIComponent(trimmed);
  if (searchEngine === 'DUCKDUCKGO') return `https://duckduckgo.com/?q=${encoded}`;
  if (searchEngine === 'BRAVE') return `https://search.brave.com/search?q=${encoded}`;
  return `https://www.google.com/search?q=${encoded}`;
}

function deriveTitle(url: string): string {
  if (url === NEW_TAB_URL) return 'New Tab';
  try {
    const parsed = new URL(url);
    const host = parsed.hostname.replace(/^www\./, '');
    if (host.includes('claude.ai')) return 'Claude';
    if (host.includes('aistudio')) return 'Google AI Studio';
    if (host.includes('github')) return 'GitHub';
    if (host.includes('youtube')) return 'YouTube';
    if (host.includes('developer.android')) return 'Android Developers';
    if (host.includes('gemini')) return 'Gemini';
    if (host.includes('google') && parsed.searchParams.get('q')) {
      return `${parsed.searchParams.get('q')} - Search`;
    }
    return host;
  } catch {
    return url;
  }
}

export default function App() {
  const [settings, setSettings] = useState<PreviewBrowserSettings>({
    themeMode: 'DARK',
    frameRateMode: 'ADAPTIVE_MAX',
    searchEngine: 'GOOGLE',
    showTabStrip: true,
    adBlockEnabled: true,
    askBeforeDownload: true,
    javaScriptEnabled: true,
    darkWebPages: false,
    keepPwasAliveInRam: true,
    textZoomPercent: 100,
  });

  const [tabs, setTabs] = useState<PreviewTab[]>([
    {
      id: 'tab-claude',
      title: 'Claude',
      url: 'https://claude.ai/new',
      isIncognito: false,
      isDesktopMode: false,
    },
    {
      id: 'tab-aistudio',
      title: 'Google AI Studio',
      url: 'https://aistudio.google.com/prompts/new_chat',
      isIncognito: false,
      isDesktopMode: false,
    },
  ]);
  const [activeTabId, setActiveTabId] = useState<string>('tab-claude');
  const [closedTabs, setClosedTabs] = useState<PreviewTab[]>([]);
  const [bookmarks, setBookmarks] = useState<PreviewBookmark[]>(INITIAL_BOOKMARKS);
  const [history, setHistory] = useState<PreviewHistoryItem[]>([
    {
      id: 'h-1',
      title: 'Claude',
      url: 'https://claude.ai/new',
      visitedAt: 'Just now',
    },
    {
      id: 'h-2',
      title: 'Google AI Studio',
      url: 'https://aistudio.google.com/prompts/new_chat',
      visitedAt: '1m ago',
    },
  ]);
  const [downloads] = useState<PreviewDownloadItem[]>(INITIAL_DOWNLOADS);
  const [installedPwas, setInstalledPwas] = useState<PreviewPwaItem[]>(INITIAL_PWAS);
  const [mobilePane, setMobilePane] = useState<'preview' | 'project'>('preview');
  const [botRunning, setBotRunning] = useState(false);
  const [activeBotStep, setActiveBotStep] = useState(0);

  useEffect(() => {
    const root = document.documentElement;
    if (settings.themeMode === 'DARK') {
      root.classList.add('dark');
    } else {
      root.classList.remove('dark');
    }
  }, [settings.themeMode]);

  const handleOpenNewTab = (url = NEW_TAB_URL, isIncognito = false): string => {
    const normalized = normalizeInputToUrl(url, settings.searchEngine);
    const id = `tab-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`;
    const title = deriveTitle(normalized);
    const newTab: PreviewTab = {
      id,
      title,
      url: normalized,
      isIncognito,
      isDesktopMode: false,
    };
    setTabs((prev) => [...prev, newTab]);
    setActiveTabId(id);
    if (!isIncognito && normalized !== NEW_TAB_URL) {
      setHistory((prev) => [
        { id: `h-${Date.now()}`, title, url: normalized, visitedAt: 'Just now' },
        ...prev.filter((item) => item.url !== normalized).slice(0, 29),
      ]);
    }
    return id;
  };

  const handleCloseTab = (id: string) => {
    setTabs((prev) => {
      const target = prev.find((t) => t.id === id);
      if (target && !target.isIncognito && target.url !== NEW_TAB_URL) {
        setClosedTabs((closed) => [target, ...closed].slice(0, 10));
      }
      const remaining = prev.filter((t) => t.id !== id);
      if (remaining.length === 0) {
        const fresh: PreviewTab = {
          id: `tab-${Date.now()}`,
          title: 'New Tab',
          url: NEW_TAB_URL,
          isIncognito: false,
          isDesktopMode: false,
        };
        setActiveTabId(fresh.id);
        return [fresh];
      }
      if (activeTabId === id) {
        setActiveTabId(remaining[remaining.length - 1].id);
      }
      return remaining;
    });
  };

  const handleReopenClosedTab = () => {
    if (closedTabs.length === 0) return;
    const [last, ...rest] = closedTabs;
    setClosedTabs(rest);
    handleOpenNewTab(last.url, false);
  };

  const handleNavigateActiveTab = (rawInput: string) => {
    const normalized = normalizeInputToUrl(rawInput, settings.searchEngine);
    const title = deriveTitle(normalized);
    setTabs((prev) =>
      prev.map((tab) => (tab.id === activeTabId ? { ...tab, url: normalized, title } : tab))
    );
    const active = tabs.find((t) => t.id === activeTabId);
    if (active && !active.isIncognito && normalized !== NEW_TAB_URL) {
      setHistory((prev) => [
        { id: `h-${Date.now()}`, title, url: normalized, visitedAt: 'Just now' },
        ...prev.filter((item) => item.url !== normalized).slice(0, 29),
      ]);
    }
  };

  const handleToggleDesktopMode = () => {
    setTabs((prev) =>
      prev.map((tab) =>
        tab.id === activeTabId ? { ...tab, isDesktopMode: !tab.isDesktopMode } : tab
      )
    );
  };

  const handleToggleBookmark = (title: string, url: string) => {
    setBookmarks((prev) => {
      if (prev.some((b) => b.url === url)) {
        return prev.filter((b) => b.url !== url);
      }
      return [
        {
          id: `bm-${Date.now()}`,
          title,
          url,
          isSpeedDial: false,
          accent: '#1A73E8',
          monogram: title.slice(0, 2).toUpperCase(),
        },
        ...prev,
      ];
    });
  };

  const handleCreatePwa = (item: Omit<PreviewPwaItem, 'pwaId' | 'profileName'>) => {
    const pwaId = `pwa-${Date.now().toString(36)}`;
    setInstalledPwas((prev) => [
      {
        ...item,
        pwaId,
        profileName: item.isolatedProfile ? `pwa_profile_${pwaId}` : 'Default',
      },
      ...prev,
    ]);
  };

  return (
    <div className="min-h-screen flex flex-col bg-[#F4F6F9] dark:bg-[#16171A] text-slate-900 dark:text-[#E8EAED] transition-colors">
      {/* Top Bar Contract: 3 clean zones */}
      <header className="sticky top-0 z-20 bg-white/90 dark:bg-[#1B1C1F]/90 backdrop-blur-md border-b border-slate-200 dark:border-white/10">
        <div className="max-w-7xl mx-auto px-4 sm:px-6 h-14 flex items-center justify-between gap-4">
          <div className="flex items-center gap-2.5 whitespace-nowrap shrink-0">
            <FlowraLogo size={26} />
            <span className="text-base font-bold tracking-tight">Flowra</span>
          </div>

          <nav className="flex lg:hidden items-center gap-1 p-1 rounded-lg bg-slate-100 dark:bg-[#28292D]">
            <button
              type="button"
              onClick={() => setMobilePane('preview')}
              className={`px-3 py-1 rounded-md text-xs font-medium whitespace-nowrap transition-colors ${
                mobilePane === 'preview'
                  ? 'bg-white dark:bg-[#3C4043] text-slate-900 dark:text-white shadow-xs'
                  : 'text-slate-600 dark:text-[#9AA0A6]'
              }`}
            >
              Browser UI
            </button>
            <button
              type="button"
              onClick={() => setMobilePane('project')}
              className={`px-3 py-1 rounded-md text-xs font-medium whitespace-nowrap transition-colors ${
                mobilePane === 'project'
                  ? 'bg-white dark:bg-[#3C4043] text-slate-900 dark:text-white shadow-xs'
                  : 'text-slate-600 dark:text-[#9AA0A6]'
              }`}
            >
              Bot Pipeline
            </button>
          </nav>

          <div className="hidden lg:flex items-center gap-6 text-xs font-medium text-slate-600 dark:text-[#9AA0A6]">
            <span className="whitespace-nowrap">Claude Tab</span>
            <span className="whitespace-nowrap">AI Studio TTS</span>
            <span className="whitespace-nowrap">Gemini 3.8 Flash TTS</span>
          </div>

          <button
            type="button"
            onClick={() =>
              setSettings((prev) => ({
                ...prev,
                themeMode: prev.themeMode === 'DARK' ? 'LIGHT' : 'DARK',
              }))
            }
            aria-label="Toggle theme"
            className="flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium border border-slate-200 dark:border-white/15 hover:bg-slate-100 dark:hover:bg-white/10 transition-colors whitespace-nowrap shrink-0"
          >
            {settings.themeMode === 'DARK' ? (
              <>
                <Sun className="w-3.5 h-3.5" />
                <span>Light</span>
              </>
            ) : (
              <>
                <Moon className="w-3.5 h-3.5" />
                <span>Dark</span>
              </>
            )}
          </button>
        </div>
      </header>

      {/* Main Content Grid */}
      <main className="flex-1 max-w-7xl w-full mx-auto px-3 sm:px-6 py-4 sm:py-6">
        <div className="grid grid-cols-1 lg:grid-cols-12 gap-6 items-stretch">
          <section
            className={`lg:col-span-5 xl:col-span-5 flex flex-col ${
              mobilePane === 'preview' ? 'block' : 'hidden lg:flex'
            }`}
          >
            <FlowraBrowserSimulator
              tabs={tabs}
              activeTabId={activeTabId}
              settings={settings}
              bookmarks={bookmarks}
              history={history}
              downloads={downloads}
              installedPwas={installedPwas}
              recentlyClosedCount={closedTabs.length}
              onSelectTab={setActiveTabId}
              onOpenNewTab={handleOpenNewTab}
              onCloseTab={handleCloseTab}
              onReopenClosedTab={handleReopenClosedTab}
              onNavigateActiveTab={handleNavigateActiveTab}
              onToggleDesktopMode={handleToggleDesktopMode}
              onToggleBookmark={handleToggleBookmark}
              onDeleteBookmark={(id) =>
                setBookmarks((prev) => prev.filter((item) => item.id !== id))
              }
              onClearHistory={() => setHistory([])}
              onCreatePwa={handleCreatePwa}
              onRemovePwa={(pwaId) =>
                setInstalledPwas((prev) => prev.filter((item) => item.pwaId !== pwaId))
              }
              onUpdateSettings={(patch) => setSettings((prev) => ({ ...prev, ...patch }))}
              onBotStateChange={(running, step) => {
                setBotRunning(running);
                setActiveBotStep(step);
              }}
            />
          </section>

          <section
            className={`lg:col-span-7 xl:col-span-7 flex flex-col ${
              mobilePane === 'project' ? 'block' : 'hidden lg:flex'
            }`}
          >
            <ProjectInspector
              tabCount={tabs.length}
              pwaCount={installedPwas.length}
              bookmarkCount={bookmarks.length}
              settings={settings}
              activeBotStep={activeBotStep}
              isBotRunning={botRunning}
            />
          </section>
        </div>
      </main>
    </div>
  );
}
