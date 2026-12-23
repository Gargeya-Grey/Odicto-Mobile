/** Do one Android setup step, then read the status again, whether or not it worked. */
export function runSetupStep(
  step: () => Promise<void>,
  refresh: () => Promise<void> | void,
): void {
  void step()
    .catch(() => undefined)
    .then(refresh);
}
