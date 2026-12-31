import { useState } from 'react';
import { Bot, FolderCode, Layers, Workflow } from 'lucide-react';
import {
  BOT_PIPELINE_STAGES,
  PROJECT_FILES,
  PROJECT_LAYERS,
  ProjectFileItem,
} from '../data/flowraProjectData';
import { PreviewBrowserSettings } from '../types/browser';

interface ProjectInspectorProps {
  tabCount: number;
  pwaCount: number;
  bookmarkCount: number;
  settings: PreviewBrowserSettings;
  activeBotStep: number;
  isBotRunning: boolean;
}

export function ProjectInspector({
  tabCount,
  pwaCount,
  bookmarkCount,
  settings,
  activeBotStep,
  isBotRunning,
}: ProjectInspectorProps) {
  const [section, setSection] = useState<'bot-flow' | 'files'>('bot-flow');
  const [layerFilter, setLayerFilter] = useState<'all' | ProjectFileItem['layer']>('all');

  const visibleFiles = PROJECT_FILES.filter(
    (f) => layerFilter === 'all' || f.layer === layerFilter
  );

  return (
    <div className="flex flex-col h-full rounded-2xl border border-slate-200 dark:border-white/10 bg-white dark:bg-[#232428] overflow-hidden">
      {/* Header Summary */}
      <div className="p-5 border-b border-slate-200 dark:border-white/10">
        <div className="mb-3">
          <h2 className="text-lg font-semibold text-slate-900 dark:text-white tracking-tight">
            Flowra Android &amp; Claude TTS Bot
          </h2>
          <p className="text-xs text-slate-600 dark:text-[#9AA0A6] mt-1 leading-relaxed">
            Built directly into Flowra&apos;s Kotlin/Compose WebView engine: watches Claude for
            your Video 1 script, copies it, switches to AI Studio, selects Gemini 3.8 Flash TTS,
            creates a new dialog, pastes the script, and clicks Run.
          </p>
        </div>

        {/* Clean Unboxed Metadata Strip */}
        <div className="flex flex-wrap items-center gap-x-3 gap-y-1 text-xs text-slate-600 dark:text-[#9AA0A6] tabular-nums">
          <span>SDK 36 / Min 24</span>
          <span aria-hidden="true">·</span>
          <span>{tabCount} Active Tabs</span>
          <span aria-hidden="true">·</span>
          <span>{pwaCount} PWAs</span>
          <span aria-hidden="true">·</span>
          <span>{bookmarkCount} Bookmarks</span>
          <span aria-hidden="true">·</span>
          <span>{settings.frameRateMode === 'ADAPTIVE_MAX' ? '120Hz' : '60 FPS'}</span>
        </div>

        {/* Interactive Section Switcher */}
        <div className="mt-4 flex items-center gap-1 p-1 rounded-xl bg-slate-100 dark:bg-[#1B1C1F] w-fit">
          <button
            type="button"
            onClick={() => setSection('bot-flow')}
            className={`flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium whitespace-nowrap transition-colors ${
              section === 'bot-flow'
                ? 'bg-white dark:bg-[#33353A] text-slate-900 dark:text-white shadow-xs'
                : 'text-slate-600 dark:text-[#9AA0A6] hover:text-slate-900 dark:hover:text-white'
            }`}
          >
            <Workflow className="w-3.5 h-3.5" />
            Bot Pipeline (8 Steps)
          </button>
          <button
            type="button"
            onClick={() => setSection('files')}
            className={`flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium whitespace-nowrap transition-colors ${
              section === 'files'
                ? 'bg-white dark:bg-[#33353A] text-slate-900 dark:text-white shadow-xs'
                : 'text-slate-600 dark:text-[#9AA0A6] hover:text-slate-900 dark:hover:text-white'
            }`}
          >
            <FolderCode className="w-3.5 h-3.5" />
            Android Modules ({PROJECT_FILES.length})
          </button>
        </div>
      </div>

      {/* Body */}
      <div className="flex-1 overflow-y-auto p-5">
        {section === 'bot-flow' ? (
          <div className="space-y-4">
            <div className="p-4 rounded-xl bg-slate-50 dark:bg-[#1F2023] border border-slate-200 dark:border-white/10">
              <div className="flex items-center gap-2 text-sm font-semibold text-slate-900 dark:text-white mb-1">
                <Bot className="w-4 h-4 text-[#1A73E8] dark:text-[#8AB4F8]" />
                Video 1 Automation Active · Video 2 Slot Ready
              </div>
              <p className="text-xs text-slate-600 dark:text-[#9AA0A6] leading-relaxed">
                Tap the robot icon in the Flowra browser toolbar on the left to test the live
                8-step Claude &rarr; Gemini 3.8 Flash TTS simulation right here, or build the APK
                in Android Studio.
              </p>
            </div>

            <div className="divide-y divide-slate-200 dark:divide-white/10">
              {BOT_PIPELINE_STAGES.map((stage) => {
                const isActive = isBotRunning && activeBotStep === stage.step;
                const isDone = activeBotStep > stage.step && stage.step <= 8;
                return (
                  <div key={stage.step} className="py-3 first:pt-1 last:pb-1">
                    <div className="flex items-baseline justify-between gap-2 mb-0.5">
                      <span
                        className={`text-xs font-semibold ${
                          isActive
                            ? 'text-[#1A73E8] dark:text-[#8AB4F8]'
                            : isDone
                            ? 'text-[#188038] dark:text-[#34A853]'
                            : 'text-slate-900 dark:text-slate-100'
                        }`}
                      >
                        {String(stage.step).padStart(2, '0')}. {stage.title}
                      </span>
                      <span className="text-[11px] text-slate-500 dark:text-[#9AA0A6] whitespace-nowrap shrink-0">
                        {stage.target}
                      </span>
                    </div>
                    <p className="text-xs text-slate-600 dark:text-[#9AA0A6] leading-relaxed">
                      {stage.detail}
                    </p>
                  </div>
                );
              })}
            </div>
          </div>
        ) : (
          <div className="space-y-4">
            <div className="flex flex-wrap items-center gap-1.5">
              {PROJECT_LAYERS.map((layer) => (
                <button
                  key={layer.id}
                  type="button"
                  onClick={() => setLayerFilter(layer.id)}
                  className={`px-3 py-1.5 rounded-lg text-xs font-medium whitespace-nowrap transition-colors ${
                    layerFilter === layer.id
                      ? 'bg-[#1A73E8] text-white'
                      : 'bg-slate-100 dark:bg-[#1B1C1F] text-slate-600 dark:text-[#9AA0A6] hover:text-slate-900 dark:hover:text-white'
                  }`}
                >
                  {layer.label}
                </button>
              ))}
            </div>

            <div className="divide-y divide-slate-200 dark:divide-white/10">
              {visibleFiles.map((file) => (
                <div key={file.path} className="py-3 first:pt-0 last:pb-0">
                  <div className="flex items-center gap-2 mb-0.5">
                    <Layers className="w-3.5 h-3.5 text-slate-400 shrink-0" />
                    <code className="text-xs font-mono font-medium text-slate-900 dark:text-slate-100 break-all">
                      {file.path}
                    </code>
                  </div>
                  <p className="text-xs text-slate-600 dark:text-[#9AA0A6] pl-5 leading-relaxed">
                    {file.summary}
                  </p>
                </div>
              ))}
            </div>
          </div>
        )}
      </div>
    </div>
  );
}
