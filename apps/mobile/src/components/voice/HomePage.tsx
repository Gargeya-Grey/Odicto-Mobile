import { useState, type ReactNode } from 'react';
import { onboarding, type OnboardingStatus } from '../../native/onboarding';
import type { UpdateStatus } from '../../native/update';
import type { VoiceSettings } from '../../native/voice';
import {
  describeHomeStatus,
  floatingMicLine,
  floatingMicOn,
  MODE_HINT,
  type HomeStatus,
} from '../../lib/homeStatus';
import { summarizeEngine } from '../../lib/engineSummary';
import type { HistoryList } from '../../lib/historyList';
import {
  addKeysLabel,
  missingKeys,
  requiredKeys,
} from '../../lib/providerKeys';
import type { SettingsTopic } from '../../lib/settingsTopics';
import { runSetupStep } from '../../lib/setupStep';
import { plural, textStats } from '../../lib/textStats';
import { summarizeReadiness } from '../../lib/voiceStatus';
import { AndroidOnboarding } from '../AndroidOnboarding';
import { Group, Row, SectionLabel, Segmented, Switch } from './controls';
import {
  HistoryEntry,
  SkeletonEntry,
  useCopyFeedback,
  useNow,
} from './HistoryEntry';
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
    title: 'Slide to the lock',
    line: 'Keep talking hands-free. Tap the mic to finish, × to cancel.',
  },
  {
    icon: <Settings2 size={18} />,
    title: 'Double-tap for options',
    line: 'Modes and settings. Drag the idle bubble to move.',
  },
];

export function HomePage({
  settings,
  status,
  history,
  onSetMode,
  onToggleOverlay,
  onRefreshStatus,
  onOpenHistory,
  onOpenTopic,
  onCopied,
  onCopyFailed,
  appUpdate,
  onDownloadUpdate,
  onDismissUpdate,
}: {
  settings: VoiceSettings | null;
  status: OnboardingStatus | null;
  history: HistoryList;
  onSetMode: (mode: VoiceSettings['mode']) => void;
  onToggleOverlay: (on: boolean) => void;
  onRefreshStatus: () => Promise<void> | void;
  onOpenHistory: () => void;
  onOpenTopic: (topic: SettingsTopic) => void;
  onCopied: () => void;
  onCopyFailed: () => void;
  appUpdate: UpdateStatus | null;
  onDownloadUpdate: () => void;
  onDismissUpdate: () => void;
}) {
  const keysToAdd = settings ? missingKeys(settings) : [];
  const home = describeHomeStatus(
    summarizeReadiness(settings, status),
    keysToAdd,
  );
  const [checking, setChecking] = useState(false);
  // The scratchpad lives only in this component's memory: what is typed here is never stored,
  // logged or sent. A dictation into it is one like any other: it goes to the provider and to History.
  const [scratch, setScratch] = useState('');
  const now = useNow();
  const { copiedId, copy } = useCopyFeedback(onCopied, onCopyFailed);
  const recent = history.entries?.slice(0, 2);

  // Settings load together with the setup status, so loaded settings with no status mean the
  // status read failed (Android only).
  const statusFailed =
    onboarding.supported && !!settings && !status && !checking;
  const retryStatus = () => {
    setChecking(true);
    void Promise.resolve(onRefreshStatus()).finally(() => setChecking(false));
  };
  const doStep = (action: NonNullable<HomeStatus['action']>) => {
    if (action === 'key') {
      onOpenTopic('keys');
      return;
    }
    runSetupStep(
      {
        'enable-keyboard': onboarding.openKeyboardSettings,
        'switch-keyboard': onboarding.showKeyboardPicker,
        microphone: onboarding.requestMicrophone,
      }[action],
      onRefreshStatus,
    );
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
                onClick={() => doStep(home.action!)}
              >
                {home.button}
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
            {settings ? MODE_HINT[settings.mode] : '\u00a0'}
          </p>
        </div>

        <button
          type="button"
          className="voice-engine-strip"
          disabled={!engine}
          aria-label={
            engine
              ? [
                  `${engine.label}: ${engine.name}`,
                  engine.chips.join(', '),
                  'Change',
                ]
                  .filter(Boolean)
                  .join('. ')
              : 'Speech engine'
          }
          onClick={() => engine && onOpenTopic(engine.topic)}
        >
          <span className="voice-engine-main">
            <span className="voice-engine-label">
              {engine?.label ?? 'Speech engine'}
            </span>
            {engine ? (
              <span className="voice-engine-name">{engine.name}</span>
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

        {/* Holds its place while loading; only a loaded "no floating microphone" drops it. */}
        {onboarding.supported && status?.overlaySupported !== false && (
          <ul className="voice-hero-toggles" aria-label="Quick controls">
            <Row
              title="Floating microphone"
              secondary={floatingMicLine(settings, status?.overlay)}
              trailing={({ describedBy }) => (
                <Switch
                  checked={floatingMicOn(settings, status?.overlay)}
                  onChange={onToggleOverlay}
                  label="Floating microphone"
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
              'Just for trying. What you type here is not kept.'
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
          {history.entries === null && !history.failed && (
            <>
              <SkeletonEntry />
              <SkeletonEntry />
            </>
          )}
          {!recent?.length && (history.failed || recent) && (
            <li className="voice-row">
              <p
                className="voice-row-note"
                role={history.failed ? 'alert' : undefined}
              >
                {history.failed
                  ? 'Could not load your dictations.'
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
          {Boolean(recent?.length) && (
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
                open: () => onOpenTopic('keys'),
              }
            : undefined
        }
      />
      <p className="voice-footnote">
        Odicto never saves your audio. A failed dictation stays in memory for up
        to 10 minutes so you can retry it. History stays on this phone. Voice
        typing is off in password, phone, number and payment fields.
      </p>
    </>
  );
}
