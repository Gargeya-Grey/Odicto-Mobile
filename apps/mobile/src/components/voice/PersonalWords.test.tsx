import type { ComponentProps } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { PERSONAL_WORDS_LINE, PersonalWordsView } from './PersonalWords';

const noop = () => undefined;
const props = (
  overrides: Partial<ComponentProps<typeof PersonalWordsView>> = {},
): ComponentProps<typeof PersonalWordsView> => ({
  status: 'ready',
  words: [],
  input: '',
  error: '',
  confirming: false,
  busy: false,
  disabled: false,
  onInput: noop,
  onAdd: noop,
  onRemove: noop,
  onAskClear: noop,
  onCancelClear: noop,
  onClear: noop,
  onRetry: noop,
  ...overrides,
});
const render = (
  overrides?: Partial<ComponentProps<typeof PersonalWordsView>>,
) =>
  renderToStaticMarkup(
    <ul>
      <PersonalWordsView {...props(overrides)} />
    </ul>,
  );

describe('PersonalWordsView', () => {
  it('explains where the words come from and that they stay local', () => {
    const html = render();
    expect(html).toContain('Learned words');
    expect(html).toContain(PERSONAL_WORDS_LINE);
    expect(html).toContain('Stored only on this device.');
  });

  it('shows a mono count, a remove button per word, and Clear all', () => {
    const html = render({ words: ['accha', 'Gargeya', 'Odicto'] });
    expect(html).toContain('<span class="voice-mono">3</span> saved');
    expect(html).toContain('aria-label="Remove accha"');
    expect(html).toContain('aria-label="Remove Gargeya"');
    expect(html).toContain('aria-label="Remove Odicto"');
    expect(html).toContain('Clear all');
    expect(html).not.toContain('Remove all');
  });

  it('asks before clearing every word', () => {
    const html = render({ words: ['accha', 'Odicto'], confirming: true });
    expect(html).toContain('Confirm clearing learned words');
    expect(html).toContain('<span class="voice-mono">2</span> words?');
    expect(html).toContain('Remove all');
    expect(html).toContain('Cancel');
  });

  it('shows the empty state with no count and no Clear all', () => {
    const html = render();
    expect(html).toContain('No learned words yet.');
    expect(html).not.toContain(' saved</span>');
    expect(html).not.toContain('Clear all');
  });

  it('keeps Add locked until there is text, and shows an inline error', () => {
    expect(render()).toMatch(/<button[^>]*disabled=""[^>]*>Add<\/button>/);
    const html = render({
      input: 'New York',
      error: 'Add one word at a time.',
    });
    expect(html).not.toMatch(/<button[^>]*disabled=""[^>]*>Add<\/button>/);
    expect(html).toContain('aria-invalid="true"');
    expect(html).toContain('Add one word at a time.');
  });

  it('says what to do when the native build lacks the dictionary', () => {
    const html = render({ status: 'unavailable' });
    expect(html).toContain('Update Odicto');
    expect(html).not.toContain('<input');
  });

  it('offers a retry when loading fails', () => {
    const html = render({ status: 'error' });
    expect(html).toContain('role="alert"');
    expect(html).toContain('Retry');
  });

  it('marks the first load as busy', () => {
    expect(render({ status: 'loading' })).toContain('aria-busy="true"');
  });
});
