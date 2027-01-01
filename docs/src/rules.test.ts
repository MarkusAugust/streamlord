import { describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import codes from "./generated/codes.json"
import { rulesTxt } from "./rules"

const messages = readFileSync(
  new URL("./content/docs/messages.md", import.meta.url),
  "utf8",
)
const site = new URL("https://streamlord.sobernetics.no")
const rules = rulesTxt(site, codes, messages)

describe("rules.txt", () => {
  test("has each rule the roadmap promised, and nothing planned", () => {
    for (const heading of [
      "## The dollar trap",
      "## How a value is marked",
      "## Where a value from outside must never stand",
      "## What throws",
      "## The check that fails a build",
      "## The codes",
    ])
      expect(rules).toContain(heading)
  })

  test("lists every code of the analysis, with its inspection, the first sentence of its entry, and its link", () => {
    expect(codes.length).toBeGreaterThan(50)
    for (const { code, inspection } of codes)
      expect(rules).toContain(`- \`${code}\` (${inspection}): `)
    expect(rules).toContain(
      "- `kotlin-interpolation` (KotlinInterpolationInspection): Kotlin fills in `$count` itself, so the browser never gets a signal named `count`. https://streamlord.sobernetics.no/messages/#kotlin-interpolation",
    )
    const listed = rules
      .split("\n")
      .filter((line) => /^- `[a-z-]+` \([A-Za-z]+\): /.test(line))
    expect(listed.length).toBe(codes.length)
  })

  test("tells how to mark a helper of your own, before it tells how to silence a finding", () => {
    expect(rules).toContain("@DatastarExpression\nfun ")
    expect(rules).toContain(
      "import no.sobernetics.streamlord.html.DatastarExpression",
    )
    expect(rules.indexOf("@DatastarExpression")).toBeLessThan(
      rules.indexOf("@Suppress"),
    )
  })

  test("gives the whole Maven command wherever it gives Gradle's", () => {
    expect(rules).toContain("mvn verify -Dstreamlord.fix")
    expect(rules).toContain("mvn -q streamlord:explain -Dstreamlord.code=")
  })

  test("is short, and its links are whole addresses", () => {
    expect(rules.split("\n").length).toBeLessThan(200)
    expect(rules).not.toMatch(/\]\(\//)
    expect(rules).toContain("https://streamlord.sobernetics.no/llms.txt")
  })

  test("a code with no entry on the page of editor messages fails the build", () => {
    expect(() =>
      rulesTxt(site, [{ code: "no-such", inspection: "X" }], messages),
    ).toThrow("no entry for no-such")
  })
})
