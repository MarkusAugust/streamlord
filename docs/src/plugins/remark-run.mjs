/**
 * Puts a Run panel after every ```kotlin fence marked `run=<id>`.
 *
 * The panel is written by :docs-samples to src/generated/run/<id>.html: the values the reader may
 * choose, the Run button, one line of status, and the output the example gives for its defaults,
 * recorded by the service's own code. The fence's body is that example's code, held to it by the
 * same task. Everything in the panel is Datastar attributes; the site adds no script for it.
 *
 * `panels` is the folder's contents by id, read by the Astro config; astro.config.ts says why
 * there. This fills in the service's address, and fails the build on an id with no panel, or on a
 * Run fence inside a list, a quote or other markup, where the task that checks the fences does not
 * look for one.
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
        if (!id) continue
        const where = `${file.path}:${node.position?.start.line ?? "?"}`
        if (parent !== tree) {
          throw new Error(
            `${where}: a Run fence stands at the top level of the page, not inside other markup.`,
          )
        }
        const panel = Object.hasOwn(panels, id) ? panels[id] : undefined
        if (panel === undefined) {
          throw new Error(
            `${where}: no runnable is named "${id}" (no src/generated/run/${id}.html). ` +
              "The examples are in demo's Runnable.kt; run ./gradlew :docs-samples:checkDocSamples.",
          )
        }
        children.push({
          type: "html",
          value: panel.replaceAll("__SERVICE__", service),
        })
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
