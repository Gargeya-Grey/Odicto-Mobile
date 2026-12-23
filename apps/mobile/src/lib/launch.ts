/**
 * True once the first real Home content can be drawn: the settings and the
 * setup status are each known, or their read failed, and so is the stored
 * answer about a new version. The launch screen waits for this.
 */
export function homeContentReady({
  settings,
  settingsFailed,
  status,
  statusFailed,
  statusExpected,
  updateKnown,
}: {
  settings: object | null;
  settingsFailed: boolean;
  status: object | null;
  statusFailed: boolean;
  /** False where there is no Android setup to read. */
  statusExpected: boolean;
  /** The update card sits above everything else: shown later, it would push the page down. */
  updateKnown: boolean;
}): boolean {
  return (
    updateKnown &&
    (settings !== null || settingsFailed) &&
    (!statusExpected || status !== null || statusFailed)
  );
}

type Frames = {
  requestAnimationFrame(run: () => void): number;
  cancelAnimationFrame(id: number): void;
};

/** Runs once what was just committed has been painted: two frames on. Returns the cancel. */
export function afterPaint(
  run: () => void,
  frames: Frames = window,
): () => void {
  let id = frames.requestAnimationFrame(() => {
    id = frames.requestAnimationFrame(run);
  });
  return () => frames.cancelAnimationFrame(id);
}
