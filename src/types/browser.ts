export type FrameRateMode = 'ADAPTIVE_MAX' | 'SMOOTH_60';
export type BrowserThemeMode = 'DARK' | 'LIGHT';
export type SearchEngineId = 'GOOGLE' | 'DUCKDUCKGO' | 'BRAVE';

export interface PreviewTab {
  id: string;
  title: string;
  url: string;
  isIncognito: boolean;
  isDesktopMode: boolean;
}

export interface PreviewBookmark {
  id: string;
  title: string;
  url: string;
  isSpeedDial: boolean;
  accent: string;
  monogram: string;
}

export interface PreviewHistoryItem {
  id: string;
  title: string;
  url: string;
  visitedAt: string;
}

export interface PreviewDownloadItem {
  id: string;
  fileName: string;
  mimeType: string;
  sizeLabel: string;
  destination: string;
  status: 'COMPLETED' | 'ACTIVE';
  progress: number;
}

export interface PreviewPwaItem {
  pwaId: string;
  name: string;
  url: string;
  isStandalonePwa: boolean;
  isolatedProfile: boolean;
  profileName: string;
  badgeColorHex: string;
  badgeTag: string;
}

export interface PreviewBrowserSettings {
  themeMode: BrowserThemeMode;
  frameRateMode: FrameRateMode;
  searchEngine: SearchEngineId;
  showTabStrip: boolean;
  adBlockEnabled: boolean;
  askBeforeDownload: boolean;
  javaScriptEnabled: boolean;
  darkWebPages: boolean;
  keepPwasAliveInRam: boolean;
  textZoomPercent: number;
}

export type ActiveSheet =
  | null
  | 'BOT'
  | 'TABS'
  | 'MENU'
  | 'BOOKMARKS'
  | 'HISTORY'
  | 'DOWNLOADS'
  | 'PWA_CREATOR'
  | 'INSTALLED_PWAS'
  | 'SHIELD'
  | 'SETTINGS';

export const NEW_TAB_URL = 'about:newtab';
