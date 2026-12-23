import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import {
  DEFAULT_GEMINI_MODEL,
  geminiModelGroups,
  geminiModelLabel,
  validGeminiModels,
} from '../../lib/geminiModels';
import { modelGroups, modelLabel, MAX_MODEL_ID } from '../../lib/modelGroups';
import { SPOKEN_LANGUAGE_OPTIONS } from '../../lib/spokenLanguages';
import {
  liveProviderOptions,
  OPENAI_LIVE_MODELS,
  geminiLiveModelGroups,
  geminiLiveModelLabel,
  normalizeGeminiLiveModel,
} from '../../lib/liveTranscription';
import { KEY_SOURCE, type KeyName } from '../../lib/keyCheck';
import { missingKeyLine } from '../../lib/providerKeys';
import {
  SETTINGS_TOPICS,
  summarizeTopics,
  type SettingsTopic,
} from '../../lib/settingsTopics';
import type { Appearance, Point } from '../../lib/theme';
import { PROMPT_MODE_OPTIONS, promptHint } from '../../lib/promptMode';
import { checkResultLine, updateSettingLine } from '../../lib/updateCard';
import { formatRelativeTime } from '../../lib/relativeTime';
import type { OnboardingStatus } from '../../native/onboarding';
import type { UpdateStatus } from '../../native/update';
import { UpdateOfferRow } from './UpdateCard';
import {
  voice,
  type GeminiModel,
  type OpenRouterModel,
  type VoiceSettings,
} from '../../native/voice';
import { AndroidOnboarding } from '../AndroidOnboarding';
import {
  Chip,
  ConfirmInPlace,
  Group,
  InfoButton,
  Row,
  SectionLabel,
  Segmented,
  Switch,
} from './controls';
import {
  AudioLines,
  ChevronRight,
  KeyRound,
  Keyboard,
  Radio,
  Smartphone,
  Sparkles,
  SunMoon,
  WandSparkles,
} from './icons';
import { useNow } from './HistoryEntry';
import { Select, type SelectGroup } from './Select';
import {
  DEFAULT_OPENROUTER_MODEL,
  type useVoiceSettings,
} from './useVoiceSettings';
import type { useSettingsDraft } from './useSettingsDraft';
import { PersonalWordsView, usePersonalWords } from './PersonalWords';
import { VocabularyTags } from './VocabularyTags';

const TOPIC_ICON: Record<SettingsTopic, typeof ChevronRight> = {
  speech: AudioLines,
  keys: KeyRound,
  ai: Sparkles,
  polish: WandSparkles,
  live: Radio,
  keyboard: Keyboard,
  app: SunMoon,
  setup: Smartphone,
};

/** One visible line under a topic's title, and the longer text behind its "i" button. */
const TOPIC_TEXT: Partial<
  Record<SettingsTopic, { caption?: string; info?: string }>
> = {
  speech: { caption: 'How Odicto hears you in Raw and AI.' },
  keys: {
    caption:
      "Your own keys, kept in this phone's secure storage. Each key goes only to its own provider.",
    info: 'Your phone connects directly to Google (Gemini), Groq, OpenAI and OpenRouter, with no Odicto server in between. Audio stays in memory only, for the current request or the current Live session. The recording of a failed dictation stays there for up to 10 minutes, so you can retry it.',
  },
  ai: {
    caption:
      'Say what you want written or changed. Odicto sends the selected text, or the whole field, to your AI provider with your instruction.',
    info: 'If you change the text or move the selection before the answer arrives, Odicto replaces nothing. The answer waits for you to copy.',
  },
  polish: {
    caption:
      'Tap Polish beside the keyboard mic to correct your selection, or the whole field.',
    info: 'Polish uses your chosen provider. Typing alone sends nothing. Password and protected fields are refused.',
  },
  live: {
    caption: 'Your words appear while you speak.',
    info: "Your speech goes straight to the provider you choose. Language and vocabulary hints under Speech also apply to Gemini Live. If Gemini Live drops, Odicto reconnects and sends the session's audio again from memory. If Live cannot finish, or its last words are late, Odicto sends that audio to Google's gemini-transcribe-1 with your Gemini key, and asks again when Google is busy or slow (at most 5 requests).",
  },
};

type Voice = ReturnType<typeof useVoiceSettings>;
type Draft = ReturnType<typeof useSettingsDraft>;

/** The top of a topic page: the title and one quiet line. The header holds the way back. */
function TopicHeader({
  title,
  caption,
  info,
}: {
  title: string;
  caption?: string;
  info?: string;
}) {
  const [open, setOpen] = useState(false);
  return (
    <div className="voice-page-title">
      <div className="voice-topic-headline">
        <h1 id="voice-topic-title">{title}</h1>
        {info && (
          <InfoButton
            open={open}
            onToggle={() => setOpen((value) => !value)}
            controls="voice-topic-info"
            label={`About ${title}`}
          />
        )}
      </div>
      {caption && <p>{caption}</p>}
      {info && (
        <p id="voice-topic-info" className="voice-info-text" hidden={!open}>
          {info}
        </p>
      )}
    </div>
  );
}

/** A row that names a missing key and opens the API keys topic. */
function NeedsKey({
  text,
  onOpenKeys,
}: {
  text: string;
  onOpenKeys: () => void;
}) {
  return (
    <Row
      title={text}
      action={
        <button type="button" className="voice-link" onClick={onOpenKeys}>
          Add key
        </button>
      }
    />
  );
}

/**
 * One provider key. The row is one line until the user asks to add or change
 * the key; only then do the steps and the field show. The value is never read
 * back: a saved key shows as "Saved".
 */
function KeyRow({
  label,
  name,
  use,
  isSet,
  draft,
  hint,
  onSave,
  onRemove,
}: {
  label: string;
  name: KeyName;
  /** What this key is for, in a few words. */
  use: string;
  isSet: boolean;
  draft: Draft;
  hint: string;
  /** The same as "Save changes". */
  onSave: () => void;
  onRemove: () => void;
}) {
  const value = draft.keys[name];
  const [open, setOpen] = useState(false);
  const [removing, setRemoving] = useState(false);
  const input = useRef<HTMLInputElement>(null);
  // Save and Discard empty the field from outside; the row then folds again.
  useEffect(() => {
    if (value === '' && document.activeElement !== input.current) {
      setOpen(false);
      setRemoving(false);
    }
  }, [value]);
  const editing = open || value !== '';
  const provider = label.replace(/ key$/, '');
  const source = KEY_SOURCE[name];
  const error = draft.keyError(name);
  const errorId = `voice-${name}-error`;
  // Bring the refused key to the user: the row can be off screen, or on a page that just opened.
  const toFix = draft.goToKey === name;
  useEffect(() => {
    if (!toFix) return;
    // After the page's own scroll to the top.
    const frame = requestAnimationFrame(() => {
      input.current?.focus({ preventScroll: true });
      input.current?.scrollIntoView({ block: 'center' });
    });
    return () => cancelAnimationFrame(frame);
  }, [toFix]);
  const close = () => {
    draft.setKey(name, '');
    setOpen(false);
    setRemoving(false);
  };
  return (
    <Row
      title={label}
      asLabel={editing}
      badge={isSet ? <Chip>Saved</Chip> : undefined}
      secondary={use}
      info={hint}
      action={
        editing ? undefined : (
          <button
            type="button"
            className="voice-link"
            aria-label={`${isSet ? 'Change' : 'Add'} ${provider} key`}
            onClick={() => setOpen(true)}
          >
            {isSet ? 'Change' : 'Add'}
          </button>
        )
      }
      below={
        editing
          ? ({ id, describedBy }) => (
              <>
                <ol className="voice-key-steps">
                  <li>
                    Open{' '}
                    <a
                      className="voice-key-page"
                      href={source.url}
                      target="_blank"
                      rel="noopener noreferrer"
                    >
                      {source.page}
                    </a>{' '}
                    and sign in.
                  </li>
                  <li>Create an API key there and copy it.</li>
                  <li>Paste it here and save. Odicto tests it first.</li>
                </ol>
                <input
                  ref={input}
                  id={id}
                  className="voice-input"
                  type="password"
                  value={value}
                  onChange={(event) => draft.setKey(name, event.target.value)}
                  // What was tested is what is saved: no change while a save runs.
                  readOnly={draft.saving}
                  placeholder={isSet ? 'New key' : 'Paste your key'}
                  aria-describedby={
                    [error && errorId, describedBy].filter(Boolean).join(' ') ||
                    undefined
                  }
                  aria-invalid={error ? true : undefined}
                  autoComplete="off"
                  autoCapitalize="none"
                  spellCheck={false}
                  autoFocus
                  // The keyboard's own Done key: a new user presses it right after the paste.
                  enterKeyHint="done"
                  onKeyDown={(event) => {
                    if (event.key !== 'Enter') return;
                    event.preventDefault();
                    event.currentTarget.blur();
                    if (value.trim() !== '' && !draft.saving) onSave();
                  }}
                />
                {error && (
                  <p id={errorId} className="voice-key-error" role="alert">
                    {error}
                  </p>
                )}
                {removing ? (
                  <ConfirmInPlace
                    label={`Confirm removing the ${provider} key`}
                    question={`Remove your ${provider} key from this phone?`}
                    action="Remove"
                    disabled={draft.saving}
                    busy={draft.saving}
                    onConfirm={() => {
                      onRemove();
                      close();
                    }}
                    onCancel={() => setRemoving(false)}
                  />
                ) : (
                  <div className="voice-key-actions">
                    {isSet && (
                      <button
                        type="button"
                        className="voice-link"
                        data-tone="danger"
                        aria-label={`Remove saved ${provider} key`}
                        disabled={draft.saving}
                        onClick={() => setRemoving(true)}
                      >
                        Remove saved key
                      </button>
                    )}
                    <button
                      type="button"
                      className="voice-link"
                      disabled={draft.saving}
                      onClick={close}
                    >
                      Cancel
                    </button>
                  </div>
                )}
              </>
            )
          : undefined
      }
    />
  );
}

const PROVIDERS: SelectGroup[] = [
  {
    options: [
      { value: 'gemini', label: 'Gemini' },
      { value: 'openrouter', label: 'OpenRouter' },
    ],
  },
];

const AUTO_LABEL = 'Auto · Gemma 4 26B (free)';
const AUTO_OPTION = { value: DEFAULT_OPENROUTER_MODEL, label: AUTO_LABEL };

export function SettingsPage({
  settings,
  status,
  update,
  removeKey,
  draft,
  models,
  loadingModels,
  onRefreshStatus,
  appearance,
  onSetAppearance,
  appUpdate: updateStatus,
  onSetUpdateEnabled,
  onCheckUpdate,
  onDownloadUpdate,
  checkingUpdate,
  topic,
  onOpenTopic,
  onSave,
}: {
  settings: VoiceSettings | null;
  status: OnboardingStatus | null;
  update: Voice['update'];
  removeKey: Voice['removeKey'];
  draft: Draft;
  models: OpenRouterModel[];
  loadingModels: boolean;
  onRefreshStatus: () => Promise<void> | void;
  appearance: Appearance;
  onSetAppearance: (value: Appearance, origin?: Point) => void;
  appUpdate: UpdateStatus | null;
  onSetUpdateEnabled: (enabled: boolean) => void;
  onCheckUpdate: () => void;
  onDownloadUpdate: () => void;
  checkingUpdate: boolean;
  /** The open topic, or null for the list of topics. */
  topic: SettingsTopic | null;
  onOpenTopic: (topic: SettingsTopic) => void;
  /** The same as "Save changes". */
  onSave: () => void;
}) {
  const now = useNow();
  const [modelSearch, setModelSearch] = useState('');
  const [languageSearch, setLanguageSearch] = useState('');
  const [liveModelSearch, setLiveModelSearch] = useState('');
  const personalWords = usePersonalWords();
  const geminiLiveModel = normalizeGeminiLiveModel(draft.value('liveModel'));
  const spokenLanguage = settings?.spokenLanguage ?? '';
  const liveProvider = draft.value('liveProvider') ?? 'gemini';
  const speechProvider = settings?.speechProvider ?? 'gemini';
  const languageGroups: SelectGroup[] = [
    {
      options: SPOKEN_LANGUAGE_OPTIONS.filter((option) =>
        `${option.label} ${option.value}`
          .toLowerCase()
          .includes(languageSearch.trim().toLowerCase()),
      ),
    },
  ];
  const [geminiModels, setGeminiModels] = useState<GeminiModel[]>([]);
  const [geminiCatalogStatus, setGeminiCatalogStatus] = useState<
    'idle' | 'loading' | 'loaded' | 'empty' | 'error' | 'missing-key'
  >('idle');
  const geminiRequest = useRef(0);
  const resetPolishModels = draft.resetPolishModels;
  useEffect(() => () => resetPolishModels(), [resetPolishModels]);
  const themeOrigin = useRef<Point | undefined>(undefined);
  const provider = draft.value('provider') ?? 'gemini';
  const model = draft.value('model') ?? '';
  const polishProvider = draft.value('polishProvider') ?? 'openrouter';
  const polishModel =
    draft.value('polishModel') ?? 'google/gemma-4-26b-a4b-it:free';
  const polishKeySet =
    polishProvider === 'gemini'
      ? settings?.geminiKeySet
      : settings?.openrouterKeySet;
  const [polishSearch, setPolishSearch] = useState('');
  const answerGroups = useMemo<SelectGroup[]>(
    () => modelGroups(models, modelSearch, { pinned: AUTO_OPTION }),
    [models, modelSearch],
  );
  const polishGroups = useMemo<SelectGroup[]>(
    () => modelGroups(models, polishSearch, { allowCustom: true }),
    [models, polishSearch],
  );
  const geminiAnswerGroups = useMemo<SelectGroup[]>(
    () => geminiModelGroups(modelSearch, model, geminiModels),
    [modelSearch, model, geminiModels],
  );
  const geminiPolishGroups = useMemo<SelectGroup[]>(
    () => geminiModelGroups(polishSearch, polishModel, geminiModels),
    [polishSearch, polishModel, geminiModels],
  );
  useEffect(() => {
    if (!settings?.geminiKeySet) {
      geminiRequest.current += 1;
      setGeminiModels([]);
      setGeminiCatalogStatus('idle');
    }
  }, [settings?.geminiKeySet]);
  useEffect(
    () => () => {
      geminiRequest.current += 1;
    },
    [],
  );
  const refreshGeminiModels = async () => {
    const request = ++geminiRequest.current;
    if (!settings?.geminiKeySet) {
      setGeminiCatalogStatus('missing-key');
      return;
    }
    setGeminiCatalogStatus('loading');
    try {
      const result = await voice.geminiModels();
      if (request !== geminiRequest.current) return;
      const next = validGeminiModels(
        Array.isArray(result.models) ? result.models : [],
      );
      setGeminiModels(next);
      setGeminiCatalogStatus(next.length ? 'loaded' : 'empty');
    } catch {
      if (request === geminiRequest.current) setGeminiCatalogStatus('error');
    }
  };
  const geminiMenuStatus = {
    idle: '',
    loading: 'Loading models from Google…',
    loaded: 'Google models updated.',
    empty:
      'Google returned no matching models. Included models remain available.',
    error: geminiModels.length
      ? 'Could not load Google models. Showing previously loaded models.'
      : 'Could not load Google models. Showing included models.',
    'missing-key': 'Save a Gemini key under API keys to load Google models.',
  }[geminiCatalogStatus];
  const geminiHint =
    'The list comes from Google with your key. Your Google account may not have access to every model.';
  const polishCatalogModel = models.find((item) => item.id === polishModel);
  const selectedModel = model || DEFAULT_OPENROUTER_MODEL;
  const selectedModelLabel = models.find((item) => item.id === selectedModel);
  const off = !settings;
  const missingKey = missingKeyLine(settings);
  const modelHint =
    provider === 'openrouter'
      ? loadingModels
        ? 'Loading models from OpenRouter…'
        : models.length > 0
          ? "From OpenRouter's current list. Odicto asks for the fastest provider of the model you pick."
          : settings?.openrouterKeySet
            ? 'Could not load the models. Check your OpenRouter key and your connection.'
            : 'Add your OpenRouter key to see its models.'
      : geminiHint;

  const openKeys = () => onOpenTopic('keys');
  const answerKeySet =
    provider === 'openrouter'
      ? settings?.openrouterKeySet
      : settings?.geminiKeySet;
  const liveKeySet =
    liveProvider === 'openai' ? settings?.openaiKeySet : settings?.geminiKeySet;
  const lines = summarizeTopics({
    settings,
    setup: status,
    update: updateStatus,
    appearance,
  });

  if (topic === null)
    return (
      <div className="voice-subpage" key="list">
        <div className="voice-page-title">
          <h1>Settings</h1>
        </div>
        {(['Voice', 'Phone'] as const).map((group) => (
          <section className="voice-section" key={group}>
            <SectionLabel id={`voice-topics-${group}`} title={group} />
            <Group labelledBy={`voice-topics-${group}`}>
              {SETTINGS_TOPICS.filter((item) => item.group === group).map(
                ({ id, title }) => {
                  const Icon = TOPIC_ICON[id];
                  const { line, alert } = lines[id];
                  return (
                    <li key={id}>
                      <button
                        type="button"
                        className="voice-rowbtn voice-topic"
                        // Back from the topic puts the focus here again.
                        data-topic={id}
                        onClick={() => onOpenTopic(id)}
                      >
                        <span className="voice-topic-icon" aria-hidden="true">
                          <Icon size={18} />
                        </span>
                        <span className="voice-topic-text">
                          <span className="voice-topic-title">{title}</span>
                          {line && (
                            <span
                              className="voice-topic-line"
                              data-alert={alert ? 'true' : undefined}
                            >
                              {line}
                            </span>
                          )}
                        </span>
                        <ChevronRight size={18} />
                      </button>
                    </li>
                  );
                },
              )}
            </Group>
          </section>
        ))}
      </div>
    );

  const text = TOPIC_TEXT[topic];
  return (
    <div className="voice-subpage" key={topic}>
      <TopicHeader
        title={SETTINGS_TOPICS.find((item) => item.id === topic)!.title}
        caption={text?.caption}
        info={text?.info}
      />

      {topic === 'speech' && (
        <section className="voice-section" aria-labelledby="voice-topic-title">
          <Group>
            <Row
              title="Speech engine"
              secondary="Writes your words in Raw and AI."
              info="Gemini (gemini-transcribe-1) receives your speech while you talk. Groq (whisper-large-v3) receives the recording when you release, then formats Raw text once with a Groq chat model. Each engine uses its own key. Live has its own provider."
              below={({ describedBy }) => (
                <Segmented
                  label="Speech engine"
                  describedBy={describedBy}
                  disabled={off}
                  value={speechProvider}
                  options={[
                    { value: 'gemini', label: 'Gemini' },
                    { value: 'groq', label: 'Groq' },
                  ]}
                  onChange={(next) => void update({ speechProvider: next })}
                />
              )}
            />
            {missingKey && <NeedsKey text={missingKey} onOpenKeys={openKeys} />}
            <Row
              title="Spoken language"
              info="For Raw, AI and Gemini Live speech. Choose your main spoken language, or Automatic if you switch languages. A language your speech engine does not list is detected automatically."
              asLabel
              below={({ id, labelId, describedBy }) => (
                <Select
                  id={id}
                  labelledBy={labelId}
                  describedBy={describedBy}
                  groups={languageGroups}
                  value={spokenLanguage}
                  valueLabel={
                    SPOKEN_LANGUAGE_OPTIONS.find(
                      (option) => option.value === spokenLanguage,
                    )?.label ?? 'Automatic'
                  }
                  disabled={off}
                  onChange={(next) => void update({ spokenLanguage: next })}
                  search={{
                    value: languageSearch,
                    onChange: setLanguageSearch,
                    label: 'Search spoken languages',
                    placeholder: 'Find a language',
                  }}
                />
              )}
            />
            <Row
              title="Hinglish output"
              secondary="Hindi in English letters. English words keep English spelling."
              info="Asks your speech engine for Hindi and English together. Your phone then restores spoken English words to English spelling from a bundled word list and writes the Hindi words in Latin script (Hinglish). This happens on your device, with no extra network request."
              trailing={({ describedBy }) => (
                <Switch
                  label="Hinglish output (Romanized Hindi)"
                  describedBy={describedBy}
                  disabled={off}
                  checked={settings?.hinglishOutput ?? false}
                  onChange={(hinglishOutput) => void update({ hinglishOutput })}
                />
              )}
            />
            <Row
              title="Vocabulary hints"
              secondary="Names and terms to spell right."
              info="Match the language you speak. Saved on your phone and sent to your speech engine with Raw and AI speech, and to Gemini with Gemini Live, including when Spoken language is Automatic. These are spelling and context hints; exact wording is not guaranteed. They are separate from your instructions for AI. OpenAI Live uses them only while Hinglish output is on."
              asLabel
              below={({ id, describedBy }) => (
                <VocabularyTags
                  id={id}
                  describedBy={describedBy}
                  state={draft.vocabulary}
                  disabled={off || draft.saving}
                  onInput={draft.changeVocabulary}
                  onCommit={draft.addVocabulary}
                  onRemove={draft.removeVocabulary}
                  onClear={draft.clearVocabulary}
                />
              )}
            />
          </Group>
        </section>
      )}
      {topic === 'keys' && (
        <section className="voice-section" aria-labelledby="voice-topic-title">
          <Group>
            {missingKey && <Row title={missingKey} />}
            <KeyRow
              label="Gemini key"
              name="geminiKey"
              use="Speech, Gemini Live, AI answers and polish"
              isSet={settings?.geminiKeySet ?? false}
              draft={draft}
              hint="Gemini speech (gemini-transcribe-1) powers Raw and the speech step of AI when Gemini is the speech engine. The same key runs Gemini Live and can provide AI answers and text polish."
              onSave={onSave}
              onRemove={() => void removeKey('geminiKey')}
            />
            <KeyRow
              label="Groq key"
              name="groqKey"
              use="Speech with the Groq engine"
              isSet={settings?.groqKeySet ?? false}
              draft={draft}
              hint="Groq speech (whisper-large-v3) powers Raw and the speech step of AI when Groq is the speech engine."
              onSave={onSave}
              onRemove={() => void removeKey('groqKey')}
            />
            <KeyRow
              label="OpenRouter key"
              name="openrouterKey"
              use="AI answers and polish"
              isSet={settings?.openrouterKeySet ?? false}
              draft={draft}
              hint="OpenRouter can provide AI answers and text polish."
              onSave={onSave}
              onRemove={() => void removeKey('openrouterKey')}
            />
            <KeyRow
              label="OpenAI key"
              name="openaiKey"
              use="OpenAI Live"
              isSet={settings?.openaiKeySet ?? false}
              draft={draft}
              hint="Save an OpenAI key to choose OpenAI for Live transcription."
              onSave={onSave}
              onRemove={() => void removeKey('openaiKey')}
            />
          </Group>
        </section>
      )}
      {topic === 'ai' && (
        <section className="voice-section" aria-labelledby="voice-topic-title">
          <Group>
            {settings && !answerKeySet && (
              <NeedsKey
                text={`AI answers need your ${provider === 'openrouter' ? 'OpenRouter' : 'Gemini'} key.`}
                onOpenKeys={openKeys}
              />
            )}
            <Row
              title="Provider"
              asLabel
              below={({ id, labelId }) => (
                <Select
                  id={id}
                  labelledBy={labelId}
                  groups={PROVIDERS}
                  value={provider}
                  disabled={off}
                  onChange={(next) =>
                    draft.setFields({
                      provider: next as VoiceSettings['provider'],
                      model:
                        next === 'openrouter' ? DEFAULT_OPENROUTER_MODEL : '',
                    })
                  }
                />
              )}
            />
            <Row
              title="Model"
              asLabel
              hint={modelHint}
              below={({ id, labelId, describedBy }) =>
                provider === 'openrouter' ? (
                  <Select
                    id={id}
                    labelledBy={labelId}
                    describedBy={describedBy}
                    groups={answerGroups}
                    value={selectedModel}
                    valueLabel={
                      selectedModel === DEFAULT_OPENROUTER_MODEL
                        ? AUTO_LABEL
                        : selectedModelLabel
                          ? modelLabel(selectedModelLabel)
                          : selectedModel
                    }
                    disabled={off || loadingModels}
                    onChange={(next) => draft.setFields({ model: next })}
                    emptyText="No matching models"
                    search={{
                      value: modelSearch,
                      onChange: setModelSearch,
                      label: 'Search OpenRouter models',
                      placeholder: 'Search models',
                    }}
                  />
                ) : (
                  <Select
                    id={id}
                    labelledBy={labelId}
                    describedBy={describedBy}
                    groups={geminiAnswerGroups}
                    value={model || DEFAULT_GEMINI_MODEL}
                    valueLabel={geminiModelLabel(model, geminiModels)}
                    disabled={off}
                    onOpen={() => void refreshGeminiModels()}
                    menuStatus={geminiMenuStatus}
                    onChange={(next) => draft.setFields({ model: next })}
                    emptyText="No matching models. You can enter a Gemini model ID."
                    search={{
                      value: modelSearch,
                      onChange: setModelSearch,
                      label: 'Search Gemini models for AI answers',
                      placeholder: 'Search or type a model ID',
                    }}
                  />
                )
              }
            />
            <Row
              title="Your instructions for AI"
              asLabel
              info="Saved on this device and sent only with AI requests. Odicto's built-in instructions already handle editing and drafting, keep your language, and return only the text to insert. Choose 'Add to Odicto's rules' to put your own notes (your name, role, tone) after them, or 'Replace them' to write all the instructions yourself. Maximum 8,000 characters; selected text is limited to 20,000 characters."
              hint={promptHint(
                draft.value('systemPromptMode') ?? 'append',
                (draft.value('systemPrompt') ?? '').trim() !== '',
                'ai',
              )}
              below={({ id, describedBy }) => (
                <>
                  <Segmented
                    label="How your AI instructions are used"
                    options={PROMPT_MODE_OPTIONS}
                    value={draft.value('systemPromptMode') ?? 'append'}
                    onChange={(systemPromptMode) =>
                      draft.setFields({ systemPromptMode })
                    }
                  />
                  <textarea
                    id={id}
                    className="voice-input voice-prompt"
                    value={draft.value('systemPrompt') ?? ''}
                    onChange={(event) =>
                      draft.setFields({ systemPrompt: event.target.value })
                    }
                    maxLength={8000}
                    rows={4}
                    aria-describedby={describedBy}
                    placeholder="For example: I'm Asha, a product designer. Keep replies warm and brief."
                  />
                </>
              )}
            />
          </Group>
        </section>
      )}
      {topic === 'polish' && (
        <section className="voice-section" aria-labelledby="voice-topic-title">
          <Group>
            {settings && !polishKeySet && (
              <NeedsKey
                text={`Polish needs your ${polishProvider === 'gemini' ? 'Gemini' : 'OpenRouter'} key.`}
                onOpenKeys={openKeys}
              />
            )}
            <Row
              title="Provider"
              asLabel
              below={({ id, labelId }) => (
                <Select
                  id={id}
                  labelledBy={labelId}
                  groups={PROVIDERS}
                  value={polishProvider}
                  disabled={off}
                  onChange={(next) =>
                    draft.setPolishProvider(
                      next as VoiceSettings['polishProvider'],
                    )
                  }
                />
              )}
            />
            <Row
              title="Model"
              asLabel
              hint={
                polishProvider === 'gemini'
                  ? geminiHint
                  : loadingModels
                    ? 'Loading models from OpenRouter…'
                    : models.length > 0
                      ? 'Search by name or ID. To use a model that is not listed, type its full ID, such as vendor/model.'
                      : 'Could not load the models. Type a full model ID, such as vendor/model.'
              }
              below={({ id, labelId, describedBy }) =>
                polishProvider === 'gemini' ? (
                  <Select
                    id={id}
                    labelledBy={labelId}
                    describedBy={describedBy}
                    groups={geminiPolishGroups}
                    value={polishModel}
                    valueLabel={geminiModelLabel(polishModel, geminiModels)}
                    disabled={off}
                    onOpen={() => void refreshGeminiModels()}
                    menuStatus={geminiMenuStatus}
                    onChange={(next) => draft.setFields({ polishModel: next })}
                    emptyText="No matching models. You can enter a Gemini model ID."
                    search={{
                      value: polishSearch,
                      onChange: setPolishSearch,
                      label: 'Search Gemini models for text polish',
                      placeholder: 'Search or type a model ID',
                    }}
                  />
                ) : (
                  <Select
                    id={id}
                    labelledBy={labelId}
                    describedBy={describedBy}
                    groups={polishGroups}
                    value={polishModel}
                    valueLabel={
                      polishCatalogModel
                        ? modelLabel(polishCatalogModel)
                        : polishModel
                    }
                    disabled={off || loadingModels}
                    onChange={(next) =>
                      draft.setFields({
                        polishModel: next.slice(0, MAX_MODEL_ID),
                      })
                    }
                    emptyText="No matching models. Type a full ID, such as vendor/model."
                    search={{
                      value: polishSearch,
                      onChange: setPolishSearch,
                      label: 'Search OpenRouter models for text polish',
                      placeholder: 'Search or type a model ID',
                    }}
                  />
                )
              }
            />
            <Row
              title="Your instructions for Polish"
              asLabel
              info="The built-in rules clean up dictation: they remove um, uh and other fillers, stutters and false starts, then fix spelling, grammar, punctuation and capitalization while keeping your wording, tone and language (including Hinglish) and leaving names, links, @mentions and emojis alone. Choose 'Add to Odicto's rules' to add your own notes after them (for example spellings to keep), or 'Replace them' to write all the instructions yourself. A model can still make mistakes; review its result. Fields over 20,000 characters are refused rather than partially rewritten."
              hint={promptHint(
                draft.value('polishSystemPromptMode') ?? 'append',
                (draft.value('polishSystemPrompt') ?? '').trim() !== '',
                'polish',
              )}
              below={({ id, describedBy }) => (
                <>
                  <Segmented
                    label="How your Polish instructions are used"
                    options={PROMPT_MODE_OPTIONS}
                    value={draft.value('polishSystemPromptMode') ?? 'append'}
                    onChange={(polishSystemPromptMode) =>
                      draft.setFields({ polishSystemPromptMode })
                    }
                  />
                  <textarea
                    id={id}
                    className="voice-input voice-prompt"
                    value={draft.value('polishSystemPrompt') ?? ''}
                    onChange={(event) =>
                      draft.setFields({
                        polishSystemPrompt: event.target.value,
                      })
                    }
                    maxLength={8000}
                    rows={4}
                    aria-describedby={describedBy}
                    placeholder="For example: Keep 'Odicto' and my name, Asha, exactly as written."
                  />
                </>
              )}
            />
          </Group>
        </section>
      )}
      {topic === 'live' && (
        <section className="voice-section" aria-labelledby="voice-topic-title">
          <Group>
            {settings && !liveKeySet && (
              <NeedsKey
                text={`Live needs your ${liveProvider === 'openai' ? 'OpenAI' : 'Gemini'} key.`}
                onOpenKeys={openKeys}
              />
            )}
            <Row
              title="Provider"
              asLabel
              hint={
                settings?.openaiKeySet
                  ? undefined
                  : 'Add an OpenAI key under API keys to use OpenAI Live.'
              }
              below={({ id, labelId }) => (
                <Select
                  id={id}
                  labelledBy={labelId}
                  groups={[
                    {
                      options: liveProviderOptions(
                        settings?.openaiKeySet ?? false,
                        liveProvider,
                      ),
                    },
                  ]}
                  value={liveProvider}
                  disabled={off}
                  onChange={(next) =>
                    draft.setFields({
                      liveProvider: next as VoiceSettings['liveProvider'],
                    })
                  }
                />
              )}
            />
            {liveProvider === 'openai' ? (
              <Row
                title="Model"
                info="Model access and quota depend on your OpenAI project."
                asLabel
                below={({ id, labelId, describedBy }) => (
                  <Select
                    id={id}
                    labelledBy={labelId}
                    describedBy={describedBy}
                    groups={[{ options: OPENAI_LIVE_MODELS }]}
                    value={
                      draft.value('openaiLiveModel') ?? 'gpt-live-transcribe'
                    }
                    disabled={off || !settings?.openaiKeySet}
                    onChange={(openaiLiveModel) =>
                      draft.setFields({ openaiLiveModel })
                    }
                  />
                )}
              />
            ) : (
              <Row
                title="Model"
                info="Gemini Live uses one transcription model. Access and quota depend on your Google project."
                asLabel
                below={({ id, labelId, describedBy }) => (
                  <Select
                    id={id}
                    labelledBy={labelId}
                    describedBy={describedBy}
                    groups={geminiLiveModelGroups(
                      liveModelSearch,
                      geminiLiveModel,
                    )}
                    value={geminiLiveModel}
                    valueLabel={geminiLiveModelLabel(geminiLiveModel)}
                    disabled={off}
                    onChange={(liveModel) => draft.setFields({ liveModel })}
                    search={{
                      value: liveModelSearch,
                      onChange: setLiveModelSearch,
                      label: 'Search Gemini Live models',
                      placeholder: 'Find a model',
                    }}
                  />
                )}
              />
            )}
          </Group>
        </section>
      )}
      {topic === 'keyboard' && (
        <section className="voice-section" aria-labelledby="voice-topic-title">
          <Group>
            <Row
              title="Touch feedback"
              secondary="How strongly keys and controls vibrate."
              below={({ describedBy }) => (
                <Segmented
                  label="Touch feedback strength"
                  describedBy={describedBy}
                  disabled={off}
                  value={settings?.hapticLevel ?? 2}
                  options={[
                    { value: 0, label: 'Off' },
                    { value: 1, label: 'Light' },
                    { value: 2, label: 'Medium' },
                    { value: 3, label: 'Strong' },
                  ]}
                  onChange={(hapticLevel) =>
                    void update({ hapticLevel }, { hapticAfterSave: true })
                  }
                />
              )}
            />
            <Row
              title="Key size"
              secondary="Height of the keys and the letters on them."
              below={({ describedBy }) => (
                <Segmented
                  label="Key size"
                  describedBy={describedBy}
                  disabled={off}
                  value={settings?.keySize ?? 'medium'}
                  options={[
                    { value: 'small', label: 'S', name: 'Small' },
                    { value: 'medium', label: 'M', name: 'Medium' },
                    { value: 'large', label: 'L', name: 'Large' },
                  ]}
                  onChange={(keySize) => void update({ keySize })}
                />
              )}
            />
            <Row
              title="Tap tolerance"
              secondary="How close to a key a tap must land."
              info={
                <>
                  Forgiving also counts taps in the gaps around a key. Precise
                  counts only taps on the key itself. The keys look the same
                  either way.
                  <br />
                  <br />
                  Using a screen protector on Samsung? Try Settings &gt; Display
                  &gt; Touch sensitivity, if available. Odicto does not change
                  this system setting.
                </>
              }
              below={({ describedBy }) => (
                <Segmented
                  label="Tap tolerance"
                  describedBy={describedBy}
                  disabled={off}
                  value={settings?.tapTolerance ?? 2}
                  options={[
                    { value: 0, label: 'Precise' },
                    { value: 1, label: 'Balanced' },
                    { value: 2, label: 'Forgiving' },
                  ]}
                  onChange={(tapTolerance) => void update({ tapTolerance })}
                />
              )}
            />
            <Row
              title="Key font"
              secondary="Typeface on the keys."
              info="System is the Android default. Instrument Sans is Odicto's own face."
              below={({ describedBy }) => (
                <Segmented
                  label="Key font"
                  describedBy={describedBy}
                  disabled={off}
                  value={settings?.keyFont ?? 'instrument'}
                  options={[
                    { value: 'system', label: 'System' },
                    { value: 'instrument', label: 'Instrument Sans' },
                  ]}
                  onChange={(keyFont) => void update({ keyFont })}
                />
              )}
            />
            <Row
              title="Autocorrect (English)"
              secondary="Fixes common typos on this device."
              info="Press Backspace after a correction to undo it. Suggestions appear with the keyboard expanded."
              trailing={({ describedBy }) => (
                <Switch
                  label="Autocorrect (English)"
                  describedBy={describedBy}
                  disabled={off}
                  checked={settings?.autocorrectEnabled ?? false}
                  onChange={(autocorrectEnabled) =>
                    void update({ autocorrectEnabled })
                  }
                />
              )}
            />
            <Row
              title="Glide typing"
              secondary="Swipe across letters to type words on this device."
              info="Runs completely on your phone using the bundled dictionary. Tap a suggestion to swap words, or press Backspace right after to delete the whole word. Disabled in password and identifier fields."
              trailing={({ describedBy }) => (
                <Switch
                  label="Glide typing"
                  describedBy={describedBy}
                  disabled={off}
                  checked={settings?.glideTypingEnabled ?? true}
                  onChange={(glideTypingEnabled) =>
                    void update({ glideTypingEnabled })
                  }
                />
              )}
            />
            <PersonalWordsView {...personalWords} disabled={off} />
            <Row
              title="Show text preview"
              secondary="Shows your words while you dictate."
              info="Shows the words near the microphone while you dictate. Turn it off for smaller controls. Your words still go to the text field and to History."
              trailing={({ describedBy }) => (
                <Switch
                  label="Show text preview"
                  describedBy={describedBy}
                  disabled={off}
                  checked={settings?.showTextPreview ?? true}
                  onChange={(showTextPreview) =>
                    void update({ showTextPreview })
                  }
                />
              )}
            />
          </Group>
        </section>
      )}
      {topic === 'app' && (
        <section className="voice-section" aria-labelledby="voice-topic-title">
          <Group>
            <Row
              title="Theme"
              info="The button at the top switches between light and dark. Choose System to follow your phone. The keyboard and the floating microphone follow this too."
              below={({ describedBy }) => (
                // The new theme grows from the segment that was tapped.
                <div
                  onClickCapture={(event) => {
                    const rect = (event.target as Element)
                      .closest('button')
                      ?.getBoundingClientRect();
                    if (rect)
                      themeOrigin.current = {
                        x: rect.left + rect.width / 2,
                        y: rect.top + rect.height / 2,
                      };
                  }}
                >
                  <Segmented
                    label="Theme"
                    describedBy={describedBy}
                    value={appearance}
                    options={[
                      { value: 'system', label: 'System' },
                      { value: 'light', label: 'Light' },
                      { value: 'dark', label: 'Dark' },
                    ]}
                    onChange={(value) =>
                      onSetAppearance(value, themeOrigin.current)
                    }
                  />
                </div>
              )}
            />
          </Group>
          {updateStatus && (
            <Group>
              <Row
                title="Check for updates"
                secondary={updateSettingLine(updateStatus.enabled)}
                info="Asks GitHub for the newest Odicto release number and shows a Download button here and on Home if there is one. Nothing about you or your phone is sent. Nothing is downloaded or installed until you tap Download, and Android does the install."
                trailing={({ describedBy }) => (
                  <Switch
                    label="Check for updates"
                    describedBy={describedBy}
                    checked={updateStatus.enabled}
                    onChange={onSetUpdateEnabled}
                  />
                )}
              />
              <Row
                title="Check now"
                secondary={checkResultLine(
                  updateStatus,
                  now,
                  formatRelativeTime,
                )}
                trailing={() => (
                  <button
                    type="button"
                    className="voice-link"
                    disabled={checkingUpdate || !updateStatus.enabled}
                    onClick={onCheckUpdate}
                  >
                    {checkingUpdate ? 'Checking…' : 'Check'}
                  </button>
                )}
              />
              <UpdateOfferRow
                status={updateStatus}
                onDownload={onDownloadUpdate}
              />
              {updateStatus.current && (
                <Row title="Version" secondary={updateStatus.current} />
              )}
            </Group>
          )}
        </section>
      )}
      {topic === 'setup' && (
        <AndroidOnboarding
          status={status}
          onRefresh={onRefreshStatus}
          heading={false}
        />
      )}
    </div>
  );
}
