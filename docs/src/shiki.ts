/**
 * The Datastar grammars and the colours they are painted with.
 *
 * Extracted from astro.config.ts so the landing page can highlight its example with the
 * same rules as every markdown fence. One definition, two callers.
 */
import type { ShikiTransformer, ThemeRegistration } from "shiki"
import catppuccinLatte from "shiki/themes/catppuccin-latte.mjs"
import catppuccinMocha from "shiki/themes/catppuccin-mocha.mjs"

import {
  DARK_RULES,
  LIGHT_RULES,
  type Rule,
} from "../../editors/vscode/src/palette.ts"
import datastarExpression from "../../editors/vscode/syntaxes/datastar-expression.tmLanguage.json"
import htmlInjection from "../../editors/vscode/syntaxes/html-injection.tmLanguage.json"
import kotlinInjection from "../../editors/vscode/syntaxes/kotlin-injection.tmLanguage.json"

/**
 * The documentation highlights Datastar expressions with the same grammars and
 * the same colours as the VS Code extension.
 *
 * The grammars are read straight out of `editors/vscode/syntaxes/`, and the
 * token colours straight out of the extension's `palette.ts`. Nothing is
 * copied, so the two can never drift: change the extension's palette and the
 * next documentation build follows.
 *
 * `palette.ts` must stay free of `vscode` imports for this to work. It is pure
 * data today, and there is no reason for it to become anything else.
 */
/**
 * `"html"` has to come first, and that is not a style choice.
 *
 * The Kotlin injection includes `text.html.basic`, so that HTML inside a
 * triple-quoted Kotlin string is highlighted as HTML. If Shiki compiles the
 * Kotlin grammar before the HTML one, `text.html.basic` is built as a
 * dependency with no injections attached, and the compiled grammar is cached,
 * after which our HTML injection never applies and every Datastar attribute in
 * an HTML block renders as a plain attribute. Loading the base HTML language
 * first means it is compiled with the injection in place.
 *
 * Measured, not guessed: with the order reversed, `data-on:input__debounce.300ms`
 * comes out as one span instead of prefix, plugin, separator and modifier.
 */
// Astro types `langs` as registration objects only, while Shiki also accepts
// the name of a bundled language at runtime. The cast is for that one string.
const datastarLangs = [
  "html",
  {
    ...datastarExpression,
    name: "datastar-expression",
  },
  {
    ...kotlinInjection,
    name: "streamlord-kotlin-injection",
    injectTo: ["source.kotlin"],
  },
  {
    ...htmlInjection,
    name: "streamlord-html-injection",
    injectTo: ["text.html.basic", "text.html.derivative", "source.kotlin"],
  },
]

/**
 * A bundled theme with the Streamlord rules appended.
 *
 * Catppuccin Latte and Mocha: one pair, so code reads the same in both modes, and neither paints
 * HTML red. Mocha's blue-black ground matches the rest of this site.
 *
 * Only the concepts Datastar adds get a rule. Everything that is ordinary
 * Kotlin or HTML keeps the theme's own colours, which is why a reader who uses
 * VS Code sees the code the way their editor would show it.
 */
const withStreamlordRules = (
  theme: ThemeRegistration,
  rules: Rule[],
): ThemeRegistration => {
  // A bundled theme keeps its rules in `tokenColors`; a raw TextMate theme uses `settings`.
  // Shiki normalises both, so reading only one silently produces a theme with nothing in it
  // but our sixteen Datastar rules, every Kotlin keyword, string and type left uncoloured,
  // and no error anywhere. That is exactly what happened, so the shape is checked here.
  const base = theme as ThemeRegistration & {
    tokenColors?: ThemeRegistration["settings"]
  }
  const own = base.tokenColors ?? base.settings

  if (!own?.length) {
    throw new Error(
      `The theme "${base.name ?? "?"}" has neither tokenColors nor settings. ` +
        "Appending the Streamlord rules to it would throw its own colours away.",
    )
  }

  return base.tokenColors
    ? { ...base, tokenColors: [...base.tokenColors, ...rules] }
    : { ...base, settings: [...own, ...rules] }
}

// On the site an attribute name is one name, coloured as the theme colours `id`: the editor's
// split of `data-bind:title` into prefix, plugin and key helps while typing and is noise to a
// reader. The colours inside a value stay.
const inValues = (rules: Rule[]): Rule[] =>
  rules.filter(
    (rule) =>
      !rule.scope.some((scope) =>
        /attribute-name\.datastar|modifier|separator\.(key|argument)\.datastar/.test(
          scope,
        ),
      ),
  )

export const shikiThemes = {
  light: withStreamlordRules(catppuccinLatte, inValues(LIGHT_RULES)),
  dark: withStreamlordRules(catppuccinMocha, inValues(DARK_RULES)),
}

/**
 * Marks every line with the depth it was written at.
 *
 * Shiki has no answer for this and neither has CSS on its own: a `pre` either scrolls
 * sideways or wraps its lines back to column zero, and wrapped Kotlin that starts at column
 * zero reads like a different statement. The shape of the code is half of what it says.
 *
 * So each line carries `--indent`, counted in characters, and the stylesheet turns that into a
 * hanging indent on a phone: the line starts where it was written, and what wraps is pushed two
 * characters past it. Nothing is added to or taken from the text, so a reader who copies the
 * block still gets their indentation.
 *
 * A transformer rather than a dependency: Astro passes these straight to Shiki, and
 * `@shikijs/transformers` has fifteen of them, none of which is this one.
 */
export const hangingIndent: ShikiTransformer = {
  name: "streamlord:hanging-indent",
  line(node) {
    const text = textOf(node)
    const indent = text.length - text.trimStart().length
    if (indent > 0) {
      node.properties = { ...node.properties, style: `--indent:${indent}` }
    }
  },
}

/** Every character a line holds, leading whitespace included, since Shiki nests it in spans. */
function textOf(node: { children?: unknown[] }): string {
  if (!node.children) return ""
  return node.children
    .map((child) => {
      const part = child as {
        type?: string
        value?: string
        children?: unknown[]
      }
      if (part.type === "text") return part.value ?? ""
      return part.children ? textOf(part) : ""
    })
    .join("")
}

export { datastarLangs }
