import { createHash } from "node:crypto"
import { existsSync, readFileSync } from "node:fs"
import { join } from "node:path"

/**
 * Puts a Run panel after every ```kotlin fence marked `run=<id>`.
 *
 * The panel is written by :docs-samples to src/generated/run/<id>.html: the values the reader may
 * choose, the Run button, and the output the example gives for its defaults, recorded by the
 * service's own code. The fence's body is that example's code, held to it by the same task.
 * Everything in the panel is Datastar attributes; the site adds no script for it.
 *
 * This fills in the service's address, which differs between a local build and the published
 * one, and fails the build on an id with no panel, or on a panel the page's `recorded=` digest
 * does not name: Astro caches a page by its markdown, so a new recording has to change the page.
 *
 * A raw `html` node after the code node, for the reason remark-tabs gives: Shiki replaces the
 * `<pre>`, and :docs-samples reads the fence exactly as it is.
 */
export function remarkRun({ service, panels }) {
  return (tree, file) => {
    walk(tree, (parent) => {
      const children = []
      for (const node of parent.children) {
        children.push(node)
        const id = runIdOf(node)
        if (id) children.push(panel(id, node, service, panels, file))
      }
      parent.children = children
    })
  }
}

function walk(node, visit) {
  if (!Array.isArray(node.children)) return
  visit(node)
  for (const child of node.children) walk(child, visit)
}

function runIdOf(node) {
  if (node?.type !== "code" || !node.meta) return undefined
  return node.meta.match(/(?:^|\s)run=(\S+)/)?.[1]
}

function panel(id, node, service, panels, file) {
  const where = `${file.path}:${node.position?.start.line ?? "?"}`
  const path = join(panels, `${id}.html`)
  if (!/^[a-z]+$/.test(id) || !existsSync(path)) {
    throw new Error(
      `${where}: no runnable is named "${id}" (no src/generated/run/${id}.html). ` +
        "The examples are in demo's Runnable.kt; run ./gradlew :docs-samples:checkDocSamples.",
    )
  }
  const html = readFileSync(path, "utf8")
  const digest = createHash("sha256").update(html).digest("hex").slice(0, 12)
  const named = node.meta.match(/(?:^|\s)recorded=(\S+)/)?.[1]
  if (named !== digest) {
    throw new Error(
      `${where}: the fence names recorded=${named ?? "nothing"}, and generated/run/${id}.html is ${digest}. ` +
        "Run ./gradlew :docs-samples:checkDocSamples and commit what it rewrites.",
    )
  }
  return { type: "html", value: html.replaceAll("__SERVICE__", service) }
}
