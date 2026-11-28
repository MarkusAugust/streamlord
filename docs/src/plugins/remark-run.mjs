import { relative } from "node:path"

/**
 * Puts a Run panel after every ```kotlin fence marked `run=<id>`.
 *
 * The panel is written by :docs-samples to src/generated/run/<id>.html: the values the reader may
 * choose, the Run button, one line of status, and the output the example gives for its defaults,
 * recorded by the service's own code. The fence's body is that example's code, held to it by the
 * same task. Everything in the panel is Datastar attributes; the site adds no script for it.
 *
 * `panels` is the folder's contents by id, and `shown` its pages.json: the ids the fence check
 * found on each page, by path under `pages`. Both are read by the Astro config; astro.config.ts
 * says why there. This fills in the service's address, and fails the build on an id with no panel,
 * on a Run fence inside a list, a quote or other markup, and on a page whose panels are not the
 * ones the fence check found on it.
 *
 * A raw `html` node after the code node, for the reason remark-tabs gives: Shiki replaces the
 * `<pre>`, and :docs-samples reads the fence exactly as it is.
 */
export function remarkRun({ service, panels, shown, pages }) {
  return (tree, file) => {
    const page = relative(pages, file.path)
    const rendered = []
    walk(tree, (parent) => {
      const children = []
      for (const node of parent.children) {
        children.push(node)
        const id = runIdOf(node)
        if (!id) continue
        const where = `${page}:${node.position?.start.line ?? "?"}`
        if (parent !== tree) {
          throw new Error(
            `${where}: a Run fence must stand at the top level of the page, not inside other markup.`,
          )
        }
        const panel = Object.hasOwn(panels, id) ? panels[id] : undefined
        if (panel === undefined) {
          throw new Error(
            `${where}: no runnable is named "${id}" (no src/generated/run/${id}.html). ` +
              "The examples are in demo's Runnable.kt; run ./gradlew :docs-samples:checkDocSamples.",
          )
        }
        rendered.push(id)
        children.push({
          type: "html",
          value: panel.replaceAll("__SERVICE__", service),
        })
      }
      parent.children = children
    })

    // The fence check in :docs-samples and markdown must read the same fences, or the check holds a
    // page to code it never shows: say so rather than build a page short of a panel.
    const expected = Object.hasOwn(shown, page) ? shown[page] : []
    for (const id of expected.filter((id) => !rendered.includes(id))) {
      throw new Error(
        `${page} shows ${id} by the fence check, and renders no panel for it: ` +
          "markdown does not read that fence as one, so move it to the top level of the page.",
      )
    }
    for (const id of rendered.filter((id) => !expected.includes(id))) {
      throw new Error(
        `${page} renders a panel for ${id}, which the fence check does not find there. ` +
          "Run ./gradlew :docs-samples:checkDocSamples and commit what it writes.",
      )
    }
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
