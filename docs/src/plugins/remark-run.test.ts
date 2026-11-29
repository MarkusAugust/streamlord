import { describe, expect, test } from "bun:test"
import { remarkRun } from "./remark-run.mjs"

/** A page's tree as remark hands it over: a root holding the given nodes. */
const root = (...children: object[]) => ({ type: "root", children })
const fence = (id: string) => ({
  type: "code",
  lang: "kotlin",
  meta: `run=${id}`,
  value: "x()",
  position: { start: { line: 3 } },
})
const file = (name: string) => ({ path: `/site/src/content/docs/${name}` })

const run = (shown: Record<string, string[]>) =>
  remarkRun({
    service: "http://localhost:8080",
    panels: {
      feed: "<div id=\"run-feed\">@post('__SERVICE__/run/feed')</div>",
    },
    shown,
    pages: "/site/src/content/docs",
  })

describe("remarkRun", () => {
  test("puts the panel after its fence, with the service's address", () => {
    const tree = root(fence("feed"))
    run({ "first-stream.md": ["feed"] })(tree, file("first-stream.md"))

    expect(tree.children[1]).toEqual({
      type: "html",
      value:
        "<div id=\"run-feed\">@post('http://localhost:8080/run/feed')</div>",
    })
  })

  test("fails a page the fence checker says shows a panel, when markdown read no such fence", () => {
    // An indented code block or a commented-out fence: text the checker might still count.
    const tree = root({
      type: "code",
      lang: null,
      meta: null,
      value: "```kotlin run=feed",
    })

    expect(() =>
      run({ "first-stream.md": ["feed"] })(tree, file("first-stream.md")),
    ).toThrow(
      "first-stream.md shows feed by the fence check, and renders no panel for it",
    )
  })

  test("fails a panel on a page the fence checker does not know it is on", () => {
    expect(() => run({})(root(fence("feed")), file("first-stream.md"))).toThrow(
      "first-stream.md renders a panel for feed, which the fence check does not find there",
    )
  })

  test("fails a Run fence inside other markup", () => {
    const tree = root({ type: "list", children: [fence("feed")] })

    expect(() =>
      run({ "first-stream.md": ["feed"] })(tree, file("first-stream.md")),
    ).toThrow(
      "a Run fence must stand at the top level of the page, not inside other markup.",
    )
  })
})
