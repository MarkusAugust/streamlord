/**
 * Fails when a link in the built documentation points nowhere.
 *
 * Only internal links are checked. An external one can break without this repository
 * changing, and a build that goes red because someone else's server is down teaches
 * everyone to ignore it.
 *
 * Anchors are checked too, because a cross-reference to a section that has been renamed
 * is the more common mistake and the harder one to notice.
 */
import { readdirSync, readFileSync, statSync } from "node:fs"
import { join } from "node:path"

const DIST = "dist"

const htmlFiles = (dir: string): string[] =>
  readdirSync(dir).flatMap((entry) => {
    const path = join(dir, entry)
    if (statSync(path).isDirectory()) return htmlFiles(path)
    return path.endsWith(".html") ? [path] : []
  })

const pages = htmlFiles(DIST)
const ids = new Map<string, Set<string>>()

for (const file of pages) {
  const html = readFileSync(file, "utf8")
  const found = new Set<string>()
  for (const match of html.matchAll(/\sid="([^"]+)"/g)) found.add(match[1])
  ids.set(file, found)
}

const problems: string[] = []

for (const file of pages) {
  const html = readFileSync(file, "utf8")
  const from = file.replace(/^dist/, "").replace(/\/index\.html$/, "") || "/"

  // A same-page anchor is checked against this page's own ids.
  for (const match of html.matchAll(/href="#([^"]+)"/g)) {
    if (!ids.get(file)?.has(match[1]))
      problems.push(`${from} -> #${match[1]} (no such anchor on the page)`)
  }

  for (const match of html.matchAll(/href="(\/[^"]*)"/g)) {
    const [path, anchor] = match[1].split("#")

    // Assets are files; pages are directories with an index.html.
    const target = path.includes(".")
      ? join(DIST, path)
      : join(DIST, path, "index.html")

    if (!pages.includes(target) && !exists(target)) {
      problems.push(`${from} -> ${match[1]} (no such page)`)
      continue
    }

    if (anchor && !ids.get(target)?.has(anchor)) {
      problems.push(`${from} -> ${match[1]} (page exists, anchor does not)`)
    }
  }
}

function exists(path: string): boolean {
  try {
    statSync(path)
    return true
  } catch {
    return false
  }
}

// llms.txt, llms-full.txt and rules.txt carry full addresses, since they are read away from the
// site; the ones on this site must reach a page and a heading like any other link.
const SITE = /site:\s*"([^"]+)"/.exec(
  readFileSync("astro.config.ts", "utf8"),
)?.[1]
if (!SITE) throw new Error("astro.config.ts has no site")
for (const name of ["llms.txt", "llms-full.txt", "rules.txt"]) {
  const text = readFileSync(join(DIST, name), "utf8")
  // A quote ends an address too, as in the JSON a page shows.
  for (const match of text.matchAll(/https?:\/\/[^\s)>"]+/g)) {
    if (!match[0].startsWith(SITE)) continue
    const url = new URL(match[0])
    const path = url.pathname
    const anchor = url.hash.slice(1)
    const target = path.includes(".")
      ? join(DIST, path)
      : join(DIST, path, "index.html")
    if (!pages.includes(target) && !exists(target)) {
      problems.push(`/${name} -> ${match[0]} (no such page)`)
    } else if (anchor && !ids.get(target)?.has(anchor)) {
      problems.push(`/${name} -> ${match[0]} (page exists, anchor does not)`)
    }
  }
}

// llms-full.txt is what a model writes code from, so it holds what has shipped: the
// roadmap is in the index, with what it is, and its text is not in the full file.
const full = readFileSync(join(DIST, "llms-full.txt"), "utf8")
if (full.includes(`Source: ${new URL("/roadmap/", SITE).href}`))
  problems.push(
    "/llms-full.txt holds the roadmap, which describes what has not shipped",
  )
if (!readFileSync(join(DIST, "llms.txt"), "utf8").includes("/roadmap/"))
  problems.push("/llms.txt does not list the roadmap")

if (problems.length > 0) {
  console.error("Broken internal links:")
  for (const problem of [...new Set(problems)].sort())
    console.error(`  ${problem}`)
  process.exit(1)
}

console.log(`Checked ${pages.length} pages. Every internal link resolves.`)
