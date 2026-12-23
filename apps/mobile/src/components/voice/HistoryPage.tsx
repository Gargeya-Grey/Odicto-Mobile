import { useId, useMemo, useRef, useState } from 'react';
import type { HistoryItem } from '../../native/voice';
import type { HistoryList } from '../../lib/historyList';
import { filterHistory } from '../../lib/historySearch';
import { plural } from '../../lib/textStats';
import { ConfirmInPlace, Group } from './controls';
import {
  HistoryEntry,
  SkeletonEntry,
  useCopyFeedback,
  useNow,
} from './HistoryEntry';
import { Search, X } from './icons';

const FAILED = 'Could not load your dictations.';

/** The History page as it is now. Its state lives in `HistoryPage`. */
export function HistoryView({
  history,
  now,
  query,
  editing,
  confirming,
  copiedId,
  announcement,
  onQuery,
  onEdit,
  onDelete,
  onAskClear,
  onCancelClear,
  onClear,
  onCopy,
  onRetry,
  onGoHome,
}: {
  history: HistoryList;
  now: number;
  query: string;
  editing: boolean;
  confirming: boolean;
  copiedId: string | null;
  /** Said politely to a screen reader, such as "Deleted". */
  announcement: string;
  onQuery: (query: string) => void;
  onEdit: () => void;
  onDelete: (item: HistoryItem) => void;
  onAskClear: () => void;
  onCancelClear: () => void;
  onClear: () => void;
  onCopy: (item: HistoryItem) => void;
  onRetry: () => void;
  onGoHome: () => void;
}) {
  const { entries, failed } = history;
  const field = useRef<HTMLInputElement>(null);
  const countId = useId();
  const shown = useMemo(
    () => (entries ? filterHistory(entries, query) : []),
    [entries, query],
  );
  const searching = query.trim() !== '';
  const clearSearch = () => {
    onQuery('');
    field.current?.focus();
  };
  const retry = (
    <button type="button" className="voice-link" onClick={onRetry}>
      Try again
    </button>
  );

  const list = () => {
    if (failed && !entries?.length)
      return (
        <section className="voice-group voice-empty">
          <p role="alert">{FAILED}</p>
          {retry}
        </section>
      );
    if (!entries)
      return (
        <Group>
          <SkeletonEntry />
          <SkeletonEntry />
          <SkeletonEntry />
        </Group>
      );
    if (entries.length === 0)
      return (
        <section className="voice-group voice-empty">
          <h2>No dictations yet</h2>
          <p>What you dictate appears here, on this phone only.</p>
          <button type="button" className="voice-link" onClick={onGoHome}>
            Back to home
          </button>
        </section>
      );
    return (
      <>
        {failed && (
          <div className="voice-retry voice-history-failed">
            <p className="voice-row-note" role="alert">
              {FAILED}
            </p>
            {retry}
          </div>
        )}
        <div className="voice-search" role="search">
          <Search size={18} />
          <input
            ref={field}
            type="search"
            className="voice-input voice-search-input"
            value={query}
            onChange={(event) => onQuery(event.target.value)}
            placeholder="Search dictations"
            aria-label="Search dictations"
            aria-describedby={searching ? countId : undefined}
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
              onClick={clearSearch}
            >
              <X size={18} />
            </button>
          )}
        </div>
        {searching && (
          <p className="voice-search-count" id={countId}>
            <span className="voice-num">{shown.length}</span>{' '}
            {plural(shown.length, 'match', 'matches')}
          </p>
        )}
        {editing && (
          <div className="voice-history-clear">
            {confirming ? (
              <ConfirmInPlace
                label="Confirm deleting all dictations"
                question="Delete all dictations from this phone?"
                action="Delete all"
                onConfirm={onClear}
                onCancel={onCancelClear}
              />
            ) : (
              <button
                type="button"
                className="voice-link"
                data-tone="danger"
                onClick={onAskClear}
              >
                Delete all
              </button>
            )}
          </div>
        )}
        {shown.length === 0 ? (
          <section
            className="voice-group voice-empty voice-history-list"
            aria-live="polite"
          >
            <h2>No matching dictations</h2>
            <p>Try a different word. Search covers the text of each entry.</p>
            <button type="button" className="voice-link" onClick={clearSearch}>
              Clear search
            </button>
          </section>
        ) : (
          <div className="voice-history-list">
            <Group>
              {shown.map((item) => (
                <HistoryEntry
                  key={item.id}
                  item={item}
                  now={now}
                  copied={copiedId === item.id}
                  onCopy={onCopy}
                  onDelete={editing ? onDelete : undefined}
                  lines={4}
                  expandable
                />
              ))}
            </Group>
          </div>
        )}
      </>
    );
  };

  return (
    <>
      <div className="voice-page-title">
        <div className="voice-topic-headline">
          <h1>History</h1>
          {Boolean(entries?.length) && (
            <button type="button" className="voice-link" onClick={onEdit}>
              {editing ? 'Done' : 'Edit'}
            </button>
          )}
        </div>
        <p>Stored only on this phone.</p>
      </div>
      {/* Stays through every state of the list, so what it says is heard. */}
      <span className="voice-sr" role="status">
        {announcement}
      </span>
      {list()}
    </>
  );
}

export function HistoryPage({
  history,
  onRetry,
  onDelete,
  onClear,
  onCopied,
  onCopyFailed,
  onGoHome,
}: {
  history: HistoryList;
  onRetry: () => void;
  /** Resolves false when the phone could not delete; the row is then back. */
  onDelete: (id: string) => Promise<boolean>;
  onClear: () => Promise<boolean>;
  onCopied: () => void;
  onCopyFailed: () => void;
  onGoHome: () => void;
}) {
  const now = useNow();
  const { copiedId, copy } = useCopyFeedback(onCopied, onCopyFailed);
  // The query stays in memory on this page; the search never leaves the device.
  const [query, setQuery] = useState('');
  const [editing, setEditing] = useState(false);
  const [confirming, setConfirming] = useState(false);
  const [announcement, setAnnouncement] = useState('');
  // Nothing left to edit or search: the next dictation starts from a plain list.
  if (!history.entries?.length && (editing || confirming || query)) {
    setEditing(false);
    setConfirming(false);
    setQuery('');
  }

  const erase = async (run: () => Promise<boolean>) => {
    setAnnouncement('');
    if (await run()) setAnnouncement('Deleted');
  };

  return (
    <HistoryView
      history={history}
      now={now}
      query={query}
      editing={editing}
      confirming={confirming}
      copiedId={copiedId}
      announcement={announcement}
      onQuery={setQuery}
      onEdit={() => {
        setEditing((value) => !value);
        setConfirming(false);
      }}
      onDelete={(item) => void erase(() => onDelete(item.id))}
      onAskClear={() => setConfirming(true)}
      onCancelClear={() => setConfirming(false)}
      onClear={() => {
        setConfirming(false);
        void erase(onClear);
      }}
      onCopy={copy}
      onRetry={onRetry}
      onGoHome={onGoHome}
    />
  );
}
