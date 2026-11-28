/**
 * Fails when a guide is longer than a reader will read.
 *
 * A page may carry at most 150 words of prose before its first code block and at most 1,500
 * in all. Code fences, HTML comments and a leading epigraph do not count; headings, tables and inline code do.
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

export function count(source: string): Count {
  const body = source
    .replace(/^---\n[\s\S]*?\n---\n/, "")
    // The epigraph under the front matter is the house voice, and no part of the length.
    .replace(/^\s*(?:>.*\n)+/, "")
    .replace(/<!--[\s\S]*?-->/g, "")
    .replace(/<svg[\s\S]*?<\/svg>/g, "")

  let before: number | undefined
  let total = 0
  let open = false
  for (const line of body.split("\n")) {
    if (/^\s*```/.test(line)) {
      if (!open && before === undefined) before = total
      open = !open
      continue
    }
    if (!open) total += words(line)
  }
  return { before, total }
}

const failures: string[] = []
const excepted: string[] = []

for (const file of readdirSync(DIR).filter((name) => name.endsWith(".md"))) {
  const slug = file.replace(/\.md$/, "")
  const source = readFileSync(join(DIR, file), "utf8")
  const { before, total } = count(source)
  const reasons: string[] = []
  if (before !== undefined && before > BEFORE_FIRST_CODE)
    reasons.push(
      `${before} words before the first code block (at most ${BEFORE_FIRST_CODE})`,
    )
  if (total > TOTAL) reasons.push(`${total} words in all (at most ${TOTAL})`)
  if (reasons.length === 0 || exemptSlugs.has(slug)) continue

  const exception = source.match(/^lengthException:\s*"([^"]*)"/m)
  if (exception) {
    excepted.push(`${slug}: ${reasons.join("; ")}  [${exception[1]}]`)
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
