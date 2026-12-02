import { readdirSync, readFileSync } from "node:fs"
import { fileURLToPath } from "node:url"
import type { ShikiConfig } from "astro"
import { defineConfig } from "astro/config"
import { loadEnv } from "vite"
import { rehypeCodeBreaks } from "./src/plugins/rehype-code-breaks.mjs"
import { rehypeLeadLabels } from "./src/plugins/rehype-lead-labels.mjs"
import { rehypeTables } from "./src/plugins/rehype-tables.mjs"
import { remarkRun } from "./src/plugins/remark-run.mjs"
import { remarkTabs } from "./src/plugins/remark-tabs.mjs"
import { serviceUrl } from "./src/service"
import { datastarLangs, hangingIndent, shikiThemes } from "./src/shiki"

// The Run panels ask the same service the pages do, read from the same variables; see service.ts.
const dev = process.argv.includes("dev")
const env = loadEnv(
  dev ? "development" : "production",
  process.cwd(),
  "PUBLIC_",
)
const service = serviceUrl(env.PUBLIC_SERVICE_URL, dev)

/*
 * The panels' contents, read here and handed to the remark step as an option rather than read by
 * it. Astro keeps rendered markdown in its content store and clears the store when the config
 * changes, and the remark options are part of the config: so a new recording reaches the pages
 * without the page itself changing. A running `astro dev` reads its config once; restart it to
 * see a panel :docs-samples has rewritten.
 */
const panelsDir = fileURLToPath(new URL("./src/generated/run", import.meta.url))
const panels = Object.fromEntries(
  readdirSync(panelsDir)
    .filter((name) => name.endsWith(".html"))
    .map((name) => [
      name.slice(0, -".html".length),
      readFileSync(`${panelsDir}/${name}`, "utf8"),
    ]),
)
// Which page the fence check found each panel on, so the remark step can hold markdown to it.
const shown = JSON.parse(readFileSync(`${panelsDir}/pages.json`, "utf8"))
const pages = fileURLToPath(new URL("./src/content/docs", import.meta.url))

export default defineConfig({
  site: "https://streamlord.sobernetics.no",
  markdown: {
    remarkPlugins: [remarkTabs, [remarkRun, { service, panels, shown, pages }]],
    rehypePlugins: [rehypeTables, rehypeCodeBreaks, rehypeLeadLabels],
    shikiConfig: {
      themes: shikiThemes,
      // Lines carry the depth they were written at, so a phone can wrap them
      // without flattening the code. See hangingIndent and CodeBlock.astro.
      transformers: [hangingIndent],
      langs: datastarLangs as ShikiConfig["langs"],
      wrap: false,
    },
  },
})
