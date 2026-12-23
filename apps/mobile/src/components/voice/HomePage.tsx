import {
  useCallback,
  useEffect,
  useRef,
  useState,
  type ReactNode,
} from 'react';
import { onboarding, type OnboardingStatus } from '../../native/onboarding';
import type { UpdateStatus } from '../../native/update';
import {
  voice,
  type HistoryItem,
  type VoiceSettings,
} from '../../native/voice';
import {
  describeHomeStatus,
  floatingMicLine,
  MODE_HINT,
  pauseLine,
} from '../../lib/homeStatus';
import { summarizeEngine } from '../../lib/engineSummary';
import {
  addKeysLabel,
  missingKeys,
  requiredKeys,
} from '../../lib/providerKeys';
import { plural, textStats } from '../../lib/textStats';
import { summarizeReadiness } from '../../lib/voiceStatus';
import { AndroidOnboarding } from '../AndroidOnboarding';
import { Group, Row, SectionLabel, Segmented, Switch } from './controls';
import { HistoryEntry, useCopyFeedback, useNow } from './HistoryEntry';
import { ChevronRight, Lock, Mic, Settings2 } from './icons';
import { UpdateCard } from './UpdateCard';

const MODES = [
  { value: 'raw', label: 'Raw' },
  { value: 'ai', label: 'AI' },
  { value: 'live', label: 'Live' },
] as const;

const GESTURES: { icon: ReactNode; title: string; line: string }[] = [
  {
    icon: <Mic size={18} />,
    title: 'Hold, speak, release',
    line: 'Wait for the cue, then speak. Release to insert.',
  },
  {
    icon: <Lock size={18} />,
    title: 'Slide up to lock',
    line: 'Hands-free. Tap the mic to finish, × to cancel.',
  },
  {
    icon: <Settings2 size={18} />,
    title: 'Double-tap for options',
    line: 'Modes and settings. Drag the idle bubble to move.',
  },
];

function scrollToSetup() {
  document.getElementById('voice-setup')?.scrollIntoView({
    behavior: window.matchMedia('(prefers-reduced-motion: reduce)').matches
      ? 'auto'
      : 'smooth',
    block: 'start',
  });
}

export function HomePage({
  settings,
  status,
  onSetMode,
  onToggleOverlay,
  onTogglePause,
  onRefreshStatus,
  onOpenHistory,
  onOpenSettings,
  onOpenKeys,
  onCopied,
  onCopyFailed,
  appUpdate,
  onDownloadUpdate,
  onDismissUpdate,
}: {
  settings: VoiceSettings | null;
  status: OnboardingStatus | null;
  onSetMode: (mode: VoiceSettings['mode']) => void;
  onToggleOverlay: () => void;
  onTogglePause: () => void;
  onRefreshStatus: () => Promise<void> | void;
  onOpenHistory: () => void;
  onOpenSettings: () => void;
  onOpenKeys: () => void;
  onCopied: () => void;
  onCopyFailed: () => void;
  appUpdate: UpdateStatus | null;
  onDownloadUpdate: () => void;
  onDismissUpdate: () => void;
}) {
  const overlaySupported = status?.overlaySupported ?? false;
  const keysToAdd = settings ? missingKeys(settings) : [];
  const home = describeHomeStatus(
    summarizeReadiness(settings, status),
    keysToAdd,
  );
  const [recent, setRecent] = useState<HistoryItem[] | null>(null);
  const [recentFailed, setRecentFailed] = useState(false);
  const [checking, setChecking] = useState(false);
  // The scratchpad lives only in this component's memory: never stored, logged or sent.
  const [scratch, setScratch] = useState('');
  const loadId = useRef(0);
  const now = useNow();
  const { copiedId, copy } = useCopyFeedback(onCopied, onCopyFailed);

  // History stays on the device. Read it when Home opens (this page mounts each time Home is
  // shown) and again when the app comes back to the front. Only the newest read counts.
  const loadRecent = useCallback(() => {
    loadId.current += 1;
    const mine = loadId.current;
    voice
      .history()
      .then(({ entries }) => {
        if (mine !== loadId.current) return;
        setRecentFailed(false);
        setRecent(
          [...entries].sort((a, b) => b.createdAt - a.createdAt).slice(0, 2),
        );
      })
      .catch(() => {
        if (mine !== loadId.current) return;
        // Keep a list already on screen; otherwise say the read failed, not that it is empty.
        setRecent((current) => (current?.length ? current : []));
        setRecentFailed(true);
      });
  }, []);
  useEffect(() => {
    loadRecent();
    const resume = () => {
      if (document.visibilityState === 'visible') loadRecent();
    };
    document.addEventListener('visibilitychange', resume);
    return () => {
      loadId.current += 1;
      document.removeEventListener('visibilitychange', resume);
    };
  }, [loadRecent]);

  // Settings load together with the setup status, so loaded settings with no status mean the
  // status read failed (Android only).
  const statusFailed =
    onboarding.supported && !!settings && !status && !checking;
  const retryStatus = () => {
    setChecking(true);
    void Promise.resolve(onRefreshStatus()).finally(() => setChecking(false));
  };

  const engine = summarizeEngine(settings);
  const stats = textStats(scratch);

  return (
    <>
      <UpdateCard
        status={appUpdate}
        onDownload={onDownloadUpdate}
        onDismiss={onDismissUpdate}
      />

      <section className="voice-hero" aria-label="Odicto">
        {home ? (
          <div className="voice-hero-status" data-tone={home.tone}>
            <span className="voice-dot" aria-hidden="true" />
            <p className="voice-status-line" role="status">
              {home.line}
            </p>
            {home.action && (
              <button
                type="button"
                className="voice-link"
                onClick={
                  home.action === 'resume'
                    ? onTogglePause
                    : home.action === 'key'
                      ? onOpenKeys
                      : scrollToSetup
                }
              >
                {home.action === 'resume'
                  ? 'Resume'
                  : home.action === 'key'
                    ? 'Add'
                    : 'Fix'}
              </button>
            )}
          </div>
        ) : statusFailed ? (
          <div className="voice-hero-status" data-tone="setup">
            <span className="voice-dot" aria-hidden="true" />
            <p className="voice-status-line" role="status">
              Could not check setup
            </p>
            <button type="button" className="voice-link" onClick={retryStatus}>
              Retry
            </button>
          </div>
        ) : (
          <div className="voice-hero-status" aria-busy="true">
            <span className="voice-skeleton voice-skeleton-line" />
          </div>
        )}

        <div className="voice-hero-mode">
          <Segmented
            kind="pressed"
            label="Default recording mode"
            options={MODES}
            value={settings?.mode as VoiceSettings['mode']}
            onChange={onSetMode}
            disabled={!settings}
            describedBy="home-mode-hint"
          />
          <p className="voice-row-hint" id="home-mode-hint">
            {settings ? MODE_HINT[settings.mode] : ' '}
          </p>
        </div>

        <button
          type="button"
          className="voice-engine-strip"
          disabled={!engine}
          aria-label={
            engine
              ? `Engine: ${engine.engine}${
                  engine.chips.length ? `. On: ${engine.chips.join(', ')}` : ''
                }. Open settings`
              : 'Open settings'
          }
          onClick={onOpenSettings}
        >
          <span className="voice-engine-main">
            <span className="voice-engine-label">Engine</span>
            {engine ? (
              <span className="voice-engine-name voice-mono">
                {engine.engine}
              </span>
            ) : (
              <span className="voice-skeleton voice-skeleton-line" />
            )}
            {engine && engine.chips.length > 0 && (
              <span className="voice-engine-tags">
                {engine.chips.map((chip) => (
                  <span key={chip} className="voice-tag">
                    {chip}
                  </span>
                ))}
              </span>
            )}
          </span>
          <ChevronRight size={18} />
        </button>

        {overlaySupported && (
          <ul className="voice-hero-toggles" aria-label="Quick controls">
            <Row
              title="Floating microphone"
              secondary={floatingMicLine(settings, status?.overlay)}
              trailing={({ describedBy }) => (
                <Switch
                  checked={settings?.enabled ?? false}
                  onChange={onToggleOverlay}
                  label="Floating microphone"
                  describedBy={describedBy}
                  disabled={!settings}
                />
              )}
            />
            <Row
              title="Pause Odicto"
              secondary={pauseLine(settings?.paused ?? false)}
              trailing={({ describedBy }) => (
                <Switch
                  checked={settings?.paused ?? false}
                  onChange={onTogglePause}
                  label="Pause Odicto"
                  describedBy={describedBy}
                  disabled={!settings}
                />
              )}
            />
          </ul>
        )}
      </section>

      <section
        className="voice-section voice-sandbox"
        aria-labelledby="home-try-title"
      >
        <SectionLabel id="home-try-title" title="Try Odicto here" />
        <textarea
          className="voice-input voice-sandbox-input"
          rows={2}
          value={scratch}
          onChange={(event) => setScratch(event.target.value)}
          placeholder="Tap here to try voice or typing…"
          aria-labelledby="home-try-title"
          aria-describedby="home-try-note"
          autoComplete="off"
        />
        <div className="voice-sandbox-meta">
          <p id="home-try-note">
            {scratch ? (
              <>
                <span className="voice-mono">{stats.words}</span>{' '}
                {plural(stats.words, 'word')} ·{' '}
                <span className="voice-mono">{stats.chars}</span>{' '}
                {plural(stats.chars, 'character')}
              </>
            ) : (
              'Stays on this screen. Never saved or sent.'
            )}
          </p>
          {scratch && (
            <button
              type="button"
              className="voice-link"
              onClick={() => setScratch('')}
            >
              Clear
            </button>
          )}
        </div>
      </section>

      <section className="voice-section" aria-labelledby="home-recent-title">
        <SectionLabel id="home-recent-title" title="Recent" />
        <Group>
          {recent === null && (
            <li className="voice-row" aria-busy="true">
              <span className="voice-skeleton voice-skeleton-line" />
            </li>
          )}
          {recent?.length === 0 && (
            <li className="voice-row">
              <p
                className="voice-row-note"
                role={recentFailed ? 'alert' : undefined}
              >
                {recentFailed
                  ? 'Could not load recent dictations.'
                  : 'Your dictations appear here.'}
              </p>
            </li>
          )}
          {recent?.map((item) => (
            <HistoryEntry
              key={item.id}
              item={item}
              now={now}
              copied={copiedId === item.id}
              onCopy={copy}
              lines={2}
            />
          ))}
          {recent !== null && recent.length > 0 && (
            <li>
              <button
                type="button"
                className="voice-rowbtn voice-seeall"
                onClick={onOpenHistory}
              >
                <span>See all</span>
                <ChevronRight size={18} />
              </button>
            </li>
          )}
        </Group>
      </section>

      <section className="voice-section" aria-labelledby="home-tips-title">
        <SectionLabel id="home-tips-title" title="Gestures" />
        <Group>
          {GESTURES.map((gesture) => (
            <li key={gesture.title} className="voice-row voice-gesture">
              <span className="voice-gesture-icon">{gesture.icon}</span>
              <div className="voice-row-text">
                <h3>{gesture.title}</h3>
                <p>{gesture.line}</p>
              </div>
            </li>
          ))}
        </Group>
      </section>

      <AndroidOnboarding
        status={status}
        onRefresh={onRefreshStatus}
        note={false}
        keys={
          settings
            ? {
                ready: keysToAdd.length === 0,
                label: addKeysLabel(requiredKeys(settings)),
                open: onOpenKeys,
              }
            : undefined
        }
      />
      <p className="voice-footnote">
        Audio is used only for your request. History stays on this device. Voice
        input is disabled in protected fields.
      </p>
    </>
  );
}
