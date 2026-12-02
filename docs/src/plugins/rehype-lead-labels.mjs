/**
 * Marks the bold words that open a sentence as a label: "Use it when", "Watch out:", "Form:",
 * "More:". profile.css sets them as small capitals in the mono face, so the headings are the
 * only bold text a skimming eye meets.
 *
 * Only short openings that are not a sentence of their own count: five words at most, no code
 * in them, at the start of a paragraph or a list item or right after a full stop, and either a
 * colon at the end or the sentence running on after them, in words or with code. A bold
 * sentence ("Versions.") or a bold name (`asSse()` is gone) stays bold.
 *
 * The openings that warn get data-tone="warning", so they take the warning colour.
 */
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

    const before = block.children[index - 1]
    const startsSentence =
      index === 0 || (before?.type === "text" && /[.!?]\s+$/.test(before.value))
    if (!startsSentence) return

    const words = child.children.map((part) => part.value).join("")
    if (words.trim().split(/\s+/).length > 5 || /[.!?]$/.test(words)) return

    const next = block.children[index + 1]
    const after = block.children[index + 2]
    const runsOn =
      next?.type === "text" &&
      (/^ \p{L}/u.test(next.value) ||
        (next.value === " " &&
          after?.type === "element" &&
          after.tagName === "code"))
    if (!words.endsWith(":") && !runsOn) return

    child.properties = { ...child.properties, className: ["lead-label"] }
    if (WARNINGS.includes(words)) child.properties.dataTone = "warning"
  })
}
