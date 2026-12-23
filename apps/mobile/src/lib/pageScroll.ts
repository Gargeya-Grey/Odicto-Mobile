export type ScrollTarget = {
  readonly scrollY: number;
  /** The visible part of the page. With the keyboard open it slides over a page that does not scroll itself. */
  readonly visualViewport?:
    (EventTarget & { readonly offsetTop: number }) | null;
  addEventListener(
    type: 'scroll',
    listener: () => void,
    options: AddEventListenerOptions,
  ): void;
  removeEventListener(type: 'scroll', listener: () => void): void;
};

/**
 * Calls back whenever the page moves away from the top or back to it, and once at the start.
 * The status-bar scrim shows only while scrolled (voice.css). This replaces a CSS
 * scroll-driven animation: Android WebView stalls a touch fling while a scroll timeline runs, so
 * the page froze mid-fling and then jumped. Returns the unsubscribe.
 */
export function watchPageScrolled(
  callback: (scrolled: boolean) => void,
  target: ScrollTarget = window,
): () => void {
  const view = target.visualViewport;
  let scrolled: boolean | undefined;
  const check = () => {
    const next = target.scrollY > 0 || (view?.offsetTop ?? 0) > 0;
    if (next === scrolled) return;
    scrolled = next;
    callback(next);
  };
  check();
  target.addEventListener('scroll', check, { passive: true });
  view?.addEventListener('scroll', check);
  view?.addEventListener('resize', check);
  return () => {
    target.removeEventListener('scroll', check);
    view?.removeEventListener('scroll', check);
    view?.removeEventListener('resize', check);
  };
}
