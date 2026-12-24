import type { ComponentProps } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import type { OnboardingStatus } from '../../native/onboarding';
import type { HistoryItem, VoiceSettings } from '../../native/voice';

vi.mock('../../native/onboarding', () => ({
  onboarding: { supported: true },
}));
const { HomePage } = await import('./HomePage');

const noop = () => undefined;
const settings = {
  enabled: true,
  paused: false,
  mode: 'raw',
  provider: 'gemini',
  speechProvider: 'gemini',
  liveProvider: 'gemini',
  model: '',
  liveModel: '',
  openaiLiveModel: '',
  spokenLanguage: '',
  hinglishOutput: true,
  geminiKeySet: true,
  groqKeySet: false,
  openrouterKeySet: false,
  openaiKeySet: false,
} as VoiceSettings;
const status: OnboardingStatus = {
  microphone: true,
  imeEnabled: true,
  imeSelected: true,
  overlay: true,
  notifications: true,
  overlaySupported: true,
  clipboardSaving: false,
};
const entry = (id: string): HistoryItem => ({
  id,
  text: `Invented note ${id}`,
  outcome: 'confirmed',
  createdAt: 1,
});
const render = (props: Partial<ComponentProps<typeof HomePage>> = {}) =>
  renderToStaticMarkup(
    <HomePage
      settings={settings}
      status={status}
      history={{ entries: [], failed: false }}
      onSetMode={noop}
      onToggleOverlay={noop}
      onRefreshStatus={noop}
      onOpenHistory={noop}
      onOpenTopic={noop}
      onCopied={noop}
      onCopyFailed={noop}
      appUpdate={null}
      onDownloadUpdate={noop}
      onDismissUpdate={noop}
      {...props}
    />,
  );
const hero = (html: string) =>
  html.slice(html.indexOf('voice-hero'), html.indexOf('home-try-title'));

describe('Home hero', () => {
  it('has one switch, for the floating microphone', () => {
    const html = hero(render());
    expect(html.match(/role="switch"/g)).toHaveLength(1);
    expect(html).toContain('aria-label="Floating microphone"');
    expect(html).toContain('Shown over your other apps');
    expect(html).not.toContain('Pause');
  });

  it('holds the switch row, disabled, while loading', () => {
    const html = hero(render({ settings: null, status: null }));
    expect(html).toMatch(/role="switch"[^>]*disabled=""/);
    expect(html).toContain('A mic button over your other apps');
    expect(html).toContain('aria-busy="true"');
  });

  it('drops the row only when the loaded status says there is no floating microphone', () => {
    const html = render({ status: { ...status, overlaySupported: false } });
    expect(hero(html)).not.toContain('role="switch"');
  });

  it('names the engine in plain words and says it can be changed', () => {
    const html = hero(render());
    expect(html).toContain(
      'aria-label="Speech engine: Gemini. Hinglish. Change"',
    );
    expect(html).not.toContain('gemini-transcribe');
    expect(html).not.toContain('voice-mono');
  });
});

describe('Home recent', () => {
  it('shows two skeleton rows during the first read', () => {
    const html = render({ history: { entries: null, failed: false } });
    expect(html.match(/class="voice-entry" aria-busy="true"/g)).toHaveLength(2);
  });

  it('shows the first two dictations', () => {
    const html = render({
      history: {
        entries: [entry('one'), entry('two'), entry('three')],
        failed: false,
      },
    });
    expect(html).toContain('Invented note two');
    expect(html).not.toContain('Invented note three');
  });

  it('does not call a failed read an empty history', () => {
    const html = render({ history: { entries: null, failed: true } });
    expect(html).toContain('Could not load your dictations.');
    expect(html).not.toContain('Your dictations appear here.');
  });

  it('keeps the privacy note in plain words', () => {
    expect(render()).toContain(
      'Odicto never saves your audio. A failed dictation stays in memory for up to 10 minutes so you can retry it. History stays on this phone. Voice typing is off in password, phone, number and payment fields.',
    );
  });
});
