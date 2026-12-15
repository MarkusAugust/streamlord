/**
 * Work put off until its key has been left alone for a while: a document is read again when the
 * typing stops, and not at all once it is closed.
 */
export class Later {
  private readonly timers = new Map<string, NodeJS.Timeout>();

  constructor(private readonly ms: number) {}

  /** Runs `work` after the wait, in place of what was asked for `key` before. */
  request(key: string, work: () => void): void {
    this.drop(key);
    this.timers.set(
      key,
      setTimeout(() => {
        this.timers.delete(key);
        work();
      }, this.ms),
    );
  }

  /** Forgets what was asked for `key`. */
  drop(key: string): void {
    clearTimeout(this.timers.get(key));
    this.timers.delete(key);
  }

  dispose(): void {
    for (const key of [...this.timers.keys()]) this.drop(key);
  }
}
