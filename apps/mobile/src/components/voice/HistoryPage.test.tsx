import type { ComponentProps } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import type { HistoryItem } from '../../native/voice';
import { HistoryView } from './HistoryPage';

const noop = () => undefined;
const entry = (id: string, outcome = 'confirmed'): HistoryItem => ({
  id,
  text: `Invented note ${id}`,
  outcome,
  createdAt: 1_000,
});
const render = (props: Partial<ComponentProps<typeof HistoryView>> = {}) =>
  renderToStaticMarkup(
    <HistoryView
      history={{ entries: [entry('one'), entry('two')], failed: false }}
      now={2_000}
      query=""
      editing={false}
      confirming={false}
      copiedId={null}
      announcement=""
      onQuery={noop}
      onEdit={noop}
      onDelete={noop}
      onAskClear={noop}
      onCancelClear={noop}
      onClear={noop}
      onCopy={noop}
      onRetry={noop}
      onGoHome={noop}
      {...props}
    />,
  );

describe('History', () => {
  it('has a title, where it is stored, and Edit', () => {
    const html = render();
    expect(html).toContain('<h1>History</h1>');
    expect(html).toContain('Stored only on this phone.');
    expect(html).toMatch(/>Edit<\/button>/);
    expect(html).toContain('placeholder="Search dictations"');
    expect(html.match(/aria-label="Copy dictation"/g)).toHaveLength(2);
    expect(html).not.toMatch(
      /30 of 30|30 recordings|recording|transcript|On-device only/i,
    );
  });

  it('counts matches only while searching', () => {
    expect(render()).not.toContain('match');
    expect(render({ query: 'note' })).toContain(
      '<span class="voice-num">2</span> matches',
    );
  });

  it('badges only what did not go in', () => {
    const html = render({
      history: {
        entries: [
          entry('a', 'confirmed'),
          entry('b', 'accepted_unverified'),
          entry('c', 'incomplete'),
          entry('d', 'rejected_stale'),
          entry('e', 'typing_stopped'),
        ],
        failed: false,
      },
    });
    expect(html.match(/class="voice-badge"/g)).toHaveLength(3);
    expect(html).toContain('data-outcome="incomplete">Incomplete<');
    expect(html).toContain('data-outcome="rejected_stale">Not inserted<');
    // Live had put a part of it in the field.
    expect(html).toContain('data-outcome="typing_stopped">Typing stopped<');
    expect(html).not.toContain('Saved');
  });

  it('swaps copy for delete in edit mode, and offers Delete all', () => {
    const html = render({ editing: true });
    expect(html).toMatch(/>Done<\/button>/);
    expect(html).not.toContain('aria-label="Copy dictation"');
    expect(html.match(/aria-label="Delete dictation, /g)).toHaveLength(2);
    expect(html).toMatch(/>Delete all<\/button>/);
  });

  it('asks in place before deleting everything', () => {
    const html = render({ editing: true, confirming: true });
    expect(html).toContain('Delete all dictations from this phone?');
    expect(html).toMatch(/data-tone="danger"[^>]*>Delete all<\/button>/);
    expect(html).toMatch(/>Cancel<\/button>/);
  });

  it('announces a delete politely, on every state of the page', () => {
    for (const entries of [null, [], [entry('a')]])
      expect(
        render({
          history: { entries, failed: false },
          announcement: 'Deleted',
        }),
      ).toMatch(/role="status">Deleted</);
  });

  it('says it is empty only after a read that worked', () => {
    const empty = render({ history: { entries: [], failed: false } });
    expect(empty).toContain('No dictations yet');
    expect(empty).toContain(
      'What you dictate appears here, on this phone only.',
    );
    expect(empty).not.toContain('>Edit</button>');
    for (const entries of [null, []]) {
      const failed = render({ history: { entries, failed: true } });
      expect(failed).toContain('Could not load your dictations.');
      expect(failed).toContain('>Try again</button>');
      expect(failed).not.toContain('No dictations yet');
      expect(failed).not.toContain('>Edit</button>');
    }
  });

  it('keeps an older list on screen when a later read fails', () => {
    const html = render({
      history: { entries: [entry('one')], failed: true },
    });
    expect(html).toContain('Invented note one');
    expect(html).toContain('Could not load your dictations.');
    expect(html).toContain('>Try again</button>');
  });
});
