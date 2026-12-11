import type { OnboardingStatus } from '../native/onboarding';
import type { UpdateStatus } from '../native/update';
import type { VoiceSettings } from '../native/voice';
import { compactModelName } from './engineSummary';
import { DEFAULT_GEMINI_MODEL } from './geminiModels';
import { normalizeGeminiLiveModel } from './liveTranscription';
import { missingKeyLine } from './providerKeys';
import { SPOKEN_LANGUAGE_OPTIONS } from './spokenLanguages';
import type { Appearance } from './theme';

/**
 * Settings opens as a short list of topics; each topic opens alone. The
 * order here is the order on screen.
 */
export const SETTINGS_TOPICS = [
  { id: 'speech', title: 'Speech', group: 'Voice' },
  { id: 'keys', title: 'API keys', group: 'Voice' },
  { id: 'ai', title: 'AI answers', group: 'Voice' },
  { id: 'polish', title: 'Text polish', group: 'Voice' },
  { id: 'live', title: 'Live transcription', group: 'Voice' },
  { id: 'keyboard', title: 'Keyboard', group: 'Phone' },
  { id: 'app', title: 'Theme and updates', group: 'Phone' },
  { id: 'setup', title: 'Android setup', group: 'Phone' },
] as const;

export type SettingsTopic = (typeof SETTINGS_TOPICS)[number]['id'];
export type Page = 'home' | 'settings' | 'history';

export function isSettingsTopic(value: unknown): value is SettingsTopic {
  return SETTINGS_TOPICS.some((topic) => topic.id === value);
}

/**
 * What a browser history entry shows. Home has no entry (null). History and
 * the Settings list own one entry; an open topic owns one more on top, so
 * Android back goes topic, list, Home. Anything unknown reads as Home.
 */
export function readEntry(state: unknown): {
  page: Page;
  topic: SettingsTopic | null;
} {
  const entry = (state ?? {}) as { odicto?: unknown; topic?: unknown };
  if (entry.odicto === 'history') return { page: 'history', topic: null };
  if (entry.odicto !== 'settings') return { page: 'home', topic: null };
  return {
    page: 'settings',
    topic: isSettingsTopic(entry.topic) ? entry.topic : null,
  };
}

/** One quiet line under a topic. `alert` marks a line the user should act on. */
export type TopicLine = { line: string; alert?: boolean };

const DEFAULT_OPENROUTER = 'google/gemma-4-26b-a4b-it:free';
const KEY_SIZE = { small: 'Small', medium: 'Medium', large: 'Large' } as const;
const THEME = { system: 'System', light: 'Light', dark: 'Dark' } as const;

const answerLine = (provider: string | undefined, model: string | undefined) =>
  provider === 'openrouter'
    ? `OpenRouter · ${compactModelName(model || DEFAULT_OPENROUTER)}`
    : `Gemini · ${compactModelName(model || DEFAULT_GEMINI_MODEL)}`;

function joinNames(names: string[]): string {
  if (names.length < 2) return names.join('');
  return `${names.slice(0, -1).join(', ')} and ${names[names.length - 1]}`;
}

/** The current state of every topic in a few words, for the Settings list. */
export function summarizeTopics({
  settings,
  setup,
  update,
  appearance,
}: {
  settings: VoiceSettings | null;
  setup: OnboardingStatus | null;
  update: UpdateStatus | null;
  appearance: Appearance;
}): Record<SettingsTopic, TopicLine> {
  const stepsLeft = setup
    ? [setup.microphone, setup.imeEnabled, setup.imeSelected].filter(
        (done) => !done,
      ).length
    : 0;
  const setupLine: TopicLine = !setup
    ? { line: 'Checking…' }
    : stepsLeft === 0
      ? { line: 'Setup complete' }
      : {
          line: `${stepsLeft} ${stepsLeft === 1 ? 'step' : 'steps'} to do`,
          alert: true,
        };
  const offered = update?.enabled && update.available && update.version;
  const appLine: TopicLine = offered
    ? { line: `Odicto ${update.version} is available`, alert: true }
    : {
        line: [
          `${THEME[appearance]} theme`,
          update?.current ? `Version ${update.current}` : '',
        ]
          .filter(Boolean)
          .join(' · '),
      };
  if (!settings) {
    const wait = { line: '' };
    return {
      speech: wait,
      keys: wait,
      ai: wait,
      polish: wait,
      live: wait,
      keyboard: wait,
      app: appLine,
      setup: setupLine,
    };
  }
  const language =
    SPOKEN_LANGUAGE_OPTIONS.find(
      (option) => option.value === settings.spokenLanguage,
    )?.label ?? 'Automatic';
  const missing = missingKeyLine(settings);
  const saved = [
    settings.geminiKeySet && 'Gemini',
    settings.groqKeySet && 'Groq',
    settings.openrouterKeySet && 'OpenRouter',
    settings.openaiKeySet && 'OpenAI',
  ].filter((name): name is string => Boolean(name));
  return {
    speech: {
      line: [
        settings.speechProvider === 'groq' ? 'Groq' : 'Gemini',
        language,
        settings.hinglishOutput ? 'Hinglish' : '',
      ]
        .filter(Boolean)
        .join(' · '),
    },
    keys: missing
      ? { line: missing, alert: true }
      : { line: saved.length ? `${joinNames(saved)} saved` : 'No key saved' },
    ai: { line: answerLine(settings.provider, settings.model) },
    polish: { line: answerLine(settings.polishProvider, settings.polishModel) },
    live: {
      line:
        settings.liveProvider === 'openai'
          ? `OpenAI · ${compactModelName(settings.openaiLiveModel || 'gpt-live-transcribe')}`
          : `Gemini · ${compactModelName(normalizeGeminiLiveModel(settings.liveModel))}`,
    },
    keyboard: {
      line: [
        `${KEY_SIZE[settings.keySize] ?? 'Medium'} keys`,
        settings.glideTypingEnabled !== false ? 'Glide' : '',
        settings.autocorrectEnabled ? 'Autocorrect' : '',
      ]
        .filter(Boolean)
        .join(' · '),
    },
    app: appLine,
    setup: setupLine,
  };
}
