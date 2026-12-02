/**
 * Marks the bold words that open a sentence as a label: "Use it when", "Watch out:", "Form:",
 * "More:". profile.css sets them as small capitals in the mono face, so the headings are the
 * only bold text a skimming eye meets.
 *
 * A label is bold text with no code in it, five words at most, at the start of a paragraph or
 * a list item or of a later sentence in it, that either ends in a colon or is one of the two
 * lead-ins the reference pages run on into their sentence. A bold term that is the subject of
 * its sentence ("The DSL suits ...") reads the same shape as "Use it when you ...", so the
 * run-on ones are named rather than guessed.
 *
 * The openings that warn get data-tone="warning", so they take the warning colour.
 */
const RUN_ON = ["Use it when", "Fails when"]
const WARNINGS = ["Watch out:", "If you get it wrong:", "Fails when"]

export function rehypeLeadLabels() {
  return (tree) => walk(tree)
}

function walk(node) {
  for (const child of node.children ?? []) {
    if (
      child.type === "element" &&
      (child.tagName === "p" || child.tagName === "li")
    ) {
      mark(child)
    }
    walk(child)
  }
}

function mark(block) {
  block.children.forEach((child, index) => {
    if (child.type !== "element" || child.tagName !== "strong") return
    if (!child.children.every((part) => part.type === "text")) return
    if (!startsSentence(block.children[index - 1])) return

    const words = child.children.map((part) => part.value).join("")
    if (words.trim().split(/\s+/).length > 5) return

    const next = block.children[index + 1]
    const runsOn =
      RUN_ON.includes(words) && next?.type === "text" && /^\s/.test(next.value)
    if (!words.endsWith(":") && !runsOn) return

    child.properties = { ...child.properties, className: ["lead-label"] }
    if (WARNINGS.includes(words)) child.properties.dataTone = "warning"
  })
}

/** At the start of the block, or after a full stop that is not the end of "e.g." or "i.e.". */
function startsSentence(before) {
  if (before === undefined) return true
  if (before.type !== "text") return false
  return (
    /[.!?]\s+$/.test(before.value) && !/\b(e\.g|i\.e)\.\s+$/.test(before.value)
  )
}
