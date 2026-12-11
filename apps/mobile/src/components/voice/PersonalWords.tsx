import {
  useCallback,
  useEffect,
  useId,
  useRef,
  useState,
  type ComponentProps,
} from 'react';
import {
  callPersonalWords,
  checkPersonalWord,
  MAX_PERSONAL_WORD,
  type WordsOutcome,
} from '../../lib/personalWords';
import { plural } from '../../lib/textStats';
import { voice } from '../../native/voice';
import { Chip, Row } from './controls';
import { tap } from './useVoiceSettings';

export type PersonalWordsStatus = 'loading' | 'ready' | 'unavailable' | 'error';

export const PERSONAL_WORDS_LINE =
  'Words saved from + Word on the keyboard. Protected from autocorrect and prioritized for glide typing. Stored only on this device.';

/** The "Learned words" row: what is saved, and the controls to change it. No state of its own. */
export function PersonalWordsView({
  status,
  words,
  input,
  error,
  confirming,
  busy,
  disabled,
  onInput,
  onAdd,
  onRemove,
  onAskClear,
  onCancelClear,
  onClear,
  onRetry,
}: {
  status: PersonalWordsStatus;
  words: readonly string[];
  input: string;
  error: string;
  confirming: boolean;
  busy: boolean;
  disabled: boolean;
  onInput: (text: string) => void;
  onAdd: () => void;
  onRemove: (word: string) => void;
  onAskClear: () => void;
  onCancelClear: () => void;
  onClear: () => void;
  onRetry: () => void;
}) {
  const errorId = useId();
  const field = useRef<HTMLInputElement>(null);
  const composing = useRef(false);
  const locked = disabled || busy;
  return (
    <Row
      title="Learned words"
      asLabel={status === 'ready'}
      badge={
        status === 'ready' && words.length > 0 ? (
          <Chip>
            <span className="voice-mono">{words.length}</span> saved
          </Chip>
        ) : undefined
      }
      secondary={PERSONAL_WORDS_LINE}
      below={({ id, describedBy }) => {
        if (status === 'loading')
          return (
            <p className="voice-row-note" aria-busy="true">
              Loading saved words…
            </p>
          );
        if (status === 'unavailable')
          return (
            <p className="voice-row-note">
              Update Odicto to see and edit learned words here. + Word on the
              keyboard still saves them.
            </p>
          );
        if (status === 'error')
          return (
            <div className="voice-words-line">
              <p className="voice-row-note voice-words-failed" role="alert">
                Could not load learned words.
              </p>
              <button type="button" className="voice-link" onClick={onRetry}>
                Retry
              </button>
            </div>
          );
        return (
          <div className="voice-words">
            {words.length > 0 ? (
              <ul className="voice-vocabulary-tags" aria-label="Learned words">
                {words.map((word) => (
                  <li className="voice-vocabulary-tag" key={word}>
                    <span dir="auto">{word}</span>
                    <button
                      type="button"
                      disabled={locked}
                      aria-label={`Remove ${word}`}
                      onClick={() => {
                        onRemove(word);
                        field.current?.focus();
                      }}
                    >
                      <span aria-hidden="true">×</span>
                    </button>
                  </li>
                ))}
              </ul>
            ) : (
              <p className="voice-row-note voice-words-empty">
                No learned words yet. Tap + Word on the keyboard, or add one
                here.
              </p>
            )}
            <div className="voice-words-add">
              <input
                ref={field}
                id={id}
                className="voice-input"
                value={input}
                disabled={locked}
                maxLength={MAX_PERSONAL_WORD * 2}
                placeholder="Add a name or term"
                aria-describedby={
                  [describedBy, error ? errorId : '']
                    .filter(Boolean)
                    .join(' ') || undefined
                }
                aria-invalid={error ? true : undefined}
                autoCapitalize="none"
                autoComplete="off"
                spellCheck={false}
                enterKeyHint="done"
                onChange={(event) => onInput(event.target.value)}
                onCompositionStart={() => {
                  composing.current = true;
                }}
                onCompositionEnd={() => {
                  composing.current = false;
                }}
                onKeyDown={(event) => {
                  if (
                    composing.current ||
                    event.nativeEvent.isComposing ||
                    event.keyCode === 229
                  )
                    return;
                  if (event.key === 'Enter') {
                    event.preventDefault();
                    onAdd();
                  }
                }}
              />
              <button
                type="button"
                className="voice-btn voice-btn-secondary"
                disabled={locked || !input.trim()}
                onClick={() => {
                  onAdd();
                  field.current?.focus();
                }}
              >
                Add
              </button>
            </div>
            <p
              className="voice-vocabulary-error"
              id={errorId}
              role="status"
              aria-live="polite"
            >
              {error}
            </p>
            {words.length > 0 &&
              (confirming ? (
                <div
                  className="voice-words-confirm"
                  role="group"
                  aria-label="Confirm clearing learned words"
                >
                  <p>
                    Remove all{' '}
                    <span className="voice-mono">{words.length}</span>{' '}
                    {plural(words.length, 'word')}?
                  </p>
                  <button
                    type="button"
                    className="voice-link"
                    data-tone="danger"
                    disabled={locked}
                    onClick={onClear}
                  >
                    Remove all
                  </button>
                  <button
                    type="button"
                    className="voice-link"
                    disabled={busy}
                    onClick={onCancelClear}
                  >
                    Cancel
                  </button>
                </div>
              ) : (
                <button
                  type="button"
                  className="voice-link voice-vocabulary-clear"
                  disabled={locked}
                  onClick={onAskClear}
                >
                  Clear all
                </button>
              ))}
          </div>
        );
      }}
    />
  );
}

/**
 * The keyboard's personal dictionary. Reads it when Settings opens; every
 * change goes straight to the device and comes back as the new list.
 *
 * Settings owns this state, not the Keyboard topic: a typed word, a request
 * under way and its error outlive a visit to the list of topics.
 */
export function usePersonalWords(): Omit<
  ComponentProps<typeof PersonalWordsView>,
  'disabled'
> {
  const [status, setStatus] = useState<PersonalWordsStatus>('loading');
  const [words, setWords] = useState<string[]>([]);
  const [input, setInput] = useState('');
  const [error, setError] = useState('');
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);
  const request = useRef(0);

  /** Applies a result only if no newer call started; returns whether it was ok. */
  const settle = useCallback(
    (mine: number, outcome: WordsOutcome, failure: string) => {
      if (mine !== request.current) return false;
      setBusy(false);
      if (outcome.kind === 'ok') {
        setWords(outcome.words);
        setStatus('ready');
        return true;
      }
      if (outcome.kind === 'unavailable') setStatus('unavailable');
      else setError(failure);
      return false;
    },
    [],
  );

  const load = useCallback(async () => {
    const mine = ++request.current;
    setStatus('loading');
    const outcome = await callPersonalWords(voice, {
      method: 'personalWords',
    });
    if (mine !== request.current) return;
    if (outcome.kind === 'error') setStatus('error');
    else settle(mine, outcome, '');
  }, [settle]);

  useEffect(() => {
    void load();
    return () => {
      request.current += 1;
    };
  }, [load]);

  const add = async () => {
    const check = checkPersonalWord(input, words);
    if ('error' in check) {
      setError(check.error);
      return;
    }
    const mine = ++request.current;
    setBusy(true);
    setError('');
    const outcome = await callPersonalWords(voice, {
      method: 'addPersonalWord',
      word: check.word,
    });
    if (settle(mine, outcome, 'Could not save the word. Try again.')) {
      setInput('');
      tap();
    }
  };

  const remove = async (word: string) => {
    const mine = ++request.current;
    setBusy(true);
    setError('');
    const outcome = await callPersonalWords(voice, {
      method: 'removePersonalWord',
      word,
    });
    if (settle(mine, outcome, `Could not remove ${word}. Try again.`)) tap();
  };

  const clear = async () => {
    const mine = ++request.current;
    setBusy(true);
    setError('');
    const outcome = await callPersonalWords(voice, {
      method: 'clearPersonalWords',
    });
    if (settle(mine, outcome, 'Could not clear learned words. Try again.')) {
      setConfirming(false);
      tap();
    }
  };

  return {
    status,
    words,
    input,
    error,
    confirming,
    busy,
    onInput: (text) => {
      setInput(text);
      if (error) setError('');
    },
    onAdd: () => void add(),
    onRemove: (word) => void remove(word),
    onAskClear: () => setConfirming(true),
    onCancelClear: () => setConfirming(false),
    onClear: () => void clear(),
    onRetry: () => void load(),
  };
}
