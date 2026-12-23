import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { AppHeader } from './AppHeader';

const noop = () => undefined;
const header = (page: 'home' | 'history' | 'settings', topic = false) =>
  renderToStaticMarkup(
    <AppHeader
      page={page}
      topic={topic ? 'keys' : null}
      theme="dark"
      onBack={noop}
      onToggleTheme={noop}
    />,
  );

describe('AppHeader', () => {
  it('shows the wordmark on Home, History and the Settings list', () => {
    expect(header('home')).toContain('<h1 class="voice-brand">');
    for (const page of ['history', 'settings'] as const) {
      expect(header(page)).toContain('class="voice-brand" data-size="small"');
      expect(header(page)).not.toContain('voice-back');
    }
  });

  it('shows the way back in place of the wordmark inside a topic', () => {
    const html = header('settings', true);
    expect(html).toContain('class="voice-back"');
    expect(html).toContain('Settings</button>');
    expect(html).not.toContain('voice-brand');
    expect(html).toContain('voice-theme-toggle');
  });
});
