import { describe, expect, test } from "bun:test"
import { rehypeLeadLabels } from "./rehype-lead-labels.mjs"

const text = (value: string) => ({ type: "text", value })
const el = (tagName: string, ...children: object[]) => ({
  type: "element",
  tagName,
  properties: {},
  children,
})
const strong = (...children: object[]) => el("strong", ...children)

/** The first <strong> of the one block in the tree, after the plugin has run. */
const lead = (block: ReturnType<typeof el>) => {
  rehypeLeadLabels()({ type: "root", children: [block] })
  return block.children[0] as ReturnType<typeof el>
}

describe("rehypeLeadLabels", () => {
  test("a lead-in that runs on into the sentence becomes a label", () => {
    const label = lead(
      el("p", strong(text("Use it when")), text(" you build the entity.")),
    )

    expect(label.properties).toEqual({ className: ["lead-label"] })
  })

  test("a lead-in followed by a name becomes a label", () => {
    const label = lead(
      el("p", strong(text("Use it when")), text(" Datastar should wait.")),
    )

    expect(label.properties).toEqual({ className: ["lead-label"] })
  })

  test("a lead-in ending in a colon becomes a label", () => {
    const label = lead(
      el("p", strong(text("Form:")), text(" Ktor and Spring.")),
    )

    expect(label.properties).toEqual({ className: ["lead-label"] })
  })

  test("a warning lead-in is marked as one", () => {
    for (const words of ["Watch out:", "If you get it wrong:", "Fails when"]) {
      const label = lead(
        el("p", strong(text(words)), text(" the stream closes.")),
      )

      expect(label.properties).toEqual({
        className: ["lead-label"],
        dataTone: "warning",
      })
    }
  })

  test("a lead-in in a list item becomes a label", () => {
    const label = lead(el("li", strong(text("More:")), text(" Spring.")))

    expect(label.properties).toEqual({ className: ["lead-label"] })
  })

  test("a lead-in followed by code becomes a label", () => {
    const label = lead(
      el(
        "p",
        strong(text("Fails when")),
        text(" "),
        el("code", text("heartbeat")),
        text(" is zero."),
      ),
    )

    expect(label.properties).toEqual({
      className: ["lead-label"],
      dataTone: "warning",
    })
  })

  test("a lead-in that starts a later sentence becomes a label", () => {
    const block = el(
      "p",
      text("It is zero. "),
      strong(text("More:")),
      text(" Spring."),
    )
    rehypeLeadLabels()({ type: "root", children: [block] })

    expect((block.children[1] as ReturnType<typeof el>).properties).toEqual({
      className: ["lead-label"],
    })
  })

  test("a bold sentence stays bold", () => {
    const label = lead(
      el("p", strong(text("Versions.")), text(" The plugin reads them.")),
    )

    expect(label.properties).toEqual({})
  })

  test("a bold name in code stays bold", () => {
    const label = lead(
      el(
        "p",
        strong(el("code", text("asSse()")), text(" is gone:")),
        text(" use it."),
      ),
    )

    expect(label.properties).toEqual({})
  })

  test("bold text after the start of the paragraph stays bold", () => {
    const block = el("p", text("Build "), strong(text("this:")), text(" now."))
    rehypeLeadLabels()({ type: "root", children: [block] })

    expect((block.children[1] as ReturnType<typeof el>).properties).toEqual({})
  })

  test("a long bold opening stays bold", () => {
    const label = lead(
      el(
        "p",
        strong(text("With the guard on, two more mistakes throw:")),
        text(" x."),
      ),
    )

    expect(label.properties).toEqual({})
  })
})
