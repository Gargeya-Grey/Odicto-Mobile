import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { SETTINGS_TOPICS, type SettingsTopic } from '../../lib/settingsTopics';
import type { UpdateStatus } from '../../native/update';
import type { VoiceSettings } from '../../native/voice';
import { SettingsPage } from './SettingsPage';
import { useSettingsDraft } from './useSettingsDraft';

const noop = () => undefined;
const base = {
  enabled: true,
  mode: 'raw',
  provider: 'gemini',
  model: '',
  liveModel: 'gemini-transcribe-live-1',
  liveProvider: 'gemini',
  speechProvider: 'gemini',
  openaiLiveModel: 'gpt-live-transcribe',
  openaiKeySet: false,
  spokenLanguage: '',
  vocabularyHints: [],
  systemPrompt: '',
  systemPromptMode: 'append',
  polishProvider: 'openrouter',
  polishModel: 'google/gemma-4-26b-a4b-it:free',
  polishSystemPrompt: '',
  polishSystemPromptMode: 'append',
  groqKeySet: false,
  haptics: true,
  hapticLevel: 2,
  tapTolerance: 2,
  autocorrectEnabled: false,
  glideTypingEnabled: true,
  hinglishOutput: false,
  keySize: 'medium',
  keyFont: 'instrument',
  pinnedEmoji: [],
  showTextPreview: true,
  paused: false,
  geminiKeySet: true,
  openrouterKeySet: true,
} as VoiceSettings;
const update: UpdateStatus = {
  enabled: true,
  available: false,
  version: null,
  current: '1.12.0',
  checkedAt: 1,
  failed: false,
};

type Draft = ReturnType<typeof useSettingsDraft>;
function Harness({
  topic,
  settings,
  state,
}: {
  topic: SettingsTopic | null;
  settings: VoiceSettings;
  state?: (draft: Draft) => Partial<Draft>;
}) {
  const own = useSettingsDraft(settings, async () => true);
  const draft = { ...own, ...state?.(own) };
  return (
    <SettingsPage
      settings={settings}
      status={null}
      update={async () => true}
      removeKey={async () => true}
      draft={draft}
      models={[]}
      loadingModels={false}
      onRefreshStatus={noop}
      appearance="system"
      onSetAppearance={noop}
      appUpdate={update}
      onSetUpdateEnabled={noop}
      onCheckUpdate={noop}
      onDownloadUpdate={noop}
      checkingUpdate={false}
      topic={topic}
      onOpenTopic={noop}
      onSave={noop}
    />
  );
}
const page = (
  topic: SettingsTopic | null,
  patch: Partial<VoiceSettings> = {},
  state?: (draft: Draft) => Partial<Draft>,
) =>
  renderToStaticMarkup(
    <Harness topic={topic} settings={{ ...base, ...patch }} state={state} />,
  );

describe('Settings list', () => {
  it('is one short list: every topic once, in order, with its state in a line', () => {
    const html = page(null);
    const positions = SETTINGS_TOPICS.map(({ title }) =>
      html.indexOf(`>${title}</span>`),
    );
    expect(positions.every((at) => at > 0)).toBe(true);
    expect([...positions].sort((a, b) => a - b)).toEqual(positions);
    expect(html.match(/class="voice-rowbtn voice-topic"/g)).toHaveLength(
      SETTINGS_TOPICS.length,
    );
    expect(html).toContain('Gemini · Automatic');
    expect(html).toContain('Gemini and OpenRouter saved');
    expect(html).toContain('Medium keys · Glide');
  });

  it('holds no field, no switch and no paragraph of text', () => {
    const html = page(null);
    expect(html).not.toMatch(/<input|<textarea|role="switch"|<p[ >]/);
  });

  it('marks the topic that needs the user', () => {
    const html = page(null, { geminiKeySet: false });
    expect(html).toMatch(/data-alert="true"[^>]*>Raw needs your Gemini key\.</);
    expect(page(null)).not.toContain('data-alert');
  });
});

describe('Settings topics', () => {
  it('opens one topic alone; the header holds the way back', () => {
    for (const { id, title } of SETTINGS_TOPICS) {
      const html = page(id);
      expect(html).toContain(`<h1 id="voice-topic-title">${title}</h1>`);
      expect(html).not.toContain('class="voice-back"');
      expect(html).not.toContain('voice-topic-line');
    }
    expect(page('keyboard')).not.toContain('Speech engine');
    expect(page('speech')).not.toContain('Touch feedback');
  });

  it('keeps every key field closed until the user asks', () => {
    const html = page('keys', { groqKeySet: true });
    expect(html).not.toContain('type="password"');
    for (const name of ['Gemini', 'Groq', 'OpenRouter'])
      expect(html).toContain(`aria-label="Change ${name} key"`);
    expect(html).toContain('aria-label="Add OpenAI key"');
    expect(html.match(/class="voice-chip">Saved</g)).toHaveLength(3);
  });

  it('shows the steps and the page of the provider only with the open field', () => {
    expect(page('keys')).not.toContain('voice-key-steps');
    expect(page('keys')).not.toContain('href=');
  });

  it('holds the key still while it is tested and saved', () => {
    const typed = (saving: boolean) =>
      page('keys', {}, (draft) => ({
        keys: { ...draft.keys, geminiKey: 'typed' },
        saving,
      }));
    const field = /<input[^>]*type="password"[^>]*>/;
    const button = (text: string) =>
      new RegExp(`<button[^>]*disabled=""[^>]*>${text}</button>`);
    expect(typed(true).match(field)?.[0]).toContain('readonly=""');
    expect(typed(true)).toMatch(button('Cancel'));
    expect(typed(true)).toMatch(button('Remove saved key'));
    expect(typed(false).match(field)?.[0]).not.toContain('readonly');
    // The keyboard's own key saves too, so it says Done and not Go.
    expect(typed(false).match(field)?.[0]).toContain('enterKeyHint="done"');
    expect(typed(false)).not.toMatch(button('Cancel'));
  });

  it('shows a refusal at its own field', () => {
    const html = page('keys', {}, (draft) => ({
      keys: { ...draft.keys, geminiKey: 'typed', groqKey: 'typed' },
      keyError: (name) => (name === 'groqKey' ? 'Nothing was saved.' : null),
    }));
    expect(html.match(/role="alert"/g)).toHaveLength(1);
    expect(html).toMatch(
      /aria-describedby="voice-groqKey-error[^"]*"[^>]*aria-invalid="true"/,
    );
  });

  it('puts the speech choices on one page and names a missing key there', () => {
    const html = page('speech', { speechProvider: 'groq' });
    for (const row of [
      'Speech engine',
      'Spoken language',
      'Hinglish output',
      'Vocabulary hints',
    ])
      expect(html).toContain(row);
    expect(html).toContain('Raw needs your Groq key.');
    expect(html).toContain('>Add key</button>');
    expect(page('speech')).not.toContain('needs your');
  });

  it('names the key each voice topic is missing', () => {
    expect(page('ai', { geminiKeySet: false })).toContain(
      'AI answers need your Gemini key.',
    );
    expect(page('polish', { openrouterKeySet: false })).toContain(
      'Polish needs your OpenRouter key.',
    );
    expect(
      page('live', { liveProvider: 'openai', openaiKeySet: false }),
    ).toContain('Live needs your OpenAI key.');
    for (const id of ['ai', 'polish', 'live'] as const)
      expect(page(id)).not.toContain('>Add key</button>');
  });

  it('speaks plainly about instructions, models and keys', () => {
    expect(page('ai')).toContain('Your instructions for AI');
    expect(page('ai')).toContain(
      'aria-label="How your AI instructions are used"',
    );
    expect(page('polish')).toContain('Your instructions for Polish');
    expect(page('polish')).toContain(
      'aria-label="How your Polish instructions are used"',
    );
    expect(page('ai', { provider: 'openrouter' })).toContain(
      'Could not load the models. Check your OpenRouter key and your connection.',
    );
    expect(
      page('ai', { provider: 'openrouter', openrouterKeySet: false }),
    ).toContain('Add your OpenRouter key to see its models.');
    expect(page('ai')).toContain(
      'The list comes from Google with your key. Your Google account may not have access to every model.',
    );
    expect(page('keys')).toContain('kept in this phone&#x27;s secure storage');
    expect(page('speech')).toContain(
      'Press Enter or type a comma after each one. Then tap Save changes.',
    );
    expect(page('keyboard')).toContain('How close to a key a tap must land.');
    expect(page('keyboard')).toContain('Shows your words while you dictate.');
    for (const { id } of SETTINGS_TOPICS)
      expect(page(id).toLowerCase()).not.toMatch(
        /system prompt|transcript(?!ion)/,
      );
  });

  it('keeps theme, updates and the version together', () => {
    const html = page('app');
    for (const row of ['Theme', 'Check for updates', 'Check now', '1.12.0'])
      expect(html).toContain(row);
  });
});
