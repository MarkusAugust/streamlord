import { describe, expect, test } from "bun:test"
import { createMarkdownProcessor } from "@astrojs/markdown-remark"
import { rehypeLeadLabels } from "./rehype-lead-labels.mjs"

/** The markdown as the site renders it, through Astro's own pipeline with the plugin in it. */
const render = async (markdown: string) => {
  const processor = await createMarkdownProcessor({
    syntaxHighlight: false,
    rehypePlugins: [rehypeLeadLabels],
  })
  return (await processor.render(markdown)).code
}

const label = (words: string) => `<strong class="lead-label">${words}</strong>`
const warning = (words: string) =>
  `<strong class="lead-label" data-tone="warning">${words}</strong>`

describe("rehypeLeadLabels", () => {
  test("a lead-in ending in a colon becomes a label", async () => {
    expect(await render("**Form:** Ktor and Spring.")).toContain(label("Form:"))
  })

  test("the two lead-ins that run on into the sentence become labels", async () => {
    expect(await render("**Use it when** you build the entity.")).toContain(
      label("Use it when"),
    )
    expect(await render("**Fails when** `heartbeat` is zero.")).toContain(
      warning("Fails when"),
    )
  })

  test("a lead-in at the end of a wrapped line becomes a label", async () => {
    expect(
      await render("The call.\n\n**Use it when**\nyou build it."),
    ).toContain(label("Use it when"))
  })

  test("a warning lead-in is marked as one", async () => {
    for (const words of ["Watch out:", "If you get it wrong:"]) {
      expect(await render(`**${words}** the stream closes.`)).toContain(
        warning(words),
      )
    }
  })

  test("a lead-in in a list item becomes a label", async () => {
    expect(await render("- **More:** Spring.")).toContain(label("More:"))
  })

  test("a lead-in that starts a later sentence becomes a label", async () => {
    expect(await render("It is zero. **More:** Spring.")).toContain(
      label("More:"),
    )
  })

  test("a bold term that is the subject of its sentence stays bold", async () => {
    const html = await render(
      "- **The DSL** suits small pieces.\n- **Completes** signals.",
    )

    expect(html).not.toContain("lead-label")
  })

  test("a bold sentence stays bold", async () => {
    expect(await render("**Versions.** The plugin reads them.")).not.toContain(
      "lead-label",
    )
  })

  test("a bold name in code stays bold", async () => {
    expect(await render("**`asSse()` is gone:** use it.")).not.toContain(
      "lead-label",
    )
  })

  test("bold text inside a sentence stays bold", async () => {
    expect(await render("Build **this:** now.")).not.toContain("lead-label")
    expect(await render("See e.g. **Spring:** for it.")).not.toContain(
      "lead-label",
    )
  })

  test("a long bold opening stays bold", async () => {
    expect(
      await render("**With the guard on, two more mistakes throw:** x."),
    ).not.toContain("lead-label")
  })
})
