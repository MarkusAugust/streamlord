import { diagnose, type DriftFacts, type Issue, type Marked } from "./analysis.ts";

/**
 * What the analysis finds in the documents the editor has open, each known by `key`. One the
 * analysis throws on has no diagnostics and a line in the log, written once until the document has
 * been read again: the throw must not reach the loop that reads the others.
 */
export class Lint {
  private readonly failing = new Set<string>();

  constructor(private readonly log: (line: string) => void) {}

  /** The issues of the document `key`, whose language id `language` names the template engine that writes into it, or else its name does. `withoutStreamlord` and `marked` are what the index says of the workspace. */
  issues(key: string, text: string, kotlin: boolean, prefix: string, constants: string[], defined: string[] | null, others: DriftFacts[] | null, language?: string, withoutStreamlord = false, marked?: Marked): Issue[] {
    try {
      const found = diagnose(text, kotlin, prefix, constants, defined, others, language ?? null, key, withoutStreamlord, marked);
      this.failing.delete(key);
      return found;
    } catch (e) {
      if (!this.failing.has(key)) this.log(`No diagnostics for ${key}: the analysis failed on it (${e instanceof Error ? `${e.name}: ${e.message}` : String(e)}).`);
      this.failing.add(key);
      return [];
    }
  }
}
