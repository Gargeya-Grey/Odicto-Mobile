import type { SettingsTopic, Page } from '../../lib/settingsTopics';
import type { Point, Theme } from '../../lib/theme';
import { ArrowLeft } from './icons';
import { ThemeToggle } from './ThemeToggle';

/**
 * The top bar: the wordmark, or inside a Settings topic the way back, and the
 * theme button.
 */
export function AppHeader({
  page,
  topic,
  theme,
  onBack,
  onToggleTheme,
}: {
  page: Page;
  topic: SettingsTopic | null;
  theme: Theme;
  onBack: () => void;
  onToggleTheme: (origin: Point) => void;
}) {
  // Home's wordmark is its heading; other pages have a title of their own.
  const Brand = page === 'home' ? 'h1' : 'p';
  return (
    <header className="voice-header">
      {page === 'settings' && topic ? (
        <button type="button" className="voice-back" onClick={onBack}>
          <ArrowLeft size={16} />
          Settings
        </button>
      ) : (
        <Brand
          className="voice-brand"
          data-size={page === 'home' ? undefined : 'small'}
        >
          <span className="voice-brand-mark" aria-hidden="true" />
          odicto
          <span className="voice-brand-dot">.</span>
        </Brand>
      )}
      <ThemeToggle theme={theme} onToggle={onToggleTheme} />
    </header>
  );
}
