/**
 * Fails when a guide is longer than a reader will read.
 *
 * A page may carry at most 150 words of prose before its first code block and at most 1,500
 * in all. Code fences (backtick or tilde), HTML comments, tags with their attributes, table pipes and a
 * leading epigraph do not count; headings, table cells and inline code do.
 * A page that has no code block at all is held to the total alone.
 *
 * Pages in the Project menu group, the roadmap, changelog and licence, are exempt. So is a page whose front matter says why: `lengthException: "a reason"`. An exception
 * is a debt, and the reason says when it is paid.
 */
import { readdirSync, readFileSync } from "node:fs"
import { join } from "node:path"
import { NAVIGATION } from "../src/navigation"

const DIR = "src/content/docs"
const BEFORE_FIRST_CODE = 150
const TOTAL = 1500
const EXEMPT_GROUPS = new Set(["Project"])

const exemptSlugs = new Set(
  NAVIGATION.filter((section) => EXEMPT_GROUPS.has(section.title)).flatMap(
    (section) => section.pages.map((page) => page.slug),
  ),
)

const words = (text: string): number =>
  text.split(/\s+/).filter((word) => word.length > 0).length

type Count = { before: number | undefined; total: number; unclosed: boolean }

/** The front matter and the rest, read from text with CRLF line ends or a BOM. */
export function split(raw: string): { front: string; body: string } {
  const text = raw.replace(/^\uFEFF/, "").replace(/\r\n?/g, "\n")
  const match = text.match(/^---\n([\s\S]*?)\n---[ \t]*(?:\n|$)/)
  return match
    ? { front: match[1], body: text.slice(match[0].length) }
    : { front: "", body: text }
}

/**
 * Takes a leading epigraph off the body. The site's epigraphs are a blockquote of an italic quote,
 * a bare `>` line, and a line naming who said it: a capital, a few words, no closing punctuation.
 */
export function withoutEpigraph(body: string): string {
  const lines = body.replace(/^\s*\n/, "").split("\n")
  let end = 0
  while (end < lines.length && /^>/.test(lines[end])) end++
  if (end < 3) return body
  const quote = lines.slice(0, end - 2).map((line) => line.replace(/^>\s?/, ""))
  const bare = lines[end - 2].replace(/^>/, "").trim() === ""
  const name = lines[end - 1].replace(/^>\s?/, "").trim()
  const italic = /^\*[^*][\s\S]*\*$/.test(quote.join(" ").trim())
  const named =
    /^\p{Lu}[^\n]{0,60}$/u.test(name) &&
    !/[.!?:;*_]$/.test(name) &&
    name.split(/\s+/).length <= 6
  return bare && italic && named ? lines.slice(end).join("\n") : body
}

/** Prose with what a reader does not read as words taken out: markers, tags with their attributes, table pipes. */
function clean(text: string): string {
  const stripped = text
    .split("\n")
    .map((line) =>
      line
        .replace(/^\s*(?:>\s?)+/, "")
        .replace(/^\s*(?:[-*+]|\d+[.)])\s+/, "")
        .replace(/^\s*\|?[\s:|-]+\|?\s*$/, " ")
        .replace(/\|/g, " "),
    )
    .join("\n")
  // Inline code is prose and keeps its words; a tag outside it does not, over as many lines as it takes.
  return stripped
    .split(/(`[^`\n]*`)/)
    .map((part, index) =>
      index % 2 === 1 ? part : part.replace(/<\/?[A-Za-z][^<>]*>/g, " "),
    )
    .join("")
}

export function count(raw: string): Count {
  // Until nothing changes: taking one comment out can join two halves into another.
  let uncommented = withoutEpigraph(split(raw).body)
  for (let previous = ""; previous !== uncommented; ) {
    previous = uncommented
    uncommented = uncommented.replace(/<!--[\s\S]*?-->/g, "")
  }
  const body = uncommented.replace(/<svg[\s\S]*?<\/svg>/g, "")

  const chunks: string[] = [""]
  let fence: { mark: string; length: number } | undefined
  for (const line of body.split("\n")) {
    if (fence) {
      // A fence closes on its own mark, at least as long as it opened.
      const closing = line.match(/^\s*(`{3,}|~{3,})\s*$/)
      if (
        closing &&
        closing[1][0] === fence.mark &&
        closing[1].length >= fence.length
      ) {
        fence = undefined
        chunks.push("")
      }
      continue
    }
    const opening = line.match(/^\s*(`{3,}|~{3,})/)
    if (opening) {
      fence = { mark: opening[1][0], length: opening[1].length }
      continue
    }
    chunks[chunks.length - 1] += `${line}\n`
  }
  const hasFence = chunks.length > 1 || fence !== undefined
  return {
    before: hasFence ? words(clean(chunks[0])) : undefined,
    total: words(clean(chunks.join("\n"))),
    unclosed: fence !== undefined,
  }
}

/**
 * The reason in `lengthException`, as any YAML scalar writes it; undefined when the key is absent,
 * and an empty string when the key holds nothing: nothing at all, `null`, `~`, a comment, or a
 * block scalar with no lines.
 */
export function exception(front: string): string | undefined {
  const lines = front.split("\n")
  const at = lines.findIndex((line) => /^lengthException:/.test(line))
  if (at < 0) return undefined
  let value = lines[at].replace(/^lengthException:/, "").trim()
  const quoted = value.match(/^"((?:[^"\\]|\\.)*)"|^'((?:[^']|'')*)'/)
  if (quoted) return (quoted[1] ?? quoted[2]).trim()
  value = value.replace(/(^|\s)#.*$/, "").trim()
  if (/^[|>][+-]?\d*$/.test(value)) {
    const content: string[] = []
    for (const line of lines.slice(at + 1)) {
      if (line.trim() !== "" && !/^\s/.test(line)) break
      content.push(line.trim())
    }
    return content.join(" ").trim()
  }
  return /^(null|Null|NULL|~)$/.test(value) ? "" : value
}

const failures: string[] = []
const excepted: string[] = []

for (const file of readdirSync(DIR).filter((name) => name.endsWith(".md"))) {
  const slug = file.replace(/\.md$/, "")
  const source = readFileSync(join(DIR, file), "utf8")
  const { front } = split(source)
  const reason = exception(front)
  if (reason === "") {
    failures.push(`${slug}: lengthException has no reason`)
    continue
  }
  const { before, total, unclosed } = count(source)
  if (unclosed) {
    failures.push(`${slug}: a code fence is never closed`)
    continue
  }
  const reasons: string[] = []
  if (before !== undefined && before > BEFORE_FIRST_CODE)
    reasons.push(
      `${before} words before the first code block (at most ${BEFORE_FIRST_CODE})`,
    )
  if (total > TOTAL) reasons.push(`${total} words in all (at most ${TOTAL})`)
  if (reasons.length === 0 || exemptSlugs.has(slug)) continue

  if (reason !== undefined) {
    excepted.push(`${slug}: ${reasons.join("; ")}  [${reason}]`)
    continue
  }
  failures.push(`${slug}: ${reasons.join("; ")}`)
}

for (const line of excepted) console.log(`excepted  ${line}`)
if (failures.length > 0) {
  console.error(`\n${failures.length} page(s) too long:`)
  for (const line of failures) console.error(`  ${line}`)
  console.error(
    "\nShorten the page, or give it a lengthException with a reason.",
  )
  process.exit(1)
}
console.log("Every guide is within its length.")
