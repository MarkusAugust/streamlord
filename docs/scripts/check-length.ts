/**
 * Fails when a guide is longer than a reader will read.
 *
 * A page may carry at most 150 words of prose before its first code block and at most 1,500
 * in all. Code fences (backtick or tilde), HTML comments, tags with their attributes, table pipes and a
 * leading epigraph do not count; headings, table cells and inline code do.
 * A page that has no code block at all is held to the total alone.
 *
 * Pages in the Deeper and Project menu groups are exempt, since that is where long material
 * lives. So is a page whose front matter says why: `lengthException: "a reason"`. An exception
 * is a debt, and the reason says when it is paid.
 */
import { readdirSync, readFileSync } from "node:fs"
import { join } from "node:path"
import { NAVIGATION } from "../src/navigation"

const DIR = "src/content/docs"
const BEFORE_FIRST_CODE = 150
const TOTAL = 1500
const EXEMPT_GROUPS = new Set(["Deeper", "Project"])

const exemptSlugs = new Set(
  NAVIGATION.filter((section) => EXEMPT_GROUPS.has(section.title)).flatMap(
    (section) => section.pages.map((page) => page.slug),
  ),
)

const words = (text: string): number =>
  text.split(/\s+/).filter((word) => word.length > 0).length

type Count = { before: number | undefined; total: number }

/** The front matter and the rest, read from text with CRLF line ends or a BOM. */
export function split(raw: string): { front: string; body: string } {
  const text = raw.replace(/^\uFEFF/, "").replace(/\r\n?/g, "\n")
  const match = text.match(/^---\n([\s\S]*?)\n---[ \t]*(?:\n|$)/)
  return match
    ? { front: match[1], body: text.slice(match[0].length) }
    : { front: "", body: text }
}

/**
 * A blockquote at the top of the page that ends with a line naming who said it, as the
 * site's epigraphs do: `> *quote*`, a bare `>`, then `> Gorvek of Bonereach`.
 */
const EPIGRAPH = /^\s*(?:>.*\n)*?>[ \t]*\n>[ \t]*[^\s*_>][^\n.!?]{0,60}\n/

/** Prose with what a reader does not read as words taken out: tags with their attributes, and table pipes. */
function prose(line: string): string {
  const parts = line.split(/(`[^`]*`)/)
  return parts
    .map((part, index) =>
      index % 2 === 1 ? part : part.replace(/<\/?[A-Za-z][^>]*>/g, " "),
    )
    .join("")
    .replace(/^\s*\|?[\s:|-]+\|?\s*$/, " ")
    .replace(/\|/g, " ")
}

export function count(raw: string): Count {
  const body = split(raw)
    .body.replace(EPIGRAPH, "")
    .replace(/<!--[\s\S]*?-->/g, "")
    .replace(/<svg[\s\S]*?<\/svg>/g, "")

  let before: number | undefined
  let total = 0
  let fence: { mark: string; length: number } | undefined
  for (const line of body.split("\n")) {
    const opening = line.match(/^\s*(`{3,}|~{3,})/)
    if (fence) {
      // A fence closes on its own mark, at least as long as it opened.
      const closing = line.match(/^\s*(`{3,}|~{3,})\s*$/)
      if (
        closing &&
        closing[1][0] === fence.mark &&
        closing[1].length >= fence.length
      )
        fence = undefined
      continue
    }
    if (opening) {
      if (before === undefined) before = total
      fence = { mark: opening[1][0], length: opening[1].length }
      continue
    }
    total += words(prose(line))
  }
  return { before, total }
}

/** The reason in `lengthException`, as any YAML scalar writes it; undefined when the key is absent. */
function exception(front: string): string | undefined {
  const match = front.match(/^lengthException:[ \t]*(.*)$/m)
  if (!match) return undefined
  let value = match[1].trim()
  const quoted = value.match(/^"((?:[^"\\]|\\.)*)"|^'((?:[^']|'')*)'/)
  value = quoted
    ? (quoted[1] ?? quoted[2]).trim()
    : value.replace(/\s+#.*$/, "").trim()
  return value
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
  const { before, total } = count(source)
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
    "\nShorten the page, move the long material to a page in Deeper, or give the page a lengthException with a reason.",
  )
  process.exit(1)
}
console.log("Every guide is within its length.")
