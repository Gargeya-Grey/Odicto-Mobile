import { useId, useMemo, useRef, useState } from 'react';
import type { HistoryItem } from '../../native/voice';
import { filterHistory, HISTORY_LIMIT } from '../../lib/historySearch';
import { plural } from '../../lib/textStats';
import { Group } from './controls';
import { HistoryEntry, useCopyFeedback, useNow } from './HistoryEntry';
import { Search, X } from './icons';

export function HistoryPage({
  entries,
  onCopyFailed,
  onCopied,
  onGoHome,
}: {
  entries: HistoryItem[] | null;
  onCopyFailed: () => void;
  onCopied: () => void;
  onGoHome: () => void;
}) {
  const now = useNow();
  const { copiedId, copy } = useCopyFeedback(onCopied, onCopyFailed);
  // The query stays in memory on this page; the search never leaves the device.
  const [query, setQuery] = useState('');
  const field = useRef<HTMLInputElement>(null);
  const countId = useId();
  const shown = useMemo(
    () => (entries ? filterHistory(entries, query) : []),
    [entries, query],
  );

  if (entries === null) return <div aria-busy="true" />;
  if (entries.length === 0) {
    return (
      <section className="voice-group voice-empty">
        <h2>No dictations yet</h2>
        <p>
          Your latest {HISTORY_LIMIT} recordings appear here, on this device
          only. Copy a result whenever you need it.
        </p>
        <button type="button" className="voice-link" onClick={onGoHome}>
          Back to home
        </button>
      </section>
    );
  }
  const searching = query.trim() !== '';
  return (
    <>
      <div className="voice-search" role="search">
        <Search size={18} />
        <input
          ref={field}
          type="search"
          className="voice-input voice-search-input"
          value={query}
          onChange={(event) => setQuery(event.target.value)}
          placeholder="Search local dictations…"
          aria-label="Search local dictations"
          aria-describedby={countId}
          autoComplete="off"
          autoCapitalize="none"
          spellCheck={false}
          enterKeyHint="search"
        />
        {query && (
          <button
            type="button"
            className="voice-icon-btn voice-search-clear"
            aria-label="Clear search"
            onClick={() => {
              setQuery('');
              field.current?.focus();
            }}
          >
            <X size={18} />
          </button>
        )}
      </div>
      <p className="voice-search-count" id={countId}>
        {searching ? (
          <>
            <span className="voice-mono">{shown.length}</span>{' '}
            {plural(shown.length, 'match', 'matches')} in{' '}
            <span className="voice-mono">{entries.length}</span>
          </>
        ) : (
          <>
            <span className="voice-mono">{entries.length}</span> of{' '}
            <span className="voice-mono">{HISTORY_LIMIT}</span>
          </>
        )}
        {' · On-device only'}
      </p>
      {shown.length === 0 ? (
        <section className="voice-group voice-empty" aria-live="polite">
          <h2>No matching dictations</h2>
          <p>Try a different word. Search covers the text of each entry.</p>
          <button
            type="button"
            className="voice-link"
            onClick={() => {
              setQuery('');
              field.current?.focus();
            }}
          >
            Clear search
          </button>
        </section>
      ) : (
        <Group>
          {shown.map((item) => (
            <HistoryEntry
              key={item.id}
              item={item}
              now={now}
              copied={copiedId === item.id}
              onCopy={copy}
              lines={4}
              expandable
            />
          ))}
        </Group>
      )}
    </>
  );
}
