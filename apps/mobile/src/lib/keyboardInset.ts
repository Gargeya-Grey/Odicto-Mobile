type KeyboardPage = {
  readonly innerHeight: number;
  readonly visualViewport:
    | (EventTarget & { readonly height: number; readonly offsetTop: number })
    | null;
};
type StyledRoot = {
  style: { setProperty(name: string, value: string): void };
};

/**
 * Keeps `--v-keyboard` at the height of the page that the phone's keyboard hides, so that a bar at the bottom can sit
 * above the keys, and `--v-view-top` at how far the page slid up meanwhile, for the shade under the clock (voice.css).
 * From Android 15 the page keeps its full height behind the keyboard, and only its visible part gets smaller. Before
 * that the page itself gets smaller, and both stay zero. `onResize` tells when the keyboard came, went or changed its
 * height. Returns the unsubscribe.
 */
export function followKeyboard(
  page: KeyboardPage,
  root: StyledRoot,
  onResize: () => void,
): () => void {
  const view = page.visualViewport;
  if (!view) return () => undefined;
  const measure = () => {
    const hidden = page.innerHeight - view.height - view.offsetTop;
    root.style.setProperty('--v-keyboard', `${Math.max(0, hidden)}px`);
    root.style.setProperty('--v-view-top', `${view.offsetTop}px`);
  };
  const resized = () => {
    measure();
    onResize();
  };
  measure();
  view.addEventListener('resize', resized);
  view.addEventListener('scroll', measure);
  return () => {
    view.removeEventListener('resize', resized);
    view.removeEventListener('scroll', measure);
  };
}
